//! Vela / Happ routing profile parsing and encoding.
//!
//! Supports `vela://routing/add/<payload>`, `happ://routing/add/<payload>`,
//! `vela://routing/import?...`, raw JSON and plain Base64-encoded JSON.

use std::collections::HashSet;

use base64::Engine;
use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::flags::{decode_base64_flexible, url_decode_java};
use crate::model::RoutingRuleDto;

const DEFAULT_REMOTE_NAME: &str = "Удалённый профиль";
const DEFAULT_LOCAL_NAME: &str = "Профиль маршрутизации";

const MATCH_DOMAIN_SUFFIX: &str = "DOMAIN_SUFFIX";
const MATCH_DOMAIN_KEYWORD: &str = "DOMAIN_KEYWORD";
const MATCH_IP_CIDR: &str = "IP_CIDR";

const ACTION_DIRECT: &str = "DIRECT";
const ACTION_PROXY: &str = "PROXY";
const ACTION_BLOCK: &str = "BLOCK";

/// Parsed routing profile (flat domain / ip lists + flat rule list).
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase", default)]
pub struct ParsedRoutingProfileDto {
    pub name: String,
    pub rules: Vec<RoutingRuleDto>,
    pub direct_count: usize,
    pub proxy_count: usize,
    pub block_count: usize,
    pub remote_url: Option<String>,
}

// ---------------------------------------------------------------------------
// Small tolerant helpers
// ---------------------------------------------------------------------------

fn value_to_string(value: &Value) -> String {
    match value {
        Value::String(s) => s.trim().to_string(),
        Value::Number(n) => n.to_string(),
        Value::Bool(b) => b.to_string(),
        _ => String::new(),
    }
}

/// Splits a raw string on commas / newlines (Happ profiles often arrive as one
/// big multi-line blob).
fn push_split(raw: &str, out: &mut Vec<String>) {
    for part in raw.split([',', '\n', '\r']) {
        let trimmed = part.trim().trim_start_matches('.').trim();
        if !trimmed.is_empty() {
            out.push(trimmed.to_string());
        }
    }
}

/// Recursively collects every string-ish leaf: flat arrays, nested Happ objects
/// (`{"domains": [...], "ips": [...]}`), numbers, nulls are ignored.
fn collect_strings(value: &Value, out: &mut Vec<String>) {
    match value {
        Value::String(s) => push_split(s, out),
        Value::Array(items) => {
            for item in items {
                collect_strings(item, out);
            }
        }
        Value::Object(map) => {
            for v in map.values() {
                collect_strings(v, out);
            }
        }
        Value::Number(n) => out.push(n.to_string()),
        Value::Bool(b) => out.push(b.to_string()),
        _ => {}
    }
}

fn pick_value<'a>(obj: &'a serde_json::Map<String, Value>, keys: &[&str]) -> Option<&'a Value> {
    for key in keys {
        if let Some(v) = obj.get(*key) {
            if !v.is_null() {
                return Some(v);
            }
        }
    }
    for (key, v) in obj {
        for want in keys {
            if v.is_null() {
                continue;
            }
            if key.eq_ignore_ascii_case(want) {
                return Some(v);
            }
        }
    }
    None
}

fn pick_str(obj: &serde_json::Map<String, Value>, keys: &[&str]) -> Option<String> {
    pick_value(obj, keys)
        .map(value_to_string)
        .filter(|s| !s.is_empty())
}

// ---------------------------------------------------------------------------
// Pattern classification
// ---------------------------------------------------------------------------

fn is_cidr(raw: &str) -> bool {
    let mut parts = raw.splitn(2, '/');
    let addr = parts.next().unwrap_or("").trim();
    let prefix = match parts.next() {
        Some(p) => p.trim(),
        None => return false,
    };
    let Ok(ip) = addr.parse::<std::net::IpAddr>() else {
        return false;
    };
    let Ok(bits) = prefix.parse::<u32>() else {
        return false;
    };
    match ip {
        std::net::IpAddr::V4(_) => bits <= 32,
        std::net::IpAddr::V6(_) => bits <= 128,
    }
}

fn is_ip(raw: &str) -> bool {
    raw.parse::<std::net::IpAddr>().is_ok()
}

fn starts_with_ignore(raw: &str, prefix: &str) -> bool {
    raw.get(..prefix.len())
        .is_some_and(|s| s.eq_ignore_ascii_case(prefix))
}

