use crate::models::PersistedState;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};

const STATE_FILE_NAME: &str = "state.json";

#[derive(Clone, Debug)]
pub struct Storage {
    state_path: PathBuf,
    app_data_dir: PathBuf,
}

impl Storage {
    pub fn new(app_data_dir: PathBuf) -> Result<Self, String> {
        fs::create_dir_all(&app_data_dir)
            .map_err(|e| format!("failed to create app data dir: {e}"))?;
        let state_path = app_data_dir.join(STATE_FILE_NAME);
        Ok(Self {
            state_path,
            app_data_dir,
        })
    }

    pub fn app_data_dir(&self) -> &Path {
        &self.app_data_dir
    }

    pub fn runtime_dir(&self) -> Result<PathBuf, String> {
        let dir = self.app_data_dir.join("runtime");
        fs::create_dir_all(&dir).map_err(|e| format!("failed to create runtime dir: {e}"))?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(&dir, fs::Permissions::from_mode(0o700));
        }
        Ok(dir)
    }

    /// Removes leftover `ping-*.json` and `run-*.json` temp credential files from unclean exits.
    pub fn cleanup_stale_ping_files(&self) {
        let dir = self.app_data_dir.join("runtime");
        let Ok(entries) = fs::read_dir(&dir) else {
            return;
        };
        for entry in entries.flatten() {
            let path = entry.path();
            if path.is_file() {
                if let Some(name) = path.file_name().and_then(|n| n.to_str()) {
                    if (name.starts_with("ping-") || name.starts_with("run-")) && name.ends_with(".json") {
                        let _ = fs::remove_file(&path);
                    }
                }
            }
        }
    }

    pub fn load(&self) -> PersistedState {
        let raw = match fs::read_to_string(&self.state_path) {
            Ok(s) => s,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => return PersistedState::default(),
            Err(_) => {
                // Preserve unreadable state file before returning defaults so data is never silently lost.
                let ts = std::time::SystemTime::now()
                    .duration_since(std::time::UNIX_EPOCH)
                    .map(|d| d.as_secs())
                    .unwrap_or(0);
                let backup_path = self
                    .app_data_dir
                    .join(format!("{STATE_FILE_NAME}.unreadable-{ts}.bak"));
                let _ = fs::copy(&self.state_path, backup_path);
                return PersistedState::default();
            }
        };
        match serde_json::from_str(&raw) {
            Ok(state) => state,
            Err(_) => {
                // Preserve corrupt state instead of silently losing all user data on next save.
                let ts = std::time::SystemTime::now()
                    .duration_since(std::time::UNIX_EPOCH)
                    .map(|d| d.as_secs())
                    .unwrap_or(0);
                let backup_path = self
                    .app_data_dir
                    .join(format!("{STATE_FILE_NAME}.corrupt-{ts}.bak"));
                let _ = fs::copy(&self.state_path, backup_path);
                PersistedState::default()
            }
        }
    }

    /// Writes `state.json` atomically via temp file + rename so crashes never
    /// corrupt user subscriptions or server lists.
    pub fn save(&self, state: &PersistedState) -> Result<(), String> {
        let serialized = serde_json::to_vec_pretty(state)
            .map_err(|e| format!("failed to serialize state: {e}"))?;
        let tmp_path =
            self.app_data_dir
                .join(format!("{}.{}.tmp", STATE_FILE_NAME, uuid::Uuid::new_v4()));

        {
            let mut opts = fs::OpenOptions::new();
            opts.write(true).create(true).truncate(true);
            #[cfg(unix)]
            {
                use std::os::unix::fs::OpenOptionsExt;
                opts.mode(0o600);
            }
            let mut file = opts
                .open(&tmp_path)
                .map_err(|e| format!("failed to create temp state file: {e}"))?;
            file.write_all(&serialized)
                .map_err(|e| format!("failed to write temp state file: {e}"))?;
            let _ = file.sync_all();
        }

        if let Err(err) = fs::rename(&tmp_path, &self.state_path) {
            #[cfg(windows)]
            {
                // Atomic replace on Windows without unlinking the target first.
                use std::ffi::OsStr;
                use std::os::windows::ffi::OsStrExt;
                use windows_sys::Win32::Storage::FileSystem::{
                    MoveFileExW, MOVEFILE_REPLACE_EXISTING, MOVEFILE_WRITE_THROUGH,
                };
                let src: Vec<u16> = OsStr::new(&tmp_path)
                    .encode_wide()
                    .chain(Some(0))
                    .collect();
                let dst: Vec<u16> = OsStr::new(&self.state_path)
                    .encode_wide()
                    .chain(Some(0))
                    .collect();
                let ok = unsafe {
                    MoveFileExW(
                        src.as_ptr(),
                        dst.as_ptr(),
                        MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH,
                    )
                };
                if ok != 0 {
                    return Ok(());
                }
            }
            let _ = fs::remove_file(&tmp_path);
            return Err(format!("failed to replace state file: {err}"));
        }

        Ok(())
    }
}

pub fn write_private_file(path: &Path, content: &[u8]) -> Result<(), String> {
    let mut opts = fs::OpenOptions::new();
    opts.write(true).create(true).truncate(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.mode(0o600);
    }
    let mut file = opts
        .open(path)
        .map_err(|e| format!("failed to create private file: {e}"))?;
    file.write_all(content)
        .map_err(|e| format!("failed to write private file: {e}"))?;
    let _ = file.sync_all();
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::models::{DesktopServer, DesktopSubscription};
    use vela_core::parser::parse_uri;

    #[test]
    fn atomic_save_and_load_roundtrip() {
        let dir = tempfile::tempdir().unwrap();
        let storage = Storage::new(dir.path().to_path_buf()).unwrap();
        let spec = parse_uri("vless://11111111-2222-3333-4444-555555555555@de.example.com:443?security=tls&type=tcp#DE-1").unwrap();
        let mut state = PersistedState::default();
        state.subscriptions.push(DesktopSubscription {
            id: "sub-1".into(),
            name: "Main".into(),
            url: None,
            upload_bytes: 100,
            download_bytes: 200,
            total_bytes: 1000,
            expire_epoch_sec: 0,
            updated_at_ms: 123,
            server_count: 1,
        });
        state.servers.push(DesktopServer::from_spec(
            "srv-1".into(),
            Some("sub-1".into()),
            spec,
        ));
        state.selected_server_id = Some("srv-1".into());
        state.settings.proxy_port = 10900;

        storage.save(&state).unwrap();
        let loaded = storage.load();
        assert_eq!(loaded.servers.len(), 1);
        assert_eq!(loaded.selected_server_id.as_deref(), Some("srv-1"));
        assert_eq!(loaded.settings.proxy_port, 10900);
        assert_eq!(loaded.subscriptions[0].name, "Main");
    }
}
