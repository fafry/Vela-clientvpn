use crate::models::{now_ms, LogEntry, ServiceStatus, VpnSnapshot, VpnState};
use regex::Regex;
use serde::{Deserialize, Serialize};
use std::sync::OnceLock;
use std::time::{Duration, Instant};

pub const REDACTED: &str = "<REDACTED>";

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum DiagCheckStatus {
    Ok,
    Warning,
    Error,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct DiagCheck {
    pub id: String,
    pub title: String,
    pub status: DiagCheckStatus,
    pub summary: String,
    pub detail: String,
    pub latency_ms: Option<u64>,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct DiagnosticsSnapshot {
    pub ran_at_ms: i64,
    pub overall_status: DiagCheckStatus,
    pub summary_lines: Vec<(String, String)>,
    pub checks: Vec<DiagCheck>,
    pub sanitized_report: String,
}

/// Mirrors Android `DiagnosticReportSanitizer.sanitize()`.
pub fn sanitize_report_text(raw: &str) -> String {
    if raw.is_empty() {
        return String::new();
    }
    static URI_RE: OnceLock<Regex> = OnceLock::new();
    static AUTH_RE: OnceLock<Regex> = OnceLock::new();
    static UUID_RE: OnceLock<Regex> = OnceLock::new();
    static JSON_SEC_RE: OnceLock<Regex> = OnceLock::new();
    static KV_SEC_RE: OnceLock<Regex> = OnceLock::new();
    static HTTP_RE: OnceLock<Regex> = OnceLock::new();

    const SENSITIVE_KEYS: &str = "password|passwd|secret|secretKey|secret_key|token|access_token|refresh_token|auth|pbk|sid|spx|shortId|short_id|privateKey|private_key|presharedkey|presharedKey|preshared_key|pre_shared_key|peer_public_key|publickey|public_key|encryption_key|encryptionKey|api_key|apiKey|key|hwid|passphrase|obfs-password|cookie|set-cookie";

    let uri_re = URI_RE.get_or_init(|| {
        Regex::new(r"\b(?i)((?:vless|vmess|trojan|ss|ssr|socks|socks4|socks5|hy2|hysteria2|wg|wireguard|amneziawg|awg|vela|happ)://)[^\s\x22'<>)\],;]+")
            .expect("uri regex")
    });
    let auth_re = AUTH_RE.get_or_init(|| {
        Regex::new(
            r"(?i)(\b(?:Proxy-)?Authorization\s*:\s*)(?:Bearer\s+|Basic\s+|Digest\s+)?[^\r\n,;]+",
        )
        .expect("auth regex")
    });
    let uuid_re = UUID_RE.get_or_init(|| {
        Regex::new(
            r"\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b",
        )
        .expect("uuid regex")
    });
    let json_sec_re = JSON_SEC_RE.get_or_init(|| {
        Regex::new(&format!(
            r#"("(?i)(?:{SENSITIVE_KEYS})"\s*:\s*)"(?:\\.|[^"\\])*""#
        ))
        .expect("json secret regex")
    });
    let kv_sec_re = KV_SEC_RE.get_or_init(|| {
        Regex::new(&format!(
            r#"(?i)(\b(?:{SENSITIVE_KEYS})\s*[=:]\s*)([^\s&\x22',;}}\])]+)"#
        ))
        .expect("kv secret regex")
    });
    let http_re = HTTP_RE.get_or_init(|| {
        Regex::new(r"\b(?i)(https?://)(?:[^/@\s\x22'<>?#]+@)?([^/\s\x22'<>?#]+)(/[^\s\x22'<>)]*|\?[^\s\x22'<>)]*)?")
            .expect("http url regex")
    });

    let out = uri_re.replace_all(raw, format!("${{1}}{REDACTED}"));
    let out = crate::models::redact_secrets(&out);
    let out = auth_re.replace_all(&out, format!("${{1}}{REDACTED}"));
    let out = uuid_re.replace_all(&out, REDACTED);
    let out = json_sec_re.replace_all(&out, format!("${{1}}\"{REDACTED}\""));
    let out = kv_sec_re.replace_all(&out, |caps: &regex::Captures<'_>| {
        let val = &caps[2];
        if val == REDACTED || val == format!("\"{REDACTED}\"") {
            caps[0].to_string()
        } else {
            format!("{}{REDACTED}", &caps[1])
        }
    });

    let final_out = http_re.replace_all(&out, |caps: &regex::Captures<'_>| {
        let scheme = &caps[1];
        let host = &caps[2];
        let path_and_query = &caps[3];
        let has_q = path_and_query.contains('?') || path_and_query.contains('#');
        let is_safe = !has_q
            && matches!(
                (host.to_lowercase().as_str(), path_and_query),
                ("api.ipify.org", "/")
                    | ("api6.ipify.org", "/")
                    | ("cp.cloudflare.com", "/generate_204")
                    | ("www.gstatic.com", "/generate_204")
                    | ("1.1.1.1", "/cdn-cgi/trace")
            );
        if is_safe {
            caps[0].to_string()
        } else if path_and_query.starts_with('?') {
            format!("{scheme}{host}/?{REDACTED}")
        } else {
            format!("{scheme}{host}/{REDACTED}")
        }
    });

    final_out.into_owned()
}

