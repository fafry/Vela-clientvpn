use crate::core_runner::CoreRunner;
use crate::models::ServiceStatus;
use serde::{Deserialize, Serialize};
use std::io::{BufRead, BufReader, Write};

#[cfg(windows)]
pub const WINDOWS_PIPE_PATH: &str = r"\\.\pipe\vela-vpn-service";
#[cfg(not(windows))]
pub const LINUX_SOCKET_PATH: &str = "/run/vela-vpn/service.sock";

#[derive(Serialize)]
pub struct IpcRequest<'a> {
    pub id: &'a str,
    pub method: &'a str,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub mode: Option<&'a str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub protocol: Option<&'a str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub config: Option<&'a str>,
}

#[derive(Deserialize, Debug, Default)]
pub struct IpcResponse {
    pub ok: bool,
    pub error: Option<String>,
    pub version: Option<String>,
    pub running: Option<bool>,
    #[serde(rename = "rxBytes")]
    pub rx_bytes: Option<u64>,
    #[serde(rename = "txBytes")]
    pub tx_bytes: Option<u64>,
    #[serde(rename = "rxBps")]
    pub rx_bps: Option<u64>,
    #[serde(rename = "txBps")]
    pub tx_bps: Option<u64>,
}

pub fn check_wintun_present() -> bool {
    #[cfg(windows)]
    {
        if let Some(daemon) = CoreRunner::resolve_daemon_binary() {
            if let Some(dir) = daemon.parent() {
                if dir.join("wintun.dll").is_file() {
                    return true;
                }
            }
        }
        if let Ok(exe) = std::env::current_exe() {
            if let Some(dir) = exe.parent() {
                if dir.join("wintun.dll").is_file() {
                    return true;
                }
            }
        }
        std::path::Path::new("binaries/wintun.dll").is_file()
            || std::path::Path::new("src-tauri/binaries/wintun.dll").is_file()
    }
    #[cfg(not(windows))]
    {
        std::path::Path::new("/dev/net/tun").exists()
    }
}

pub fn send_ipc(req: &IpcRequest<'_>) -> Result<IpcResponse, String> {
    let mut payload =
        serde_json::to_vec(req).map_err(|e| format!("failed to encode IPC request: {e}"))?;
    payload.push(b'\n');

    #[cfg(windows)]
    {
        use std::fs::OpenOptions;
        let mut pipe = OpenOptions::new()
            .read(true)
            .write(true)
            .open(WINDOWS_PIPE_PATH)
            .map_err(|e| format!("IPC pipe unavailable: {e}"))?;
        pipe.write_all(&payload)
            .map_err(|e| format!("IPC write failed: {e}"))?;
        let mut reader = BufReader::new(pipe);
        let mut line = String::new();
        reader
            .read_line(&mut line)
            .map_err(|e| format!("IPC read failed: {e}"))?;
        serde_json::from_str::<IpcResponse>(&line).map_err(|e| format!("invalid IPC response: {e}"))
    }

    #[cfg(not(windows))]
    {
        use std::os::unix::net::UnixStream;
        let mut stream = UnixStream::connect(LINUX_SOCKET_PATH)
            .map_err(|e| format!("IPC socket unavailable: {e}"))?;
        let _ = stream.set_read_timeout(Some(std::time::Duration::from_secs(6)));
        let _ = stream.set_write_timeout(Some(std::time::Duration::from_secs(3)));
        stream
            .write_all(&payload)
            .map_err(|e| format!("IPC write failed: {e}"))?;
        let mut reader = BufReader::new(stream);
        let mut line = String::new();
        reader
            .read_line(&mut line)
            .map_err(|e| format!("IPC read failed: {e}"))?;
        serde_json::from_str::<IpcResponse>(&line).map_err(|e| format!("invalid IPC response: {e}"))
    }
}

