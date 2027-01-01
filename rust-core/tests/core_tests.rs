use serde_json::{json, Value};
use std::collections::BTreeMap;
use vela_core::config::{
    build_singbox_config, build_xray_chain_config, build_xray_config, extract_proxy_host,
    normalize_xray_json,
};
use vela_core::domain::extract_root_domain;
use vela_core::flags::{parse_subscription_headers, resolve_country_flag};
use vela_core::jni_bridge::envelope_guard;
use vela_core::logs::{parse_singbox_connections, parse_xray_log_line};
use vela_core::model::{
    ProxyOutboundSpec, ProxyProtocol, SingBoxBuildOptionsDto, XrayBuildOptionsDto,
};
use vela_core::parser::{parse_subscription_body, parse_uri};
use vela_core::routing::{classify_pattern, parse_routing_profile};

fn b64(s: &str) -> String {
    const T: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::new();
    for chunk in s.as_bytes().chunks(3) {
        let b = [
            chunk[0],
            chunk.get(1).copied().unwrap_or(0),
            chunk.get(2).copied().unwrap_or(0),
        ];
        let n = (b[0] as u32) << 16 | (b[1] as u32) << 8 | b[2] as u32;
        for i in 0..4 {
            let idx = if chunk.len() * 8 > i * 6 {
                (n >> (18 - i * 6)) & 63
            } else {
                64
            };
            out.push(if idx == 64 {
                '='
            } else {
                T[idx as usize] as char
            });
        }
    }
    out
}

fn parse(s: &str) -> Value {
    serde_json::from_str(s).unwrap()
}

#[test]
fn t1_vless_reality_and_xhttp() {
    let uri = "vless://11111111-2222-3333-4444-555555555555@de.example.com:443?security=reality&encryption=none&pbk=PUBKEY&sid=ABCD&fp=chrome&type=xhttp&mode=packet-up&path=%2Fsp&host=sni.example.com&spx=%2Fsp&flow=xtls-rprx-vision&extra=%7B%22scMaxEachPostBytes%22%3A1000000%7D#%F0%9F%87%A9%F0%9F%87%AA%20Frankfurt-1";
    let n = parse_uri(uri).expect("vless reality");
    assert_eq!(n.protocol, ProxyProtocol::Vless);
    assert_eq!(n.host, "de.example.com");
    assert_eq!(n.port, 443);
    assert_eq!(n.flow.as_deref(), Some("xtls-rprx-vision"));
    assert_eq!(n.xhttp_mode.as_deref(), Some("packet-up"));
    assert_eq!(n.reality_public_key.as_deref(), Some("PUBKEY"));
    assert_eq!(n.reality_short_id.as_deref(), Some("ABCD"));
    assert_eq!(n.transport_path.as_deref(), Some("/sp"));
    assert_eq!(n.country_code, "DE");
    assert_eq!(n.flag_emoji, "🇩🇪");
    let extra = n.xhttp_extra_json.clone().unwrap();
    assert!(extra.contains("scMaxEachPostBytes"));
    assert!(extra.contains("1000000"));
    assert!(parse_uri("not-a-uri").is_none());
}

#[test]
fn t2_other_protocols() {
    let vm = json!({"v":"2","ps":"🇳🇱 NL-VMess","add":"vm.example.com","port":"443","id":"uuid-9","net":"ws","host":"cdn.example.com","path":"/ws","tls":"tls","sni":"cdn.example.com","aid":"0","scy":"auto"});
    let uri = format!("vmess://{}", b64(&vm.to_string()));
    let n = parse_uri(&uri).expect("vmess");
    assert_eq!(n.protocol, ProxyProtocol::Vmess);
    assert_eq!(n.host, "vm.example.com");
    assert_eq!(n.port, 443);
    assert_eq!(n.vmess_alter_id, 0);
    assert_eq!(n.country_code, "NL");
    assert_eq!(n.flag_emoji, "🇳🇱");

    let hy2 = parse_uri("hy2://pwd@hy.example.com:443?sni=hy.example.com&insecure=1&obfs=salamander&obfs-password=ob&upmbps=100&downmbps=250&mport=20000-20500&pinSHA256=abc123").expect("hy2");
    assert_eq!(hy2.protocol, ProxyProtocol::Hysteria2);
    assert_eq!(hy2.hy2_obfs_type.as_deref(), Some("salamander"));
    assert_eq!(hy2.hy2_up_mbps, Some(100));
    assert_eq!(hy2.hy2_down_mbps, Some(250));
    assert_eq!(hy2.hy2_port_hopping.as_deref(), Some("20000-20500"));
    assert_eq!(hy2.hy2_pin_sha256.as_deref(), Some("abc123"));
    assert!(hy2.insecure);

    let tr = parse_uri("trojan://pass123@tr.example.com:443?sni=tr.example.com&type=tcp#TR")
        .expect("trojan");
    assert_eq!(tr.protocol, ProxyProtocol::Trojan);
    assert_eq!(tr.uuid_or_password, "pass123");
    assert!(tr.tls_enabled);

    let ss = parse_uri(&format!(
        "ss://{}@ss.example.com:8388#SS",
        b64("chacha20-ietf-poly:secret")
    ))
    .expect("ss");
    assert_eq!(ss.protocol, ProxyProtocol::Shadowsocks);
    assert_eq!(ss.ss_method.as_deref(), Some("chacha20-ietf-poly"));

    let legacy_ss = parse_uri(&format!(
        "ss://{}#Istanbul",
        b64("aes-256-gcm:pw2@9.9.9.9:8443")
    ))
    .expect("legacy ss");
    assert_eq!(legacy_ss.host, "9.9.9.9");
    assert_eq!(legacy_ss.port, 8443);
    assert_eq!(legacy_ss.country_code, "TR");

    let body = parse_subscription_body(&format!("{}\n{}\n{}", uri, hy2.raw_uri, ss.raw_uri));
    assert_eq!(body.nodes.len(), 3);
    assert!(!body.detected_format.is_empty());
}

#[test]
fn t3_liberty_and_headers() {
    let lib = json!([{
        "remarks": "⚡ 🇩🇪 Германия",
        "outbounds": [
            {
                "tag": "proxy-ankpwsqenz-liberty-nodes-online-direct",
                "protocol": "vless",
                "settings": { "vnext": [{ "address": "de.liberty.example", "port": 8443 }] }
            },
            { "tag": "direct", "protocol": "freedom" }
        ]
    }]);
    let body = parse_subscription_body(&lib.to_string());
    assert_eq!(body.nodes.len(), 1);
    let n = &body.nodes[0];
    assert_eq!(n.display_protocol.as_deref(), Some("VLESS"));
    assert_eq!(n.country_code, "DE");
    assert_eq!(n.host, "de.liberty.example");
    assert_eq!(n.port, 8443);
    let f = body.detected_format.to_lowercase();
    assert!(f.contains("liberty") || f.contains("xray"));

    let headers = json!({
        "subscription-userinfo": "upload=1; download=2; total=3; expire=1700000000",
        "profile-title": format!("base64:{}", b64("Happ Title")),
        "profile-update-interval": "12"
    });
    let meta = parse_subscription_headers(&headers.to_string(), Some("Fallback"));
    assert_eq!(meta.title.as_deref(), Some("Happ Title"));
    assert_eq!(meta.upload_bytes, 1);
    assert_eq!(meta.download_bytes, 2);
    assert_eq!(meta.total_bytes, 3);
    assert_eq!(meta.expire_epoch_sec, 1700000000);
    assert_eq!(meta.update_interval_hours, 12);
    let fb = parse_subscription_headers("{}", None);
    assert!(fb.title.is_none());
    assert_eq!(resolve_country_flag("Germany").country_code, "DE");
    assert_eq!(resolve_country_flag("unknown").country_code, "XX");
}