pub fn build_sanitized_diagnostic_report(
    snapshot: &DiagnosticsSnapshot,
    logs: &[LogEntry],
    max_log_lines: usize,
) -> String {
    let mut sb = String::new();
    sb.push_str("=== Vela Desktop Network Diagnostics Report ===\n");
    sb.push_str(&format!("Timestamp (ms): {}\n\n", snapshot.ran_at_ms));
    sb.push_str("[Summary]\n");
    for (k, v) in &snapshot.summary_lines {
        sb.push_str(&format!("{k}: {v}\n"));
    }
    sb.push_str("\n[Checks]\n");
    for c in &snapshot.checks {
        let rtt = c
            .latency_ms
            .map(|ms| format!(" ({ms} ms)"))
            .unwrap_or_default();
        sb.push_str(&format!(
            "- [{:?}] {}: {}{}\n",
            c.status, c.title, c.summary, rtt
        ));
        if !c.detail.is_empty() {
            sb.push_str(&format!("  {}\n", c.detail));
        }
    }
    sb.push_str(&format!("\n[Recent Logs (last {max_log_lines})]\n"));
    let start = logs.len().saturating_sub(max_log_lines);
    if start >= logs.len() {
        sb.push_str("(no logs)\n");
    } else {
        for entry in &logs[start..] {
            sb.push_str(&format!(
                "[{}] [{}] [{}] {}\n",
                entry.ts,
                entry.level.to_uppercase(),
                entry.source,
                entry.message
            ));
        }
    }
    sanitize_report_text(&sb)
}

async fn fetch_short(client: &reqwest::Client, url: &str) -> Result<(u16, String, u64), String> {
    let start = Instant::now();
    let resp = client
        .get(url)
        .timeout(Duration::from_secs(5))
        .send()
        .await
        .map_err(|e| e.to_string())?;
    let status = resp.status().as_u16();
    let body = resp.text().await.unwrap_or_default();
    let ms = start.elapsed().as_millis().max(1) as u64;
    Ok((status, body, ms))
}

