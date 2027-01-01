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

type bypassRouteEntry struct {
	ip    netip.Addr
	ifRef string
}

func getDefaultGatewayV6WithInterface() (netip.Addr, string, error) {
	out, err := exec.Command("netsh", "interface", "ipv6", "show", "route").Output()
	if err != nil {
		return netip.Addr{}, "", err
	}
	for _, line := range strings.Split(string(out), "\n") {
		fields := strings.Fields(line)
		// Columns: Publish | Type | Met | Prefix | Idx | Gateway/Interface
		if len(fields) >= 6 && fields[3] == "::/0" {
			if addr, pErr := netip.ParseAddr(fields[5]); pErr == nil && addr.Is6() && !addr.IsUnspecified() {
				return addr, fields[4], nil
			}
		}
	}
	return netip.Addr{}, "", fmt.Errorf("default IPv6 gateway not found")
}

func getDefaultGatewayV6() (netip.Addr, error) {
	gw, _, err := getDefaultGatewayV6WithInterface()
	return gw, err
}

func addHostBypassRoute(destIP, gateway netip.Addr) error {
	return addHostBypassRouteWithInterface(destIP, gateway, "")
}

func addHostBypassRouteWithInterface(destIP, gateway netip.Addr, ifRef string) error {
	if destIP.Is4() && gateway.Is4() {
		return exec.Command("route", "add", destIP.String(), "mask", "255.255.255.255", gateway.String(), "metric", "1").Run()
	}
	if destIP.Is6() && gateway.Is6() {
		if ifRef == "" {
			return fmt.Errorf("missing interface index for IPv6 bypass route")
		}
		return exec.Command("netsh", "interface", "ipv6", "add", "route", destIP.String()+"/128", ifRef, gateway.String(), "metric=1", "store=active").Run()
	}
	return fmt.Errorf("bypass route address family mismatch")
}

func removeHostBypassRoute(destIP netip.Addr) error {
	return removeHostBypassRouteWithInterface(destIP, "")
}

func removeHostBypassRouteWithInterface(destIP netip.Addr, ifRef string) error {
	if destIP.Is4() {
		return exec.Command("route", "delete", destIP.String()).Run()
	}
	if destIP.Is6() {
		if ifRef != "" {
			return exec.Command("netsh", "interface", "ipv6", "delete", "route", destIP.String()+"/128", ifRef).Run()
		}
		return exec.Command("netsh", "interface", "ipv6", "delete", "route", destIP.String()+"/128").Run()
	}
	return nil
}

func configureAwgInterface(ifName string, addresses, dns []string, mtu int, enableIPv6 bool) error {
	setV4 := false
	for _, rawAddr := range addresses {
		prefix, err := netip.ParsePrefix(strings.TrimSpace(rawAddr))
		if err != nil {
			continue
		}
		if prefix.Addr().Is4() && !setV4 {
			mask := prefixMaskString(prefix.Bits())
			if err := exec.Command("netsh", "interface", "ip", "set", "address",
				"name="+ifName, "static", prefix.Addr().String(), mask).Run(); err != nil {
				return fmt.Errorf("set ipv4 address: %w", err)
			}
			setV4 = true
		} else if prefix.Addr().Is6() && enableIPv6 {
			_ = exec.Command("netsh", "interface", "ipv6", "add", "address",
				"interface="+ifName, "address="+prefix.String(), "store=active").Run()
		}
	}
	_ = exec.Command("netsh", "interface", "ipv4", "set", "subinterface",
		ifName, "mtu="+strconv.Itoa(mtu), "store=active").Run()
	if enableIPv6 {
		_ = exec.Command("netsh", "interface", "ipv6", "set", "subinterface",
			ifName, "mtu="+strconv.Itoa(mtu), "store=active").Run()
	}

	v4Idx := 0
	v6Idx := 0
	for _, rawDNS := range dns {
		addr, err := netip.ParseAddr(strings.TrimSpace(rawDNS))
		if err != nil {
			continue
		}
		if addr.Is4() {
			if v4Idx == 0 {
				_ = exec.Command("netsh", "interface", "ip", "set", "dns",
					"name="+ifName, "static", addr.String(), "validate=no").Run()
			} else {
				_ = exec.Command("netsh", "interface", "ip", "add", "dns",
					"name="+ifName, addr.String(), "index="+strconv.Itoa(v4Idx+1), "validate=no").Run()
			}
			v4Idx++
		} else if addr.Is6() && enableIPv6 {
			if v6Idx == 0 {
				_ = exec.Command("netsh", "interface", "ipv6", "set", "dnsservers",
					"name="+ifName, "static", addr.String(), "validate=no").Run()
			} else {
				_ = exec.Command("netsh", "interface", "ipv6", "add", "dnsservers",
					"name="+ifName, addr.String(), "index="+strconv.Itoa(v6Idx+1), "validate=no").Run()
			}
			v6Idx++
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
	if enableIPv6 {
		if err := exec.Command("netsh", "interface", "ipv6", "add", "route", "::/1", ifName, "::", "metric=5", "store=active").Run(); err != nil {
			_ = teardownAwgInterface(ifName, true)
			return fmt.Errorf("add route ::/1: %w", err)
		}
		if err := exec.Command("netsh", "interface", "ipv6", "add", "route", "8000::/1", ifName, "::", "metric=5", "store=active").Run(); err != nil {
			_ = exec.Command("netsh", "interface", "ipv6", "delete", "route", "::/1", ifName).Run()
			_ = teardownAwgInterface(ifName, true)
			return fmt.Errorf("add route 8000::/1: %w", err)
		}
	}
	return nil
}

func teardownAwgInterface(ifName string, enableIPv6 bool) error {
	_ = exec.Command("netsh", "interface", "ipv4", "delete", "route", "0.0.0.0/1", ifName).Run()
	_ = exec.Command("netsh", "interface", "ipv4", "delete", "route", "128.0.0.0/1", ifName).Run()
	_ = exec.Command("netsh", "interface", "ip", "set", "dns", "name="+ifName, "dhcp").Run()
	if enableIPv6 {
		_ = exec.Command("netsh", "interface", "ipv6", "delete", "route", "::/1", ifName).Run()
		_ = exec.Command("netsh", "interface", "ipv6", "delete", "route", "8000::/1", ifName).Run()
		_ = exec.Command("netsh", "interface", "ipv6", "set", "dnsservers", "name="+ifName, "dhcp").Run()
	}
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