/// Classifies a raw routing entry into `(pattern, match_type)`.
/// Returns `None` for empty entries.
pub fn classify_pattern(raw: &str) -> Option<(String, String)> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }

    if starts_with_ignore(trimmed, "geosite:") {
        return Some((trimmed.to_string(), MATCH_DOMAIN_SUFFIX.to_string()));
    }
    if starts_with_ignore(trimmed, "geoip:") {
        return Some((trimmed.to_string(), MATCH_IP_CIDR.to_string()));
    }
    if starts_with_ignore(trimmed, "keyword:") || starts_with_ignore(trimmed, "domain-keyword:") {
        let inner = trimmed.split_once(':').map(|x| x.1).unwrap_or("").trim();
        if inner.is_empty() {
            return None;
        }
        return Some((inner.to_string(), MATCH_DOMAIN_KEYWORD.to_string()));
    }
    if starts_with_ignore(trimmed, "ip_cidr:") {
        let inner = trimmed.split_once(':').map(|x| x.1).unwrap_or("").trim();
        if inner.is_empty() {
            return None;
        }
        return Some((inner.to_string(), MATCH_IP_CIDR.to_string()));
    }
    if starts_with_ignore(trimmed, "domain_suffix:") || starts_with_ignore(trimmed, "domain:") {
        let inner = trimmed
            .split_once(':')
            .map(|x| x.1)
            .unwrap_or("")
            .trim()
            .trim_start_matches('.');
        if inner.is_empty() {
            return None;
        }
        return Some((inner.to_string(), MATCH_DOMAIN_SUFFIX.to_string()));
    }

    if is_ip(trimmed) || is_cidr(trimmed) {
        return Some((trimmed.to_string(), MATCH_IP_CIDR.to_string()));
    }

    let cleaned = trimmed.trim_start_matches('.').trim();
    if cleaned.is_empty() {
        return None;
    }
    Some((cleaned.to_string(), MATCH_DOMAIN_SUFFIX.to_string()))
}

fn normalize_action(raw: &str) -> String {
    let upper = raw.trim().to_ascii_uppercase();
    match upper.as_str() {
        "PROXY" => ACTION_PROXY.to_string(),
        "BLOCK" | "REJECT" => ACTION_BLOCK.to_string(),
        _ => ACTION_DIRECT.to_string(),
    }
}

fn normalize_match_type(raw: &str) -> String {
    let upper = raw.trim().to_ascii_uppercase();
    match upper.as_str() {
        "DOMAIN_KEYWORD" | "KEYWORD" => MATCH_DOMAIN_KEYWORD.to_string(),
        "IP_CIDR" | "IP" | "GEOIP" => MATCH_IP_CIDR.to_string(),
        _ => MATCH_DOMAIN_SUFFIX.to_string(),
    }
}

fn extract_rules(root: &Value) -> Vec<RoutingRuleDto> {
    let mut out: Vec<RoutingRuleDto> = Vec::new();
    let Some(arr) = root.get("rules").and_then(|v| v.as_array()) else {
        return out;
    };
    for item in arr {
        match item {
            Value::Object(map) => {
                let pattern = map
                    .get("pattern")
                    .or_else(|| map.get("rule"))
                    .or_else(|| map.get("value"))
                    .map(value_to_string)
                    .unwrap_or_default();
                let pattern = pattern.trim().to_string();
                if pattern.is_empty() {
                    continue;
                }
                let match_type = map
                    .get("matchType")
                    .or_else(|| map.get("match_type"))
                    .or_else(|| map.get("type"))
                    .map(value_to_string)
                    .unwrap_or_default();
                let action = map
                    .get("action")
                    .or_else(|| map.get("behavior"))
                    .map(value_to_string)
                    .unwrap_or_default();
                let enabled = map.get("enabled").and_then(|v| v.as_bool()).unwrap_or(true);
                let id = map.get("id").and_then(|v| v.as_i64()).unwrap_or(0);
                out.push(RoutingRuleDto {
                    id,
                    pattern,
                    match_type: normalize_match_type(&match_type),
                    action: normalize_action(&action),
                    enabled,
                });
            }
            other => {
                // Flat list of strings inside `rules`.
                let mut buf: Vec<String> = Vec::new();
                collect_strings(other, &mut buf);
                for raw in buf {
                    if let Some((pattern, match_type)) = classify_pattern(&raw) {
                        out.push(RoutingRuleDto {
                            id: 0,
                            pattern,
                            match_type,
                            action: ACTION_DIRECT.to_string(),
                            enabled: true,
                        });
                    }
                }
            }
        }
    }
    out
}

