use crate::model::{ProxyOutboundSpec, ProxyProtocol, RoutingRuleDto, XrayBuildOptionsDto};
use serde_json::{json, Map, Value};
use std::collections::BTreeMap;

const DNS_OUT_TAG: &str = "dns-out";
const DNS_INTERNAL_TAG: &str = "dns-internal";
const SOCKS_IN_TAG: &str = "socks-in";
const TUN_IN_TAG: &str = "tun-in";

const EXPLICIT_PRIVATE_CIDRS: &[&str] = &[
    "10.0.0.0/8",
    "172.16.0.0/12",
    "192.168.0.0/16",
    "127.0.0.0/8",
    "169.254.0.0/16",
    "fc00::/7",
    "fe80::/10",
];

fn utility_protocols() -> &'static [&'static str] {
    &["direct", "freedom", "blackhole", "dns"]
}

fn is_utility_protocol(proto: &str) -> bool {
    utility_protocols().contains(&proto)
}

fn protocol_of(obj: &Map<String, Value>) -> String {
    obj.get("protocol")
        .and_then(|v| v.as_str())
        .map(|s| s.trim().to_lowercase())
        .unwrap_or_default()
}

fn tag_of(obj: &Map<String, Value>) -> String {
    obj.get("tag")
        .and_then(|v| v.as_str())
        .map(|s| s.trim().to_string())
        .unwrap_or_default()
}

fn mux_object() -> Value {
    json!({
        "enabled": true,
        "concurrency": 8,
        "xudpConcurrency": 16,
        "xudpProxyUDP443": "reject",
    })
}

pub(crate) fn dns_outbound() -> Value {
    json!({
        "protocol": "dns",
        "tag": DNS_OUT_TAG,
    })
}

pub(crate) fn direct_outbound() -> Value {
    json!({
        "protocol": "freedom",
        "tag": "direct",
    })
}

pub(crate) fn block_outbound() -> Value {
    json!({
        "protocol": "blackhole",
        "tag": "block",
    })
}

fn dns_routing_rule() -> Value {
    json!({
        "type": "field",
        "inboundTag": [SOCKS_IN_TAG, TUN_IN_TAG],
        "port": 53,
        "outboundTag": DNS_OUT_TAG,
    })
}

fn dns_internal_routing_rule(proxy_tag: &str) -> Value {
    json!({
        "type": "field",
        "inboundTag": [DNS_INTERNAL_TAG],
        "outboundTag": proxy_tag,
    })
}

fn quic_block_rule_xray() -> Value {
    json!({
        "type": "field",
        "network": "udp",
        "port": 443,
        "outboundTag": "block",
    })
}

fn is_dns_internal_rule(obj: &Map<String, Value>) -> bool {
    obj.get("inboundTag")
        .and_then(|v| v.as_array())
        .map(|a| a.iter().any(|e| e.as_str() == Some(DNS_INTERNAL_TAG)))
        .unwrap_or(false)
}

fn primary_proxy_tag(root: &Map<String, Value>) -> String {
    root.get("outbounds")
        .and_then(Value::as_array)
        .and_then(|arr| {
            arr.iter()
                .filter_map(Value::as_object)
                .find(|o| !is_utility_protocol(&protocol_of(o)))
                .map(tag_of)
                .filter(|t| !t.is_empty())
        })
        .unwrap_or_else(|| "proxy".to_string())
}

fn sniffing() -> Value {
    json!({
        "enabled": true,
        "destOverride": ["http", "tls", "quic", "fakedns"],
    })
}

fn socks_inbound(options: &XrayBuildOptionsDto) -> Value {
    let port = if options.socks_port > 0 {
        options.socks_port
    } else {
        10808
    };
    let mut settings = Map::new();
    settings.insert("udp".to_string(), json!(true));
    if let (Some(u), Some(p)) = (
        non_blank(&options.socks_username),
        non_blank(&options.socks_password),
    ) {
        settings.insert("auth".to_string(), json!("password"));
        settings.insert("accounts".to_string(), json!([{ "user": u, "pass": p }]));
    } else {
        settings.insert("auth".to_string(), json!("noauth"));
    }
    json!({
        "tag": SOCKS_IN_TAG,
        "listen": "127.0.0.1",
        "port": port,
        "protocol": "socks",
        "settings": Value::Object(settings),
        "sniffing": sniffing(),
    })
}

fn http_inbound(options: &XrayBuildOptionsDto) -> Value {
    let port = if options.http_port > 0 {
        options.http_port
    } else {
        10809
    };
    let mut obj = Map::new();
    obj.insert("tag".to_string(), json!("http-in"));
    obj.insert("listen".to_string(), json!("127.0.0.1"));
    obj.insert("port".to_string(), json!(port));
    obj.insert("protocol".to_string(), json!("http"));
    if let (Some(u), Some(p)) = (
        non_blank(&options.http_username),
        non_blank(&options.http_password),
    ) {
        obj.insert(
            "settings".to_string(),
            json!({ "accounts": [{ "user": u, "pass": p }] }),
        );
    }
    obj.insert("sniffing".to_string(), sniffing());
    Value::Object(obj)
}

pub(crate) fn fragment_outbound(options: &XrayBuildOptionsDto) -> Value {
    json!({
        "protocol": "freedom",
        "tag": "fragment",
        "settings": {
            "fragment": {
                "packets": options.fragment_packets,
                "length": options.fragment_length,
                "interval": options.fragment_interval,
            },
            "domainStrategy": "AsIs",
        },
    })
}

fn is_dns53_rule(obj: &Map<String, Value>) -> bool {
    let tags: Vec<&str> = obj
        .get("inboundTag")
        .and_then(|v| v.as_array())
        .map(|a| a.iter().filter_map(|e| e.as_str()).collect())
        .unwrap_or_default();
    if !tags.contains(&SOCKS_IN_TAG) && !tags.contains(&TUN_IN_TAG) {
        return false;
    }
    let port_str = match obj.get("port") {
        Some(Value::String(s)) => Some(s.clone()),
        Some(Value::Number(n)) => Some(n.to_string()),
        Some(Value::Array(a)) => a
            .first()
            .map(|v| match v {
                Value::String(s) => s.clone(),
                Value::Number(n) => n.to_string(),
                _ => String::new(),
            })
            .filter(|s| !s.is_empty()),
        _ => None,
    };
    port_str.map(|s| s.trim().to_string()).as_deref() == Some("53")
}

fn is_geo_rule_token(elem: &Value) -> bool {
    let s = match elem.as_str() {
        Some(s) => s.trim().to_lowercase(),
        None => return false,
    };
    s.starts_with("geoip:") || s.starts_with("geosite:") || s.starts_with("ext:")
}

fn outbound_address(obj: &Map<String, Value>) -> Option<String> {
    fn first_address(arr: Option<&Value>) -> Option<String> {
        let first = arr?.as_array()?.first()?;
        let first = first.as_object()?;
        let addr = first.get("address")?.as_str()?.trim();
        if addr.is_empty() {
            None
        } else {
            Some(addr.to_string())
        }
    }
    let settings = obj.get("settings")?.as_object()?;
    first_address(settings.get("vnext"))
        .or_else(|| first_address(settings.get("servers")))
        .or_else(|| {
            let addr = settings.get("address")?.as_str()?.trim();
            if addr.is_empty() {
                None
            } else {
                Some(addr.to_string())
            }
        })
}

