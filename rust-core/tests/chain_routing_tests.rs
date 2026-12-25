//! Chain routing / routing profile tests for `vela_core`.
//!
//! Covers:
//!   * `build_xray_chain_config` + `extract_proxy_host`
//!   * `build_singbox_chain_config`
//!   * `parse_routing_profile` / `encode_routing_profile` / `envelope_guard`

use serde_json::{json, Value};
use std::collections::BTreeMap;
use vela_core::config::{build_singbox_chain_config, build_xray_chain_config, extract_proxy_host};
use vela_core::jni_bridge::envelope_guard;
use vela_core::model::{
    ProxyOutboundSpec, ProxyProtocol, RoutingRuleDto, SingBoxBuildOptionsDto, XrayBuildOptionsDto,
};
use vela_core::routing::{encode_routing_profile, parse_routing_profile};

// ---------------------------------------------------------------------------
// helpers
// ---------------------------------------------------------------------------

fn spec(protocol: ProxyProtocol, name: &str, host: &str) -> ProxyOutboundSpec {
    ProxyOutboundSpec {
        protocol,
        name: name.to_string(),
        host: host.to_string(),
        ..Default::default()
    }
}

fn tls_spec(protocol: ProxyProtocol, name: &str, host: &str) -> ProxyOutboundSpec {
    ProxyOutboundSpec {
        protocol,
        name: name.to_string(),
        host: host.to_string(),
        tls_enabled: true,
        sni: Some(host.to_string()),
        ..Default::default()
    }
}

fn entry_and_exit() -> (ProxyOutboundSpec, ProxyOutboundSpec) {
    (
        tls_spec(ProxyProtocol::Vless, "entry", "entry.example.com"),
        tls_spec(ProxyProtocol::Vless, "exit", "exit.example.com"),
    )
}

fn outbounds(cfg: &Value) -> Vec<Value> {
    cfg["outbounds"].as_array().cloned().unwrap_or_default()
}

fn find<'a>(cfg: &'a Value, tag: &str) -> Option<&'a Value> {
    cfg["outbounds"]
        .as_array()
        .and_then(|a| a.iter().find(|o| o["tag"].as_str() == Some(tag)))
}

fn index_of(cfg: &Value, tag: &str) -> usize {
    outbounds(cfg)
        .iter()
        .position(|o| o["tag"].as_str() == Some(tag))
        .unwrap_or_else(|| panic!("missing outbound {}", tag))
}

fn xray_opts() -> XrayBuildOptionsDto {
    XrayBuildOptionsDto {
        socks_port: 10808,
        http_port: 10809,
        enable_socks_inbound: true,
        enable_http_inbound: true,
        ..Default::default()
    }
}

fn singbox_opts() -> SingBoxBuildOptionsDto {
    SingBoxBuildOptionsDto::default()
}

fn xray_chain(
    entry: &ProxyOutboundSpec,
    exit: &ProxyOutboundSpec,
    opts: &XrayBuildOptionsDto,
) -> (Value, String) {
    let raw = build_xray_chain_config(entry, exit, opts).expect("build_xray_chain_config");
    let v = serde_json::from_str(&raw).expect("valid xray chain json");
    (v, raw)
}

fn singbox_chain(
    entry: &ProxyOutboundSpec,
    exit: &ProxyOutboundSpec,
    opts: &SingBoxBuildOptionsDto,
) -> Value {
    let raw = build_singbox_chain_config(entry, exit, opts).expect("build_singbox_chain_config");
    serde_json::from_str(&raw).expect("valid sing-box chain json")
}

fn b64(input: &str) -> String {
    const T: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let bytes = input.as_bytes();
    let mut out = String::new();
    for chunk in bytes.chunks(3) {
        let a = chunk[0] as u32;
        let b = *chunk.get(1).unwrap_or(&0) as u32;
        let c = *chunk.get(2).unwrap_or(&0) as u32;
        let n = (a << 16) | (b << 8) | c;
        out.push(T[((n >> 18) & 63) as usize] as char);
        out.push(T[((n >> 12) & 63) as usize] as char);
        out.push(if chunk.len() > 1 {
            T[((n >> 6) & 63) as usize] as char
        } else {
            '='
        });
        out.push(if chunk.len() > 2 {
            T[(n & 63) as usize] as char
        } else {
            '='
        });
    }
    out
}

