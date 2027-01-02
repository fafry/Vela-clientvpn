use crate::backup;
use crate::core_runner::CoreRunner;
use crate::diagnostics;
use crate::models::{
    now_ms, redact_secrets, AppSnapshot, AwgEditParams, DesktopServer, DesktopServerView,
    DesktopSettings, DesktopSubscription, DesktopSubscriptionView, PersistedState, ServiceStatus,
    VpnSnapshot,
};
use crate::ping::{ping_batch, ping_one};
use crate::process_list;
use crate::routing::{self, RoutingProfile};
use crate::service_client;
use crate::storage::Storage;
use crate::updater;
use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use tauri::{AppHandle, Manager, State};
use vela_core::flags::parse_subscription_headers;
use vela_core::model::ProxyProtocol;
use vela_core::parser::parse_subscription_body;

pub struct AppState {
    pub storage: Storage,
    pub data: Mutex<PersistedState>,
    pub save_lock: Mutex<()>,
    pub core: Arc<CoreRunner>,
    pub http: reqwest::Client,
}

impl AppState {
    pub fn build_snapshot(&self) -> AppSnapshot {
        let data = self.data.lock().unwrap_or_else(|e| e.into_inner());
        AppSnapshot {
            subscriptions: data
                .subscriptions
                .iter()
                .map(DesktopSubscriptionView::from)
                .collect(),
            servers: data.servers.iter().map(DesktopServerView::from).collect(),
            selected_server_id: data.selected_server_id.clone(),
            chain_exit_server_id: data.chain_exit_server_id.clone(),
            routing_profiles: if data.routing_profiles.is_empty() {
                vec![RoutingProfile::default()]
            } else {
                data.routing_profiles.clone()
            },
            active_routing_profile_id: data.active_routing_profile_id.clone(),
            settings: data.settings.clone(),
            vpn: self.core.snapshot(),
            stats: self.core.stats_snapshot(),
            logs: self.core.logs_snapshot(),
            app_version: env!("CARGO_PKG_VERSION").to_string(),
            platform: std::env::consts::OS.to_string(),
        }
    }

    pub fn save_current(&self) -> Result<(), String> {
        let _save_guard = self.save_lock.lock().unwrap_or_else(|e| e.into_inner());
        let snapshot = self.data.lock().unwrap_or_else(|e| e.into_inner()).clone();
        self.storage.save(&snapshot)
    }
}

fn validate_sub_url(raw: &str) -> Result<String, String> {
    let url = raw.trim();
    if !(url.starts_with("https://") || url.starts_with("http://")) {
        return Err("URL подписки должен начинаться с https:// или http://".to_string());
    }
    Ok(url.to_string())
}

async fn fetch_subscription(
    client: &reqwest::Client,
    url: &str,
) -> Result<(String, HashMap<String, String>), String> {
    let mut resp = client
        .get(url)
        .header(
            "User-Agent",
            format!("VelaDesktop/{}", env!("CARGO_PKG_VERSION")),
        )
        .send()
        .await
        .map_err(|e| {
            format!(
                "Ошибка загрузки подписки: {}",
                redact_secrets(&e.to_string())
            )
        })?;

    if !resp.status().is_success() {
        return Err(format!(
            "Сервер подписки вернул HTTP {}",
            resp.status().as_u16()
        ));
    }

    let mut headers_map = HashMap::new();
    for (k, v) in resp.headers().iter() {
        if let Ok(val) = v.to_str() {
            headers_map.insert(k.as_str().to_lowercase(), val.to_string());
        }
    }

    const MAX_SUB_BYTES: usize = 8 * 1024 * 1024;
    let mut raw = Vec::new();
    while let Some(chunk) = resp.chunk().await.map_err(|e| {
        format!(
            "Ошибка чтения ответа подписки: {}",
            redact_secrets(&e.to_string())
        )
    })? {
        if raw.len().saturating_add(chunk.len()) > MAX_SUB_BYTES {
            return Err("Ответ подписки превышает лимит 8 МБ".to_string());
        }
        raw.extend_from_slice(&chunk);
    }
    let body = String::from_utf8(raw)
        .map_err(|_| "Ответ подписки содержит некорректный UTF-8".to_string())?;
    Ok((body, headers_map))
}

