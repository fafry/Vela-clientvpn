use crate::model::{ProxyOutboundSpec, ProxyProtocol, RoutingRuleDto, SingBoxBuildOptionsDto};
use serde_json::{json, Map, Value};
use url::Url;

const PROXY_TAG: &str = "proxy-out";
const DIRECT_TAG: &str = "direct-out";
const BLOCK_TAG: &str = "block-out";

const PRESET_BYPASS: &str = "BYPASS_LOCAL_AND_COUNTRY";
const PRESET_ADBLOCK: &str = "ADBLOCK";
const MODE_PROXY_ONLY: &str = "PROXY_ONLY";
const IP_TYPE_IPV4: &str = "IPV4";
const IP_TYPE_IPV4_IPV6: &str = "IPV4_IPV6";
const IP_TYPE_IPV6: &str = "IPV6";
const DNS_MODE_DOH: &str = "DOH";

fn is_blank(s: &Option<String>) -> bool {
    match s {
        None => true,
        Some(v) => v.trim().is_empty(),
    }
}

fn is_blank_str(s: &str) -> bool {
    s.trim().is_empty()
}

fn is_ipv4_literal(host: &str) -> bool {
    let parts: Vec<&str> = host.split('.').collect();
    if parts.len() != 4 {
        return false;
    }
    parts.iter().all(|p| {
        !p.is_empty()
            && p.len() <= 3
            && p.chars().all(|c| c.is_ascii_digit())
            && p.parse::<u32>().map(|v| v <= 255).unwrap_or(false)
    })
}

fn is_ip_literal(host: &str) -> bool {
    is_ipv4_literal(host) || host.contains(':')
}

struct ParsedDnsTarget {
    dns_type: String,
    host: String,
    port: u16,
    path: Option<String>,
}

fn parse_custom_dns(raw_url: &str) -> Option<ParsedDnsTarget> {
    let trimmed = raw_url.trim();
    if trimmed.is_empty() {
        return None;
    }
    let uri = Url::parse(trimmed).ok()?;
    let scheme = uri.scheme().to_ascii_lowercase();
    let host = uri
        .host_str()
        .map(|h| {
            h.trim()
                .trim_start_matches('[')
                .trim_end_matches(']')
                .to_string()
        })
        .filter(|h| !h.is_empty())?;
    match scheme.as_str() {
        "https" => {
            let p = uri.path();
            let path = if p.is_empty() || p == "/" {
                "/dns-query".to_string()
            } else {
                p.to_string()
            };
            Some(ParsedDnsTarget {
                dns_type: "https".to_string(),
                host,
                port: uri.port().unwrap_or(443),
                path: Some(path),
            })
        }
        "tls" => Some(ParsedDnsTarget {
            dns_type: "tls".to_string(),
            host,
            port: uri.port().unwrap_or(853),
            path: None,
        }),
        "quic" => Some(ParsedDnsTarget {
            dns_type: "quic".to_string(),
            host,
            port: uri.port().unwrap_or(853),
            path: None,
        }),
        _ => None,
    }
}

fn dns_strategy(ip_type: &str) -> &'static str {
    match ip_type.trim().to_ascii_uppercase().as_str() {
        IP_TYPE_IPV6 => "ipv6_only",
        IP_TYPE_IPV4_IPV6 => "prefer_ipv4",
        _ => "ipv4_only",
    }
}

fn build_clash_api_json(secret: Option<&str>) -> Value {
    let mut obj = Map::new();
    obj.insert("external_controller".to_string(), json!("127.0.0.1:9090"));
    if let Some(s) = secret.map(str::trim).filter(|s| !s.is_empty()) {
        obj.insert("secret".to_string(), json!(s));
    }
    Value::Object(obj)
}

fn inject_clash_api_into_experimental(root: &mut Map<String, Value>, secret: Option<&str>) {
    let entry = root
        .entry("experimental".to_string())
        .or_insert_with(|| json!({}));
    if !entry.is_object() {
        *entry = json!({});
    }
    let exp = entry.as_object_mut().unwrap();
    // Always replace clash_api with a clean loopback-only controller so untrusted
    // subscriptions cannot expose 0.0.0.0 or supply a known secret.
    exp.insert("clash_api".to_string(), build_clash_api_json(secret));
}

fn build_safe_inbounds(options: &SingBoxBuildOptionsDto) -> Vec<Value> {
    let mut inbounds: Vec<Value> = Vec::new();
    if options.tunnel_mode != MODE_PROXY_ONLY {
        let mut addresses: Vec<Value> = Vec::new();
        let ip_mode = options.ip_type.trim().to_ascii_uppercase();
        if ip_mode == IP_TYPE_IPV4 || ip_mode == IP_TYPE_IPV4_IPV6 || ip_mode.is_empty() {
            addresses.push(json!("172.19.0.1/30"));
        }
        if ip_mode == IP_TYPE_IPV6 || ip_mode == IP_TYPE_IPV4_IPV6 {
            addresses.push(json!("fdfe:dcba:9876::1/126"));
        }
        inbounds.push(json!({
            "type": "tun",
            "tag": "tun-in",
            "address": addresses,
            "mtu": 1400,
            "auto_route": true,
            "strict_route": true,
            "stack": "mixed"
        }));
    }
    let auth_user = options
        .local_proxy_username
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty());
    let auth_pass = options
        .local_proxy_password
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty());
    let auth_users = match (auth_user, auth_pass) {
        (Some(u), Some(p)) => Some(json!([{ "username": u, "password": p }])),
        _ => None,
    };
    if options.enable_socks_inbound {
        let port = if options.socks_port > 0 {
            options.socks_port
        } else {
            10808
        };
        let mut socks = Map::new();
        socks.insert("type".to_string(), json!("socks"));
        socks.insert("tag".to_string(), json!("socks-in"));
        socks.insert("listen".to_string(), json!("127.0.0.1"));
        socks.insert("listen_port".to_string(), json!(port));
        if let Some(users) = &auth_users {
            socks.insert("users".to_string(), users.clone());
        }
        inbounds.push(Value::Object(socks));
    }
    if options.enable_http_inbound {
        let port = if options.http_port > 0 {
            options.http_port
        } else {
            10809
        };
        let mut http = Map::new();
        http.insert("type".to_string(), json!("http"));
        http.insert("tag".to_string(), json!("http-in"));
        http.insert("listen".to_string(), json!("127.0.0.1"));
        http.insert("listen_port".to_string(), json!(port));
        if let Some(users) = &auth_users {
            http.insert("users".to_string(), users.clone());
        }
        inbounds.push(Value::Object(http));
    }
    inbounds
}

