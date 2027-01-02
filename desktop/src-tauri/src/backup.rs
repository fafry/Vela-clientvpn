use crate::models::{now_ms, DesktopServer, DesktopSubscription, PersistedState};
use crate::routing::RoutingProfile;
use aes_gcm::aead::{Aead, KeyInit, Payload};
use aes_gcm::{Aes256Gcm, Nonce};
use base64::{engine::general_purpose::STANDARD, Engine as _};
use pbkdf2::pbkdf2_hmac;
use serde::{Deserialize, Serialize};
use sha2::Sha256;
use vela_core::parser::parse_uri;

pub const ENCRYPTED_FORMAT: &str = "vela-encrypted-backup-v1";
pub const ENCRYPTED_KDF: &str = "PBKDF2WithHmacSHA256";
pub const DEFAULT_KDF_ITERATIONS: u32 = 150_000;
pub const MIN_KDF_ITERATIONS: u32 = 100_000;
pub const MAX_KDF_ITERATIONS: u32 = 2_000_000;
const MAX_BACKUP_BYTES: usize = 16 * 1024 * 1024;
const MAX_CIPHERTEXT_B64_BYTES: usize = 24 * 1024 * 1024;
const SALT_BYTES: usize = 16;
const IV_BYTES: usize = 12;
const MIN_SCHEMA_VERSION: u32 = 1;
const MAX_SCHEMA_VERSION: u32 = 10;

/// Mirrors Android `VelaEncryptedBackupDto`.
#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct VelaEncryptedBackupDto {
    pub format: String,
    pub kdf: String,
    pub iterations: u32,
    pub salt: String,
    pub iv: String,
    pub ciphertext: String,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase", default)]
