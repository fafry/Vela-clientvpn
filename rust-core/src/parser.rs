//
// ProxyUriParser port (SubscriptionParser.kt lines 200-946)
//

use std::collections::{BTreeMap, HashMap};

use serde_json::Value;

use crate::flags::{decode_base64_flexible, resolve_country_flag, url_decode_java};
use crate::model::{ParsedSubscriptionBody, ProxyOutboundSpec, ProxyProtocol};

const DEFAULT_PORT: i32 = 443;

/* ---------------- small shared helpers ---------------- */

fn strip_bom(raw: &str) -> &str {
    raw.trim_start_matches('\u{FEFF}')
}

fn has_proxies_block(text: &str) -> bool {
    text.lines().any(|l| {
        let t = l.trim_start();
        t.starts_with("proxies:") || t.starts_with("proxies :")
    })
}

fn decode_base64_text(raw: &str) -> Option<String> {
    decode_base64_flexible(raw).map(|b| String::from_utf8_lossy(&b).into_owned())
}

fn is_truthy(raw: Option<&str>) -> bool {
    match raw {
        Some(v) => {
            let v = v.trim().to_lowercase();
            v == "1" || v == "true" || v == "yes"
        }
        None => false,
    }
}

fn split_fragment(raw: &str) -> (&str, Option<&str>) {
    match raw.find('#') {
        Some(idx) => (&raw[..idx], Some(&raw[idx + 1..])),
        None => (raw, None),
    }
}

fn split_query(raw: &str) -> (&str, HashMap<String, String>) {
    let mut map = HashMap::new();
    match raw.find('?') {
        Some(idx) => {
            for pair in raw[idx + 1..].split('&') {
                if pair.trim().is_empty() {
                    continue;
                }
                match pair.find('=') {
                    Some(eq) if eq > 0 => {
                        map.insert(pair[..eq].to_string(), url_decode_java(&pair[eq + 1..]));
                    }
                    _ => {
                        map.insert(pair.to_string(), String::new());
                    }
                }
            }
            (&raw[..idx], map)
        }
        None => (raw, map),
    }
}

fn parse_host_port(raw: &str, default_port: i32) -> (String, i32) {
    let value = raw.trim().trim_end_matches('/');
    if value.is_empty() {
        return (String::new(), default_port);
    }
    if value.starts_with('[') {
        if let Some(end) = value.find(']') {
            if end > 0 {
                let host = value[1..end].to_string();
                let rest = &value[end + 1..];
                let port = rest
                    .strip_prefix(':')
                    .and_then(|p| p.parse::<i32>().ok())
                    .filter(|p| (1..=65535).contains(p))
                    .unwrap_or(default_port);
                return (host, port);
            }
            return (
                value.trim_matches(|c| c == '[' || c == ']').to_string(),
                default_port,
            );
        }
        return (
            value.trim_matches(|c| c == '[' || c == ']').to_string(),
            default_port,
        );
    }
    // Unbracketed IPv6 literals contain multiple colons and must not be split at the last colon.
    if value.matches(':').count() > 1 {
        return (value.to_string(), default_port);
    }
    if let Some(idx) = value.rfind(':') {
        if idx > 0 {
            if let Ok(port) = value[idx + 1..].parse::<i32>() {
                if (1..=65535).contains(&port) {
                    return (value[..idx].to_string(), port);
                }
            }
        }
    }
    (value.to_string(), default_port)
}

fn parse_mbps(raw: Option<&str>) -> Option<i32> {
    let raw = raw?;
    if raw.trim().is_empty() {
        return None;
    }
    let digits: String = raw.chars().filter(|c| c.is_ascii_digit()).collect();
    digits.parse::<i32>().ok().filter(|v| *v > 0)
}

fn parse_alpn(raw: Option<&str>) -> Vec<String> {
    match raw {
        Some(v) if !v.trim().is_empty() => v
            .split(',')
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .collect(),
        _ => Vec::new(),
    }
}

fn parse_alpn_value(elem: Option<&Value>) -> Vec<String> {
    match elem {
        Some(Value::Array(arr)) => arr
            .iter()
            .filter_map(|v| v.as_str())
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .collect(),
        Some(other) => parse_alpn(other.as_str()),
        None => Vec::new(),
    }
}

fn display_name(fragment: Option<&str>, fallback: &str) -> String {
    if let Some(f) = fragment {
        if !f.trim().is_empty() {
            let decoded = url_decode_java(f).trim().to_string();
            if !decoded.is_empty() {
                return decoded;
            }
        }
    }
    if fallback.trim().is_empty() {
        "Server".to_string()
    } else {
        fallback.to_string()
    }
}

fn normalize_protocol_badge(raw_proto: &str) -> String {
    match raw_proto.to_lowercase().as_str() {
        "vless" => "VLESS".to_string(),
        "vmess" => "VMESS".to_string(),
        "trojan" => "TROJAN".to_string(),
        "shadowsocks" | "ss" => "SHADOWSOCKS".to_string(),
        "hysteria" | "hysteria2" | "hy2" => "HYSTERIA2".to_string(),
        "wireguard" | "wg" => "WIREGUARD".to_string(),
        "amneziawg" | "awg" => "AWG".to_string(),
        _ => {
            let up = raw_proto.to_uppercase();
            if up.is_empty() {
                "PROXY".to_string()
            } else {
                up
            }
        }
    }
}

fn finalize(mut spec: ProxyOutboundSpec) -> ProxyOutboundSpec {
    let flag = resolve_country_flag(&spec.name);
    spec.flag_emoji = flag.flag_emoji;
    spec.country_code = flag.country_code;
    spec
}

/* ---------------- format detection ---------------- */

pub fn detect_json_config_format(raw_json: &str) -> Option<ProxyProtocol> {
    let elem: Value = serde_json::from_str(raw_json).ok()?;
    let obj = match elem {
        Value::Object(o) => o,
        Value::Array(a) => a.into_iter().next().and_then(|v| v.as_object().cloned())?,
        _ => return None,
    };

    if let Some(outbounds) = obj.get("outbounds").and_then(|v| v.as_array()) {
        for item in outbounds {
            if let Some(ob) = item.as_object() {
                if ob.contains_key("protocol") {
                    return Some(ProxyProtocol::RawXray);
                }
                if ob.contains_key("type") {
                    return Some(ProxyProtocol::RawSingbox);
                }
            }
        }
    }

    if let Some(inbounds) = obj.get("inbounds").and_then(|v| v.as_array()) {
        for item in inbounds {
            if let Some(ib) = item.as_object() {
                if ib.contains_key("protocol") {
                    return Some(ProxyProtocol::RawXray);
                }
                if ib.contains_key("type") {
                    return Some(ProxyProtocol::RawSingbox);
                }
            }
        }
    }

    if let Some(routing) = obj.get("routing").and_then(|v| v.as_object()) {
        if routing.contains_key("domainStrategy") || routing.contains_key("rules") {
            return Some(ProxyProtocol::RawXray);
        }
    }

    if obj.contains_key("route") || obj.contains_key("dns") || obj.contains_key("log") {
        return Some(ProxyProtocol::RawSingbox);
    }

    None
}