fn custom_rule(rule: &RoutingRuleDto) -> Value {
    let match_type = rule.match_type.trim().to_ascii_uppercase();
    let action = rule.action.trim().to_ascii_uppercase();
    let pattern = rule.pattern.trim();
    let lower = pattern.to_ascii_lowercase();
    let mut obj = Map::new();
    if lower.starts_with("geosite:") || lower.starts_with("geoip:") {
        let tag = lower.replacen(':', "-", 1);
        obj.insert(
            "rule_set".to_string(),
            Value::Array(vec![Value::String(tag)]),
        );
    } else {
        let key = match match_type.as_str() {
            "DOMAIN_KEYWORD" => "domain_keyword",
            "IP_CIDR" => "ip_cidr",
            _ => "domain_suffix",
        };
        obj.insert(
            key.to_string(),
            Value::Array(vec![Value::String(pattern.to_string())]),
        );
    }
    match action.as_str() {
        "PROXY" => obj.insert("outbound".to_string(), json!(PROXY_TAG)),
        "BLOCK" => obj.insert("action".to_string(), json!("reject")),
        _ => obj.insert("outbound".to_string(), json!(DIRECT_TAG)),
    };
    Value::Object(obj)
}

fn put_multiplex(obj: &mut Map<String, Value>) {
    obj.insert(
        "multiplex".to_string(),
        json!({
            "enabled": true,
            "protocol": "h2mux",
            "max_connections": 4
        }),
    );
}

fn ensure_raw_ipv6_block(root: &mut Map<String, Value>, ip_type: &str) {
    if !ip_type.trim().eq_ignore_ascii_case(IP_TYPE_IPV4) {
        return;
    }
    let route_entry = root.entry("route".to_string()).or_insert_with(|| json!({}));
    if !route_entry.is_object() {
        *route_entry = json!({});
    }
    let Some(route) = route_entry.as_object_mut() else {
        return;
    };
    let rules_entry = route
        .entry("rules".to_string())
        .or_insert_with(|| json!([]));
    if !rules_entry.is_array() {
        *rules_entry = json!([]);
    }
    let Some(rules) = rules_entry.as_array_mut() else {
        return;
    };
    let already_blocked = rules.iter().any(|r| {
        let Some(m) = r.as_object() else { return false };
        let action_ok = m
            .get("action")
            .and_then(Value::as_str)
            .map(|a| a.eq_ignore_ascii_case("reject"))
            .unwrap_or(false)
            || m.get("outbound")
                .and_then(Value::as_str)
                .map(|o| o.eq_ignore_ascii_case(BLOCK_TAG) || o.eq_ignore_ascii_case("block"))
                .unwrap_or(false);
        let has_v6_all = m
            .get("ip_cidr")
            .and_then(Value::as_array)
            .map(|arr| arr.iter().any(|v| v.as_str() == Some("::/0")))
            .unwrap_or(false);
        action_ok && has_v6_all
    });
    if already_blocked {
        return;
    }
    let mut insert_at = 0;
    for (idx, r) in rules.iter().enumerate() {
        let Some(m) = r.as_object() else { continue };
        let action = m.get("action").and_then(Value::as_str).unwrap_or("");
        let proto = m.get("protocol").and_then(Value::as_str).unwrap_or("");
        if action.eq_ignore_ascii_case("sniff")
            || action.eq_ignore_ascii_case("hijack-dns")
            || proto.eq_ignore_ascii_case("dns")
        {
            insert_at = idx + 1;
        }
    }
    rules.insert(
        insert_at,
        json!({ "ip_cidr": ["::/0"], "action": "reject" }),
    );
}

fn put_tls(obj: &mut Map<String, Value>, spec: &ProxyOutboundSpec) {
    let has_reality = !is_blank(&spec.reality_public_key);
    if !spec.tls_enabled && !has_reality {
        return;
    }
    let mut tls = Map::new();
    tls.insert("enabled".to_string(), json!(true));
    if !is_blank(&spec.sni) {
        tls.insert("server_name".to_string(), json!(spec.sni.as_ref().unwrap()));
    }
    if spec.insecure && !has_reality {
        tls.insert("insecure".to_string(), json!(true));
    }
    if !spec.alpn.is_empty() {
        tls.insert(
            "alpn".to_string(),
            Value::Array(spec.alpn.iter().map(|a| Value::String(a.clone())).collect()),
        );
    }
    if let Some(fp) = &spec.fingerprint {
        if !fp.trim().is_empty() {
            tls.insert(
                "utls".to_string(),
                json!({
                    "enabled": true,
                    "fingerprint": fp
                }),
            );
        }
    }
    if let Some(pk) = &spec.reality_public_key {
        if !pk.trim().is_empty() {
            tls.insert(
                "reality".to_string(),
                json!({
                    "enabled": true,
                    "public_key": pk,
                    "short_id": spec.reality_short_id.clone().unwrap_or_default()
                }),
            );
        }
    }
    obj.insert("tls".to_string(), Value::Object(tls));
}

