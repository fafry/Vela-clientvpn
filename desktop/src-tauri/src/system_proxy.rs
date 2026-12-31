use serde::{Deserialize, Serialize};
use std::fs;
use std::path::PathBuf;
use std::sync::Mutex;

const BACKUP_FILE_NAME: &str = "proxy_backup.json";

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase")]
pub struct ProxyBackup {
    pub proxy_enable: u32,
    pub proxy_server: Option<String>,
    pub proxy_override: Option<String>,
    #[cfg(not(windows))]
    pub gnome_mode: Option<String>,
    #[cfg(not(windows))]
    #[serde(default)]
    pub gnome_http_host: Option<String>,
    #[cfg(not(windows))]
    #[serde(default)]
    pub gnome_http_port: Option<String>,
    #[cfg(not(windows))]
    #[serde(default)]
    pub gnome_https_host: Option<String>,
    #[cfg(not(windows))]
    #[serde(default)]
    pub gnome_https_port: Option<String>,
    #[cfg(not(windows))]
    #[serde(default)]
    pub gnome_socks_host: Option<String>,
    #[cfg(not(windows))]
    #[serde(default)]
    pub gnome_socks_port: Option<String>,
}

pub struct SystemProxyManager {
    backup_path: PathBuf,
    backup: Mutex<Option<ProxyBackup>>,
    applied: Mutex<bool>,
}

impl SystemProxyManager {
    pub fn new(app_data_dir: PathBuf) -> Self {
        let backup_path = app_data_dir.join(BACKUP_FILE_NAME);
        Self {
            backup_path,
            backup: Mutex::new(None),
            applied: Mutex::new(false),
        }
    }

    pub fn is_applied(&self) -> bool {
        *self.applied.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// Restores any leftover proxy backup left by an unclean crash on startup.
    pub fn recover_stale_backup(&self) -> Result<bool, String> {
        if !self.backup_path.exists() {
            return Ok(false);
        }
        let Ok(raw) = fs::read_to_string(&self.backup_path) else {
            let _ = fs::remove_file(&self.backup_path);
            return Ok(false);
        };
        let Ok(backup) = serde_json::from_str::<ProxyBackup>(&raw) else {
            let _ = fs::remove_file(&self.backup_path);
            return Ok(false);
        };
        platform::restore(&backup)?;
        let _ = fs::remove_file(&self.backup_path);
        Ok(true)
    }

    pub fn enable(&self, socks_port: u16, http_port: u16) -> Result<(), String> {
        let mut applied_guard = self.applied.lock().unwrap_or_else(|e| e.into_inner());
        let mut backup_guard = self.backup.lock().unwrap_or_else(|e| e.into_inner());

        if backup_guard.is_none() {
            let prev = platform::snapshot()?;
            if let Ok(json) = serde_json::to_vec(&prev) {
                let _ = fs::write(&self.backup_path, json);
            }
            *backup_guard = Some(prev);
        }

        platform::apply(socks_port, http_port)?;
        *applied_guard = true;
        Ok(())
    }

    pub fn disable(&self) -> Result<(), String> {
        let mut applied_guard = self.applied.lock().unwrap_or_else(|e| e.into_inner());
        let mut backup_guard = self.backup.lock().unwrap_or_else(|e| e.into_inner());

        if !*applied_guard && backup_guard.is_none() {
            return Ok(());
        }

        let backup = backup_guard.take().unwrap_or_default();
        let res = platform::restore(&backup);
        *applied_guard = false;
        let _ = fs::remove_file(&self.backup_path);
        res
    }
}

impl Drop for SystemProxyManager {
    fn drop(&mut self) {
        let _ = self.disable();
    }
}

#[cfg(windows)]
mod platform {
    use super::ProxyBackup;
    use std::ffi::OsStr;
    use std::os::windows::ffi::OsStrExt;
    use std::ptr;
    use windows_sys::Win32::Foundation::ERROR_SUCCESS;
    use windows_sys::Win32::Networking::WinInet::{
        InternetSetOptionW, INTERNET_OPTION_REFRESH, INTERNET_OPTION_SETTINGS_CHANGED,
    };
    use windows_sys::Win32::System::Registry::{
        RegCloseKey, RegDeleteValueW, RegOpenKeyExW, RegQueryValueExW, RegSetValueExW, HKEY,
        HKEY_CURRENT_USER, KEY_READ, KEY_WRITE, REG_DWORD, REG_SZ,
    };

    const SUBKEY: &str = r"Software\Microsoft\Windows\CurrentVersion\Internet Settings";
    const PROXY_OVERRIDE: &str = "localhost;127.*;10.*;172.16.*;172.17.*;172.18.*;172.19.*;172.20.*;172.21.*;172.22.*;172.23.*;172.24.*;172.25.*;172.26.*;172.27.*;172.28.*;172.29.*;172.30.*;172.31.*;192.168.*;<local>";

