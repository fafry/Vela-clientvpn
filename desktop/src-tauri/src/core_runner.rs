use crate::kill_switch::KillSwitchManager;
use crate::models::{
    now_ms, push_stats_history, redact_secrets, DesktopServer, DesktopSettings, LogEntry,
    NetworkMode, TrafficStats, VpnSnapshot, VpnState,
};
use crate::service_client::{self, IpcRequest};
use crate::storage::{write_private_file, Storage};
use crate::system_proxy::SystemProxyManager;
use serde::Deserialize;
use std::collections::VecDeque;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::{Arc, Mutex};
use tauri::{AppHandle, Emitter};
use tokio::io::{AsyncBufReadExt, BufReader};
use tokio::process::{Child, ChildStdin, Command};
use vela_core::config::{build_xray_chain_config, build_xray_config};
use vela_core::model::{ProxyProtocol, XrayBuildOptionsDto};

const MAX_LOG_ENTRIES: usize = 1000;

#[derive(Deserialize)]
struct DaemonMessage {
    #[serde(rename = "type")]
    msg_type: Option<String>,
    ts: Option<i64>,
    level: Option<String>,
    message: Option<String>,
    state: Option<String>,
    version: Option<String>,
    error: Option<String>,
    #[serde(rename = "rxBytes")]
    rx_bytes: Option<u64>,
    #[serde(rename = "txBytes")]
    tx_bytes: Option<u64>,
    #[serde(rename = "rxBps")]
    rx_bps: Option<u64>,
    #[serde(rename = "txBps")]
    tx_bps: Option<u64>,
}

#[cfg(windows)]
mod job {
    use std::ptr;
    use windows_sys::Win32::Foundation::{CloseHandle, HANDLE};
    use windows_sys::Win32::System::JobObjects::{
        AssignProcessToJobObject, CreateJobObjectW, JobObjectExtendedLimitInformation,
        SetInformationJobObject, JOBOBJECT_EXTENDED_LIMIT_INFORMATION,
        JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE,
    };
    use windows_sys::Win32::System::Threading::{
        OpenProcess, PROCESS_SET_QUOTA, PROCESS_TERMINATE,
    };

    pub struct KillOnCloseJob(HANDLE);

    unsafe impl Send for KillOnCloseJob {}
    unsafe impl Sync for KillOnCloseJob {}

    impl KillOnCloseJob {
        pub fn attach_pid(pid: u32) -> Result<Self, String> {
            unsafe {
                let job = CreateJobObjectW(ptr::null(), ptr::null());
                if job.is_null() {
                    return Err("CreateJobObjectW failed".to_string());
                }

                let mut info: JOBOBJECT_EXTENDED_LIMIT_INFORMATION = std::mem::zeroed();
                info.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;

                let ok = SetInformationJobObject(
                    job,
                    JobObjectExtendedLimitInformation,
                    (&info as *const JOBOBJECT_EXTENDED_LIMIT_INFORMATION).cast(),
                    std::mem::size_of::<JOBOBJECT_EXTENDED_LIMIT_INFORMATION>() as u32,
                );
                if ok == 0 {
                    let _ = CloseHandle(job);
                    return Err("SetInformationJobObject failed".to_string());
                }

                let proc_handle = OpenProcess(PROCESS_SET_QUOTA | PROCESS_TERMINATE, 0, pid);
                if proc_handle.is_null() {
                    let _ = CloseHandle(job);
                    return Err(format!("OpenProcess({pid}) failed"));
                }

                let assigned = AssignProcessToJobObject(job, proc_handle);
                let _ = CloseHandle(proc_handle);
                if assigned == 0 {
                    let _ = CloseHandle(job);
                    return Err("AssignProcessToJobObject failed".to_string());
                }

                Ok(Self(job))
            }
        }
    }

    impl Drop for KillOnCloseJob {
        fn drop(&mut self) {
            unsafe {
                let _ = CloseHandle(self.0);
            }
        }
    }
}

struct RunningProcess {
    child: Child,
    stdin: Option<ChildStdin>,
    config_path: PathBuf,
    #[cfg(windows)]
    _job: Option<job::KillOnCloseJob>,
}

pub struct LogBuffer {
    next_id: u64,
    entries: VecDeque<LogEntry>,
}

impl Default for LogBuffer {
    fn default() -> Self {
        Self {
            next_id: 1,
            entries: VecDeque::with_capacity(256),
        }
    }
}

impl LogBuffer {
    pub fn push(&mut self, level: &str, source: &str, message: &str, ts: Option<i64>) -> LogEntry {
        let entry = LogEntry {
            id: self.next_id,
            ts: ts.unwrap_or_else(now_ms),
            level: level.to_lowercase(),
            source: source.to_string(),
            message: redact_secrets(message),
        };
        self.next_id += 1;
        if self.entries.len() >= MAX_LOG_ENTRIES {
            self.entries.pop_front();
        }
        self.entries.push_back(entry.clone());
        entry
    }