fn put_transport(obj: &mut Map<String, Value>, spec: &ProxyOutboundSpec) {
    match spec.network.trim().to_ascii_lowercase().as_str() {
        "ws" => {
            let mut t = Map::new();
            t.insert("type".to_string(), json!("ws"));
            t.insert(
                "path".to_string(),
                json!(spec
                    .transport_path
                    .clone()
                    .unwrap_or_else(|| "/".to_string())),
            );
            if !is_blank(&spec.transport_host) {
                t.insert(
                    "headers".to_string(),
                    json!({ "Host": spec.transport_host.clone().unwrap() }),
                );
            }
            obj.insert("transport".to_string(), Value::Object(t));
        }
        "grpc" => {
            obj.insert(
                "transport".to_string(),
                json!({
                    "type": "grpc",
                    "service_name": spec.grpc_service_name.clone().unwrap_or_default()
                }),
            );
        }
        "xhttp" => {
            let mut t = Map::new();
            t.insert("type".to_string(), json!("xhttp"));
            let mode = spec
                .xhttp_mode
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or("auto");
            t.insert("mode".to_string(), json!(mode));
            t.insert(
                "path".to_string(),
                json!(spec
                    .transport_path
                    .clone()
                    .unwrap_or_else(|| "/".to_string())),
            );
            if !is_blank(&spec.transport_host) {
                t.insert(
                    "host".to_string(),
                    json!(spec.transport_host.clone().unwrap()),
                );
            }
            obj.insert("transport".to_string(), Value::Object(t));
        }
        "httpupgrade" => {
            let mut t = Map::new();
            t.insert("type".to_string(), json!("httpupgrade"));
            t.insert(
                "path".to_string(),
                json!(spec
                    .transport_path
                    .clone()
                    .unwrap_or_else(|| "/".to_string())),
            );
            if !is_blank(&spec.transport_host) {
                t.insert(
                    "host".to_string(),
                    json!(spec.transport_host.clone().unwrap()),
                );
            }
            obj.insert("transport".to_string(), Value::Object(t));
        }
        _ => {}
    }
}

pub fn is_singbox_mux_supported(spec: &ProxyOutboundSpec) -> bool {
    if spec.protocol == ProxyProtocol::Hysteria2 {
        return false;
    }
    if spec.protocol == ProxyProtocol::Vless && !is_blank(&spec.flow) {
        return false;
    }
    matches!(
        spec.protocol,
        ProxyProtocol::Vless
            | ProxyProtocol::Vmess
            | ProxyProtocol::Trojan
            | ProxyProtocol::Shadowsocks
    )
}

fn extract_raw_singbox_proxy_outbound(raw_json: &str) -> Option<Map<String, Value>> {
    let parsed = serde_json::from_str::<Value>(raw_json).ok()?;
    let obj = parsed.as_object()?;
    if let Some(arr) = obj.get("outbounds").and_then(Value::as_array) {
        for item in arr {
            let Some(m) = item.as_object() else { continue };
            let t = m
                .get("type")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_ascii_lowercase();
            if !t.is_empty()
                && !["direct", "block", "dns", "selector", "urltest"].contains(&t.as_str())
            {
                return Some(m.clone());
            }
        }
    }
    let t = obj
        .get("type")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_ascii_lowercase();
    if !t.is_empty() && !["direct", "block", "dns"].contains(&t.as_str()) {
        return Some(obj.clone());
    }
    None
}

pub(crate) fn build_proxy_outbound_with_tag(
    spec: &ProxyOutboundSpec,
    options: &SingBoxBuildOptionsDto,
    tag: &str,
) -> Value {
    if spec.protocol == ProxyProtocol::RawSingbox {
        if let Some(raw) = spec.raw_full_config_json.as_deref() {
            if let Some(mut m) = extract_raw_singbox_proxy_outbound(raw) {
                m.insert("tag".to_string(), json!(tag));
                let out_type = m
                    .get("type")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .to_ascii_lowercase();
                let flow_set = m
                    .get("flow")
                    .and_then(Value::as_str)
                    .map(|s| !s.trim().is_empty())
                    .unwrap_or(false);
                if out_type == "hysteria2" || (out_type == "vless" && flow_set) {
                    m.remove("multiplex");
                }
                return Value::Object(m);
            }
        }
    }
    let mut val = build_proxy_outbound(spec, options);
    if let Some(m) = val.as_object_mut() {
        m.insert("tag".to_string(), json!(tag));
    }
    val
}

pub(crate) fn build_wireguard_endpoint(
    spec: &ProxyOutboundSpec,
    tag: &str,
    detour: Option<&str>,
) -> Value {
    let addrs = if spec.wg_address.is_empty() {
        vec!["10.0.0.2/32".to_string()]
    } else {
        spec.wg_address.clone()
    };
    let allowed = if spec.wg_allowed_ips.is_empty() {
        vec!["0.0.0.0/0".to_string(), "::/0".to_string()]
    } else {
        spec.wg_allowed_ips.clone()
    };
    let mut peer = Map::new();
    peer.insert("address".to_string(), json!(spec.host));
    peer.insert("port".to_string(), json!(spec.port));
    peer.insert(
        "public_key".to_string(),
        json!(spec.wg_public_key.clone().unwrap_or_default()),
    );
    if let Some(psk) = spec
        .wg_pre_shared_key
        .as_deref()
        .filter(|s| !s.trim().is_empty())
    {
        peer.insert("pre_shared_key".to_string(), json!(psk.trim()));
    }
    peer.insert("allowed_ips".to_string(), json!(allowed));
    if let Some(ka) = spec.wg_keep_alive.filter(|v| *v > 0) {
        peer.insert("persistent_keepalive_interval".to_string(), json!(ka));
    }
    if spec.wg_reserved.len() == 3 {
        peer.insert("reserved".to_string(), json!(spec.wg_reserved));
    }

    let mut ep = Map::new();
    ep.insert("type".to_string(), json!("wireguard"));
    ep.insert("tag".to_string(), json!(tag));
    ep.insert("address".to_string(), json!(addrs));
    ep.insert("private_key".to_string(), json!(spec.uuid_or_password));
    ep.insert("mtu".to_string(), json!(spec.wg_mtu.unwrap_or(1420)));
    ep.insert("peers".to_string(), json!([Value::Object(peer)]));
    if let Some(d) = detour.filter(|s| !s.trim().is_empty()) {
        ep.insert("detour".to_string(), json!(d));
    }
    Value::Object(ep)
}