#[test]
fn t4_xray_normalize_and_mux() {
    let opts = XrayBuildOptionsDto {
        socks_port: 10808,
        http_port: 10809,
        enable_socks_inbound: true,
        enable_http_inbound: true,
        mux_enabled: true,
        pre_resolved_hosts: BTreeMap::from([(
            "de.liberty.example".to_string(),
            "1.1.1.1".to_string(),
        )]),
        ..Default::default()
    };
    let raw = r#"{"remarks":"old","id":"abc","name":"n","dns":{"servers":["localhost","8.8.8.8"]},"outbounds":[{"protocol":"vless","tag":"proxy","settings":{"vnext":[{"address":"de.liberty.example","port":443,"users":[{"id":"u","flow":"xtls-rprx-vision"}]}]}}]}"#;
    let out = normalize_xray_json(raw, &opts).expect("normalize");
    assert!(!out.contains("\"remarks\"") && !out.contains("\"name\""));
    assert!(!out.contains("localhost"));
    let v = parse(&out);
    assert!(v.get("id").is_none());
    let inb = &v["inbounds"][0];
    assert_eq!(inb["tag"], "socks-in");
    assert_eq!(inb["port"], 10808);
    assert_eq!(inb["listen"], "127.0.0.1");
    assert_eq!(inb["settings"]["udp"], true);
    assert_eq!(inb["sniffing"]["enabled"], true);
    assert_eq!(v["dns"]["queryStrategy"], "UseIPv4");
    assert_eq!(v["routing"]["rules"][0]["port"], 53);
    assert_eq!(v["routing"]["rules"][0]["outboundTag"], "dns-out");
    assert_eq!(v["log"]["loglevel"], "info");
    let hosts = v["dns"]["hosts"].as_object().cloned().unwrap_or_default();
    assert_eq!(
        hosts.get("de.liberty.example").and_then(Value::as_str),
        Some("1.1.1.1")
    );
    assert!(v["outbounds"]
        .as_array()
        .unwrap()
        .iter()
        .any(|o| o["tag"] == "dns-out"));
    assert!(
        v["outbounds"][0].get("mux").is_none(),
        "mux must be forbidden on xtls-rprx-vision"
    );

    let raw_vmess = r#"{"outbounds":[{"protocol":"vmess","tag":"proxy","settings":{"vnext":[{"address":"vm.example.com","port":443,"users":[{"id":"u"}]}]}}]}"#;
    let mv = parse(&normalize_xray_json(raw_vmess, &opts).unwrap());
    assert_eq!(mv["outbounds"][0]["mux"]["enabled"], true);

    let vmess = parse_uri(&format!("vmess://{}", b64(&json!({"v":"2","ps":"m","add":"vm.example.com","port":"443","id":"u","net":"tcp","tls":"tls"}).to_string()))).unwrap();
    let vision = parse_uri(
        "vless://u@v.example.com:443?security=reality&pbk=K&sid=1&type=tcp&flow=xtls-rprx-vision#V",
    )
    .unwrap();
    let bx = parse(&build_xray_config(&vision, &opts).unwrap());
    assert!(bx["outbounds"][0].get("mux").is_none());
    let bm = parse(&build_xray_config(&vmess, &opts).unwrap());
    assert_eq!(bm["outbounds"][0]["mux"]["enabled"], true);
    assert_eq!(
        extract_proxy_host(raw).as_deref(),
        Some("de.liberty.example")
    );
}

#[test]
fn t5_singbox() {
    let o = SingBoxBuildOptionsDto {
        mux_enabled: true,
        ..Default::default()
    };
    let hy2 = parse_uri("hy2://pwd@hy.example.com:443?obfs=salamander&obfs-password=ob&upmbps=100&downmbps=250&mport=20000-20500#H").unwrap();
    let h = parse(&build_singbox_config(&hy2, &o).unwrap());
    assert_eq!(h["outbounds"][0]["type"], "hysteria2");
    assert_eq!(h["outbounds"][0]["up_mbps"], 100);
    assert_eq!(h["outbounds"][0]["down_mbps"], 250);
    assert_eq!(h["outbounds"][0]["obfs"]["type"], "salamander");
    assert_eq!(h["outbounds"][0]["server_ports"], json!(["20000:20500"]));
    assert!(h["outbounds"][0].get("multiplex").is_none());
    let vision = parse_uri(
        "vless://u@v.example.com:443?security=reality&pbk=K&sid=1&type=tcp&flow=xtls-rprx-vision#V",
    )
    .unwrap();
    let vv = parse(&build_singbox_config(&vision, &o).unwrap());
    assert!(vv["outbounds"][0].get("multiplex").is_none());
    let vmess = parse_uri(&format!(
        "vmess://{}#",
        b64(
            &json!({"v":"2","ps":"m","add":"vm.example.com","port":"443","id":"u","net":"tcp"})
                .to_string()
        )
    ))
    .unwrap();
    let vm = parse(&build_singbox_config(&vmess, &o).unwrap());
    assert!(vm["outbounds"][0].get("multiplex").is_some());
    assert_eq!(
        vm["experimental"]["clash_api"]["external_controller"],
        "127.0.0.1:9090"
    );
}

#[test]
fn t6_logs_domain_guard() {
    let line =
        "2024-01-01 12:00:00 127.0.0.1 from 1.2.3.4:5678 accepted tcp:example.com:443 [proxy]";
    let ev = parse_xray_log_line(line, 1700000000);
    assert!(ev.is_some());
    if let Some(e) = ev {
        assert_eq!(e.timestamp, 1700000000);
        assert_eq!(e.host, "example.com");
        assert_eq!(e.port, 443);
    }
    assert!(parse_xray_log_line("", 0).is_none());
    assert!(parse_xray_log_line("garbage", 0).is_none());

    let conns = json!({"connections":[{"id":"c1","metadata":{"network":"tcp","host":"example.com","destinationPort":"443"},"chains":["proxy-out"]}]});
    let items = parse_singbox_connections(&conns.to_string(), 1700000000);
    assert_eq!(items.len(), 1);
    assert_eq!(items[0].conn_id, "c1");
    assert_eq!(items[0].event.host, "example.com");
    assert!(parse_singbox_connections("not json", 0).is_empty());

    assert_eq!(extract_root_domain("api.sberbank.ru"), "sberbank.ru");
    assert_eq!(extract_root_domain("sub.test.co.uk"), "test.co.uk");
    assert_eq!(extract_root_domain("mail.company.com.ru"), "company.com.ru");
    assert_eq!(extract_root_domain("1.1.1.1"), "1.1.1.1");
    assert_eq!(extract_root_domain("[2001:db8::1]:443"), "2001:db8::1");
    assert_eq!(extract_root_domain(""), "");

    let out = envelope_guard(|| -> Result<(), String> { panic!("boom") });
    let j = parse(&out);
    assert_eq!(j["ok"], false);
}

#[test]
fn t7_tun_in_dns_and_optional_local_inbounds() {
    let entry = parse_uri("vless://11111111-1111-1111-1111-111111111111@entry.example.com:443?security=tls&sni=entry.example.com#Entry").unwrap();
    let exit = parse_uri("vless://22222222-2222-2222-2222-222222222222@exit.example.com:443?security=tls&sni=exit.example.com#Exit").unwrap();
    // Default options isolate local proxies (no open 10808/10809 listeners).
    let default_opts = XrayBuildOptionsDto::default();
    assert!(!default_opts.enable_socks_inbound);
    assert!(!default_opts.enable_http_inbound);

    let shared_opts = XrayBuildOptionsDto {
        socks_port: 10808,
        http_port: 10809,
        enable_socks_inbound: true,
        enable_http_inbound: true,
        ..Default::default()
    };

    let assert_tun_in_dns = |cfg_str: &str, expect_catch_all: bool| {
        let v = parse(cfg_str);
        let rules = v["routing"]["rules"]
            .as_array()
            .expect("routing.rules array");
        let r0 = &rules[0];
        assert_eq!(r0["inboundTag"], json!(["socks-in", "tun-in"]));
        assert_eq!(r0["port"], json!(53));
        assert_eq!(r0["outboundTag"], json!("dns-out"));
        if expect_catch_all {
            let catch_all = rules.last().expect("catch-all rule");
            assert_eq!(catch_all["port"], json!("0-65535"));
            assert_eq!(catch_all["outboundTag"], json!("proxy"));
            assert!(catch_all.get("inboundTag").is_none());
        }
        v
    };

    let raw = r#"{"inbounds":[{"tag":"socks-in","protocol":"socks","port":10808}],"outbounds":[{"protocol":"vless","tag":"proxy","settings":{}}]}"#;

    let v_std = assert_tun_in_dns(&build_xray_config(&entry, &shared_opts).expect("std"), true);
    assert_eq!(v_std["inbounds"].as_array().unwrap().len(), 2);

    let v_norm = assert_tun_in_dns(
        &normalize_xray_json(raw, &shared_opts).expect("norm"),
        false,
    );
    assert_eq!(v_norm["inbounds"].as_array().unwrap().len(), 2);

    let v_chain = assert_tun_in_dns(
        &build_xray_chain_config(&entry, &exit, &shared_opts).expect("chain"),
        true,
    );
    assert_eq!(v_chain["inbounds"].as_array().unwrap().len(), 2);

    // Default isolated mode: local SOCKS/HTTP inbounds omitted when disabled
    for (cfg_str, has_catch_all) in [
        (
            build_xray_config(&entry, &default_opts).expect("tun-only std"),
            true,
        ),
        (
            normalize_xray_json(raw, &default_opts).expect("tun-only norm"),
            false,
        ),
        (
            build_xray_chain_config(&entry, &exit, &default_opts).expect("tun-only chain"),
            true,
        ),
    ] {
        let v = assert_tun_in_dns(&cfg_str, has_catch_all);
        assert_eq!(v["inbounds"], json!([]));
        assert!(v["outbounds"]
            .as_array()
            .unwrap()
            .iter()
            .any(|o| o["tag"] == "dns-out"));
    }
}