fn push_rule(
    out: &mut Vec<RoutingRuleDto>,
    seen: &mut HashSet<(String, String)>,
    pattern: String,
    match_type: String,
    action: String,
    enabled: bool,
) {
    let key = (pattern.to_ascii_lowercase(), match_type.clone());
    if !seen.insert(key) {
        return;
    }
    out.push(RoutingRuleDto {
        id: 0,
        pattern,
        match_type,
        action,
        enabled,
    });
}

fn build_profile(
    root: &Value,
    fallback_name: Option<String>,
) -> Result<ParsedRoutingProfileDto, String> {
    let obj = root
        .as_object()
        .ok_or_else(|| "Routing profile JSON must be an object".to_string())?;

    let mut name = pick_str(
        obj,
        &["name", "title", "Name", "profileName", "profile_name"],
    )
    .map(|s| s.trim().to_string())
    .unwrap_or_default();
    if name.is_empty() {
        name = fallback_name
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| DEFAULT_LOCAL_NAME.to_string());
    }

    let mut rules: Vec<RoutingRuleDto> = Vec::new();
    let mut seen: HashSet<(String, String)> = HashSet::new();

    for rule in extract_rules(root) {
        if rule.pattern.trim().is_empty() {
            continue;
        }
        push_rule(
            &mut rules,
            &mut seen,
            rule.pattern.trim().to_string(),
            rule.match_type,
            rule.action,
            rule.enabled,
        );
    }

    let groups: [(&str, &[&str], &[&str]); 3] = [
        (
            ACTION_DIRECT,
            &[
                "direct",
                "directDomains",
                "directList",
                "Direct",
                "direct_domains",
            ],
            &["direct_ips", "directIps", "DirectIps", "direct_ip"],
        ),
        (
            ACTION_PROXY,
            &[
                "proxy",
                "proxyDomains",
                "proxyList",
                "Proxy",
                "proxy_domains",
            ],
            &["proxy_ips", "proxyIps", "ProxyIps", "proxy_ip"],
        ),
        (
            ACTION_BLOCK,
            &[
                "block",
                "blockDomains",
                "blockList",
                "Block",
                "reject",
                "block_domains",
            ],
            &["block_ips", "blockIps", "BlockIps", "block_ip"],
        ),
    ];

    for (action, domain_keys, ip_keys) in groups {
        let mut items: Vec<String> = Vec::new();
        if let Some(v) = pick_value(obj, domain_keys) {
            collect_strings(v, &mut items);
        }
        if let Some(v) = pick_value(obj, ip_keys) {
            collect_strings(v, &mut items);
        }

        for raw in items {
            if let Some((pattern, match_type)) = classify_pattern(&raw) {
                push_rule(
                    &mut rules,
                    &mut seen,
                    pattern,
                    match_type,
                    action.to_string(),
                    true,
                );
            }
        }
    }

    let mut direct_count = 0usize;
    let mut proxy_count = 0usize;
    let mut block_count = 0usize;
    for rule in &rules {
        match rule.action.to_ascii_uppercase().as_str() {
            "PROXY" => proxy_count += 1,
            "BLOCK" => block_count += 1,
            _ => direct_count += 1,
        }
    }

    Ok(ParsedRoutingProfileDto {
        name,
        rules,
        direct_count,
        proxy_count,
        block_count,
        remote_url: None,
    })
}

// ---------------------------------------------------------------------------
// Public API
// ---------------------------------------------------------------------------