pub fn detect_body_format(raw_body: &str) -> String {
    let t = strip_bom(raw_body).trim().to_string();
    if t.is_empty() {
        return "empty".to_string();
    }
    let tl = t.to_lowercase();
    if tl.starts_with("happ://crypt") {
        return "happ-encrypted".to_string();
    }
    if tl.starts_with("aes256gcm:") {
        return "aes-encrypted".to_string();
    }
    if tl.starts_with("<!doctype") || tl.starts_with("<html") {
        return "html".to_string();
    }
    if has_wireguard_conf_block(&t) {
        return "wireguard-conf".to_string();
    }
    if t.starts_with('{') || t.starts_with('[') {
        return match detect_json_config_format(&t) {
            Some(ProxyProtocol::RawXray) => "xray-json".to_string(),
            Some(ProxyProtocol::RawSingbox) => "singbox-json".to_string(),
            _ => "json".to_string(),
        };
    }
    if has_proxies_block(&t) {
        return "clash-yaml".to_string();
    }
    if t.contains("://") {
        return "plain-uris".to_string();
    }
    if let Some(b64) = decode_base64_text(&t) {
        let bt = b64.trim().to_string();
        let btl = bt.to_lowercase();
        if btl.starts_with("happ://crypt") {
            return "happ-encrypted".to_string();
        }
        if bt.starts_with('{') || bt.starts_with('[') {
            return match detect_json_config_format(&bt) {
                Some(ProxyProtocol::RawXray) => "base64-xray-json".to_string(),
                _ => "base64-singbox-json".to_string(),
            };
        }
        if has_proxies_block(&bt) {
            return "base64-clash-yaml".to_string();
        }
        if bt.contains("://") {
            return "base64-uris".to_string();
        }
        return "base64-text".to_string();
    }
    "unknown".to_string()
}

/* ---------------- subscription body ---------------- */

pub fn parse_subscription_body(raw_body: &str) -> ParsedSubscriptionBody {
    let trimmed = strip_bom(raw_body).trim().to_string();
    let tl = trimmed.to_lowercase();
    let is_happ = tl.starts_with("happ://crypt");

    if trimmed.is_empty() || is_happ {
        return ParsedSubscriptionBody {
            nodes: vec![],
            detected_format: detect_body_format(raw_body),
            is_happ_encrypted: is_happ,
        };
    }

    let detected_format = detect_body_format(raw_body);
    let effective = if !trimmed.starts_with('{')
        && !trimmed.starts_with('[')
        && !trimmed.contains("://")
        && !has_proxies_block(&trimmed)
    {
        decode_base64_text(&trimmed)
            .map(|s| strip_bom(&s).trim().to_string())
            .unwrap_or(trimmed)
    } else {
        trimmed
    };

    if has_wireguard_conf_block(&effective) {
        let wg_nodes = parse_wireguard_conf(&effective);
        if !wg_nodes.is_empty() {
            return ParsedSubscriptionBody {
                nodes: wg_nodes,
                detected_format: "wireguard-conf".to_string(),
                is_happ_encrypted: false,
            };
        }
    }

    if effective.starts_with('{') || effective.starts_with('[') {
        let json_nodes = parse_json_nodes(&effective);
        if !json_nodes.is_empty() {
            return ParsedSubscriptionBody {
                nodes: json_nodes,
                detected_format,
                is_happ_encrypted: false,
            };
        }
    }

    if has_proxies_block(&effective) {
        let yaml_nodes = parse_clash_yaml_nodes(&effective);
        if !yaml_nodes.is_empty() {
            return ParsedSubscriptionBody {
                nodes: yaml_nodes,
                detected_format,
                is_happ_encrypted: false,
            };
        }
    }

    let nodes = effective
        .lines()
        .map(|l| l.trim().to_string())
        .filter(|l| !l.is_empty() && !l.starts_with('#') && !l.starts_with("//"))
        .filter_map(|l| parse_uri(&l))
        .collect();

    ParsedSubscriptionBody {
        nodes,
        detected_format,
        is_happ_encrypted: false,
    }
}

/* ---------------- URI parsing ---------------- */

pub fn parse_uri(raw_uri: &str) -> Option<ProxyOutboundSpec> {
    let uri = raw_uri.trim();
    if uri.is_empty() || !uri.contains("://") {
        return None;
    }

    let (body, fragment) = split_fragment(uri);
    let scheme_end = body.find("://")?;
    let scheme = body[..scheme_end].to_lowercase();
    let payload = &body[scheme_end + 3..];

    match scheme.as_str() {
        "vless" => parse_vless(payload, fragment, uri),
        "hy2" | "hysteria2" => parse_hysteria2(payload, fragment, uri),
        "trojan" => parse_trojan(payload, fragment, uri),
        "vmess" => parse_vmess(payload, fragment, uri),
        "ss" => parse_shadowsocks(payload, fragment, uri),
        "wg" | "wireguard" | "amneziawg" | "awg" => parse_wireguard_uri(payload, fragment, uri),
        _ => None,
    }
}

/* ---------------- WireGuard / AmneziaWG ---------------- */

const DEFAULT_WG_PORT: i32 = 51820;

fn has_wireguard_conf_block(text: &str) -> bool {
    let mut has_iface = false;
    let mut has_peer = false;
    for line in text.lines() {
        let t = line.trim();
        if t.eq_ignore_ascii_case("[Interface]") {
            has_iface = true;
        } else if t.eq_ignore_ascii_case("[Peer]") {
            has_peer = true;
        }
        if has_iface && has_peer {
            return true;
        }
    }
    false
}

fn decode_wg_key(raw: &str) -> Option<String> {
    let trimmed = raw.trim().replace(' ', "+");
    if trimmed.is_empty() {
        return None;
    }
    let bytes = decode_base64_flexible(&trimmed)?;
    if bytes.len() != 32 {
        return None;
    }
    // Re-encode canonically as standard base64 with '=' padding (44 chars)
    use base64::Engine;
    Some(base64::engine::general_purpose::STANDARD.encode(bytes))
}

