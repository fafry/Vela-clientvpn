use crate::core_runner::CoreRunner;
use crate::models::ServiceStatus;
use serde::{Deserialize, Serialize};
use std::io::{BufRead, BufReader, Write};
use std::path::{Path, PathBuf};

#[cfg(windows)]
pub const WINDOWS_PIPE_PATH: &str = r"\\.\pipe\vela-vpn-service";
#[cfg(not(windows))]
pub const LINUX_SOCKET_PATH: &str = "/run/vela-vpn/service.sock";

pub const WINDOWS_SERVICE_NAME: &str = "VelaVpnService";
pub const WINDOWS_SERVICE_DISPLAY_NAME: &str = "Vela VPN TUN Service";
pub const WINDOWS_SERVICE_DIR: &str = r"C:\ProgramData\VelaVPN\service";
pub const WINDOWS_SERVICE_EXE_NAME: &str = "vela-desktop-daemon.exe";
pub const WINDOWS_WINTUN_NAME: &str = "wintun.dll";

#[cfg(windows)]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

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
    #[serde(rename = "killSwitch", skip_serializing_if = "Option::is_none")]
    pub kill_switch: Option<bool>,
}

#[derive(Deserialize, Debug, Default)]
pub struct IpcResponse {
    pub ok: bool,
    pub error: Option<String>,
    pub version: Option<String>,
    pub running: Option<bool>,
    #[serde(rename = "killSwitchApplied")]
    pub kill_switch_applied: Option<bool>,
    #[serde(rename = "rxBytes")]
    pub rx_bytes: Option<u64>,
    #[serde(rename = "txBytes")]
    pub tx_bytes: Option<u64>,
    #[serde(rename = "rxBps")]
    pub rx_bps: Option<u64>,
    #[serde(rename = "txBps")]
    pub tx_bps: Option<u64>,
}

/// Escapes a value for use inside a PowerShell single-quoted string literal (`'...'`).
pub fn ps_escape_single_quoted(value: &str) -> String {
    value.replace('\'', "''")
}

/// Builds the exact quoted `binPath` passed to `sc.exe create`.
pub fn build_windows_service_bin_path(service_dir: &str) -> String {
    let dir = service_dir.trim_end_matches(['\\', '/']);
    format!("\"{dir}\\{WINDOWS_SERVICE_EXE_NAME}\" --service")
}

/// Collects candidate paths where `wintun.dll` may live across installed NSIS and dev layouts.
pub fn build_wintun_candidates(
    daemon_path: Option<&Path>,
    exe_path: Option<&Path>,
    resource_dir: Option<&Path>,
    include_service_dir: bool,
) -> Vec<PathBuf> {
    let mut candidates = Vec::new();
    let mut push_unique = |p: PathBuf| {
        if !candidates.contains(&p) {
            candidates.push(p);
        }
    };

    if let Some(daemon) = daemon_path {
        if let Some(dir) = daemon.parent() {
            push_unique(dir.join(WINDOWS_WINTUN_NAME));
            push_unique(dir.join("binaries").join(WINDOWS_WINTUN_NAME));
        }
    }

    if let Some(exe) = exe_path {
        if let Some(dir) = exe.parent() {
            push_unique(dir.join(WINDOWS_WINTUN_NAME));
            push_unique(dir.join("binaries").join(WINDOWS_WINTUN_NAME));
        }
    }

    if let Some(res) = resource_dir {
        push_unique(res.join(WINDOWS_WINTUN_NAME));
        push_unique(res.join("binaries").join(WINDOWS_WINTUN_NAME));
    }

    #[cfg(debug_assertions)]
    if let Some(exe) = exe_path {
        if let Some(p2) = exe
            .parent()
            .and_then(|p| p.parent())
            .and_then(|p| p.parent())
        {
            push_unique(p2.join("binaries").join(WINDOWS_WINTUN_NAME));
        }
    }

    #[cfg(debug_assertions)]
    {
        push_unique(PathBuf::from("binaries").join(WINDOWS_WINTUN_NAME));
        push_unique(
            PathBuf::from("src-tauri")
                .join("binaries")
                .join(WINDOWS_WINTUN_NAME),
        );
    }

    if include_service_dir {
        push_unique(PathBuf::from(WINDOWS_SERVICE_DIR).join(WINDOWS_WINTUN_NAME));
    }

    candidates
}

pub fn resolve_wintun_dll_with_resources(
    resource_dir: Option<&Path>,
    daemon_path: Option<&Path>,
    include_service_dir: bool,
) -> Result<PathBuf, Vec<PathBuf>> {
    let exe = std::env::current_exe().ok();
    let candidates = build_wintun_candidates(
        daemon_path,
        exe.as_deref(),
        resource_dir,
        include_service_dir,
    );
    if let Some(found) = candidates.iter().find(|p| p.is_file()) {
        Ok(found.clone())
    } else {
        Err(candidates)
    }
}

pub fn check_wintun_present_with_resources(resource_dir: Option<&Path>) -> bool {
    #[cfg(windows)]
    {
        let daemon = CoreRunner::resolve_daemon_binary_with_resources(resource_dir);
        resolve_wintun_dll_with_resources(resource_dir, daemon.as_deref(), true).is_ok()
    }
    #[cfg(not(windows))]
    {
        let _ = resource_dir;
        Path::new("/dev/net/tun").exists()
    }
}

