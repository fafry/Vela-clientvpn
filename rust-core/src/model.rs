//! Data models mirrored from the Kotlin `vela` core models.

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Proxy protocols supported by the app.
#[derive(Serialize, Deserialize, Clone, Copy, PartialEq, Eq, Hash, Debug, Default)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ProxyProtocol {
    #[default]
    Vless,
    Hysteria2,
    Trojan,
    Vmess,
    Shadowsocks,
    Wireguard,
    RawSingbox,
    RawXray,
}

impl ProxyProtocol {
    /// Mirrors Kotlin `spec.protocol.name.lowercase()` (used in backups and UI DTOs).
    pub fn as_xray_str(&self) -> &'static str {
        match self {
            ProxyProtocol::Vless => "vless",
            ProxyProtocol::Hysteria2 => "hysteria2",
            ProxyProtocol::Trojan => "trojan",
            ProxyProtocol::Vmess => "vmess",
            ProxyProtocol::Shadowsocks => "shadowsocks",
            ProxyProtocol::Wireguard => "wireguard",
            ProxyProtocol::RawSingbox => "raw_singbox",
            ProxyProtocol::RawXray => "raw_xray",
        }
    }

    /// Outbound `protocol` field expected by Xray-core JSON config (`"hysteria"` for Hysteria2).
    pub fn as_xray_outbound_protocol(&self) -> &'static str {
        match self {
            ProxyProtocol::Hysteria2 => "hysteria",
            other => other.as_xray_str(),
        }
    }
}

/// A single parsed outbound / node (`ProxyOutboundSpec` in `SubscriptionModels.kt`).
#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase", default)]
pub struct ProxyOutboundSpec {
    pub protocol: ProxyProtocol,
    pub name: String,
    pub host: String,
    pub port: i32,
    pub uuid_or_password: String,
    pub flow: Option<String>,
    pub network: String,
    pub tls_enabled: bool,
    pub sni: Option<String>,
    pub insecure: bool,
    pub pinned_peer_cert_sha256: Option<String>,
    pub verify_peer_cert_by_name: Option<String>,
    pub fingerprint: Option<String>,
    pub alpn: Vec<String>,
    pub reality_public_key: Option<String>,
    pub reality_short_id: Option<String>,
    pub reality_spider_x: Option<String>,
    pub transport_path: Option<String>,
    pub transport_host: Option<String>,
    pub grpc_service_name: Option<String>,
    pub grpc_authority: Option<String>,
    pub xhttp_mode: Option<String>,
    pub xhttp_extra_json: Option<String>,
    pub hy2_obfs_type: Option<String>,
    pub hy2_obfs_password: Option<String>,
    pub hy2_up_mbps: Option<i32>,
    pub hy2_down_mbps: Option<i32>,
    pub hy2_port_hopping: Option<String>,
    pub hy2_pin_sha256: Option<String>,
    pub ss_method: Option<String>,
    pub wg_public_key: Option<String>,
    pub wg_pre_shared_key: Option<String>,
    pub wg_address: Vec<String>,
    pub wg_dns: Vec<String>,
    pub wg_allowed_ips: Vec<String>,
    pub wg_mtu: Option<i32>,
    pub wg_keep_alive: Option<i32>,
    pub wg_reserved: Vec<i32>,
    pub wg_jc: Option<i32>,
    pub wg_jmin: Option<i32>,
    pub wg_jmax: Option<i32>,
    pub wg_s1: Option<i32>,
    pub wg_s2: Option<i32>,
    pub wg_h1: Option<i64>,
    pub wg_h2: Option<i64>,
    pub wg_h3: Option<i64>,
    pub wg_h4: Option<i64>,
    pub vmess_alter_id: i32,
    pub vmess_security: String,
    pub vmess_header_type: Option<String>,
    pub raw_full_config_json: Option<String>,
    pub raw_uri: String,
    pub flag_emoji: String,
    pub country_code: String,
    pub display_protocol: Option<String>,
}