fn split_csv_list(raw: Option<&str>) -> Vec<String> {
    match raw {
        Some(v) => v
            .split(',')
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .collect(),
        None => Vec::new(),
    }
}

fn normalize_wg_addresses(raw: Vec<String>) -> Vec<String> {
    let mut out = Vec::new();
    for item in raw {
        let s = item.trim();
        if s.is_empty() {
            continue;
        }
        if s.contains('/') {
            out.push(s.to_string());
        } else if s.contains(':') {
            out.push(format!("{s}/128"));
        } else {
            out.push(format!("{s}/32"));
        }
    }
    out
}

fn parse_wg_reserved(raw: Option<&str>) -> Vec<i32> {
    let parts: Vec<i32> = split_csv_list(raw)
        .into_iter()
        .filter_map(|s| s.parse::<i32>().ok())
        .filter(|v| (0..=255).contains(v))
        .collect();
    if parts.len() == 3 {
        parts
    } else {
        Vec::new()
    }
}

fn parse_wg_mtu(raw: Option<&str>) -> Option<i32> {
    let v = raw?.trim().parse::<i32>().ok()?;
    if (576..=9000).contains(&v) {
        Some(v)
    } else {
        None
    }
}

fn parse_wg_keepalive(raw: Option<&str>) -> Option<i32> {
    let v = raw?.trim().parse::<i32>().ok()?;
    if (0..=65535).contains(&v) {
        Some(v)
    } else {
        None
    }
}

fn parse_awg_u32(raw: Option<&str>) -> Option<i64> {
    raw?.trim().parse::<u32>().ok().map(i64::from)
}

fn has_awg_params(spec: &ProxyOutboundSpec) -> bool {
    spec.wg_jc.is_some()
        || spec.wg_jmin.is_some()
        || spec.wg_jmax.is_some()
        || spec.wg_s1.is_some()
        || spec.wg_s2.is_some()
        || spec.wg_h1.is_some()
        || spec.wg_h2.is_some()
        || spec.wg_h3.is_some()
        || spec.wg_h4.is_some()
}

fn valid_awg_junk_bounds(jmin: Option<i32>, jmax: Option<i32>) -> bool {
    match (jmin, jmax) {
        (Some(lo), Some(hi)) => lo >= 0 && hi >= lo,
        (Some(lo), None) => lo >= 0,
        (None, Some(hi)) => hi >= 0,
        (None, None) => true,
    }
}

fn parse_wireguard_uri(
    payload: &str,
    fragment: Option<&str>,
    raw_uri: &str,
) -> Option<ProxyOutboundSpec> {
    let (authority, query) = split_query(payload);
    let q_lower: HashMap<String, String> = query
        .into_iter()
        .map(|(k, v)| (k.trim().to_ascii_lowercase(), v))
        .collect();
    let get = |keys: &[&str]| -> Option<&str> {
        for k in keys {
            if let Some(v) = q_lower.get(*k) {
                if !v.trim().is_empty() {
                    return Some(v.as_str());
                }
            }
        }
        None
    };

    let (raw_priv, endpoint_raw) = if let Some(at) = authority.rfind('@') {
        if at == 0 {
            return None;
        }
        (
            url_decode_java(&authority[..at]),
            authority[at + 1..].to_string(),
        )
    } else {
        let priv_from_q = get(&["privatekey", "secretkey", "private_key"])?.to_string();
        (priv_from_q, authority.to_string())
    };

    let private_key = decode_wg_key(&raw_priv)?;
    let public_key = decode_wg_key(get(&[
        "publickey",
        "pk",
        "peer_public_key",
        "peerpublickey",
    ])?)?;
    let psk = match get(&["presharedkey", "psk", "pre_shared_key"]) {
        Some(raw) => Some(decode_wg_key(raw)?),
        None => None,
    };

    let (host, port) = parse_host_port(&endpoint_raw, DEFAULT_WG_PORT);
    if host.is_empty() || !(1..=65535).contains(&port) {
        return None;
    }

    let raw_mtu = get(&["mtu"]);
    let mtu = if raw_mtu.is_some() {
        Some(parse_wg_mtu(raw_mtu)?)
    } else {
        None
    };

    let wg_jmin = get(&["jmin"]).and_then(|s| s.trim().parse::<i32>().ok());
    let wg_jmax = get(&["jmax"]).and_then(|s| s.trim().parse::<i32>().ok());
    if !valid_awg_junk_bounds(wg_jmin, wg_jmax) {
        return None;
    }

    let addresses = normalize_wg_addresses(split_csv_list(get(&["address", "ip"])));
    let allowed_ips = split_csv_list(get(&["allowedips", "allowed_ips"]));
    let dns = split_csv_list(get(&["dns"]));

    let name = fragment
        .map(url_decode_java)
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| format!("{host}:{port}"));

    let mut spec = ProxyOutboundSpec {
        protocol: ProxyProtocol::Wireguard,
        name,
        host,
        port,
        uuid_or_password: private_key,
        network: "udp".to_string(),
        wg_public_key: Some(public_key),
        wg_pre_shared_key: psk,
        wg_address: if addresses.is_empty() {
            vec!["10.0.0.2/32".to_string()]
        } else {
            addresses
        },
        wg_dns: dns,
        wg_allowed_ips: if allowed_ips.is_empty() {
            vec!["0.0.0.0/0".to_string(), "::/0".to_string()]
        } else {
            allowed_ips
        },
        wg_mtu: mtu,
        wg_keep_alive: parse_wg_keepalive(get(&["keepalive", "persistentkeepalive"])),
        wg_reserved: parse_wg_reserved(get(&["reserved"])),
        wg_jc: get(&["jc"]).and_then(|s| s.trim().parse::<i32>().ok()),
        wg_jmin,
        wg_jmax,
        wg_s1: get(&["s1"]).and_then(|s| s.trim().parse::<i32>().ok()),
        wg_s2: get(&["s2"]).and_then(|s| s.trim().parse::<i32>().ok()),
        wg_h1: parse_awg_u32(get(&["h1"])),
        wg_h2: parse_awg_u32(get(&["h2"])),
        wg_h3: parse_awg_u32(get(&["h3"])),
        wg_h4: parse_awg_u32(get(&["h4"])),
        raw_uri: raw_uri.to_string(),
        ..Default::default()
    };
    spec.display_protocol = Some(if has_awg_params(&spec) {
        "AWG".to_string()
    } else {
        "WIREGUARD".to_string()
    });
    Some(finalize(spec))
}