fn sanitize_routing_rule(elem: &Value) -> Option<Value> {
    let rule = match elem.as_object() {
        Some(r) => r,
        None => return Some(elem.clone()),
    };
    let mut mutable = rule.clone();
    let mut stripped_any = false;
    let had_addr_matcher = ["domain", "domains", "ip"].iter().any(|k| {
        rule.get(*k)
            .and_then(|v| v.as_array())
            .map(|a| !a.is_empty())
            .unwrap_or(false)
    });

    for key in ["domain", "domains", "ip"] {
        let arr = match rule.get(key).and_then(|v| v.as_array()) {
            Some(a) => a,
            None => continue,
        };
        let remaining: Vec<Value> = arr
            .iter()
            .filter(|e| !is_geo_rule_token(e))
            .cloned()
            .collect();
        if remaining.len() != arr.len() {
            stripped_any = true;
            if remaining.is_empty() {
                mutable.remove(key);
            } else {
                mutable.insert(key.to_string(), Value::Array(remaining));
            }
        }
    }

    if !stripped_any {
        return Some(elem.clone());
    }

    let has_remaining_addr_matcher = ["domain", "domains", "ip"].iter().any(|k| {
        mutable
            .get(*k)
            .and_then(|v| v.as_array())
            .map(|a| !a.is_empty())
            .unwrap_or(false)
    });

    if has_remaining_addr_matcher {
        return Some(Value::Object(mutable));
    }

    // Never turn a stripped geo rule (e.g. {"domain":["geosite:ru"],"network":"tcp,udp","outboundTag":"direct"})
    // into a broad catch-all rule that leaks all traffic direct.
    if had_addr_matcher {
        let has_specific_non_addr =
            ["source", "user", "protocol", "attrs"]
                .iter()
                .any(|k| match mutable.get(*k) {
                    None => false,
                    Some(Value::Array(a)) => !a.is_empty(),
                    Some(Value::Object(_)) => true,
                    Some(v) => v.as_str().map(|s| !s.trim().is_empty()).unwrap_or(false),
                });
        if !has_specific_non_addr {
            return None;
        }
    }

    Some(Value::Object(mutable))
}

pub(crate) fn strip_geo_rules_from_config(root: &mut Map<String, Value>) {
    if let Some(routing_obj) = root.get("routing").and_then(|v| v.as_object()) {
        let mut mutable_routing = routing_obj.clone();
        if let Some(rules) = routing_obj.get("rules").and_then(|v| v.as_array()) {
            let filtered: Vec<Value> = rules.iter().filter_map(sanitize_routing_rule).collect();
            mutable_routing.insert("rules".to_string(), Value::Array(filtered));
        }
        root.insert("routing".to_string(), Value::Object(mutable_routing));
    }

    if let Some(dns_obj) = root.get("dns").and_then(|v| v.as_object()) {
        if let Some(servers) = dns_obj.get("servers").and_then(|v| v.as_array()) {
            let mut sanitized: Vec<Value> = Vec::with_capacity(servers.len());
            for elem in servers {
                let srv = match elem.as_object() {
                    Some(s) => s,
                    None => {
                        sanitized.push(elem.clone());
                        continue;
                    }
                };
                let domains = match srv.get("domains").and_then(|v| v.as_array()) {
                    Some(d) => d,
                    None => {
                        sanitized.push(elem.clone());
                        continue;
                    }
                };
                let non_geo: Vec<&Value> =
                    domains.iter().filter(|d| !is_geo_rule_token(d)).collect();
                if non_geo.is_empty() && !domains.is_empty() {
                    continue;
                } else if non_geo.len() != domains.len() {
                    let mut copy = srv.clone();
                    copy.insert(
                        "domains".to_string(),
                        Value::Array(non_geo.into_iter().cloned().collect()),
                    );
                    sanitized.push(Value::Object(copy));
                } else {
                    sanitized.push(elem.clone());
                }
            }
            let mut dns_copy = dns_obj.clone();
            if sanitized.is_empty() && !servers.is_empty() {
                sanitized.push(json!("https://1.1.1.1/dns-query"));
                sanitized.push(json!("tcp://8.8.8.8"));
            }
            dns_copy.insert("servers".to_string(), Value::Array(sanitized));
            root.insert("dns".to_string(), Value::Object(dns_copy));
        }
    }
}

fn is_valid_xray_dns_address(raw: &str) -> bool {
    let value = raw.trim();
    if value.is_empty() {
        return false;
    }
    // Reject localhost and +local schemes to prevent direct ISP/TSPU DNS leaks.
    if value.eq_ignore_ascii_case("localhost") {
        return false;
    }
    if value.eq_ignore_ascii_case("fakedns") {
        return true;
    }
    if let Ok(ip) = value.parse::<std::net::IpAddr>() {
        return !ip.is_loopback() && !ip.is_unspecified();
    }
    if let Ok(parsed) = url::Url::parse(value) {
        let scheme = parsed.scheme().to_ascii_lowercase();
        // Only allow remote dispatcher-routed schemes supported by Xray-core v1.260327.0.
        // Rejects *+local (direct leak) as well as tls:// and quic:// (unsupported in Xray NewServer).
        let supported = matches!(scheme.as_str(), "https" | "h2c" | "tcp" | "udp");
        return supported && parsed.host_str().map(|h| !h.is_empty()).unwrap_or(false);
    }
    false
}

fn resolve_xray_preset_url(preset: &str) -> Option<&'static str> {
    match preset.trim().to_ascii_uppercase().as_str() {
        "CLOUDFLARE_DOH" | "CLOUDFLARE_DOQ" => Some("https://cloudflare-dns.com/dns-query"),
        "GOOGLE_DOH" => Some("https://dns.google/dns-query"),
        "QUAD9_DOH" => Some("https://dns.quad9.net/dns-query"),
        "ADGUARD_DOH" | "ADGUARD_DOQ" => Some("https://dns.adguard-dns.com/dns-query"),
        _ => None,
    }
}

fn dns_servers_array(options: &XrayBuildOptionsDto) -> Value {
    let mut servers: Vec<Value> = Vec::with_capacity(3);
    if options.fake_dns_enabled {
        servers.push(json!("fakedns"));
    }
    let preset_upper = options.dns_preset.trim().to_ascii_uppercase();
    let custom = options.custom_dns_url.trim();
    if let Some(preset_url) = resolve_xray_preset_url(&preset_upper) {
        servers.push(json!(preset_url));
        servers.push(json!("tcp://8.8.8.8"));
    } else if (options.custom_dns_enabled || preset_upper == "CUSTOM")
        && is_valid_xray_dns_address(custom)
    {
        servers.push(json!(custom.to_string()));
        servers.push(json!("tcp://8.8.8.8"));
    } else {
        servers.push(json!("https://1.1.1.1/dns-query"));
        servers.push(json!("tcp://8.8.8.8"));
    }
    Value::Array(servers)
}

