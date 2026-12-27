use std::collections::BTreeSet;

/// Returns a deduplicated, sorted list of user-facing running process names
/// without pulling in heavy OS telemetry crates.
pub fn list_running_processes() -> Vec<String> {
    let mut set = BTreeSet::new();

    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        use std::process::Command;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        if let Ok(out) = Command::new("tasklist")
            .args(["/FO", "CSV", "/NH"])
            .creation_flags(CREATE_NO_WINDOW)
            .output()
        {
            let text = String::from_utf8_lossy(&out.stdout);
            for line in text.lines() {
                if let Some(rest) = line.strip_prefix('"') {
                    if let Some((name, _)) = rest.split_once('"') {
                        let lower = name.trim().to_lowercase();
                        if !lower.is_empty()
                            && !matches!(
                                lower.as_str(),
                                "system"
                                    | "system idle process"
                                    | "registry"
                                    | "smss.exe"
                                    | "csrss.exe"
                                    | "wininit.exe"
                                    | "services.exe"
                                    | "lsass.exe"
                                    | "svchost.exe"
                                    | "conhost.exe"
                                    | "tasklist.exe"
                            )
                        {
                            set.insert(name.trim().to_string());
                        }
                    }
                }
            }
        }
    }

    #[cfg(not(windows))]
    {
        if let Ok(entries) = std::fs::read_dir("/proc") {
            for entry in entries.flatten() {
                let name = entry.file_name();
                let is_pid = name.to_string_lossy().chars().all(|c| c.is_ascii_digit());
                if !is_pid {
                    continue;
                }
                if let Ok(comm) = std::fs::read_to_string(entry.path().join("comm")) {
                    let trimmed = comm.trim();
                    if !trimmed.is_empty()
                        && !trimmed.starts_with("kworker")
                        && !trimmed.starts_with("ksoftirqd")
                        && !trimmed.starts_with("rcu_")
                    {
                        set.insert(trimmed.to_string());
                    }
                }
            }
        }
    }

    set.into_iter().collect()
}
