use regex::Regex;
use serde::{Deserialize, Serialize};
use std::sync::OnceLock;
use std::time::{SystemTime, UNIX_EPOCH};
use vela_core::model::{ProxyOutboundSpec, ProxyProtocol};

pub fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

/// Strips UUIDs, proxy URIs, passwords, keys, bearer tokens and query strings
/// so credentials are never written to logs or exported diagnostics.
pub fn redact_secrets(input: &str) -> String {
    if input.is_empty() {
        return String::new();
    }
    static URI_RE: OnceLock<Regex> = OnceLock::new();
    static UUID_RE: OnceLock<Regex> = OnceLock::new();
    static BEARER_RE: OnceLock<Regex> = OnceLock::new();
    static KV_RE: OnceLock<Regex> = OnceLock::new();
    static QUERY_RE: OnceLock<Regex> = OnceLock::new();

    let uri_re = URI_RE.get_or_init(|| {
        Regex::new(r"(?i)\b(?:vless|vmess|trojan|hysteria2|hy2|ss|ssr|wg|awg|wireguard)://\S+")
            .expect("valid uri regex")
    });
    let uuid_re = UUID_RE.get_or_init(|| {
        Regex::new(r"(?i)\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b")
            .expect("valid uuid regex")
    });
    let bearer_re = BEARER_RE.get_or_init(|| {
        Regex::new(r"(?i)(bearer\s+)[A-Za-z0-9._\-+/=]+").expect("valid bearer regex")
    });
    let kv_re = KV_RE.get_or_init(|| {
        Regex::new(r#"(?i)(password|passwd|secret|private[_-]?key|preshared[_-]?key|token|auth|uuid|pbk|sid|obfs-password)\s*([:=])\s*["']?([^\s"',;&}]+)["']?"#)
            .expect("valid kv regex")
    });
    let query_re = QUERY_RE.get_or_init(|| {
        Regex::new(r#"(?i)(https?://[^\s"'<>]+)\?([^\s"'<>]+)"#).expect("valid query regex")
    });

    let s = uri_re.replace_all(input, "[REDACTED_URI]");
    let s = uuid_re.replace_all(&s, "[REDACTED_UUID]");
    let s = bearer_re.replace_all(&s, "${1}[REDACTED]");
    let s = kv_re.replace_all(&s, "${1}${2}[REDACTED]");
    query_re.replace_all(&s, "${1}?[REDACTED]").into_owned()
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct DesktopSubscription {
    pub id: String,
    pub name: String,
    pub url: Option<String>,
    pub upload_bytes: i64,
    pub download_bytes: i64,
    pub total_bytes: i64,
    pub expire_epoch_sec: i64,
    pub updated_at_ms: i64,
    pub server_count: usize,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct DesktopServer {
    pub id: String,
    pub subscription_id: Option<String>,
    pub name: String,
    pub protocol: ProxyProtocol,
    pub display_protocol: String,
    pub host: String,
    pub port: i32,
    pub flag_emoji: String,
    pub country_code: String,
    pub is_favorite: bool,
    pub is_awg: bool,
    pub latency_ms: Option<i32>,
    pub last_ping_at_ms: Option<i64>,
    pub spec: ProxyOutboundSpec,
}

impl DesktopServer {
    pub fn from_spec(id: String, subscription_id: Option<String>, spec: ProxyOutboundSpec) -> Self {
        let is_awg = spec.protocol == ProxyProtocol::Wireguard
            && (spec.wg_jc.is_some()
                || spec.wg_jmin.is_some()
                || spec.wg_jmax.is_some()
                || spec.wg_s1.is_some()
                || spec.wg_s2.is_some()
                || spec.wg_h1.is_some()
                || spec.wg_h2.is_some()
                || spec.wg_h3.is_some()
                || spec.wg_h4.is_some()
                || spec
                    .display_protocol
                    .as_deref()
                    .map(|p| p.eq_ignore_ascii_case("awg") || p.to_lowercase().contains("amnezia"))
                    .unwrap_or(false));

        let display_protocol = spec.display_protocol.clone().unwrap_or_else(|| {
            if is_awg {
                "AWG".to_string()
            } else {
                match spec.protocol {
                    ProxyProtocol::Vless => "VLESS".to_string(),
                    ProxyProtocol::Hysteria2 => "HY2".to_string(),
                    ProxyProtocol::Trojan => "Trojan".to_string(),
                    ProxyProtocol::Vmess => "VMess".to_string(),
                    ProxyProtocol::Shadowsocks => "SS".to_string(),
                    ProxyProtocol::Wireguard => "WG".to_string(),
                    ProxyProtocol::RawSingbox => "sing-box".to_string(),
                    ProxyProtocol::RawXray => "Xray".to_string(),
                }
            }
        });

        let name = if spec.name.trim().is_empty() {
            format!("{}:{}", spec.host, spec.port)
        } else {
            spec.name.trim().to_string()
        };

        Self {
            id,
            subscription_id,
            name,
            protocol: spec.protocol,
            display_protocol,
            host: spec.host.clone(),
            port: spec.port,
            flag_emoji: spec.flag_emoji.clone(),
            country_code: spec.country_code.clone(),
            is_favorite: false,
            is_awg,
            latency_ms: None,
            last_ping_at_ms: None,
            spec,
        }
    }
}

/// Safe public view of a server sent to the frontend (strips credentials & raw URIs).
#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct DesktopServerView {
    pub id: String,
    pub subscription_id: Option<String>,
    pub name: String,
    pub protocol: String,
    pub display_protocol: String,
    pub host: String,
    pub port: i32,
    pub flag_emoji: String,
    pub country_code: String,
    pub is_favorite: bool,
    pub is_awg: bool,
    pub is_chain_capable: bool,
    pub network: String,
    pub tls_enabled: bool,
    pub sni: Option<String>,
    pub latency_ms: Option<i32>,
    pub last_ping_at_ms: Option<i64>,
}

impl From<&DesktopServer> for DesktopServerView {
    fn from(s: &DesktopServer) -> Self {
        let is_chain_capable = !matches!(s.protocol, ProxyProtocol::Wireguard);
        Self {
            id: s.id.clone(),
            subscription_id: s.subscription_id.clone(),
            name: s.name.clone(),
            protocol: s.protocol.as_xray_str().to_string(),
            display_protocol: s.display_protocol.clone(),
            host: s.host.clone(),
            port: s.port,
            flag_emoji: s.flag_emoji.clone(),
            country_code: s.country_code.clone(),
            is_favorite: s.is_favorite,
            is_awg: s.is_awg,
            is_chain_capable,
            network: s.spec.network.clone(),
            tls_enabled: s.spec.tls_enabled,
            sni: s.spec.sni.clone(),
            latency_ms: s.latency_ms,
            last_ping_at_ms: s.last_ping_at_ms,
        }
    }
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct DesktopSubscriptionView {
    pub id: String,
    pub name: String,
    pub has_url: bool,
    pub upload_bytes: i64,
    pub download_bytes: i64,
    pub total_bytes: i64,
    pub expire_epoch_sec: i64,
    pub updated_at_ms: i64,
    pub server_count: usize,
}

impl From<&DesktopSubscription> for DesktopSubscriptionView {
    fn from(sub: &DesktopSubscription) -> Self {
        Self {
            id: sub.id.clone(),
            name: sub.name.clone(),
            has_url: sub.url.as_deref().map(|u| !u.is_empty()).unwrap_or(false),
            upload_bytes: sub.upload_bytes,
            download_bytes: sub.download_bytes,
            total_bytes: sub.total_bytes,
            expire_epoch_sec: sub.expire_epoch_sec,
            updated_at_ms: sub.updated_at_ms,
            server_count: sub.server_count,
        }
    }
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase", default)]
pub struct DesktopSettings {
    pub show_technical_details: bool,
    pub auto_select: bool,
    pub proxy_port: u16,
    pub routing_preset: String,
    pub system_proxy_enabled: bool,
    pub ping_url: String,
    pub ping_timeout_ms: u32,
}

impl Default for DesktopSettings {
    fn default() -> Self {
        Self {
            show_technical_details: false,
            auto_select: true,
            proxy_port: 10808,
            routing_preset: "ALL_VPN".to_string(),
            system_proxy_enabled: true,
            ping_url: "https://www.gstatic.com/generate_204".to_string(),
            ping_timeout_ms: 4500,
        }
    }
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq, Default)]
#[serde(rename_all = "snake_case")]
pub enum VpnState {
    #[default]
    Disconnected,
    Connecting,
    Connected,
    Paused,
    Error,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct LogEntry {
    pub id: u64,
    pub ts: i64,
    pub level: String,
    pub source: String,
    pub message: String,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase")]
pub struct VpnSnapshot {
    pub state: VpnState,
    pub connected_since_ms: Option<i64>,
    pub active_server_id: Option<String>,
    pub active_socks_port: Option<u16>,
    pub active_http_port: Option<u16>,
    pub system_proxy_applied: bool,
    pub core_version: Option<String>,
    pub last_error: Option<String>,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct AppSnapshot {
    pub subscriptions: Vec<DesktopSubscriptionView>,
    pub servers: Vec<DesktopServerView>,
    pub selected_server_id: Option<String>,
    pub chain_exit_server_id: Option<String>,
    pub settings: DesktopSettings,
    pub vpn: VpnSnapshot,
    pub logs: Vec<LogEntry>,
    pub app_version: String,
    pub platform: String,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase")]
pub struct PersistedState {
    pub subscriptions: Vec<DesktopSubscription>,
    pub servers: Vec<DesktopServer>,
    pub selected_server_id: Option<String>,
    pub chain_exit_server_id: Option<String>,
    pub settings: DesktopSettings,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn redacts_sensitive_tokens_and_uris() {
        let raw = "ERR vless://11111111-2222-3333-4444-555555555555@example.com:443?pbk=PUB123#de token=abc999 https://sub.example.org/get?key=secret";
        let clean = redact_secrets(raw);
        assert!(!clean.contains("11111111-2222"));
        assert!(!clean.contains("PUB123"));
        assert!(!clean.contains("abc999"));
        assert!(!clean.contains("secret"));
    }
}
