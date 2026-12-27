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

    pub fn load(&self) -> PersistedState {
        let Ok(raw) = fs::read_to_string(&self.state_path) else {
            return PersistedState::default();
        };
        serde_json::from_str(&raw).unwrap_or_default()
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
            let mut file = fs::File::create(&tmp_path)
                .map_err(|e| format!("failed to create temp state file: {e}"))?;
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                let _ = file.set_permissions(fs::Permissions::from_mode(0o600));
            }
            file.write_all(&serialized)
                .map_err(|e| format!("failed to write temp state file: {e}"))?;
            let _ = file.sync_all();
        }

        if let Err(err) = fs::rename(&tmp_path, &self.state_path) {
            // On Windows rename over an existing file can fail in rare cases; replace cleanly.
            if self.state_path.exists() {
                let _ = fs::remove_file(&self.state_path);
                if fs::rename(&tmp_path, &self.state_path).is_ok() {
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
    let mut file =
        fs::File::create(path).map_err(|e| format!("failed to create private file: {e}"))?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = file.set_permissions(fs::Permissions::from_mode(0o600));
    }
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