    fn to_wide(s: &str) -> Vec<u16> {
        OsStr::new(s).encode_wide().chain(Some(0)).collect()
    }

    fn open_key(access: u32) -> Result<HKEY, String> {
        let subkey = to_wide(SUBKEY);
        let mut hkey: HKEY = ptr::null_mut();
        let status =
            unsafe { RegOpenKeyExW(HKEY_CURRENT_USER, subkey.as_ptr(), 0, access, &mut hkey) };
        if status != ERROR_SUCCESS {
            return Err(format!("RegOpenKeyExW failed with code {status}"));
        }
        Ok(hkey)
    }

    fn read_dword(hkey: HKEY, name: &str) -> u32 {
        let wname = to_wide(name);
        let mut val: u32 = 0;
        let mut size: u32 = std::mem::size_of::<u32>() as u32;
        let mut kind: u32 = 0;
        let status = unsafe {
            RegQueryValueExW(
                hkey,
                wname.as_ptr(),
                ptr::null_mut(),
                &mut kind,
                (&mut val as *mut u32).cast::<u8>(),
                &mut size,
            )
        };
        if status == ERROR_SUCCESS && kind == REG_DWORD {
            val
        } else {
            0
        }
    }

    fn read_sz(hkey: HKEY, name: &str) -> Option<String> {
        let wname = to_wide(name);
        let mut size: u32 = 0;
        let mut kind: u32 = 0;
        let status = unsafe {
            RegQueryValueExW(
                hkey,
                wname.as_ptr(),
                ptr::null_mut(),
                &mut kind,
                ptr::null_mut(),
                &mut size,
            )
        };
        if status != ERROR_SUCCESS || kind != REG_SZ || size == 0 {
            return None;
        }
        let mut buf = vec![0u16; (size as usize).div_ceil(2)];
        let status = unsafe {
            RegQueryValueExW(
                hkey,
                wname.as_ptr(),
                ptr::null_mut(),
                &mut kind,
                buf.as_mut_ptr().cast::<u8>(),
                &mut size,
            )
        };
        if status != ERROR_SUCCESS {
            return None;
        }
        let end = buf.iter().position(|&c| c == 0).unwrap_or(buf.len());
        Some(String::from_utf16_lossy(&buf[..end]))
    }

    fn write_dword(hkey: HKEY, name: &str, value: u32) -> Result<(), String> {
        let wname = to_wide(name);
        let bytes = value.to_le_bytes();
        let status = unsafe {
            RegSetValueExW(
                hkey,
                wname.as_ptr(),
                0,
                REG_DWORD,
                bytes.as_ptr(),
                bytes.len() as u32,
            )
        };
        if status != ERROR_SUCCESS {
            return Err(format!("RegSetValueExW({name}) failed: {status}"));
        }
        Ok(())
    }

    fn write_sz(hkey: HKEY, name: &str, value: &str) -> Result<(), String> {
        let wname = to_wide(name);
        let wval = to_wide(value);
        let status = unsafe {
            RegSetValueExW(
                hkey,
                wname.as_ptr(),
                0,
                REG_SZ,
                wval.as_ptr().cast::<u8>(),
                (wval.len() * 2) as u32,
            )
        };
        if status != ERROR_SUCCESS {
            return Err(format!("RegSetValueExW({name}) failed: {status}"));
        }
        Ok(())
    }

    fn delete_value(hkey: HKEY, name: &str) {
        let wname = to_wide(name);
        unsafe {
            let _ = RegDeleteValueW(hkey, wname.as_ptr());
        }
    }

    fn refresh_wininet() {
        unsafe {
            let _ = InternetSetOptionW(
                ptr::null_mut(),
                INTERNET_OPTION_SETTINGS_CHANGED,
                ptr::null_mut(),
                0,
            );
            let _ =
                InternetSetOptionW(ptr::null_mut(), INTERNET_OPTION_REFRESH, ptr::null_mut(), 0);
        }
    }

    pub fn snapshot() -> Result<ProxyBackup, String> {
        let hkey = open_key(KEY_READ)?;
        let backup = ProxyBackup {
            proxy_enable: read_dword(hkey, "ProxyEnable"),
            proxy_server: read_sz(hkey, "ProxyServer"),
            proxy_override: read_sz(hkey, "ProxyOverride"),
        };
        unsafe {
            let _ = RegCloseKey(hkey);
        }
        Ok(backup)
    }

    pub fn apply(_socks_port: u16, http_port: u16) -> Result<(), String> {
        let hkey = open_key(KEY_WRITE)?;
        let server = format!("127.0.0.1:{http_port}");
        let res = (|| {
            write_sz(hkey, "ProxyServer", &server)?;
            write_sz(hkey, "ProxyOverride", PROXY_OVERRIDE)?;
            write_dword(hkey, "ProxyEnable", 1)?;
            Ok(())
        })();
        unsafe {
            let _ = RegCloseKey(hkey);
        }
        refresh_wininet();
        res
    }