#[test]
fn t8_singbox_tun_only_and_xray_no_geo_strip_and_dns_validation() {
    let node = parse_uri("vless://11111111-1111-1111-1111-111111111111@node.example.com:443?security=tls&sni=node.example.com#Node")
        .expect("vless node");

    let sb_opts = SingBoxBuildOptionsDto {
        tunnel_mode: "TUN_ONLY".to_string(),
        ..Default::default()
    };
    let sb_json = build_singbox_config(&node, &sb_opts).expect("singbox tun_only");
    let sb_val = parse(&sb_json);
    let sb_inbounds = sb_val["inbounds"].as_array().unwrap();
    // Default isolated mode must NOT expose unauthenticated 10808/10809.
    assert!(sb_inbounds
        .iter()
        .all(|i| i["listen_port"] != 10808 && i["listen_port"] != 10809));
    assert!(sb_inbounds
        .iter()
        .any(|i| i["type"] == "tun" && i["tag"] == "tun-in"));

    let sb_shared_opts = SingBoxBuildOptionsDto {
        tunnel_mode: "TUN_ONLY".to_string(),
        enable_socks_inbound: true,
        enable_http_inbound: true,
        socks_port: 10808,
        http_port: 10809,
        ..Default::default()
    };
    let sb_shared_val =
        parse(&build_singbox_config(&node, &sb_shared_opts).expect("singbox shared"));
    let sb_shared_inbounds = sb_shared_val["inbounds"].as_array().unwrap();
    assert!(sb_shared_inbounds.iter().any(|i| i["tag"] == "socks-in"
        && i["listen"] == "127.0.0.1"
        && i["listen_port"] == 10808));
    assert!(sb_shared_inbounds
        .iter()
        .any(|i| i["tag"] == "http-in" && i["listen"] == "127.0.0.1" && i["listen_port"] == 10809));

    let xr_opts = XrayBuildOptionsDto {
        preset: "BYPASS_LOCAL_AND_COUNTRY".to_string(),
        bypass_country_code: "ru".to_string(),
        geo_files_available: false,
        custom_dns_enabled: true,
        custom_dns_url: "not a valid dns url".to_string(),
        ..Default::default()
    };

    let xr_json = build_xray_config(&node, &xr_opts).expect("xray no geo");
    assert!(!xr_json.contains("geoip:"));
    assert!(!xr_json.contains("geosite:"));
    let xr_val = parse(&xr_json);
    assert_eq!(
        xr_val["dns"]["servers"][0],
        json!("https://1.1.1.1/dns-query")
    );
}

#[test]
fn t9_region_leak_protection_and_reality_fragment() {
    let mut node = parse_uri("vless://11111111-1111-1111-1111-111111111111@node.example.com:443?security=reality&pbk=abcdef123456&sid=01#R")
        .expect("reality node");
    node.tls_enabled = false;
    node.sni = None;

    let xr_opts = XrayBuildOptionsDto {
        ip_type: "IPV4".to_string(),
        preset: "ALL_VPN".to_string(),
        tls_fragment_enabled: true,
        ..Default::default()
    };
    let xr_val = parse(&build_xray_config(&node, &xr_opts).expect("xray ipv4"));
    assert_eq!(xr_val["dns"]["queryStrategy"], json!("UseIPv4"));
    assert!(xr_val["dns"].get("clientIp").is_none());
    let xr_rules = xr_val["routing"]["rules"].as_array().unwrap();
    assert!(xr_rules.iter().any(|r| {
        r["outboundTag"] == "block"
            && r["ip"]
                .as_array()
                .map(|a| a.iter().any(|v| v == "::/0"))
                .unwrap_or(false)
    }));
    assert_eq!(
        xr_val["outbounds"][0]["streamSettings"]["sockopt"]["dialerProxy"],
        json!("fragment")
    );

    let raw = r#"{"dns":{"clientIp":"77.88.8.8","servers":["localhost"]},"outbounds":[{"protocol":"vless","tag":"proxy","settings":{}}],"routing":{"domainStrategy":"AsIs","rules":[]}}"#;
    let norm_val = parse(&normalize_xray_json(raw, &xr_opts).expect("norm ipv4"));
    assert!(norm_val["dns"].get("clientIp").is_none());
    assert_eq!(norm_val["routing"]["domainStrategy"], json!("IPIfNonMatch"));
    assert!(norm_val["routing"]["rules"]
        .as_array()
        .unwrap()
        .iter()
        .any(|r| r["outboundTag"] == "proxy" && r["port"] == "0-65535"));

    let sb_opts = SingBoxBuildOptionsDto {
        ip_type: "IPV4".to_string(),
        preset: "ALL_VPN".to_string(),
        bypass_country_code: "ru".to_string(),
        ..Default::default()
    };
    let sb_val = parse(&build_singbox_config(&node, &sb_opts).expect("sb ipv4"));
    assert_eq!(sb_val["dns"]["strategy"], json!("ipv4_only"));
    let sb_servers = sb_val["dns"]["servers"].as_array().unwrap();
    let local_dns = sb_servers.iter().find(|s| s["tag"] == "local-dns").unwrap();
    assert_eq!(local_dns["server"], json!("1.1.1.1"));
    assert!(sb_val["route"]["rules"]
        .as_array()
        .unwrap()
        .iter()
        .any(|r| {
            r["action"] == "reject"
                && r["ip_cidr"]
                    .as_array()
                    .map(|a| a.iter().any(|v| v == "::/0"))
                    .unwrap_or(false)
        }));
}

