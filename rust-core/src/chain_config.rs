//! Proxy chaining helpers: route traffic `entry -> exit` for both Xray and sing-box.

use serde_json::{json, Map, Value};

use crate::model::{ProxyOutboundSpec, ProxyProtocol, SingBoxBuildOptionsDto, XrayBuildOptionsDto};
use crate::singbox_config::{
    build_proxy_outbound_with_tag, build_singbox_config, build_wireguard_endpoint,
};
use crate::xray_config::{
    block_outbound, build_standard_config, direct_outbound, dns_outbound,
    extract_primary_raw_proxy_outbound, fragment_outbound, normalize_xray_json_finish,
    proxy_outbound, strip_geo_rules_from_config,
};

const ENTRY_TAG: &str = "entry-proxy";
const EXIT_TAG: &str = "proxy";
const EXIT_TAG_SINGBOX: &str = "proxy-out";
const FRAGMENT_TAG: &str = "fragment";

/// Returns `true` when a raw payload looks like a usable JSON body.
fn has_raw_json(raw: &Option<String>) -> bool {
    match raw {
        Some(s) => {
            let t = s.trim();
            !t.is_empty() && (t.starts_with('[') || t.starts_with('{'))
        }
        None => false,
    }
}

/// Walks (creating nested objects) and yields a mutable map for `path`.
fn ensure_nested<'a>(
    root: &'a mut Map<String, Value>,
    path: &[&str],
) -> &'a mut Map<String, Value> {
    let mut cur = root;
    for key in path {
        let entry = cur
            .entry((*key).to_string())
            .or_insert_with(|| Value::Object(Map::new()));
        if !entry.is_object() {
            *entry = Value::Object(Map::new());
        }
        cur = entry.as_object_mut().unwrap();
    }
    cur
}

/// Reads `streamSettings.sockopt.dialerProxy` if present.
fn dialer_proxy_of(outbound: &Value) -> Option<String> {
    outbound
        .get("streamSettings")
        .and_then(|s| s.get("sockopt"))
        .and_then(|s| s.get("dialerProxy"))
        .and_then(Value::as_str)
        .map(|s| s.to_string())
}

/// Forces `streamSettings.sockopt.dialerProxy` without dropping existing keys.
fn set_dialer_proxy(outbound: &mut Value, target: &str) {
    if !outbound.is_object() {
        return;
    }
    let root = outbound.as_object_mut().unwrap();
    ensure_nested(root, &["streamSettings", "sockopt"])
        .insert("dialerProxy".to_string(), Value::String(target.to_string()));
}

/// Resolves the entry outbound for an Xray chain.
fn build_entry_outbound(
    entry_spec: &ProxyOutboundSpec,
    options: &XrayBuildOptionsDto,
) -> Result<Value, String> {
    let mut outbound = if entry_spec.protocol == ProxyProtocol::RawXray {
        if !has_raw_json(&entry_spec.raw_full_config_json) {
            return Err("Raw Xray configuration JSON is missing".to_string());
        }
        let raw = entry_spec.raw_full_config_json.as_deref().unwrap_or("[]");
        extract_primary_raw_proxy_outbound(raw, options)?
    } else {
        proxy_outbound(entry_spec, options)?
    };

    if !outbound.is_object() {
        return Err("entry outbound is not a JSON object".to_string());
    }
    let root = outbound.as_object_mut().unwrap();
    root.insert("tag".to_string(), Value::String(ENTRY_TAG.to_string()));

    // Ensure entry hop uses low-latency TCP sockopt without dropping existing fields.
    // WireGuard outbound in Xray does not support streamSettings.
    if entry_spec.protocol != ProxyProtocol::Wireguard {
        let sockopt = ensure_nested(
            outbound.as_object_mut().unwrap(),
            &["streamSettings", "sockopt"],
        );
        sockopt
            .entry("tcpNoDelay".to_string())
            .or_insert_with(|| json!(true));
        sockopt
            .entry("tcpKeepAliveInterval".to_string())
            .or_insert_with(|| json!(15));
    }

    // TLS fragmentation: the entry hop dials the device socket directly, so it
    // must be handed over to the fragment outbound (except QUIC/UDP Hysteria2).
    let built_proto = outbound
        .get("protocol")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_ascii_lowercase();
    let is_hy2 = entry_spec.protocol == ProxyProtocol::Hysteria2
        || built_proto == "hysteria"
        || built_proto == "hysteria2";
    if options.tls_fragment_enabled && !is_hy2 {
        let sec = outbound
            .get("streamSettings")
            .and_then(|s| s.get("security"))
            .and_then(Value::as_str)
            .unwrap_or("");
        let uses_tls = entry_spec.tls_enabled
            || entry_spec.reality_public_key.is_some()
            || entry_spec
                .sni
                .as_deref()
                .map(|s| !s.trim().is_empty())
                .unwrap_or(false)
            || sec.eq_ignore_ascii_case("tls")
            || sec.eq_ignore_ascii_case("reality");
        if uses_tls {
            set_dialer_proxy(&mut outbound, FRAGMENT_TAG);
        }
    }

    Ok(outbound)
}