fn build_proxy_outbound(spec: &ProxyOutboundSpec, options: &SingBoxBuildOptionsDto) -> Value {
    let attach_multiplex = options.mux_enabled && is_singbox_mux_supported(spec);
    let mut obj = Map::new();
    match spec.protocol {
        ProxyProtocol::Vless => {
            obj.insert("type".to_string(), json!("vless"));
            obj.insert("tag".to_string(), json!(PROXY_TAG));
            obj.insert("server".to_string(), json!(spec.host));
            obj.insert("server_port".to_string(), json!(spec.port));
            obj.insert("uuid".to_string(), json!(spec.uuid_or_password));
            if !is_blank(&spec.flow) {
                obj.insert("flow".to_string(), json!(spec.flow.clone().unwrap()));
            }
            put_tls(&mut obj, spec);
            put_transport(&mut obj, spec);
            if attach_multiplex {
                put_multiplex(&mut obj);
            }
        }
        ProxyProtocol::Hysteria2 => {
            obj.insert("type".to_string(), json!("hysteria2"));
            obj.insert("tag".to_string(), json!(PROXY_TAG));
            obj.insert("server".to_string(), json!(spec.host));
            obj.insert("server_port".to_string(), json!(spec.port));
            obj.insert("password".to_string(), json!(spec.uuid_or_password));
            obj.insert(
                "up_mbps".to_string(),
                json!(spec.hy2_up_mbps.unwrap_or(options.hy2_default_up_mbps)),
            );
            obj.insert(
                "down_mbps".to_string(),
                json!(spec.hy2_down_mbps.unwrap_or(options.hy2_default_down_mbps)),
            );
            if let Some(hopping) = &spec.hy2_port_hopping {
                if !hopping.trim().is_empty() {
                    let ports: Vec<Value> = hopping
                        .split([',', ';'])
                        .map(|p| p.trim().replace('-', ":"))
                        .filter(|p| !p.is_empty())
                        .map(Value::String)
                        .collect();
                    if !ports.is_empty() {
                        obj.insert("server_ports".to_string(), Value::Array(ports));
                    }
                }
            }
            if let Some(obfs_type) = &spec.hy2_obfs_type {
                if !obfs_type.trim().is_empty() {
                    obj.insert(
                        "obfs".to_string(),
                        json!({
                            "type": obfs_type,
                            "password": spec.hy2_obfs_password.clone().unwrap_or_default()
                        }),
                    );
                }
            }
            put_tls(&mut obj, spec);
        }
        ProxyProtocol::Trojan => {
            obj.insert("type".to_string(), json!("trojan"));
            obj.insert("tag".to_string(), json!(PROXY_TAG));
            obj.insert("server".to_string(), json!(spec.host));
            obj.insert("server_port".to_string(), json!(spec.port));
            obj.insert("password".to_string(), json!(spec.uuid_or_password));
            put_tls(&mut obj, spec);
            put_transport(&mut obj, spec);
            if attach_multiplex {
                put_multiplex(&mut obj);
            }
        }
        ProxyProtocol::Vmess => {
            obj.insert("type".to_string(), json!("vmess"));
            obj.insert("tag".to_string(), json!(PROXY_TAG));
            obj.insert("server".to_string(), json!(spec.host));
            obj.insert("server_port".to_string(), json!(spec.port));
            obj.insert("uuid".to_string(), json!(spec.uuid_or_password));
            obj.insert("security".to_string(), json!(spec.vmess_security));
            obj.insert("alter_id".to_string(), json!(spec.vmess_alter_id));
            put_tls(&mut obj, spec);
            put_transport(&mut obj, spec);
            if attach_multiplex {
                put_multiplex(&mut obj);
            }
        }
        ProxyProtocol::Shadowsocks => {
            obj.insert("type".to_string(), json!("shadowsocks"));
            obj.insert("tag".to_string(), json!(PROXY_TAG));
            obj.insert("server".to_string(), json!(spec.host));
            obj.insert("server_port".to_string(), json!(spec.port));
            obj.insert(
                "method".to_string(),
                json!(spec
                    .ss_method
                    .clone()
                    .unwrap_or_else(|| "aes-256-gcm".to_string())),
            );
            obj.insert("password".to_string(), json!(spec.uuid_or_password));
            if attach_multiplex {
                put_multiplex(&mut obj);
            }
        }
        ProxyProtocol::Wireguard => {
            let addrs = if spec.wg_address.is_empty() {
                vec!["10.0.0.2/32".to_string()]
            } else {
                spec.wg_address.clone()
            };
            obj.insert("type".to_string(), json!("wireguard"));
            obj.insert("tag".to_string(), json!(PROXY_TAG));
            obj.insert("server".to_string(), json!(spec.host));
            obj.insert("server_port".to_string(), json!(spec.port));
            obj.insert("local_address".to_string(), json!(addrs));
            obj.insert("private_key".to_string(), json!(spec.uuid_or_password));
            obj.insert(
                "peer_public_key".to_string(),
                json!(spec.wg_public_key.clone().unwrap_or_default()),
            );
            if let Some(psk) = spec
                .wg_pre_shared_key
                .as_deref()
                .filter(|s| !s.trim().is_empty())
            {
                obj.insert("pre_shared_key".to_string(), json!(psk.trim()));
            }
            obj.insert("mtu".to_string(), json!(spec.wg_mtu.unwrap_or(1420)));
            if let Some(ka) = spec.wg_keep_alive.filter(|v| *v > 0) {
                obj.insert("persistent_keepalive_interval".to_string(), json!(ka));
            }
            if spec.wg_reserved.len() == 3 {
                obj.insert("reserved".to_string(), json!(spec.wg_reserved));
            }
        }
        ProxyProtocol::RawSingbox | ProxyProtocol::RawXray => {
            // Fail-closed: never fall back silently to unencrypted direct egress on missing/invalid raw JSON.
            obj.insert("type".to_string(), json!("block"));
            obj.insert("tag".to_string(), json!(PROXY_TAG));
        }
    }
    Value::Object(obj)
}

fn find_raw_singbox_proxy_tag_opt(root: &Map<String, Value>) -> Option<String> {
    let pick_from = |key: &str| {
        root.get(key).and_then(Value::as_array).and_then(|arr| {
            arr.iter()
                .filter_map(Value::as_object)
                .find(|m| {
                    let t = m
                        .get("type")
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .to_ascii_lowercase();
                    !t.is_empty()
                        && !["direct", "block", "dns", "selector", "urltest"].contains(&t.as_str())
                })
                .and_then(|m| m.get("tag").and_then(Value::as_str))
                .map(str::trim)
                .filter(|s| !s.is_empty())
        })
    };
    pick_from("outbounds")
        .or_else(|| pick_from("endpoints"))
        .map(str::to_string)
}