fn rule(pattern: &str, match_type: &str, action: &str) -> RoutingRuleDto {
    RoutingRuleDto {
        id: 0,
        pattern: pattern.to_string(),
        match_type: match_type.to_string(),
        action: action.to_string(),
        enabled: true,
    }
}

// ---------------------------------------------------------------------------
// 1. build_xray_chain_config
// ---------------------------------------------------------------------------

#[test]
fn xray_chain_proxy_is_first_and_entry_is_second() {
    let (entry, exit) = entry_and_exit();
    let (cfg, _) = xray_chain(&entry, &exit, &xray_opts());

    let obs = outbounds(&cfg);
    assert_eq!(obs[0]["tag"].as_str(), Some("proxy"), "proxy must be FIRST");
    assert_eq!(
        obs[1]["tag"].as_str(),
        Some("entry-proxy"),
        "entry-proxy must be SECOND"
    );
    assert!(
        obs.iter().any(|o| o["tag"] == "dns-out"),
        "dns-out outbound must exist"
    );
}

#[test]
fn xray_chain_proxy_dials_through_entry_proxy() {
    let (entry, exit) = entry_and_exit();
    let (cfg, _) = xray_chain(&entry, &exit, &xray_opts());

    let proxy = find(&cfg, "proxy").expect("proxy outbound");
    assert_eq!(
        proxy["streamSettings"]["sockopt"]["dialerProxy"].as_str(),
        Some("entry-proxy")
    );

    // entry-proxy must be a terminal outbound (no dialerProxy).
    let entry_proxy = find(&cfg, "entry-proxy").expect("entry-proxy outbound");
    assert!(
        entry_proxy["streamSettings"]["sockopt"]["dialerProxy"].is_null(),
        "entry-proxy must not chain further"
    );
}

#[test]
fn xray_extract_proxy_host_returns_entry_not_exit() {
    let (entry, exit) = entry_and_exit();
    let (_, raw) = xray_chain(&entry, &exit, &xray_opts());

    let host = extract_proxy_host(&raw).unwrap_or_default();

    assert_eq!(host, "entry.example.com");
    assert_ne!(host, "exit.example.com");
}

#[test]
fn xray_pre_resolved_hosts_are_injected_into_dns_hosts() {
    let (entry, exit) = entry_and_exit();
    let mut opts = xray_opts();
    let mut pre = BTreeMap::new();
    pre.insert("entry.example.com".to_string(), "1.2.3.4".to_string());
    opts.pre_resolved_hosts = pre;

    let (cfg, _) = xray_chain(&entry, &exit, &opts);

    let hosts = cfg["dns"]["hosts"].as_object().expect("dns.hosts object");
    assert!(
        hosts.contains_key("entry.example.com"),
        "pre-resolved entry host must be present in dns.hosts"
    );
    assert_eq!(hosts["entry.example.com"], json!("1.2.3.4"));
}

#[test]
fn xray_dns_outbound_and_port53_rule_and_no_localhost_dns() {
    let (entry, exit) = entry_and_exit();
    let (cfg, _) = xray_chain(&entry, &exit, &xray_opts());

    // dns-out exists
    assert!(find(&cfg, "dns-out").is_some(), "dns-out outbound missing");

    // routing.rules[0] intercepts socks-in port 53 -> dns-out
    let rules = cfg["routing"]["rules"]
        .as_array()
        .expect("routing.rules array");
    assert!(!rules.is_empty(), "routing rules must not be empty");
    let first = &rules[0];
    assert_eq!(
        first["inboundTag"].as_array().unwrap()[0],
        json!("socks-in")
    );
    assert_eq!(first["port"], json!(53));
    assert_eq!(first["outboundTag"].as_str(), Some("dns-out"));

    // socks-in has udp: true
    let inbounds = cfg["inbounds"].as_array().expect("inbounds array");
    let socks = inbounds
        .iter()
        .find(|i| i["tag"].as_str() == Some("socks-in"))
        .expect("socks-in inbound");
    assert_eq!(socks["settings"]["udp"].as_bool(), Some(true));

    // no localhost in dns servers
    let servers = cfg["dns"]["servers"]
        .as_array()
        .cloned()
        .unwrap_or_default();
    for s in &servers {
        let text = s.to_string().to_lowercase();
        assert!(
            !text.contains("localhost") && !text.contains("127.0.0.1"),
            "dns servers must not contain localhost: {}",
            s
        );
    }
}