    pub fn snapshot(&self) -> Vec<LogEntry> {
        self.entries.iter().cloned().collect()
    }

    pub fn clear(&mut self) {
        self.entries.clear();
    }
}

#[derive(Default)]
struct StatsState {
    rx_bytes: u64,
    tx_bytes: u64,
    rx_bps: u64,
    tx_bps: u64,
    history: VecDeque<u64>,
}

impl StatsState {
    fn to_dto(&self) -> TrafficStats {
        TrafficStats {
            rx_bytes: self.rx_bytes,
            tx_bytes: self.tx_bytes,
            rx_bps: self.rx_bps,
            tx_bps: self.tx_bps,
            history_rx_bps: self.history.iter().copied().collect(),
        }
    }

    fn update(&mut self, rx: u64, tx: u64, rx_bps: u64, tx_bps: u64) -> TrafficStats {
        self.rx_bytes = rx;
        self.tx_bytes = tx;
        self.rx_bps = rx_bps;
        self.tx_bps = tx_bps;
        push_stats_history(&mut self.history, rx_bps);
        self.to_dto()
    }

    fn reset(&mut self) {
        *self = Self::default();
    }
}

pub struct CoreRunner {
    storage: Storage,
    pub system_proxy: Arc<SystemProxyManager>,
    pub kill_switch: Arc<KillSwitchManager>,
    op_mu: tokio::sync::Mutex<()>,
    process: tokio::sync::Mutex<Option<RunningProcess>>,
    snapshot: Arc<Mutex<VpnSnapshot>>,
    stats: Arc<Mutex<StatsState>>,
    logs: Arc<Mutex<LogBuffer>>,
    run_generation: Arc<Mutex<u64>>,
    using_service_ipc: Arc<Mutex<bool>>,
}

impl CoreRunner {
    pub fn new(storage: Storage, system_proxy: Arc<SystemProxyManager>) -> Self {
        let ks = Arc::new(KillSwitchManager::new(storage.app_data_dir().to_path_buf()));
        Self {
            storage,
            system_proxy,
            kill_switch: ks,
            op_mu: tokio::sync::Mutex::new(()),
            process: tokio::sync::Mutex::new(None),
            snapshot: Arc::new(Mutex::new(VpnSnapshot::default())),
            stats: Arc::new(Mutex::new(StatsState::default())),
            logs: Arc::new(Mutex::new(LogBuffer::default())),
            run_generation: Arc::new(Mutex::new(0)),
            using_service_ipc: Arc::new(Mutex::new(false)),
        }
    }

    pub fn snapshot(&self) -> VpnSnapshot {
        self.snapshot
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }

    pub fn stats_snapshot(&self) -> TrafficStats {
        self.stats
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .to_dto()
    }

    pub fn logs_snapshot(&self) -> Vec<LogEntry> {
        self.logs
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .snapshot()
    }

    pub fn clear_logs(&self) {
        self.logs.lock().unwrap_or_else(|e| e.into_inner()).clear();
    }

    pub fn push_log(&self, app: Option<&AppHandle>, level: &str, source: &str, message: &str) {
        let entry = self
            .logs
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .push(level, source, message, None);
        if let Some(handle) = app {
            let _ = handle.emit("vela://log", &entry);
        }
    }

    fn emit_status(&self, app: Option<&AppHandle>) {
        let snap = self.snapshot();
        if let Some(handle) = app {
            let _ = handle.emit("vela://status", &snap);
        }
    }

    fn emit_stats(&self, app: Option<&AppHandle>) {
        let st = self.stats_snapshot();
        if let Some(handle) = app {
            let _ = handle.emit("vela://stats", &st);
        }
    }