fn xray_query_strategy(ip_type: &str) -> &'static str {
    match ip_type.trim().to_uppercase().as_str() {
        "IPV4" => "UseIPv4",
        "IPV4_IPV6" => "UseIP",
        "IPV6" => "UseIPv6",
        _ => "UseIPv4",
    }
}

fn normalize_dns_object(
    existing: Option<&Map<String, Value>>,
    options: &XrayBuildOptionsDto,
) -> Value {
    let mut dns_map: Map<String, Value> = existing.cloned().unwrap_or_default();
    // Remove clientIp to prevent EDNS Client Subnet geo-leaks in raw configs.
    dns_map.remove("clientIp");
    dns_map.insert("tag".to_string(), json!(DNS_INTERNAL_TAG));
    dns_map.insert("servers".to_string(), dns_servers_array(options));
    dns_map.insert(
        "queryStrategy".to_string(),
        json!(xray_query_strategy(&options.ip_type)),
    );

    let mut merged_hosts: Map<String, Value> = dns_map
        .get("hosts")
        .and_then(|v| v.as_object())
        .cloned()
        .unwrap_or_default();
    for (host, ip) in options.pre_resolved_hosts.iter() {
        if !host.trim().is_empty() && !ip.trim().is_empty() {
            merged_hosts.insert(host.trim().to_string(), json!(ip.trim()));
        }
    }
    if merged_hosts.is_empty() {
        dns_map.remove("hosts");
    } else {
        dns_map.insert("hosts".to_string(), Value::Object(merged_hosts));
    }
    Value::Object(dns_map)
}

fn build_dns(options: &XrayBuildOptionsDto) -> Value {
    let mut dns = Map::new();
    dns.insert("tag".to_string(), json!(DNS_INTERNAL_TAG));
    dns.insert("servers".to_string(), dns_servers_array(options));
    dns.insert(
        "queryStrategy".to_string(),
        json!(xray_query_strategy(&options.ip_type)),
    );
    let mut hosts: Map<String, Value> = Map::new();
    for (host, ip) in options.pre_resolved_hosts.iter() {
        if !host.trim().is_empty() && !ip.trim().is_empty() {
            hosts.insert(host.trim().to_string(), json!(ip.trim()));
        }
    }
    if !hosts.is_empty() {
        dns.insert("hosts".to_string(), Value::Object(hosts));
    }
    Value::Object(dns)
}

pub fn is_xray_mux_supported(spec: &ProxyOutboundSpec) -> bool {
    if spec.protocol == ProxyProtocol::Hysteria2 {
        return false;
    }
    if spec.protocol == ProxyProtocol::Vless {
        if let Some(flow) = spec.flow.as_deref() {
            if !flow.trim().is_empty() {
                return false;
            }
        }
    }
    matches!(
        spec.protocol,
        ProxyProtocol::Vless
            | ProxyProtocol::Vmess
            | ProxyProtocol::Trojan
            | ProxyProtocol::Shadowsocks
            | ProxyProtocol::RawXray
    )
}

pub fn is_mux_supported_raw_outbound(obj: &Map<String, Value>) -> bool {
    let p = protocol_of(obj);
    if p == "hysteria2" || p == "hysteria" {
        return false;
    }
    let settings = match obj.get("settings").and_then(|v| v.as_object()) {
        Some(s) => s,
        None => return true,
    };
    let vnext = match settings
        .get("vnext")
        .and_then(|v| v.as_array())
        .and_then(|a| a.first())
        .and_then(|v| v.as_object())
    {
        Some(v) => v,
        None => return true,
    };
    let users = match vnext
        .get("users")
        .and_then(|v| v.as_array())
        .and_then(|a| a.first())
        .and_then(|v| v.as_object())
    {
        Some(u) => u,
        None => return true,
    };
    match users.get("flow").and_then(|v| v.as_str()) {
        Some(flow) => flow.trim().is_empty(),
        None => true,
    }
}

pub fn extract_proxy_host(raw_json: &str) -> Option<String> {
    let root: Value = serde_json::from_str(raw_json).ok()?;
    let outbounds = root.get("outbounds")?.as_array()?;
    let candidates: Vec<&Map<String, Value>> = outbounds
        .iter()
        .filter_map(|v| v.as_object())
        .filter(|o| !is_utility_protocol(&protocol_of(o)))
        .collect();
    candidates
        .iter()
        .copied()
        .find(|o| tag_of(o) == "entry-proxy")
        .or_else(|| candidates.into_iter().next())
        .and_then(outbound_address)
}

pub(crate) fn extract_primary_raw_proxy_outbound(
    raw_json: &str,
    options: &XrayBuildOptionsDto,
) -> Result<Value, String> {
    let root: Value =
        serde_json::from_str(raw_json).map_err(|e| format!("Invalid raw Xray JSON: {e}"))?;
    let mut outbound_map: Map<String, Value> = match root {
        Value::Object(mut obj) => {
            if let Some(arr) = obj.get("outbounds").and_then(Value::as_array) {
                arr.iter()
                    .filter_map(Value::as_object)
                    .find(|o| !is_utility_protocol(&protocol_of(o)))
                    .cloned()
                    .ok_or_else(|| "Raw Xray JSON has no proxy outbound".to_string())?
            } else if !protocol_of(&obj).is_empty() && !is_utility_protocol(&protocol_of(&obj)) {
                obj.remove("remarks");
                obj
            } else {
                return Err("Raw Xray JSON has no proxy outbound".to_string());
            }
        }
        Value::Array(arr) => {
            let first_obj = arr
                .iter()
                .filter_map(Value::as_object)
                .next()
                .ok_or_else(|| "Raw Xray JSON array is empty".to_string())?;
            if let Some(inner) = first_obj.get("outbounds").and_then(Value::as_array) {
                inner
                    .iter()
                    .filter_map(Value::as_object)
                    .find(|o| !is_utility_protocol(&protocol_of(o)))
                    .cloned()
                    .ok_or_else(|| "Raw Xray JSON array has no proxy outbound".to_string())?
            } else if !is_utility_protocol(&protocol_of(first_obj)) {
                first_obj.clone()
            } else {
                return Err("Raw Xray JSON array has no proxy outbound".to_string());
            }
        }
        _ => return Err("Raw Xray JSON must be an object or array".to_string()),
    };

    if options.mux_enabled && is_mux_supported_raw_outbound(&outbound_map) {
        outbound_map.insert("mux".to_string(), mux_object());
    } else if !is_mux_supported_raw_outbound(&outbound_map) {
        outbound_map.remove("mux");
    }
    validate_and_sanitize_raw_tls_settings(&mut outbound_map)?;
    Ok(Value::Object(outbound_map))
}

