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

func addHostBypassRoute(destIP, gateway netip.Addr) error {
	if !destIP.Is4() || !gateway.Is4() {
		return fmt.Errorf("bypass route requires IPv4 addresses")
	}
	return exec.Command("ip", "route", "replace", destIP.String()+"/32", "via", gateway.String()).Run()
}

func removeHostBypassRoute(destIP netip.Addr) error {
	if !destIP.Is4() {
		return nil
	}
	return exec.Command("ip", "route", "del", destIP.String()+"/32").Run()
}

func configureAwgInterface(ifName string, addresses, dns []string, mtu int) error {
	for _, rawAddr := range addresses {
		prefix, err := netip.ParsePrefix(strings.TrimSpace(rawAddr))
		if err != nil {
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

	if len(dns) > 0 {
		var validDNS []string
		for _, d := range dns {
			if addr, err := netip.ParseAddr(strings.TrimSpace(d)); err == nil {
				validDNS = append(validDNS, addr.String())
			}
		}
		if len(validDNS) > 0 {
			args := append([]string{"dns", ifName}, validDNS...)
			_ = exec.Command("resolvectl", args...).Run()
		}
	}
	return nil
}

func teardownAwgInterface(ifName string) error {
	_ = exec.Command("ip", "route", "del", "0.0.0.0/1", "dev", ifName).Run()
	_ = exec.Command("ip", "route", "del", "128.0.0.0/1", "dev", ifName).Run()
	_ = exec.Command("resolvectl", "revert", ifName).Run()
	_ = exec.Command("ip", "link", "set", "dev", ifName, "down").Run()
	return nil
}