pub async fn run_network_diagnostics(
    vpn: &VpnSnapshot,
    service: &ServiceStatus,
    routing_profile_name: &str,
    logs: &[LogEntry],
) -> DiagnosticsSnapshot {
    let client = reqwest::Client::builder()
        .timeout(Duration::from_secs(5))
        .build()
        .unwrap_or_default();

    let mode_label = vpn
        .active_mode_label
        .clone()
        .unwrap_or_else(|| "Не подключено".to_string());
    let summary_lines = vec![
        ("Статус VPN".to_string(), format!("{:?}", vpn.state)),
        ("Активный режим".to_string(), mode_label),
        ("Служба TUN".to_string(), service.message.clone()),
        (
            "Kill Switch".to_string(),
            if vpn.kill_switch_applied {
                "Активен".to_string()
            } else {
                "Выключен".to_string()
            },
        ),
        (
            "Профиль маршрутизации".to_string(),
            routing_profile_name.to_string(),
        ),
        (
            "Версия".to_string(),
            format!("Vela Desktop v{}", env!("CARGO_PKG_VERSION")),
        ),
        (
            "ОС".to_string(),
            format!("{} ({})", std::env::consts::OS, std::env::consts::ARCH),
        ),
    ];

    let mut checks = Vec::new();

    // 1. External IPv4 (ipify -> Cloudflare trace fallback)
    let ipv4_check = match fetch_short(&client, "https://api.ipify.org/").await {
        Ok((200, body, ms)) if !body.trim().is_empty() => DiagCheck {
            id: "ipv4".into(),
            title: "Внешний IPv4".into(),
            status: DiagCheckStatus::Ok,
            summary: body.trim().to_string(),
            detail: "Источник: api.ipify.org".into(),
            latency_ms: Some(ms),
        },
        _ => match fetch_short(&client, "https://1.1.1.1/cdn-cgi/trace").await {
            Ok((200, body, ms)) => {
                let ip = body
                    .lines()
                    .find_map(|l| l.strip_prefix("ip="))
                    .unwrap_or("—")
                    .to_string();
                DiagCheck {
                    id: "ipv4".into(),
                    title: "Внешний IPv4".into(),
                    status: DiagCheckStatus::Ok,
                    summary: ip,
                    detail: "Источник: 1.1.1.1/cdn-cgi/trace".into(),
                    latency_ms: Some(ms),
                }
            }
            Ok((code, _, _)) => DiagCheck {
                id: "ipv4".into(),
                title: "Внешний IPv4".into(),
                status: DiagCheckStatus::Error,
                summary: format!("HTTP {code}"),
                detail: "Источник: 1.1.1.1/cdn-cgi/trace".into(),
                latency_ms: None,
            },
            Err(e) => DiagCheck {
                id: "ipv4".into(),
                title: "Внешний IPv4".into(),
                status: DiagCheckStatus::Error,
                summary: "Недоступен".into(),
                detail: sanitize_report_text(&e),
                latency_ms: None,
            },
        },
    };
    checks.push(ipv4_check);

    // 2. External IPv6 (optional)
    let ipv6_check = match fetch_short(&client, "https://api6.ipify.org/").await {
        Ok((200, body, ms)) if body.contains(':') => DiagCheck {
            id: "ipv6".into(),
            title: "Внешний IPv6".into(),
            status: DiagCheckStatus::Ok,
            summary: body.trim().to_string(),
            detail: "Источник: api6.ipify.org".into(),
            latency_ms: Some(ms),
        },
        _ => DiagCheck {
            id: "ipv6".into(),
            title: "Внешний IPv6".into(),
            status: DiagCheckStatus::Warning,
            summary: "Отсутствует или заблокирован".into(),
            detail: "Для IPv4-only туннелей это ожидаемое поведение".into(),
            latency_ms: None,
        },
    };
    checks.push(ipv6_check);

    // 3. HTTP 204 connectivity
    let http204_check = match fetch_short(&client, "https://cp.cloudflare.com/generate_204").await {
        Ok((204, _, ms)) => DiagCheck {
            id: "http204".into(),
            title: "Связность HTTP 204".into(),
            status: DiagCheckStatus::Ok,
            summary: "Доступно".into(),
            detail: "https://cp.cloudflare.com/generate_204".into(),
            latency_ms: Some(ms),
        },
        _ => match fetch_short(&client, "https://www.gstatic.com/generate_204").await {
            Ok((204, _, ms)) => DiagCheck {
                id: "http204".into(),
                title: "Связность HTTP 204".into(),
                status: DiagCheckStatus::Ok,
                summary: "Доступно (резерв)".into(),
                detail: "https://www.gstatic.com/generate_204".into(),
                latency_ms: Some(ms),
            },
            Ok((code, _, _)) => DiagCheck {
                id: "http204".into(),
                title: "Связность HTTP 204".into(),
                status: DiagCheckStatus::Error,
                summary: format!("Неожиданный HTTP {code}"),
                detail: "https://www.gstatic.com/generate_204".into(),
                latency_ms: None,
            },
            Err(e) => DiagCheck {
                id: "http204".into(),
                title: "Связность HTTP 204".into(),
                status: DiagCheckStatus::Error,
                summary: "Нет ответа".into(),
                detail: sanitize_report_text(&e),
                latency_ms: None,
            },
        },
    };
    checks.push(http204_check);

    // 4. DNS resolving cloudflare.com
    let dns_start = Instant::now();
    let dns_res = tokio::time::timeout(
        Duration::from_secs(5),
        tokio::net::lookup_host("cloudflare.com:443"),
    )
    .await;
    let dns_ms = dns_start.elapsed().as_millis().max(1) as u64;
    let dns_check = match dns_res {
        Ok(Ok(addrs)) => {
            let count = addrs.count();
            DiagCheck {
                id: "dns".into(),
                title: "DNS (cloudflare.com)".into(),
                status: if count > 0 {
                    DiagCheckStatus::Ok
                } else {
                    DiagCheckStatus::Error
                },
                summary: format!("Разрешено адресов: {count}"),
                detail: String::new(),
                latency_ms: Some(dns_ms),
            }
        }
        _ => DiagCheck {
            id: "dns".into(),
            title: "DNS (cloudflare.com)".into(),
            status: DiagCheckStatus::Error,
            summary: "Ошибка DNS".into(),
            detail: "Таймаут или сбой системного резолвера".into(),
            latency_ms: Some(dns_ms),
        },
    };
    checks.push(dns_check);

    let overall_status = if checks.iter().any(|c| c.status == DiagCheckStatus::Error) {
        DiagCheckStatus::Error
    } else if checks.iter().any(|c| c.status == DiagCheckStatus::Warning)
        || vpn.state != VpnState::Connected
    {
        DiagCheckStatus::Warning
    } else {
        DiagCheckStatus::Ok
    };

    let mut snap = DiagnosticsSnapshot {
        ran_at_ms: now_ms(),
        overall_status,
        summary_lines,
        checks,
        sanitized_report: String::new(),
    };
    snap.sanitized_report = build_sanitized_diagnostic_report(&snap, logs, 80);
    snap
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sanitizer_redacts_all_secret_classes() {
        let raw = concat!(
            "vless://11111111-2222-3333-4444-555555555555@example.com:443?pbk=PUBKEY&sid=AA#NL ",
            "wg://priv@host:51820 ",
            "vela://routing?data=H4sIAAAAA ",
            "happ://crypt/secret ",
            "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9 ",
            "{\"privateKey\":\"PRIV123\",\"presharedKey\":\"PSK456\",\"secretKey\":\"SEC789\"} ",
            "spx=/secretpath password=my-pass token=tok123 ",
            "https://sub.example.com/api/v1/abc?token=xyz ",
            "https://cp.cloudflare.com/generate_204 ",
            "https://api.ipify.org/"
        );
        let out = sanitize_report_text(raw);
        for leak in [
            "11111111-2222",
            "PUBKEY",
            "H4sIAAAAA",
            "crypt/secret",
            "eyJhbGciOiJIUzI1NiJ9",
            "PRIV123",
            "PSK456",
            "SEC789",
            "secretpath",
            "my-pass",
            "tok123",
            "api/v1/abc",
            "xyz",
        ] {
            assert!(!out.contains(leak), "secret leaked: {leak}\nin: {out}");
        }
        assert!(out.contains("https://cp.cloudflare.com/generate_204"));
        assert!(out.contains("https://api.ipify.org/"));
    }
}