#[test]
fn xray_mux_skipped_for_vision_flows() {
    let (mut entry, mut exit) = entry_and_exit();
    entry.flow = Some("xtls-rprx-vision".to_string());
    exit.flow = Some("xtls-rprx-vision".to_string());

    let mut opts = xray_opts();
    opts.mux_enabled = true;

    let (cfg, _) = xray_chain(&entry, &exit, &opts);

    for tag in ["proxy", "entry-proxy"] {
        let o = find(&cfg, tag).unwrap_or_else(|| panic!("missing {}", tag));
        assert!(
            o["mux"].is_null(),
            "VLESS Vision ({}) must NOT have mux",
            tag
        );
    }

    // Even if only exit has Vision flow, exit must NEVER get mux
    entry.flow = None;
    let (cfg2, _) = xray_chain(&entry, &exit, &opts);
    assert!(
        find(&cfg2, "proxy").unwrap()["mux"].is_null(),
        "exit Vision must NOT have mux"
    );
    assert!(
        find(&cfg2, "entry-proxy").unwrap()["mux"].is_object(),
        "non-vision entry can keep mux"
    );
}

#[test]
fn xray_mux_applied_for_non_vision_vless_and_trojan() {
    for protocol in [ProxyProtocol::Vless, ProxyProtocol::Trojan] {
        let (mut entry, exit) = entry_and_exit();
        entry.protocol = protocol;
        entry.flow = None;

        let mut opts = xray_opts();
        opts.mux_enabled = true;

        let (cfg, _) = xray_chain(&entry, &exit, &opts);

        let entry_proxy = find(&cfg, "entry-proxy").expect("entry-proxy");
        assert!(
            entry_proxy["mux"].is_object(),
            "non-vision {:?} must get mux object",
            protocol
        );
    }
}

#[test]
fn xray_tls_fragment_inserts_fragment_outbound_chain() {
    let (entry, exit) = entry_and_exit();

    let mut opts = xray_opts();
    opts.tls_fragment_enabled = true;

    let (cfg, _) = xray_chain(&entry, &exit, &opts);

    let entry_proxy = find(&cfg, "entry-proxy").expect("entry-proxy");
    assert_eq!(
        entry_proxy["streamSettings"]["sockopt"]["dialerProxy"].as_str(),
        Some("fragment"),
        "entry-proxy must dial through fragment"
    );
    assert!(
        find(&cfg, "fragment").is_some(),
        "fragment outbound missing"
    );

    // full chain: proxy -> entry-proxy -> fragment
    assert!(index_of(&cfg, "proxy") < index_of(&cfg, "entry-proxy"));
    assert!(index_of(&cfg, "entry-proxy") < index_of(&cfg, "fragment"));
}

#[test]
fn xray_raw_xray_entry_preserves_reality_and_xhttp() {
    let raw = json!({
        "protocol": "vless",
        "settings": { "vnext": [{ "address": "raw.example.com", "port": 443,
            "users": [{ "id": "u", "flow": "xtls-rprx-vision" }] }] },
        "streamSettings": {
            "security": "reality",
            "realitySettings": { "publicKey": "PUBKEY", "shortId": "1234" },
            "network": "xhttp",
            "xhttpSettings": { "host": "cdn.example.com", "path": "/xhttp" }
        }
    })
    .to_string();

    let entry = ProxyOutboundSpec {
        protocol: ProxyProtocol::RawXray,
        name: "raw-entry".to_string(),
        host: "raw.example.com".to_string(),
        raw_full_config_json: Some(raw),
        ..Default::default()
    };
    let exit = tls_spec(ProxyProtocol::Vless, "exit", "exit.example.com");

    let (cfg, _) = xray_chain(&entry, &exit, &xray_opts());
    let entry_proxy = find(&cfg, "entry-proxy").expect("entry-proxy");
    let ss = &entry_proxy["streamSettings"];

    assert!(ss["realitySettings"].is_object(), "realitySettings lost");
    assert_eq!(ss["realitySettings"]["publicKey"], json!("PUBKEY"));
    assert_eq!(ss["realitySettings"]["shortId"], json!("1234"));
    assert_eq!(ss["network"].as_str(), Some("xhttp"));
    assert!(ss["xhttpSettings"].is_object(), "xhttpSettings lost");
    assert_eq!(ss["xhttpSettings"]["path"], json!("/xhttp"));
}

