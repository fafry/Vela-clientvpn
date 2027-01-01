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
	bypassRoutes []netip.Addr
	defaultRoute bool
	enableIPv6   bool
	stopped      bool
}

func hasIPv6DefaultRoute(allowedIPs []string) bool {
	if len(allowedIPs) == 0 {
		return true
	}
	for _, raw := range allowedIPs {
		trimmed := strings.TrimSpace(raw)
		if trimmed == "::/0" {
			return true
		}
	}
	return false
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

	host, portStr, _ := net.SplitHostPort(strings.TrimSpace(cfg.Endpoint))
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	addrs := resolveAllIPAddrs(ctx, []string{host})
	cancel()

	resolvedEndpoint := strings.TrimSpace(cfg.Endpoint)
	if len(addrs) > 0 {
		resolvedEndpoint = net.JoinHostPort(addrs[0].String(), portStr)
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
	enableIPv6 := hasV6Addr && hasIPv6DefaultRoute(cfg.AllowedIPs)

	sess := &desktopAwgSession{
		dev:        dev,
		ifName:     ifName,
		enableIPv6: enableIPv6,
	}

	// Add explicit bypass routes for ALL resolved IPv4 and IPv6 endpoint addresses
	// before installing split default routes.
	gw4, gw4Err := getDefaultGatewayV4()
	gw6, gw6Err := getDefaultGatewayV6()
	for _, ep := range addrs {
		if ep.Is4() && gw4Err == nil && gw4.IsValid() {
			if addHostBypassRoute(ep, gw4) == nil {
				sess.bypassRoutes = append(sess.bypassRoutes, ep)
			}
		} else if ep.Is6() && gw6Err == nil && gw6.IsValid() {
			if addHostBypassRoute(ep, gw6) == nil {
				sess.bypassRoutes = append(sess.bypassRoutes, ep)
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
		_ = removeHostBypassRoute(ep)
	}
	if dev != nil {
		dev.Close()
	}
	return nil
}