fn validate_and_sanitize_raw_tls_settings(outbound: &mut Map<String, Value>) -> Result<(), String> {
    let Some(ss) = outbound
        .get_mut("streamSettings")
        .and_then(Value::as_object_mut)
    else {
        return Ok(());
    };
    let Some(tls) = ss.get_mut("tlsSettings").and_then(Value::as_object_mut) else {
        return Ok(());
    };
    let allow_insecure = tls
        .get("allowInsecure")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    if !allow_insecure {
        return Ok(());
    }
    let has_pcs = tls
        .get("pinnedPeerCertSha256")
        .and_then(Value::as_str)
        .is_some_and(|s| !s.trim().is_empty());
    let has_vcn = tls
        .get("verifyPeerCertByName")
        .and_then(Value::as_str)
        .is_some_and(|s| !s.trim().is_empty());
    if has_pcs || has_vcn {
        tls.remove("allowInsecure");
        Ok(())
    } else {
        Err("Узел использует allowInsecure=true без pinnedPeerCertSha256/verifyPeerCertByName, что не поддерживается в Xray 26.3.27 (после 01.06.2026).".to_string())
    }
}

pub fn inject_pre_resolved_hosts(config_json: &str, hosts: &BTreeMap<String, String>) -> String {
    if hosts.is_empty() {
        return config_json.to_string();
    }
    let mut root: Map<String, Value> = match serde_json::from_str::<Value>(config_json) {
        Ok(Value::Object(m)) => m,
        _ => return config_json.to_string(),
    };
    let mut dns_map: Map<String, Value> = root
        .get("dns")
        .and_then(|v| v.as_object())
        .cloned()
        .unwrap_or_default();
    let mut merged_hosts: Map<String, Value> = dns_map
        .get("hosts")
        .and_then(|v| v.as_object())
        .cloned()
        .unwrap_or_default();
    for (host, ip) in hosts.iter() {
        if !host.trim().is_empty() && !ip.trim().is_empty() {
            merged_hosts.insert(host.trim().to_string(), json!(ip.trim()));
        }
    }
    if !merged_hosts.is_empty() {
        dns_map.insert("hosts".to_string(), Value::Object(merged_hosts));
    }
    root.insert("dns".to_string(), Value::Object(dns_map));
    serde_json::to_string(&Value::Object(root)).unwrap_or_else(|_| config_json.to_string())
}

pub fn normalize_xray_json(raw: &str, options: &XrayBuildOptionsDto) -> Result<String, String> {
    let mut root: Map<String, Value> = match serde_json::from_str::<Value>(raw) {
        Ok(Value::Object(m)) => m,
        _ => return Err("Invalid Xray configuration JSON".to_string()),
    };

    // 1. Strip subscription metadata keys unsupported by Xray-core.
    for meta_key in [
        "remarks",
        "remark",
        "id",
        "name",
        "ps",
        "title",
        "description",
        "version",
        "sub",
        "group",
        "__meta__",
    ] {
        root.remove(meta_key);
    }

    // 2. Replace pre-existing inbounds with clean local loopback SOCKS5 (+ optional HTTP),
    //    preserving only loopback-bound dokodemo-door (e.g. local dns-in).
    let existing_inbounds: Vec<Map<String, Value>> = root
        .get("inbounds")
        .and_then(|v| v.as_array())
        .map(|a| a.iter())
        .into_iter()
        .flatten()
        .filter_map(|v| v.as_object().cloned())
        .collect();
    let preserved_inbounds: Vec<Map<String, Value>> = existing_inbounds
        .into_iter()
        .filter(|obj| {
            let proto = protocol_of(obj);
            let listen = obj
                .get("listen")
                .and_then(|v| v.as_str())
                .map(|s| s.trim())
                .unwrap_or("");
            let port = obj
                .get("port")
                .and_then(|v| v.as_i64())
                .map(|p| p as i32)
                .or_else(|| {
                    obj.get("port")
                        .and_then(|v| v.as_str())
                        .and_then(|s| s.trim().parse::<i32>().ok())
                });
            proto == "dokodemo-door"
                && (listen == "127.0.0.1" || listen == "::1")
                && port != Some(options.socks_port)
                && port != Some(options.http_port)
        })
        .collect();
    let mut clean_inbounds: Vec<Value> = Vec::new();
    if options.enable_socks_inbound {
        clean_inbounds.push(socks_inbound(options));
    }
    if options.enable_http_inbound {
        clean_inbounds.push(http_inbound(options));
    }
    clean_inbounds.extend(preserved_inbounds.into_iter().map(Value::Object));
    root.insert("inbounds".to_string(), Value::Array(clean_inbounds));

    // 3. Keep proxy outbounds first; ensure dns-out & direct exist.
    let existing_outbounds: Vec<Map<String, Value>> = root
        .get("outbounds")
        .and_then(|v| v.as_array())
        .map(|a| a.iter())
        .into_iter()
        .flatten()
        .filter_map(|v| v.as_object().cloned())
        .collect();
    let mut proxy_outbounds: Vec<Map<String, Value>> = existing_outbounds
        .iter()
        .filter(|o| !is_utility_protocol(&protocol_of(o)))
        .cloned()
        .collect();
    for o in &mut proxy_outbounds {
        validate_and_sanitize_raw_tls_settings(o)?;
    }
    let utility_outbounds: Vec<Map<String, Value>> = existing_outbounds
        .into_iter()
        .filter(|o| is_utility_protocol(&protocol_of(o)))
        .collect();
    if options.mux_enabled
        && !proxy_outbounds.is_empty()
        && is_mux_supported_raw_outbound(&proxy_outbounds[0])
    {
        let mut first = proxy_outbounds[0].clone();
        first.insert("mux".to_string(), mux_object());
        proxy_outbounds[0] = first;
    }
    let mut ordered_outbounds: Vec<Value> = proxy_outbounds
        .iter()
        .cloned()
        .map(Value::Object)
        .chain(utility_outbounds.into_iter().map(Value::Object))
        .collect();
    if !ordered_outbounds.iter().any(|o| {
        o.as_object()
            .map(|m| tag_of(m) == DNS_OUT_TAG)
            .unwrap_or(false)
    }) {
        let insert_idx = proxy_outbounds.len().min(ordered_outbounds.len());
        ordered_outbounds.insert(insert_idx, dns_outbound());
    }
    if !ordered_outbounds.iter().any(|o| {
        o.as_object()
            .map(|m| tag_of(m) == "direct")
            .unwrap_or(false)
    }) {
        ordered_outbounds.push(direct_outbound());
    }
    if !ordered_outbounds
        .iter()
        .any(|o| o.as_object().map(|m| tag_of(m) == "block").unwrap_or(false))
    {
        ordered_outbounds.push(block_outbound());
    }
    root.insert("outbounds".to_string(), Value::Array(ordered_outbounds));

    // 4. Ensure info logs, stats object, and policy counters.
    let mut log_map: Map<String, Value> = root
        .get("log")
        .and_then(|v| v.as_object())
        .cloned()
        .unwrap_or_default();
    log_map.insert("loglevel".to_string(), json!("info"));
    root.insert("log".to_string(), Value::Object(log_map));

    if !root.contains_key("stats") {
        root.insert("stats".to_string(), json!({}));
    }
    let mut policy: Map<String, Value> = root
        .get("policy")
        .and_then(|v| v.as_object())
        .cloned()
        .unwrap_or_default();
    let mut system: Map<String, Value> = policy
        .get("system")
        .and_then(|v| v.as_object())
        .cloned()
        .unwrap_or_default();
    system.insert("statsOutboundUplink".to_string(), json!(true));
    system.insert("statsOutboundDownlink".to_string(), json!(true));
    policy.insert("system".to_string(), Value::Object(system));
    root.insert("policy".to_string(), Value::Object(policy));

    // 5. Normalize DNS section.
    let dns_normalized = normalize_dns_object(root.get("dns").and_then(|v| v.as_object()), options);
    root.insert("dns".to_string(), dns_normalized);

    // 6. Strip geo matchers when geoip.dat / geosite.dat are absent.
    if !options.geo_files_available {
        strip_geo_rules_from_config(&mut root);
    }

    // 6a. Optional Vela routing overlay on top of raw Xray JSON.
    if options.apply_routing_to_raw_json {
        let primary_tag = primary_proxy_tag(&root);
        let mut overlay = build_vela_overlay_rules_xray(options);
        for r in &mut overlay {
            if let Some(m) = r.as_object_mut() {
                if m.get("outboundTag").and_then(Value::as_str) == Some("proxy") {
                    m.insert("outboundTag".to_string(), json!(primary_tag));
                }
            }
        }
        if !overlay.is_empty() {
            let mut routing = root
                .get("routing")
                .and_then(Value::as_object)
                .cloned()
                .unwrap_or_default();
            let existing_rules = routing
                .get("rules")
                .and_then(Value::as_array)
                .cloned()
                .unwrap_or_default();
            let mut merged = overlay;
            merged.extend(existing_rules);
            routing.insert("rules".to_string(), Value::Array(merged));
            root.insert("routing".to_string(), Value::Object(routing));
        }
    }

    // 6b. In IPv4-only mode, block trapped ::/0 IPv6 traffic BEFORE any catch-all proxy rule.
    //     Also apply QUIC (UDP 443) block rule for non-Hysteria2 nodes when requested.
    let first_proxy_is_hy2 = root
        .get("outbounds")
        .and_then(Value::as_array)
        .and_then(|arr| {
            arr.iter()
                .filter_map(Value::as_object)
                .find(|o| !is_utility_protocol(&protocol_of(o)))
        })
        .map(|o| {
            let p = protocol_of(o);
            p == "hysteria2" || p == "hysteria"
        })
        .unwrap_or(false);
    let need_ipv6_block = options.ip_type.trim().eq_ignore_ascii_case("IPV4");
    let need_quic_block = options.block_quic_enabled && !first_proxy_is_hy2;
    if need_ipv6_block || need_quic_block {
        let mut routing = root
            .get("routing")
            .and_then(Value::as_object)
            .cloned()
            .unwrap_or_default();
        let mut rules = routing
            .get("rules")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        let proxy_tag = primary_proxy_tag(&root);
        let insert_idx = rules
            .iter()
            .position(|r| has_catch_all_proxy_rule(std::slice::from_ref(r), &proxy_tag))
            .unwrap_or(rules.len());
        let mut pos = insert_idx;
        if need_quic_block && !has_quic_block_rule(&rules) {
            rules.insert(pos, quic_block_rule_xray());
            pos += 1;
        }
        if need_ipv6_block && !has_ipv6_block_rule(&rules) {
            rules.insert(pos, ipv6_block_rule_xray());
        }
        routing.insert("rules".to_string(), Value::Array(rules));
        root.insert("routing".to_string(), Value::Object(routing));
    }

    // 7. Guarantee DNS interception rule is FIRST in routing.rules.
    normalize_xray_json_finish(root)
}

