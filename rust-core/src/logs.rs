//! Connection log parsers (port of `ConnectionLogParsers.kt`).

use crate::model::{ClashConnectionItem, ConnectionEvent};
use regex::Regex;
use serde_json::Value;
use std::sync::OnceLock;

fn access_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?i)(accepted|rejected)\s+(tcp|udp):\s*(\[[^\]]+\]|[^\s:\[\]]+)(?::(\d+))?\s*(?:\[([^\]]*)\])?",
        )
        .unwrap()
    })
}

fn to_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i)\bto\s+(\[[^\]]+\]|[^\s:\[\]]+):(\d+)").unwrap())
}

fn fallback_host_port_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(\[[^\]]+\]|[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}|(?:\d{1,3}\.){3}\d{1,3}):(\d+)")
            .unwrap()
    })
}

fn bracket_tag_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\[([^\]]+)\]").unwrap())
}

fn arrow_tag_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"=>\s*([A-Za-z0-9_.\-]+)").unwrap())
}

fn chain_split_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"->|>>|=>").unwrap())
}

fn time_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^(?:\d{2}:\d{2}:\d{2}|\d+)$").unwrap())
}

const IGNORED_LOG_BRACKETS: &[&str] = &["sing-box", "xray", "app", "tun2socks"];

/// Trims surrounding `[ ... ]` brackets.
fn strip_brackets(host: &str) -> String {
    let trimmed = host.trim();
    if trimmed.len() > 2 && trimmed.starts_with('[') && trimmed.ends_with(']') {
        trimmed[1..trimmed.len() - 1].to_string()
    } else {
        trimmed.to_string()
    }
}

/// Takes the last hop of a chain like `socks-in -> proxy`.
fn extract_last_chain_tag(bracket_content: &str) -> String {
    chain_split_re()
        .split(bracket_content)
        .last()
        .unwrap_or("")
        .trim()
        .trim_matches(['[', ']', '<', '>'])
        .to_string()
}

fn parse_port(s: &str) -> i32 {
    s.trim().parse::<i32>().unwrap_or(0)
}

pub fn is_loopback_host(host: &str) -> bool {
    let h = host.trim().to_lowercase();
    matches!(
        h.as_str(),
        "127.0.0.1" | "localhost" | "::1" | "[::1]" | "0.0.0.0"
    )
}

/// Classifies an outbound tag strictly (no substring false positives).
pub fn classify_outbound_tag(raw_tag: &str, rejected: bool) -> &'static str {
    if rejected {
        return "BLOCK";
    }
    let lower = raw_tag.trim().to_lowercase();
    if lower.is_empty() {
        return "PROXY";
    }
    match lower.as_str() {
        "dns" | "dns-out" | "hijack-dns" => "DNS",
        "direct" | "direct-out" | "freedom" | "bypass" => "DIRECT",
        "block" | "block-out" | "blackhole" | "reject" => "BLOCK",
        _ => "PROXY",
    }
}

fn extract_singbox_tag(line: &str) -> String {
    if let Some(cap) = arrow_tag_re().captures(line) {
        return cap[1].trim().to_string();
    }
    let mut last = None;
    for cap in bracket_tag_re().captures_iter(line) {
        let tag = cap[1].trim().to_string();
        if tag.is_empty() {
            continue;
        }
        if IGNORED_LOG_BRACKETS.contains(&tag.to_lowercase().as_str()) {
            continue;
        }
        if time_re().is_match(&tag) {
            continue;
        }
        if tag.eq_ignore_ascii_case("tun-in") {
            continue;
        }
        last = Some(tag);
    }
    last.unwrap_or_default()
}

