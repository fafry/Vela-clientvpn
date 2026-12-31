use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use flate2::read::GzDecoder;
use flate2::write::GzEncoder;
use flate2::Compression;
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use std::io::{Read, Write};
use std::net::{Ipv4Addr, Ipv6Addr};
use vela_core::model::RoutingRuleDto;

pub const CURRENT_SCHEMA_VERSION: u32 = 1;
pub const MAX_DECOMPRESSED_BYTES: usize = 64 * 1024;
pub const MAX_COMPRESSED_BYTES: usize = 64 * 1024;
pub const MAX_RULES_COUNT: usize = 2000;
pub const MAX_PROFILE_NAME_LENGTH: usize = 64;
pub const URI_PREFIX: &str = "vela://routing?data=";
pub const DEFAULT_PROFILE_ID: &str = "default";
pub const DEFAULT_PROFILE_NAME: &str = "По умолчанию";

/// Mirrors Android `com.velavpn.client.core.routing.RoutingProfile`.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
#[serde(rename_all = "camelCase", default)]
pub struct RoutingProfile {
    pub id: String,
    pub name: String,
    pub preset: String,
    pub bypass_country_code: String,
    pub bypass_lan: bool,
    pub bypass_ru: bool,
    pub direct_domains: Vec<String>,
    pub proxy_domains: Vec<String>,
    pub block_domains: Vec<String>,
    pub direct_ips: Vec<String>,
    pub proxy_ips: Vec<String>,
    pub block_ips: Vec<String>,
    pub disabled_patterns: Vec<String>,
    pub updated_at_ms: i64,
}

impl Default for RoutingProfile {
    fn default() -> Self {
        Self {
            id: DEFAULT_PROFILE_ID.to_string(),
            name: DEFAULT_PROFILE_NAME.to_string(),
            preset: "ALL_VPN".to_string(),
            bypass_country_code: "ru".to_string(),
            bypass_lan: true,
            bypass_ru: false,
            direct_domains: Vec::new(),
            proxy_domains: Vec::new(),
            block_domains: Vec::new(),
            direct_ips: Vec::new(),
            proxy_ips: Vec::new(),
            block_ips: Vec::new(),
            disabled_patterns: Vec::new(),
            updated_at_ms: 0,
        }
    }
}

impl RoutingProfile {
    pub fn template(kind: &str) -> Self {
        match kind.to_lowercase().as_str() {
            "home" | "tpl_home" => Self {
                id: "tpl_home".to_string(),
                name: "Дом".to_string(),
                preset: "BYPASS_LOCAL_AND_COUNTRY".to_string(),
                bypass_country_code: "ru".to_string(),
                bypass_lan: true,
                bypass_ru: true,
                direct_domains: vec!["gosuslugi.ru".into(), "sberbank.ru".into()],
                direct_ips: vec!["192.168.0.0/16".into(), "10.0.0.0/8".into()],
                block_domains: vec!["doubleclick.net".into()],
                ..Default::default()
            },
            "work" | "tpl_work" => Self {
                id: "tpl_work".to_string(),
                name: "Работа".to_string(),
                preset: "BYPASS_LOCAL_AND_COUNTRY".to_string(),
                bypass_country_code: "ru".to_string(),
                bypass_lan: true,
                bypass_ru: true,
                proxy_domains: vec![
                    "github.com".into(),
                    "gitlab.com".into(),
                    "slack.com".into(),
                    "notion.so".into(),
                ],
                ..Default::default()
            },
            "games" | "tpl_games" => Self {
                id: "tpl_games".to_string(),
                name: "Игры".to_string(),
                preset: "BYPASS_LOCAL_AND_COUNTRY".to_string(),
                bypass_country_code: "ru".to_string(),
                bypass_lan: true,
                bypass_ru: true,
                direct_domains: vec![
                    "steampowered.com".into(),
                    "epicgames.com".into(),
                    "battle.net".into(),
                ],
                ..Default::default()
            },
            _ => Self::default(),
        }
    }

    pub fn effective_xray_preset(&self) -> String {
        if self.bypass_ru || self.preset.eq_ignore_ascii_case("BYPASS_LOCAL_AND_COUNTRY") {
            "BYPASS_LOCAL_AND_COUNTRY".to_string()
        } else if self.bypass_lan {
            self.preset.clone()
        } else {
            "ALL_VPN".to_string()
        }
    }