fn parse_wireguard_conf(raw: &str) -> Vec<ProxyOutboundSpec> {
    let mut section = "";
    let mut iface: HashMap<String, String> = HashMap::new();
    let mut peers: Vec<HashMap<String, String>> = Vec::new();
    let mut current_peer: Option<HashMap<String, String>> = None;

    for raw_line in strip_bom(raw).lines() {
        let line = raw_line.trim();
        if line.is_empty() || line.starts_with('#') || line.starts_with(';') {
            continue;
        }
        if line.starts_with('[') && line.ends_with(']') {
            if let Some(p) = current_peer.take() {
                if !p.is_empty() {
                    peers.push(p);
                }
            }
            let sec = line[1..line.len() - 1].trim().to_ascii_lowercase();
            match sec.as_str() {
                "interface" => section = "interface",
                "peer" => {
                    section = "peer";
                    current_peer = Some(HashMap::new());
                }
                _ => section = "",
            }
            continue;
        }
        let Some(eq) = line.find('=') else {
            continue;
        };
        let key = line[..eq].trim().to_ascii_lowercase();
        let val = line[eq + 1..].trim();
        // Strip inline comments preceded by whitespace
        let val = if let Some(hash_idx) = val.find(" #") {
            val[..hash_idx].trim()
        } else {
            val
        };
        if key.is_empty() || val.is_empty() {
            continue;
        }
        match section {
            "interface" => {
                iface.insert(key, val.to_string());
            }
            "peer" => {
                if let Some(p) = current_peer.as_mut() {
                    p.insert(key, val.to_string());
                }
            }
            _ => {}
        }
    }
    if let Some(p) = current_peer {
        if !p.is_empty() {
            peers.push(p);
        }
    }

    let private_key = match iface.get("privatekey").and_then(|s| decode_wg_key(s)) {
        Some(k) => k,
        None => return Vec::new(),
    };
    let mtu = match iface.get("mtu") {
        Some(raw_mtu) => match parse_wg_mtu(Some(raw_mtu.as_str())) {
            Some(m) => Some(m),
            None => return Vec::new(),
        },
        None => None,
    };
    let wg_jmin = iface.get("jmin").and_then(|s| s.trim().parse::<i32>().ok());
    let wg_jmax = iface.get("jmax").and_then(|s| s.trim().parse::<i32>().ok());
    if !valid_awg_junk_bounds(wg_jmin, wg_jmax) {
        return Vec::new();
    }
    let addresses =
        normalize_wg_addresses(split_csv_list(iface.get("address").map(String::as_str)));
    let dns = split_csv_list(iface.get("dns").map(String::as_str));
    let reserved = parse_wg_reserved(iface.get("reserved").map(String::as_str));
    let wg_jc = iface.get("jc").and_then(|s| s.trim().parse::<i32>().ok());
    let wg_s1 = iface.get("s1").and_then(|s| s.trim().parse::<i32>().ok());
    let wg_s2 = iface.get("s2").and_then(|s| s.trim().parse::<i32>().ok());
    let wg_h1 = parse_awg_u32(iface.get("h1").map(String::as_str));
    let wg_h2 = parse_awg_u32(iface.get("h2").map(String::as_str));
    let wg_h3 = parse_awg_u32(iface.get("h3").map(String::as_str));
    let wg_h4 = parse_awg_u32(iface.get("h4").map(String::as_str));

    let mut result = Vec::new();
    for (idx, peer) in peers.into_iter().enumerate() {
        let Some(public_key) = peer.get("publickey").and_then(|s| decode_wg_key(s)) else {
            continue;
        };
        let psk = match peer.get("presharedkey") {
            Some(raw_psk) => match decode_wg_key(raw_psk) {
                Some(k) => Some(k),
                None => continue,
            },
            None => None,
        };
        let Some(endpoint) = peer.get("endpoint") else {
            continue;
        };
        let (host, port) = parse_host_port(endpoint, DEFAULT_WG_PORT);
        if host.is_empty() || !(1..=65535).contains(&port) {
            continue;
        }
        let allowed_ips = split_csv_list(peer.get("allowedips").map(String::as_str));
        let keep_alive = parse_wg_keepalive(peer.get("persistentkeepalive").map(String::as_str));
        let name = if idx == 0 {
            format!("WG {host}:{port}")
        } else {
            format!("WG {} {host}:{port}", idx + 1)
        };
        let mut spec = ProxyOutboundSpec {
            protocol: ProxyProtocol::Wireguard,
            name,
            host,
            port,
            uuid_or_password: private_key.clone(),
            network: "udp".to_string(),
            wg_public_key: Some(public_key),
            wg_pre_shared_key: psk,
            wg_address: if addresses.is_empty() {
                vec!["10.0.0.2/32".to_string()]
            } else {
                addresses.clone()
            },
            wg_dns: dns.clone(),
            wg_allowed_ips: if allowed_ips.is_empty() {
                vec!["0.0.0.0/0".to_string(), "::/0".to_string()]
            } else {
                allowed_ips
            },
            wg_mtu: mtu,
            wg_keep_alive: keep_alive,
            wg_reserved: reserved.clone(),
            wg_jc,
            wg_jmin,
            wg_jmax,
            wg_s1,
            wg_s2,
            wg_h1,
            wg_h2,
            wg_h3,
            wg_h4,
            raw_uri: raw.trim().to_string(),
            ..Default::default()
        };
        spec.display_protocol = Some(if has_awg_params(&spec) {
            "AWG".to_string()
        } else {
            "WIREGUARD".to_string()
        });
        result.push(finalize(spec));
    }
    result
}

