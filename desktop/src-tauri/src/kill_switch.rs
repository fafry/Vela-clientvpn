use serde::{Deserialize, Serialize};
use std::fs;
use std::net::{IpAddr, ToSocketAddrs};
use std::path::PathBuf;
use std::sync::Mutex;

const BACKUP_FILE_NAME: &str = "killswitch_backup.json";

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase")]
struct KillSwitchBackup {
    domain_policy: Option<String>,
    private_policy: Option<String>,
    public_policy: Option<String>,
}

pub struct KillSwitchManager {
    op_mu: Mutex<()>,
    active: Mutex<bool>,
    backup_path: Mutex<Option<PathBuf>>,
}

impl Default for KillSwitchManager {
    fn default() -> Self {
        Self {
            op_mu: Mutex::new(()),
            active: Mutex::new(false),
            backup_path: Mutex::new(None),
        }
    }
}

/// Resolves a hostname or literal IP address into unique, non-loopback IPv4/IPv6 addresses.
pub fn resolve_endpoint_ips(raw_host: Option<&str>) -> Vec<IpAddr> {
    let Some(raw) = raw_host else {
        return Vec::new();
    };
    let host = raw.trim().trim_start_matches('[').trim_end_matches(']');
    if host.is_empty() {
        return Vec::new();
    }
    if let Ok(ip) = host.parse::<IpAddr>() {
        return if ip.is_loopback() || ip.is_unspecified() {
            Vec::new()
        } else {
            vec![ip]
        };
    }

    let mut out = Vec::new();
    if let Ok(addrs) = (host, 443u16).to_socket_addrs() {
        for sock in addrs {
            let ip = sock.ip();
            if !ip.is_loopback() && !ip.is_unspecified() && !out.contains(&ip) {
                out.push(ip);
            }
        }
    }
    out
}

/// Parses `netsh advfirewall show allprofiles firewallpolicy` output into
/// `(domain, private, public)` policies normalized as `blockinbound,allowoutbound`.
/// Works across English and localized Windows UI outputs by matching known policy tokens.
#[cfg_attr(not(windows), allow(dead_code))]
pub fn parse_windows_firewall_policies(output: &str) -> Vec<String> {
    let mut policies = Vec::new();
    for line in output.lines() {
        let lower = line.to_ascii_lowercase();
        if let Some(tok) = lower
            .split_whitespace()
            .find(|t| t.contains(',') && (t.contains("inbound") || t.contains("outbound")))
        {
            policies.push(tok.trim().to_string());
        }
    }
    policies
}

impl KillSwitchManager {
    pub fn new(app_data_dir: PathBuf) -> Self {
        Self {
            op_mu: Mutex::new(()),
            active: Mutex::new(false),
            backup_path: Mutex::new(Some(app_data_dir.join(BACKUP_FILE_NAME))),
        }
    }

    pub fn set_app_data_dir(&self, app_data_dir: PathBuf) {
        *self.backup_path.lock().unwrap_or_else(|e| e.into_inner()) =
            Some(app_data_dir.join(BACKUP_FILE_NAME));
    }