fn build_vela_overlay_rules_xray(options: &XrayBuildOptionsDto) -> Vec<Value> {
    let mut rules: Vec<Value> = Vec::new();
    for rule in options
        .custom_rules
        .iter()
        .filter(|r| r.enabled && !r.pattern.trim().is_empty())
    {
        rules.push(custom_rule_xray(rule));
    }
    if options.routing_profiles_enabled {
        match options.preset.as_str() {
            "BYPASS_LOCAL_AND_COUNTRY" => {
                if options.geo_files_available {
                    rules.push(json!({
                        "type": "field",
                        "ip": ["geoip:private"],
                        "outboundTag": "direct"
                    }));
                    let cc = options.bypass_country_code.trim();
                    if !cc.is_empty() {
                        rules.push(json!({
                            "type": "field",
                            "domain": [format!("geosite:{}", cc)],
                            "outboundTag": "direct"
                        }));
                        rules.push(json!({
                            "type": "field",
                            "ip": [format!("geoip:{}", cc)],
                            "outboundTag": "direct"
                        }));
                    }
                } else {
                    rules.push(json!({
                        "type": "field",
                        "ip": EXPLICIT_PRIVATE_CIDRS,
                        "outboundTag": "direct"
                    }));
                }
            }
            "ADBLOCK" if options.geo_files_available => {
                rules.push(json!({
                    "type": "field",
                    "domain": ["geosite:category-ads-all"],
                    "outboundTag": "block"
                }));
            }
            _ => {}
        }
    }
    rules
}

fn ipv6_block_rule_xray() -> Value {
    json!({
        "type": "field",
        "ip": ["::/0"],
        "outboundTag": "block"
    })
}

fn has_quic_block_rule(rules: &[Value]) -> bool {
    rules.iter().any(|r| {
        let Some(m) = r.as_object() else { return false };
        let tag = m.get("outboundTag").and_then(Value::as_str).unwrap_or("");
        if tag != "block" {
            return false;
        }
        let is_udp = m
            .get("network")
            .and_then(Value::as_str)
            .map(|n| n.trim().eq_ignore_ascii_case("udp"))
            .unwrap_or(false);
        let is_443 = match m.get("port") {
            Some(Value::Number(n)) => n.as_u64() == Some(443),
            Some(Value::String(s)) => s.trim() == "443",
            _ => false,
        };
        is_udp && is_443
    })
}

fn has_ipv6_block_rule(rules: &[Value]) -> bool {
    rules.iter().any(|r| {
        let Some(m) = r.as_object() else { return false };
        let tag = m.get("outboundTag").and_then(Value::as_str).unwrap_or("");
        if tag != "block" {
            return false;
        }
        m.get("ip")
            .and_then(Value::as_array)
            .map(|arr| arr.iter().any(|v| v.as_str() == Some("::/0")))
            .unwrap_or(false)
    })
}

fn has_catch_all_proxy_rule(rules: &[Value], proxy_tag: &str) -> bool {
    const NARROWING_KEYS: &[&str] = &[
        "domain",
        "domains",
        "ip",
        "source",
        "user",
        "protocol",
        "attrs",
        "inboundTag",
    ];
    rules.iter().any(|r| {
        let Some(m) = r.as_object() else { return false };
        let tag = m.get("outboundTag").and_then(Value::as_str).unwrap_or("");
        if tag != proxy_tag {
            return false;
        }
        let has_narrowing = NARROWING_KEYS.iter().any(|k| match m.get(*k) {
            None | Some(Value::Null) => false,
            Some(Value::Array(a)) => !a.is_empty(),
            Some(Value::String(s)) => !s.trim().is_empty(),
            Some(Value::Object(o)) => !o.is_empty(),
            Some(_) => true,
        });
        if has_narrowing {
            return false;
        }
        let port_ok = m
            .get("port")
            .and_then(Value::as_str)
            .map(|p| p.trim() == "0-65535")
            .unwrap_or(false);
        let net_ok = m
            .get("network")
            .and_then(Value::as_str)
            .map(|n| {
                let lower = n.trim().to_ascii_lowercase();
                lower == "tcp,udp" || lower == "udp,tcp"
            })
            .unwrap_or(false);
        port_ok || net_ok
    })
}