#[test]
fn xray_raw_xray_exit_preserves_raw_stream_settings() {
    let entry = tls_spec(ProxyProtocol::Vless, "entry", "entry.example.com");
    let raw = json!({
        "protocol": "trojan",
        "settings": { "servers": [{ "address": "raw-exit.example.com", "port": 443 }] },
        "streamSettings": {
            "security": "tls",
            "network": "xhttp",
            "xhttpSettings": { "host": "exit.cdn", "path": "/raw" }
        }
    })
    .to_string();

    let exit = ProxyOutboundSpec {
        protocol: ProxyProtocol::RawXray,
        name: "raw-exit".to_string(),
        host: "raw-exit.example.com".to_string(),
        raw_full_config_json: Some(raw),
        ..Default::default()
    };

    let (cfg, raw_out) = xray_chain(&entry, &exit, &xray_opts());
    let proxy = find(&cfg, "proxy").expect("proxy");
    let ss = &proxy["streamSettings"];

    assert_eq!(ss["network"].as_str(), Some("xhttp"));
    assert!(
        ss["xhttpSettings"].is_object(),
        "xhttpSettings lost on exit"
    );
    assert_eq!(ss["xhttpSettings"]["path"], json!("/raw"));
    assert_eq!(
        extract_proxy_host(&raw_out).unwrap_or_default(),
        "entry.example.com"
    );
}

// ---------------------------------------------------------------------------
// 2. build_singbox_chain_config
// ---------------------------------------------------------------------------

#[test]
fn singbox_chain_proxy_out_first_entry_second_with_detour() {
    let (entry, exit) = entry_and_exit();
    let cfg = singbox_chain(&entry, &exit, &singbox_opts());

    let obs = cfg["outbounds"].as_array().expect("outbounds");
    assert_eq!(obs[0]["tag"].as_str(), Some("proxy-out"));
    assert_eq!(obs[1]["tag"].as_str(), Some("entry-proxy"));

    let proxy_out = find(&cfg, "proxy-out").expect("proxy-out");
    assert_eq!(
        proxy_out["detour"].as_str(),
        Some("entry-proxy"),
        "proxy-out must detour to entry-proxy"
    );

    let entry_proxy = find(&cfg, "entry-proxy").expect("entry-proxy");
    assert!(
        entry_proxy["detour"].is_null(),
        "entry-proxy must be terminal (no detour)"
    );
}

#[test]
fn singbox_vless_entry_hysteria2_exit_preserves_hy2_fields() {
    let entry = tls_spec(ProxyProtocol::Vless, "entry", "entry.example.com");
    let mut exit = spec(ProxyProtocol::Hysteria2, "exit", "hy2.example.com");
    exit.port = 8443;
    exit.hy2_up_mbps = Some(50);
    exit.hy2_down_mbps = Some(150);
    exit.hy2_obfs_type = Some("salamander".to_string());
    exit.hy2_obfs_password = Some("secret".to_string());

    let cfg = singbox_chain(&entry, &exit, &singbox_opts());

    let proxy_out = find(&cfg, "proxy-out").expect("proxy-out");
    assert_eq!(proxy_out["type"].as_str(), Some("hysteria2"));
    assert_eq!(proxy_out["up_mbps"].as_i64(), Some(50));
    assert_eq!(proxy_out["down_mbps"].as_i64(), Some(150));
    assert_eq!(proxy_out["obfs"]["type"].as_str(), Some("salamander"));
    assert_eq!(proxy_out["obfs"]["password"], json!("secret"));
}

