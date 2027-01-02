package main

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"runtime"
	"strings"
	"sync"
	"time"

	awgconn "github.com/amnezia-vpn/amneziawg-go/conn"
	awgdevice "github.com/amnezia-vpn/amneziawg-go/device"
	awgtun "github.com/amnezia-vpn/amneziawg-go/tun"
	"vela-tun-core/internal/awg"
)

const (
	desktopAwgDefaultMTU = awg.DefaultMTU
	desktopAwgErrPrefix  = "awg"
)

// desktopAwgConfig aliases the shared validated config in internal/awg.
type desktopAwgConfig = awg.Config

func desktopAwgInterfaceName() string {
	if runtime.GOOS == "windows" {
		return "VelaAWG"
	}
	return "vela-awg0"
}

func parseAndValidateDesktopAwg(rawJSON string) (*desktopAwgConfig, error) {
	return awg.ParseJSON(rawJSON, desktopAwgErrPrefix)
}

// buildDesktopAwgUapi generates the UAPI payload. Returned string CONTAINS SECRETS — never log it!
func buildDesktopAwgUapi(cfg *desktopAwgConfig, resolvedEndpoint string) (string, error) {
	return awg.BuildUapi(cfg, resolvedEndpoint, desktopAwgErrPrefix)
}

func parseAwgStatsText(ipcText string) (rxBytes, txBytes uint64) {
	tx, rx, _ := awg.ParseStatsText(ipcText)
	return rx, tx
}

type desktopAwgSession struct {
	mu           sync.Mutex
	dev          *awgdevice.Device
	ifName       string
	bypassRoutes []bypassRouteEntry
	resolvedIPs  []netip.Addr
	defaultRoute bool
	enableIPv6   bool
	stopped      bool
}

func hasIPv6DefaultRoute(allowedIPs []string) bool {
	if len(allowedIPs) == 0 {
		return true
	}
	var hasLowHalf, hasHighHalf bool
	for _, raw := range allowedIPs {
		p, err := netip.ParsePrefix(strings.TrimSpace(raw))
		if err != nil || !p.Addr().Is6() {
			continue
		}
		if p.Bits() == 0 {
			return true
		}
		if p.Bits() == 1 {
			if p.Addr().As16()[0]&0x80 == 0 {
				hasLowHalf = true
			} else {
				hasHighHalf = true
			}
		}
	}
	return hasLowHalf && hasHighHalf
}

func pickPreferredEndpointAddr(addrs []netip.Addr) (netip.Addr, bool) {
	return pickPreferredEndpointAddrForGateways(addrs, true, true)
}

func pickPreferredEndpointAddrForGateways(addrs []netip.Addr, hasV4GW, hasV6GW bool) (netip.Addr, bool) {
	if len(addrs) == 0 {
		return netip.Addr{}, false
	}
	if hasV4GW {
		for _, a := range addrs {
			if a.Is4() {
				return a, true
			}
		}
	}
	if hasV6GW {
		for _, a := range addrs {
			if a.Is6() {
				return a, true
			}
		}
	}
	for _, a := range addrs {
		if a.Is4() {
			return a, true
		}
	}
	return addrs[0], true
}