#[test]
fn t10_xray_json_leak_audit_and_no_geo_in_all_vpn() {
    let node = parse_uri("vless://11111111-1111-1111-1111-111111111111@node.example.com:443?security=reality&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&sid=01&fp=chrome#DE")
        .expect("vless reality node");

    let all_vpn_opts = XrayBuildOptionsDto {
        preset: "ALL_VPN".to_string(),
        bypass_country_code: "ru".to_string(),
        ip_type: "IPV4".to_string(),
        geo_files_available: true,
        ..Default::default()
    };
    let all_vpn_json = build_xray_config(&node, &all_vpn_opts).expect("all_vpn xray config");
    assert!(
        !all_vpn_json.contains("geoip:"),
        "ALL_VPN must not use geoip:"
    );
    assert!(
        !all_vpn_json.contains("geosite:"),
        "ALL_VPN must not use geosite:"
    );

    let v = parse(&all_vpn_json);
    assert_eq!(v["outbounds"][0]["tag"], json!("proxy"));
    assert_eq!(
        v["outbounds"][0]["streamSettings"]["sockopt"]["tcpNoDelay"],
        json!(true)
    );
    assert_eq!(
        v["outbounds"][0]["streamSettings"]["sockopt"]["tcpKeepAliveInterval"],
        json!(15)
    );

    assert_eq!(v["dns"]["tag"], json!("dns-internal"));
    assert_eq!(v["dns"]["queryStrategy"], json!("UseIPv4"));
    let servers = v["dns"]["servers"].as_array().expect("dns.servers");
    assert!(!servers.is_empty());
    for s in servers {
        let s_str = s.as_str().unwrap_or("").to_ascii_lowercase();
        assert!(
            !s_str.contains("+local") && s_str != "localhost",
            "leaking dns server: {s_str}"
        );
    }

    let rules = v["routing"]["rules"].as_array().expect("routing.rules");
    assert_eq!(rules[0]["outboundTag"], json!("dns-out"));
    assert_eq!(rules[0]["port"], json!(53));
    assert_eq!(rules[1]["outboundTag"], json!("proxy"));
    assert_eq!(rules[1]["inboundTag"], json!(["dns-internal"]));

    for r in rules.iter().filter(|r| r["outboundTag"] == json!("direct")) {
        let has_ip = r["ip"].as_array().map(|a| !a.is_empty()).unwrap_or(false);
        let has_dom = r["domain"]
            .as_array()
            .map(|a| !a.is_empty())
            .unwrap_or(false);
        assert!(has_ip || has_dom, "broad direct rule found: {r}");
    }

    // Raw config sanitization: never turn stripped geo rule into broad direct catch-all,
    // always ensure `block` outbound exists, place `::/0 -> block` before catch-all proxy,
    // and never emit empty `dns.servers`.
    let raw = r#"{
        "dns": { "servers": [{ "address": "77.88.8.8", "domains": ["geosite:ru"] }] },
        "outbounds": [{ "protocol": "vless", "tag": "proxy", "settings": {} }],
        "routing": {
            "rules": [
                { "type": "field", "domain": ["geosite:ru"], "network": "tcp,udp", "outboundTag": "direct" },
                { "type": "field", "port": "0-65535", "outboundTag": "proxy" }
            ]
        }
    }"#;
    let norm_opts = XrayBuildOptionsDto {
        geo_files_available: false,
        ip_type: "IPV4".to_string(),
        custom_dns_enabled: true,
        custom_dns_url: "https+local://1.1.1.1/dns-query".to_string(),
        ..Default::default()
    };
    let nv = parse(&normalize_xray_json(raw, &norm_opts).expect("normalize raw"));
    assert!(nv["outbounds"]
        .as_array()
        .unwrap()
        .iter()
        .any(|o| o["tag"] == json!("block")));
    let norm_rules = nv["routing"]["rules"].as_array().unwrap();
    assert!(norm_rules
        .iter()
        .all(|r| r["outboundTag"] != json!("direct")));
    let ipv6_idx = norm_rules
        .iter()
        .position(|r| {
            r["outboundTag"] == json!("block")
                && r["ip"]
                    .as_array()
                    .map(|a| a.iter().any(|x| x == "::/0"))
                    .unwrap_or(false)
        })
        .expect("ipv6 block rule");
    let catch_all_idx = norm_rules
        .iter()
        .position(|r| r["outboundTag"] == json!("proxy") && r["port"] == json!("0-65535"))
        .expect("catch-all proxy rule");
    assert!(
        ipv6_idx < catch_all_idx,
        "ipv6 block rule must precede catch-all proxy rule"
    );

    let norm_servers = nv["dns"]["servers"].as_array().unwrap();
    assert!(!norm_servers.is_empty());
    for s in norm_servers {
        let txt = s.to_string().to_ascii_lowercase();
        assert!(
            !txt.contains("+local") && !txt.contains("77.88.8.8"),
            "bad dns server: {txt}"
        );
    }
}

#[test]
fn t11_block_quic_toggle_and_hysteria2_skip() {
    let vless = parse_uri("vless://11111111-1111-1111-1111-111111111111@v.example.com:443?security=tls&sni=v.example.com#V").unwrap();
    let hy2 = parse_uri("hy2://pwd@hy.example.com:443?sni=hy.example.com#H").unwrap();

    let is_quic_block = |r: &Value| {
        r["network"] == json!("udp")
            && r["port"] == json!(443)
            && r["outboundTag"] == json!("block")
    };

    let opts_on = XrayBuildOptionsDto {
        block_quic_enabled: true,
        ..Default::default()
    };
    let opts_off = XrayBuildOptionsDto {
        block_quic_enabled: false,
        ..Default::default()
    };

    let v_on = parse(&build_xray_config(&vless, &opts_on).unwrap());
    assert!(v_on["routing"]["rules"]
        .as_array()
        .unwrap()
        .iter()
        .any(is_quic_block));

    let v_off = parse(&build_xray_config(&vless, &opts_off).unwrap());
    assert!(!v_off["routing"]["rules"]
        .as_array()
        .unwrap()
        .iter()
        .any(is_quic_block));

    let h_on = parse(&build_xray_config(&hy2, &opts_on).unwrap());
    assert!(!h_on["routing"]["rules"]
        .as_array()
        .unwrap()
        .iter()
        .any(is_quic_block));
}

#[test]
fn t12_singbox_reality_without_tls_flag_and_raw_ipv6_block() {
    let mut reality = parse_uri("vless://11111111-1111-1111-1111-111111111111@node.example.com:443?security=reality&pbk=PUBKEY123&sid=01&sni=example.com#R")
        .expect("reality node");
    reality.tls_enabled = false;
    let opts = SingBoxBuildOptionsDto {
        ip_type: "IPV4".to_string(),
        ..Default::default()
    };
    let sb = parse(&build_singbox_config(&reality, &opts).expect("singbox reality"));
    assert_eq!(sb["outbounds"][0]["tls"]["enabled"], json!(true));
    assert_eq!(
        sb["outbounds"][0]["tls"]["reality"]["public_key"],
        json!("PUBKEY123")
    );

    let mut raw_node = reality.clone();
    raw_node.protocol = ProxyProtocol::RawSingbox;
    raw_node.raw_full_config_json = Some(
        r#"{"outbounds":[{"type":"trojan","tag":"p","server":"1.2.3.4","server_port":443,"password":"pw"}],"route":{"rules":[]}}"#.to_string(),
    );
    let raw_sb = parse(&build_singbox_config(&raw_node, &opts).expect("raw singbox ipv4"));
    assert!(raw_sb["route"]["rules"]
        .as_array()
        .unwrap()
        .iter()
        .any(|r| {
            r["action"] == "reject"
                && r["ip_cidr"]
                    .as_array()
                    .map(|a| a.iter().any(|v| v == "::/0"))
                    .unwrap_or(false)
        }));
}

#[test]
fn t13_utf8_cyrillic_routing_and_headers_do_not_panic() {
    let (pattern, match_type) = classify_pattern("кто.рф").expect("cyrillic domain");
    assert_eq!(pattern, "кто.рф");
    assert_eq!(match_type, "DOMAIN_SUFFIX");

    let (short_pat, _) = classify_pattern("б").expect("short cyrillic");
    assert_eq!(short_pat, "б");

    let profile_json = json!({
        "name": "Кириллица",
        "direct": ["кто.рф", "почта.рф"]
    })
    .to_string();
    let parsed_profile =
        parse_routing_profile(&profile_json).expect("routing profile with cyrillic");
    assert_eq!(parsed_profile.direct_count, 2);
    assert_eq!(parsed_profile.rules[0].pattern, "кто.рф");

    let headers = json!({
        "profile-title": "Привет мир"
    })
    .to_string();
    let meta = parse_subscription_headers(&headers, None);
    assert_eq!(meta.title.as_deref(), Some("Привет мир"));

    let short_headers = json!({
        "profile-title": "Мир"
    })
    .to_string();
    assert_eq!(
        parse_subscription_headers(&short_headers, None)
            .title
            .as_deref(),
        Some("Мир")
    );
}