/// Tail of `normalize_xray_json`: guarantees DNS interception & internal DNS rules are first,
/// domainStrategy is IPIfNonMatch (not AsIs), and a catch-all rule targets the actual primary proxy outbound tag.
pub fn normalize_xray_json_finish(mut root: Map<String, Value>) -> Result<String, String> {
    let proxy_tag = primary_proxy_tag(&root);
    let mut routing = root
        .get("routing")
        .and_then(Value::as_object)
        .cloned()
        .unwrap_or_default();

    let current_strategy = routing
        .get("domainStrategy")
        .and_then(Value::as_str)
        .unwrap_or("")
        .trim();
    if current_strategy.is_empty() || current_strategy.eq_ignore_ascii_case("AsIs") {
        routing.insert("domainStrategy".to_string(), json!("IPIfNonMatch"));
    }

    let rules: Vec<Value> = routing
        .get("rules")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();

    let mut rules: Vec<Value> = rules
        .into_iter()
        .filter(|r| match r {
            Value::Object(m) => !is_dns53_rule(m) && !is_dns_internal_rule(m),
            _ => true,
        })
        .collect();

    rules.insert(0, dns_routing_rule());
    rules.insert(1, dns_internal_routing_rule(&proxy_tag));
    if !has_catch_all_proxy_rule(&rules, &proxy_tag) {
        rules.push(json!({
            "type": "field",
            "port": "0-65535",
            "outboundTag": proxy_tag
        }));
    }
    routing.insert("rules".to_string(), Value::Array(rules));
    root.insert("routing".to_string(), Value::Object(routing));

    serde_json::to_string_pretty(&Value::Object(root)).map_err(|e| e.to_string())
}

pub(crate) fn validate_proxy_credentials(options: &XrayBuildOptionsDto) -> Result<(), String> {
    if non_blank(&options.socks_username).is_some() != non_blank(&options.socks_password).is_some()
    {
        return Err(
            "Invalid SOCKS proxy credentials: both username and password must be provided together"
                .to_string(),
        );
    }
    if non_blank(&options.http_username).is_some() != non_blank(&options.http_password).is_some() {
        return Err(
            "Invalid HTTP proxy credentials: both username and password must be provided together"
                .to_string(),
        );
    }
    Ok(())
}

/// Builds a full standalone Xray config for a single outbound spec.
pub fn build_xray_config(
    spec: &ProxyOutboundSpec,
    options: &XrayBuildOptionsDto,
) -> Result<String, String> {
    validate_proxy_credentials(options)?;
    if spec.protocol == ProxyProtocol::RawXray {
        let Some(raw) = spec
            .raw_full_config_json
            .as_deref()
            .filter(|s| !s.trim().is_empty())
        else {
            return Err("Raw Xray configuration JSON is missing".to_string());
        };
        return normalize_xray_json(raw, options);
    }
    let mut config = build_standard_config(spec, options)?;
    if !options.geo_files_available {
        strip_geo_rules_from_config(&mut config);
    }
    serde_json::to_string_pretty(&Value::Object(config)).map_err(|e| e.to_string())
}

pub(crate) fn build_standard_config(
    spec: &ProxyOutboundSpec,
    options: &XrayBuildOptionsDto,
) -> Result<Map<String, Value>, String> {
    let mut root = Map::new();

    root.insert("log".into(), json!({ "loglevel": "info" }));
    root.insert("stats".into(), json!({}));
    root.insert(
        "policy".into(),
        json!({
            "system": {
                "statsOutboundUplink": true,
                "statsOutboundDownlink": true
            }
        }),
    );

    root.insert("dns".into(), build_dns(options));

    let mut inbounds: Vec<Value> = Vec::new();
    if options.enable_socks_inbound {
        inbounds.push(socks_inbound(options));
    }
    if options.enable_http_inbound {
        inbounds.push(http_inbound(options));
    }
    root.insert("inbounds".into(), Value::Array(inbounds));

    let mut outbounds = vec![
        proxy_outbound(spec, options)?,
        dns_outbound(),
        direct_outbound(),
        block_outbound(),
    ];
    if options.tls_fragment_enabled {
        outbounds.push(fragment_outbound(options));
    }
    root.insert("outbounds".into(), Value::Array(outbounds));

    root.insert(
        "routing".into(),
        build_routing(options, spec.protocol == ProxyProtocol::Hysteria2),
    );

    Ok(root)
}

pub(crate) fn proxy_outbound(
    spec: &ProxyOutboundSpec,
    options: &XrayBuildOptionsDto,
) -> Result<Value, String> {
    let mut obj = Map::new();
    obj.insert(
        "protocol".into(),
        json!(spec.protocol.as_xray_outbound_protocol()),
    );
    obj.insert("tag".into(), json!("proxy"));
    obj.insert("settings".into(), proxy_settings(spec));
    if spec.protocol != ProxyProtocol::Wireguard {
        obj.insert("streamSettings".into(), stream_settings(spec, options)?);
    }
    if options.mux_enabled && is_xray_mux_supported(spec) {
        obj.insert("mux".into(), mux_object());
    }
    Ok(Value::Object(obj))
}

fn non_blank(s: &Option<String>) -> Option<&str> {
    match s {
        Some(v) if !v.trim().is_empty() => Some(v.trim()),
        _ => None,
    }
}