impl Default for ProxyOutboundSpec {
    fn default() -> Self {
        Self {
            protocol: ProxyProtocol::Vless,
            name: String::new(),
            host: String::new(),
            port: 443,
            uuid_or_password: String::new(),
            flow: None,
            network: "tcp".to_string(),
            tls_enabled: false,
            sni: None,
            insecure: false,
            pinned_peer_cert_sha256: None,
            verify_peer_cert_by_name: None,
            fingerprint: None,
            alpn: Vec::new(),
            reality_public_key: None,
            reality_short_id: None,
            reality_spider_x: None,
            transport_path: None,
            transport_host: None,
            grpc_service_name: None,
            grpc_authority: None,
            xhttp_mode: None,
            xhttp_extra_json: None,
            hy2_obfs_type: None,
            hy2_obfs_password: None,
            hy2_up_mbps: None,
            hy2_down_mbps: None,
            hy2_port_hopping: None,
            hy2_pin_sha256: None,
            ss_method: None,
            wg_public_key: None,
            wg_pre_shared_key: None,
            wg_address: Vec::new(),
            wg_dns: Vec::new(),
            wg_allowed_ips: Vec::new(),
            wg_mtu: None,
            wg_keep_alive: None,
            wg_reserved: Vec::new(),
            wg_jc: None,
            wg_jmin: None,
            wg_jmax: None,
            wg_s1: None,
            wg_s2: None,
            wg_h1: None,
            wg_h2: None,
            wg_h3: None,
            wg_h4: None,
            vmess_alter_id: 0,
            vmess_security: "auto".to_string(),
            vmess_header_type: None,
            raw_full_config_json: None,
            raw_uri: String::new(),
            flag_emoji: "\u{1F310}".to_string(),
            country_code: "XX".to_string(),
            display_protocol: None,
        }
    }
}

/// Subscription metadata (`SubscriptionMeta` in `SubscriptionModels.kt`).
#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase", default)]
pub struct SubscriptionMeta {
    pub title: Option<String>,
    pub upload_bytes: i64,
    pub download_bytes: i64,
    pub total_bytes: i64,
    pub expire_epoch_sec: i64,
    pub update_interval_hours: i32,
    pub support_url: Option<String>,
    pub web_page_url: Option<String>,
    pub announce: Option<String>,
    pub is_encrypted: bool,
}

impl Default for SubscriptionMeta {
    fn default() -> Self {
        Self {
            title: None,
            upload_bytes: 0,
            download_bytes: 0,
            total_bytes: 0,
            expire_epoch_sec: 0,
            update_interval_hours: 12,
            support_url: None,
            web_page_url: None,
            announce: None,
            is_encrypted: false,
        }
    }
}

/// A parsed subscription body payload.
#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct ParsedSubscriptionBody {
    pub nodes: Vec<ProxyOutboundSpec>,
    pub detected_format: String,
    pub is_happ_encrypted: bool,
}

/// Country flag resolution pair.
#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct CountryFlagResult {
    pub flag_emoji: String,
    pub country_code: String,
}

/// A connection event (`ConnectionEvent` in `ConnectionTracker.kt`).
#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase", default)]
pub struct ConnectionEvent {
    pub id: i64,
    pub host: String,
    pub port: i32,
    pub network: String,
    pub outbound: String,
    pub raw_tag: String,
    pub core: String,
    pub timestamp: i64,
    pub hit_count: i32,
}

impl Default for ConnectionEvent {
    fn default() -> Self {
        Self {
            id: 0,
            host: String::new(),
            port: 0,
            network: "TCP".to_string(),
            outbound: "PROXY".to_string(),
            raw_tag: String::new(),
            core: String::new(),
            timestamp: 0,
            hit_count: 1,
        }
    }
}

/// Clash / sing-box connection entry paired with its id.
#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct ClashConnectionItem {
    pub conn_id: String,
    pub event: ConnectionEvent,
}

/// User defined routing rule (`RoutingRuleEntity` in `Entities.kt`).
#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase", default)]
pub struct RoutingRuleDto {
    pub id: i64,
    pub pattern: String,
    pub match_type: String,
    pub action: String,
    pub enabled: bool,
}

impl Default for RoutingRuleDto {
    fn default() -> Self {
        Self {
            id: 0,
            pattern: String::new(),
            match_type: "DOMAIN_SUFFIX".to_string(),
            action: "DIRECT".to_string(),
            enabled: true,
        }
    }
}