pub struct BackupSubscriptionDto {
    pub url: String,
    pub title: String,
    pub update_interval_hours: i32,
    pub is_encrypted: bool,
    pub is_manual_group: bool,
    pub encryption_key: Option<String>,
    pub send_hwid: Option<bool>,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase", default)]
pub struct BackupRoutingRuleDto {
    pub pattern: String,
    pub match_type: String,
    pub action: String,
    pub enabled: bool,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase", default)]
pub struct BackupChainDto {
    pub name: String,
    pub entry_key: String,
    pub exit_key: String,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase", default)]
pub struct BackupManualNodeDto {
    pub group_title: String,
    pub name: String,
    pub flag_emoji: String,
    pub country_code: String,
    pub protocol: String,
    pub host: String,
    pub port: i32,
    pub outbound_spec_json: String,
    pub raw_uri: String,
    pub sort_order: i32,
    pub raw_full_sing_box_json: Option<String>,
    pub raw_format: Option<String>,
    pub preferred_core: Option<String>,
}

/// Mirrors Android `VelaBackupDto`. Unknown Android-specific fields are ignored safely.
#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase", default)]
pub struct VelaBackupDto {
    pub schema_version: u32,
    pub app_name: String,
    pub exported_at_ms: i64,
    pub include_subscription_urls: bool,
    pub subscriptions: Vec<BackupSubscriptionDto>,
    pub manual_nodes: Vec<BackupManualNodeDto>,
    pub routing_rules: Vec<BackupRoutingRuleDto>,
    pub routing_profiles: Vec<RoutingProfile>,
    pub active_routing_profile_id: Option<String>,
    pub split_tunnel_mode: String,
    pub split_tunnel_packages: Vec<String>,
    pub chains: Vec<BackupChainDto>,
    pub favorite_node_keys: Vec<String>,
    pub routing_preset: String,
    pub bypass_country_code: String,
    pub show_technical_details: bool,
}

impl Default for VelaBackupDto {
    fn default() -> Self {
        Self {
            schema_version: 1,
            app_name: "Vela".to_string(),
            exported_at_ms: 0,
            include_subscription_urls: true,
            subscriptions: Vec::new(),
            manual_nodes: Vec::new(),
            routing_rules: Vec::new(),
            routing_profiles: Vec::new(),
            active_routing_profile_id: None,
            split_tunnel_mode: "EXCLUDE_SELECTED".to_string(),
            split_tunnel_packages: Vec::new(),
            chains: Vec::new(),
            favorite_node_keys: Vec::new(),
            routing_preset: "ALL_VPN".to_string(),
            bypass_country_code: "ru".to_string(),
            show_technical_details: false,
        }
    }
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct BackupImportSummary {
    pub subscriptions_restored: usize,
    pub manual_nodes_restored: usize,
    pub routing_profiles_restored: usize,
    pub favorites_restored: usize,
    pub chains_restored: usize,
}

fn header_aad(format: &str, kdf: &str, iterations: u32) -> Vec<u8> {
    format!("{format}|{kdf}|{iterations}").into_bytes()
}

fn derive_aes_key(password: &str, salt: &[u8], iterations: u32) -> [u8; 32] {
    let mut key = [0u8; 32];
    pbkdf2_hmac::<Sha256>(password.as_bytes(), salt, iterations, &mut key);
    key
}

pub fn node_key(name: &str, host: &str, port: i32) -> String {
    format!("{}|{}:{port}", name.trim(), host.trim().to_lowercase())
}

pub fn is_encrypted_backup(raw_json: &str) -> bool {
    serde_json::from_str::<serde_json::Value>(raw_json)
        .ok()
        .and_then(|v| {
            v.get("format")
                .and_then(|f| f.as_str())
                .map(|s| s == ENCRYPTED_FORMAT)
        })
        .unwrap_or(false)
}

pub fn encrypt_backup(plain_json: &str, password: &str, iterations: u32) -> Result<String, String> {
    if password.is_empty() {
        return Err("Пароль не может быть пустым".to_string());
    }
    if iterations < MIN_KDF_ITERATIONS {
        return Err(format!(
            "Число итераций KDF должно быть не меньше {MIN_KDF_ITERATIONS}"
        ));
    }

    let mut salt = [0u8; SALT_BYTES];
    let mut iv = [0u8; IV_BYTES];
    getrandom::getrandom(&mut salt).map_err(|e| format!("CSPRNG salt error: {e}"))?;
    getrandom::getrandom(&mut iv).map_err(|e| format!("CSPRNG iv error: {e}"))?;

    let key = derive_aes_key(password, &salt, iterations);
    let cipher =
        Aes256Gcm::new_from_slice(&key).map_err(|e| format!("AES-256-GCM init error: {e}"))?;
    let aad = header_aad(ENCRYPTED_FORMAT, ENCRYPTED_KDF, iterations);
    let ciphertext = cipher
        .encrypt(
            Nonce::from_slice(&iv),
            Payload {
                msg: plain_json.as_bytes(),
                aad: &aad,
            },
        )
        .map_err(|_| "Ошибка шифрования резервной копии".to_string())?;

    let env = VelaEncryptedBackupDto {
        format: ENCRYPTED_FORMAT.to_string(),
        kdf: ENCRYPTED_KDF.to_string(),
        iterations,
        salt: STANDARD.encode(salt),
        iv: STANDARD.encode(iv),
        ciphertext: STANDARD.encode(ciphertext),
    };
    serde_json::to_string(&env).map_err(|e| format!("serialize envelope error: {e}"))
}

pub fn decrypt_backup(raw_json: &str, password: &str) -> Result<String, String> {
    if password.is_empty() {
        return Err("Введите пароль для расшифровки резервной копии".to_string());
    }
    if raw_json.len() > MAX_CIPHERTEXT_B64_BYTES {
        return Err("Файл резервной копии превышает допустимый размер (24 МБ)".to_string());
    }
    let env: VelaEncryptedBackupDto = serde_json::from_str(raw_json)
        .map_err(|_| "Повреждённый зашифрованный файл резервной копии".to_string())?;
    if env.format != ENCRYPTED_FORMAT {
        return Err(format!(
            "Неподдерживаемый формат зашифрованной копии: {}",
            env.format
        ));
    }
    if env.kdf != ENCRYPTED_KDF {
        return Err(format!("Неподдерживаемый алгоритм KDF: {}", env.kdf));
    }
    if !(MIN_KDF_ITERATIONS..=MAX_KDF_ITERATIONS).contains(&env.iterations) {
        return Err(format!(
            "Небезопасное число итераций KDF: {} (допустимо {}..={})",
            env.iterations, MIN_KDF_ITERATIONS, MAX_KDF_ITERATIONS
        ));
    }
    if env.ciphertext.len() > MAX_CIPHERTEXT_B64_BYTES {
        return Err("Зашифрованные данные превышают допустимый размер".to_string());
    }

    let salt = STANDARD
        .decode(env.salt.trim())
        .map_err(|_| "Повреждённая соль в резервной копии".to_string())?;
    let iv = STANDARD
        .decode(env.iv.trim())
        .map_err(|_| "Повреждённый IV в резервной копии".to_string())?;
    let ciphertext = STANDARD
        .decode(env.ciphertext.trim())
        .map_err(|_| "Повреждённый шифртекст в резервной копии".to_string())?;

    if salt.len() != SALT_BYTES || iv.len() != IV_BYTES || ciphertext.len() < 16 {
        return Err("Повреждённый зашифрованный файл резервной копии".to_string());
    }

    let key = derive_aes_key(password, &salt, env.iterations);
    let cipher =
        Aes256Gcm::new_from_slice(&key).map_err(|e| format!("AES-256-GCM init error: {e}"))?;
    let aad = header_aad(&env.format, &env.kdf, env.iterations);
    let plain = cipher
        .decrypt(
            Nonce::from_slice(&iv),
            Payload {
                msg: &ciphertext,
                aad: &aad,
            },
        )
        .map_err(|_| "Неверный пароль или повреждённый файл резервной копии".to_string())?;
    String::from_utf8(plain)
        .map_err(|_| "Расшифрованная копия содержит некорректный UTF-8".to_string())
}

pub fn export_backup_from_state(
    state: &PersistedState,
    include_subscription_urls: bool,
    password: Option<&str>,
) -> Result<String, String> {
    let subscriptions = if include_subscription_urls {
        state
            .subscriptions
            .iter()
            .filter_map(|s| {
                s.url.as_ref().map(|u| BackupSubscriptionDto {
                    url: u.clone(),
                    title: s.name.clone(),
                    update_interval_hours: 12,
                    is_encrypted: false,
                    is_manual_group: false,
                    encryption_key: None,
                    send_hwid: None,
                })
            })
            .collect()
    } else {
        Vec::new()
    };

    let manual_sub_ids: std::collections::HashSet<&str> = state
        .subscriptions
        .iter()
        .filter(|s| s.url.is_none())
        .map(|s| s.id.as_str())
        .collect();

    let manual_nodes = state
        .servers
        .iter()
        .enumerate()
        .filter(|(_, s)| {
            s.subscription_id
                .as_deref()
                .map(|id| manual_sub_ids.contains(id))
                .unwrap_or(true)
        })
        .filter_map(|(idx, s)| {
            let spec_json = serde_json::to_string(&s.spec).ok()?;
            Some(BackupManualNodeDto {
                group_title: "Imported Links".to_string(),
                name: s.name.clone(),
                flag_emoji: s.flag_emoji.clone(),
                country_code: s.country_code.clone(),
                protocol: s.protocol.as_xray_str().to_uppercase(),
                host: s.host.clone(),
                port: s.port,
                outbound_spec_json: spec_json,
                raw_uri: s.spec.raw_uri.clone(),
                sort_order: idx as i32,
                raw_full_sing_box_json: s.spec.raw_full_config_json.clone(),
                raw_format: None,
                preferred_core: None,
            })
        })
        .collect();

    let favorite_node_keys = state
        .servers
        .iter()
        .filter(|s| s.is_favorite)
        .map(|s| node_key(&s.name, &s.host, s.port))
        .collect();

    let chains = match (&state.selected_server_id, &state.chain_exit_server_id) {
        (Some(entry_id), Some(exit_id)) if entry_id != exit_id => {
            match (
                state.servers.iter().find(|s| &s.id == entry_id),
                state.servers.iter().find(|s| &s.id == exit_id),
            ) {
                (Some(entry), Some(exit)) => vec![BackupChainDto {
                    name: format!("{} -> {}", entry.name, exit.name),
                    entry_key: node_key(&entry.name, &entry.host, entry.port),
                    exit_key: node_key(&exit.name, &exit.host, exit.port),
                }],
                _ => Vec::new(),
            }
        }
        _ => Vec::new(),
    };

    let dto = VelaBackupDto {
        schema_version: 1,
        app_name: "Vela".to_string(),
        exported_at_ms: now_ms(),
        include_subscription_urls,
        subscriptions,
        manual_nodes,
        routing_rules: Vec::new(),
        routing_profiles: state.routing_profiles.clone(),
        active_routing_profile_id: state.active_routing_profile_id.clone(),
        split_tunnel_mode: match state.settings.split_tunnel_mode {
            crate::models::SplitTunnelMode::AllExcept => "EXCLUDE_SELECTED".to_string(),
            crate::models::SplitTunnelMode::OnlySelected => "INCLUDE_SELECTED".to_string(),
        },
        split_tunnel_packages: Vec::new(),
        chains,
        favorite_node_keys,
        routing_preset: state.settings.routing_preset.clone(),
        bypass_country_code: "ru".to_string(),
        show_technical_details: state.settings.show_technical_details,
    };

    let plain =
        serde_json::to_string_pretty(&dto).map_err(|e| format!("failed to encode backup: {e}"))?;
    if let Some(pwd) = password.filter(|p| !p.is_empty()) {
        encrypt_backup(&plain, pwd, DEFAULT_KDF_ITERATIONS)
    } else {
        Ok(plain)
    }
}

pub fn decode_backup_dto(raw_json: &str, password: Option<&str>) -> Result<VelaBackupDto, String> {
    if raw_json.len() > MAX_CIPHERTEXT_B64_BYTES {
        return Err("Файл резервной копии превышает допустимый размер (24 МБ)".to_string());
    }
    let plain = if is_encrypted_backup(raw_json) {
        let pwd = password.unwrap_or("");
        decrypt_backup(raw_json, pwd)?
    } else {
        if raw_json.len() > MAX_BACKUP_BYTES {
            return Err("Незашифрованная резервная копия превышает допустимый размер (16 МБ)".to_string());
        }
        raw_json.to_string()
    };
    if plain.len() > MAX_BACKUP_BYTES {
        return Err("Расшифрованная резервная копия превышает допустимый размер (16 МБ)".to_string());
    }

    let obj: serde_json::Value =
        serde_json::from_str(&plain).map_err(|e| format!("Некорректный JSON копии: {e}"))?;
    let app_name = obj.get("appName").and_then(|v| v.as_str()).unwrap_or("");
    if app_name != "Vela" {
        return Err("Некорректный файл: отсутствует appName=\"Vela\"".to_string());
    }
    let schema_version_u64 = obj
        .get("schemaVersion")
        .and_then(|v| v.as_u64())
        .ok_or_else(|| "Некорректный файл: отсутствует schemaVersion".to_string())?;
    let schema_version = u32::try_from(schema_version_u64)
        .map_err(|_| format!("Неподдерживаемая версия schemaVersion: {schema_version_u64}"))?;
    if !(MIN_SCHEMA_VERSION..=MAX_SCHEMA_VERSION).contains(&schema_version) {
        return Err(format!(
            "Неподдерживаемая версия schemaVersion: {schema_version}"
        ));
    }

    serde_json::from_str::<VelaBackupDto>(&plain)
        .map_err(|e| format!("Ошибка разбора VelaBackupDto: {e}"))
}

pub fn apply_backup_to_state(
    state: &mut PersistedState,
    dto: VelaBackupDto,
) -> BackupImportSummary {
    let mut subs_restored = 0usize;
    let mut nodes_restored = 0usize;
    let mut profiles_restored = 0usize;
    let mut favorites_restored = 0usize;

    for sub in dto.subscriptions {
        let url = sub.url.trim().to_string();
        if url.is_empty() {
            continue;
        }
        let exists = state
            .subscriptions
            .iter()
            .any(|s| s.url.as_deref() == Some(url.as_str()));
        if !exists {
            state.subscriptions.push(DesktopSubscription {
                id: uuid::Uuid::new_v4().to_string(),
                name: if sub.title.trim().is_empty() {
                    "Подписка".to_string()
                } else {
                    sub.title.trim().to_string()
                },
                url: Some(url),
                upload_bytes: 0,
                download_bytes: 0,
                total_bytes: 0,
                expire_epoch_sec: 0,
                updated_at_ms: now_ms(),
                server_count: 0,
            });
            subs_restored += 1;
        }
    }

    for node in dto.manual_nodes {
        let spec_opt = serde_json::from_str(&node.outbound_spec_json)
            .ok()
            .or_else(|| parse_uri(&node.raw_uri));
        let Some(mut spec) = spec_opt else {
            continue;
        };
        if !node.name.trim().is_empty() {
            spec.name = node.name.trim().to_string();
        }
        let key = node_key(&spec.name, &node.host, node.port);
        let exists = state
            .servers
            .iter()
            .any(|s| node_key(&s.name, &s.host, s.port) == key);
        if !exists {
            let srv = DesktopServer::from_spec(uuid::Uuid::new_v4().to_string(), None, spec);
            if state.selected_server_id.is_none() {
                state.selected_server_id = Some(srv.id.clone());
            }
            state.servers.push(srv);
            nodes_restored += 1;
        }
    }

    for profile in dto.routing_profiles {
        if !state.routing_profiles.iter().any(|p| p.id == profile.id) {
            state.routing_profiles.push(profile);
            profiles_restored += 1;
        }
    }
    if let Some(active_id) = dto.active_routing_profile_id {
        if state.routing_profiles.iter().any(|p| p.id == active_id) {
            state.active_routing_profile_id = Some(active_id);
        }
    }

    for fav_key in &dto.favorite_node_keys {
        if let Some(srv) = state
            .servers
            .iter_mut()
            .find(|s| node_key(&s.name, &s.host, s.port) == *fav_key)
        {
            if !srv.is_favorite {
                srv.is_favorite = true;
                favorites_restored += 1;
            }
        }
    }

    let chains_restored = dto.chains.len();
    if let Some(chain) = dto.chains.first() {
        let entry_id = state
            .servers
            .iter()
            .find(|s| node_key(&s.name, &s.host, s.port) == chain.entry_key)
            .map(|s| s.id.clone());
        let exit_id = state
            .servers
            .iter()
            .find(|s| node_key(&s.name, &s.host, s.port) == chain.exit_key)
            .map(|s| s.id.clone());
        if let (Some(en), Some(ex)) = (entry_id, exit_id) {
            state.selected_server_id = Some(en);
            state.chain_exit_server_id = Some(ex);
        }
    }

    state.settings.show_technical_details = dto.show_technical_details;
    if !dto.routing_preset.trim().is_empty() {
        state.settings.routing_preset = dto.routing_preset;
    }

    BackupImportSummary {
        subscriptions_restored: subs_restored,
        manual_nodes_restored: nodes_restored,
        routing_profiles_restored: profiles_restored,
        favorites_restored,
        chains_restored,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn encrypted_backup_roundtrip_wrong_password_and_tampered_mac() {
        let plain = r#"{"schemaVersion":1,"appName":"Vela","subscriptions":[],"manualNodes":[]}"#;
        let enc = encrypt_backup(plain, "strong-pass-123", MIN_KDF_ITERATIONS).unwrap();
        assert!(is_encrypted_backup(&enc));

        let dec = decrypt_backup(&enc, "strong-pass-123").unwrap();
        assert_eq!(dec, plain);

        assert!(decrypt_backup(&enc, "wrong-password").is_err());

        // Tamper with the last byte (GCM authentication tag).
        let mut env: VelaEncryptedBackupDto = serde_json::from_str(&enc).unwrap();
        let mut ct = STANDARD.decode(&env.ciphertext).unwrap();
        let last = ct.len() - 1;
        ct[last] ^= 0x5A;
        env.ciphertext = STANDARD.encode(ct);
        let tampered = serde_json::to_string(&env).unwrap();
        assert!(decrypt_backup(&tampered, "strong-pass-123").is_err());
    }

    #[test]
    fn ignores_unknown_android_specific_fields() {
        let android_json = r#"{
            "schemaVersion": 1,
            "appName": "Vela",
            "tunnelSettings": { "xrayTunEngine": "VELA_TUN", "wakeLockEnabled": true },
            "splitTunnelPackages": ["org.telegram.messenger"],
            "geoSource": "RUNETFREEDOM",
            "routingProfiles": [{"id":"home","name":"Дом","preset":"BYPASS_LOCAL_AND_COUNTRY","bypassRu":true}]
        }"#;
        let dto = decode_backup_dto(android_json, None).unwrap();
        assert_eq!(dto.routing_profiles.len(), 1);
        assert_eq!(dto.routing_profiles[0].name, "Дом");
    }
}