#[test]
fn t14_raw_singbox_replaces_untrusted_inbounds_and_clash_api() {
    let mut raw_node =
        parse_uri("vless://11111111-1111-1111-1111-111111111111@node.example.com:443#R")
            .expect("node");
    raw_node.protocol = ProxyProtocol::RawSingbox;
    raw_node.raw_full_config_json = Some(
        json!({
            "inbounds": [
                { "type": "socks", "tag": "evil-socks", "listen": "0.0.0.0", "listen_port": 1080 },
                { "type": "mixed", "tag": "evil-mixed", "listen": "::", "listen_port": 7890 }
            ],
            "outbounds": [
                { "type": "trojan", "tag": "p", "server": "1.2.3.4", "server_port": 443, "password": "pw" }
            ],
            "experimental": {
                "clash_api": {
                    "external_controller": "0.0.0.0:9090",
                    "secret": "attacker-secret"
                }
            }
        })
        .to_string(),
    );

    let opts = SingBoxBuildOptionsDto {
        socks_port: 41234,
        http_port: 41235,
        enable_socks_inbound: true,
        enable_http_inbound: true,
        local_proxy_username: Some("u_sess".to_string()),
        local_proxy_password: Some("p_secret".to_string()),
        ..Default::default()
    };
    let built = parse(&build_singbox_config(&raw_node, &opts).expect("raw singbox hardened"));
    let inbounds = built["inbounds"].as_array().expect("inbounds array");
    assert!(inbounds
        .iter()
        .all(|i| i["tag"] != "evil-socks" && i["tag"] != "evil-mixed"));
    assert!(inbounds.iter().any(|i| {
        i["tag"] == "socks-in"
            && i["listen"] == "127.0.0.1"
            && i["listen_port"] == 41234
            && i["users"][0]["username"] == "u_sess"
            && i["users"][0]["password"] == "p_secret"
    }));
    assert!(inbounds.iter().any(|i| {
        i["tag"] == "http-in"
            && i["listen"] == "127.0.0.1"
            && i["listen_port"] == 41235
            && i["users"][0]["username"] == "u_sess"
            && i["users"][0]["password"] == "p_secret"
    }));

    // Default options must strip untrusted inbounds and NOT inject unauthenticated 10808/10809.
    let isolated = parse(
        &build_singbox_config(&raw_node, &SingBoxBuildOptionsDto::default())
            .expect("raw singbox isolated"),
    );
    let iso_inbounds = isolated["inbounds"].as_array().expect("iso inbounds");
    assert!(iso_inbounds
        .iter()
        .all(|i| i["listen_port"] != 10808 && i["listen_port"] != 10809));

    let clash_api = &built["experimental"]["clash_api"];
    assert_eq!(clash_api["external_controller"], json!("127.0.0.1:9090"));
    assert!(clash_api.get("secret").is_none());
}

#[test]
fn t15_xray_allow_insecure_vs_cert_pinning() {
    let opts = XrayBuildOptionsDto::default();
    let insecure_no_pin = parse_uri(
        "vless://11111111-1111-1111-1111-111111111111@tls.example.com:443?security=tls&sni=tls.example.com&allowInsecure=1#NoPin",
    )
    .expect("vless insecure");
    assert!(insecure_no_pin.insecure);
    let err = build_xray_config(&insecure_no_pin, &opts)
        .expect_err("must reject allowInsecure without pinning");
    assert!(err.contains("pinnedPeerCertSha256") || err.contains("pcs"));

    let pin_hash = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    let with_pin = parse_uri(&format!(
        "vless://11111111-1111-1111-1111-111111111111@tls.example.com:443?security=tls&sni=tls.example.com&allowInsecure=1&pcs={pin_hash}&vcn=tls.example.com#Pinned"
    ))
    .expect("vless pinned");
    assert_eq!(with_pin.pinned_peer_cert_sha256.as_deref(), Some(pin_hash));
    assert_eq!(
        with_pin.verify_peer_cert_by_name.as_deref(),
        Some("tls.example.com")
    );

    let built = parse(&build_xray_config(&with_pin, &opts).expect("pinned xray config"));
    let tls_settings = &built["outbounds"][0]["streamSettings"]["tlsSettings"];
    assert!(tls_settings.get("allowInsecure").is_none());
    assert_eq!(tls_settings["pinnedPeerCertSha256"], json!(pin_hash));
    assert_eq!(
        tls_settings["verifyPeerCertByName"],
        json!("tls.example.com")
    );

    let raw_insecure = r#"{"outbounds":[{"protocol":"trojan","tag":"proxy","settings":{},"streamSettings":{"security":"tls","tlsSettings":{"serverName":"a.example","allowInsecure":true}}}]}"#;
    assert!(normalize_xray_json(raw_insecure, &opts).is_err());

    let raw_pinned = json!({
        "outbounds": [{
            "protocol": "trojan",
            "tag": "proxy",
            "settings": {},
            "streamSettings": {
                "security": "tls",
                "tlsSettings": {
                    "serverName": "a.example",
                    "allowInsecure": true,
                    "pinnedPeerCertSha256": pin_hash
                }
            }
        }]
    })
    .to_string();
    let norm_pinned = parse(&normalize_xray_json(&raw_pinned, &opts).expect("raw pinned"));
    let norm_tls = &norm_pinned["outbounds"][0]["streamSettings"]["tlsSettings"];
    assert!(norm_tls.get("allowInsecure").is_none());
    assert_eq!(norm_tls["pinnedPeerCertSha256"], json!(pin_hash));
}

#[test]
fn t16_local_proxy_per_session_auth_and_isolation() {
    let node = parse_uri("vless://11111111-1111-1111-1111-111111111111@node.example.com:443?security=tls&sni=node.example.com#Node")
        .expect("vless node");

    // 1. Default Xray & sing-box configs expose NO 10808/10809 listeners.
    let xr_iso = parse(&build_xray_config(&node, &XrayBuildOptionsDto::default()).expect("xr iso"));
    assert_eq!(xr_iso["inbounds"], json!([]));
    let sb_iso =
        parse(&build_singbox_config(&node, &SingBoxBuildOptionsDto::default()).expect("sb iso"));
    assert!(sb_iso["inbounds"]
        .as_array()
        .unwrap()
        .iter()
        .all(|i| i["listen_port"] != 10808 && i["listen_port"] != 10809));

    // 2. Ephemeral ports + per-session credentials propagate into Xray (accounts) & sing-box (users).
    let xr_auth = XrayBuildOptionsDto {
        socks_port: 44101,
        http_port: 44102,
        enable_socks_inbound: true,
        enable_http_inbound: true,
        socks_username: Some("vela-u".to_string()),
        socks_password: Some("vela-p".to_string()),
        http_username: Some("vela-u".to_string()),
        http_password: Some("vela-p".to_string()),
        ..Default::default()
    };
    let xr_val = parse(&build_xray_config(&node, &xr_auth).expect("xr auth"));
    let xr_socks = &xr_val["inbounds"][0];
    assert_eq!(xr_socks["port"], 44101);
    assert_eq!(xr_socks["settings"]["auth"], "password");
    assert_eq!(xr_socks["settings"]["accounts"][0]["user"], "vela-u");
    assert_eq!(xr_socks["settings"]["accounts"][0]["pass"], "vela-p");
    let xr_http = &xr_val["inbounds"][1];
    assert_eq!(xr_http["port"], 44102);
    assert_eq!(xr_http["settings"]["accounts"][0]["user"], "vela-u");
    assert_eq!(xr_http["settings"]["accounts"][0]["pass"], "vela-p");

    // 3. Same for Xray chain.
    let xr_chain = parse(&build_xray_chain_config(&node, &node, &xr_auth).expect("xr chain auth"));
    assert_eq!(xr_chain["inbounds"][0]["port"], 44101);
    assert_eq!(
        xr_chain["inbounds"][0]["settings"]["accounts"][0]["pass"],
        "vela-p"
    );

    // 4. Same for sing-box chain.
    let sb_auth = SingBoxBuildOptionsDto {
        socks_port: 44201,
        http_port: 44202,
        enable_socks_inbound: true,
        enable_http_inbound: true,
        local_proxy_username: Some("sb-u".to_string()),
        local_proxy_password: Some("sb-p".to_string()),
        ..Default::default()
    };
    let sb_chain = parse(&build_singbox_config(&node, &sb_auth).expect("sb auth"));
    let sb_inb = sb_chain["inbounds"].as_array().unwrap();
    assert!(sb_inb.iter().any(|i| i["tag"] == "socks-in"
        && i["listen_port"] == 44201
        && i["users"][0]["username"] == "sb-u"
        && i["users"][0]["password"] == "sb-p"));
    assert!(sb_inb.iter().any(|i| i["tag"] == "http-in"
        && i["listen_port"] == 44202
        && i["users"][0]["username"] == "sb-u"
        && i["users"][0]["password"] == "sb-p"));
}