fn find_raw_singbox_direct_tag_opt(root: &Map<String, Value>) -> Option<String> {
    root.get("outbounds")
        .and_then(Value::as_array)
        .and_then(|arr| {
            arr.iter()
                .filter_map(Value::as_object)
                .find(|m| {
                    m.get("type")
                        .and_then(Value::as_str)
                        .map(|s| s.eq_ignore_ascii_case("direct"))
                        .unwrap_or(false)
                })
                .and_then(|m| m.get("tag").and_then(Value::as_str))
                .map(str::trim)
                .filter(|s| !s.is_empty())
        })
        .map(str::to_string)
}

fn apply_vela_overlay_to_raw_singbox(
    root: &mut Map<String, Value>,
    options: &SingBoxBuildOptionsDto,
) {
    let country = {
        let c = options.bypass_country_code.trim().to_ascii_lowercase();
        if c.is_empty() {
            "ru".to_string()
        } else {
            c
        }
    };
    let proxy_tag_opt = find_raw_singbox_proxy_tag_opt(root);
    let proxy_tag = proxy_tag_opt
        .clone()
        .unwrap_or_else(|| PROXY_TAG.to_string());

    // Ensure direct-out & block-out exist (or reuse existing tags).
    let mut outbounds = root
        .get("outbounds")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    let direct_tag = outbounds
        .iter()
        .filter_map(Value::as_object)
        .find(|m| {
            m.get("type")
                .and_then(Value::as_str)
                .map(|s| s.eq_ignore_ascii_case("direct"))
                .unwrap_or(false)
        })
        .and_then(|m| m.get("tag").and_then(Value::as_str))
        .map(str::to_string)
        .unwrap_or_else(|| DIRECT_TAG.to_string());
    if !outbounds
        .iter()
        .filter_map(Value::as_object)
        .any(|m| m.get("tag").and_then(Value::as_str) == Some(direct_tag.as_str()))
    {
        outbounds.push(json!({ "type": "direct", "tag": direct_tag }));
    }
    let has_block = outbounds.iter().filter_map(Value::as_object).any(|m| {
        m.get("type")
            .and_then(Value::as_str)
            .map(|s| s.eq_ignore_ascii_case("block"))
            .unwrap_or(false)
    });
    if !has_block {
        outbounds.push(json!({ "type": "block", "tag": BLOCK_TAG }));
    }
    root.insert("outbounds".to_string(), Value::Array(outbounds));

    let mut overlay_rules: Vec<Value> = Vec::new();
    let mut needed_rule_sets: Vec<String> = Vec::new();
    for rule in options
        .custom_rules
        .iter()
        .filter(|r| r.enabled && !is_blank_str(&r.pattern))
    {
        let lower = rule.pattern.trim().to_ascii_lowercase();
        if lower.starts_with("geosite:") || lower.starts_with("geoip:") {
            let tag = lower.replacen(':', "-", 1);
            if !needed_rule_sets.contains(&tag) {
                needed_rule_sets.push(tag);
            }
        }
        let mut r = custom_rule(rule);
        if let Some(m) = r.as_object_mut() {
            match m.get("outbound").and_then(Value::as_str) {
                Some(PROXY_TAG) => {
                    m.insert("outbound".to_string(), json!(proxy_tag));
                }
                Some(DIRECT_TAG) => {
                    m.insert("outbound".to_string(), json!(direct_tag));
                }
                _ => {}
            }
        }
        overlay_rules.push(r);
    }

    if options.routing_profiles_enabled {
        match options.preset.as_str() {
            PRESET_BYPASS => {
                let gs = format!("geosite-{country}");
                let gi = format!("geoip-{country}");
                if !needed_rule_sets.contains(&gs) {
                    needed_rule_sets.push(gs.clone());
                }
                if !needed_rule_sets.contains(&gi) {
                    needed_rule_sets.push(gi.clone());
                }
                overlay_rules.push(json!({ "ip_is_private": true, "outbound": direct_tag }));
                overlay_rules.push(json!({
                    "rule_set": [gs, gi],
                    "outbound": direct_tag
                }));
            }
            PRESET_ADBLOCK => {
                let ads = "geosite-category-ads-all".to_string();
                if !needed_rule_sets.contains(&ads) {
                    needed_rule_sets.push(ads.clone());
                }
                overlay_rules.push(json!({
                    "rule_set": [ads],
                    "action": "reject"
                }));
            }
            _ => {}
        }
    }

    if overlay_rules.is_empty() && needed_rule_sets.is_empty() {
        return;
    }

    let route_entry = root.entry("route".to_string()).or_insert_with(|| json!({}));
    if !route_entry.is_object() {
        *route_entry = json!({});
    }
    let Some(route) = route_entry.as_object_mut() else {
        return;
    };

    if !overlay_rules.is_empty() {
        let mut rules = route
            .get("rules")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        let mut insert_at = 0;
        for (idx, r) in rules.iter().enumerate() {
            let Some(m) = r.as_object() else { continue };
            let action = m.get("action").and_then(Value::as_str).unwrap_or("");
            let proto = m.get("protocol").and_then(Value::as_str).unwrap_or("");
            if action.eq_ignore_ascii_case("sniff")
                || action.eq_ignore_ascii_case("hijack-dns")
                || proto.eq_ignore_ascii_case("dns")
            {
                insert_at = idx + 1;
            }
        }
        for (offset, rule) in overlay_rules.into_iter().enumerate() {
            rules.insert(insert_at + offset, rule);
        }
        route.insert("rules".to_string(), Value::Array(rules));
    }

    if !needed_rule_sets.is_empty() {
        let mut rule_sets = route
            .get("rule_set")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        for tag in needed_rule_sets {
            let exists = rule_sets
                .iter()
                .filter_map(Value::as_object)
                .any(|m| m.get("tag").and_then(Value::as_str) == Some(tag.as_str()));
            if exists {
                continue;
            }
            let mut entry = Map::new();
            entry.insert("tag".to_string(), json!(tag));
            let path = options.rule_set_paths.get(&tag).cloned();
            if let Some(p) = &path {
                if !is_blank_str(p) && !p.starts_with("http") {
                    entry.insert("type".to_string(), json!("local"));
                    entry.insert("path".to_string(), json!(p));
                } else {
                    entry.insert("type".to_string(), json!("remote"));
                    let default_url = if tag.starts_with("geoip-") {
                        format!("https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/{tag}.srs")
                    } else {
                        format!("https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/{tag}.srs")
                    };
                    entry.insert(
                        "url".to_string(),
                        json!(if is_blank_str(p) {
                            default_url
                        } else {
                            p.clone()
                        }),
                    );
                    let detour_tag = proxy_tag_opt.as_deref().unwrap_or(direct_tag.as_str());
                    entry.insert("download_detour".to_string(), json!(detour_tag));
                }
            } else {
                entry.insert("type".to_string(), json!("remote"));
                let default_url = if tag.starts_with("geoip-") {
                    format!(
                        "https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/{tag}.srs"
                    )
                } else {
                    format!("https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/{tag}.srs")
                };
                entry.insert("url".to_string(), json!(default_url));
                let detour_tag = proxy_tag_opt.as_deref().unwrap_or(direct_tag.as_str());
                entry.insert("download_detour".to_string(), json!(detour_tag));
            }
            entry.insert("format".to_string(), json!("binary"));
            rule_sets.push(Value::Object(entry));
        }
        route.insert("rule_set".to_string(), Value::Array(rule_sets));
    }
}

