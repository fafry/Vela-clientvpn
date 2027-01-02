//go:build windows

package main

import (
	"encoding/json"
	"fmt"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
)

var daemonKillSwitchRules = []string{
	"VelaKillSwitch_AllowLoopback",
	"VelaKillSwitch_AllowLoopback6",
	"VelaKillSwitch_AllowDHCP",
	"VelaKillSwitch_AllowLAN",
	"VelaKillSwitch_AllowLAN6",
	"VelaKillSwitch_AllowVPN",
	"VelaKillSwitch_AllowVelaXray",
	"VelaKillSwitch_AllowVelaAWG",
}

const daemonDefaultFirewallPolicy = "blockinbound,allowoutbound"

type daemonKillSwitchBackup struct {
	DomainPolicy  string `json:"domainPolicy,omitempty"`
	PrivatePolicy string `json:"privatePolicy,omitempty"`
	PublicPolicy  string `json:"publicPolicy,omitempty"`
}

type daemonKillSwitch struct {
	mu         sync.Mutex
	active     bool
	backupPath string
}

func newDaemonKillSwitch() *daemonKillSwitch {
	exePath, err := os.Executable()
	dir := `C:\ProgramData\VelaVPN\service`
	if err == nil {
		dir = filepath.Dir(exePath)
	}
	return &daemonKillSwitch{
		backupPath: filepath.Join(dir, "killswitch_backup.json"),
	}
}

func runDaemonNetsh(args ...string) error {
	out, err := exec.Command("netsh", args...).CombinedOutput()
	if err != nil {
		msg := strings.TrimSpace(string(out))
		if msg == "" {
			return fmt.Errorf("netsh %v failed: %w", args, err)
		}
		return fmt.Errorf("netsh %v: %s", args, msg)
	}
	return nil
}

func parseWindowsFirewallPolicies(output string) daemonKillSwitchBackup {
	var b daemonKillSwitchBackup
	cur := ""
	for _, line := range strings.Split(output, "\n") {
		trimmed := strings.TrimSpace(line)
		upper := strings.ToUpper(trimmed)
		switch {
		case strings.Contains(upper, "DOMAIN PROFILE") || strings.Contains(upper, "ПРОФИЛЬ ДОМЕНА"):
			cur = "domain"
		case strings.Contains(upper, "PRIVATE PROFILE") || strings.Contains(upper, "ЧАСТНЫЙ ПРОФИЛЬ"):
			cur = "private"
		case strings.Contains(upper, "PUBLIC PROFILE") || strings.Contains(upper, "ОБЩИЙ ПРОФИЛЬ"):
			cur = "public"
		case strings.Contains(upper, "FIREWALL POLICY") || strings.Contains(upper, "ПОЛИТИКА БРАНДМАУЭРА"):
			fields := strings.Fields(trimmed)
			if len(fields) == 0 {
				continue
			}
			val := fields[len(fields)-1]
			if !strings.Contains(val, ",") {
				continue
			}
			switch cur {
			case "domain":
				b.DomainPolicy = val
			case "private":
				b.PrivatePolicy = val
			case "public":
				b.PublicPolicy = val
			}
		}
	}
	return b
}

func deleteDaemonKillSwitchRules() {
	for _, name := range daemonKillSwitchRules {
		_ = exec.Command("netsh", "advfirewall", "firewall", "delete", "rule", "name="+name).Run()
	}
}

func (k *daemonKillSwitch) addInterfaceAllowRule(name, alias string) error {
	ps := fmt.Sprintf(
		"New-NetFirewallRule -Name '%s' -DisplayName '%s' -Direction Outbound -Action Allow -InterfaceAlias '%s' -ErrorAction Stop | Out-Null",
		name, name, alias,
	)
	out, err := exec.Command("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", ps).CombinedOutput()
	if err != nil {
		msg := strings.TrimSpace(string(out))
		if msg == "" {
			return fmt.Errorf("New-NetFirewallRule(%s) failed: %w", alias, err)
		}
		return fmt.Errorf("New-NetFirewallRule(%s): %s", alias, msg)
	}
	return nil
}