/// Resolves the exit outbound for an Xray chain and chains it to the entry hop.
fn build_exit_outbound(
    exit_spec: &ProxyOutboundSpec,
    options: &XrayBuildOptionsDto,
) -> Result<Value, String> {
    let mut outbound = if exit_spec.protocol == ProxyProtocol::RawXray {
        if !has_raw_json(&exit_spec.raw_full_config_json) {
            return Err("Raw Xray configuration JSON is missing".to_string());
        }
        let raw = exit_spec.raw_full_config_json.as_deref().unwrap_or("[]");
        // `extract_primary_raw_proxy_outbound` never attaches mux for Vision / Hy2.
        extract_primary_raw_proxy_outbound(raw, options)?
    } else {
        proxy_outbound(exit_spec, options)?
    };

    if !outbound.is_object() {
        return Err("exit outbound is not a JSON object".to_string());
    }
    if let Some(map) = outbound.as_object_mut() {
        map.insert("tag".to_string(), Value::String(EXIT_TAG.to_string()));
    }
    let built_proto = outbound
        .get("protocol")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_ascii_lowercase();
    if built_proto == "wireguard" || exit_spec.protocol == ProxyProtocol::Wireguard {
        return Err(
            "WireGuard cannot be used as an Xray chain exit hop (cannot route through entry-proxy)"
                .to_string(),
        );
    }
    // Xray rejects Hysteria2 udpHop behind dialerProxy ("udphop requires being at the outermost level").
    if built_proto == "hysteria"
        || built_proto == "hysteria2"
        || exit_spec.protocol == ProxyProtocol::Hysteria2
    {
        if let Some(quic_params) = outbound
            .get_mut("streamSettings")
            .and_then(|s| s.get_mut("finalmask"))
            .and_then(|f| f.get_mut("quicParams"))
            .and_then(Value::as_object_mut)
        {
            quic_params.remove("udpHop");
        }
        if let Some(hy_settings) = outbound
            .get_mut("streamSettings")
            .and_then(|s| s.get_mut("hysteriaSettings"))
            .and_then(Value::as_object_mut)
        {
            hy_settings.remove("udphop");
            hy_settings.remove("udpHop");
        }
    }
    set_dialer_proxy(&mut outbound, ENTRY_TAG);

    Ok(outbound)
}

/// Builds an Xray config where `proxy` (exit) is reached through `entry-proxy`.
pub fn build_xray_chain_config(
    entry_spec: &ProxyOutboundSpec,
    exit_spec: &ProxyOutboundSpec,
    options: &XrayBuildOptionsDto,
) -> Result<String, String> {
    crate::xray_config::validate_proxy_credentials(options)?;
    let entry_outbound = build_entry_outbound(entry_spec, options)?;
    let exit_outbound = build_exit_outbound(exit_spec, options)?;

    let mut root: Map<String, Value> = build_standard_config(entry_spec, options)?;

    // Collect the outbounds, keeping `proxy` first so routing / sniffing pick it up.
    let mut outbounds: Vec<Value> = vec![exit_outbound];
    outbounds.push(entry_outbound.clone());
    outbounds.push(dns_outbound());
    outbounds.push(direct_outbound());
    outbounds.push(block_outbound());

    let needs_fragment = options.tls_fragment_enabled
        || outbounds
            .iter()
            .any(|o| dialer_proxy_of(o).as_deref() == Some(FRAGMENT_TAG));
    if needs_fragment {
        outbounds.push(fragment_outbound(options));
    }

    root.insert("outbounds".to_string(), Value::Array(outbounds));
    if !options.geo_files_available {
        strip_geo_rules_from_config(&mut root);
    }

    normalize_xray_json_finish(root)
}

