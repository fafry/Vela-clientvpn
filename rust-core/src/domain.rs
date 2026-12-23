//! Host / domain helpers ported from `DomainUtils.kt`.

use regex::Regex;
use std::sync::OnceLock;

fn ipv4_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"^((25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)$")
            .expect("valid ipv4 regex")
    })
}

fn bracket_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^\[([^\]]+)\](?::\d+)?$").expect("valid bracket regex"))
}

const COMPOUND_SUFFIXES: &[&str] = &[
    "co.uk", "org.uk", "ac.uk", "gov.uk",
    "com.ru", "org.ru", "net.ru", "msk.ru", "spb.ru", "pp.ru",
    "com.au", "net.au", "org.au",
    "co.jp", "ne.jp",
    "co.kr",
    "com.br",
    "com.tr",
    "com.ua", "org.ua",
    "co.il",
    "com.cn", "net.cn", "org.cn",
    "com.tw",
    "com.sg",
    "com.hk",
];

/// True for IPv4 literals and anything containing `:` (IPv6).
pub fn is_ip_address(host: &str) -> bool {
    let h = host.trim();
    if h.is_empty() {
        return false;
    }
    ipv4_re().is_match(h) || h.contains(':')
}

/// Extracts the root domain, stripping ports and IPv6 brackets while preserving IPv4/IPv6.
pub fn extract_root_domain(raw_host: &str) -> String {
    let mut cleaned = raw_host.trim().to_lowercase();

    match bracket_re().captures(&cleaned) {
        Some(cap) => cleaned = cap[1].to_string(),
        None => {
            if let Some(colon_idx) = cleaned.rfind(':') {
                if colon_idx > 0 {
                    let tail = &cleaned[colon_idx + 1..];
                    let head = &cleaned[..colon_idx];
                    let looks_like_port = !tail.is_empty() && tail.chars().all(|c| c.is_ascii_digit());
                    let looks_like_ipv6 = head.chars().filter(|c| *c == ':').count() >= 1;
                    if looks_like_port && !looks_like_ipv6 {
                        cleaned = head.to_string();
                    }
                }
            }
        }
    }

    if cleaned.is_empty() || is_ip_address(&cleaned) {
        return cleaned;
    }

    let labels: Vec<&str> = cleaned.split('.').filter(|l| !l.is_empty()).collect();
    if labels.len() <= 2 {
        return labels.join(".");
    }

    let last_two = labels[labels.len() - 2..].join(".");
    if COMPOUND_SUFFIXES.contains(&last_two.as_str()) {
        labels[labels.len() - 3..].join(".")
    } else {
        last_two
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn detects_ip_addresses() {
        assert!(is_ip_address("1.1.1.1"));
        assert!(is_ip_address("255.255.255.255"));
        assert!(is_ip_address("2001:db8::1"));
        assert!(!is_ip_address("api.sberbank.ru"));
        assert!(!is_ip_address("999.1.1.1"));
    }

    #[test]
    fn extracts_root_domains_and_preserves_ips() {
        assert_eq!(extract_root_domain("api.sberbank.ru"), "sberbank.ru");
        assert_eq!(extract_root_domain("sub.test.co.uk"), "test.co.uk");
        assert_eq!(extract_root_domain("mail.company.com.ru"), "company.com.ru");
        assert_eq!(extract_root_domain("1.1.1.1"), "1.1.1.1");
        assert_eq!(extract_root_domain("[2001:db8::1]:443"), "2001:db8::1");
        assert_eq!(extract_root_domain("cdn.example.com:8443"), "example.com");
    }
}