    pub fn build_payload(
        server: &DesktopServer,
        chain_exit: Option<&DesktopServer>,
        settings: &DesktopSettings,
        active_profile: Option<&crate::routing::RoutingProfile>,
    ) -> Result<(String, &'static str, &'static str, String), String> {
        let is_wg = matches!(server.protocol, ProxyProtocol::Wireguard);
        let (effective_preset, custom_rules, bypass_cc) = match active_profile {
            Some(p) => (
                p.effective_xray_preset(),
                p.to_rule_dtos(),
                p.bypass_country_code.clone(),
            ),
            None => (
                settings.routing_preset.clone(),
                Vec::new(),
                "ru".to_string(),
            ),
        };
        match settings.network_mode {
            NetworkMode::SystemProxy => {
                if is_wg {
                    return Err("WireGuard / AmneziaWG требует TUN-режим. Переключите режим сети в Настройках на «TUN-режим».".to_string());
                }
                let socks_port = settings.proxy_port as i32;
                let http_port = settings.proxy_port.saturating_add(1) as i32;
                let options = XrayBuildOptionsDto {
                    socks_port,
                    http_port,
                    enable_socks_inbound: true,
                    enable_http_inbound: true,
                    preset: effective_preset,
                    bypass_country_code: bypass_cc,
                    custom_rules,
                    dns_preset: settings.dns_preset.clone(),
                    geo_files_available: false,
                    ..Default::default()
                };
                let cfg = if let Some(exit) = chain_exit {
                    if !matches!(exit.protocol, ProxyProtocol::Wireguard) && exit.id != server.id {
                        build_xray_chain_config(&server.spec, &exit.spec, &options)?
                    } else {
                        build_xray_config(&server.spec, &options)?
                    }
                } else {
                    build_xray_config(&server.spec, &options)?
                };
                Ok((cfg, "proxy", "xray", "Системный прокси".to_string()))
            }
            NetworkMode::Tun => {
                if is_wg {
                    let cfg = server.build_awg_json()?;
                    Ok((
                        cfg,
                        "tun",
                        "amneziawg",
                        "TUN · AmneziaWG (Direct L3)".to_string(),
                    ))
                } else {
                    let options = XrayBuildOptionsDto {
                        enable_socks_inbound: false,
                        enable_http_inbound: false,
                        preset: effective_preset,
                        bypass_country_code: bypass_cc,
                        custom_rules,
                        dns_preset: settings.dns_preset.clone(),
                        geo_files_available: false,
                        ..Default::default()
                    };
                    let raw_cfg = if let Some(exit) = chain_exit {
                        if !matches!(exit.protocol, ProxyProtocol::Wireguard)
                            && exit.id != server.id
                        {
                            build_xray_chain_config(&server.spec, &exit.spec, &options)?
                        } else {
                            build_xray_config(&server.spec, &options)?
                        }
                    } else {
                        build_xray_config(&server.spec, &options)?
                    };
                    // Attach velaDesktop metadata (stripped before core.StartInstance inside daemon).
                    let mut root: serde_json::Value = serde_json::from_str(&raw_cfg)
                        .map_err(|e| format!("invalid xray config json: {e}"))?;
                    if let Some(obj) = root.as_object_mut() {
                        obj.insert(
                            "velaDesktop".to_string(),
                            serde_json::json!({
                                "splitTunnelEnabled": settings.split_tunnel_enabled,
                                "splitTunnelMode": match settings.split_tunnel_mode {
                                    crate::models::SplitTunnelMode::AllExcept => "AllExcept",
                                    crate::models::SplitTunnelMode::OnlySelected => "OnlySelected",
                                },
                                "splitTunnelApps": settings.split_tunnel_apps,
                                "killSwitchEnabled": settings.kill_switch_enabled,
                                "dnsPreset": settings.dns_preset,
                            }),
                        );
                    }
                    let cfg = serde_json::to_string(&root)
                        .map_err(|e| format!("encode xray tun json: {e}"))?;
                    Ok((cfg, "tun", "xray", "TUN · Xray".to_string()))
                }
            }
        }
    }