/// Build options for Xray core (`XrayBuildOptions` in `XrayConfigBuilder.kt`).
#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase", default)]
pub struct XrayBuildOptionsDto {
    pub socks_port: i32,
    pub http_port: i32,
    pub enable_socks_inbound: bool,
    pub enable_http_inbound: bool,
    pub socks_username: Option<String>,
    pub socks_password: Option<String>,
    pub http_username: Option<String>,
    pub http_password: Option<String>,
    pub preset: String,
    pub bypass_country_code: String,
    pub dns_mode: String,
    pub dns_preset: String,
    pub fake_dns_enabled: bool,
    pub tls_fragment_enabled: bool,
    pub fragment_packets: String,
    pub fragment_length: String,
    pub fragment_interval: String,
    pub custom_rules: Vec<RoutingRuleDto>,
    pub geo_files_available: bool,
    pub pre_resolved_hosts: BTreeMap<String, String>,
    pub routing_profiles_enabled: bool,
    pub mux_enabled: bool,
    pub ip_type: String,
    pub custom_dns_enabled: bool,
    pub custom_dns_url: String,
    pub block_quic_enabled: bool,
    pub apply_routing_to_raw_json: bool,
    pub clash_api_secret: Option<String>,
}

impl Default for XrayBuildOptionsDto {
    fn default() -> Self {
        Self {
            socks_port: 0,
            http_port: 0,
            enable_socks_inbound: false,
            enable_http_inbound: false,
            socks_username: None,
            socks_password: None,
            http_username: None,
            http_password: None,
            preset: "ALL_VPN".to_string(),
            bypass_country_code: "ru".to_string(),
            dns_mode: "DOH".to_string(),
            dns_preset: "DEFAULT".to_string(),
            fake_dns_enabled: false,
            tls_fragment_enabled: false,
            fragment_packets: "tlshello".to_string(),
            fragment_length: "10-20".to_string(),
            fragment_interval: "10-20".to_string(),
            custom_rules: Vec::new(),
            geo_files_available: true,
            pre_resolved_hosts: BTreeMap::new(),
            routing_profiles_enabled: true,
            mux_enabled: false,
            ip_type: "IPV4".to_string(),
            custom_dns_enabled: false,
            custom_dns_url: String::new(),
            block_quic_enabled: false,
            apply_routing_to_raw_json: false,
            clash_api_secret: None,
        }
    }
}

/// Build options for sing-box core (`BuildConfigOptions` in `ConfigBuilder.kt`).
#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase", default)]
pub struct SingBoxBuildOptionsDto {
    pub socks_port: i32,
    pub http_port: i32,
    pub enable_socks_inbound: bool,
    pub enable_http_inbound: bool,
    pub local_proxy_username: Option<String>,
    pub local_proxy_password: Option<String>,
    pub preset: String,
    pub bypass_country_code: String,
    pub dns_mode: String,
    pub dns_preset: String,
    pub fake_ip_enabled: bool,
    pub hy2_default_up_mbps: i32,
    pub hy2_default_down_mbps: i32,
    pub custom_rules: Vec<RoutingRuleDto>,
    pub rule_set_paths: BTreeMap<String, String>,
    pub tunnel_mode: String,
    pub routing_profiles_enabled: bool,
    pub mux_enabled: bool,
    pub ip_type: String,
    pub custom_dns_enabled: bool,
    pub custom_dns_url: String,
    pub block_quic_enabled: bool,
    pub apply_routing_to_raw_json: bool,
    pub clash_api_secret: Option<String>,
}

impl Default for SingBoxBuildOptionsDto {
    fn default() -> Self {
        Self {
            socks_port: 0,
            http_port: 0,
            enable_socks_inbound: false,
            enable_http_inbound: false,
            local_proxy_username: None,
            local_proxy_password: None,
            preset: "ALL_VPN".to_string(),
            bypass_country_code: "ru".to_string(),
            dns_mode: "DOH".to_string(),
            dns_preset: "DEFAULT".to_string(),
            fake_ip_enabled: false,
            hy2_default_up_mbps: 50,
            hy2_default_down_mbps: 150,
            custom_rules: Vec::new(),
            rule_set_paths: BTreeMap::new(),
            tunnel_mode: "TUN_AND_PROXY".to_string(),
            routing_profiles_enabled: true,
            mux_enabled: false,
            ip_type: "IPV4".to_string(),
            custom_dns_enabled: false,
            custom_dns_url: String::new(),
            block_quic_enabled: false,
            apply_routing_to_raw_json: false,
            clash_api_secret: None,
        }
    }
}