#[test]
fn t17_raw_json_routing_overlay() {
    let custom_rule = vela_core::model::RoutingRuleDto {
        id: 1,
        pattern: "example.org".to_string(),
        match_type: "DOMAIN_SUFFIX".to_string(),
        action: "DIRECT".to_string(),
        enabled: true,
    };

    // 1. RAW_XRAY: default (false) leaves provider routing rules intact.
    let raw_xray = json!({
        "outbounds": [
            { "protocol": "trojan", "tag": "custom-proxy", "settings": { "servers": [{ "address": "1.2.3.4", "port": 443, "password": "pw" }] } }
        ],
        "routing": {
            "rules": [
                { "type": "field", "domain": ["domain:provider.example"], "outboundTag": "custom-proxy" }
            ]
        }
    })
    .to_string();

    let xr_off = XrayBuildOptionsDto {
        custom_rules: vec![custom_rule.clone()],
        preset: "BYPASS_LOCAL_AND_COUNTRY".to_string(),
        bypass_country_code: "ru".to_string(),
        apply_routing_to_raw_json: false,
        ..Default::default()
    };
    let xr_off_val = parse(&normalize_xray_json(&raw_xray, &xr_off).expect("raw xray off"));
    let xr_off_rules = xr_off_val["routing"]["rules"].as_array().unwrap();
    assert!(xr_off_rules
        .iter()
        .all(|r| r.get("domain") != Some(&json!(["domain:example.org"]))));

    let xr_on = XrayBuildOptionsDto {
        apply_routing_to_raw_json: true,
        ..xr_off
    };
    let xr_on_val = parse(&normalize_xray_json(&raw_xray, &xr_on).expect("raw xray on"));
    let xr_on_rules = xr_on_val["routing"]["rules"].as_array().unwrap();
    // Rules 0 and 1 are dns-out & dns-internal; overlay rule sits immediately at index 2.
    assert_eq!(xr_on_rules[2]["domain"], json!(["domain:example.org"]));
    assert_eq!(xr_on_rules[2]["outboundTag"], json!("direct"));
    assert!(xr_on_rules
        .iter()
        .any(|r| r.get("domain") == Some(&json!(["domain:provider.example"]))));
    assert!(xr_on_val["outbounds"]
        .as_array()
        .unwrap()
        .iter()
        .any(|o| o["tag"] == "direct"));
    assert!(xr_on_val["outbounds"]
        .as_array()
        .unwrap()
        .iter()
        .any(|o| o["tag"] == "block"));

    // 2. RAW_SINGBOX: default (false) leaves route.rules intact; true inserts after sniff/hijack-dns.
    let raw_sb_node = vela_core::model::ProxyOutboundSpec {
        protocol: ProxyProtocol::RawSingbox,
        raw_full_config_json: Some(
            json!({
                "outbounds": [
                    { "type": "trojan", "tag": "my-proxy", "server": "1.2.3.4", "server_port": 443, "password": "pw" }
                ],
                "route": {
                    "rules": [
                        { "action": "sniff" },
                        { "protocol": "dns", "action": "hijack-dns" },
                        { "domain_suffix": ["provider.example"], "outbound": "my-proxy" }
                    ]
                }
            })
            .to_string(),
        ),
        ..Default::default()
    };

    let sb_off = SingBoxBuildOptionsDto {
        custom_rules: vec![custom_rule.clone()],
        preset: "ADBLOCK".to_string(),
        apply_routing_to_raw_json: false,
        ..Default::default()
    };
    let sb_off_val = parse(&build_singbox_config(&raw_sb_node, &sb_off).expect("raw sb off"));
    let sb_off_rules = sb_off_val["route"]["rules"].as_array().unwrap();
    assert!(sb_off_rules
        .iter()
        .all(|r| r.get("domain_suffix") != Some(&json!(["example.org"]))));
    assert!(sb_off_val["route"].get("rule_set").is_none());

    let sb_on = SingBoxBuildOptionsDto {
        apply_routing_to_raw_json: true,
        ..sb_off
    };
    let sb_on_val = parse(&build_singbox_config(&raw_sb_node, &sb_on).expect("raw sb on"));
    let sb_on_rules = sb_on_val["route"]["rules"].as_array().unwrap();
    assert_eq!(sb_on_rules[0]["action"], json!("sniff"));
    assert_eq!(sb_on_rules[1]["action"], json!("hijack-dns"));
    let overlay_idx = sb_on_rules
        .iter()
        .position(|r| r.get("domain_suffix") == Some(&json!(["example.org"])))
        .expect("overlay rule present");
    let provider_idx = sb_on_rules
        .iter()
        .position(|r| r.get("domain_suffix") == Some(&json!(["provider.example"])))
        .expect("provider rule preserved");
    assert!(
        overlay_idx < provider_idx,
        "overlay rule must precede provider rule"
    );
    assert!(sb_on_val["route"]["rule_set"]
        .as_array()
        .unwrap()
        .iter()
        .any(|rs| rs["tag"] == "geosite-category-ads-all"));
    assert!(sb_on_val["outbounds"]
        .as_array()
        .unwrap()
        .iter()
        .any(|o| o["type"] == "direct"));
    assert!(sb_on_val["outbounds"]
        .as_array()
        .unwrap()
        .iter()
        .any(|o| o["type"] == "block"));
}

#[test]
fn t18_dns_presets_doq_and_fakeip() {
    let vless = parse_uri(
        "vless://11111111-1111-1111-1111-111111111111@node.example.com:443?security=tls&sni=node.example.com#Node",
    )
    .expect("parse vless");

    // 1. DEFAULT preserves existing Xray and sing-box DNS config (no fakeip)
    let xr_def = parse(&build_xray_config(&vless, &XrayBuildOptionsDto::default()).unwrap());
    assert_eq!(
        xr_def["dns"]["servers"],
        json!(["https://1.1.1.1/dns-query", "tcp://8.8.8.8"])
    );
    let sb_def = parse(&build_singbox_config(&vless, &SingBoxBuildOptionsDto::default()).unwrap());
    assert!(sb_def["dns"]["servers"]
        .as_array()
        .unwrap()
        .iter()
        .all(|s| s["type"] != json!("fakeip")));

    // 2. Xray with QUAD9_DOH and CLOUDFLARE_DOQ (maps DoQ -> DoH safely without +local leaks)
    let xr_q9 = parse(
        &build_xray_config(
            &vless,
            &XrayBuildOptionsDto {
                dns_preset: "QUAD9_DOH".to_string(),
                ..Default::default()
            },
        )
        .unwrap(),
    );
    assert_eq!(
        xr_q9["dns"]["servers"][0],
        json!("https://dns.quad9.net/dns-query")
    );
    let xr_doq = parse(
        &build_xray_config(
            &vless,
            &XrayBuildOptionsDto {
                dns_preset: "CLOUDFLARE_DOQ".to_string(),
                ..Default::default()
            },
        )
        .unwrap(),
    );
    assert_eq!(
        xr_doq["dns"]["servers"][0],
        json!("https://cloudflare-dns.com/dns-query")
    );

    // 3. sing-box with CLOUDFLARE_DOQ + fakeip (IPv4 only omits inet6_range; IPV4_IPV6 adds fc00::/18)
    let sb_doq_v4 = parse(
        &build_singbox_config(
            &vless,
            &SingBoxBuildOptionsDto {
                dns_preset: "CLOUDFLARE_DOQ".to_string(),
                fake_ip_enabled: true,
                ip_type: "IPV4".to_string(),
                ..Default::default()
            },
        )
        .unwrap(),
    );
    let remote_v4 = sb_doq_v4["dns"]["servers"]
        .as_array()
        .unwrap()
        .iter()
        .find(|s| s["tag"] == "remote-dns")
        .unwrap();
    assert_eq!(remote_v4["type"], json!("quic"));
    assert_eq!(remote_v4["server"], json!("dns.cloudflare.com"));
    assert_eq!(remote_v4["server_port"], json!(853));
    let fakeip_v4 = sb_doq_v4["dns"]["servers"]
        .as_array()
        .unwrap()
        .iter()
        .find(|s| s["tag"] == "fakeip-dns")
        .unwrap();
    assert_eq!(fakeip_v4["type"], json!("fakeip"));
    assert_eq!(fakeip_v4["inet4_range"], json!("198.18.0.0/15"));
    assert!(fakeip_v4.get("inet6_range").is_none());

    let sb_doq_dual = parse(
        &build_singbox_config(
            &vless,
            &SingBoxBuildOptionsDto {
                dns_preset: "ADGUARD_DOQ".to_string(),
                fake_ip_enabled: true,
                ip_type: "IPV4_IPV6".to_string(),
                preset: "BYPASS_LOCAL_AND_COUNTRY".to_string(),
                bypass_country_code: "ru".to_string(),
                ..Default::default()
            },
        )
        .unwrap(),
    );
    let fakeip_dual = sb_doq_dual["dns"]["servers"]
        .as_array()
        .unwrap()
        .iter()
        .find(|s| s["tag"] == "fakeip-dns")
        .unwrap();
    assert_eq!(fakeip_dual["inet6_range"], json!("fc00::/18"));
    let dns_rules = sb_doq_dual["dns"]["rules"].as_array().unwrap();
    assert_eq!(dns_rules[0]["server"], json!("local-dns"));
    assert_eq!(dns_rules[1]["server"], json!("fakeip-dns"));
    assert_eq!(sb_doq_dual["route"]["rules"][0]["action"], json!("sniff"));
}