fn parse_vless(payload: &str, fragment: Option<&str>, raw_uri: &str) -> Option<ProxyOutboundSpec> {
    let (authority, query) = split_query(payload);
    let at = authority.rfind('@')?;
    if at == 0 {
        return None;
    }
    let uuid = url_decode_java(&authority[..at]);
    let (host, port) = parse_host_port(&authority[at + 1..], DEFAULT_PORT);
    if host.is_empty() {
        return None;
    }

    let network = query
        .get("type")
        .or_else(|| query.get("network"))
        .map(|s| s.to_lowercase())
        .unwrap_or_else(|| "tcp".to_string());
    let security = query
        .get("security")
        .map(|s| s.to_lowercase())
        .unwrap_or_else(|| "none".to_string());
    let insecure = is_truthy(query.get("allowInsecure").map(|s| s.as_str()))
        || is_truthy(query.get("insecure").map(|s| s.as_str()));

    let spec = ProxyOutboundSpec {
        protocol: ProxyProtocol::Vless,
        name: display_name(fragment, &format!("{}:{}", host, port)),
        host,
        port,
        uuid_or_password: uuid,
        flow: query.get("flow").filter(|s| !s.trim().is_empty()).cloned(),
        network,
        tls_enabled: security != "none" && !security.is_empty(),
        sni: query
            .get("sni")
            .or_else(|| query.get("serverName"))
            .cloned(),
        insecure,
        pinned_peer_cert_sha256: query
            .get("pcs")
            .or_else(|| query.get("pinnedPeerCertSha256"))
            .filter(|s| !s.trim().is_empty())
            .cloned(),
        verify_peer_cert_by_name: query
            .get("vcn")
            .or_else(|| query.get("verifyPeerCertByName"))
            .filter(|s| !s.trim().is_empty())
            .cloned(),
        fingerprint: query
            .get("fp")
            .or_else(|| query.get("fingerprint"))
            .cloned(),
        alpn: parse_alpn(query.get("alpn").map(|s| s.as_str())),
        reality_public_key: query.get("pbk").or_else(|| query.get("publicKey")).cloned(),
        reality_short_id: query.get("sid").or_else(|| query.get("shortId")).cloned(),
        reality_spider_x: query.get("spx").filter(|s| !s.trim().is_empty()).cloned(),
        transport_path: query.get("path").cloned(),
        transport_host: query.get("host").cloned(),
        grpc_service_name: query.get("serviceName").cloned(),
        grpc_authority: query
            .get("authority")
            .filter(|s| !s.trim().is_empty())
            .cloned(),
        xhttp_mode: query.get("mode").filter(|s| !s.trim().is_empty()).cloned(),
        xhttp_extra_json: query.get("extra").filter(|s| !s.trim().is_empty()).cloned(),
        raw_uri: raw_uri.to_string(),
        ..Default::default()
    };
    Some(finalize(spec))
}

fn parse_hysteria2(
    payload: &str,
    fragment: Option<&str>,
    raw_uri: &str,
) -> Option<ProxyOutboundSpec> {
    let (authority, query) = split_query(payload);
    let at = authority.rfind('@')?;
    if at == 0 {
        return None;
    }
    let password = url_decode_java(&authority[..at]);
    let (host, port) = parse_host_port(&authority[at + 1..], DEFAULT_PORT);
    if host.is_empty() {
        return None;
    }

    let spec = ProxyOutboundSpec {
        protocol: ProxyProtocol::Hysteria2,
        name: display_name(fragment, &format!("{}:{}", host, port)),
        host: host.clone(),
        port,
        uuid_or_password: password,
        tls_enabled: true,
        sni: Some(query.get("sni").cloned().unwrap_or_else(|| host.clone())),
        insecure: is_truthy(query.get("insecure").map(|s| s.as_str()))
            || is_truthy(query.get("allowInsecure").map(|s| s.as_str())),
        alpn: parse_alpn(query.get("alpn").map(|s| s.as_str())),
        hy2_obfs_type: query
            .get("obfs")
            .filter(|s| !s.trim().is_empty() && !s.eq_ignore_ascii_case("none"))
            .cloned(),
        hy2_obfs_password: query
            .get("obfs-password")
            .or_else(|| query.get("obfsPassword"))
            .cloned(),
        hy2_up_mbps: parse_mbps(
            query
                .get("up")
                .or_else(|| query.get("upmbps"))
                .map(|s| s.as_str()),
        ),
        hy2_down_mbps: parse_mbps(
            query
                .get("down")
                .or_else(|| query.get("downmbps"))
                .map(|s| s.as_str()),
        ),
        hy2_port_hopping: query.get("mport").filter(|s| !s.trim().is_empty()).cloned(),
        hy2_pin_sha256: query
            .get("pinSHA256")
            .or_else(|| query.get("pinsha256"))
            .filter(|s| !s.trim().is_empty())
            .cloned(),
        raw_uri: raw_uri.to_string(),
        ..Default::default()
    };
    Some(finalize(spec))
}

fn parse_trojan(payload: &str, fragment: Option<&str>, raw_uri: &str) -> Option<ProxyOutboundSpec> {
    let (authority, query) = split_query(payload);
    let at = authority.rfind('@')?;
    if at == 0 {
        return None;
    }
    let password = url_decode_java(&authority[..at]);
    let (host, port) = parse_host_port(&authority[at + 1..], DEFAULT_PORT);
    if host.is_empty() {
        return None;
    }

    let security = query.get("security").map(|s| s.to_lowercase());
    let tls_enabled = security.as_deref() != Some("none");

    let spec = ProxyOutboundSpec {
        protocol: ProxyProtocol::Trojan,
        name: display_name(fragment, &format!("{}:{}", host, port)),
        host: host.clone(),
        port,
        uuid_or_password: password,
        network: query
            .get("type")
            .or_else(|| query.get("network"))
            .map(|s| s.to_lowercase())
            .unwrap_or_else(|| "tcp".to_string()),
        tls_enabled,
        sni: Some(
            query
                .get("sni")
                .or_else(|| query.get("serverName"))
                .cloned()
                .unwrap_or_else(|| host.clone()),
        ),
        insecure: is_truthy(query.get("allowInsecure").map(|s| s.as_str()))
            || is_truthy(query.get("insecure").map(|s| s.as_str())),
        pinned_peer_cert_sha256: query
            .get("pcs")
            .or_else(|| query.get("pinnedPeerCertSha256"))
            .filter(|s| !s.trim().is_empty())
            .cloned(),
        verify_peer_cert_by_name: query
            .get("vcn")
            .or_else(|| query.get("verifyPeerCertByName"))
            .filter(|s| !s.trim().is_empty())
            .cloned(),
        fingerprint: query
            .get("fp")
            .or_else(|| query.get("fingerprint"))
            .cloned(),
        alpn: parse_alpn(query.get("alpn").map(|s| s.as_str())),
        transport_path: query.get("path").cloned(),
        transport_host: query.get("host").cloned(),
        grpc_service_name: query.get("serviceName").cloned(),
        raw_uri: raw_uri.to_string(),
        ..Default::default()
    };
    Some(finalize(spec))
}

fn json_str<'a>(obj: &'a serde_json::Map<String, Value>, key: &str) -> Option<&'a str> {
    obj.get(key).and_then(|v| v.as_str())
}

fn json_i64(obj: &serde_json::Map<String, Value>, key: &str) -> Option<i64> {
    let v = obj.get(key)?;
    if let Some(n) = v.as_i64() {
        return Some(n);
    }
    v.as_str().and_then(|s| s.parse::<i64>().ok())
}