/// Parses an Xray access log line.
pub fn parse_xray_log_line(line: &str, timestamp: i64) -> Option<ConnectionEvent> {
    let caps = access_re().captures(line)?;
    let rejected = caps[1].eq_ignore_ascii_case("rejected");
    let network = caps[2].to_uppercase();
    let host = strip_brackets(&caps[3]);
    if host.is_empty() || is_loopback_host(&host) {
        return None;
    }

    let port = caps.get(4).map(|m| parse_port(m.as_str())).unwrap_or(0);
    let bracket = caps.get(5).map(|m| m.as_str().trim()).unwrap_or("");
    let raw_tag = if !bracket.is_empty() {
        extract_last_chain_tag(bracket)
    } else {
        String::new()
    };

    Some(ConnectionEvent {
        id: 0,
        host,
        port,
        network,
        outbound: classify_outbound_tag(&raw_tag, rejected).to_string(),
        raw_tag: if raw_tag.trim().is_empty() {
            if rejected { "block" } else { "proxy" }.to_string()
        } else {
            raw_tag
        },
        core: "Xray".to_string(),
        timestamp,
        hit_count: 1,
    })
}

/// Parses a sing-box connection log line.
pub fn parse_singbox_log_line(line: &str, timestamp: i64) -> Option<ConnectionEvent> {
    if line.trim().is_empty() {
        return None;
    }
    let lower = line.to_lowercase();
    let is_connection_line = lower.contains("outbound connection")
        || lower.contains("outbound packet connection")
        || lower.contains("rejected")
        || lower.contains("hijack-dns")
        || lower.contains("connection to ");
    if !is_connection_line {
        return None;
    }

    let rejected = lower.contains("rejected") || lower.contains("reject");
    let raw_tag = {
        let t = extract_singbox_tag(line);
        if t.trim().is_empty() && rejected {
            "block-out".to_string()
        } else {
            t
        }
    };
    if raw_tag.is_empty() {
        return None;
    }

    let m = to_re()
        .captures(line)
        .or_else(|| fallback_host_port_re().captures(line))?;
    let host = strip_brackets(&m[1]);
    if host.is_empty() || is_loopback_host(&host) {
        return None;
    }

    let port = parse_port(&m[2]);
    let network = if lower.contains("udp") || lower.contains("packet") {
        "UDP"
    } else {
        "TCP"
    };

    Some(ConnectionEvent {
        id: 0,
        host,
        port,
        network: network.to_string(),
        outbound: classify_outbound_tag(&raw_tag, rejected).to_string(),
        raw_tag,
        core: "sing-box".to_string(),
        timestamp,
        hit_count: 1,
    })
}

fn json_string(obj: &Value, key: &str) -> Option<String> {
    obj.get(key).and_then(Value::as_str).map(|s| s.to_string())
}

fn json_port(obj: &Value, key: &str) -> Option<i32> {
    match obj.get(key)? {
        Value::Number(n) => n.as_i64().map(|v| v as i32),
        Value::String(s) => s.trim().parse::<i32>().ok(),
        _ => None,
    }
}