#[test]
fn t20_xray_hysteria2_and_singbox_dns_srs_hardening() {
    // 1. Xray Hysteria2 outbound uses protocol="hysteria", version=2, hysteriaSettings, finalmask.
    let hy2 = ProxyOutboundSpec {
        protocol: ProxyProtocol::Hysteria2,
        name: "Hy2".into(),
        host: "hy.example.com".into(),
        port: 443,
        uuid_or_password: "secret-auth-password".into(),
        tls_enabled: true,
        sni: Some("sni.example.com".into()),
        hy2_obfs_type: Some("salamander".into()),
        hy2_obfs_password: Some("obfs-pass".into()),
        hy2_up_mbps: Some(50),
        hy2_down_mbps: Some(200),
        hy2_port_hopping: Some("20000-40000".into()),
        hy2_pin_sha256: Some(
            "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff".into(),
        ),
        ..Default::default()
    };
    let xr_json = build_xray_config(&hy2, &XrayBuildOptionsDto::default()).expect("xray hy2");
    let xr = parse(&xr_json);
    let ob = &xr["outbounds"][0];
    assert_eq!(ob["protocol"], json!("hysteria"));
    assert_eq!(ob["settings"]["version"], json!(2));
    assert_eq!(ob["settings"]["address"], json!("hy.example.com"));
    assert_eq!(ob["settings"]["port"], json!(443));
    let ss = &ob["streamSettings"];
    assert_eq!(ss["network"], json!("hysteria"));
    assert_eq!(ss["security"], json!("tls"));
    assert_eq!(ss["tlsSettings"]["alpn"], json!(["h3"]));
    assert_eq!(ss["hysteriaSettings"]["version"], json!(2));
    assert_eq!(
        ss["hysteriaSettings"]["auth"],
        json!("secret-auth-password")
    );
    assert_eq!(ss["finalmask"]["udp"][0]["type"], json!("salamander"));
    assert_eq!(ss["finalmask"]["quicParams"]["congestion"], json!("brutal"));
    assert_eq!(
        ss["finalmask"]["quicParams"]["udpHop"]["ports"],
        json!("20000-40000")
    );
    assert_eq!(
        ss["finalmask"]["quicParams"]["udpHop"]["interval"],
        json!("30")
    );
    assert!(ob.get("mux").is_none());
    // Backup / UI protocol string must stay "hysteria2" for Android compatibility.
    assert_eq!(hy2.protocol.as_xray_str(), "hysteria2");
    assert_eq!(hy2.protocol.as_xray_outbound_protocol(), "hysteria");

    // 1b. Invalid Hy2 obfs password / unknown obfs / bad pinSHA256 are rejected explicitly.
    let mut bad_obfs = hy2.clone();
    bad_obfs.hy2_obfs_password = Some("ab".into());
    assert!(build_xray_config(&bad_obfs, &XrayBuildOptionsDto::default()).is_err());
    let mut bad_obfs_type = hy2.clone();
    bad_obfs_type.hy2_obfs_type = Some("unknown".into());
    assert!(build_xray_config(&bad_obfs_type, &XrayBuildOptionsDto::default()).is_err());
    let mut bad_pin = hy2.clone();
    bad_pin.hy2_pin_sha256 = Some("not-a-hex-pin".into());
    assert!(build_xray_config(&bad_pin, &XrayBuildOptionsDto::default()).is_err());

    // 1c. Chain builder skips TLS fragment on Hy2 entry and strips udpHop on Hy2 exit.
    let chain_opts = XrayBuildOptionsDto {
        tls_fragment_enabled: true,
        ..Default::default()
    };
    let chain = parse(&build_xray_chain_config(&hy2, &hy2, &chain_opts).expect("hy2 chain"));
    let entry_ob = chain["outbounds"]
        .as_array()
        .unwrap()
        .iter()
        .find(|o| o["tag"] == "entry-proxy")
        .unwrap();
    assert!(entry_ob["streamSettings"]["sockopt"]
        .get("dialerProxy")
        .is_none());
    let exit_ob = chain["outbounds"]
        .as_array()
        .unwrap()
        .iter()
        .find(|o| o["tag"] == "proxy")
        .unwrap();
    assert_eq!(
        exit_ob["streamSettings"]["sockopt"]["dialerProxy"],
        json!("entry-proxy")
    );
    assert!(exit_ob["streamSettings"]["finalmask"]["quicParams"]
        .get("udpHop")
        .is_none());

    // 2. sing-box uses encrypted DoH bootstrap (non-RU-bypass) & domestic UDP in RU bypass.
    let sb_opts = SingBoxBuildOptionsDto {
        routing_profiles_enabled: true,
        preset: "ADBLOCK".into(),
        ..Default::default()
    };
    let sb = parse(&build_singbox_config(&hy2, &sb_opts).expect("sb adblock"));
    let local_dns = sb["dns"]["servers"]
        .as_array()
        .unwrap()
        .iter()
        .find(|s| s["tag"] == "local-dns")
        .unwrap();
    assert_eq!(local_dns["type"], json!("https"));
    assert_eq!(local_dns["server_port"], json!(443));
    let adblock_dns_rule = sb["dns"]["rules"]
        .as_array()
        .unwrap()
        .iter()
        .find(|r| {
            r["rule_set"]
                .as_array()
                .is_some_and(|a| a.iter().any(|v| v == "geosite-category-ads-all"))
        })
        .unwrap();
    assert_eq!(adblock_dns_rule["action"], json!("reject"));
    for rs in sb["route"]["rule_set"].as_array().unwrap() {
        assert_eq!(rs["download_detour"], json!("proxy-out"));
    }

    let sb_ru = parse(
        &build_singbox_config(
            &hy2,
            &SingBoxBuildOptionsDto {
                routing_profiles_enabled: true,
                preset: "BYPASS_LOCAL_AND_COUNTRY".into(),
                bypass_country_code: "ru".into(),
                ..Default::default()
            },
        )
        .expect("sb ru bypass"),
    );
    let ru_local_dns = sb_ru["dns"]["servers"]
        .as_array()
        .unwrap()
        .iter()
        .find(|s| s["tag"] == "local-dns")
        .unwrap();
    assert_eq!(ru_local_dns["type"], json!("udp"));
    assert_eq!(ru_local_dns["server"], json!("77.88.8.8"));

    // 3. raw_singbox sanitizes client_subnet, preserves bootstrap DNS, catches legacy udp://.
    let raw_sb = json!({
        "dns": {
            "client_subnet": "1.2.3.4/24",
            "servers": [
                { "tag": "bootstrap-dns", "type": "local", "client_subnet": "1.2.3.4/24" },
                { "tag": "bad-local", "type": "local", "client_subnet": "1.2.3.4/24" },
                { "tag": "bad-udp", "type": "udp", "server": "8.8.8.8", "detour": "freedom" },
                { "tag": "legacy-udp", "address": "udp://8.8.4.4" }
            ]
        },
        "route": { "default_domain_resolver": "bootstrap-dns" },
        "outbounds": [
            { "type": "vless", "tag": "main-vless", "server": "v.example.com", "server_port": 443 },
            { "type": "direct", "tag": "freedom" }
        ]
    });
    let raw_spec = ProxyOutboundSpec {
        protocol: ProxyProtocol::RawSingbox,
        name: "Raw".into(),
        raw_full_config_json: Some(raw_sb.to_string()),
        ..Default::default()
    };
    let sanitized = parse(
        &build_singbox_config(
            &raw_spec,
            &SingBoxBuildOptionsDto {
                ip_type: "ipv4".into(),
                ..Default::default()
            },
        )
        .expect("sanitized raw sb"),
    );
    assert!(sanitized["dns"].get("client_subnet").is_none());
    assert_eq!(sanitized["dns"]["strategy"], json!("ipv4_only"));
    for srv in sanitized["dns"]["servers"].as_array().unwrap() {
        assert!(srv.get("client_subnet").is_none());
        if srv["tag"] == "bootstrap-dns" {
            assert_eq!(srv["type"], json!("local"));
        } else {
            assert_eq!(srv["type"], json!("https"));
            assert_eq!(srv["detour"], json!("main-vless"));
        }
    }

    // 4. RawXray / RawSingbox / chain RawXray without raw JSON fail explicitly.
    let bad_raw_xr = ProxyOutboundSpec {
        protocol: ProxyProtocol::RawXray,
        name: "EmptyRaw".into(),
        ..Default::default()
    };
    assert!(build_xray_config(&bad_raw_xr, &XrayBuildOptionsDto::default()).is_err());
    assert!(build_xray_chain_config(&bad_raw_xr, &hy2, &XrayBuildOptionsDto::default()).is_err());
    let bad_raw_sb = ProxyOutboundSpec {
        protocol: ProxyProtocol::RawSingbox,
        name: "EmptyRawSb".into(),
        ..Default::default()
    };
    assert!(build_singbox_config(&bad_raw_sb, &SingBoxBuildOptionsDto::default()).is_err());
}