fn parse_vmess(payload: &str, fragment: Option<&str>, raw_uri: &str) -> Option<ProxyOutboundSpec> {
    let trimmed = payload.trim();
    if trimmed.is_empty() {
        return None;
    }
    let json_text = if trimmed.starts_with('{') {
        trimmed.to_string()
    } else {
        decode_base64_text(trimmed)?
    };
    let value: Value = serde_json::from_str(&json_text).ok()?;
    let obj = value.as_object()?;

    let host = json_str(obj, "add").unwrap_or("").trim().to_string();
    if host.is_empty() {
        return None;
    }
    let port = json_i64(obj, "port")
        .and_then(|p| i32::try_from(p).ok())
        .unwrap_or(DEFAULT_PORT);
    let uuid = json_str(obj, "id")?.to_string();
    let alter_id = json_i64(obj, "aid")
        .and_then(|a| i32::try_from(a).ok())
        .unwrap_or(0);
    let net = json_str(obj, "net").unwrap_or("tcp").to_lowercase();
    let tls = json_str(obj, "tls").map(|s| s.to_lowercase());
    let tls_enabled = tls.as_deref() == Some("tls")
        || tls.as_deref() == Some("1")
        || tls.as_deref() == Some("true");
    let node_name = json_str(obj, "ps")
        .map(|s| s.to_string())
        .or_else(|| fragment.map(|s| s.to_string()))
        .unwrap_or_else(|| format!("{}:{}", host, port));

    let insecure = obj
        .get("allowInsecure")
        .or_else(|| obj.get("insecure"))
        .map(|v| match v {
            Value::Bool(b) => *b,
            Value::Number(n) => n.as_i64() == Some(1),
            Value::String(s) => is_truthy(Some(s.as_str())),
            _ => false,
        })
        .unwrap_or(false);

    let spec = ProxyOutboundSpec {
        protocol: ProxyProtocol::Vmess,
        name: display_name(Some(&node_name), &format!("{}:{}", host, port)),
        host,
        port,
        uuid_or_password: uuid,
        network: net,
        tls_enabled,
        sni: json_str(obj, "sni")
            .filter(|s| !s.trim().is_empty())
            .map(|s| s.to_string()),
        insecure,
        pinned_peer_cert_sha256: json_str(obj, "pcs")
            .or_else(|| json_str(obj, "pinnedPeerCertSha256"))
            .filter(|s| !s.trim().is_empty())
            .map(|s| s.to_string()),
        verify_peer_cert_by_name: json_str(obj, "vcn")
            .or_else(|| json_str(obj, "verifyPeerCertByName"))
            .filter(|s| !s.trim().is_empty())
            .map(|s| s.to_string()),
        fingerprint: json_str(obj, "fp")
            .filter(|s| !s.trim().is_empty())
            .map(|s| s.to_string()),
        alpn: parse_alpn_value(obj.get("alpn")),
        transport_path: json_str(obj, "path")
            .filter(|s| !s.trim().is_empty())
            .map(|s| s.to_string()),
        transport_host: json_str(obj, "host")
            .filter(|s| !s.trim().is_empty())
            .map(|s| s.to_string()),
        vmess_alter_id: alter_id,
        vmess_security: json_str(obj, "scy").unwrap_or("auto").to_string(),
        vmess_header_type: json_str(obj, "type")
            .filter(|s| !s.trim().is_empty())
            .map(|s| s.to_string()),
        raw_uri: raw_uri.to_string(),
        ..Default::default()
    };
    Some(finalize(spec))
}

fn parse_shadowsocks(
    payload: &str,
    fragment: Option<&str>,
    raw_uri: &str,
) -> Option<ProxyOutboundSpec> {
    let cleaned = payload.split('?').next().unwrap_or("").trim().to_string();
    if cleaned.is_empty() {
        return None;
    }

    if let Some(at) = cleaned.rfind('@') {
        if at > 0 {
            let user_info = &cleaned[..at];
            let (host, port) = parse_host_port(&cleaned[at + 1..], 8388);
            if host.is_empty() {
                return None;
            }
            let (creds, from_b64): ((String, String), bool) = if user_info.contains(':') {
                let mut it = user_info.splitn(2, ':');
                (
                    (
                        it.next().unwrap().to_string(),
                        it.next().unwrap_or("").to_string(),
                    ),
                    false,
                )
            } else {
                let decoded = decode_base64_text(user_info)?;
                let mut it = decoded.splitn(2, ':');
                (
                    (
                        it.next().unwrap().to_string(),
                        it.next().unwrap_or("").to_string(),
                    ),
                    true,
                )
            };
            if creds.1.is_empty() {
                return None;
            }
            let password = if from_b64 {
                creds.1
            } else {
                url_decode_java(&creds.1)
            };
            let spec = ProxyOutboundSpec {
                protocol: ProxyProtocol::Shadowsocks,
                name: display_name(fragment, &format!("{}:{}", host, port)),
                host,
                port,
                uuid_or_password: password,
                ss_method: Some(if creds.0.trim().is_empty() {
                    "aes-256-gcm".to_string()
                } else {
                    creds.0
                }),
                raw_uri: raw_uri.to_string(),
                ..Default::default()
            };
            return Some(finalize(spec));
        }
    }

    let decoded = decode_base64_text(&cleaned)?;
    let at2 = decoded.rfind('@')?;
    if at2 == 0 {
        return None;
    }
    let user_info = &decoded[..at2];
    let (host, port) = parse_host_port(&decoded[at2 + 1..], 8388);
    if host.is_empty() || !user_info.contains(':') {
        return None;
    }
    let mut it = user_info.splitn(2, ':');
    let method = it.next().unwrap().to_string();
    let password = it.next().unwrap_or("").to_string();
    let spec = ProxyOutboundSpec {
        protocol: ProxyProtocol::Shadowsocks,
        name: display_name(fragment, &format!("{}:{}", host, port)),
        host,
        port,
        uuid_or_password: password,
        ss_method: Some(if method.trim().is_empty() {
            "aes-256-gcm".to_string()
        } else {
            method
        }),
        raw_uri: raw_uri.to_string(),
        ..Default::default()
    };
    Some(finalize(spec))
}

/* ---------------- raw sing-box / xray JSON ---------------- */