/// Parses the base sing-box shell, falling back to a minimal skeleton.
fn build_singbox_base(
    exit_spec: &ProxyOutboundSpec,
    options: &SingBoxBuildOptionsDto,
) -> Result<Map<String, Value>, String> {
    let mut shell_spec = exit_spec.clone();
    // A raw spec would make the shell builder recurse; keep a plain shell instead.
    if shell_spec.protocol == ProxyProtocol::RawSingbox {
        shell_spec.protocol = ProxyProtocol::Vless;
        shell_spec.raw_full_config_json = None;
    }

    let built = build_singbox_config(&shell_spec, options)?;
    let parsed: Value = serde_json::from_str(&built)
        .map_err(|e| format!("failed to parse sing-box shell config: {e}"))?;

    match parsed {
        Value::Object(map) => Ok(map),
        _ => Err("sing-box shell config is not a JSON object".to_string()),
    }
}

/// Builds a sing-box config where `proxy-out` (exit) is reached through `entry-proxy`.
pub fn build_singbox_chain_config(
    entry_spec: &ProxyOutboundSpec,
    exit_spec: &ProxyOutboundSpec,
    options: &SingBoxBuildOptionsDto,
) -> Result<String, String> {
    let mut root = build_singbox_base(exit_spec, options)?;
    let mut endpoints: Vec<Value> = Vec::new();
    let mut outbounds: Vec<Value> = Vec::new();

    if exit_spec.protocol == ProxyProtocol::Wireguard {
        endpoints.push(build_wireguard_endpoint(
            exit_spec,
            EXIT_TAG_SINGBOX,
            Some(ENTRY_TAG),
        ));
    } else {
        let mut exit_outbound = build_proxy_outbound_with_tag(exit_spec, options, EXIT_TAG_SINGBOX);
        if !exit_outbound.is_object() {
            return Err("exit outbound is not a JSON object".to_string());
        }
        if let Some(map) = exit_outbound.as_object_mut() {
            map.insert(
                "tag".to_string(),
                Value::String(EXIT_TAG_SINGBOX.to_string()),
            );
            map.insert("detour".to_string(), Value::String(ENTRY_TAG.to_string()));
        }
        outbounds.push(exit_outbound);
    }

    if entry_spec.protocol == ProxyProtocol::Wireguard {
        endpoints.push(build_wireguard_endpoint(entry_spec, ENTRY_TAG, None));
    } else {
        if entry_spec.protocol == ProxyProtocol::Hysteria2
            && entry_spec.insecure
            && entry_spec
                .hy2_pin_sha256
                .as_deref()
                .map(|s| !s.trim().is_empty())
                .unwrap_or(false)
        {
            return Err(
                "sing-box не поддерживает leaf-пиннинг сертификата pinSHA256. Используйте ядро Xray для входного узла."
                    .to_string(),
            );
        }
        let mut entry_outbound = build_proxy_outbound_with_tag(entry_spec, options, ENTRY_TAG);
        if !entry_outbound.is_object() {
            return Err("entry outbound is not a JSON object".to_string());
        }
        if let Some(map) = entry_outbound.as_object_mut() {
            map.remove("detour");
        }
        outbounds.push(entry_outbound);
    }

    outbounds.push(json!({ "type": "direct", "tag": "direct-out" }));
    outbounds.push(json!({ "type": "block", "tag": "block-out" }));

    if endpoints.is_empty() {
        root.remove("endpoints");
    } else {
        root.insert("endpoints".to_string(), Value::Array(endpoints));
    }
    root.insert("outbounds".to_string(), Value::Array(outbounds));

    serde_json::to_string_pretty(&Value::Object(root))
        .map_err(|e| format!("failed to serialize sing-box chain config: {e}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ensure_nested_creates_objects() {
        let mut root = Map::new();
        ensure_nested(&mut root, &["streamSettings", "sockopt"]).insert(
            "dialerProxy".to_string(),
            Value::String("fragment".to_string()),
        );
        assert!(root["streamSettings"]["sockopt"]["dialerProxy"].is_string());
    }

    #[test]
    fn set_dialer_proxy_preserves_siblings() {
        let mut outbound = json!({
            "protocol": "vless",
            "streamSettings": { "network": "tcp", "sockopt": { "keepAlive": 30 } }
        });
        set_dialer_proxy(&mut outbound, "entry-proxy");
        let ss = outbound["streamSettings"].as_object().unwrap();
        assert_eq!(ss["network"], "tcp");
        assert_eq!(ss["sockopt"]["keepAlive"], 30);
        assert_eq!(ss["sockopt"]["dialerProxy"], "entry-proxy");
    }

    #[test]
    fn has_raw_json_detects_payloads() {
        assert!(has_raw_json(&Some(
            "[{\"protocol\":\"vless\"}]".to_string()
        )));
        assert!(!has_raw_json(&Some("   ".to_string())));
        assert!(!has_raw_json(&None));
    }
}