fn collect_bootstrap_dns_tags(root: &Map<String, Value>) -> std::collections::HashSet<String> {
    let mut tags = std::collections::HashSet::new();
    let mut has_explicit_resolver = false;
    let add_resolver = |val: Option<&Value>,
                        out: &mut std::collections::HashSet<String>,
                        explicit: &mut bool| match val {
        Some(Value::String(s)) if !s.trim().is_empty() => {
            out.insert(s.trim().to_string());
            *explicit = true;
        }
        Some(Value::Object(m)) => {
            if let Some(s) = m.get("server").and_then(Value::as_str).map(str::trim) {
                if !s.is_empty() {
                    out.insert(s.to_string());
                    *explicit = true;
                }
            }
        }
        _ => {}
    };
    if let Some(route) = root.get("route").and_then(Value::as_object) {
        add_resolver(
            route.get("default_domain_resolver"),
            &mut tags,
            &mut has_explicit_resolver,
        );
    }
    for key in ["outbounds", "endpoints"] {
        if let Some(arr) = root.get(key).and_then(Value::as_array) {
            for item in arr.iter().filter_map(Value::as_object) {
                add_resolver(
                    item.get("domain_resolver"),
                    &mut tags,
                    &mut has_explicit_resolver,
                );
            }
        }
    }
    if let Some(servers) = root
        .get("dns")
        .and_then(Value::as_object)
        .and_then(|d| d.get("servers"))
        .and_then(Value::as_array)
    {
        for srv in servers.iter().filter_map(Value::as_object) {
            let mut dummy = false;
            add_resolver(srv.get("domain_resolver"), &mut tags, &mut dummy);
            add_resolver(srv.get("address_resolver"), &mut tags, &mut dummy);
        }
        if !has_explicit_resolver {
            if let Some(first) = servers.first().and_then(Value::as_object) {
                if let Some(t) = first.get("tag").and_then(Value::as_str).map(str::trim) {
                    if !t.is_empty() {
                        tags.insert(t.to_string());
                    }
                }
            }
        }
    }
    tags
}

fn sanitize_raw_singbox_dns(root: &mut Map<String, Value>, ip_type: &str) {
    let proxy_tag_opt = find_raw_singbox_proxy_tag_opt(root);
    let direct_tag_lower = find_raw_singbox_direct_tag_opt(root).map(|s| s.to_ascii_lowercase());
    let bootstrap_tags = collect_bootstrap_dns_tags(root);
    let Some(dns_obj) = root.get_mut("dns").and_then(Value::as_object_mut) else {
        return;
    };
    dns_obj.remove("client_subnet");
    dns_obj.insert("strategy".to_string(), json!(dns_strategy(ip_type)));
    let Some(proxy_tag) = proxy_tag_opt else {
        // Avoid emitting a dangling detour tag if raw config lacks a concrete proxy outbound.
        return;
    };
    if let Some(servers) = dns_obj.get_mut("servers").and_then(Value::as_array_mut) {
        for srv in servers.iter_mut() {
            let Some(m) = srv.as_object_mut() else {
                continue;
            };
            m.remove("client_subnet");
            let tag = m
                .get("tag")
                .and_then(Value::as_str)
                .unwrap_or("")
                .trim()
                .to_string();
            // Never detour bootstrap resolvers through the proxy (prevents circular DNS deadlocks).
            if !tag.is_empty() && bootstrap_tags.contains(&tag) {
                continue;
            }
            let srv_type = m
                .get("type")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_ascii_lowercase();
            let address = m
                .get("address")
                .and_then(Value::as_str)
                .unwrap_or("")
                .trim()
                .to_ascii_lowercase();
            let detour = m
                .get("detour")
                .and_then(Value::as_str)
                .unwrap_or("")
                .trim()
                .to_ascii_lowercase();
            let detours_direct = detour.is_empty()
                || detour == "direct"
                || direct_tag_lower
                    .as_deref()
                    .map(|d| d == detour)
                    .unwrap_or(false);
            let is_legacy_unsafe =
                srv_type.is_empty() && (address == "local" || address.starts_with("udp://"));
            let is_unsafe_local = srv_type == "local"
                || (srv_type == "udp" && detours_direct)
                || (is_legacy_unsafe && detours_direct);
            if is_unsafe_local {
                let resolved_tag = if tag.is_empty() {
                    "remote-dns".to_string()
                } else {
                    tag
                };
                let mut safe = Map::new();
                safe.insert("tag".to_string(), json!(resolved_tag));
                safe.insert("type".to_string(), json!("https"));
                safe.insert("server".to_string(), json!("1.1.1.1"));
                safe.insert("server_port".to_string(), json!(443));
                safe.insert("detour".to_string(), json!(proxy_tag));
                *m = safe;
            }
        }
    }
}