/// Parses a routing profile from a `vela://` / `happ://` URI, raw JSON or
/// Base64-encoded JSON.
pub fn parse_routing_profile(input: &str) -> Result<ParsedRoutingProfileDto, String> {
    let trimmed = input.trim();
    if trimmed.is_empty() {
        return Err("Routing profile payload is empty".to_string());
    }

    let mut fallback_name: Option<String> = None;
    let mut payload: String = trimmed.to_string();

    if let Some((scheme, rest)) = trimmed.split_once("://") {
        if scheme.eq_ignore_ascii_case("vela") || scheme.eq_ignore_ascii_case("happ") {
            let lower = rest.to_ascii_lowercase();
            if let Some(idx) = lower.find("routing/add/") {
                let raw = &rest[idx + "routing/add/".len()..];
                match raw.split_once('#') {
                    Some((p, f)) => {
                        payload = p.trim().to_string();
                        if !f.trim().is_empty() {
                            fallback_name = Some(url_decode_java(f.trim()));
                        }
                    }
                    None => payload = raw.trim().to_string(),
                }
            } else if lower.starts_with("routing/import") {
                let query = rest.split_once('?').map(|x| x.1).unwrap_or("");
                for pair in query.split('&') {
                    let mut it = pair.splitn(2, '=');
                    let key = it.next().unwrap_or("").trim().to_ascii_lowercase();
                    let value = it.next().unwrap_or("").trim();
                    if (key == "url" || key == "data") && !value.is_empty() {
                        payload = url_decode_java(value).trim().to_string();
                        break;
                    }
                }
                if let Some(f) = trimmed.split_once('#').map(|x| x.1) {
                    if !f.trim().is_empty() {
                        fallback_name = Some(url_decode_java(f.trim()));
                    }
                }
            }
        }
    }

    if payload.is_empty() {
        return Err("Routing profile payload is empty".to_string());
    }

    let lower = payload.to_ascii_lowercase();
    if lower.starts_with("http://") || lower.starts_with("https://") {
        return Ok(ParsedRoutingProfileDto {
            name: fallback_name
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| DEFAULT_REMOTE_NAME.to_string()),
            remote_url: Some(payload),
            ..Default::default()
        });
    }

    let mut text = payload.clone();
    if text.contains('%') {
        text = url_decode_java(&text);
    }
    text = text.trim().to_string();

    let lower = text.to_ascii_lowercase();
    if lower.starts_with("http://") || lower.starts_with("https://") {
        return Ok(ParsedRoutingProfileDto {
            name: fallback_name
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| DEFAULT_REMOTE_NAME.to_string()),
            remote_url: Some(text),
            ..Default::default()
        });
    }

    let json_text = if text.starts_with('{') || text.starts_with('[') {
        text.clone()
    } else {
        decode_base64_flexible(&text)
            .and_then(|bytes| String::from_utf8(bytes).ok())
            .ok_or_else(|| "Routing profile payload is not JSON nor valid Base64".to_string())?
    };

    let root: Value = serde_json::from_str(&json_text)
        .map_err(|e| format!("Invalid routing profile JSON: {e}"))?;

    match root {
        Value::Object(_) => build_profile(&root, fallback_name),
        Value::Array(items) => {
            // Treat a bare array as a flat direct-rule list.
            let mut wrapper = serde_json::Map::new();
            wrapper.insert("direct".to_string(), Value::Array(items));
            build_profile(&Value::Object(wrapper), fallback_name)
        }
        _ => Err("Routing profile JSON must be an object".to_string()),
    }
}

/// Encodes routing rules into `{scheme}://routing/add/<base64>`.
pub fn encode_routing_profile(
    name: &str,
    rules: &[RoutingRuleDto],
    scheme: &str,
) -> Result<String, String> {
    let scheme = if scheme.eq_ignore_ascii_case("happ") {
        "happ"
    } else {
        "vela"
    };

    let clean_name = name.trim().to_string();

    let enabled_only: Vec<&RoutingRuleDto> = rules.iter().filter(|r| r.enabled).collect();
    let selected: Vec<&RoutingRuleDto> = if enabled_only.is_empty() {
        rules.iter().collect()
    } else {
        enabled_only
    };

    let mut direct: Vec<String> = Vec::new();
    let mut proxy: Vec<String> = Vec::new();
    let mut block: Vec<String> = Vec::new();
    let mut seen: HashSet<(String, String)> = HashSet::new();

    for rule in selected {
        let pattern = rule.pattern.trim();
        if pattern.is_empty() {
            continue;
        }
        let match_type = normalize_match_type(&rule.match_type);
        let encoded_pattern = if match_type == MATCH_DOMAIN_KEYWORD
            && !starts_with_ignore(pattern, "keyword:")
            && !starts_with_ignore(pattern, "domain-keyword:")
        {
            format!("keyword:{pattern}")
        } else {
            pattern.to_string()
        };

        let key = (encoded_pattern.to_ascii_lowercase(), match_type.clone());
        if !seen.insert(key) {
            continue;
        }

        match normalize_action(&rule.action).as_str() {
            "PROXY" => proxy.push(encoded_pattern),
            "BLOCK" => block.push(encoded_pattern),
            _ => direct.push(encoded_pattern),
        }
    }

    let payload_json = serde_json::json!({
        "name": if clean_name.is_empty() { DEFAULT_LOCAL_NAME.to_string() } else { clean_name },
        "direct": direct,
        "proxy": proxy,
        "block": block,
    });
    let json_str = serde_json::to_string(&payload_json).map_err(|e| e.to_string())?;
    let b64 = base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(json_str.as_bytes());
    Ok(format!("{scheme}://routing/add/{b64}"))
}