func (k *daemonKillSwitch) Enable(serverIPs []netip.Addr) error {
	k.mu.Lock()
	defer k.mu.Unlock()

	ipList := make([]string, 0, len(serverIPs))
	for _, ip := range serverIPs {
		if ip.IsValid() && !ip.IsLoopback() && !ip.IsUnspecified() {
			ipList = append(ipList, ip.String())
		}
	}
	if len(ipList) == 0 {
		return fmt.Errorf("kill switch: refusing to enable without usable non-loopback VPN server IP")
	}

	var backup daemonKillSwitchBackup
	// Always prefer an existing backup file (even when !k.active after a daemon crash)
	// so we never overwrite the original firewall policy with blockoutbound.
	if raw, err := os.ReadFile(k.backupPath); err == nil {
		_ = json.Unmarshal(raw, &backup)
	}
	if backup.DomainPolicy == "" && backup.PrivatePolicy == "" && backup.PublicPolicy == "" {
		if out, err := exec.Command("netsh", "advfirewall", "show", "allprofiles").Output(); err == nil {
			backup = parseWindowsFirewallPolicies(string(out))
		}
		if raw, err := json.Marshal(&backup); err == nil {
			_ = os.WriteFile(k.backupPath, raw, 0o600)
		}
	}

	deleteDaemonKillSwitchRules()

	steps := [][]string{
		{"advfirewall", "firewall", "add", "rule", "name=VelaKillSwitch_AllowLoopback", "dir=out", "action=allow", "remoteip=127.0.0.0/8"},
		{"advfirewall", "firewall", "add", "rule", "name=VelaKillSwitch_AllowLoopback6", "dir=out", "action=allow", "remoteip=::1/128"},
		{"advfirewall", "firewall", "add", "rule", "name=VelaKillSwitch_AllowDHCP", "dir=out", "action=allow", "protocol=UDP", "localport=68", "remoteport=67"},
		{"advfirewall", "firewall", "add", "rule", "name=VelaKillSwitch_AllowLAN", "dir=out", "action=allow", "remoteip=10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,169.254.0.0/16"},
		{"advfirewall", "firewall", "add", "rule", "name=VelaKillSwitch_AllowLAN6", "dir=out", "action=allow", "remoteip=fe80::/10,fc00::/7"},
	}
	for _, s := range steps {
		if err := runDaemonNetsh(s...); err != nil {
			_ = k.disableLocked(&backup)
			return err
		}
	}
	if err := runDaemonNetsh("advfirewall", "firewall", "add", "rule", "name=VelaKillSwitch_AllowVPN", "dir=out", "action=allow", "remoteip="+strings.Join(ipList, ",")); err != nil {
		_ = k.disableLocked(&backup)
		return err
	}
	if err := k.addInterfaceAllowRule("VelaKillSwitch_AllowVelaXray", "VelaXray"); err != nil {
		_ = k.disableLocked(&backup)
		return err
	}
	if err := k.addInterfaceAllowRule("VelaKillSwitch_AllowVelaAWG", "VelaAWG"); err != nil {
		_ = k.disableLocked(&backup)
		return err
	}
	if err := runDaemonNetsh("advfirewall", "set", "allprofiles", "firewallpolicy", "blockinbound,blockoutbound"); err != nil {
		_ = k.disableLocked(&backup)
		return err
	}
	k.active = true
	return nil
}

func (k *daemonKillSwitch) disableLocked(backup *daemonKillSwitchBackup) error {
	domain, private, public := daemonDefaultFirewallPolicy, daemonDefaultFirewallPolicy, daemonDefaultFirewallPolicy
	if backup != nil {
		if backup.DomainPolicy != "" {
			domain = backup.DomainPolicy
		}
		if backup.PrivatePolicy != "" {
			private = backup.PrivatePolicy
		}
		if backup.PublicPolicy != "" {
			public = backup.PublicPolicy
		}
	}
	var errs []string
	if err := runDaemonNetsh("advfirewall", "set", "domainprofile", "firewallpolicy", domain); err != nil {
		errs = append(errs, err.Error())
	}
	if err := runDaemonNetsh("advfirewall", "set", "privateprofile", "firewallpolicy", private); err != nil {
		errs = append(errs, err.Error())
	}
	if err := runDaemonNetsh("advfirewall", "set", "publicprofile", "firewallpolicy", public); err != nil {
		errs = append(errs, err.Error())
	}
	deleteDaemonKillSwitchRules()
	if len(errs) > 0 {
		return fmt.Errorf("%s", strings.Join(errs, "; "))
	}
	_ = os.Remove(k.backupPath)
	k.active = false
	return nil
}

func (k *daemonKillSwitch) Disable() error {
	k.mu.Lock()
	defer k.mu.Unlock()
	if !k.active {
		if _, err := os.Stat(k.backupPath); err != nil {
			return nil
		}
	}
	var backup daemonKillSwitchBackup
	if raw, err := os.ReadFile(k.backupPath); err == nil {
		_ = json.Unmarshal(raw, &backup)
	}
	return k.disableLocked(&backup)
}
