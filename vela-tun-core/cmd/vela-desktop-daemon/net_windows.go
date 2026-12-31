//go:build windows

package main

import (
	"fmt"
	"net/netip"
	"os/exec"
	"strconv"
	"strings"
)

func getDefaultGatewayV4() (netip.Addr, error) {
	out, err := exec.Command("route", "print", "0.0.0.0").Output()
	if err != nil {
		return netip.Addr{}, err
	}
	for _, line := range strings.Split(string(out), "\n") {
		fields := strings.Fields(line)
		if len(fields) >= 4 && fields[0] == "0.0.0.0" && fields[1] == "0.0.0.0" {
			if addr, pErr := netip.ParseAddr(fields[2]); pErr == nil && addr.Is4() && !addr.IsUnspecified() {
				return addr, nil
			}
		}
	}
	return netip.Addr{}, fmt.Errorf("default IPv4 gateway not found")
}

func addHostBypassRoute(destIP, gateway netip.Addr) error {
	if !destIP.Is4() || !gateway.Is4() {
		return fmt.Errorf("bypass route requires IPv4 addresses")
	}
	return exec.Command("route", "add", destIP.String(), "mask", "255.255.255.255", gateway.String(), "metric", "1").Run()
}

func removeHostBypassRoute(destIP netip.Addr) error {
	if !destIP.Is4() {
		return nil
	}
	return exec.Command("route", "delete", destIP.String()).Run()
}

func configureAwgInterface(ifName string, addresses, dns []string, mtu int) error {
	for _, rawAddr := range addresses {
		prefix, err := netip.ParsePrefix(strings.TrimSpace(rawAddr))
		if err != nil || !prefix.Addr().Is4() {
			continue
		}
		mask := prefixMaskString(prefix.Bits())
		if err := exec.Command("netsh", "interface", "ip", "set", "address",
			"name="+ifName, "static", prefix.Addr().String(), mask).Run(); err != nil {
			return fmt.Errorf("set address: %w", err)
		}
		break
	}
	_ = exec.Command("netsh", "interface", "ipv4", "set", "subinterface",
		ifName, "mtu="+strconv.Itoa(mtu), "store=active").Run()

	for i, rawDNS := range dns {
		addr, err := netip.ParseAddr(strings.TrimSpace(rawDNS))
		if err != nil || !addr.Is4() {
			continue
		}
		if i == 0 {
			_ = exec.Command("netsh", "interface", "ip", "set", "dns",
				"name="+ifName, "static", addr.String(), "validate=no").Run()
		} else {
			_ = exec.Command("netsh", "interface", "ip", "add", "dns",
				"name="+ifName, addr.String(), "index="+strconv.Itoa(i+1), "validate=no").Run()
		}
	}

	// Split default route (0.0.0.0/1 + 128.0.0.0/1) so original default stays intact for instant rollback.
	if err := exec.Command("netsh", "interface", "ipv4", "add", "route", "0.0.0.0/1", ifName, "0.0.0.0", "metric=5", "store=active").Run(); err != nil {
		_ = exec.Command("netsh", "interface", "ip", "set", "dns", "name="+ifName, "dhcp").Run()
		return fmt.Errorf("add route 0.0.0.0/1: %w", err)
	}
	if err := exec.Command("netsh", "interface", "ipv4", "add", "route", "128.0.0.0/1", ifName, "0.0.0.0", "metric=5", "store=active").Run(); err != nil {
		_ = exec.Command("netsh", "interface", "ipv4", "delete", "route", "0.0.0.0/1", ifName).Run()
		_ = exec.Command("netsh", "interface", "ip", "set", "dns", "name="+ifName, "dhcp").Run()
		return fmt.Errorf("add route 128.0.0.0/1: %w", err)
	}
	return nil
}

func teardownAwgInterface(ifName string) error {
	_ = exec.Command("netsh", "interface", "ipv4", "delete", "route", "0.0.0.0/1", ifName).Run()
	_ = exec.Command("netsh", "interface", "ipv4", "delete", "route", "128.0.0.0/1", ifName).Run()
	_ = exec.Command("netsh", "interface", "ip", "set", "dns", "name="+ifName, "dhcp").Run()
	return nil
}

func prefixMaskString(bits int) string {
	if bits < 0 {
		bits = 0
	}
	if bits > 32 {
		bits = 32
	}
	var mask uint32
	if bits > 0 {
		mask = ^uint32(0) << uint(32-bits)
	}
	return fmt.Sprintf("%d.%d.%d.%d", (mask>>24)&0xff, (mask>>16)&0xff, (mask>>8)&0xff, mask&0xff)
}
