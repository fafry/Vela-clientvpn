//go:build !windows

package main

import (
	"fmt"
	"net/netip"
	"os/exec"
	"strconv"
	"strings"
)

func getDefaultGatewayV4() (netip.Addr, error) {
	out, err := exec.Command("ip", "route", "show", "default").Output()
	if err != nil {
		return netip.Addr{}, err
	}
	for _, line := range strings.Split(string(out), "\n") {
		fields := strings.Fields(line)
		for i := 0; i < len(fields)-1; i++ {
			if fields[i] == "via" {
				if addr, pErr := netip.ParseAddr(fields[i+1]); pErr == nil && addr.Is4() {
					return addr, nil
				}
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
	out, err := exec.Command("ip", "-6", "route", "show", "default").Output()
	if err != nil {
		return netip.Addr{}, "", err
	}
	for _, line := range strings.Split(string(out), "\n") {
		fields := strings.Fields(line)
		var gw netip.Addr
		var dev string
		for i := 0; i < len(fields)-1; i++ {
			if fields[i] == "via" && !gw.IsValid() {
				if addr, pErr := netip.ParseAddr(fields[i+1]); pErr == nil && addr.Is6() {
					gw = addr
				}
			}
			if fields[i] == "dev" && dev == "" {
				dev = fields[i+1]
			}
		}
		if gw.IsValid() {
			return gw, dev, nil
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
		return exec.Command("ip", "route", "replace", destIP.String()+"/32", "via", gateway.String()).Run()
	}
	if destIP.Is6() && gateway.Is6() {
		args := []string{"-6", "route", "replace", destIP.String() + "/128", "via", gateway.String()}
		if ifRef != "" {
			args = append(args, "dev", ifRef)
		}
		return exec.Command("ip", args...).Run()
	}
	return fmt.Errorf("bypass route address family mismatch")
}

func removeHostBypassRoute(destIP netip.Addr) error {
	return removeHostBypassRouteWithInterface(destIP, "")
}

func removeHostBypassRouteWithInterface(destIP netip.Addr, ifRef string) error {
	if destIP.Is4() {
		return exec.Command("ip", "route", "del", destIP.String()+"/32").Run()
	}
	if destIP.Is6() {
		args := []string{"-6", "route", "del", destIP.String() + "/128"}
		if ifRef != "" {
			args = append(args, "dev", ifRef)
		}
		return exec.Command("ip", args...).Run()
	}
	return nil
}

func configureAwgInterface(ifName string, addresses, dns []string, mtu int, enableIPv6 bool) error {
	for _, rawAddr := range addresses {
		prefix, err := netip.ParsePrefix(strings.TrimSpace(rawAddr))
		if err != nil {
			continue
		}
		if prefix.Addr().Is6() && !enableIPv6 {
			continue
		}
		if err := exec.Command("ip", "addr", "replace", prefix.String(), "dev", ifName).Run(); err != nil {
			return fmt.Errorf("ip addr replace: %w", err)
		}
	}
	if err := exec.Command("ip", "link", "set", "dev", ifName, "mtu", strconv.Itoa(mtu), "up").Run(); err != nil {
		return fmt.Errorf("ip link set up: %w", err)
	}
	if err := exec.Command("ip", "route", "replace", "0.0.0.0/1", "dev", ifName).Run(); err != nil {
		_ = exec.Command("ip", "link", "set", "dev", ifName, "down").Run()
		return fmt.Errorf("ip route replace 0.0.0.0/1: %w", err)
	}
	if err := exec.Command("ip", "route", "replace", "128.0.0.0/1", "dev", ifName).Run(); err != nil {
		_ = exec.Command("ip", "route", "del", "0.0.0.0/1", "dev", ifName).Run()
		_ = exec.Command("ip", "link", "set", "dev", ifName, "down").Run()
		return fmt.Errorf("ip route replace 128.0.0.0/1: %w", err)
	}
	if enableIPv6 {
		if err := exec.Command("ip", "-6", "route", "replace", "::/1", "dev", ifName).Run(); err != nil {
			_ = teardownAwgInterface(ifName, false)
			return fmt.Errorf("ip -6 route replace ::/1: %w", err)
		}
		if err := exec.Command("ip", "-6", "route", "replace", "8000::/1", "dev", ifName).Run(); err != nil {
			_ = exec.Command("ip", "-6", "route", "del", "::/1", "dev", ifName).Run()
			_ = teardownAwgInterface(ifName, false)
			return fmt.Errorf("ip -6 route replace 8000::/1: %w", err)
		}
	}

	if len(dns) > 0 {
		var validDNS []string
		for _, d := range dns {
			if addr, err := netip.ParseAddr(strings.TrimSpace(d)); err == nil {
				if addr.Is4() || enableIPv6 {
					validDNS = append(validDNS, addr.String())
				}
			}
		}
		if len(validDNS) > 0 {
			args := append([]string{"dns", ifName}, validDNS...)
			_ = exec.Command("resolvectl", args...).Run()
		}
	}
	return nil
}

func teardownAwgInterface(ifName string, enableIPv6 bool) error {
	_ = exec.Command("ip", "route", "del", "0.0.0.0/1", "dev", ifName).Run()
	_ = exec.Command("ip", "route", "del", "128.0.0.0/1", "dev", ifName).Run()
	if enableIPv6 {
		_ = exec.Command("ip", "-6", "route", "del", "::/1", "dev", ifName).Run()
		_ = exec.Command("ip", "-6", "route", "del", "8000::/1", "dev", ifName).Run()
	}
	_ = exec.Command("resolvectl", "revert", ifName).Run()
	_ = exec.Command("ip", "link", "set", "dev", ifName, "down").Run()
	return nil
}