    pub fn is_active(&self) -> bool {
        *self.active.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn get_backup_path(&self) -> Option<PathBuf> {
        self.backup_path
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }

    /// Cleans up leftover Kill Switch rules/policy after an unclean crash or power loss.
    pub fn recover_stale_state(&self) -> Result<bool, String> {
        let _op = self.op_mu.lock().unwrap_or_else(|e| e.into_inner());
        let Some(path) = self.get_backup_path() else {
            return Ok(false);
        };
        if !path.exists() {
            return Ok(false);
        }
        let backup = fs::read_to_string(&path)
            .ok()
            .and_then(|raw| serde_json::from_str::<KillSwitchBackup>(&raw).ok())
            .unwrap_or_default();
        platform::disable(Some(&backup))?;
        let _ = fs::remove_file(&path);
        *self.active.lock().unwrap_or_else(|e| e.into_inner()) = false;
        Ok(true)
    }

    pub fn enable(&self, server_host: Option<&str>) -> Result<(), String> {
        let _op = self.op_mu.lock().unwrap_or_else(|e| e.into_inner());
        let resolved_ips = resolve_endpoint_ips(server_host);

        // Preserve the original policy backup if Kill Switch is already active.
        let already_active = *self.active.lock().unwrap_or_else(|e| e.into_inner());
        let backup = if already_active {
            self.get_backup_path()
                .and_then(|p| fs::read_to_string(&p).ok())
                .and_then(|raw| serde_json::from_str::<KillSwitchBackup>(&raw).ok())
                .unwrap_or_else(platform::snapshot_policy)
        } else {
            platform::snapshot_policy()
        };
        if !already_active {
            if let Some(path) = self.get_backup_path() {
                if let Ok(json) = serde_json::to_vec(&backup) {
                    let _ = fs::write(&path, json);
                }
            }
        }

        if let Err(err) = platform::enable(&resolved_ips) {
            let _ = platform::disable(Some(&backup));
            if let Some(path) = self.get_backup_path() {
                let _ = fs::remove_file(path);
            }
            *self.active.lock().unwrap_or_else(|e| e.into_inner()) = false;
            return Err(err);
        }

        *self.active.lock().unwrap_or_else(|e| e.into_inner()) = true;
        Ok(())
    }

    pub fn disable(&self) -> Result<(), String> {
        let _op = self.op_mu.lock().unwrap_or_else(|e| e.into_inner());
        let is_active = *self.active.lock().unwrap_or_else(|e| e.into_inner());
        let backup_path = self.get_backup_path();
        let has_backup_file = backup_path.as_ref().map(|p| p.exists()).unwrap_or(false);
        if !is_active && !has_backup_file {
            return Ok(());
        }
        let backup_opt = backup_path.as_ref().and_then(|p| {
            fs::read_to_string(p)
                .ok()
                .and_then(|raw| serde_json::from_str::<KillSwitchBackup>(&raw).ok())
        });
        let res = platform::disable(backup_opt.as_ref());
        // Only remove the policy backup and clear active state when firewall restore actually succeeded.
        if res.is_ok() {
            if let Some(path) = backup_path {
                let _ = fs::remove_file(path);
            }
            *self.active.lock().unwrap_or_else(|e| e.into_inner()) = false;
        }
        res
    }
}

impl Drop for KillSwitchManager {
    fn drop(&mut self) {
        let _ = self.disable();
    }
}

#[cfg(windows)]
mod platform {
    use super::{parse_windows_firewall_policies, KillSwitchBackup};
    use std::net::IpAddr;
    use std::os::windows::process::CommandExt;
    use std::process::Command;

    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    const DEFAULT_FALLBACK_POLICY: &str = "blockinbound,allowoutbound";

    const RULES: &[&str] = &[
        "VelaKillSwitch_AllowLoopback",
        "VelaKillSwitch_AllowLAN",
        "VelaKillSwitch_AllowLAN6",
        "VelaKillSwitch_AllowVPN",
        "VelaKillSwitch_AllowVelaXray",
        "VelaKillSwitch_AllowVelaAWG",
        "VelaKillSwitch_BlockOut",
    ];

    fn run_netsh(args: &[&str]) -> Result<String, String> {
        let out = Command::new("netsh")
            .args(args)
            .creation_flags(CREATE_NO_WINDOW)
            .output()
            .map_err(|e| format!("netsh failed: {e}"))?;
        if !out.status.success() {
            let stderr = String::from_utf8_lossy(&out.stderr).trim().to_string();
            let stdout = String::from_utf8_lossy(&out.stdout).trim().to_string();
            return Err(if !stderr.is_empty() { stderr } else { stdout });
        }
        Ok(String::from_utf8_lossy(&out.stdout).to_string())
    }

    pub fn snapshot_policy() -> KillSwitchBackup {
        let Ok(out) = run_netsh(&["advfirewall", "show", "allprofiles", "firewallpolicy"]) else {
            return KillSwitchBackup::default();
        };
        let list = parse_windows_firewall_policies(&out);
        KillSwitchBackup {
            domain_policy: list.first().cloned(),
            private_policy: list.get(1).cloned(),
            public_policy: list.get(2).cloned(),
        }
    }

