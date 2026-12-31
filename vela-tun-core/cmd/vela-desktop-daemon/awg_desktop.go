package main

import (
	"context"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"

	awgconn "github.com/amnezia-vpn/amneziawg-go/conn"
	awgdevice "github.com/amnezia-vpn/amneziawg-go/device"
	awgtun "github.com/amnezia-vpn/amneziawg-go/tun"
)

const (
	desktopAwgDefaultMTU = 1420
	desktopAwgMinMTU     = 576
	desktopAwgMaxMTU     = 9000
)

// desktopAwgConfig mirrors velatun.AmneziaWgConfig so package velatun's
// gomobile surface remains completely unchanged.
type desktopAwgConfig struct {
	Endpoint            string   `json:"endpoint"`
	PrivateKey          string   `json:"privateKey"`
	PublicKey           string   `json:"publicKey"`
	PresharedKey        string   `json:"presharedKey,omitempty"`
	Addresses           []string `json:"addresses,omitempty"`
	DNS                 []string `json:"dns,omitempty"`
	AllowedIPs          []string `json:"allowedIps,omitempty"`
	MTU                 int      `json:"mtu,omitempty"`
	PersistentKeepalive int      `json:"persistentKeepalive,omitempty"`
	Jc                  *int     `json:"jc,omitempty"`
	Jmin                *int     `json:"jmin,omitempty"`
	Jmax                *int     `json:"jmax,omitempty"`
	S1                  *int     `json:"s1,omitempty"`
	S2                  *int     `json:"s2,omitempty"`
	H1                  *uint32  `json:"h1,omitempty"`
	H2                  *uint32  `json:"h2,omitempty"`
	H3                  *uint32  `json:"h3,omitempty"`
	H4                  *uint32  `json:"h4,omitempty"`
	I1                  string   `json:"i1,omitempty"`
	I2                  string   `json:"i2,omitempty"`
	I3                  string   `json:"i3,omitempty"`
	I4                  string   `json:"i4,omitempty"`
	I5                  string   `json:"i5,omitempty"`
}

func desktopAwgInterfaceName() string {
	if runtime.GOOS == "windows" {
		return "VelaAWG"
	}
	return "vela-awg0"
}

func decodeDesktopWgKeyHex(raw, field string) (string, error) {
	cleaned := strings.ReplaceAll(strings.TrimSpace(raw), " ", "+")
	if cleaned == "" {
		return "", fmt.Errorf("awg: missing %s", field)
	}
	var b []byte
	var err error
	if len(cleaned) == 64 {
		b, err = hex.DecodeString(cleaned)
	}
	if len(b) != 32 || err != nil {
		for _, enc := range []*base64.Encoding{
			base64.StdEncoding,
			base64.RawStdEncoding,
			base64.URLEncoding,
			base64.RawURLEncoding,
		} {
			b, err = enc.DecodeString(cleaned)
			if err == nil && len(b) == 32 {
				break
			}
		}
	}
	if err != nil || len(b) != 32 {
		return "", fmt.Errorf("awg: invalid %s (expected 32-byte key)", field)
	}
	return hex.EncodeToString(b), nil
}

func parseAndValidateDesktopAwg(rawJSON string) (*desktopAwgConfig, error) {
	var cfg desktopAwgConfig
	if err := json.Unmarshal([]byte(rawJSON), &cfg); err != nil {
		return nil, errors.New("awg: invalid JSON config")
	}
	if _, err := decodeDesktopWgKeyHex(cfg.PrivateKey, "privateKey"); err != nil {
		return nil, err
	}
	if _, err := decodeDesktopWgKeyHex(cfg.PublicKey, "publicKey"); err != nil {
		return nil, err
	}
	if strings.TrimSpace(cfg.PresharedKey) != "" {
		if _, err := decodeDesktopWgKeyHex(cfg.PresharedKey, "presharedKey"); err != nil {
			return nil, err
		}
	}
	host, portStr, err := net.SplitHostPort(strings.TrimSpace(cfg.Endpoint))
	if err != nil || strings.TrimSpace(host) == "" {
		return nil, errors.New("awg: invalid endpoint (expected host:port)")
	}
	port, err := strconv.Atoi(portStr)
	if err != nil || port < 1 || port > 65535 {
		return nil, errors.New("awg: endpoint port must be 1..65535")
	}
	if cfg.MTU != 0 && (cfg.MTU < desktopAwgMinMTU || cfg.MTU > desktopAwgMaxMTU) {
		return nil, fmt.Errorf("awg: mtu must be %d..%d", desktopAwgMinMTU, desktopAwgMaxMTU)
	}
	if cfg.Jmin != nil && cfg.Jmax != nil && *cfg.Jmax < *cfg.Jmin {
		return nil, errors.New("awg: jmax must be >= jmin")
	}
	if cfg.Jc != nil && *cfg.Jc > 0 && (cfg.Jmax == nil || *cfg.Jmax <= 0) {
		return nil, errors.New("awg: jmax must be > 0 when jc > 0")
	}
	return &cfg, nil
}