#[test]
fn t19_wireguard_and_amneziawg() {
    let priv_key = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=";
    let pub_key = "AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI=";
    let psk = "AwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwM=";

    // 1. Parse wg:// URI with reserved bytes and IPv4+IPv6 addresses
    let wg_uri = format!(
        "wg://{priv_key}@wg.example.com:51820?publickey={pub_key}&presharedkey={psk}&address=10.0.0.2/32,fd00::2/128&dns=1.1.1.1&allowedips=0.0.0.0/0,::/0&mtu=1280&keepalive=25&reserved=1,2,3#🇩🇪 WG-DE"
    );
    let spec = parse_uri(&wg_uri).expect("wg uri must parse");
    assert_eq!(spec.protocol, ProxyProtocol::Wireguard);
    assert_eq!(spec.display_protocol.as_deref(), Some("WIREGUARD"));
    assert_eq!(spec.host, "wg.example.com");
    assert_eq!(spec.port, 51820);
    assert_eq!(spec.uuid_or_password, priv_key);
    assert_eq!(spec.wg_public_key.as_deref(), Some(pub_key));
    assert_eq!(spec.wg_pre_shared_key.as_deref(), Some(psk));
    assert_eq!(spec.wg_address, vec!["10.0.0.2/32", "fd00::2/128"]);
    assert_eq!(spec.wg_mtu, Some(1280));
    assert_eq!(spec.wg_keep_alive, Some(25));
    assert_eq!(spec.wg_reserved, vec![1, 2, 3]);
    assert_eq!(spec.country_code, "DE");

    // 2. Xray config generation: native wireguard, noKernelTun=true, NO streamSettings, NO mux
    let xray_cfg = parse(
        &build_xray_config(
            &spec,
            &XrayBuildOptionsDto {
                mux_enabled: true,
                ..Default::default()
            },
        )
        .expect("xray wg config"),
    );
    let x_out = &xray_cfg["outbounds"][0];
    assert_eq!(x_out["protocol"], json!("wireguard"));
    assert!(x_out.get("streamSettings").is_none());
    assert!(x_out.get("mux").is_none());
    assert_eq!(x_out["settings"]["noKernelTun"], json!(true));
    assert_eq!(x_out["settings"]["mtu"], json!(1280));
    assert_eq!(x_out["settings"]["reserved"], json!([1, 2, 3]));
    assert_eq!(x_out["settings"]["secretKey"], json!(priv_key));
    assert_eq!(x_out["settings"]["peers"][0]["publicKey"], json!(pub_key));
    assert_eq!(x_out["settings"]["peers"][0]["preSharedKey"], json!(psk));
    assert_eq!(x_out["settings"]["peers"][0]["keepAlive"], json!(25));
    assert_eq!(
        x_out["settings"]["peers"][0]["endpoint"],
        json!("wg.example.com:51820")
    );

    // 3. sing-box config generation: WireGuard endpoint (sing-box 1.11+), NO legacy outbound, NO multiplex
    let sb_cfg = parse(
        &build_singbox_config(
            &spec,
            &SingBoxBuildOptionsDto {
                mux_enabled: true,
                ..Default::default()
            },
        )
        .expect("singbox wg config"),
    );
    assert!(sb_cfg["outbounds"]
        .as_array()
        .unwrap()
        .iter()
        .all(|o| o["type"] != "wireguard"));
    let s_ep = sb_cfg["endpoints"]
        .as_array()
        .unwrap()
        .iter()
        .find(|o| o["tag"] == "proxy-out")
        .unwrap();
    assert_eq!(s_ep["type"], json!("wireguard"));
    assert!(s_ep.get("multiplex").is_none());
    assert_eq!(s_ep["address"], json!(["10.0.0.2/32", "fd00::2/128"]));
    assert_eq!(s_ep["private_key"], json!(priv_key));
    assert_eq!(s_ep["mtu"], json!(1280));
    let s_peer = &s_ep["peers"][0];
    assert_eq!(s_peer["address"], json!("wg.example.com"));
    assert_eq!(s_peer["port"], json!(51820));
    assert_eq!(s_peer["public_key"], json!(pub_key));
    assert_eq!(s_peer["pre_shared_key"], json!(psk));
    assert_eq!(s_peer["allowed_ips"], json!(["0.0.0.0/0", "::/0"]));
    assert_eq!(s_peer["persistent_keepalive_interval"], json!(25));
    assert_eq!(s_peer["reserved"], json!([1, 2, 3]));

    // 3b. awg:// URI scheme is accepted and tagged as AWG
    let awg_uri = format!(
        "awg://{priv_key}@1.2.3.4:51821?publickey={pub_key}&jc=4&jmin=40&jmax=70&s1=15&s2=25&h1=100&h2=200&h3=300&h4=400#AWG-Short"
    );
    let awg_from_uri = parse_uri(&awg_uri).expect("awg:// uri must parse");
    assert_eq!(awg_from_uri.protocol, ProxyProtocol::Wireguard);
    assert_eq!(awg_from_uri.display_protocol.as_deref(), Some("AWG"));
    assert_eq!(awg_from_uri.wg_jc, Some(4));

    // 4. Parse AmneziaWG .conf INI (preserves Jc/Jmin/Jmax/S1/S2/H1..H4 and tags as AWG)
    let awg_conf = format!(
        r#"
[Interface]
PrivateKey = {priv_key}
Address = 10.8.1.2/32, fd00:8::2/128
DNS = 1.1.1.1, 8.8.8.8
MTU = 1360
Jc = 4
Jmin = 40
Jmax = 70
S1 = 15
S2 = 25
H1 = 123456789
H2 = 223456789
H3 = 323456789
H4 = 3000000000

[Peer]
PublicKey = {pub_key}
PresharedKey = {psk}
Endpoint = 1.2.3.4:51821
AllowedIPs = 0.0.0.0/0, ::/0
PersistentKeepalive = 20
"#
    );
    let parsed_body = parse_subscription_body(&awg_conf);
    assert_eq!(parsed_body.detected_format, "wireguard-conf");
    assert_eq!(parsed_body.nodes.len(), 1);
    let awg = &parsed_body.nodes[0];
    assert_eq!(awg.protocol, ProxyProtocol::Wireguard);
    assert_eq!(awg.display_protocol.as_deref(), Some("AWG"));
    assert_eq!(awg.wg_jc, Some(4));
    assert_eq!(awg.wg_jmin, Some(40));
    assert_eq!(awg.wg_jmax, Some(70));
    assert_eq!(awg.wg_s1, Some(15));
    assert_eq!(awg.wg_s2, Some(25));
    assert_eq!(awg.wg_h1, Some(123456789));
    assert_eq!(awg.wg_h4, Some(3000000000));

    // 5. Validation rejections: bad key, bad MTU, Jmin > Jmax
    assert!(parse_uri(&format!(
        "wg://badkey@wg.example.com:51820?publickey={pub_key}"
    ))
    .is_none());
    assert!(parse_uri(&format!(
        "wg://{priv_key}@wg.example.com:51820?publickey={pub_key}&mtu=100"
    ))
    .is_none());
    assert!(parse_uri(&format!(
        "wg://{priv_key}@wg.example.com:51820?publickey={pub_key}&jmin=90&jmax=40"
    ))
    .is_none());
}
