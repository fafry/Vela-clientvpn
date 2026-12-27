use std::net::IpAddr;
use std::sync::Mutex;

pub struct KillSwitchManager {
    active: Mutex<bool>,
}

impl Default for KillSwitchManager {
    fn default() -> Self {
        Self {
            active: Mutex::new(false),
        }
    }
}

impl KillSwitchManager {
    pub fn is_active(&self) -> bool {
        *self.active.lock().unwrap_or_else(|e| e.into_inner())
    }

    pub fn enable(&self, server_ip: Option<&str>) -> Result<(), String> {
        let parsed_ip = server_ip
            .and_then(|s| s.trim().parse::<IpAddr>().ok())
            .filter(|ip| !ip.is_loopback());
        platform::enable(parsed_ip)?;
        *self.active.lock().unwrap_or_else(|e| e.into_inner()) = true;
        Ok(())
    }

    pub fn disable(&self) -> Result<(), String> {
        let res = platform::disable();
        *self.active.lock().unwrap_or_else(|e| e.into_inner()) = false;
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
    use std::net::IpAddr;
    use std::os::windows::process::CommandExt;
    use std::process::Command;

    const CREATE_NO_WINDOW: u32 = 0x0800_0000;

    const RULES: &[&str] = &[
        "VelaKillSwitch_AllowLoopback",
        "VelaKillSwitch_AllowLAN",
        "VelaKillSwitch_AllowVPN",
        "VelaKillSwitch_AllowVelaXray",
        "VelaKillSwitch_AllowVelaAWG",
        "VelaKillSwitch_BlockOut",
    ];

    fn run_netsh(args: &[&str]) -> Result<(), String> {
        let out = Command::new("netsh")
            .args(args)
            .creation_flags(CREATE_NO_WINDOW)
            .output()
            .map_err(|e| format!("netsh failed: {e}"))?;
        if !out.status.success() {
            return Err(String::from_utf8_lossy(&out.stderr).trim().to_string());
        }
        Ok(())
    }

    pub fn enable(server_ip: Option<IpAddr>) -> Result<(), String> {
        let _ = disable();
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
        if let Some(ip) = server_ip {
            let remote = format!("remoteip={ip}");
            let _ = run_netsh(&[
                "advfirewall",
                "firewall",
                "add",
                "rule",
                "name=VelaKillSwitch_AllowVPN",
                "dir=out",
                "action=allow",
                &remote,
            ]);
        }
        let _ = run_netsh(&[
            "advfirewall",
            "firewall",
            "add",
            "rule",
            "name=VelaKillSwitch_AllowVelaXray",
            "dir=out",
            "action=allow",
            "interface=VelaXray",
        ]);
        let _ = run_netsh(&[
            "advfirewall",
            "firewall",
            "add",
            "rule",
            "name=VelaKillSwitch_AllowVelaAWG",
            "dir=out",
            "action=allow",
            "interface=VelaAWG",
        ]);
        run_netsh(&[
            "advfirewall",
            "firewall",
            "add",
            "rule",
            "name=VelaKillSwitch_BlockOut",
            "dir=out",
            "action=block",
            "profile=any",
        ])?;
        Ok(())
    }

    pub fn disable() -> Result<(), String> {
        for name in RULES {
            let arg = format!("name={name}");
            let _ = Command::new("netsh")
                .args(["advfirewall", "firewall", "delete", "rule", &arg])
                .creation_flags(CREATE_NO_WINDOW)
                .output();
        }
        Ok(())
    }
}

#[cfg(not(windows))]
mod platform {
    use std::net::IpAddr;
    use std::process::Command;

    pub fn enable(server_ip: Option<IpAddr>) -> Result<(), String> {
        let _ = disable();
        let vpn_allow = match server_ip {
            Some(IpAddr::V4(v4)) => format!("ip daddr {v4} accept;"),
            Some(IpAddr::V6(v6)) => format!("ip6 daddr {v6} accept;"),
            None => String::new(),
        };
        let rules = format!(
            "add table inet vela_killswitch; \
             add chain inet vela_killswitch output {{ type filter hook output priority 0; policy drop; }}; \
             add rule inet vela_killswitch output oifname \"lo\" accept; \
             add rule inet vela_killswitch output oifname {{ \"vela0\", \"vela-awg0\" }} accept; \
             add rule inet vela_killswitch output ip daddr {{ 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16 }} accept; \
             {vpn_allow}"
        );
        use std::io::Write;
        use std::process::Stdio;
        let mut child = Command::new("nft")
            .args(["-f", "-"])
            .stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
            .map_err(|e| format!("nftables unavailable (requires root): {e}"))?;
        if let Some(mut stdin) = child.stdin.take() {
            let _ = stdin.write_all(rules.as_bytes());
        }
        let status = child
            .wait()
            .map_err(|e| format!("nftables wait failed: {e}"))?;
        if !status.success() {
            return Err(
                "Не удалось применить nftables Kill Switch (требуются права root)".to_string(),
            );
        }
        Ok(())
    }

    pub fn disable() -> Result<(), String> {
        let _ = Command::new("nft")
            .args(["delete", "table", "inet", "vela_killswitch"])
            .output();
        Ok(())
    }
}