    /// Uses Windows Defender Firewall's default outbound block policy (`blockoutbound`)
    /// so explicit `action=allow` rules for loopback, LAN, tunnel interfaces, and resolved
    /// VPN endpoint IPs actually take precedence (unlike conflicting `action=block` rules).
    pub fn enable(server_ips: &[IpAddr]) -> Result<(), String> {
        delete_all_rules();

        run_netsh(&[
            "advfirewall",
            "firewall",
            "add",
            "rule",
            "name=VelaKillSwitch_AllowLoopback",
            "dir=out",
            "action=allow",
            "remoteip=127.0.0.0/8,::1",
        ])?;
        run_netsh(&[
            "advfirewall",
            "firewall",
            "add",
            "rule",
            "name=VelaKillSwitch_AllowLAN",
            "dir=out",
            "action=allow",
            "remoteip=10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,169.254.0.0/16",
        ])?;
        run_netsh(&[
            "advfirewall",
            "firewall",
            "add",
            "rule",
            "name=VelaKillSwitch_AllowLAN6",
            "dir=out",
            "action=allow",
            "remoteip=fe80::/10,fc00::/7",
        ])?;
        if !server_ips.is_empty() {
            let remote_list = server_ips
                .iter()
                .map(|ip| ip.to_string())
                .collect::<Vec<_>>()
                .join(",");
            let remote = format!("remoteip={remote_list}");
            run_netsh(&[
                "advfirewall",
                "firewall",
                "add",
                "rule",
                "name=VelaKillSwitch_AllowVPN",
                "dir=out",
                "action=allow",
                &remote,
            ])?;
        }
        let add_iface_rule = |name: &str, alias: &str| -> Result<(), String> {
            let ps = format!(
                "New-NetFirewallRule -Name '{name}' -DisplayName '{name}' -Direction Outbound -Action Allow -InterfaceAlias '{alias}' -ErrorAction Stop | Out-Null"
            );
            let out = Command::new("powershell.exe")
                .args(["-NoProfile", "-NonInteractive", "-Command", &ps])
                .creation_flags(CREATE_NO_WINDOW)
                .output()
                .map_err(|e| format!("PowerShell firewall rule failed: {e}"))?;
            if !out.status.success() {
                let stderr = String::from_utf8_lossy(&out.stderr).trim().to_string();
                return Err(if stderr.is_empty() {
                    format!("Не удалось создать правило {name} для {alias}")
                } else {
                    format!("New-NetFirewallRule({alias}): {stderr}")
                });
            }
            Ok(())
        };
        add_iface_rule("VelaKillSwitch_AllowVelaXray", "VelaXray")?;
        add_iface_rule("VelaKillSwitch_AllowVelaAWG", "VelaAWG")?;
        run_netsh(&[
            "advfirewall",
            "set",
            "allprofiles",
            "firewallpolicy",
            "blockinbound,blockoutbound",
        ])?;
        Ok(())
    }

    fn delete_all_rules() {
        for name in RULES {
            let arg = format!("name={name}");
            let _ = Command::new("netsh")
                .args(["advfirewall", "firewall", "delete", "rule", &arg])
                .creation_flags(CREATE_NO_WINDOW)
                .output();
        }
    }

    pub fn disable(backup: Option<&KillSwitchBackup>) -> Result<(), String> {
        let domain = backup
            .and_then(|b| b.domain_policy.as_deref())
            .unwrap_or(DEFAULT_FALLBACK_POLICY);
        let private = backup
            .and_then(|b| b.private_policy.as_deref())
            .unwrap_or(DEFAULT_FALLBACK_POLICY);
        let public = backup
            .and_then(|b| b.public_policy.as_deref())
            .unwrap_or(DEFAULT_FALLBACK_POLICY);

        let mut errs = Vec::new();
        if let Err(e) = run_netsh(&["advfirewall", "set", "domainprofile", "firewallpolicy", domain]) {
            errs.push(e);
        }
        if let Err(e) = run_netsh(&[
            "advfirewall",
            "set",
            "privateprofile",
            "firewallpolicy",
            private,
        ]) {
            errs.push(e);
        }
        if let Err(e) = run_netsh(&["advfirewall", "set", "publicprofile", "firewallpolicy", public]) {
            errs.push(e);
        }
        delete_all_rules();
        if errs.is_empty() {
            Ok(())
        } else {
            Err(errs.join("; "))
        }
    }
}

#[cfg(not(windows))]
mod platform {
    use super::KillSwitchBackup;
    use std::io::Write;
    use std::net::IpAddr;
    use std::process::{Command, Stdio};

