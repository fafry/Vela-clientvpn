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
	endpointIP   netip.Addr
	addedBypass  bool
	defaultRoute bool
	stopped      bool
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
	addrs := resolveIPv4Addrs(ctx, []string{host})
	cancel()

	var endpointIP netip.Addr
	resolvedEndpoint := strings.TrimSpace(cfg.Endpoint)
	if len(addrs) > 0 {
		endpointIP = addrs[0]
		resolvedEndpoint = net.JoinHostPort(endpointIP.String(), portStr)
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

	sess := &desktopAwgSession{
		dev:        dev,
		ifName:     ifName,
		endpointIP: endpointIP,
	}

	// Add explicit bypass route to the AmneziaWG endpoint IP before installing default route.
	if endpointIP.IsValid() {
		if gw, gwErr := getDefaultGatewayV4(); gwErr == nil && gw.IsValid() {
			if addHostBypassRoute(endpointIP, gw) == nil {
				sess.addedBypass = true
			}
		}
	}

	// Configure TUN addresses, DNS and default route with guaranteed rollback on error.
	addresses := cfg.Addresses
	if len(addresses) == 0 {
		addresses = []string{"10.8.0.2/32"}
	}
	if err := configureAwgInterface(ifName, addresses, cfg.DNS, mtu); err != nil {
		_ = sess.Stop()
		return nil, fmt.Errorf("awg: configure interface %s: %w", ifName, err)
	}
	sess.defaultRoute = true

	emitter.log("info", fmt.Sprintf("AmneziaWG Direct L3 active on %s (mtu=%d)", ifName, mtu))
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
	ep := s.endpointIP
	hasBypass := s.addedBypass
	hasRoute := s.defaultRoute
	s.dev = nil
	s.mu.Unlock()

	if hasRoute {
		_ = teardownAwgInterface(ifName)
	}
	if hasBypass && ep.IsValid() {
		_ = removeHostBypassRoute(ep)
	}
	if dev != nil {
		dev.Close()
	}
	return nil
}