fn proxy_settings(spec: &ProxyOutboundSpec) -> Value {
    let mut settings = Map::new();
    match spec.protocol {
        ProxyProtocol::Vless => {
            let mut user = Map::new();
            user.insert("id".into(), json!(spec.uuid_or_password));
            user.insert("encryption".into(), json!("none"));
            if let Some(flow) = non_blank(&spec.flow) {
                user.insert("flow".into(), json!(flow));
            }
            settings.insert(
                "vnext".into(),
                json!([{
                    "address": spec.host,
                    "port": spec.port,
                    "users": [Value::Object(user)]
                }]),
            );
        }
        ProxyProtocol::Vmess => {
            settings.insert(
                "vnext".into(),
                json!([{
                    "address": spec.host,
                    "port": spec.port,
                    "users": [{
                        "id": spec.uuid_or_password,
                        "alterId": spec.vmess_alter_id,
                        "security": spec.vmess_security
                    }]
                }]),
            );
        }
        ProxyProtocol::Trojan => {
            settings.insert(
                "servers".into(),
                json!([{
                    "address": spec.host,
                    "port": spec.port,
                    "password": spec.uuid_or_password
                }]),
            );
        }
        ProxyProtocol::Shadowsocks => {
            let method = non_blank(&spec.ss_method).unwrap_or("aes-256-gcm");
            settings.insert(
                "servers".into(),
                json!([{
                    "address": spec.host,
                    "port": spec.port,
                    "method": method,
                    "password": spec.uuid_or_password
                }]),
            );
        }
        ProxyProtocol::Hysteria2 => {
            settings.insert("version".into(), json!(2));
            settings.insert("address".into(), json!(spec.host));
            settings.insert("port".into(), json!(spec.port));
        }
        ProxyProtocol::Wireguard => {
            let endpoint = if spec.host.contains(':') && !spec.host.starts_with('[') {
                format!("[{}]:{}", spec.host, spec.port)
            } else {
                format!("{}:{}", spec.host, spec.port)
            };
            let mut peer = Map::new();
            peer.insert(
                "publicKey".into(),
                json!(spec.wg_public_key.clone().unwrap_or_default()),
            );
            if let Some(psk) = non_blank(&spec.wg_pre_shared_key) {
                peer.insert("preSharedKey".into(), json!(psk));
            }
            peer.insert("endpoint".into(), json!(endpoint));
            if let Some(ka) = spec.wg_keep_alive.filter(|v| *v > 0) {
                peer.insert("keepAlive".into(), json!(ka));
            }
            let allowed = if spec.wg_allowed_ips.is_empty() {
                vec!["0.0.0.0/0".to_string(), "::/0".to_string()]
            } else {
                spec.wg_allowed_ips.clone()
            };
            peer.insert("allowedIPs".into(), json!(allowed));

            let addrs = if spec.wg_address.is_empty() {
                vec!["10.0.0.2/32".to_string()]
            } else {
                spec.wg_address.clone()
            };
            settings.insert("secretKey".into(), json!(spec.uuid_or_password));
            settings.insert("address".into(), json!(addrs));
            settings.insert("peers".into(), json!([Value::Object(peer)]));
            settings.insert("mtu".into(), json!(spec.wg_mtu.unwrap_or(1420)));
            settings.insert("noKernelTun".into(), json!(true));
            if spec.wg_reserved.len() == 3 {
                settings.insert("reserved".into(), json!(spec.wg_reserved));
            }
        }
        _ => {}
    }
    Value::Object(settings)
}

fn stream_settings(
    spec: &ProxyOutboundSpec,
    options: &XrayBuildOptionsDto,
) -> Result<Value, String> {
    let mut obj = Map::new();
    let is_hy2 = spec.protocol == ProxyProtocol::Hysteria2;
    let network = if is_hy2 {
        "hysteria".to_string()
    } else {
        map_network(&spec.network)
    };
    obj.insert("network".into(), json!(network));

    let reality = !is_hy2 && non_blank(&spec.reality_public_key).is_some();

    obj.insert(
        "security".into(),
        json!(if reality {
            "reality"
        } else if spec.tls_enabled || is_hy2 {
            "tls"
        } else {
            "none"
        }),
    );

    let server_name = non_blank(&spec.sni).unwrap_or(&spec.host);

    if reality {
        let fingerprint = non_blank(&spec.fingerprint).unwrap_or("chrome");
        obj.insert(
            "realitySettings".into(),
            json!({
                "serverName": server_name,
                "fingerprint": fingerprint,
                "publicKey": spec.reality_public_key.as_deref().unwrap_or(""),
                "shortId": spec.reality_short_id.as_deref().unwrap_or(""),
                "spiderX": spec.reality_spider_x.as_deref().unwrap_or("/")
            }),
        );
    }

    if (spec.tls_enabled || is_hy2) && !reality {
        let mut tls = Map::new();
        tls.insert("serverName".into(), json!(server_name));
        let pcs = non_blank(&spec.pinned_peer_cert_sha256).or_else(|| {
            if is_hy2 {
                non_blank(&spec.hy2_pin_sha256)
            } else {
                None
            }
        });
        let vcn = non_blank(&spec.verify_peer_cert_by_name);
        if let Some(p) = &pcs {
            let mut normalized_pins = Vec::new();
            for part in p.split(',') {
                let raw_part = part.trim();
                if raw_part.is_empty() {
                    continue;
                }
                let stripped = raw_part
                    .strip_prefix("sha256/")
                    .or_else(|| raw_part.strip_prefix("SHA256/"))
                    .unwrap_or(raw_part);
                let compact: String = stripped
                    .chars()
                    .filter(|c| *c != ':' && !c.is_whitespace())
                    .collect();
                if compact.len() == 64 && compact.chars().all(|c| c.is_ascii_hexdigit()) {
                    normalized_pins.push(compact.to_ascii_lowercase());
                } else {
                    use base64::Engine as _;
                    let decoded = base64::engine::general_purpose::STANDARD
                        .decode(compact.as_bytes())
                        .or_else(|_| {
                            base64::engine::general_purpose::STANDARD_NO_PAD
                                .decode(compact.as_bytes())
                        });
                    if let Ok(bytes) = decoded {
                        if bytes.len() == 32 {
                            let hex_str: String =
                                bytes.iter().map(|b| format!("{b:02x}")).collect();
                            normalized_pins.push(hex_str);
                            continue;
                        }
                    }
                    return Err(
                        "Некорректный pinSHA256 сертификата: ожидается 64 hex-символа или base64 SHA-256 (32 байта)."
                            .to_string(),
                    );
                }
            }
            if normalized_pins.is_empty() {
                return Err("Пустое значение pinSHA256 сертификата.".to_string());
            }
            tls.insert(
                "pinnedPeerCertSha256".into(),
                json!(normalized_pins.join(",")),
            );
        }
        if let Some(v) = vcn {
            tls.insert("verifyPeerCertByName".into(), json!(v));
        }
        if spec.insecure && pcs.is_none() && vcn.is_none() {
            return Err(
                "Узел требует allowInsecure=true без пиннинга сертификата (pcs/vcn), что не поддерживается в Xray 26.3.27 (после 01.06.2026). Укажите pinnedPeerCertSha256/verifyPeerCertByName или используйте sing-box."
                    .to_string(),
            );
        }
        if !spec.alpn.is_empty() {
            tls.insert("alpn".into(), json!(spec.alpn));
        } else if is_hy2 {
            tls.insert("alpn".into(), json!(["h3"]));
        }
        if let Some(fp) = non_blank(&spec.fingerprint) {
            tls.insert("fingerprint".into(), json!(fp));
        }
        obj.insert("tlsSettings".into(), Value::Object(tls));
    }

    if is_hy2 {
        obj.insert(
            "hysteriaSettings".into(),
            json!({
                "version": 2,
                "auth": spec.uuid_or_password
            }),
        );
        let mut finalmask = Map::new();
        if let Some(obfs_type) = non_blank(&spec.hy2_obfs_type) {
            if obfs_type.eq_ignore_ascii_case("salamander") {
                let obfs_pw = non_blank(&spec.hy2_obfs_password).ok_or_else(|| {
                    "Hysteria2 salamander obfs требует непустой пароль (hy2_obfs_password)."
                        .to_string()
                })?;
                if obfs_pw.len() < 4 {
                    return Err(
                        "Hysteria2 salamander obfs пароль должен быть не короче 4 байт."
                            .to_string(),
                    );
                }
                finalmask.insert(
                    "udp".into(),
                    json!([{
                        "type": "salamander",
                        "settings": { "password": obfs_pw }
                    }]),
                );
            } else {
                return Err(format!(
                    "Неподдерживаемый тип обфускации Hysteria2 для Xray: {obfs_type}"
                ));
            }
        }
        let mut quic_params = Map::new();
        let up_mbps = spec.hy2_up_mbps.filter(|v| *v > 0);
        let down_mbps = spec.hy2_down_mbps.filter(|v| *v > 0);
        if up_mbps.is_some() || down_mbps.is_some() {
            quic_params.insert("congestion".into(), json!("brutal"));
            if let Some(u) = up_mbps {
                quic_params.insert("brutalUp".into(), json!(format!("{u} mbps")));
            }
            if let Some(d) = down_mbps {
                quic_params.insert("brutalDown".into(), json!(format!("{d} mbps")));
            }
        }
        if let Some(hop) = non_blank(&spec.hy2_port_hopping) {
            // Explicit interval prevents int64 overflow panic in xray-core v1.260327.0 udphop/conn.go.
            quic_params.insert("udpHop".into(), json!({ "ports": hop, "interval": "30" }));
        }
        if !quic_params.is_empty() {
            finalmask.insert("quicParams".into(), Value::Object(quic_params));
        }
        if !finalmask.is_empty() {
            obj.insert("finalmask".into(), Value::Object(finalmask));
        }
    }

    match network.as_str() {
        "ws" | "httpupgrade" => {
            let mut s = Map::new();
            if let Some(p) = non_blank(&spec.transport_path) {
                s.insert("path".into(), json!(p));
            }
            if let Some(h) = non_blank(&spec.transport_host) {
                s.insert("host".into(), json!(h));
            }
            let key = if network == "ws" {
                "wsSettings"
            } else {
                "httpupgradeSettings"
            };
            obj.insert(key.into(), Value::Object(s));
        }
        "grpc" => {
            let mut s = Map::new();
            if let Some(n) = non_blank(&spec.grpc_service_name) {
                s.insert("serviceName".into(), json!(n));
            }
            if let Some(a) = non_blank(&spec.grpc_authority) {
                s.insert("authority".into(), json!(a));
            }
            obj.insert("grpcSettings".into(), Value::Object(s));
        }
        "xhttp" => {
            let mut s = Map::new();
            if let Some(p) = non_blank(&spec.transport_path) {
                s.insert("path".into(), json!(p));
            }
            if let Some(h) = non_blank(&spec.transport_host) {
                s.insert("host".into(), json!(h));
            }
            if let Some(m) = non_blank(&spec.xhttp_mode) {
                s.insert("mode".into(), json!(m));
            }
            if let Some(raw) = non_blank(&spec.xhttp_extra_json) {
                if let Ok(v) = serde_json::from_str::<Value>(raw) {
                    if v.is_object() {
                        s.insert("extra".into(), v);
                    }
                }
            }
            obj.insert("xhttpSettings".into(), Value::Object(s));
        }
        _ => {}
    }

    let sni_set = spec
        .sni
        .as_deref()
        .map(|s| !s.trim().is_empty())
        .unwrap_or(false);
    let reality_set = non_blank(&spec.reality_public_key).is_some();
    let mut sockopt = Map::new();
    sockopt.insert("tcpNoDelay".into(), json!(true));
    sockopt.insert("tcpKeepAliveInterval".into(), json!(15));
    if options.tls_fragment_enabled
        && spec.protocol != ProxyProtocol::Hysteria2
        && (spec.tls_enabled || sni_set || reality_set)
    {
        sockopt.insert("dialerProxy".into(), json!("fragment"));
    }
    obj.insert("sockopt".into(), Value::Object(sockopt));

    Ok(Value::Object(obj))
}