fn parse_json_nodes(raw_json: &str) -> Vec<ProxyOutboundSpec> {
    let root: Value = match serde_json::from_str(raw_json) {
        Ok(v) => v,
        Err(_) => return vec![],
    };

    if let Value::Array(arr) = root {
        let mut result = Vec::new();
        for item in arr {
            if let Some(obj) = item.as_object() {
                let single_json =
                    serde_json::to_string(&Value::Object(obj.clone())).unwrap_or_default();
                result.extend(extract_outbounds(obj, &single_json));
            }
        }
        return result;
    }

    let root_obj = match root.as_object() {
        Some(o) => o,
        None => return vec![],
    };
    extract_outbounds(root_obj, raw_json)
}

fn trim_nonempty(raw: Option<&str>) -> Option<String> {
    raw.map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
}

fn parse_port_value(raw: Option<&str>) -> i32 {
    raw.and_then(|s| s.trim().parse::<i32>().ok())
        .unwrap_or(DEFAULT_PORT)
}

fn extract_outbounds(
    root: &serde_json::Map<String, Value>,
    full_json: &str,
) -> Vec<ProxyOutboundSpec> {
    let detected_protocol =
        detect_json_config_format(full_json).unwrap_or(ProxyProtocol::RawSingbox);
    let top_name = ["remarks", "remark", "name", "ps", "title", "description"]
        .iter()
        .find_map(|key| trim_nonempty(json_str(root, key)));

    let outbounds: Vec<&serde_json::Map<String, Value>> = root
        .get("outbounds")
        .and_then(|v| v.as_array())
        .map(|arr| arr.iter().filter_map(|item| item.as_object()).collect())
        .unwrap_or_default();

    let mut result: Vec<ProxyOutboundSpec> = Vec::new();

    if detected_protocol == ProxyProtocol::RawXray {
        let ignored_xray = ["direct", "freedom", "blackhole", "dns"];
        let primary = outbounds.iter().find(|ob| {
            let proto = json_str(ob, "protocol")
                .unwrap_or("")
                .trim()
                .to_ascii_lowercase();
            !proto.is_empty() && !ignored_xray.contains(&proto.as_str())
        });
        if let Some(primary) = primary {
            let raw_proto = json_str(primary, "protocol")
                .unwrap_or("")
                .trim()
                .to_ascii_lowercase();
            let display_proto = normalize_protocol_badge(&raw_proto);
            let settings = primary.get("settings").and_then(|v| v.as_object());
            let vnext_first = settings
                .and_then(|s| s.get("vnext"))
                .and_then(|v| v.as_array())
                .and_then(|a| a.first())
                .and_then(|v| v.as_object());
            let srv_first = settings
                .and_then(|s| s.get("servers"))
                .and_then(|v| v.as_array())
                .and_then(|a| a.first())
                .and_then(|v| v.as_object());
            let host = vnext_first
                .and_then(|o| json_str(o, "address"))
                .or_else(|| srv_first.and_then(|o| json_str(o, "address")))
                .or_else(|| settings.and_then(|s| json_str(s, "address")))
                .unwrap_or("127.0.0.1")
                .to_string();
            let port = vnext_first
                .and_then(|o| json_i64(o, "port"))
                .or_else(|| srv_first.and_then(|o| json_i64(o, "port")))
                .or_else(|| settings.and_then(|s| json_i64(s, "port")))
                .map(|v| v as i32)
                .unwrap_or(DEFAULT_PORT);
            let tag_fallback = trim_nonempty(json_str(primary, "tag"));
            let node_name = top_name
                .clone()
                .or(tag_fallback)
                .unwrap_or_else(|| format!("{host}:{port}"));
            let resolved = resolve_country_flag(&node_name);
            result.push(ProxyOutboundSpec {
                protocol: ProxyProtocol::RawXray,
                name: node_name,
                host,
                port,
                uuid_or_password: String::new(),
                raw_full_config_json: Some(full_json.to_string()),
                flag_emoji: resolved.flag_emoji,
                country_code: resolved.country_code,
                display_protocol: Some(display_proto),
                ..Default::default()
            });
        }
    } else {
        let ignored_sing = [
            "direct",
            "freedom",
            "block",
            "blackhole",
            "dns",
            "selector",
            "urltest",
        ];
        let candidates: Vec<&&serde_json::Map<String, Value>> = outbounds
            .iter()
            .filter(|ob| {
                let ty = json_str(ob, "type")
                    .unwrap_or("")
                    .trim()
                    .to_ascii_lowercase();
                !ty.is_empty() && !ignored_sing.contains(&ty.as_str())
            })
            .collect();
        let selected: Vec<&&serde_json::Map<String, Value>> = if top_name.is_some() {
            candidates.iter().take(1).copied().collect()
        } else {
            candidates
        };
        for obj in selected {
            let ty = json_str(obj, "type")
                .unwrap_or("")
                .trim()
                .to_ascii_lowercase();
            let display_proto = normalize_protocol_badge(&ty);
            let server = json_str(obj, "server").unwrap_or("127.0.0.1").to_string();
            let port = json_i64(obj, "server_port")
                .map(|v| v as i32)
                .unwrap_or(DEFAULT_PORT);
            let tag_fallback = trim_nonempty(json_str(obj, "tag"));
            let node_name = top_name
                .clone()
                .or(tag_fallback)
                .unwrap_or_else(|| ty.to_ascii_uppercase());
            let resolved = resolve_country_flag(&node_name);
            result.push(ProxyOutboundSpec {
                protocol: ProxyProtocol::RawSingbox,
                name: node_name,
                host: server,
                port,
                uuid_or_password: String::new(),
                raw_full_config_json: Some(full_json.to_string()),
                flag_emoji: resolved.flag_emoji,
                country_code: resolved.country_code,
                display_protocol: Some(display_proto),
                ..Default::default()
            });
        }
    }

    if result.is_empty() {
        let fallback_name = top_name.unwrap_or_else(|| {
            if detected_protocol == ProxyProtocol::RawXray {
                "Xray JSON Profile".to_string()
            } else {
                "sing-box Profile".to_string()
            }
        });
        let resolved = resolve_country_flag(&fallback_name);
        result.push(ProxyOutboundSpec {
            protocol: detected_protocol,
            name: fallback_name,
            host: "127.0.0.1".to_string(),
            port: DEFAULT_PORT,
            uuid_or_password: String::new(),
            raw_full_config_json: Some(full_json.to_string()),
            flag_emoji: resolved.flag_emoji,
            country_code: resolved.country_code,
            ..Default::default()
        });
    }

    result
}