    pub fn restore(backup: &ProxyBackup) -> Result<(), String> {
        let hkey = open_key(KEY_WRITE)?;
        let res = (|| {
            write_dword(hkey, "ProxyEnable", backup.proxy_enable)?;
            match backup.proxy_server.as_deref() {
                Some(v) => write_sz(hkey, "ProxyServer", v)?,
                None => delete_value(hkey, "ProxyServer"),
            }
            match backup.proxy_override.as_deref() {
                Some(v) => write_sz(hkey, "ProxyOverride", v)?,
                None => delete_value(hkey, "ProxyOverride"),
            }
            Ok(())
        })();
        unsafe {
            let _ = RegCloseKey(hkey);
        }
        refresh_wininet();
        res
    }
}

#[cfg(not(windows))]
mod platform {
    use super::ProxyBackup;
    use std::process::Command;

    fn gsettings_get(schema: &str, key: &str) -> Option<String> {
        let out = Command::new("gsettings")
            .args(["get", schema, key])
            .output()
            .ok()?;
        if !out.status.success() {
            return None;
        }
        Some(String::from_utf8_lossy(&out.stdout).trim().to_string())
    }

    fn gsettings_set(schema: &str, key: &str, value: &str) -> Result<(), String> {
        let out = Command::new("gsettings")
            .args(["set", schema, key, value])
            .output()
            .map_err(|e| format!("gsettings unavailable: {e}"))?;
        if !out.status.success() {
            return Err(format!(
                "gsettings set {schema} {key} failed: {}",
                String::from_utf8_lossy(&out.stderr).trim()
            ));
        }
        Ok(())
    }

    pub fn snapshot() -> Result<ProxyBackup, String> {
        Ok(ProxyBackup {
            proxy_enable: 0,
            proxy_server: None,
            proxy_override: None,
            gnome_mode: gsettings_get("org.gnome.system.proxy", "mode"),
            gnome_http_host: gsettings_get("org.gnome.system.proxy.http", "host"),
            gnome_http_port: gsettings_get("org.gnome.system.proxy.http", "port"),
            gnome_https_host: gsettings_get("org.gnome.system.proxy.https", "host"),
            gnome_https_port: gsettings_get("org.gnome.system.proxy.https", "port"),
            gnome_socks_host: gsettings_get("org.gnome.system.proxy.socks", "host"),
            gnome_socks_port: gsettings_get("org.gnome.system.proxy.socks", "port"),
        })
    }

    pub fn apply(socks_port: u16, http_port: u16) -> Result<(), String> {
        if gsettings_get("org.gnome.system.proxy", "mode").is_none() {
            // Non-GNOME desktop: safe no-op stub (env vars HTTP_PROXY / ALL_PROXY remain available).
            return Ok(());
        }
        gsettings_set("org.gnome.system.proxy.http", "host", "'127.0.0.1'")?;
        gsettings_set(
            "org.gnome.system.proxy.http",
            "port",
            &http_port.to_string(),
        )?;
        gsettings_set("org.gnome.system.proxy.https", "host", "'127.0.0.1'")?;
        gsettings_set(
            "org.gnome.system.proxy.https",
            "port",
            &http_port.to_string(),
        )?;
        gsettings_set("org.gnome.system.proxy.socks", "host", "'127.0.0.1'")?;
        gsettings_set(
            "org.gnome.system.proxy.socks",
            "port",
            &socks_port.to_string(),
        )?;
        gsettings_set("org.gnome.system.proxy", "mode", "'manual'")?;
        Ok(())
    }

    pub fn restore(backup: &ProxyBackup) -> Result<(), String> {
        if gsettings_get("org.gnome.system.proxy", "mode").is_none() {
            return Ok(());
        }
        if let Some(ref host) = backup.gnome_http_host {
            let _ = gsettings_set("org.gnome.system.proxy.http", "host", host);
        }
        if let Some(ref port) = backup.gnome_http_port {
            let _ = gsettings_set("org.gnome.system.proxy.http", "port", port);
        }
        if let Some(ref host) = backup.gnome_https_host {
            let _ = gsettings_set("org.gnome.system.proxy.https", "host", host);
        }
        if let Some(ref port) = backup.gnome_https_port {
            let _ = gsettings_set("org.gnome.system.proxy.https", "port", port);
        }
        if let Some(ref host) = backup.gnome_socks_host {
            let _ = gsettings_set("org.gnome.system.proxy.socks", "host", host);
        }
        if let Some(ref port) = backup.gnome_socks_port {
            let _ = gsettings_set("org.gnome.system.proxy.socks", "port", port);
        }
        let mode = backup.gnome_mode.as_deref().unwrap_or("'none'");
        let _ = gsettings_set("org.gnome.system.proxy", "mode", mode);
        Ok(())
    }
}