fn map_network(network: &str) -> String {
    match network.trim().to_lowercase().as_str() {
        "tcp" => "raw".to_string(),
        "splithttp" => "xhttp".to_string(),
        "ws" | "grpc" | "httpupgrade" | "xhttp" => network.trim().to_lowercase(),
        _ => "raw".to_string(),
    }
}

fn build_routing(options: &XrayBuildOptionsDto, is_hysteria2: bool) -> Value {
    let mut rules: Vec<Value> = vec![dns_routing_rule(), dns_internal_routing_rule("proxy")];

    if options.block_quic_enabled && !is_hysteria2 {
        rules.push(quic_block_rule_xray());
    }

    if options.routing_profiles_enabled {
        for rule in options
            .custom_rules
            .iter()
            .filter(|r| r.enabled && !r.pattern.trim().is_empty())
        {
            rules.push(custom_rule_xray(rule));
        }
    }

    let is_all_vpn = !options.routing_profiles_enabled || options.preset == "ALL_VPN";
    if is_all_vpn {
        // Explicit private CIDRs avoid loading geoip.dat / geosite.dat in ALL_VPN mode.
        rules.push(json!({
            "type": "field",
            "ip": EXPLICIT_PRIVATE_CIDRS,
            "outboundTag": "direct"
        }));
    } else {
        rules.push(json!({
            "type": "field",
            "ip": ["geoip:private"],
            "outboundTag": "direct"
        }));
    }

    if options.routing_profiles_enabled {
        match options.preset.as_str() {
            "BYPASS_LOCAL_AND_COUNTRY" => {
                let cc = options.bypass_country_code.trim();
                if !cc.is_empty() {
                    rules.push(json!({
                        "type": "field",
                        "domain": [format!("geosite:{}", cc)],
                        "outboundTag": "direct"
                    }));
                    rules.push(json!({
                        "type": "field",
                        "ip": [format!("geoip:{}", cc)],
                        "outboundTag": "direct"
                    }));
                }
            }
            "ADBLOCK" => {
                rules.push(json!({
                    "type": "field",
                    "domain": ["geosite:category-ads-all"],
                    "outboundTag": "block"
                }));
            }
            _ => {}
        }
    }

    if options.ip_type.trim().eq_ignore_ascii_case("IPV4") {
        rules.push(ipv6_block_rule_xray());
    }

    rules.push(json!({
        "type": "field",
        "port": "0-65535",
        "outboundTag": "proxy"
    }));

    json!({
        "domainStrategy": "IPIfNonMatch",
        "rules": rules
    })
}

fn custom_rule_xray(rule: &RoutingRuleDto) -> Value {
    let match_type = rule.match_type.trim().to_uppercase();
    let action = rule.action.trim().to_uppercase();

    let tag = match action.as_str() {
        "PROXY" => "proxy",
        "BLOCK" => "block",
        _ => "direct",
    };

    let pattern = rule.pattern.trim();

    let lower = pattern.to_ascii_lowercase();
    let (key, values) = match match_type.as_str() {
        "DOMAIN_KEYWORD" => ("domain", vec![format!("keyword:{}", pattern)]),
        "IP_CIDR" => ("ip", vec![pattern.to_string()]),
        _ => {
            if lower.starts_with("geoip:") {
                ("ip", vec![pattern.to_string()])
            } else if lower.starts_with("geosite:")
                || lower.starts_with("domain:")
                || lower.starts_with("full:")
                || lower.starts_with("regexp:")
            {
                ("domain", vec![pattern.to_string()])
            } else {
                ("domain", vec![format!("domain:{}", pattern)])
            }
        }
    };

    json!({
        "type": "field",
        key: values,
        "outboundTag": tag
    })
}