pub fn get_service_status() -> ServiceStatus {
    let wintun_present = check_wintun_present();

    let (installed, running) = platform_service_state();
    let (ipc_reachable, version) = match send_ipc(&IpcRequest {
        id: "probe",
        method: "version",
        mode: None,
        protocol: None,
        config: None,
    }) {
        Ok(resp) if resp.ok => (true, resp.version),
        _ => (false, None),
    };

    let message = if ipc_reachable {
        "Установлена и работает (UAC не требуется)".to_string()
    } else if installed && !running {
        "Служба установлена, но остановлена".to_string()
    } else if !wintun_present {
        #[cfg(windows)]
        {
            "Не установлена · требуется wintun.dll (запустите scripts/fetch_wintun.ps1)".to_string()
        }
        #[cfg(not(windows))]
        {
            "Не установлена · проверьте наличие /dev/net/tun".to_string()
        }
    } else {
        "Служба TUN не установлена".to_string()
    };

    ServiceStatus {
        installed,
        running: running || ipc_reachable,
        ipc_reachable,
        wintun_present,
        version,
        message,
    }
}

#[cfg(windows)]
fn platform_service_state() -> (bool, bool) {
    use std::process::Command;
    let Ok(out) = Command::new("sc")
        .args(["query", "VelaVpnService"])
        .output()
    else {
        return (false, false);
    };
    if !out.status.success() {
        return (false, false);
    }
    let text = String::from_utf8_lossy(&out.stdout).to_uppercase();
    let running = text.contains("RUNNING");
    (true, running)
}

#[cfg(not(windows))]
fn platform_service_state() -> (bool, bool) {
    use std::process::Command;
    let installed = std::path::Path::new("/etc/systemd/system/vela-vpn.service").exists();
    let running = Command::new("systemctl")
        .args(["is-active", "--quiet", "vela-vpn.service"])
        .status()
        .map(|s| s.success())
        .unwrap_or(false);
    (installed, running)
}

pub fn install_tun_service() -> Result<ServiceStatus, String> {
    let daemon = CoreRunner::resolve_daemon_binary()
        .ok_or_else(|| "Не найден бинарник vela-desktop-daemon".to_string())?;

    #[cfg(windows)]
    {
        use std::process::Command;
        let bin_path = format!("\"{}\" --service", daemon.display());
        let ps_script = format!(
            "Start-Process -Verb RunAs -Wait -FilePath 'powershell' -ArgumentList '-NoProfile -Command \"sc.exe create VelaVpnService binPath= \\'{bin_path}\\' start= auto DisplayName= \\'Vela VPN TUN Service\\' ; sc.exe start VelaVpnService\"'"
        );
        let status = Command::new("powershell")
            .args(["-NoProfile", "-Command", &ps_script])
            .status()
            .map_err(|e| format!("Не удалось запросить права администратора: {e}"))?;
        if !status.success() {
            return Err("Установка службы отменена или завершилась с ошибкой".to_string());
        }
        Ok(get_service_status())
    }

    #[cfg(not(windows))]
    {
        use std::process::Command;
        let unit = format!(
            "[Unit]\nDescription=Vela VPN TUN Service\nAfter=network-online.target\n\n[Service]\nExecStart={} --service\nRestart=on-failure\nRuntimeDirectory=vela-vpn\nRuntimeDirectoryMode=0750\n\n[Install]\nWantedBy=multi-user.target\n",
            daemon.display()
        );
        let cmd = format!(
            "printf %s '{}' > /etc/systemd/system/vela-vpn.service && systemctl daemon-reload && systemctl enable --now vela-vpn.service",
            unit.replace('\'', "'\\''")
        );
        let status = Command::new("pkexec")
            .args(["sh", "-c", &cmd])
            .status()
            .map_err(|e| format!("pkexec недоступен: {e}"))?;
        if !status.success() {
            return Err("Установка systemd-службы отменена или завершилась с ошибкой".to_string());
        }
        Ok(get_service_status())
    }
}

pub fn uninstall_tun_service() -> Result<ServiceStatus, String> {
    #[cfg(windows)]
    {
        use std::process::Command;
        let ps_script = "Start-Process -Verb RunAs -Wait -FilePath 'powershell' -ArgumentList '-NoProfile -Command \"sc.exe stop VelaVpnService ; sc.exe delete VelaVpnService\"'";
        let _ = Command::new("powershell")
            .args(["-NoProfile", "-Command", ps_script])
            .status();
        Ok(get_service_status())
    }

    #[cfg(not(windows))]
    {
        use std::process::Command;
        let _ = Command::new("pkexec")
            .args([
                "sh",
                "-c",
                "systemctl disable --now vela-vpn.service ; rm -f /etc/systemd/system/vela-vpn.service ; systemctl daemon-reload",
            ])
            .status();
        Ok(get_service_status())
    }
}