    pub fn to_rule_dtos(&self) -> Vec<RoutingRuleDto> {
        let disabled: BTreeSet<String> = self
            .disabled_patterns
            .iter()
            .map(|p| p.trim().to_lowercase())
            .collect();
        let mut out = Vec::new();
        let mut next_id = 1i64;
        let mut push_all = |items: &[String], match_type: &str, action: &str| {
            for raw in items {
                let clean = raw.trim();
                if clean.is_empty() {
                    continue;
                }
                out.push(RoutingRuleDto {
                    id: next_id,
                    pattern: clean.to_string(),
                    match_type: match_type.to_string(),
                    action: action.to_string(),
                    enabled: !disabled.contains(&clean.to_lowercase()),
                });
                next_id += 1;
            }
        };
        push_all(&self.direct_domains, "DOMAIN_SUFFIX", "DIRECT");
        push_all(&self.direct_ips, "IP_CIDR", "DIRECT");
        push_all(&self.proxy_domains, "DOMAIN_SUFFIX", "PROXY");
        push_all(&self.proxy_ips, "IP_CIDR", "PROXY");
        push_all(&self.block_domains, "DOMAIN_SUFFIX", "BLOCK");
        push_all(&self.block_ips, "IP_CIDR", "BLOCK");
        out
    }
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase", default)]
struct RoutingProfileExportDto {
    schema_version: u32,
    name: String,
    preset: String,
    bypass_country_code: String,
    bypass_lan: bool,
    bypass_ru: bool,
    direct_domains: Vec<String>,
    proxy_domains: Vec<String>,
    block_domains: Vec<String>,
    direct_ips: Vec<String>,
    proxy_ips: Vec<String>,
    block_ips: Vec<String>,
    direct: Vec<String>,
    proxy: Vec<String>,
    block: Vec<String>,
}

impl Default for RoutingProfileExportDto {
    fn default() -> Self {
        Self {
            schema_version: CURRENT_SCHEMA_VERSION,
            name: DEFAULT_PROFILE_NAME.to_string(),
            preset: "ALL_VPN".to_string(),
            bypass_country_code: "ru".to_string(),
            bypass_lan: true,
            bypass_ru: false,
            direct_domains: Vec::new(),
            proxy_domains: Vec::new(),
            block_domains: Vec::new(),
            direct_ips: Vec::new(),
            proxy_ips: Vec::new(),
            block_ips: Vec::new(),
            direct: Vec::new(),
            proxy: Vec::new(),
            block: Vec::new(),
        }
    }
}

pub fn normalize_country_code(raw: &str) -> String {
    let clean = raw.trim().to_lowercase();
    if clean.len() == 2 && clean.bytes().all(|b| b.is_ascii_lowercase()) {
        clean
    } else {
        "ru".to_string()
    }
}

#[derive(PartialEq, Eq)]
enum TargetKind {
    Domain,
    IpCidr,
}

fn is_valid_ipv4(input: &str) -> bool {
    if input.is_empty() {
        return false;
    }
    let octets: Vec<&str> = input.split('.').collect();
    if octets.len() != 4 {
        return false;
    }
    for o in octets {
        if o.is_empty() || o.len() > 3 || !o.bytes().all(|b| b.is_ascii_digit()) {
            return false;
        }
        if o.len() > 1 && o.starts_with('0') {
            return false;
        }
    }
    input.parse::<Ipv4Addr>().is_ok()
}

fn is_valid_ipv6(input: &str) -> bool {
    if input.is_empty()
        || !input.contains(':')
        || input.contains('%')
        || input.contains('[')
        || input.contains(']')
        || input.contains(":::")
    {
        return false;
    }
    input.parse::<Ipv6Addr>().is_ok()
}

fn is_valid_domain(input: &str) -> bool {
    if input.is_empty()
        || input.len() > 253
        || input.contains(':')
        || input.contains('/')
        || input.starts_with('.')
        || input.ends_with('.')
        || input.contains("..")
    {
        return false;
    }
    let labels: Vec<&str> = input.split('.').collect();
    if labels.iter().any(|l| {
        if l.is_empty() || l.len() > 63 {
            return true;
        }
        let bytes = l.as_bytes();
        if !bytes[0].is_ascii_alphanumeric() || !bytes[bytes.len() - 1].is_ascii_alphanumeric() {
            return true;
        }
        !bytes
            .iter()
            .all(|b| b.is_ascii_alphanumeric() || *b == b'-')
    }) {
        return false;
    }
    !labels
        .last()
        .map(|tld| tld.bytes().all(|b| b.is_ascii_digit()))
        .unwrap_or(true)
}

fn normalize_target(raw: &str) -> Option<(String, TargetKind)> {
    let trimmed = raw.trim();
    if trimmed.is_empty()
        || trimmed
            .chars()
            .any(|c| c.is_whitespace() || (c as u32) < 0x20 || (c as u32) == 0x7F)
        || trimmed.contains("://")
        || trimmed.contains('\\')
        || trimmed.contains('?')
        || trimmed.contains('#')
        || trimmed.contains('@')
    {
        return None;
    }
    let lower = trimmed.to_lowercase();
    if let Some((addr, mask_str)) = lower.split_once('/') {
        if mask_str.is_empty() || !mask_str.bytes().all(|b| b.is_ascii_digit()) {
            return None;
        }
        let mask: u8 = mask_str.parse().ok()?;
        if is_valid_ipv4(addr) && mask <= 32 {
            return Some((format!("{addr}/{mask}"), TargetKind::IpCidr));
        }
        if is_valid_ipv6(addr) && mask <= 128 {
            return Some((format!("{addr}/{mask}"), TargetKind::IpCidr));
        }
        return None;
    }
    if is_valid_ipv4(&lower) || is_valid_ipv6(&lower) {
        return Some((lower, TargetKind::IpCidr));
    }
    if is_valid_domain(&lower) {
        return Some((lower, TargetKind::Domain));
    }
    None
}

pub fn encode_profile_json(profile: &RoutingProfile) -> Result<String, String> {
    let clean_name: String = profile
        .name
        .trim()
        .chars()
        .take(MAX_PROFILE_NAME_LENGTH)
        .collect();
    let dto = RoutingProfileExportDto {
        schema_version: CURRENT_SCHEMA_VERSION,
        name: if clean_name.is_empty() {
            DEFAULT_PROFILE_NAME.to_string()
        } else {
            clean_name
        },
        preset: profile.preset.trim().to_uppercase(),
        bypass_country_code: normalize_country_code(&profile.bypass_country_code),
        bypass_lan: profile.bypass_lan,
        bypass_ru: profile.bypass_ru,
        direct_domains: profile.direct_domains.clone(),
        proxy_domains: profile.proxy_domains.clone(),
        block_domains: profile.block_domains.clone(),
        direct_ips: profile.direct_ips.clone(),
        proxy_ips: profile.proxy_ips.clone(),
        block_ips: profile.block_ips.clone(),
        direct: Vec::new(),
        proxy: Vec::new(),
        block: Vec::new(),
    };
    serde_json::to_string(&dto).map_err(|e| format!("failed to serialize routing profile: {e}"))
}

pub fn encode_profile_uri(profile: &RoutingProfile) -> Result<String, String> {
    let json = encode_profile_json(profile)?;
    let raw = json.as_bytes();
    if raw.len() > MAX_DECOMPRESSED_BYTES {
        return Err(format!(
            "Профиль слишком большой ({} > {} байт)",
            raw.len(),
            MAX_DECOMPRESSED_BYTES
        ));
    }
    let mut encoder = GzEncoder::new(Vec::new(), Compression::default());
    encoder
        .write_all(raw)
        .map_err(|e| format!("gzip compress failed: {e}"))?;
    let compressed = encoder
        .finish()
        .map_err(|e| format!("gzip finish failed: {e}"))?;
    Ok(format!(
        "{URI_PREFIX}{}",
        URL_SAFE_NO_PAD.encode(compressed)
    ))
}

fn gzip_decompress_bounded(compressed: &[u8], max_bytes: usize) -> Result<Vec<u8>, String> {
    let mut decoder = GzDecoder::new(compressed);
    let mut out = Vec::with_capacity(compressed.len().saturating_mul(2).min(max_bytes).max(64));
    let mut buf = [0u8; 1024];
    loop {
        let max_read = buf.len().min(max_bytes - out.len() + 1);
        let read = decoder
            .read(&mut buf[..max_read])
            .map_err(|e| format!("Ошибка распаковки GZIP: {e}"))?;
        if read == 0 {
            break;
        }
        if out.len() + read > max_bytes {
            return Err(format!(
                "Распакованный профиль превышает лимит {max_bytes} байт (защита от zip-bomb)"
            ));
        }
        out.extend_from_slice(&buf[..read]);
    }
    Ok(out)
}

fn extract_query_param(uri: &str, key: &str) -> Option<String> {
    let query = uri.split_once('?')?.1.split('#').next()?;
    for pair in query.split('&') {
        let (k, v) = pair.split_once('=')?;
        if k.eq_ignore_ascii_case(key) && !v.is_empty() {
            return Some(percent_decode(v).trim().to_string());
        }
    }
    None
}

fn percent_decode(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let Ok(hex) = std::str::from_utf8(&bytes[i + 1..i + 3]) {
                if let Ok(val) = u8::from_str_radix(hex, 16) {
                    out.push(val);
                    i += 3;
                    continue;
                }
            }
        }
        if bytes[i] == b'+' {
            out.push(b' ');
        } else {
            out.push(bytes[i]);
        }
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

pub fn decode_profile(raw_input: &str) -> Result<RoutingProfile, String> {
    let trimmed = raw_input.trim();
    if trimmed.is_empty() {
        return Err("Пустые данные профиля маршрутизации".to_string());
    }

    let is_uri = trimmed.to_ascii_lowercase().starts_with("vela://routing?")
        && trimmed.to_ascii_lowercase().contains("data=");

    let json_text = if is_uri {
        let data_param = extract_query_param(trimmed, "data")
            .ok_or_else(|| "Отсутствует параметр data в vela://routing".to_string())?;
        let clean_b64 = data_param.trim_end_matches('=');
        let max_b64_len = (MAX_COMPRESSED_BYTES * 4).div_ceil(3) + 4;
        if clean_b64.len() > max_b64_len {
            return Err(format!(
                "Сжатый профиль превышает лимит ({MAX_COMPRESSED_BYTES} байт)"
            ));
        }
        let compressed = URL_SAFE_NO_PAD
            .decode(clean_b64)
            .map_err(|_| "Некорректный Base64URL в ссылке профиля".to_string())?;
        if compressed.is_empty() {
            return Err("Пустой payload профиля".to_string());
        }
        if compressed.len() > MAX_COMPRESSED_BYTES {
            return Err(format!(
                "Сжатый профиль превышает лимит ({MAX_COMPRESSED_BYTES} байт)"
            ));
        }
        let decompressed = gzip_decompress_bounded(&compressed, MAX_DECOMPRESSED_BYTES)?;
        String::from_utf8(decompressed)
            .map_err(|_| "Профиль содержит некорректный UTF-8".to_string())?
    } else {
        if trimmed.len() > MAX_DECOMPRESSED_BYTES {
            return Err(format!(
                "JSON профиля превышает лимит ({MAX_DECOMPRESSED_BYTES} байт)"
            ));
        }
        trimmed.to_string()
    };

    let dto: RoutingProfileExportDto = serde_json::from_str(&json_text)
        .map_err(|e| format!("Некорректный JSON профиля маршрутизации: {e}"))?;

    if dto.schema_version != CURRENT_SCHEMA_VERSION {
        return Err(format!(
            "Неподдерживаемая версия схемы профиля: {} (ожидалась {CURRENT_SCHEMA_VERSION})",
            dto.schema_version
        ));
    }

    let clean_name = dto.name.trim();
    if clean_name.is_empty() {
        return Err("Имя профиля не может быть пустым".to_string());
    }
    if clean_name.chars().count() > MAX_PROFILE_NAME_LENGTH {
        return Err(format!(
            "Имя профиля превышает {MAX_PROFILE_NAME_LENGTH} символов"
        ));
    }

    let total_incoming = dto.direct_domains.len()
        + dto.proxy_domains.len()
        + dto.block_domains.len()
        + dto.direct_ips.len()
        + dto.proxy_ips.len()
        + dto.block_ips.len()
        + dto.direct.len()
        + dto.proxy.len()
        + dto.block.len();
    if total_incoming > MAX_RULES_COUNT {
        return Err(format!(
            "Превышен лимит правил ({total_incoming} > {MAX_RULES_COUNT})"
        ));
    }

    let mut direct_domains = Vec::new();
    let mut proxy_domains = Vec::new();
    let mut block_domains = Vec::new();
    let mut direct_ips = Vec::new();
    let mut proxy_ips = Vec::new();
    let mut block_ips = Vec::new();

    let push_domain =
        |items: &[String], dst: &mut Vec<String>, label: &str| -> Result<(), String> {
            for raw in items {
                let (norm, kind) = normalize_target(raw)
                    .ok_or_else(|| format!("Невалидный домен в {label}: '{raw}'"))?;
                if kind != TargetKind::Domain {
                    return Err(format!("Ожидался домен в {label}, получено: '{raw}'"));
                }
                if !dst.contains(&norm) {
                    dst.push(norm);
                }
            }
            Ok(())
        };
    let push_ip = |items: &[String], dst: &mut Vec<String>, label: &str| -> Result<(), String> {
        for raw in items {
            let (norm, kind) = normalize_target(raw)
                .ok_or_else(|| format!("Невалидный IP/CIDR в {label}: '{raw}'"))?;
            if kind != TargetKind::IpCidr {
                return Err(format!("Ожидался IP/CIDR в {label}, получено: '{raw}'"));
            }
            if !dst.contains(&norm) {
                dst.push(norm);
            }
        }
        Ok(())
    };
    let push_mixed = |items: &[String],
                      dom_dst: &mut Vec<String>,
                      ip_dst: &mut Vec<String>,
                      label: &str|
     -> Result<(), String> {
        for raw in items {
            let (norm, kind) = normalize_target(raw)
                .ok_or_else(|| format!("Невалидное правило в {label}: '{raw}'"))?;
            match kind {
                TargetKind::Domain => {
                    if !dom_dst.contains(&norm) {
                        dom_dst.push(norm);
                    }
                }
                TargetKind::IpCidr => {
                    if !ip_dst.contains(&norm) {
                        ip_dst.push(norm);
                    }
                }
            }
        }
        Ok(())
    };

    push_domain(&dto.direct_domains, &mut direct_domains, "directDomains")?;
    push_domain(&dto.proxy_domains, &mut proxy_domains, "proxyDomains")?;
    push_domain(&dto.block_domains, &mut block_domains, "blockDomains")?;
    push_ip(&dto.direct_ips, &mut direct_ips, "directIps")?;
    push_ip(&dto.proxy_ips, &mut proxy_ips, "proxyIps")?;
    push_ip(&dto.block_ips, &mut block_ips, "blockIps")?;
    push_mixed(&dto.direct, &mut direct_domains, &mut direct_ips, "direct")?;
    push_mixed(&dto.proxy, &mut proxy_domains, &mut proxy_ips, "proxy")?;
    push_mixed(&dto.block, &mut block_domains, &mut block_ips, "block")?;

    let id_short = uuid::Uuid::new_v4().to_string();
    Ok(RoutingProfile {
        id: format!("imp-{}", &id_short[..8]),
        name: clean_name.to_string(),
        preset: dto.preset.trim().to_uppercase(),
        bypass_country_code: normalize_country_code(&dto.bypass_country_code),
        bypass_lan: dto.bypass_lan,
        bypass_ru: dto.bypass_ru,
        direct_domains,
        proxy_domains,
        block_domains,
        direct_ips,
        proxy_ips,
        block_ips,
        disabled_patterns: Vec::new(),
        updated_at_ms: crate::models::now_ms(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn routing_uri_roundtrip_matches_android_codec() {
        let profile = RoutingProfile::template("home");
        let uri = encode_profile_uri(&profile).unwrap();
        assert!(uri.starts_with(URI_PREFIX));
        let decoded = decode_profile(&uri).unwrap();
        assert_eq!(decoded.name, "Дом");
        assert!(decoded.bypass_ru);
        assert_eq!(decoded.direct_domains, vec!["gosuslugi.ru", "sberbank.ru"]);
        assert_eq!(decoded.direct_ips, vec!["192.168.0.0/16", "10.0.0.0/8"]);
        assert_eq!(decoded.block_domains, vec!["doubleclick.net"]);
    }

    #[test]
    fn rejects_zip_bomb_over_64k() {
        let bomb = vec![b'a'; MAX_DECOMPRESSED_BYTES + 2048];
        let mut enc = GzEncoder::new(Vec::new(), Compression::best());
        enc.write_all(&bomb).unwrap();
        let compressed = enc.finish().unwrap();
        let uri = format!("{URI_PREFIX}{}", URL_SAFE_NO_PAD.encode(compressed));
        let err = decode_profile(&uri).unwrap_err();
        assert!(err.contains("zip-bomb") || err.contains("лимит"));
    }

    #[test]
    fn rejects_invalid_domain_and_cidr() {
        let bad_domain =
            r#"{"schemaVersion":1,"name":"Bad","directDomains":["https://example.com"]}"#;
        assert!(decode_profile(bad_domain).is_err());

        let bad_cidr = r#"{"schemaVersion":1,"name":"Bad","directIps":["999.0.0.1/24"]}"#;
        assert!(decode_profile(bad_cidr).is_err());

        let bad_mask = r#"{"schemaVersion":1,"name":"Bad","directIps":["10.0.0.0/33"]}"#;
        assert!(decode_profile(bad_mask).is_err());

        let ok_mixed =
            r#"{"schemaVersion":1,"name":"Mixed","direct":["example.com","10.0.0.0/8"]}"#;
        let p = decode_profile(ok_mixed).unwrap();
        assert_eq!(p.direct_domains, vec!["example.com"]);
        assert_eq!(p.direct_ips, vec!["10.0.0.0/8"]);
    }
}