fn parse_clash_yaml_nodes(yaml: &str) -> Vec<ProxyOutboundSpec> {
    let lines: Vec<&str> = yaml.lines().collect();
    let start_idx = match lines.iter().position(|l| l.trim().starts_with("proxies:")) {
        Some(idx) => idx,
        None => return Vec::new(),
    };

    let mut items: Vec<BTreeMap<String, String>> = Vec::new();
    let mut current: Option<BTreeMap<String, String>> = None;

    for raw_line in lines.iter().skip(start_idx + 1) {
        let trimmed = raw_line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        if !raw_line.starts_with(|c: char| c.is_whitespace()) && trimmed.ends_with(':') {
            break;
        }

        if let Some(rest) = trimmed.strip_prefix("- ") {
            if let Some(map) = current.take() {
                if !map.is_empty() {
                    items.push(map);
                }
            }
            let mut map = BTreeMap::new();
            let rest = rest.trim();
            if rest.starts_with('{') && rest.ends_with('}') {
                let inner = &rest[1..rest.len() - 1];
                for pair in inner.split(',') {
                    if let Some(eq) = pair.find(':') {
                        if eq > 0 {
                            let key = pair[..eq].trim().to_ascii_lowercase();
                            let val = pair[eq + 1..]
                                .trim()
                                .trim_matches(|c| c == '"' || c == '\'');
                            map.insert(key, val.to_string());
                        }
                    }
                }
                items.push(map);
                current = None;
                continue;
            }
            if let Some(eq) = rest.find(':') {
                if eq > 0 {
                    let key = rest[..eq].trim().to_ascii_lowercase();
                    let val = rest[eq + 1..]
                        .trim()
                        .trim_matches(|c| c == '"' || c == '\'');
                    map.insert(key, val.to_string());
                }
            }
            current = Some(map);
        } else if let Some(map) = current.as_mut() {
            if let Some(eq) = trimmed.find(':') {
                if eq > 0 {
                    let key = trimmed[..eq].trim().to_ascii_lowercase();
                    let val = trimmed[eq + 1..]
                        .trim()
                        .trim_matches(|c| c == '"' || c == '\'');
                    if !key.is_empty() && !val.is_empty() {
                        map.insert(key, val.to_string());
                    }
                }
            }
        }
    }
    if let Some(map) = current {
        if !map.is_empty() {
            items.push(map);
        }
    }

    let mut result = Vec::new();
    for m in items {
        let get = |k: &str| -> Option<&str> { m.get(k).map(String::as_str) };
        let type_ = match get("type") {
            Some(t) => t.trim().to_ascii_lowercase(),
            None => continue,
        };
        let server = match get("server") {
            Some(s) => s.to_string(),
            None => continue,
        };
        let port = parse_port_value(get("port"));
        let name = get("name").unwrap_or("").to_string();
        let name = if name.is_empty() {
            format!("{server}:{port}")
        } else {
            name
        };

        let spec: ProxyOutboundSpec = match type_.as_str() {
            "vless" => {
                let uuid = match get("uuid") {
                    Some(u) => u.to_string(),
                    None => continue,
                };
                let flow = get("flow")
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .map(str::to_string);
                ProxyOutboundSpec {
                    protocol: ProxyProtocol::Vless,
                    name,
                    host: server,
                    port,
                    uuid_or_password: uuid,
                    flow,
                    network: get("network").unwrap_or("tcp").to_string(),
                    tls_enabled: is_truthy(get("tls")) || get("public-key").is_some(),
                    sni: get("servername").or_else(|| get("sni")).map(str::to_string),
                    insecure: is_truthy(get("skip-cert-verify")),
                    fingerprint: get("client-fingerprint").map(str::to_string),
                    reality_public_key: get("public-key").map(str::to_string),
                    reality_short_id: get("short-id").map(str::to_string),
                    transport_path: get("path").map(str::to_string),
                    transport_host: get("host").map(str::to_string),
                    grpc_service_name: get("grpc-service-name").map(str::to_string),
                    ..Default::default()
                }
            }
            "hysteria2" => {
                let password = match get("password").or_else(|| get("auth")) {
                    Some(p) => p.to_string(),
                    None => continue,
                };
                ProxyOutboundSpec {
                    protocol: ProxyProtocol::Hysteria2,
                    name,
                    host: server.clone(),
                    port,
                    uuid_or_password: password,
                    tls_enabled: true,
                    sni: Some(get("sni").unwrap_or(server.as_str()).to_string()),
                    insecure: is_truthy(get("skip-cert-verify")),
                    hy2_obfs_type: get("obfs")
                        .map(str::trim)
                        .filter(|s| !s.is_empty() && !s.eq_ignore_ascii_case("none"))
                        .map(str::to_string),
                    hy2_obfs_password: get("obfs-password").map(str::to_string),
                    hy2_up_mbps: parse_mbps(get("up")),
                    hy2_down_mbps: parse_mbps(get("down")),
                    ..Default::default()
                }
            }
            "trojan" => {
                let password = match get("password") {
                    Some(p) => p.to_string(),
                    None => continue,
                };
                ProxyOutboundSpec {
                    protocol: ProxyProtocol::Trojan,
                    name,
                    host: server.clone(),
                    port,
                    uuid_or_password: password,
                    network: get("network").unwrap_or("tcp").to_string(),
                    tls_enabled: true,
                    sni: Some(get("sni").unwrap_or(server.as_str()).to_string()),
                    insecure: is_truthy(get("skip-cert-verify")),
                    fingerprint: get("client-fingerprint").map(str::to_string),
                    ..Default::default()
                }
            }
            "vmess" => {
                let uuid = match get("uuid") {
                    Some(u) => u.to_string(),
                    None => continue,
                };
                ProxyOutboundSpec {
                    protocol: ProxyProtocol::Vmess,
                    name,
                    host: server,
                    port,
                    uuid_or_password: uuid,
                    network: get("network").unwrap_or("tcp").to_string(),
                    tls_enabled: is_truthy(get("tls")),
                    sni: get("servername").or_else(|| get("sni")).map(str::to_string),
                    vmess_alter_id: get("alterid")
                        .and_then(|v| v.parse::<i32>().ok())
                        .unwrap_or(0),
                    vmess_security: get("cipher").unwrap_or("auto").to_string(),
                    ..Default::default()
                }
            }
            "ss" => {
                let password = match get("password") {
                    Some(p) => p.to_string(),
                    None => continue,
                };
                ProxyOutboundSpec {
                    protocol: ProxyProtocol::Shadowsocks,
                    name,
                    host: server,
                    port,
                    uuid_or_password: password,
                    ss_method: Some(get("cipher").unwrap_or("aes-256-gcm").to_string()),
                    ..Default::default()
                }
            }
            _ => continue,
        };
        result.push(finalize(spec));
    }

    result
}