func startDesktopAwg(rawJSON string, emitter *jsonEmitter) (activeSession, error) {
	cfg, err := parseAndValidateDesktopAwg(rawJSON)
	if err != nil {
		return nil, err
	}
	mtu := cfg.MTU
	if mtu == 0 {
		mtu = desktopAwgDefaultMTU
	}

	host, portStr, err := net.SplitHostPort(strings.TrimSpace(cfg.Endpoint))
	if err != nil {
		return nil, fmt.Errorf("awg: invalid endpoint %q: %w", cfg.Endpoint, err)
	}
	if strings.TrimSpace(host) == "" || strings.TrimSpace(portStr) == "" {
		return nil, fmt.Errorf("awg: invalid endpoint %q: empty host or port", cfg.Endpoint)
	}
	host = strings.Trim(strings.TrimSpace(host), "[]")

	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	addrs := resolveAllIPAddrs(ctx, []string{host})
	cancel()

	gw4, gw4Err := getDefaultGatewayV4()
	gw6, gw6IfRef, gw6Err := getDefaultGatewayV6WithInterface()

	resolvedEndpoint := strings.TrimSpace(cfg.Endpoint)
	if chosen, ok := pickPreferredEndpointAddrForGateways(addrs, gw4Err == nil && gw4.IsValid(), gw6Err == nil && gw6.IsValid()); ok {
		resolvedEndpoint = net.JoinHostPort(chosen.String(), portStr)
	} else if _, ipErr := netip.ParseAddr(host); ipErr != nil {
		return nil, fmt.Errorf("awg: failed to resolve endpoint host %q", host)
	}

	uapi, err := buildDesktopAwgUapi(cfg, resolvedEndpoint)
	if err != nil {
		return nil, err
	}

	ifName := desktopAwgInterfaceName()
	tunDev, err := awgtun.CreateTUN(ifName, mtu)
	if err != nil {
		return nil, fmt.Errorf("awg: CreateTUN(%s) failed: %w (check admin/root privileges and wintun.dll)", ifName, err)
	}

	logger := &awgdevice.Logger{
		Verbosef: func(string, ...any) {},
		Errorf: func(format string, args ...any) {
			emitter.log("error", awg.RedactLog("awg: "+fmt.Sprintf(format, args...)))
		},
	}

	dev := awgdevice.NewDevice(tunDev, awgconn.NewDefaultBind(), logger)
	if err := dev.IpcSet(uapi); err != nil {
		dev.Close()
		return nil, errors.New("awg: failed to apply configuration")
	}

	if err := dev.Up(); err != nil {
		dev.Close()
		return nil, fmt.Errorf("awg: bring device up: %w", err)
	}

	addresses := cfg.Addresses
	if len(addresses) == 0 {
		addresses = []string{"10.8.0.2/32"}
	}
	hasV6Addr := false
	for _, rawAddr := range addresses {
		if p, pErr := netip.ParsePrefix(strings.TrimSpace(rawAddr)); pErr == nil && p.Addr().Is6() {
			hasV6Addr = true
			break
		}
	}
	wantsIPv6Route := hasIPv6DefaultRoute(cfg.AllowedIPs)
	enableIPv6 := hasV6Addr && wantsIPv6Route
	if wantsIPv6Route && !hasV6Addr {
		emitter.log("warning", "awg: ::/0 requested with IPv4-only tunnel address; IPv6 tunnel routing disabled to prevent blackhole")
	}

	sess := &desktopAwgSession{
		dev:         dev,
		ifName:      ifName,
		resolvedIPs: addrs,
		enableIPv6:  enableIPv6,
	}

	// Add explicit bypass routes for ALL resolved IPv4 and IPv6 endpoint addresses
	// before installing split default routes.
	for _, ep := range addrs {
		if ep.Is4() && gw4Err == nil && gw4.IsValid() {
			if bErr := addHostBypassRouteWithInterface(ep, gw4, ""); bErr == nil {
				sess.bypassRoutes = append(sess.bypassRoutes, bypassRouteEntry{ip: ep})
			} else {
				emitter.log("warning", fmt.Sprintf("awg: failed to add IPv4 bypass route for %s: %v", ep, bErr))
			}
		} else if ep.Is6() && gw6Err == nil && gw6.IsValid() {
			if bErr := addHostBypassRouteWithInterface(ep, gw6, gw6IfRef); bErr == nil {
				sess.bypassRoutes = append(sess.bypassRoutes, bypassRouteEntry{ip: ep, ifRef: gw6IfRef})
			} else {
				emitter.log("warning", fmt.Sprintf("awg: failed to add IPv6 bypass route for %s: %v", ep, bErr))
			}
		}
	}

	// Mark defaultRoute before configureAwgInterface so partial failure always rolls back routes/DNS.
	sess.defaultRoute = true
	if err := configureAwgInterface(ifName, addresses, cfg.DNS, mtu, enableIPv6); err != nil {
		_ = sess.Stop()
		return nil, fmt.Errorf("awg: configure interface %s: %w", ifName, err)
	}

	emitter.log("info", fmt.Sprintf("AmneziaWG Direct L3 active on %s (mtu=%d, ipv6=%v, bypass=%d)", ifName, mtu, enableIPv6, len(sess.bypassRoutes)))
	return sess, nil
}

func (s *desktopAwgSession) Stats() (uint64, uint64) {
	s.mu.Lock()
	dev := s.dev
	s.mu.Unlock()
	if dev == nil {
		return 0, 0
	}
	ipcText, err := dev.IpcGet()
	if err != nil {
		return 0, 0
	}
	return parseAwgStatsText(ipcText)
}

func (s *desktopAwgSession) BypassIPs() []netip.Addr {
	s.mu.Lock()
	defer s.mu.Unlock()
	if len(s.resolvedIPs) > 0 {
		out := make([]netip.Addr, len(s.resolvedIPs))
		copy(out, s.resolvedIPs)
		return out
	}
	out := make([]netip.Addr, 0, len(s.bypassRoutes))
	for _, r := range s.bypassRoutes {
		if r.ip.IsValid() {
			out = append(out, r.ip)
		}
	}
	return out
}

func (s *desktopAwgSession) Stop() error {
	s.mu.Lock()
	if s.stopped {
		s.mu.Unlock()
		return nil
	}
	s.stopped = true
	dev := s.dev
	ifName := s.ifName
	bypass := s.bypassRoutes
	hasRoute := s.defaultRoute
	enableIPv6 := s.enableIPv6
	s.dev = nil
	s.bypassRoutes = nil
	s.mu.Unlock()

	if hasRoute {
		_ = teardownAwgInterface(ifName, enableIPv6)
	}
	for _, ep := range bypass {
		_ = removeHostBypassRouteWithInterface(ep.ip, ep.ifRef)
	}
	if dev != nil {
		dev.Close()
	}
	return nil
}
