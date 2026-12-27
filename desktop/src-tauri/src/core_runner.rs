use crate::models::{
    now_ms, redact_secrets, DesktopServer, DesktopSettings, LogEntry, VpnSnapshot, VpnState,
};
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

pub struct CoreRunner {
    storage: Storage,
    system_proxy: Arc<SystemProxyManager>,
    process: tokio::sync::Mutex<Option<RunningProcess>>,
    snapshot: Arc<Mutex<VpnSnapshot>>,
    logs: Arc<Mutex<LogBuffer>>,
    run_generation: Arc<Mutex<u64>>,
}

impl CoreRunner {
    pub fn new(storage: Storage, system_proxy: Arc<SystemProxyManager>) -> Self {
        Self {
            storage,
            system_proxy,
            process: tokio::sync::Mutex::new(None),
            snapshot: Arc::new(Mutex::new(VpnSnapshot::default())),
            logs: Arc::new(Mutex::new(LogBuffer::default())),
            run_generation: Arc::new(Mutex::new(0)),
        }
    }

    pub fn snapshot(&self) -> VpnSnapshot {
        self.snapshot
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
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

    pub fn build_proxy_config(
        server: &DesktopServer,
        chain_exit: Option<&DesktopServer>,
        settings: &DesktopSettings,
    ) -> Result<String, String> {
        if matches!(server.protocol, ProxyProtocol::Wireguard) {
            return Err("WireGuard / AmneziaWG TUN-режим будет доступен на Этапе 2. Выберите VLESS / HY2 / Trojan / VMess / SS узел.".to_string());
        }

        let socks_port = settings.proxy_port as i32;
        let http_port = settings.proxy_port.saturating_add(1) as i32;

        let options = XrayBuildOptionsDto {
            socks_port,
            http_port,
            enable_socks_inbound: true,
            enable_http_inbound: true,
            preset: settings.routing_preset.clone(),
            geo_files_available: false,
            ..Default::default()
        };

        if let Some(exit) = chain_exit {
            if !matches!(exit.protocol, ProxyProtocol::Wireguard) && exit.id != server.id {
                return build_xray_chain_config(&server.spec, &exit.spec, &options);
            }
        }
        build_xray_config(&server.spec, &options)
    }

    pub fn resolve_daemon_binary() -> Option<PathBuf> {
        let exe = std::env::current_exe().ok();
        let mut candidates: Vec<PathBuf> = Vec::new();

        #[cfg(windows)]
        let names = [
            "vela-desktop-daemon.exe",
            "vela-desktop-daemon-x86_64-pc-windows-msvc.exe",
            "vela-desktop-daemon-x86_64-pc-windows-gnu.exe",
        ];
        #[cfg(not(windows))]
        let names = [
            "vela-desktop-daemon",
            "vela-desktop-daemon-x86_64-unknown-linux-gnu",
            "vela-desktop-daemon-aarch64-unknown-linux-gnu",
        ];

        if let Some(ref exe_path) = exe {
            if let Some(parent) = exe_path.parent() {
                for name in &names {
                    candidates.push(parent.join(name));
                    candidates.push(parent.join("binaries").join(name));
                }
                // Walk up from target/debug/ during local `cargo run` / `tauri dev`.
                if let Some(p2) = parent.parent().and_then(|p| p.parent()) {
                    for name in &names {
                        candidates.push(p2.join("binaries").join(name));
                    }
                }
            }
        }

        for name in &names {
            candidates.push(Path::new("binaries").join(name));
            candidates.push(Path::new("src-tauri").join("binaries").join(name));
        }

        candidates.into_iter().find(|p| p.is_file())
    }

    pub async fn start(
        &self,
        app: Option<&AppHandle>,
        server: &DesktopServer,
        chain_exit: Option<&DesktopServer>,
        settings: &DesktopSettings,
    ) -> Result<VpnSnapshot, String> {
        self.stop(app).await;

        let socks_port = settings.proxy_port;
        let http_port = settings.proxy_port.saturating_add(1);
        let config_json = Self::build_proxy_config(server, chain_exit, settings)?;

        let daemon = Self::resolve_daemon_binary().ok_or_else(|| {
            "Не найден бинарник vela-desktop-daemon в desktop/src-tauri/binaries/".to_string()
        })?;

        let runtime_dir = self.storage.runtime_dir()?;
        let config_path = runtime_dir.join(format!("run-{}.json", uuid::Uuid::new_v4()));
        write_private_file(&config_path, config_json.as_bytes())?;

        let generation = {
            let mut g = self
                .run_generation
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            *g += 1;
            *g
        };

        {
            let mut snap = self.snapshot.lock().unwrap_or_else(|e| e.into_inner());
            snap.state = VpnState::Connecting;
            snap.active_server_id = Some(server.id.clone());
            snap.active_socks_port = Some(socks_port);
            snap.active_http_port = Some(http_port);
            snap.last_error = None;
            snap.connected_since_ms = None;
        }
        self.emit_status(app);
        self.push_log(
            app,
            "info",
            "core",
            &format!(
                "Запуск ядра для «{}» (SOCKS5 :{socks_port} / HTTP :{http_port})",
                server.name
            ),
        );

        let mut cmd = Command::new(&daemon);
        cmd.arg("--config")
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

        // Stream structured JSON stdout from daemon.
        if let Some(stdout) = stdout {
            let logs = Arc::clone(&self.logs);
            let snapshot = Arc::clone(&self.snapshot);
            let run_gen = Arc::clone(&self.run_generation);
            let proxy_mgr = Arc::clone(&self.system_proxy);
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
                                    .push(level, "xray", text, msg.ts);
                                if let Some(ref h) = app_opt {
                                    let _ = h.emit("vela://log", &entry);
                                }
                            }
                            Some("state") => {
                                let is_current = *run_gen.lock().unwrap_or_else(|e| e.into_inner())
                                    == generation;
                                if !is_current {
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
                                        let _ = proxy_mgr.disable();
                                    }
                                    Some("error") => {
                                        snap.state = VpnState::Error;
                                        snap.connected_since_ms = None;
                                        snap.last_error = msg.error.map(|e| redact_secrets(&e));
                                        snap.system_proxy_applied = false;
                                        let _ = proxy_mgr.disable();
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

        // Brief wait to verify the daemon started cleanly without immediate crash.
        tokio::time::sleep(std::time::Duration::from_millis(350)).await;
        {
            let mut proc_guard = self.process.lock().await;
            if let Some(proc) = proc_guard.as_mut() {
                if let Ok(Some(exit_status)) = proc.child.try_wait() {
                    let cfg_path = proc.config_path.clone();
                    *proc_guard = None;
                    let _ = std::fs::remove_file(cfg_path);
                    let err_msg = self.snapshot().last_error.unwrap_or_else(|| {
                        format!("Ядро завершилось сразу после старта ({exit_status})")
                    });
                    self.set_error(app, &err_msg);
                    return Err(err_msg);
                }
            }
        }

        let mut proxy_applied = false;
        if settings.system_proxy_enabled {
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
        }

        let snap = {
            let mut s = self.snapshot.lock().unwrap_or_else(|e| e.into_inner());
            if s.state == VpnState::Connecting || s.state == VpnState::Disconnected {
                s.state = VpnState::Connected;
                s.connected_since_ms = Some(now_ms());
            }
            s.system_proxy_applied = proxy_applied;
            s.clone()
        };
        self.emit_status(app);
        Ok(snap)
    }

    pub async fn toggle_pause(&self, app: Option<&AppHandle>) -> Result<VpnSnapshot, String> {
        let current = self.snapshot();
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
        // Bump generation first so any late stdout state event is ignored.
        {
            let mut g = self
                .run_generation
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            *g += 1;
        }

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
            // Closing stdin triggers graceful shutdown inside vela-desktop-daemon.
            drop(proc.stdin.take());
            let waited =
                tokio::time::timeout(std::time::Duration::from_millis(800), proc.child.wait())
                    .await;
            if waited.is_err() {
                let _ = proc.child.kill().await;
                let _ = proc.child.wait().await;
            }
            let _ = std::fs::remove_file(&proc.config_path);
            self.push_log(
                app,
                "info",
                "core",
                "Ядро остановлено, системный прокси восстановлен",
            );
        }

        {
            let mut s = self.snapshot.lock().unwrap_or_else(|e| e.into_inner());
            s.state = VpnState::Disconnected;
            s.connected_since_ms = None;
            s.active_server_id = None;
            s.active_socks_port = None;
            s.active_http_port = None;
            s.system_proxy_applied = false;
            s.last_error = None;
        }
        self.emit_status(app);
    }

    /// Synchronous emergency cleanup invoked on app exit / tray quit.
    pub fn force_cleanup_sync(&self) {
        let _ = self.system_proxy.disable();
        if let Ok(mut guard) = self.process.try_lock() {
            if let Some(mut proc) = guard.take() {
                drop(proc.stdin.take());
                let _ = proc.child.start_kill();
                let _ = std::fs::remove_file(&proc.config_path);
            }
        }
    }

    fn set_error(&self, app: Option<&AppHandle>, message: &str) {
        let _ = self.system_proxy.disable();
        {
            let mut s = self.snapshot.lock().unwrap_or_else(|e| e.into_inner());
            s.state = VpnState::Error;
            s.connected_since_ms = None;
            s.system_proxy_applied = false;
            s.last_error = Some(redact_secrets(message));
        }
        self.push_log(app, "error", "core", message);
        self.emit_status(app);
    }
}