pub fn check_wintun_present() -> bool {
    check_wintun_present_with_resources(None)
}

/// Generates the elevated PowerShell installer script executed under UAC.
/// Writes detailed stdout/stderr and exit codes to `log_path` and removes `self_script_path` on exit.
pub fn build_windows_install_script(
    daemon_src: &str,
    wintun_src: &str,
    service_dir: &str,
    log_path: &str,
    self_script_path: &str,
) -> String {
    let daemon_esc = ps_escape_single_quoted(daemon_src);
    let wintun_esc = ps_escape_single_quoted(wintun_src);
    let dir_esc = ps_escape_single_quoted(service_dir.trim_end_matches(['\\', '/']));
    let log_esc = ps_escape_single_quoted(log_path);
    let self_esc = ps_escape_single_quoted(self_script_path);
    let bin_path = build_windows_service_bin_path(service_dir);
    // Double-quote escape for sc.exe raw command-line passed via ProcessStartInfo.Arguments
    let sc_bin_arg = bin_path.replace('"', "\\\"");

    format!(
        r#"$ErrorActionPreference = 'Stop'
$ServiceName = '{WINDOWS_SERVICE_NAME}'
$DisplayName = '{WINDOWS_SERVICE_DISPLAY_NAME}'
$ServiceDir = '{dir_esc}'
$DaemonSrc = '{daemon_esc}'
$WintunSrc = '{wintun_esc}'
$DaemonDst = Join-Path $ServiceDir '{WINDOWS_SERVICE_EXE_NAME}'
$WintunDst = Join-Path $ServiceDir '{WINDOWS_WINTUN_NAME}'
$LogPath = '{log_esc}'
$SelfScript = '{self_esc}'
$ScCreateArgs = 'create {WINDOWS_SERVICE_NAME} binPath= "{sc_bin_arg}" start= auto DisplayName= "{WINDOWS_SERVICE_DISPLAY_NAME}"'

$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText($LogPath, '', $utf8NoBom)

function Write-Log([string]$Msg) {{
  $line = ('[{{0:yyyy-MM-dd HH:mm:ss}}] {{1}}' -f (Get-Date), $Msg)
  [System.IO.File]::AppendAllText($LogPath, $line + [Environment]::NewLine, $utf8NoBom)
}}

function Invoke-Native([string]$FileName, [string]$Arguments) {{
  $psi = New-Object System.Diagnostics.ProcessStartInfo
  $psi.FileName = $FileName
  $psi.Arguments = $Arguments
  $psi.UseShellExecute = $false
  $psi.RedirectStandardOutput = $true
  $psi.RedirectStandardError = $true
  $psi.CreateNoWindow = $true
  $p = [System.Diagnostics.Process]::Start($psi)
  $stdout = $p.StandardOutput.ReadToEnd()
  $stderr = $p.StandardError.ReadToEnd()
  $p.WaitForExit()
  $outClean = ($stdout -replace '\r?\n', ' ').Trim()
  $errClean = ($stderr -replace '\r?\n', ' ').Trim()
  Write-Log ("CMD: $FileName $Arguments -> exit=$($p.ExitCode)")
  if ($outClean) {{ Write-Log ("STDOUT: $outClean") }}
  if ($errClean) {{ Write-Log ("STDERR: $errClean") }}
  return @{{ Code = $p.ExitCode; Stdout = $outClean; Stderr = $errClean }}
}}

$exitCode = 0
try {{
  Write-Log "Start VelaVpnService installation"
  Write-Log "DaemonSrc=$DaemonSrc"
  Write-Log "WintunSrc=$WintunSrc"
  Write-Log "ServiceDir=$ServiceDir"

  if (-not (Test-Path -LiteralPath $DaemonSrc -PathType Leaf)) {{
    throw "Не найден бинарник демона: $DaemonSrc"
  }}
  if (-not (Test-Path -LiteralPath $WintunSrc -PathType Leaf)) {{
    throw "Не найден wintun.dll: $WintunSrc"
  }}

  $q = Invoke-Native 'sc.exe' "query $ServiceName"
  if ($q.Code -eq 0) {{
    Write-Log "Stopping existing service..."
    $null = Invoke-Native 'sc.exe' "stop $ServiceName"
    for ($i = 0; $i -lt 10; $i++) {{
      Start-Sleep -Milliseconds 300
      $qs = Invoke-Native 'sc.exe' "query $ServiceName"
      if ($qs.Stdout -match 'STOPPED') {{ break }}
    }}
    Write-Log "Deleting existing service..."
    $del = Invoke-Native 'sc.exe' "delete $ServiceName"
    if ($del.Code -ne 0 -and $del.Code -ne 1060) {{
      Write-Log "Warning: sc delete returned $($del.Code)"
    }}
    Start-Sleep -Milliseconds 500
  }}

  Get-CimInstance Win32_Process -Filter "Name='{WINDOWS_SERVICE_EXE_NAME}'" -ErrorAction SilentlyContinue |
    Where-Object {{ $_.ExecutablePath -and $_.ExecutablePath.StartsWith("$ServiceDir\", [System.StringComparison]::OrdinalIgnoreCase) }} |
    ForEach-Object {{
      Write-Log "Terminating stale service process PID=$($_.ProcessId)"
      Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue
    }}
  Start-Sleep -Milliseconds 300

  if (-not (Test-Path -LiteralPath $ServiceDir -PathType Container)) {{
    New-Item -ItemType Directory -Path $ServiceDir -Force | Out-Null
  }}
  $item = Get-Item -LiteralPath $ServiceDir -Force
  if ($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) {{
    throw "Service directory is a reparse point/junction: $ServiceDir"
  }}

  # Lock down directory ACLs BEFORE copying binaries (well-known SIDs work on any Windows UI language).
  $acl = Invoke-Native 'icacls.exe' "`"$ServiceDir`" /inheritance:r /grant:r `"*S-1-5-18:(OI)(CI)F`" `"*S-1-5-32-544:(OI)(CI)F`" `"*S-1-5-32-545:(OI)(CI)RX`""
  if ($acl.Code -ne 0) {{
    throw "icacls завершился с ошибкой $($acl.Code): $($acl.Stderr) $($acl.Stdout)"
  }}

  Copy-Item -LiteralPath $DaemonSrc -Destination $DaemonDst -Force
  Copy-Item -LiteralPath $WintunSrc -Destination $WintunDst -Force
  $null = Invoke-Native 'icacls.exe' "`"$ServiceDir`" /reset /T"
  $acl2 = Invoke-Native 'icacls.exe' "`"$ServiceDir`" /inheritance:r /grant:r `"*S-1-5-18:(OI)(CI)F`" `"*S-1-5-32-544:(OI)(CI)F`" `"*S-1-5-32-545:(OI)(CI)RX`""
  if ($acl2.Code -ne 0) {{
    throw "icacls (post-copy) завершился с ошибкой $($acl2.Code): $($acl2.Stderr) $($acl2.Stdout)"
  }}
  Write-Log "Copied daemon and wintun.dll to $ServiceDir"

  $create = Invoke-Native 'sc.exe' $ScCreateArgs
  if ($create.Code -ne 0) {{
    throw "sc create завершился с ошибкой $($create.Code): $($create.Stdout) $($create.Stderr)"
  }}

  $null = Invoke-Native 'sc.exe' "description $ServiceName `"Vela VPN privileged TUN background service`""
  $null = Invoke-Native 'sc.exe' "failure $ServiceName reset= 86400 actions= restart/3000/restart/5000/none"

  $start = Invoke-Native 'sc.exe' "start $ServiceName"
  if ($start.Code -ne 0) {{
    throw "sc start вернул ошибку $($start.Code): $($start.Stdout) $($start.Stderr)"
  }}

  $isRunning = $false
  for ($i = 0; $i -lt 20; $i++) {{
    Start-Sleep -Milliseconds 500
    $chk = Invoke-Native 'sc.exe' "query $ServiceName"
    if ($chk.Stdout -match 'RUNNING') {{
      $isRunning = $true
      break
    }}
    if ($chk.Stdout -match 'STOPPED') {{
      Write-Log "Service transitioned to STOPPED before reaching RUNNING"
      break
    }}
  }}

  if (-not $isRunning) {{
    throw "Служба не перешла в состояние RUNNING за 10 секунд"
  }}

  Write-Log "SUCCESS: VelaVpnService is RUNNING"
  $exitCode = 0
}} catch {{
  Write-Log ("ERROR: " + $_.Exception.Message)
  $exitCode = 1
}} finally {{
  Write-Log "EXIT_CODE=$exitCode"
  Remove-Item -LiteralPath $SelfScript -Force -ErrorAction SilentlyContinue
}}
exit $exitCode
"#
    )
}

/// Generates the elevated PowerShell uninstaller script executed under UAC.
pub fn build_windows_uninstall_script(
    service_dir: &str,
    log_path: &str,
    self_script_path: &str,
) -> String {
    let dir_esc = ps_escape_single_quoted(service_dir.trim_end_matches(['\\', '/']));
    let log_esc = ps_escape_single_quoted(log_path);
    let self_esc = ps_escape_single_quoted(self_script_path);

    format!(
        r#"$ErrorActionPreference = 'Continue'
$ServiceName = '{WINDOWS_SERVICE_NAME}'
$ServiceDir = '{dir_esc}'
$LogPath = '{log_esc}'
$SelfScript = '{self_esc}'

$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText($LogPath, '', $utf8NoBom)

function Write-Log([string]$Msg) {{
  $line = ('[{{0:yyyy-MM-dd HH:mm:ss}}] {{1}}' -f (Get-Date), $Msg)
  [System.IO.File]::AppendAllText($LogPath, $line + [Environment]::NewLine, $utf8NoBom)
}}

function Invoke-Native([string]$FileName, [string]$Arguments) {{
  $psi = New-Object System.Diagnostics.ProcessStartInfo
  $psi.FileName = $FileName
  $psi.Arguments = $Arguments
  $psi.UseShellExecute = $false
  $psi.RedirectStandardOutput = $true
  $psi.RedirectStandardError = $true
  $psi.CreateNoWindow = $true
  $p = [System.Diagnostics.Process]::Start($psi)
  $stdout = $p.StandardOutput.ReadToEnd()
  $stderr = $p.StandardError.ReadToEnd()
  $p.WaitForExit()
  $outClean = ($stdout -replace '\r?\n', ' ').Trim()
  $errClean = ($stderr -replace '\r?\n', ' ').Trim()
  Write-Log ("CMD: $FileName $Arguments -> exit=$($p.ExitCode)")
  if ($outClean) {{ Write-Log ("STDOUT: $outClean") }}
  if ($errClean) {{ Write-Log ("STDERR: $errClean") }}
  return @{{ Code = $p.ExitCode; Stdout = $outClean; Stderr = $errClean }}
}}

$exitCode = 0
try {{
  Write-Log "Start VelaVpnService removal"
  $null = Invoke-Native 'sc.exe' "stop $ServiceName"
  for ($i = 0; $i -lt 10; $i++) {{
    Start-Sleep -Milliseconds 300
    $q = Invoke-Native 'sc.exe' "query $ServiceName"
    if ($q.Code -ne 0 -or $q.Stdout -match 'STOPPED') {{ break }}
  }}
  $del = Invoke-Native 'sc.exe' "delete $ServiceName"
  if ($del.Code -ne 0 -and $del.Code -ne 1060) {{
    throw "sc delete вернул ошибку $($del.Code): $($del.Stdout) $($del.Stderr)"
  }}
  Get-CimInstance Win32_Process -Filter "Name='{WINDOWS_SERVICE_EXE_NAME}'" -ErrorAction SilentlyContinue |
    Where-Object {{ $_.ExecutablePath -and $_.ExecutablePath.StartsWith($ServiceDir, [System.StringComparison]::OrdinalIgnoreCase) }} |
    ForEach-Object {{ Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }}
  for ($i = 0; $i -lt 6; $i++) {{
    if (-not (Test-Path -LiteralPath $ServiceDir)) {{ break }}
    Remove-Item -LiteralPath $ServiceDir -Recurse -Force -ErrorAction SilentlyContinue
    if (Test-Path -LiteralPath $ServiceDir) {{ Start-Sleep -Milliseconds 300 }}
  }}
  if (Test-Path -LiteralPath $ServiceDir) {{
    throw "Не удалось полностью удалить каталог службы: $ServiceDir (возможно, файлы заняты процессом)"
  }}
  Write-Log "SUCCESS: VelaVpnService removed"
}} catch {{
  Write-Log ("ERROR: " + $_.Exception.Message)
  $exitCode = 1
}} finally {{
  Write-Log "EXIT_CODE=$exitCode"
  Remove-Item -LiteralPath $SelfScript -Force -ErrorAction SilentlyContinue
}}
exit $exitCode
"#
    )
}

/// Extracts a concise, user-facing failure reason from the installer log / launcher output.
pub fn parse_install_error(log_text: &str, launcher_err: Option<&str>, exit_code: Option<i32>) -> String {
    let launcher_lower = launcher_err.unwrap_or("").to_lowercase();
    if exit_code == Some(1223)
        || launcher_lower.contains("uac_cancelled")
        || launcher_lower.contains("canceled by the user")
        || launcher_lower.contains("cancelled by the user")
        || launcher_lower.contains("отменена пользователем")
    {
        return "Отменено в запросе прав администратора (UAC)".to_string();
    }

    let mut error_lines = Vec::new();
    let mut last_lines = Vec::new();
    for line in log_text.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        // Strip leading timestamp `[YYYY-MM-DD HH:MM:SS] `
        let content = if trimmed.starts_with('[') {
            trimmed
                .split_once("] ")
                .map(|(_, rest)| rest)
                .unwrap_or(trimmed)
        } else {
            trimmed
        };
        if let Some(msg) = content.strip_prefix("ERROR: ") {
            error_lines.push(msg.trim().to_string());
        } else if !content.starts_with("EXIT_CODE=") {
            last_lines.push(content.to_string());
        }
    }

    if !error_lines.is_empty() {
        return error_lines.join(" · ");
    }

    if !last_lines.is_empty() {
        let start = last_lines.len().saturating_sub(2);
        return last_lines[start..].join(" | ");
    }

    if let Some(err) = launcher_err {
        let trimmed = err.trim();
        if !trimmed.is_empty() {
            return trimmed.to_string();
        }
    }

    match exit_code {
        Some(code) => format!("Установка службы завершилась с кодом {code}"),
        None => "Установка службы завершилась с неизвестной ошибкой".to_string(),
    }
}

#[cfg(windows)]
fn verify_windows_pipe_server_is_privileged(pipe: &std::fs::File) -> Result<(), String> {
    use std::os::windows::io::AsRawHandle;
    use windows_sys::Win32::Foundation::{LocalFree, HANDLE};
    use windows_sys::Win32::Security::Authorization::{GetSecurityInfo, SE_KERNEL_OBJECT};
    use windows_sys::Win32::Security::{
        CreateWellKnownSid, EqualSid, WinBuiltinAdministratorsSid, WinLocalSystemSid,
        OWNER_SECURITY_INFORMATION, PSID, PSECURITY_DESCRIPTOR,
    };

    let handle = pipe.as_raw_handle() as HANDLE;
    let mut owner_sid: PSID = std::ptr::null_mut();
    let mut sd: PSECURITY_DESCRIPTOR = std::ptr::null_mut();
    // Query pipe object owner directly via READ_CONTROL (no OpenProcess, no ACCESS_DENIED bypass).
    let status = unsafe {
        GetSecurityInfo(
            handle,
            SE_KERNEL_OBJECT,
            OWNER_SECURITY_INFORMATION,
            &mut owner_sid,
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            &mut sd,
        )
    };
    if status != 0 || owner_sid.is_null() || sd.is_null() {
        if !sd.is_null() {
            unsafe { LocalFree(sd as _) };
        }
        return Err(format!(
            "Не удалось проверить владельца IPC-канала (Win32 error {status})"
        ));
    }

    let mut sys_sid = [0u8; 68];
    let mut sys_len = sys_sid.len() as u32;
    let mut admin_sid = [0u8; 68];
    let mut admin_len = admin_sid.len() as u32;
    let sids_ok = unsafe {
        CreateWellKnownSid(
            WinLocalSystemSid,
            std::ptr::null_mut(),
            sys_sid.as_mut_ptr().cast(),
            &mut sys_len,
        ) != 0
            && CreateWellKnownSid(
                WinBuiltinAdministratorsSid,
                std::ptr::null_mut(),
                admin_sid.as_mut_ptr().cast(),
                &mut admin_len,
            ) != 0
    };
    let is_privileged = sids_ok
        && unsafe {
            EqualSid(owner_sid, sys_sid.as_mut_ptr().cast()) != 0
                || EqualSid(owner_sid, admin_sid.as_mut_ptr().cast()) != 0
        };
    unsafe { LocalFree(sd as _) };

    if is_privileged {
        Ok(())
    } else {
        Err("Отклонён неавторизованный IPC-сервер: владелец канала должен быть LocalSystem или Administrators".to_string())
    }
}

pub fn send_ipc(req: &IpcRequest<'_>) -> Result<IpcResponse, String> {
    let mut payload =
        serde_json::to_vec(req).map_err(|e| format!("failed to encode IPC request: {e}"))?;
    payload.push(b'\n');

    #[cfg(windows)]
    {
        use std::fs::OpenOptions;
        use std::sync::mpsc;
        use std::time::Duration;

        let timeout = match req.method {
            "start" | "stop" | "killswitch_enable" | "killswitch_disable" => Duration::from_secs(15),
            _ => Duration::from_secs(5),
        };
        let (tx, rx) = mpsc::channel();
        std::thread::spawn(move || {
            let res = (|| -> Result<IpcResponse, String> {
                let mut pipe = OpenOptions::new()
                    .read(true)
                    .write(true)
                    .open(WINDOWS_PIPE_PATH)
                    .map_err(|e| format!("IPC pipe unavailable: {e}"))?;
                verify_windows_pipe_server_is_privileged(&pipe)?;
                pipe.write_all(&payload)
                    .map_err(|e| format!("IPC write failed: {e}"))?;
                let mut reader = BufReader::new(pipe);
                let mut line = String::new();
                reader
                    .read_line(&mut line)
                    .map_err(|e| format!("IPC read failed: {e}"))?;
                serde_json::from_str::<IpcResponse>(&line)
                    .map_err(|e| format!("invalid IPC response: {e}"))
            })();
            let _ = tx.send(res);
        });
        rx.recv_timeout(timeout)
            .unwrap_or_else(|_| Err(format!("IPC request timed out after {}s", timeout.as_secs())))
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

pub fn get_service_status_with_resources(resource_dir: Option<&Path>) -> ServiceStatus {
    let wintun_present = check_wintun_present_with_resources(resource_dir);

    let (installed, running) = platform_service_state();
    let (ipc_reachable, version) = match send_ipc(&IpcRequest {
        id: "probe",
        method: "version",
        mode: None,
        protocol: None,
        config: None,
        kill_switch: None,
    }) {
        Ok(resp) if resp.ok => (true, resp.version),
        _ => (false, None),
    };

    let message = if ipc_reachable {
        "Установлена и работает (UAC не требуется)".to_string()
    } else if installed && running {
        #[cfg(windows)]
        {
            format!("Служба запущена, но IPC-канал {WINDOWS_PIPE_PATH} недоступен")
        }
        #[cfg(not(windows))]
        {
            format!("Служба запущена, но IPC-сокет {LINUX_SOCKET_PATH} недоступен")
        }
    } else if installed && !running {
        "Служба установлена, но остановлена".to_string()
    } else if !wintun_present {
        #[cfg(windows)]
        {
            "Не установлена · не найден wintun.dll (рядом с exe, в binaries/ или resource_dir)"
                .to_string()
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

pub fn get_service_status() -> ServiceStatus {
    get_service_status_with_resources(None)
}

#[cfg(windows)]
fn platform_service_state() -> (bool, bool) {
    use std::os::windows::process::CommandExt;
    use std::process::Command;
    let Ok(out) = Command::new("sc.exe")
        .args(["query", WINDOWS_SERVICE_NAME])
        .creation_flags(CREATE_NO_WINDOW)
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
    let installed = Path::new("/etc/systemd/system/vela-vpn.service").exists();
    let running = Command::new("systemctl")
        .args(["is-active", "--quiet", "vela-vpn.service"])
        .status()
        .map(|s| s.success())
        .unwrap_or(false);
    (installed, running)
}

#[cfg(windows)]
fn run_elevated_powershell_script(script_path: &Path, script_body: &str) -> (Option<i32>, String) {
    use std::fs::OpenOptions;
    use std::os::windows::fs::OpenOptionsExt;
    use std::os::windows::process::CommandExt;
    use std::process::Command;

    const FILE_SHARE_READ: u32 = 0x0000_0001;

    // Write UTF-8 with BOM exclusively into our per-run temp dir, then immediately acquire
    // a read-only handle (FILE_SHARE_READ only — blocks writes and deletes while allowing
    // PowerShell `-File` to read cleanly) and verify the file bytes before launching UAC.
    let mut bytes = vec![0xEF, 0xBB, 0xBF];
    bytes.extend_from_slice(script_body.as_bytes());
    let mut write_file = match OpenOptions::new()
        .write(true)
        .create_new(true)
        .share_mode(FILE_SHARE_READ)
        .open(script_path)
    {
        Ok(f) => f,
        Err(e) => {
            return (
                Some(1),
                format!("Не удалось создать временный скрипт установки: {e}"),
            );
        }
    };
    if let Err(e) = write_file.write_all(&bytes).and_then(|_| write_file.flush()) {
        drop(write_file);
        let _ = std::fs::remove_file(script_path);
        return (
            Some(1),
            format!("Не удалось записать временный скрипт установки: {e}"),
        );
    }
    drop(write_file);
    let mut read_lock = match OpenOptions::new()
        .read(true)
        .share_mode(FILE_SHARE_READ)
        .open(script_path)
    {
        Ok(f) => f,
        Err(e) => {
            let _ = std::fs::remove_file(script_path);
            return (
                Some(1),
                format!("Не удалось заблокировать временный скрипт установки: {e}"),
            );
        }
    };
    let mut verify_buf = Vec::with_capacity(bytes.len());
    if std::io::Read::read_to_end(&mut read_lock, &mut verify_buf).is_err() || verify_buf != bytes {
        drop(read_lock);
        let _ = std::fs::remove_file(script_path);
        return (
            Some(1),
            "Обнаружена попытка подмены временного скрипта установки".to_string(),
        );
    }

    let script_esc = ps_escape_single_quoted(&script_path.to_string_lossy());
    let launcher = format!(
        "try {{ $p = Start-Process -FilePath 'powershell.exe' -ArgumentList @('-NoProfile','-ExecutionPolicy','Bypass','-WindowStyle','Hidden','-File','{script_esc}') -Verb RunAs -Wait -PassThru -ErrorAction Stop; exit $p.ExitCode }} catch [System.ComponentModel.Win32Exception] {{ if ($_.Exception.NativeErrorCode -eq 1223) {{ [Console]::Error.WriteLine('UAC_CANCELLED'); exit 1223 }}; [Console]::Error.WriteLine($_.Exception.Message); exit 1 }} catch {{ [Console]::Error.WriteLine($_.Exception.Message); exit 1 }}"
    );

    let output = Command::new("powershell.exe")
        .args(["-NoProfile", "-ExecutionPolicy", "Bypass", "-Command", &launcher])
        .creation_flags(CREATE_NO_WINDOW)
        .output();

    // Release the read-lock handle and delete the temporary script.
    drop(read_lock);
    let _ = std::fs::remove_file(script_path);

    match output {
        Ok(out) => {
            let stderr = String::from_utf8_lossy(&out.stderr).trim().to_string();
            let stdout = String::from_utf8_lossy(&out.stdout).trim().to_string();
            let msg = if !stderr.is_empty() { stderr } else { stdout };
            (out.status.code(), msg)
        }
        Err(e) => (
            Some(1),
            format!("Не удалось запустить PowerShell для запроса прав администратора: {e}"),
        ),
    }
}

pub fn build_linux_install_command(daemon_path: &str) -> String {
    let sanitized = daemon_path.replace(['\r', '\n'], "");
    let src_esc = sanitized.replace('\'', "'\\''");
    let install_dir = "/usr/local/lib/vela-vpn";
    let install_bin = "/usr/local/lib/vela-vpn/vela-desktop-daemon";
    let unit = format!(
        "[Unit]\nDescription=Vela VPN TUN Service\nAfter=network-online.target\n\n[Service]\nExecStart=\"{install_bin}\" --service\nGroup=velavpn\nRestart=on-failure\nRuntimeDirectory=vela-vpn\nRuntimeDirectoryMode=0750\n\n[Install]\nWantedBy=multi-user.target\n"
    );
    let unit_esc = unit.replace('\'', "'\\''");
    format!(
        "set -e; install -d -o root -g root -m 0755 '{install_dir}'; install -o root -g root -m 0755 '{src_esc}' '{install_bin}'; (getent group velavpn >/dev/null || groupadd --system velavpn); if [ -n \"$PKEXEC_UID\" ]; then u=$(id -un \"$PKEXEC_UID\" 2>/dev/null || true); [ -n \"$u\" ] && usermod -aG velavpn \"$u\" || true; fi; printf %s '{unit_esc}' > /etc/systemd/system/vela-vpn.service && systemctl daemon-reload && systemctl enable --now vela-vpn.service"
    )
}

pub fn install_tun_service_with_resources(
    resource_dir: Option<&Path>,
) -> Result<ServiceStatus, String> {
    let daemon = CoreRunner::resolve_daemon_binary_with_resources(resource_dir).ok_or_else(|| {
        "Не найден бинарник vela-desktop-daemon (проверены директория exe, binaries/ и resource_dir)"
            .to_string()
    })?;

    #[cfg(windows)]
    {
        let wintun = resolve_wintun_dll_with_resources(resource_dir, Some(&daemon), false)
            .map_err(|paths| {
                let checked = paths
                    .iter()
                    .map(|p| p.display().to_string())
                    .collect::<Vec<_>>()
                    .join("; ");
                format!("Не найден wintun.dll по путям: {checked}")
            })?;

        let run_id = uuid::Uuid::new_v4();
        let run_dir = std::env::temp_dir().join(format!("vela-uac-{run_id}"));
        std::fs::create_dir(&run_dir)
            .map_err(|e| format!("Не удалось создать защищённую временную папку: {e}"))?;
        let script_path = run_dir.join("vela-install-service.ps1");
        let log_path = run_dir.join("vela-service-install.log");

        let script_body = build_windows_install_script(
            &daemon.to_string_lossy(),
            &wintun.to_string_lossy(),
            WINDOWS_SERVICE_DIR,
            &log_path.to_string_lossy(),
            &script_path.to_string_lossy(),
        );

        let (exit_code, launcher_err) = run_elevated_powershell_script(&script_path, &script_body);
        let log_text = std::fs::read_to_string(&log_path).unwrap_or_default();
        let _ = std::fs::remove_dir_all(&run_dir);

        if exit_code != Some(0) {
            return Err(parse_install_error(
                &log_text,
                Some(&launcher_err),
                exit_code,
            ));
        }

        // Give the freshly started service a brief window to open its Named Pipe.
        let mut status = get_service_status_with_resources(resource_dir);
        for _ in 0..6 {
            if status.ipc_reachable {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(500));
            status = get_service_status_with_resources(resource_dir);
        }

        if !status.ipc_reachable {
            let reason = parse_install_error(&log_text, Some(&launcher_err), exit_code);
            return Err(format!(
                "Служба завершила установку, но канал IPC ({WINDOWS_PIPE_PATH}) недоступен. Статус: {}. Подробности: {reason}",
                status.message
            ));
        }

        Ok(status)
    }

    #[cfg(not(windows))]
    {
        use std::process::Command;
        let cmd = build_linux_install_command(&daemon.display().to_string());
        let status = Command::new("pkexec")
            .args(["sh", "-c", &cmd])
            .status()
            .map_err(|e| format!("pkexec недоступен: {e}"))?;
        if !status.success() {
            return Err("Установка systemd-службы отменена или завершилась с ошибкой".to_string());
        }
        Ok(get_service_status_with_resources(resource_dir))
    }
}

pub fn install_tun_service() -> Result<ServiceStatus, String> {
    install_tun_service_with_resources(None)
}

pub fn uninstall_tun_service_with_resources(
    resource_dir: Option<&Path>,
) -> Result<ServiceStatus, String> {
    #[cfg(windows)]
    {
        let run_id = uuid::Uuid::new_v4();
        let run_dir = std::env::temp_dir().join(format!("vela-uac-{run_id}"));
        std::fs::create_dir(&run_dir)
            .map_err(|e| format!("Не удалось создать защищённую временную папку: {e}"))?;
        let script_path = run_dir.join("vela-uninstall-service.ps1");
        let log_path = run_dir.join("vela-service-uninstall.log");

        let script_body = build_windows_uninstall_script(
            WINDOWS_SERVICE_DIR,
            &log_path.to_string_lossy(),
            &script_path.to_string_lossy(),
        );

        let (exit_code, launcher_err) = run_elevated_powershell_script(&script_path, &script_body);
        let log_text = std::fs::read_to_string(&log_path).unwrap_or_default();
        let _ = std::fs::remove_dir_all(&run_dir);
        if exit_code != Some(0) {
            return Err(parse_install_error(
                &log_text,
                Some(&launcher_err),
                exit_code,
            ));
        }

        Ok(get_service_status_with_resources(resource_dir))
    }

    #[cfg(not(windows))]
    {
        use std::process::Command;
        let status = Command::new("pkexec")
            .args([
                "sh",
                "-c",
                "systemctl disable --now vela-vpn.service ; rm -f /etc/systemd/system/vela-vpn.service ; systemctl daemon-reload",
            ])
            .status()
            .map_err(|e| format!("pkexec недоступен: {e}"))?;
        if !status.success() {
            return Err("Удаление systemd-службы отменено или завершилось с ошибкой".to_string());
        }
        Ok(get_service_status_with_resources(resource_dir))
    }
}

pub fn uninstall_tun_service() -> Result<ServiceStatus, String> {
    uninstall_tun_service_with_resources(None)
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    #[test]
    fn builds_quoted_windows_bin_path() {
        let bin = build_windows_service_bin_path(r"C:\ProgramData\VelaVPN\service\");
        assert_eq!(
            bin,
            r#""C:\ProgramData\VelaVPN\service\vela-desktop-daemon.exe" --service"#
        );
    }

    #[test]
    fn install_script_contains_service_dir_acls_escaping_and_logging() {
        let script = build_windows_install_script(
            r"C:\Users\Олег O'Connor\AppData\Local\Vela\vela-desktop-daemon.exe",
            r"C:\Users\Олег O'Connor\AppData\Local\Vela\binaries\wintun.dll",
            WINDOWS_SERVICE_DIR,
            r"C:\Temp\vela-service-install.log",
            r"C:\Temp\vela-install-service.ps1",
        );

        assert!(script.contains(r"$ServiceDir = 'C:\ProgramData\VelaVPN\service'"));
        assert!(script.contains("O''Connor"));
        assert!(script.contains(
            r#"create VelaVpnService binPath= "\"C:\ProgramData\VelaVPN\service\vela-desktop-daemon.exe\" --service" start= auto DisplayName= "Vela VPN TUN Service""#
        ));
        assert!(script.contains("icacls.exe"));
        assert!(script.contains("*S-1-5-18:(OI)(CI)F"));
        assert!(script.contains("*S-1-5-32-544:(OI)(CI)F"));
        assert!(script.contains("*S-1-5-32-545:(OI)(CI)RX"));
        assert!(script.contains("sc.exe"));
        assert!(script.contains("start $ServiceName"));
        assert!(script.contains("vela-service-install.log"));
        assert!(script.contains("Remove-Item -LiteralPath $SelfScript"));
    }

    #[test]
    fn resolves_daemon_and_wintun_from_installed_and_dev_layouts() {
        let dir = tempdir().unwrap();
        let exe_dir = dir.path().join("installed");
        let res_dir = dir.path().join("resources");
        let res_bin = res_dir.join("binaries");
        std::fs::create_dir_all(&exe_dir).unwrap();
        std::fs::create_dir_all(&res_bin).unwrap();

        let fake_exe = exe_dir.join("Vela.exe");
        std::fs::write(&fake_exe, b"exe").unwrap();

        let daemon_names = [
            "vela-desktop-daemon.exe",
            "vela-desktop-daemon-x86_64-pc-windows-msvc.exe",
        ];

        // Dev target-triple sidecar next to exe
        let msvc_daemon = exe_dir.join("vela-desktop-daemon-x86_64-pc-windows-msvc.exe");
        std::fs::write(&msvc_daemon, b"daemon").unwrap();
        let cands = CoreRunner::build_daemon_candidates(
            Some(&fake_exe),
            Some(&res_dir),
            &daemon_names,
        );
        assert_eq!(cands.into_iter().find(|p| p.is_file()), Some(msvc_daemon));

        // Installed plain name wins when present
        let plain_daemon = exe_dir.join("vela-desktop-daemon.exe");
        std::fs::write(&plain_daemon, b"daemon").unwrap();
        let cands2 = CoreRunner::build_daemon_candidates(
            Some(&fake_exe),
            Some(&res_dir),
            &daemon_names,
        );
        assert_eq!(
            cands2.into_iter().find(|p| p.is_file()),
            Some(plain_daemon.clone())
        );

        // wintun.dll inside resource_dir/binaries/
        let wintun = res_bin.join("wintun.dll");
        std::fs::write(&wintun, b"dll").unwrap();
        let wintun_cands =
            build_wintun_candidates(Some(&plain_daemon), Some(&fake_exe), Some(&res_dir), false);
        assert_eq!(wintun_cands.into_iter().find(|p| p.is_file()), Some(wintun));
    }

    #[test]
    fn builds_linux_unit_with_velavpn_group_and_runtime_dir() {
        let cmd = build_linux_install_command("/usr/local/bin/vela-desktop-daemon");
        assert!(cmd.contains("groupadd --system velavpn"));
        assert!(cmd.contains("usermod -aG velavpn"));
        assert!(cmd.contains("Group=velavpn"));
        assert!(cmd.contains("RuntimeDirectoryMode=0750"));
    }

    #[test]
    fn parses_uac_cancel_and_sc_errors() {
        assert_eq!(
            parse_install_error("", Some("UAC_CANCELLED"), Some(1223)),
            "Отменено в запросе прав администратора (UAC)"
        );
        let log = "[2026-12-27 22:00:00] CMD: sc.exe start VelaVpnService -> exit=1053\n[2026-12-27 22:00:00] ERROR: sc start вернул ошибку 1053: The service did not respond in time\n[2026-12-27 22:00:00] EXIT_CODE=1\n";
        assert_eq!(
            parse_install_error(log, None, Some(1)),
            "sc start вернул ошибку 1053: The service did not respond in time"
        );
    }
}