#[test]
fn singbox_hysteria2_never_gets_multiplex_even_with_mux() {
    let entry = tls_spec(ProxyProtocol::Vless, "entry", "entry.example.com");
    let mut exit = spec(ProxyProtocol::Hysteria2, "exit", "hy2.example.com");
    exit.hy2_up_mbps = Some(30);
    exit.hy2_down_mbps = Some(90);

    let mut opts = singbox_opts();
    opts.mux_enabled = true;

    let cfg = singbox_chain(&entry, &exit, &opts);

    let proxy_out = find(&cfg, "proxy-out").expect("proxy-out");
    assert!(
        proxy_out["multiplex"].is_null(),
        "Hysteria2 outbound must never be multiplexed"
    );
    // sanity: mux is still requested for the entry leg
    let entry_proxy = find(&cfg, "entry-proxy").expect("entry-proxy");
    assert!(entry_proxy["multiplex"].is_object());
}

// ---------------------------------------------------------------------------
// 3. routing profiles
// ---------------------------------------------------------------------------

#[test]
fn parse_happ_routing_profile_direct_proxy_block() {
    let payload = json!({
        "direct": ["example.com", "geosite:ru", "10.0.0.0/8"],
        "proxy": ["google.com", "keyword:ads"],
        "block": ["geoip:private", "ads.net"]
    })
    .to_string();

    let profile = parse_routing_profile(&format!("happ://routing/add/{}", b64(&payload)))
        .expect("happ profile should parse");

    assert!(profile.remote_url.is_none());

    let direct: Vec<&str> = profile
        .rules
        .iter()
        .filter(|r| r.action.eq_ignore_ascii_case("DIRECT"))
        .map(|r| r.pattern.as_str())
        .collect();
    let proxy: Vec<&str> = profile
        .rules
        .iter()
        .filter(|r| r.action.eq_ignore_ascii_case("PROXY"))
        .map(|r| r.pattern.as_str())
        .collect();
    let block: Vec<&str> = profile
        .rules
        .iter()
        .filter(|r| r.action.eq_ignore_ascii_case("BLOCK"))
        .map(|r| r.pattern.as_str())
        .collect();

    assert_eq!(direct, vec!["example.com", "geosite:ru", "10.0.0.0/8"]);
    assert_eq!(proxy, vec!["google.com", "ads"]);
    assert_eq!(block, vec!["geoip:private", "ads.net"]);
    assert!(profile.rules.iter().all(|r| r.enabled));
}

#[test]
fn vela_routing_profile_round_trips() {
    let rules = vec![
        rule("example.com", "DOMAIN_SUFFIX", "DIRECT"),
        rule("geosite:ru", "DOMAIN_SUFFIX", "PROXY"),
        rule("geoip:private", "IP_CIDR", "DIRECT"),
        rule("ads", "DOMAIN_KEYWORD", "BLOCK"),
        rule("10.0.0.0/8", "IP_CIDR", "DIRECT"),
    ];

    let encoded =
        encode_routing_profile("Vela Profile", &rules, "vela").expect("encode_routing_profile");
    assert!(encoded.starts_with("vela://routing/add/"));

    let decoded = parse_routing_profile(&encoded).expect("vela profile should parse");
    assert_eq!(decoded.name, "Vela Profile");
    assert_eq!(decoded.rules.len(), rules.len());

    for expected in &rules {
        let found = decoded.rules.iter().find(|r| {
            r.pattern == expected.pattern
                && r.match_type == expected.match_type
                && r.action == expected.action
        });
        assert!(
            found.is_some(),
            "missing round-tripped rule: {:?}",
            expected
        );
    }
}

#[test]
fn vela_routing_profile_remote_url_is_decoded() {
    let url = "vela://routing/add/https%3A%2F%2Fexample.com%2Fprofile.json";
    let profile = parse_routing_profile(url).expect("remote vela profile should parse");

    assert_eq!(
        profile.remote_url.as_deref(),
        Some("https://example.com/profile.json")
    );
}

#[test]
fn envelope_guard_returns_valid_json_on_panic() {
    let out = envelope_guard(|| -> Result<(), String> {
        let v: Vec<i32> = Vec::new();
        let _ = v[3]; // panic
        Ok(())
    });

    let parsed: Value = serde_json::from_str(&out).expect("envelope_guard must return valid JSON");
    assert_eq!(parsed["ok"].as_bool(), Some(false));
    assert!(parsed.get("error").is_some());
}