// buildDesktopAwgUapi generates the UAPI payload. Returned string CONTAINS SECRETS — never log it!
func buildDesktopAwgUapi(cfg *desktopAwgConfig, resolvedEndpoint string) (string, error) {
	privHex, err := decodeDesktopWgKeyHex(cfg.PrivateKey, "privateKey")
	if err != nil {
		return "", err
	}
	pubHex, err := decodeDesktopWgKeyHex(cfg.PublicKey, "publicKey")
	if err != nil {
		return "", err
	}
	var pskHex string
	if strings.TrimSpace(cfg.PresharedKey) != "" {
		pskHex, err = decodeDesktopWgKeyHex(cfg.PresharedKey, "presharedKey")
		if err != nil {
			return "", err
		}
	}

	var b strings.Builder
	fmt.Fprintf(&b, "private_key=%s\nreplace_peers=true\n", privHex)
	if cfg.Jc != nil {
		fmt.Fprintf(&b, "jc=%d\n", *cfg.Jc)
	}
	if cfg.Jmin != nil {
		fmt.Fprintf(&b, "jmin=%d\n", *cfg.Jmin)
	}
	if cfg.Jmax != nil {
		fmt.Fprintf(&b, "jmax=%d\n", *cfg.Jmax)
	}
	if cfg.S1 != nil {
		fmt.Fprintf(&b, "s1=%d\n", *cfg.S1)
	}
	if cfg.S2 != nil {
		fmt.Fprintf(&b, "s2=%d\n", *cfg.S2)
	}
	if cfg.H1 != nil && *cfg.H1 > 4 {
		fmt.Fprintf(&b, "h1=%d\n", *cfg.H1)
	}
	if cfg.H2 != nil && *cfg.H2 > 4 {
		fmt.Fprintf(&b, "h2=%d\n", *cfg.H2)
	}
	if cfg.H3 != nil && *cfg.H3 > 4 {
		fmt.Fprintf(&b, "h3=%d\n", *cfg.H3)
	}
	if cfg.H4 != nil && *cfg.H4 > 4 {
		fmt.Fprintf(&b, "h4=%d\n", *cfg.H4)
	}
	for _, sig := range []struct{ k, v string }{
		{"i1", cfg.I1}, {"i2", cfg.I2}, {"i3", cfg.I3}, {"i4", cfg.I4}, {"i5", cfg.I5},
	} {
		if t := strings.TrimSpace(sig.v); t != "" {
			fmt.Fprintf(&b, "%s=%s\n", sig.k, t)
		}
	}

	fmt.Fprintf(&b, "public_key=%s\n", pubHex)
	if pskHex != "" {
		fmt.Fprintf(&b, "preshared_key=%s\n", pskHex)
	}
	if resolvedEndpoint != "" {
		fmt.Fprintf(&b, "endpoint=%s\n", resolvedEndpoint)
	}
	b.WriteString("replace_allowed_ips=true\n")
	allowed := cfg.AllowedIPs
	if len(allowed) == 0 {
		allowed = []string{"0.0.0.0/0", "::/0"}
	}
	for _, a := range allowed {
		if t := strings.TrimSpace(a); t != "" {
			fmt.Fprintf(&b, "allowed_ip=%s\n", t)
		}
	}
	if cfg.PersistentKeepalive > 0 {
		fmt.Fprintf(&b, "persistent_keepalive_interval=%d\n", cfg.PersistentKeepalive)
	}
	return b.String(), nil
}

func parseAwgStatsText(ipcText string) (rxBytes, txBytes uint64) {
	for _, line := range strings.Split(ipcText, "\n") {
		key, val, ok := strings.Cut(strings.TrimSpace(line), "=")
		if !ok {
			continue
		}
		switch key {
		case "rx_bytes":
			if v, err := strconv.ParseUint(val, 10, 64); err == nil {
				rxBytes += v
			}
		case "tx_bytes":
			if v, err := strconv.ParseUint(val, 10, 64); err == nil {
				txBytes += v
			}
		}
	}
	return rxBytes, txBytes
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
			emitter.log("error", "awg: "+fmt.Sprintf(format, args...))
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

	// Configure TUN addresses, DNS and default route(s) with guaranteed rollback on error.
	if err := configureAwgInterface(ifName, addresses, cfg.DNS, mtu, enableIPv6); err != nil {
		_ = sess.Stop()
		return nil, fmt.Errorf("awg: configure interface %s: %w", ifName, err)
	}
	sess.defaultRoute = true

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