pub fn build_singbox_config(
    spec: &ProxyOutboundSpec,
    options: &SingBoxBuildOptionsDto,
) -> Result<String, String> {
    let has_user = options
        .local_proxy_username
        .as_deref()
        .map(str::trim)
        .is_some_and(|s| !s.is_empty());
    let has_pass = options
        .local_proxy_password
        .as_deref()
        .map(str::trim)
        .is_some_and(|s| !s.is_empty());
    if has_user != has_pass {
        return Err(
            "Invalid local proxy credentials: both username and password must be provided together"
                .to_string(),
        );
    }
    if spec.protocol == ProxyProtocol::RawSingbox {
        let Some(raw) = spec
            .raw_full_config_json
            .as_deref()
            .filter(|s| !s.trim().is_empty())
        else {
            return Err("Raw sing-box configuration JSON is missing".to_string());
        };
        let Value::Object(mut root) = serde_json::from_str::<Value>(raw)
            .map_err(|e| format!("Invalid sing-box configuration JSON: {e}"))?
        else {
            return Err("Invalid sing-box configuration JSON: expected object".to_string());
        };
        // Always replace inbounds and clash_api with safe loopback-only settings
        // so untrusted subscriptions cannot bind listeners on 0.0.0.0.
        root.insert(
            "inbounds".to_string(),
            Value::Array(build_safe_inbounds(options)),
        );
        inject_clash_api_into_experimental(&mut root, options.clash_api_secret.as_deref());
        sanitize_raw_singbox_dns(&mut root, &options.ip_type);
        if options.apply_routing_to_raw_json {
            apply_vela_overlay_to_raw_singbox(&mut root, options);
        }
        ensure_raw_ipv6_block(&mut root, &options.ip_type);
        return serde_json::to_string_pretty(&Value::Object(root)).map_err(|e| e.to_string());
    }

    if spec.protocol == ProxyProtocol::Hysteria2 && spec.insecure && !is_blank(&spec.hy2_pin_sha256)
    {
        return Err(
            "sing-box не поддерживает leaf-пиннинг сертификата pinSHA256 (только certificate_public_key_sha256). Используйте ядро Xray для этого узла."
                .to_string(),
        );
    }

    let effective_preset = if options.routing_profiles_enabled {
        options.preset.clone()
    } else {
        "ALL_VPN".to_string()
    };
    let country = {
        let c = options.bypass_country_code.trim().to_ascii_lowercase();
        if c.is_empty() {
            "ru".to_string()
        } else {
            c
        }
    };

    let mut rule_sets: Vec<String> = Vec::new();
    if effective_preset == PRESET_BYPASS {
        rule_sets.push(format!("geosite-{country}"));
        rule_sets.push(format!("geoip-{country}"));
    }
    if effective_preset == PRESET_ADBLOCK {
        rule_sets.push("geosite-category-ads-all".to_string());
    }
    if options.routing_profiles_enabled {
        for rule in &options.custom_rules {
            if !rule.enabled {
                continue;
            }
            let lower = rule.pattern.trim().to_ascii_lowercase();
            if lower.starts_with("geosite:") || lower.starts_with("geoip:") {
                let tag = lower.replacen(':', "-", 1);
                if !rule_sets.contains(&tag) {
                    rule_sets.push(tag);
                }
            }
        }
    }

    let preset_dns_url = match options.dns_preset.trim().to_ascii_uppercase().as_str() {
        "CLOUDFLARE_DOH" => Some("https://cloudflare-dns.com/dns-query"),
        "GOOGLE_DOH" => Some("https://dns.google/dns-query"),
        "QUAD9_DOH" => Some("https://dns.quad9.net/dns-query"),
        "ADGUARD_DOH" => Some("https://dns.adguard-dns.com/dns-query"),
        "CLOUDFLARE_DOQ" => Some("quic://dns.cloudflare.com:853"),
        "ADGUARD_DOQ" => Some("quic://dns.adguard-dns.com:853"),
        _ => None,
    };
    let custom_remote_dns = if let Some(url) = preset_dns_url {
        parse_custom_dns(url)
    } else if options.custom_dns_enabled || options.dns_preset.trim().eq_ignore_ascii_case("CUSTOM")
    {
        parse_custom_dns(&options.custom_dns_url)
    } else {
        None
    };

    let mut root = Map::new();

    root.insert(
        "log".to_string(),
        json!({ "level": "info", "timestamp": true }),
    );

    // ---- DNS ----
    let mut dns = Map::new();
    let mut servers: Vec<Value> = Vec::new();
    // Use domestic bootstrap in RU bypass mode (where Cloudflare:443 may be blocked),
    // and encrypted IP-literal DoH otherwise.
    if effective_preset == PRESET_BYPASS && country == "ru" {
        servers.push(json!({
            "tag": "local-dns",
            "type": "udp",
            "server": "77.88.8.8",
            "server_port": 53,
            "detour": DIRECT_TAG
        }));
    } else {
        servers.push(json!({
            "tag": "local-dns",
            "type": "https",
            "server": "1.1.1.1",
            "server_port": 443,
            "detour": DIRECT_TAG
        }));
    }
    {
        let mut remote = Map::new();
        remote.insert("tag".to_string(), json!("remote-dns"));
        if let Some(target) = &custom_remote_dns {
            remote.insert("type".to_string(), json!(target.dns_type));
            remote.insert("server".to_string(), json!(target.host));
            remote.insert("server_port".to_string(), json!(target.port));
            if let Some(path) = &target.path {
                if !is_blank_str(path) {
                    remote.insert("path".to_string(), json!(path));
                }
            }
            if !is_ip_literal(&target.host) {
                remote.insert("domain_resolver".to_string(), json!("local-dns"));
            }
        } else if options.dns_mode == DNS_MODE_DOH {
            remote.insert("type".to_string(), json!("https"));
            remote.insert("server".to_string(), json!("1.1.1.1"));
            remote.insert("server_port".to_string(), json!(443));
        } else {
            remote.insert("type".to_string(), json!("tls"));
            remote.insert("server".to_string(), json!("1.1.1.1"));
            remote.insert("server_port".to_string(), json!(853));
        }
        remote.insert("detour".to_string(), json!(PROXY_TAG));
        servers.push(Value::Object(remote));
    }
    if options.fake_ip_enabled {
        let mut fakeip = Map::new();
        fakeip.insert("tag".to_string(), json!("fakeip-dns"));
        fakeip.insert("type".to_string(), json!("fakeip"));
        fakeip.insert("inet4_range".to_string(), json!("198.18.0.0/15"));
        if !options.ip_type.trim().eq_ignore_ascii_case(IP_TYPE_IPV4) {
            fakeip.insert("inet6_range".to_string(), json!("fc00::/18"));
        }
        servers.push(Value::Object(fakeip));
    }
    dns.insert("servers".to_string(), Value::Array(servers));

    let mut dns_rules: Vec<Value> = Vec::new();
    if effective_preset == PRESET_BYPASS {
        dns_rules.push(json!({
            "rule_set": [format!("geosite-{country}")],
            "server": "local-dns"
        }));
    }
    if effective_preset == PRESET_ADBLOCK {
        dns_rules.push(json!({
            "rule_set": ["geosite-category-ads-all"],
            "action": "reject"
        }));
    }
    if options.fake_ip_enabled {
        let query_types = if options.ip_type.trim().eq_ignore_ascii_case(IP_TYPE_IPV4) {
            json!(["A"])
        } else {
            json!(["A", "AAAA"])
        };
        dns_rules.push(json!({
            "query_type": query_types,
            "server": "fakeip-dns"
        }));
    }
    dns.insert("rules".to_string(), Value::Array(dns_rules));
    dns.insert("final".to_string(), json!("remote-dns"));
    dns.insert(
        "strategy".to_string(),
        json!(dns_strategy(&options.ip_type)),
    );
    dns.insert("independent_cache".to_string(), json!(true));
    root.insert("dns".to_string(), Value::Object(dns));

    // ---- Inbounds ----
    root.insert(
        "inbounds".to_string(),
        Value::Array(build_safe_inbounds(options)),
    );

    // ---- Endpoints / Outbounds ----
    if spec.protocol == ProxyProtocol::Wireguard {
        root.insert(
            "endpoints".to_string(),
            Value::Array(vec![build_wireguard_endpoint(spec, PROXY_TAG, None)]),
        );
        root.insert(
            "outbounds".to_string(),
            Value::Array(vec![
                json!({ "type": "direct", "tag": DIRECT_TAG }),
                json!({ "type": "block", "tag": BLOCK_TAG }),
            ]),
        );
    } else {
        let outbounds = vec![
            build_proxy_outbound(spec, options),
            json!({ "type": "direct", "tag": DIRECT_TAG }),
            json!({ "type": "block", "tag": BLOCK_TAG }),
        ];
        root.insert("outbounds".to_string(), Value::Array(outbounds));
    }

    // ---- Route ----
    let mut route = Map::new();
    let mut rules: Vec<Value> = Vec::new();
    rules.push(json!({ "action": "sniff" }));
    rules.push(json!({ "protocol": "dns", "action": "hijack-dns" }));
    if options.ip_type.trim().eq_ignore_ascii_case(IP_TYPE_IPV4) {
        rules.push(json!({ "ip_cidr": ["::/0"], "action": "reject" }));
    }
    if options.block_quic_enabled && spec.protocol != ProxyProtocol::Hysteria2 {
        rules.push(json!({ "network": "udp", "port": 443, "action": "reject" }));
    }
    if options.routing_profiles_enabled {
        for rule in &options.custom_rules {
            if rule.enabled && !is_blank_str(&rule.pattern) {
                rules.push(custom_rule(rule));
            }
        }
    }
    rules.push(json!({ "ip_is_private": true, "outbound": DIRECT_TAG }));
    if effective_preset == PRESET_BYPASS {
        rules.push(json!({
            "rule_set": [format!("geosite-{country}"), format!("geoip-{country}")],
            "outbound": DIRECT_TAG
        }));
    }
    if effective_preset == PRESET_ADBLOCK {
        rules.push(json!({
            "rule_set": ["geosite-category-ads-all"],
            "action": "reject"
        }));
    }
    route.insert("rules".to_string(), Value::Array(rules));

    if !rule_sets.is_empty() {
        let mut rule_set_json: Vec<Value> = Vec::new();
        for tag in &rule_sets {
            let mut entry = Map::new();
            entry.insert("tag".to_string(), json!(tag));
            let path = options.rule_set_paths.get(tag).cloned();
            if let Some(p) = &path {
                if !is_blank_str(p) && !p.starts_with("http") {
                    entry.insert("type".to_string(), json!("local"));
                    entry.insert("path".to_string(), json!(p));
                } else {
                    entry.insert("type".to_string(), json!("remote"));
                    let default_url = if tag.starts_with("geoip-") {
                        format!("https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/{tag}.srs")
                    } else {
                        format!("https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/{tag}.srs")
                    };
                    entry.insert(
                        "url".to_string(),
                        json!(if is_blank_str(p) {
                            default_url
                        } else {
                            p.clone()
                        }),
                    );
                    entry.insert("download_detour".to_string(), json!(PROXY_TAG));
                }
            } else {
                entry.insert("type".to_string(), json!("remote"));
                let default_url = if tag.starts_with("geoip-") {
                    format!(
                        "https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/{tag}.srs"
                    )
                } else {
                    format!("https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/{tag}.srs")
                };
                entry.insert("url".to_string(), json!(default_url));
                entry.insert("download_detour".to_string(), json!(PROXY_TAG));
            }
            entry.insert("format".to_string(), json!("binary"));
            rule_set_json.push(Value::Object(entry));
        }
        route.insert("rule_set".to_string(), Value::Array(rule_set_json));
    }

    route.insert("final".to_string(), json!(PROXY_TAG));
    route.insert("auto_detect_interface".to_string(), json!(true));
    route.insert("default_domain_resolver".to_string(), json!("local-dns"));
    root.insert("route".to_string(), Value::Object(route));

    root.insert(
        "experimental".to_string(),
        json!({
            "clash_api": build_clash_api_json(options.clash_api_secret.as_deref())
        }),
    );

    serde_json::to_string_pretty(&Value::Object(root)).map_err(|e| e.to_string())
}
