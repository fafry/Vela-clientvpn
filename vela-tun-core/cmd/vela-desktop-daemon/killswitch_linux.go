//go:build !windows

package main

import (
	"bytes"
	"fmt"
	"net/netip"
	"os/exec"
	"strings"
	"sync"
)

type daemonKillSwitch struct {
	mu     sync.Mutex
	active bool
}

func newDaemonKillSwitch() *daemonKillSwitch {
	return &daemonKillSwitch{}
}

func (k *daemonKillSwitch) Enable(serverIPs []netip.Addr) error {
	k.mu.Lock()
	defer k.mu.Unlock()

	var v4, v6 []string
	for _, ip := range serverIPs {
		if !ip.IsValid() || ip.IsLoopback() || ip.IsUnspecified() {
			continue
		}
		if ip.Is4() {
			v4 = append(v4, ip.String())
		} else if ip.Is6() {
			v6 = append(v6, ip.String())
		}
	}
	if len(v4) == 0 && len(v6) == 0 {
		return fmt.Errorf("kill switch: refusing to enable without resolved VPN server IP")
	}

	var b strings.Builder
	b.WriteString("add table inet vela_killswitch\n")
	b.WriteString("flush table inet vela_killswitch\n")
	b.WriteString("add chain inet vela_killswitch output { type filter hook output priority 0; policy drop; }\n")
	b.WriteString("add rule inet vela_killswitch output oifname \"lo\" accept\n")
	b.WriteString("add rule inet vela_killswitch output oifname \"vela0\" accept\n")
	b.WriteString("add rule inet vela_killswitch output oifname \"vela-awg0\" accept\n")
	b.WriteString("add rule inet vela_killswitch output icmpv6 type { nd-neighbor-solicit, nd-neighbor-advert, nd-router-solicit, nd-router-advert } accept\n")
	b.WriteString("add rule inet vela_killswitch output udp dport { 67, 68 } accept\n")
	b.WriteString("add rule inet vela_killswitch output ip daddr { 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16, 169.254.0.0/16 } accept\n")
	b.WriteString("add rule inet vela_killswitch output ip6 daddr { fe80::/10, fc00::/7 } accept\n")
	if len(v4) > 0 {
		fmt.Fprintf(&b, "add rule inet vela_killswitch output ip daddr { %s } accept\n", strings.Join(v4, ", "))
	}
	if len(v6) > 0 {
		fmt.Fprintf(&b, "add rule inet vela_killswitch output ip6 daddr { %s } accept\n", strings.Join(v6, ", "))
	}

	cmd := exec.Command("nft", "-f", "-")
	cmd.Stdin = bytes.NewBufferString(b.String())
	if out, err := cmd.CombinedOutput(); err != nil {
		return fmt.Errorf("nftables kill switch failed: %s (%w)", strings.TrimSpace(string(out)), err)
	}
	k.active = true
	return nil
}

func (k *daemonKillSwitch) Disable() error {
	k.mu.Lock()
	defer k.mu.Unlock()
	out, err := exec.Command("nft", "delete", "table", "inet", "vela_killswitch").CombinedOutput()
	if err != nil {
		msg := strings.ToLower(strings.TrimSpace(string(out)))
		if strings.Contains(msg, "no such file") || strings.Contains(msg, "does not exist") {
			k.active = false
			return nil
		}
		return fmt.Errorf("nftables disable error: %s (%w)", strings.TrimSpace(string(out)), err)
	}
	k.active = false
	return nil
}
