use crate::core_runner::CoreRunner;
use crate::models::{now_ms, DesktopServer};
use crate::storage::{write_private_file, Storage};
use serde::Deserialize;
use std::collections::HashMap;
use std::process::Stdio;
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::net::TcpStream;
use tokio::process::Command;
use tokio::sync::Semaphore;
use vela_core::config::build_xray_config;
use vela_core::model::{ProxyProtocol, XrayBuildOptionsDto};

const MAX_PARALLEL_PINGS: usize = 4;

#[derive(Deserialize)]
struct DelayProbeOutput {
    ok: bool,
    #[serde(rename = "rttMs")]
    rtt_ms: i32,
}

struct TempFileGuard(std::path::PathBuf);

impl Drop for TempFileGuard {
    fn drop(&mut self) {
        let _ = std::fs::remove_file(&self.0);
    }
}

async fn tcp_fallback_ping(host: &str, port: i32, timeout_ms: u32) -> Option<i32> {
    let trimmed = host.trim().trim_start_matches('[').trim_end_matches(']');
    if trimmed.is_empty() || port <= 0 || port > 65535 {
        return None;
    }
    let addr = if trimmed.contains(':') {
        format!("[{trimmed}]:{port}")
    } else {
        format!("{trimmed}:{port}")
    };
    let start = Instant::now();
    let res = tokio::time::timeout(
        Duration::from_millis(timeout_ms as u64),
        TcpStream::connect(&addr),
    )
    .await;
    match res {
        Ok(Ok(_stream)) => Some(start.elapsed().as_millis().max(1) as i32),
        _ => None,
    }
}

async fn probe_via_daemon(
    storage: &Storage,
    server: &DesktopServer,
    test_url: &str,
    timeout_ms: u32,
) -> Option<i32> {
    let daemon = CoreRunner::resolve_daemon_binary()?;
    let is_awg = matches!(server.protocol, ProxyProtocol::Wireguard);

    let config_json = if is_awg {
        server.build_awg_json().ok()?
    } else {
        let options = XrayBuildOptionsDto {
            enable_socks_inbound: false,
            enable_http_inbound: false,
            geo_files_available: false,
            ..Default::default()
        };
        build_xray_config(&server.spec, &options).ok()?
    };

    let runtime_dir = storage.runtime_dir().ok()?;
    let tmp_cfg = runtime_dir.join(format!("ping-{}.json", uuid::Uuid::new_v4()));
    write_private_file(&tmp_cfg, config_json.as_bytes()).ok()?;
    let _guard = TempFileGuard(tmp_cfg.clone());

    let mut cmd = Command::new(daemon);
    if is_awg {
        cmd.arg("--measure-delay-awg")
            .arg("--config")
            .arg(&tmp_cfg)
            .arg("--timeout-ms")
            .arg(timeout_ms.to_string());
    } else {
        cmd.arg("--measure-delay")
            .arg("--config")
            .arg(&tmp_cfg)
            .arg("--url")
            .arg(test_url)
            .arg("--timeout-ms")
            .arg(timeout_ms.to_string());
    }
    cmd.stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .kill_on_drop(true);

    #[cfg(windows)]
    {
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }

    let output = tokio::time::timeout(
        Duration::from_millis(timeout_ms as u64 + 2500),
        cmd.output(),
    )
    .await;

    let out = output.ok()?.ok()?;
    let text = String::from_utf8_lossy(&out.stdout);
    let last_line = text.lines().rev().find(|l| !l.trim().is_empty())?;
    let parsed: DelayProbeOutput = serde_json::from_str(last_line).ok()?;
    if parsed.ok && parsed.rtt_ms > 0 {
        Some(parsed.rtt_ms)
    } else {
        None
    }
}

pub async fn ping_one(
    storage: &Storage,
    server: &DesktopServer,
    test_url: &str,
    timeout_ms: u32,
) -> (Option<i32>, i64) {
    let rtt = match probe_via_daemon(storage, server, test_url, timeout_ms).await {
        Some(ms) => Some(ms),
        None => {
            if matches!(server.protocol, ProxyProtocol::Wireguard) {
                None
            } else {
                tcp_fallback_ping(&server.host, server.port, timeout_ms.min(2500)).await
            }
        }
    };
    (rtt, now_ms())
}

pub async fn ping_batch(
    storage: Storage,
    servers: Vec<DesktopServer>,
    test_url: String,
    timeout_ms: u32,
) -> HashMap<String, (Option<i32>, i64)> {
    let semaphore = Arc::new(Semaphore::new(MAX_PARALLEL_PINGS));
    let mut handles = Vec::with_capacity(servers.len());

    for server in servers {
        let sem = Arc::clone(&semaphore);
        let st = storage.clone();
        let url = test_url.clone();
        handles.push(tokio::spawn(async move {
            let _permit = sem.acquire_owned().await.ok()?;
            let id = server.id.clone();
            let result = ping_one(&st, &server, &url, timeout_ms).await;
            Some((id, result))
        }));
    }

    let mut out = HashMap::new();
    for handle in handles {
        if let Ok(Some((id, result))) = handle.await {
            out.insert(id, result);
        }
    }
    out
}