    pub fn snapshot_policy() -> KillSwitchBackup {
        KillSwitchBackup::default()
    }

    pub fn enable(server_ips: &[IpAddr]) -> Result<(), String> {
        let _ = disable(None);
        let mut vpn_rules = String::new();
        for ip in server_ips {
            match ip {
                IpAddr::V4(v4) => {
                    vpn_rules.push_str(&format!("ip daddr {v4} accept; "));
                }
                IpAddr::V6(v6) => {
                    vpn_rules.push_str(&format!("ip6 daddr {v6} accept; "));
                }
            }
        }
        let rules = format!(
            "add table inet vela_killswitch; \
             add chain inet vela_killswitch output {{ type filter hook output priority 0; policy drop; }}; \
             add rule inet vela_killswitch output oifname \"lo\" accept; \
             add rule inet vela_killswitch output oifname {{ \"vela0\", \"vela-awg0\" }} accept; \
             add rule inet vela_killswitch output ip daddr {{ 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16, 169.254.0.0/16 }} accept; \
             add rule inet vela_killswitch output ip6 daddr {{ fe80::/10, fc00::/7 }} accept; \
             add rule inet vela_killswitch output meta l4proto ipv6-icmp icmpv6 type {{ nd-neighbor-solicit, nd-neighbor-advert, nd-router-solicit, nd-router-advert }} accept; \
             {vpn_rules}"
        );
        let mut child = Command::new("nft")
            .args(["-f", "-"])
            .stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::piped())
            .spawn()
            .map_err(|e| format!("nftables unavailable (requires root): {e}"))?;
        if let Some(mut stdin) = child.stdin.take() {
            let _ = stdin.write_all(rules.as_bytes());
        }
        let out = child
            .wait_with_output()
            .map_err(|e| format!("nftables wait failed: {e}"))?;
        if !out.status.success() {
            let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
            return Err(if err.is_empty() {
                "Не удалось применить nftables Kill Switch (требуются права root)".to_string()
            } else {
                format!("nftables Kill Switch error: {err}")
            });
        }
        Ok(())
    }

    pub fn disable(_backup: Option<&KillSwitchBackup>) -> Result<(), String> {
        let out = Command::new("nft")
            .args(["delete", "table", "inet", "vela_killswitch"])
            .output()
            .map_err(|e| format!("nftables delete failed: {e}"))?;
        if !out.status.success() {
            let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
            let lower = err.to_ascii_lowercase();
            if lower.contains("no such file") || lower.contains("does not exist") {
                return Ok(());
            }
            return Err(format!("nftables disable error: {err}"));
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resolves_literal_ipv4_ipv6_and_skips_loopback() {
        assert_eq!(
            resolve_endpoint_ips(Some("1.2.3.4")),
            vec!["1.2.3.4".parse::<IpAddr>().unwrap()]
        );
        assert_eq!(
            resolve_endpoint_ips(Some("[2001:db8::1]")),
            vec!["2001:db8::1".parse::<IpAddr>().unwrap()]
        );
        assert!(resolve_endpoint_ips(Some("127.0.0.1")).is_empty());
        assert!(resolve_endpoint_ips(Some("::1")).is_empty());
        assert!(resolve_endpoint_ips(None).is_empty());
    }

    #[test]
    fn parses_windows_firewall_policies_english_and_localized() {
        let sample = "\
Domain Profile Settings:\r\n\
Firewall Policy                       BlockInbound,AllowOutbound\r\n\
Private Profile Settings:\r\n\
Firewall Policy                       BlockInbound,BlockOutbound\r\n\
Public Profile Settings:\r\n\
Политика брандмауэра                  BlockInbound,AllowOutbound\r\n";
        assert_eq!(
            parse_windows_firewall_policies(sample),
            vec![
                "blockinbound,allowoutbound",
                "blockinbound,blockoutbound",
                "blockinbound,allowoutbound",
            ]
        );
    }
}