#[tauri::command]
pub fn get_snapshot(state: State<'_, AppState>) -> AppSnapshot {
    state.build_snapshot()
}

#[tauri::command]
pub async fn get_service_status(app: AppHandle) -> Result<ServiceStatus, String> {
    let resource_dir = app.path().resource_dir().ok();
    tokio::task::spawn_blocking(move || {
        service_client::get_service_status_with_resources(resource_dir.as_deref())
    })
    .await
    .map_err(|e| format!("Ошибка проверки статуса службы: {e}"))
}

#[tauri::command]
pub async fn install_tun_service(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<ServiceStatus, String> {
    let resource_dir = app.path().resource_dir().ok();
    let result = tokio::task::spawn_blocking(move || {
        service_client::install_tun_service_with_resources(resource_dir.as_deref())
    })
    .await
    .map_err(|e| format!("Ошибка выполнения установки службы: {e}"))?;

    match result {
        Ok(status) => {
            state
                .core
                .push_log(Some(&app), "info", "service", &status.message);
            Ok(status)
        }
        Err(err) => {
            state.core.push_log(
                Some(&app),
                "error",
                "service",
                &format!("Ошибка установки службы TUN: {err}"),
            );
            Err(err)
        }
    }
}

#[tauri::command]
pub async fn uninstall_tun_service(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<ServiceStatus, String> {
    let resource_dir = app.path().resource_dir().ok();
    let result = tokio::task::spawn_blocking(move || {
        service_client::uninstall_tun_service_with_resources(resource_dir.as_deref())
    })
    .await
    .map_err(|e| format!("Ошибка выполнения удаления службы: {e}"))?;

    match result {
        Ok(status) => {
            state
                .core
                .push_log(Some(&app), "info", "service", "Служба TUN удалена");
            Ok(status)
        }
        Err(err) => {
            state.core.push_log(
                Some(&app),
                "error",
                "service",
                &format!("Ошибка удаления службы TUN: {err}"),
            );
            Err(err)
        }
    }
}

#[tauri::command]
pub async fn list_running_processes() -> Result<Vec<String>, String> {
    tokio::task::spawn_blocking(process_list::list_running_processes)
        .await
        .map_err(|e| format!("Не удалось получить список процессов: {e}"))
}

#[tauri::command]
pub async fn reset_network_emergency(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<VpnSnapshot, String> {
    state.core.stop(Some(&app)).await;
    let ks = Arc::clone(&state.core.kill_switch);
    let proxy = Arc::clone(&state.core.system_proxy);
    let _ = tokio::task::spawn_blocking(move || {
        let _ = ks.disable();
        let _ = proxy.disable();
    })
    .await;
    state.core.push_log(
        Some(&app),
        "info",
        "security",
        "Аварийный сброс выполнен: правила Kill Switch и системный прокси сняты",
    );
    Ok(state.core.snapshot())
}

#[tauri::command]
pub fn get_server_awg_params(
    state: State<'_, AppState>,
    server_id: String,
) -> Result<AwgEditParams, String> {
    let data = state.data.lock().unwrap_or_else(|e| e.into_inner());
    let srv = data
        .servers
        .iter()
        .find(|s| s.id == server_id)
        .ok_or_else(|| "Сервер не найден".to_string())?;
    if srv.protocol != ProxyProtocol::Wireguard {
        return Err(
            "Редактирование параметров доступно только для WireGuard / AmneziaWG".to_string(),
        );
    }
    Ok(AwgEditParams {
        endpoint: format!("{}:{}", srv.host, srv.port),
        mtu: srv.spec.wg_mtu,
        keepalive: srv.spec.wg_keep_alive,
        dns: srv.spec.wg_dns.join(", "),
        jc: srv.spec.wg_jc,
        jmin: srv.spec.wg_jmin,
        jmax: srv.spec.wg_jmax,
        s1: srv.spec.wg_s1,
        s2: srv.spec.wg_s2,
        h1: srv.spec.wg_h1,
        h2: srv.spec.wg_h2,
        h3: srv.spec.wg_h3,
        h4: srv.spec.wg_h4,
        has_private_key: !srv.spec.uuid_or_password.trim().is_empty(),
        has_preshared_key: srv
            .spec
            .wg_pre_shared_key
            .as_deref()
            .map(|v| !v.trim().is_empty())
            .unwrap_or(false),
        private_key: None,
        preshared_key: None,
    })
}

#[tauri::command]
pub fn reveal_server_awg_keys(
    state: State<'_, AppState>,
    server_id: String,
) -> Result<(String, Option<String>), String> {
    let data = state.data.lock().unwrap_or_else(|e| e.into_inner());
    let srv = data
        .servers
        .iter()
        .find(|s| s.id == server_id)
        .ok_or_else(|| "Сервер не найден".to_string())?;
    if srv.protocol != ProxyProtocol::Wireguard {
        return Err("Неподдерживаемый протокол".to_string());
    }
    Ok((
        srv.spec.uuid_or_password.clone(),
        srv.spec.wg_pre_shared_key.clone(),
    ))
}

#[tauri::command]
pub fn update_server_awg_params(
    state: State<'_, AppState>,
    server_id: String,
    params: AwgEditParams,
) -> Result<AppSnapshot, String> {
    let (host, port_str) = params
        .endpoint
        .trim()
        .rsplit_once(':')
        .ok_or_else(|| "Endpoint должен быть в формате host:port".to_string())?;
    let port: i32 = port_str
        .parse()
        .map_err(|_| "Порт endpoint должен быть числом 1–65535".to_string())?;
    if host.trim().is_empty() || !(1..=65535).contains(&port) {
        return Err("Некорректный endpoint host:port".to_string());
    }
    if let Some(mtu) = params.mtu {
        if !(576..=9000).contains(&mtu) {
            return Err("MTU должен быть в диапазоне 576–9000".to_string());
        }
    }

    {
        let mut data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        let srv = data
            .servers
            .iter_mut()
            .find(|s| s.id == server_id)
            .ok_or_else(|| "Сервер не найден".to_string())?;
        if srv.protocol != ProxyProtocol::Wireguard {
            return Err(
                "Редактирование параметров доступно только для WireGuard / AmneziaWG".to_string(),
            );
        }
        srv.host = host.trim().to_string();
        srv.port = port;
        srv.spec.host = srv.host.clone();
        srv.spec.port = port;
        srv.spec.wg_mtu = params.mtu;
        srv.spec.wg_keep_alive = params.keepalive;
        srv.spec.wg_dns = params
            .dns
            .split(',')
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .collect();
        srv.spec.wg_jc = params.jc;
        srv.spec.wg_jmin = params.jmin;
        srv.spec.wg_jmax = params.jmax;
        srv.spec.wg_s1 = params.s1;
        srv.spec.wg_s2 = params.s2;
        srv.spec.wg_h1 = params.h1;
        srv.spec.wg_h2 = params.h2;
        srv.spec.wg_h3 = params.h3;
        srv.spec.wg_h4 = params.h4;
        if let Some(pk) = params.private_key {
            if !pk.trim().is_empty() {
                srv.spec.uuid_or_password = pk.trim().to_string();
            }
        }
        if let Some(psk) = params.preshared_key {
            let trimmed = psk.trim().to_string();
            srv.spec.wg_pre_shared_key = if trimmed.is_empty() {
                None
            } else {
                Some(trimmed)
            };
        }
        srv.is_awg = srv.spec.wg_jc.is_some()
            || srv.spec.wg_jmin.is_some()
            || srv.spec.wg_jmax.is_some()
            || srv.spec.wg_s1.is_some()
            || srv.spec.wg_s2.is_some()
            || srv.spec.wg_h1.is_some();
        srv.display_protocol = if srv.is_awg {
            "AWG".into()
        } else {
            "WG".into()
        };
    }
    state.save_current()?;
    Ok(state.build_snapshot())
}

#[tauri::command]
pub async fn import_subscription_url(
    app: AppHandle,
    state: State<'_, AppState>,
    url: String,
    custom_name: Option<String>,
) -> Result<AppSnapshot, String> {
    let safe_url = validate_sub_url(&url)?;
    let (body, headers) = fetch_subscription(&state.http, &safe_url).await?;
    let parsed = parse_subscription_body(&body);
    if parsed.nodes.is_empty() {
        return Err("В подписке не найдено ни одного поддерживаемого сервера".to_string());
    }

    let headers_json = serde_json::to_string(&headers).unwrap_or_else(|_| "{}".to_string());
    let meta = parse_subscription_headers(&headers_json, custom_name.as_deref());
    let sub_id = uuid::Uuid::new_v4().to_string();
    let sub_name = custom_name
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .or(meta.title)
        .unwrap_or_else(|| "Подписка Vela".to_string());

    let new_servers: Vec<DesktopServer> = parsed
        .nodes
        .into_iter()
        .map(|spec| {
            DesktopServer::from_spec(uuid::Uuid::new_v4().to_string(), Some(sub_id.clone()), spec)
        })
        .collect();
    let count = new_servers.len();

    {
        let mut data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        data.subscriptions.push(DesktopSubscription {
            id: sub_id.clone(),
            name: sub_name.clone(),
            url: Some(safe_url),
            upload_bytes: meta.upload_bytes,
            download_bytes: meta.download_bytes,
            total_bytes: meta.total_bytes,
            expire_epoch_sec: meta.expire_epoch_sec,
            updated_at_ms: now_ms(),
            server_count: count,
        });
        let first_id = new_servers.first().map(|s| s.id.clone());
        data.servers.extend(new_servers);
        if data.selected_server_id.is_none() {
            data.selected_server_id = first_id;
        }
    }
    state.save_current()?;
    state.core.push_log(
        Some(&app),
        "info",
        "sub",
        &format!("Импортирована подписка «{sub_name}» ({count} серв.)"),
    );
    Ok(state.build_snapshot())
}

#[tauri::command]
pub async fn refresh_subscription(
    app: AppHandle,
    state: State<'_, AppState>,
    subscription_id: String,
) -> Result<AppSnapshot, String> {
    let (url, existing_name) = {
        let data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        let sub = data
            .subscriptions
            .iter()
            .find(|s| s.id == subscription_id)
            .ok_or_else(|| "Подписка не найдена".to_string())?;
        let url = sub
            .url
            .clone()
            .ok_or_else(|| "Эта подписка была добавлена локально и не имеет URL".to_string())?;
        (url, sub.name.clone())
    };

    let (body, headers) = fetch_subscription(&state.http, &url).await?;
    let parsed = parse_subscription_body(&body);
    if parsed.nodes.is_empty() {
        return Err("После обновления в подписке нет доступных серверов".to_string());
    }

    let headers_json = serde_json::to_string(&headers).unwrap_or_else(|_| "{}".to_string());
    let meta = parse_subscription_headers(&headers_json, Some(&existing_name));

    let new_servers: Vec<DesktopServer> = parsed
        .nodes
        .into_iter()
        .map(|spec| {
            DesktopServer::from_spec(
                uuid::Uuid::new_v4().to_string(),
                Some(subscription_id.clone()),
                spec,
            )
        })
        .collect();
    let count = new_servers.len();

    {
        let mut data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        let prev_fav_keys: Vec<(String, i32)> = data
            .servers
            .iter()
            .filter(|s| {
                s.subscription_id.as_deref() == Some(subscription_id.as_str()) && s.is_favorite
            })
            .map(|s| (s.host.clone(), s.port))
            .collect();

        data.servers
            .retain(|s| s.subscription_id.as_deref() != Some(subscription_id.as_str()));
        for mut srv in new_servers {
            if prev_fav_keys.contains(&(srv.host.clone(), srv.port)) {
                srv.is_favorite = true;
            }
            data.servers.push(srv);
        }

        if let Some(sub) = data
            .subscriptions
            .iter_mut()
            .find(|s| s.id == subscription_id)
        {
            sub.name = meta.title.unwrap_or_else(|| existing_name.clone());
            sub.upload_bytes = meta.upload_bytes;
            sub.download_bytes = meta.download_bytes;
            sub.total_bytes = meta.total_bytes;
            sub.expire_epoch_sec = meta.expire_epoch_sec;
            sub.updated_at_ms = now_ms();
            sub.server_count = count;
        }

        let selected_valid = data
            .selected_server_id
            .as_ref()
            .map(|id| data.servers.iter().any(|s| &s.id == id))
            .unwrap_or(false);
        if !selected_valid {
            data.selected_server_id = data.servers.first().map(|s| s.id.clone());
        }
        let chain_valid = data
            .chain_exit_server_id
            .as_ref()
            .map(|id| data.servers.iter().any(|s| &s.id == id))
            .unwrap_or(true);
        if !chain_valid {
            data.chain_exit_server_id = None;
        }
    }

    state.save_current()?;
    state.core.push_log(
        Some(&app),
        "info",
        "sub",
        &format!("Подписка «{existing_name}» обновлена ({count} серв.)"),
    );
    Ok(state.build_snapshot())
}

#[tauri::command]
pub fn import_raw_text(
    app: AppHandle,
    state: State<'_, AppState>,
    raw_text: String,
    source_label: Option<String>,
) -> Result<AppSnapshot, String> {
    let trimmed = raw_text.trim();
    if trimmed.is_empty() {
        return Err("Вставленный текст пуст".to_string());
    }
    let parsed = parse_subscription_body(trimmed);
    if parsed.nodes.is_empty() {
        return Err("Не удалось распознать URI / JSON / WireGuard .conf".to_string());
    }

    let label = source_label
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "Локальный импорт".to_string());

    let added = parsed.nodes.len();
    {
        let mut data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        let sub_id = if added > 1 {
            let id = uuid::Uuid::new_v4().to_string();
            data.subscriptions.push(DesktopSubscription {
                id: id.clone(),
                name: label.clone(),
                url: None,
                upload_bytes: 0,
                download_bytes: 0,
                total_bytes: 0,
                expire_epoch_sec: 0,
                updated_at_ms: now_ms(),
                server_count: added,
            });
            Some(id)
        } else {
            None
        };

        let mut first_id = None;
        for spec in parsed.nodes {
            let id = uuid::Uuid::new_v4().to_string();
            if first_id.is_none() {
                first_id = Some(id.clone());
            }
            data.servers
                .push(DesktopServer::from_spec(id, sub_id.clone(), spec));
        }
        if data.selected_server_id.is_none() {
            data.selected_server_id = first_id;
        }
    }

    state.save_current()?;
    state.core.push_log(
        Some(&app),
        "info",
        "import",
        &format!(
            "Добавлено серверов из «{label}»: {added} (формат: {})",
            parsed.detected_format
        ),
    );
    Ok(state.build_snapshot())
}

#[tauri::command]
pub fn select_server(state: State<'_, AppState>, server_id: String) -> Result<AppSnapshot, String> {
    {
        let mut data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        if !data.servers.iter().any(|s| s.id == server_id) {
            return Err("Сервер не найден".to_string());
        }
        data.selected_server_id = Some(server_id);
    }
    state.save_current()?;
    Ok(state.build_snapshot())
}

#[tauri::command]
pub fn set_chain_server(
    state: State<'_, AppState>,
    server_id: Option<String>,
) -> Result<AppSnapshot, String> {
    {
        let mut data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(ref id) = server_id {
            if !data.servers.iter().any(|s| &s.id == id) {
                return Err("Сервер выхода не найден".to_string());
            }
        }
        data.chain_exit_server_id = server_id;
    }
    state.save_current()?;
    Ok(state.build_snapshot())
}

#[tauri::command]
pub fn toggle_favorite(
    state: State<'_, AppState>,
    server_id: String,
) -> Result<AppSnapshot, String> {
    {
        let mut data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        let srv = data
            .servers
            .iter_mut()
            .find(|s| s.id == server_id)
            .ok_or_else(|| "Сервер не найден".to_string())?;
        srv.is_favorite = !srv.is_favorite;
    }
    state.save_current()?;
    Ok(state.build_snapshot())
}

#[tauri::command]
pub fn update_server_name(
    state: State<'_, AppState>,
    server_id: String,
    name: String,
) -> Result<AppSnapshot, String> {
    let trimmed = name.trim();
    if trimmed.is_empty() {
        return Err("Имя сервера не может быть пустым".to_string());
    }
    {
        let mut data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        let srv = data
            .servers
            .iter_mut()
            .find(|s| s.id == server_id)
            .ok_or_else(|| "Сервер не найден".to_string())?;
        srv.name = trimmed.to_string();
        srv.spec.name = trimmed.to_string();
    }
    state.save_current()?;
    Ok(state.build_snapshot())
}

#[tauri::command]
pub fn delete_server(state: State<'_, AppState>, server_id: String) -> Result<AppSnapshot, String> {
    {
        let mut data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        let removed_sub_id = data
            .servers
            .iter()
            .find(|s| s.id == server_id)
            .and_then(|s| s.subscription_id.clone());
        data.servers.retain(|s| s.id != server_id);
        if let Some(sub_id) = removed_sub_id {
            let new_count = data
                .servers
                .iter()
                .filter(|s| s.subscription_id.as_deref() == Some(sub_id.as_str()))
                .count();
            if let Some(sub) = data.subscriptions.iter_mut().find(|s| s.id == sub_id) {
                sub.server_count = new_count;
            }
        }
        if data.selected_server_id.as_deref() == Some(server_id.as_str()) {
            data.selected_server_id = data.servers.first().map(|s| s.id.clone());
        }
        if data.chain_exit_server_id.as_deref() == Some(server_id.as_str()) {
            data.chain_exit_server_id = None;
        }
    }
    state.save_current()?;
    Ok(state.build_snapshot())
}

#[tauri::command]
pub fn delete_subscription(
    state: State<'_, AppState>,
    subscription_id: String,
) -> Result<AppSnapshot, String> {
    {
        let mut data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        data.subscriptions.retain(|s| s.id != subscription_id);
        data.servers
            .retain(|s| s.subscription_id.as_deref() != Some(subscription_id.as_str()));
        let selected_ok = data
            .selected_server_id
            .as_ref()
            .map(|id| data.servers.iter().any(|s| &s.id == id))
            .unwrap_or(false);
        if !selected_ok {
            data.selected_server_id = data.servers.first().map(|s| s.id.clone());
        }
        let chain_ok = data
            .chain_exit_server_id
            .as_ref()
            .map(|id| data.servers.iter().any(|s| &s.id == id))
            .unwrap_or(true);
        if !chain_ok {
            data.chain_exit_server_id = None;
        }
    }
    state.save_current()?;
    Ok(state.build_snapshot())
}

#[tauri::command]
pub async fn connect_vpn(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<VpnSnapshot, String> {
    let (server, chain_exit, settings, active_profile) = {
        let data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        let selected_id = data
            .selected_server_id
            .clone()
            .ok_or_else(|| "Сначала выберите сервер".to_string())?;
        let srv = data
            .servers
            .iter()
            .find(|s| s.id == selected_id)
            .cloned()
            .ok_or_else(|| "Выбранный сервер не найден".to_string())?;
        let exit = data
            .chain_exit_server_id
            .as_ref()
            .and_then(|id| data.servers.iter().find(|s| &s.id == id).cloned());
        let prof = data
            .active_routing_profile_id
            .as_ref()
            .and_then(|id| data.routing_profiles.iter().find(|p| &p.id == id).cloned());
        (srv, exit, data.settings.clone(), prof)
    };
    state
        .core
        .start(
            Some(&app),
            &server,
            chain_exit.as_ref(),
            &settings,
            active_profile.as_ref(),
        )
        .await
}

#[tauri::command]
pub fn set_active_routing_profile(
    state: State<'_, AppState>,
    profile_id: String,
    template_kind: Option<String>,
) -> Result<AppSnapshot, String> {
    {
        let mut data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        if !data.routing_profiles.iter().any(|p| p.id == profile_id) {
            let tpl = template_kind.as_deref().unwrap_or(&profile_id);
            data.routing_profiles.push(RoutingProfile::template(tpl));
        }
        data.active_routing_profile_id = Some(profile_id);
    }
    state.save_current()?;
    Ok(state.build_snapshot())
}

#[tauri::command]
pub fn export_routing_profile_uri(
    state: State<'_, AppState>,
    profile_id: String,
) -> Result<String, String> {
    let data = state.data.lock().unwrap_or_else(|e| e.into_inner());
    let prof = data
        .routing_profiles
        .iter()
        .find(|p| p.id == profile_id)
        .cloned()
        .unwrap_or_else(|| RoutingProfile::template(&profile_id));
    routing::encode_profile_uri(&prof)
}

#[tauri::command]
pub fn preview_routing_profile(raw_input: String) -> Result<RoutingProfile, String> {
    routing::decode_profile(&raw_input)
}

#[tauri::command]
pub fn import_routing_profile(
    app: AppHandle,
    state: State<'_, AppState>,
    raw_input: String,
) -> Result<AppSnapshot, String> {
    let profile = routing::decode_profile(&raw_input)?;
    let name = profile.name.clone();
    {
        let mut data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        data.active_routing_profile_id = Some(profile.id.clone());
        data.routing_profiles.push(profile);
    }
    state.save_current()?;
    state.core.push_log(
        Some(&app),
        "info",
        "routing",
        &format!("Импортирован профиль маршрутизации «{name}»"),
    );
    Ok(state.build_snapshot())
}

#[tauri::command]
pub async fn export_backup_json(
    state: State<'_, AppState>,
    include_subscription_urls: bool,
    password: Option<String>,
) -> Result<String, String> {
    let data = state.data.lock().unwrap_or_else(|e| e.into_inner()).clone();
    tokio::task::spawn_blocking(move || {
        backup::export_backup_from_state(&data, include_subscription_urls, password.as_deref())
    })
    .await
    .map_err(|e| format!("Ошибка фонового экспорта резервной копии: {e}"))?
}

#[tauri::command]
pub async fn import_backup_json(
    app: AppHandle,
    state: State<'_, AppState>,
    raw_json: String,
    password: Option<String>,
) -> Result<(AppSnapshot, backup::BackupImportSummary), String> {
    if raw_json.len() > 24 * 1024 * 1024 {
        return Err("Файл резервной копии превышает допустимый размер (24 МБ)".to_string());
    }
    let dto = tokio::task::spawn_blocking(move || {
        backup::decode_backup_dto(&raw_json, password.as_deref())
    })
    .await
    .map_err(|e| format!("Ошибка фонового импорта резервной копии: {e}"))??;
    let summary = {
        let mut data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        backup::apply_backup_to_state(&mut data, dto)
    };
    state.save_current()?;
    state.core.push_log(
        Some(&app),
        "info",
        "backup",
        &format!(
            "Восстановлено из копии: подписок {}, узлов {}, профилей {}",
            summary.subscriptions_restored,
            summary.manual_nodes_restored,
            summary.routing_profiles_restored
        ),
    );
    Ok((state.build_snapshot(), summary))
}

#[tauri::command]
pub fn is_backup_encrypted(raw_json: String) -> bool {
    if raw_json.len() > 24 * 1024 * 1024 {
        return false;
    }
    backup::is_encrypted_backup(&raw_json)
}

#[tauri::command]
pub async fn run_network_diagnostics(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<diagnostics::DiagnosticsSnapshot, String> {
    let vpn = state.core.snapshot();
    let resource_dir = app.path().resource_dir().ok();
    let svc = tokio::task::spawn_blocking(move || {
        service_client::get_service_status_with_resources(resource_dir.as_deref())
    })
    .await
    .map_err(|e| format!("Ошибка проверки статуса службы: {e}"))?;
    let logs = state.core.logs_snapshot();
    let profile_name = {
        let data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        data.active_routing_profile_id
            .as_ref()
            .and_then(|id| {
                data.routing_profiles
                    .iter()
                    .find(|p| &p.id == id)
                    .map(|p| p.name.clone())
            })
            .unwrap_or_else(|| routing::DEFAULT_PROFILE_NAME.to_string())
    };
    Ok(diagnostics::run_network_diagnostics(&vpn, &svc, &profile_name, &logs).await)
}

#[tauri::command]
pub async fn check_desktop_update(
    state: State<'_, AppState>,
) -> Result<updater::DesktopUpdateInfo, String> {
    updater::check_desktop_update(&state.http).await
}

#[tauri::command]
pub async fn disconnect_vpn(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<VpnSnapshot, String> {
    state.core.stop(Some(&app)).await;
    Ok(state.core.snapshot())
}

#[tauri::command]
pub async fn toggle_pause(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<VpnSnapshot, String> {
    state.core.toggle_pause(Some(&app)).await
}

#[tauri::command]
pub async fn ping_server(
    state: State<'_, AppState>,
    server_id: String,
) -> Result<AppSnapshot, String> {
    let (server, url, timeout) = {
        let data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        let srv = data
            .servers
            .iter()
            .find(|s| s.id == server_id)
            .cloned()
            .ok_or_else(|| "Сервер не найден".to_string())?;
        (
            srv,
            data.settings.ping_url.clone(),
            data.settings.ping_timeout_ms,
        )
    };
    let (rtt, ts) = ping_one(&state.storage, &server, &url, timeout).await;
    {
        let mut data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(s) = data.servers.iter_mut().find(|s| s.id == server_id) {
            s.latency_ms = rtt;
            s.last_ping_at_ms = Some(ts);
        }
    }
    state.save_current()?;
    Ok(state.build_snapshot())
}

#[tauri::command]
pub async fn ping_servers(
    app: AppHandle,
    state: State<'_, AppState>,
    subscription_id: Option<String>,
) -> Result<AppSnapshot, String> {
    let (targets, url, timeout) = {
        let data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        let list: Vec<DesktopServer> = data
            .servers
            .iter()
            .filter(|s| {
                subscription_id
                    .as_deref()
                    .map(|id| s.subscription_id.as_deref() == Some(id))
                    .unwrap_or(true)
            })
            .cloned()
            .collect();
        (
            list,
            data.settings.ping_url.clone(),
            data.settings.ping_timeout_ms,
        )
    };

    if targets.is_empty() {
        return Ok(state.build_snapshot());
    }
    let count = targets.len();
    state.core.push_log(
        Some(&app),
        "info",
        "ping",
        &format!("Запуск пинга ({count} серв., до 4 потоков)"),
    );

    let results = ping_batch(state.storage.clone(), targets, url, timeout).await;
    {
        let mut data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        for s in data.servers.iter_mut() {
            if let Some(&(rtt, ts)) = results.get(&s.id) {
                s.latency_ms = rtt;
                s.last_ping_at_ms = Some(ts);
            }
        }
    }
    state.save_current()?;
    state
        .core
        .push_log(Some(&app), "info", "ping", "Проверка задержки завершена");
    Ok(state.build_snapshot())
}

#[tauri::command]
pub fn get_logs(state: State<'_, AppState>) -> Vec<crate::models::LogEntry> {
    state.core.logs_snapshot()
}

#[tauri::command]
pub fn clear_logs(state: State<'_, AppState>) {
    state.core.clear_logs();
}

#[tauri::command]
pub fn export_logs_text(state: State<'_, AppState>) -> String {
    state
        .core
        .logs_snapshot()
        .into_iter()
        .map(|l| {
            format!(
                "[{}] [{}] [{}] {}",
                l.ts,
                l.level.to_uppercase(),
                l.source,
                l.message
            )
        })
        .collect::<Vec<_>>()
        .join("\n")
}

#[tauri::command]
pub fn update_settings(
    state: State<'_, AppState>,
    settings: DesktopSettings,
) -> Result<AppSnapshot, String> {
    if settings.proxy_port < 1024 || settings.proxy_port >= 65535 {
        return Err("Порт локального прокси должен быть в диапазоне 1024–65534".to_string());
    }
    {
        let mut data = state.data.lock().unwrap_or_else(|e| e.into_inner());
        data.settings = settings;
    }
    state.save_current()?;
    Ok(state.build_snapshot())
}