    pub fn daemon_binary_names() -> &'static [&'static str] {
        #[cfg(windows)]
        {
            &[
                "vela-desktop-daemon.exe",
                "vela-desktop-daemon-x86_64-pc-windows-msvc.exe",
                "vela-desktop-daemon-x86_64-pc-windows-gnu.exe",
            ]
        }
        #[cfg(not(windows))]
        {
            &[
                "vela-desktop-daemon",
                "vela-desktop-daemon-x86_64-unknown-linux-gnu",
                "vela-desktop-daemon-aarch64-unknown-linux-gnu",
            ]
        }
    }

    pub fn build_daemon_candidates(
        exe_path: Option<&Path>,
        resource_dir: Option<&Path>,
        names: &[&str],
    ) -> Vec<PathBuf> {
        let mut candidates: Vec<PathBuf> = Vec::new();

        if let Some(exe) = exe_path {
            if let Some(parent) = exe.parent() {
                for name in names {
                    candidates.push(parent.join(name));
                    candidates.push(parent.join("binaries").join(name));
                }
            }
        }

        if let Some(res_dir) = resource_dir {
            for name in names {
                candidates.push(res_dir.join(name));
                candidates.push(res_dir.join("binaries").join(name));
            }
        }

        if let Some(exe) = exe_path {
            if let Some(p2) = exe
                .parent()
                .and_then(|p| p.parent())
                .and_then(|p| p.parent())
            {
                for name in names {
                    candidates.push(p2.join("binaries").join(name));
                }
            }
        }

        #[cfg(debug_assertions)]
        for name in names {
            candidates.push(Path::new("binaries").join(name));
            candidates.push(Path::new("src-tauri").join("binaries").join(name));
        }

        candidates
    }

    pub fn resolve_daemon_binary_with_resources(resource_dir: Option<&Path>) -> Option<PathBuf> {
        let exe = std::env::current_exe().ok();
        let candidates =
            Self::build_daemon_candidates(exe.as_deref(), resource_dir, Self::daemon_binary_names());
        candidates.into_iter().find(|p| p.is_file())
    }

    pub fn resolve_daemon_binary() -> Option<PathBuf> {
        Self::resolve_daemon_binary_with_resources(None)
    }

    pub async fn start(
        &self,
        app: Option<&AppHandle>,
        server: &DesktopServer,
        chain_exit: Option<&DesktopServer>,
        settings: &DesktopSettings,
        active_profile: Option<&crate::routing::RoutingProfile>,
    ) -> Result<VpnSnapshot, String> {
        let _op_guard = self.op_mu.lock().await;
        self.stop_inner(app).await;

        let (config_json, mode_arg, proto_arg, mode_label) =
            Self::build_payload(server, chain_exit, settings, active_profile)?;

        let is_tun = settings.network_mode == NetworkMode::Tun;
        let socks_port = settings.proxy_port;
        let http_port = settings.proxy_port.saturating_add(1);

        let generation = {
            let mut g = self
                .run_generation
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            *g += 1;
            *g
        };

        self.stats.lock().unwrap_or_else(|e| e.into_inner()).reset();
        self.emit_stats(app);

        {
            let mut snap = self.snapshot.lock().unwrap_or_else(|e| e.into_inner());
            snap.state = VpnState::Connecting;
            snap.active_server_id = Some(server.id.clone());
            snap.active_mode_label = Some(mode_label.clone());
            snap.active_network_mode = Some(settings.network_mode);
            snap.active_socks_port = if is_tun { None } else { Some(socks_port) };
            snap.active_http_port = if is_tun { None } else { Some(http_port) };
            snap.last_error = None;
            snap.connected_since_ms = None;
            snap.using_service_ipc = false;
            snap.kill_switch_applied = false;
        }
        self.emit_status(app);
        self.push_log(
            app,
            "info",
            "core",
            &format!("Запуск «{}» ({mode_label})", server.name),
        );

        // In TUN mode, prefer the privileged background IPC service (no UAC prompt!).
        if is_tun {
            let svc_status = service_client::get_service_status();
            if svc_status.ipc_reachable {
                let req = IpcRequest {
                    id: "start",
                    method: "start",
                    mode: Some(mode_arg),
                    protocol: Some(proto_arg),
                    config: Some(&config_json),
                    kill_switch: Some(settings.kill_switch_enabled),
                };
                match service_client::send_ipc(&req) {
                    Ok(resp) if resp.ok => {
                        if *self
                            .run_generation
                            .lock()
                            .unwrap_or_else(|e| e.into_inner())
                            != generation
                        {
                            let _ = service_client::send_ipc(&IpcRequest {
                                id: "stop-stale",
                                method: "stop",
                                mode: None,
                                protocol: None,
                                config: None,
                                kill_switch: None,
                            });
                            return Err("Запуск отменён".to_string());
                        }
                        *self
                            .using_service_ipc
                            .lock()
                            .unwrap_or_else(|e| e.into_inner()) = true;
                        let mut ks_applied = resp.kill_switch_applied.unwrap_or(false);
                        if settings.kill_switch_enabled {
                            if ks_applied {
                                self.push_log(app, "info", "security", "Kill Switch активирован привилегированной службой");
                            } else if self.kill_switch.enable(Some(&server.host)).is_ok() {
                                ks_applied = true;
                                self.push_log(app, "info", "security", "Kill Switch активирован");
                            } else {
                                self.push_log(
                                    app,
                                    "warning",
                                    "security",
                                    "Не удалось включить Kill Switch (проверьте версию/права службы)",
                                );
                            }
                        }

                        // Poll IPC stats once per second while active (off the async runtime workers).
                        let stats_arc = Arc::clone(&self.stats);
                        let snapshot_arc = Arc::clone(&self.snapshot);
                        let logs_arc = Arc::clone(&self.logs);
                        let run_gen = Arc::clone(&self.run_generation);
                        let using_ipc_arc = Arc::clone(&self.using_service_ipc);
                        let ks_arc = Arc::clone(&self.kill_switch);
                        let app_opt = app.cloned();
                        tokio::spawn(async move {
                            let mut ticker =
                                tokio::time::interval(std::time::Duration::from_secs(1));
                            let mut consecutive_failures = 0u8;
                            loop {
                                ticker.tick().await;
                                if *run_gen.lock().unwrap_or_else(|e| e.into_inner()) != generation
                                {
                                    break;
                                }
                                let resp = tokio::task::spawn_blocking(|| {
                                    service_client::send_ipc(&IpcRequest {
                                        id: "stats",
                                        method: "stats",
                                        mode: None,
                                        protocol: None,
                                        config: None,
                                        kill_switch: None,
                                    })
                                })
                                .await;
                                if *run_gen.lock().unwrap_or_else(|e| e.into_inner()) != generation
                                {
                                    break;
                                }
                                match resp {
                                    Ok(Ok(r)) if r.ok && r.running != Some(false) => {
                                        consecutive_failures = 0;
                                        let dto = stats_arc
                                            .lock()
                                            .unwrap_or_else(|e| e.into_inner())
                                            .update(
                                                r.rx_bytes.unwrap_or(0),
                                                r.tx_bytes.unwrap_or(0),
                                                r.rx_bps.unwrap_or(0),
                                                r.tx_bps.unwrap_or(0),
                                            );
                                        if let Some(ref h) = app_opt {
                                            let _ = h.emit("vela://stats", &dto);
                                        }
                                    }
                                    Ok(Ok(r)) if r.ok && r.running == Some(false) => {
                                        *using_ipc_arc.lock().unwrap_or_else(|e| e.into_inner()) =
                                            false;
                                        let _ = ks_arc.disable();
                                        let cloned = {
                                            let mut s = snapshot_arc
                                                .lock()
                                                .unwrap_or_else(|e| e.into_inner());
                                            s.state = VpnState::Disconnected;
                                            s.connected_since_ms = None;
                                            s.using_service_ipc = false;
                                            s.kill_switch_applied = false;
                                            s.clone()
                                        };
                                        let entry = logs_arc
                                            .lock()
                                            .unwrap_or_else(|e| e.into_inner())
                                            .push(
                                                "warning",
                                                "service",
                                                "TUN-сессия в службе была остановлена",
                                                None,
                                            );
                                        if let Some(ref h) = app_opt {
                                            let _ = h.emit("vela://log", &entry);
                                            let _ = h.emit("vela://status", &cloned);
                                        }
                                        break;
                                    }
                                    _ => {
                                        consecutive_failures = consecutive_failures.saturating_add(1);
                                        if consecutive_failures >= 3 {
                                            *using_ipc_arc
                                                .lock()
                                                .unwrap_or_else(|e| e.into_inner()) = false;
                                            let _ = ks_arc.disable();
                                            let cloned = {
                                                let mut s = snapshot_arc
                                                    .lock()
                                                    .unwrap_or_else(|e| e.into_inner());
                                                s.state = VpnState::Error;
                                                s.connected_since_ms = None;
                                                s.using_service_ipc = false;
                                                s.kill_switch_applied = false;
                                                s.last_error = Some(
                                                    "Потеряна связь со службой VelaVpnService"
                                                        .to_string(),
                                                );
                                                s.clone()
                                            };
                                            let entry = logs_arc
                                                .lock()
                                                .unwrap_or_else(|e| e.into_inner())
                                                .push(
                                                    "error",
                                                    "service",
                                                    "Потеряна связь со службой VelaVpnService",
                                                    None,
                                                );
                                            if let Some(ref h) = app_opt {
                                                let _ = h.emit("vela://log", &entry);
                                                let _ = h.emit("vela://status", &cloned);
                                            }
                                            break;
                                        }
                                    }
                                }
                            }
                        });

                        let snap = {
                            let mut s = self.snapshot.lock().unwrap_or_else(|e| e.into_inner());
                            s.state = VpnState::Connected;
                            s.connected_since_ms = Some(now_ms());
                            s.core_version = resp.version;
                            s.using_service_ipc = true;
                            s.kill_switch_applied = ks_applied;
                            s.clone()
                        };
                        self.push_log(
                            app,
                            "info",
                            "service",
                            "Туннель запущен через службу VelaVpnService",
                        );
                        self.emit_status(app);
                        return Ok(snap);
                    }
                    Ok(resp) => {
                        let msg = resp
                            .error
                            .unwrap_or_else(|| "Служба отклонила запуск туннеля".to_string());
                        self.set_error(app, &msg);
                        return Err(msg);
                    }
                    Err(e) => {
                        self.push_log(
                            app,
                            "warning",
                            "service",
                            &format!("IPC недоступен ({e}), пробую прямой запуск"),
                        );
                    }
                }
            }
        }

        let daemon = Self::resolve_daemon_binary().ok_or_else(|| {
            "Не найден бинарник vela-desktop-daemon в desktop/src-tauri/binaries/".to_string()
        })?;

        let runtime_dir = self.storage.runtime_dir()?;
        let config_path = runtime_dir.join(format!("run-{}.json", uuid::Uuid::new_v4()));
        write_private_file(&config_path, config_json.as_bytes())?;

        let mut cmd = Command::new(&daemon);
        cmd.arg("--mode")
            .arg(mode_arg)
            .arg("--protocol")
            .arg(proto_arg)
            .arg("--stats-interval")
            .arg("1000ms")
            .arg("--config")
            .arg(&config_path)
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .kill_on_drop(true);

        #[cfg(windows)]
        {
            const CREATE_NO_WINDOW: u32 = 0x0800_0000;
            cmd.creation_flags(CREATE_NO_WINDOW);
        }

        let mut child = match cmd.spawn() {
            Ok(c) => c,
            Err(err) => {
                let _ = std::fs::remove_file(&config_path);
                let msg = format!("Не удалось запустить vela-desktop-daemon: {err}");
                self.set_error(app, &msg);
                return Err(msg);
            }
        };

        #[cfg(windows)]
        let job_guard = child
            .id()
            .and_then(|pid| match job::KillOnCloseJob::attach_pid(pid) {
                Ok(j) => Some(j),
                Err(e) => {
                    self.push_log(app, "warning", "core", &format!("Job Object warning: {e}"));
                    None
                }
            });

        let stdin = child.stdin.take();
        let stdout = child.stdout.take();
        let stderr = child.stderr.take();

        if *self
            .run_generation
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            != generation
        {
            drop(stdin);
            let _ = child.kill().await;
            let _ = child.wait().await;
            let _ = std::fs::remove_file(&config_path);
            return Err("Запуск отменён".to_string());
        }

        {
            let mut proc_guard = self.process.lock().await;
            *proc_guard = Some(RunningProcess {
                child,
                stdin,
                config_path,
                #[cfg(windows)]
                _job: job_guard,
            });
        }

        if let Some(stdout) = stdout {
            let logs = Arc::clone(&self.logs);
            let snapshot = Arc::clone(&self.snapshot);
            let stats_arc = Arc::clone(&self.stats);
            let run_gen = Arc::clone(&self.run_generation);
            let proxy_mgr = Arc::clone(&self.system_proxy);
            let ks_mgr = Arc::clone(&self.kill_switch);
            let app_opt = app.cloned();
            tokio::spawn(async move {
                let mut lines = BufReader::new(stdout).lines();
                while let Ok(Some(line)) = lines.next_line().await {
                    let trimmed = line.trim();
                    if trimmed.is_empty() {
                        continue;
                    }
                    if let Ok(msg) = serde_json::from_str::<DaemonMessage>(trimmed) {
                        match msg.msg_type.as_deref() {
                            Some("log") => {
                                let level = msg.level.as_deref().unwrap_or("info");
                                let text = msg.message.as_deref().unwrap_or("");
                                let entry = logs
                                    .lock()
                                    .unwrap_or_else(|e| e.into_inner())
                                    .push(level, proto_arg, text, msg.ts);
                                if let Some(ref h) = app_opt {
                                    let _ = h.emit("vela://log", &entry);
                                }
                            }
                            Some("stats") => {
                                if *run_gen.lock().unwrap_or_else(|e| e.into_inner()) != generation
                                {
                                    continue;
                                }
                                let dto =
                                    stats_arc.lock().unwrap_or_else(|e| e.into_inner()).update(
                                        msg.rx_bytes.unwrap_or(0),
                                        msg.tx_bytes.unwrap_or(0),
                                        msg.rx_bps.unwrap_or(0),
                                        msg.tx_bps.unwrap_or(0),
                                    );
                                if let Some(ref h) = app_opt {
                                    let _ = h.emit("vela://stats", &dto);
                                }
                            }
                            Some("state") => {
                                if *run_gen.lock().unwrap_or_else(|e| e.into_inner()) != generation
                                {
                                    continue;
                                }
                                let mut snap = snapshot.lock().unwrap_or_else(|e| e.into_inner());
                                if let Some(ver) = msg.version {
                                    snap.core_version = Some(ver);
                                }
                                match msg.state.as_deref() {
                                    Some("running") => {
                                        if snap.state != VpnState::Paused {
                                            snap.state = VpnState::Connected;
                                            snap.connected_since_ms = Some(now_ms());
                                        }
                                    }
                                    Some("stopped") => {
                                        snap.state = VpnState::Disconnected;
                                        snap.connected_since_ms = None;
                                        snap.system_proxy_applied = false;
                                        snap.kill_switch_applied = false;
                                        snap.using_service_ipc = false;
                                        let _ = proxy_mgr.disable();
                                        let _ = ks_mgr.disable();
                                    }
                                    Some("error") => {
                                        snap.state = VpnState::Error;
                                        snap.connected_since_ms = None;
                                        snap.last_error = msg.error.map(|e| redact_secrets(&e));
                                        snap.system_proxy_applied = false;
                                        snap.kill_switch_applied = false;
                                        snap.using_service_ipc = false;
                                        let _ = proxy_mgr.disable();
                                        let _ = ks_mgr.disable();
                                    }
                                    _ => {}
                                }
                                let cloned = snap.clone();
                                drop(snap);
                                if let Some(ref h) = app_opt {
                                    let _ = h.emit("vela://status", &cloned);
                                }
                            }
                            _ => {}
                        }
                    } else {
                        let entry = logs
                            .lock()
                            .unwrap_or_else(|e| e.into_inner())
                            .push("info", "daemon", trimmed, None);
                        if let Some(ref h) = app_opt {
                            let _ = h.emit("vela://log", &entry);
                        }
                    }
                }
            });
        }

        if let Some(stderr) = stderr {
            let logs = Arc::clone(&self.logs);
            let app_opt = app.cloned();
            tokio::spawn(async move {
                let mut lines = BufReader::new(stderr).lines();
                while let Ok(Some(line)) = lines.next_line().await {
                    let trimmed = line.trim();
                    if !trimmed.is_empty() {
                        let entry = logs
                            .lock()
                            .unwrap_or_else(|e| e.into_inner())
                            .push("warning", "daemon", trimmed, None);
                        if let Some(ref h) = app_opt {
                            let _ = h.emit("vela://log", &entry);
                        }
                    }
                }
            });
        }

        // Wait responsively for either daemon "running" state or early exit/error (up to 1.5s).
        for _ in 0..30 {
            let state_now = self.snapshot().state;
            if state_now == VpnState::Connected {
                break;
            }
            if state_now == VpnState::Error {
                let proc_opt = self.process.lock().await.take();
                if let Some(mut proc) = proc_opt {
                    let _ = proc.child.kill().await;
                    let _ = proc.child.wait().await;
                    let _ = std::fs::remove_file(&proc.config_path);
                }
                let err_msg = self
                    .snapshot()
                    .last_error
                    .unwrap_or_else(|| "Ядро сообщило об ошибке при запуске".to_string());
                self.set_error(app, &err_msg);
                return Err(err_msg);
            }
            let exited = {
                let mut proc_guard = self.process.lock().await;
                if let Some(proc) = proc_guard.as_mut() {
                    if let Ok(Some(exit_status)) = proc.child.try_wait() {
                        let cfg_path = proc.config_path.clone();
                        *proc_guard = None;
                        let _ = std::fs::remove_file(cfg_path);
                        Some(exit_status)
                    } else {
                        None
                    }
                } else {
                    None
                }
            };
            if let Some(exit_status) = exited {
                let err_msg = self.snapshot().last_error.unwrap_or_else(|| {
                    format!("Ядро завершилось сразу после старта ({exit_status})")
                });
                self.set_error(app, &err_msg);
                return Err(err_msg);
            }
            tokio::time::sleep(std::time::Duration::from_millis(50)).await;
        }

        if *self
            .run_generation
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            != generation
        {
            let proc_opt = self.process.lock().await.take();
            if let Some(mut proc) = proc_opt {
                drop(proc.stdin.take());
                let _ = proc.child.kill().await;
                let _ = proc.child.wait().await;
                let _ = std::fs::remove_file(&proc.config_path);
            }
            return Err("Запуск отменён".to_string());
        }

        let mut proxy_applied = false;
        let mut ks_applied = false;

        if !is_tun && settings.system_proxy_enabled {
            match self.system_proxy.enable(socks_port, http_port) {
                Ok(()) => {
                    proxy_applied = true;
                    self.push_log(
                        app,
                        "info",
                        "proxy",
                        &format!("Системный прокси включён: 127.0.0.1:{http_port}"),
                    );
                }
                Err(e) => {
                    self.push_log(
                        app,
                        "warning",
                        "proxy",
                        &format!("Не удалось включить системный прокси: {e}"),
                    );
                }
            }
        } else if is_tun && settings.kill_switch_enabled {
            if self.kill_switch.enable(Some(&server.host)).is_ok() {
                ks_applied = true;
                self.push_log(app, "info", "security", "Kill Switch активирован");
            } else {
                self.push_log(
                    app,
                    "warning",
                    "security",
                    "Не удалось включить Kill Switch (нужны права администратора)",
                );
            }
        }

        let snap = {
            let mut s = self.snapshot.lock().unwrap_or_else(|e| e.into_inner());
            if s.state == VpnState::Connecting || s.state == VpnState::Disconnected {
                s.state = VpnState::Connected;
                s.connected_since_ms = Some(now_ms());
            }
            s.system_proxy_applied = proxy_applied;
            s.kill_switch_applied = ks_applied;
            s.clone()
        };
        self.emit_status(app);
        Ok(snap)
    }

    pub async fn toggle_pause(&self, app: Option<&AppHandle>) -> Result<VpnSnapshot, String> {
        let _op_guard = self.op_mu.lock().await;
        let current = self.snapshot();
        if current.active_network_mode == Some(NetworkMode::Tun) {
            return Err("В TUN-режиме используйте полное отключение вместо паузы".to_string());
        }
        match current.state {
            VpnState::Connected => {
                if current.system_proxy_applied {
                    let _ = self.system_proxy.disable();
                }
                let snap = {
                    let mut s = self.snapshot.lock().unwrap_or_else(|e| e.into_inner());
                    s.state = VpnState::Paused;
                    s.system_proxy_applied = false;
                    s.clone()
                };
                self.push_log(
                    app,
                    "info",
                    "proxy",
                    "Пауза: системный прокси временно отключён",
                );
                self.emit_status(app);
                Ok(snap)
            }
            VpnState::Paused => {
                let socks = current.active_socks_port.unwrap_or(10808);
                let http = current.active_http_port.unwrap_or(10809);
                self.system_proxy.enable(socks, http)?;
                let snap = {
                    let mut s = self.snapshot.lock().unwrap_or_else(|e| e.into_inner());
                    s.state = VpnState::Connected;
                    s.system_proxy_applied = true;
                    s.clone()
                };
                self.push_log(app, "info", "proxy", "Подключение возобновлено");
                self.emit_status(app);
                Ok(snap)
            }
            _ => Err("Пауза доступна только во время активного подключения".to_string()),
        }
    }

    pub async fn stop(&self, app: Option<&AppHandle>) {
        let _op_guard = self.op_mu.lock().await;
        self.stop_inner(app).await;
    }

    async fn stop_inner(&self, app: Option<&AppHandle>) {
        {
            let mut g = self
                .run_generation
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            *g += 1;
        }

        let was_ipc = {
            let mut flag = self
                .using_service_ipc
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            let v = *flag;
            *flag = false;
            v
        };
        if was_ipc {
            let _ = service_client::send_ipc(&IpcRequest {
                id: "stop",
                method: "stop",
                mode: None,
                protocol: None,
                config: None,
                kill_switch: None,
            });
        }

        let _ = self.kill_switch.disable();
        if let Err(e) = self.system_proxy.disable() {
            self.push_log(
                app,
                "warning",
                "proxy",
                &format!("Ошибка отката прокси: {e}"),
            );
        }

        let proc_opt = self.process.lock().await.take();
        if let Some(mut proc) = proc_opt {
            drop(proc.stdin.take());
            let waited =
                tokio::time::timeout(std::time::Duration::from_millis(900), proc.child.wait())
                    .await;
            if waited.is_err() {
                let _ = proc.child.kill().await;
                let _ = proc.child.wait().await;
            }
            let _ = std::fs::remove_file(&proc.config_path);
            self.push_log(app, "info", "core", "Ядро остановлено, сеть восстановлена");
        } else if was_ipc {
            self.push_log(app, "info", "service", "TUN-сессия в службе остановлена");
        }

        self.stats.lock().unwrap_or_else(|e| e.into_inner()).reset();
        {
            let mut s = self.snapshot.lock().unwrap_or_else(|e| e.into_inner());
            s.state = VpnState::Disconnected;
            s.connected_since_ms = None;
            s.active_server_id = None;
            s.active_mode_label = None;
            s.active_network_mode = None;
            s.active_socks_port = None;
            s.active_http_port = None;
            s.system_proxy_applied = false;
            s.kill_switch_applied = false;
            s.using_service_ipc = false;
            s.last_error = None;
        }
        self.emit_status(app);
        self.emit_stats(app);
    }

    /// Synchronous emergency cleanup invoked on app exit / tray quit.
    pub fn force_cleanup_sync(&self) {
        {
            let mut g = self
                .run_generation
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            *g += 1;
        }
        let was_ipc = {
            let mut flag = self
                .using_service_ipc
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            let v = *flag;
            *flag = false;
            v
        };
        if was_ipc {
            let _ = service_client::send_ipc(&IpcRequest {
                id: "stop-exit",
                method: "stop",
                mode: None,
                protocol: None,
                config: None,
                kill_switch: None,
            });
        }
        let _ = self.kill_switch.disable();
        let _ = self.system_proxy.disable();
        // Wait briefly if an async start/stop currently holds `process`.
        let mut proc_opt = None;
        for _ in 0..20 {
            if let Ok(mut guard) = self.process.try_lock() {
                proc_opt = guard.take();
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(10));
        }
        if let Some(mut proc) = proc_opt {
            drop(proc.stdin.take());
            let _ = proc.child.start_kill();
            let _ = std::fs::remove_file(&proc.config_path);
        }
    }

    fn set_error(&self, app: Option<&AppHandle>, message: &str) {
        let _ = self.kill_switch.disable();
        let _ = self.system_proxy.disable();
        {
            let mut s = self.snapshot.lock().unwrap_or_else(|e| e.into_inner());
            s.state = VpnState::Error;
            s.connected_since_ms = None;
            s.system_proxy_applied = false;
            s.kill_switch_applied = false;
            s.using_service_ipc = false;
            s.last_error = Some(redact_secrets(message));
        }
        self.push_log(app, "error", "core", message);
        self.emit_status(app);
    }
}