/// Parses a Clash / sing-box `/connections` API payload.
pub fn parse_singbox_connections(json_str: &str, timestamp: i64) -> Vec<ClashConnectionItem> {
    let mut out = Vec::new();
    if json_str.trim().is_empty() {
        return out;
    }
    let root: Value = match serde_json::from_str(json_str) {
        Ok(v) => v,
        Err(_) => return out,
    };
    let connections = match root.get("connections").and_then(Value::as_array) {
        Some(arr) => arr,
        None => return out,
    };

    for conn in connections {
        let conn_id = json_string(conn, "id").unwrap_or_default();
        let meta = match conn.get("metadata").filter(|v| v.is_object()) {
            Some(m) => m,
            None => continue,
        };

        let host_raw = json_string(meta, "host").unwrap_or_default();
        let ip_raw = json_string(meta, "destinationIP").unwrap_or_default();
        let host = strip_brackets(if host_raw.trim().is_empty() {
            &ip_raw
        } else {
            &host_raw
        });
        if host.is_empty() || is_loopback_host(&host) {
            continue;
        }

        let port = json_port(meta, "destinationPort")
            .or_else(|| json_port(meta, "port"))
            .unwrap_or(0);
        let network = json_string(meta, "network").unwrap_or_else(|| "tcp".to_string());

        let chains = conn.get("chains").and_then(Value::as_array);
        let raw_tag = chains
            .as_ref()
            .and_then(|c| c.first())
            .and_then(Value::as_str)
            .map(|s| s.trim().to_string())
            .or_else(|| {
                chains
                    .as_ref()
                    .and_then(|c| c.last())
                    .and_then(Value::as_str)
                    .map(|s| s.trim().to_string())
            })
            .or_else(|| json_string(conn, "rule").map(|s| s.trim().to_string()))
            .unwrap_or_else(|| "proxy-out".to_string());

        out.push(ClashConnectionItem {
            conn_id,
            event: ConnectionEvent {
                id: 0,
                host,
                port,
                network: network.to_uppercase(),
                outbound: classify_outbound_tag(&raw_tag, false).to_string(),
                raw_tag,
                core: "sing-box".to_string(),
                timestamp,
                hit_count: 1,
            },
        });
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classify_tags() {
        assert_eq!(
            classify_outbound_tag("proxy-ankpwsqenz-liberty-nodes-online-direct", false),
            "PROXY"
        );
        assert_eq!(classify_outbound_tag("proxy", false), "PROXY");
        assert_eq!(classify_outbound_tag("dns-out", false), "DNS");
        assert_eq!(classify_outbound_tag("direct", false), "DIRECT");
        assert_eq!(classify_outbound_tag("anything", true), "BLOCK");
        assert_eq!(classify_outbound_tag("", false), "PROXY");
    }

    #[test]
    fn loopback_hosts() {
        assert!(is_loopback_host("127.0.0.1"));
        assert!(is_loopback_host("  localhost "));
        assert!(is_loopback_host("[::1]"));
        assert!(is_loopback_host("0.0.0.0"));
        assert!(!is_loopback_host("8.8.8.8"));
    }

    #[test]
    fn xray_tcp_proxy() {
        let line = "2026-12-07 21:00:00 from 127.0.0.1:51234 accepted tcp:youtube.com:443 [socks-in -> proxy]";
        let ev = parse_xray_log_line(line, 100).expect("event");
        assert_eq!(ev.host, "youtube.com");
        assert_eq!(ev.port, 443);
        assert_eq!(ev.network, "TCP");
        assert_eq!(ev.outbound, "PROXY");
        assert_eq!(ev.raw_tag, "proxy");
        assert_eq!(ev.core, "Xray");
        assert_eq!(ev.timestamp, 100);
    }

    #[test]
    fn xray_udp_dns() {
        let line = "[21:00:00] [Xray] accepted udp:1.1.1.1:53 [socks-in >> dns-out]";
        let ev = parse_xray_log_line(line, 1).expect("event");
        assert_eq!(ev.network, "UDP");
        assert_eq!(ev.outbound, "DNS");
        assert_eq!(ev.raw_tag, "dns-out");
    }

    #[test]
    fn xray_direct_and_rejected() {
        let direct = "2026-12-07 21:00:00 accepted tcp:local.example:80 [socks-in -> direct]";
        let ev = parse_xray_log_line(direct, 2).expect("event");
        assert_eq!(ev.outbound, "DIRECT");

        let rejected = "2026-12-07 21:00:00 rejected tcp:ads.example.com:443 [socks-in -> block]";
        let ev = parse_xray_log_line(rejected, 3).expect("event");
        assert_eq!(ev.outbound, "BLOCK");
        assert_eq!(ev.raw_tag, "block");
    }

    #[test]
    fn xray_liberty_tag_is_proxy() {
        let line = "2026-12-07 21:00:00 accepted tcp:liberty.example:443 [socks-in -> proxy-ankpwsqenz-liberty-nodes-online-direct]";
        let ev = parse_xray_log_line(line, 4).expect("event");
        assert_eq!(ev.outbound, "PROXY");
    }

    #[test]
    fn xray_loopback_is_none() {
        let line = "2026-12-07 21:00:00 accepted tcp:127.0.0.1:5000 [socks-in -> proxy]";
        assert!(parse_xray_log_line(line, 5).is_none());
        assert!(parse_xray_log_line("no match here", 5).is_none());
    }

    #[test]
    fn singbox_log_lines() {
        let line = "2026/12/07 21:00:00 INFO outbound connection to 1.1.1.1:443 [proxy-out]";
        let ev = parse_singbox_log_line(line, 10).expect("event");
        assert_eq!(ev.host, "1.1.1.1");
        assert_eq!(ev.port, 443);
        assert_eq!(ev.network, "TCP");
        assert_eq!(ev.outbound, "PROXY");
        assert_eq!(ev.raw_tag, "proxy-out");
        assert_eq!(ev.core, "sing-box");

        let udp = "2026/12/07 21:00:01 INFO outbound packet connection to 8.8.8.8:53 [dns-out]";
        let ev = parse_singbox_log_line(udp, 11).expect("event");
        assert_eq!(ev.network, "UDP");
        assert_eq!(ev.outbound, "DNS");

        let rejected = "2026/12/07 21:00:02 INFO rejected connection to 9.9.9.9:443 [block-out]";
        let ev = parse_singbox_log_line(rejected, 12).expect("event");
        assert_eq!(ev.outbound, "BLOCK");

        // arrow style
        let arrow =
            "2026/12/07 21:00:03 INFO outbound connection to example.org:8443 tun-in => freedom";
        let ev = parse_singbox_log_line(arrow, 13).expect("event");
        assert_eq!(ev.outbound, "DIRECT");

        // non-connection lines and loopback are ignored
        assert!(parse_singbox_log_line("just some log", 14).is_none());
        assert!(parse_singbox_log_line("", 15).is_none());
        assert!(parse_singbox_log_line(
            "2026/12/07 21:00:04 INFO outbound connection to 127.0.0.1:8080 [proxy-out]",
            16
        )
        .is_none());
    }

    #[test]
    fn clash_connections_json() {
        let json = r#"{
            "connections": [
                {
                    "id": "c1",
                    "metadata": { "host": "youtube.com", "destinationPort": "443", "network": "tcp" },
                    "chains": ["proxy-out"]
                },
                {
                    "id": "c2",
                    "metadata": { "host": "127.0.0.1", "destinationPort": "9090", "network": "tcp" },
                    "chains": ["direct"]
                },
                {
                    "id": "c3",
                    "metadata": { "destinationIP": "1.0.0.1", "destinationPort": "53", "network": "udp" },
                    "chains": ["dns-out"]
                },
                {
                    "id": "c4",
                    "metadata": { "host": "example.net", "port": "80", "network": "tcp" },
                    "rule": "block"
                }
            ]
        }"#;

        let items = parse_singbox_connections(json, 42);
        assert_eq!(items.len(), 3);
        assert_eq!(items[0].conn_id, "c1");
        assert_eq!(items[0].event.host, "youtube.com");
        assert_eq!(items[0].event.port, 443);
        assert_eq!(items[0].event.outbound, "PROXY");
        assert_eq!(items[1].event.host, "1.0.0.1");
        assert_eq!(items[1].event.network, "UDP");
        assert_eq!(items[1].event.outbound, "DNS");
        assert_eq!(items[2].event.host, "example.net");
        assert_eq!(items[2].event.port, 80);
        assert_eq!(items[2].event.outbound, "BLOCK");
        assert!(items.iter().all(|i| i.event.timestamp == 42));
    }

    #[test]
    fn clash_connections_bad_input() {
        assert!(parse_singbox_connections("", 0).is_empty());
        assert!(parse_singbox_connections("not json", 0).is_empty());
        assert!(parse_singbox_connections(r#"{"connections": []}"#, 0).is_empty());
        assert!(parse_singbox_connections(r#"{"foo": 1}"#, 0).is_empty());
    }
}
