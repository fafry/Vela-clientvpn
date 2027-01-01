package velatun

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	awgconn "github.com/amnezia-vpn/amneziawg-go/conn"
	awgdevice "github.com/amnezia-vpn/amneziawg-go/device"
	awgtun "github.com/amnezia-vpn/amneziawg-go/tun"
	"vela-tun-core/internal/awg"
)

// AmneziaWgConfig is the JSON configuration passed from Android to StartAmneziaWG / MeasureDelayAmneziaWG.
// Keys are NEVER logged or embedded in returned error messages.
type AmneziaWgConfig struct {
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

const (
	awgDefaultMTU      = awg.DefaultMTU
	awgMinMTU          = awg.MinMTU
	awgMaxMTU          = awg.MaxMTU
	awgMaxSegmentSize  = awg.MaxSegmentSize
	awgStatsCacheNanos = int64(250 * time.Millisecond)
	awgErrPrefix       = "velatun/awg"
)

var (
	// awgActive tracks whether an engine currently owns a live AmneziaWG device.
	// amneziawg-go v1.0.4 stores H1..H4 magic headers as package-level globals, so
	// stateless delay probes must never run concurrently with a live AWG tunnel.
	awgActive  atomic.Pointer[VelaEngine]
	awgProbeMu sync.Mutex
)

func toInternalAwgConfig(cfg *AmneziaWgConfig) *awg.Config {
	if cfg == nil {
		return nil
	}
	return &awg.Config{
		Endpoint:            cfg.Endpoint,
		PrivateKey:          cfg.PrivateKey,
		PublicKey:           cfg.PublicKey,
		PresharedKey:        cfg.PresharedKey,
		Addresses:           cfg.Addresses,
		DNS:                 cfg.DNS,
		AllowedIPs:          cfg.AllowedIPs,
		MTU:                 cfg.MTU,
		PersistentKeepalive: cfg.PersistentKeepalive,
		Jc:                  cfg.Jc,
		Jmin:                cfg.Jmin,
		Jmax:                cfg.Jmax,
		S1:                  cfg.S1,
		S2:                  cfg.S2,
		H1:                  cfg.H1,
		H2:                  cfg.H2,
		H3:                  cfg.H3,
		H4:                  cfg.H4,
		I1:                  cfg.I1,
		I2:                  cfg.I2,
		I3:                  cfg.I3,
		I4:                  cfg.I4,
		I5:                  cfg.I5,
	}
}

func fromInternalAwgConfig(cfg *awg.Config) *AmneziaWgConfig {
	if cfg == nil {
		return nil
	}
	return &AmneziaWgConfig{
		Endpoint:            cfg.Endpoint,
		PrivateKey:          cfg.PrivateKey,
		PublicKey:           cfg.PublicKey,
		PresharedKey:        cfg.PresharedKey,
		Addresses:           cfg.Addresses,
		DNS:                 cfg.DNS,
		AllowedIPs:          cfg.AllowedIPs,
		MTU:                 cfg.MTU,
		PersistentKeepalive: cfg.PersistentKeepalive,
		Jc:                  cfg.Jc,
		Jmin:                cfg.Jmin,
		Jmax:                cfg.Jmax,
		S1:                  cfg.S1,
		S2:                  cfg.S2,
		H1:                  cfg.H1,
		H2:                  cfg.H2,
		H3:                  cfg.H3,
		H4:                  cfg.H4,
		I1:                  cfg.I1,
		I2:                  cfg.I2,
		I3:                  cfg.I3,
		I4:                  cfg.I4,
		I5:                  cfg.I5,
	}
}

// parseAwgConfigJSON decodes and strictly validates an AmneziaWgConfig without
// ever exposing key material in returned errors.
func parseAwgConfigJSON(rawJSON string) (*AmneziaWgConfig, error) {
	parsed, err := awg.ParseJSON(rawJSON, awgErrPrefix)
	if err != nil {
		return nil, err
	}
	return fromInternalAwgConfig(parsed), nil
}

func decodeWgKeyToHex(raw string, fieldName string) (string, error) {
	return awg.DecodeKeyToHex(raw, fieldName, awgErrPrefix)
}

func splitEndpointHostPort(endpoint string) (string, int, error) {
	return awg.SplitEndpointHostPort(endpoint, awgErrPrefix)
}

func validateAwgConfig(cfg *AmneziaWgConfig) error {
	return awg.Validate(toInternalAwgConfig(cfg), awgErrPrefix)
}

func isHostnameEndpoint(endpoint string) bool {
	return awg.IsHostnameEndpoint(endpoint)
}

func resolveEndpointIP(ctx context.Context, endpoint string) (string, error) {
	host, port, err := splitEndpointHostPort(endpoint)
	if err != nil {
		return "", err
	}
	if addr, parseErr := netip.ParseAddr(host); parseErr == nil {
		return net.JoinHostPort(addr.String(), strconv.Itoa(port)), nil
	}
	resolveCtx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	ips, err := net.DefaultResolver.LookupIPAddr(resolveCtx, host)
	if err != nil || len(ips) == 0 {
		return "", fmt.Errorf("velatun/awg: failed to resolve endpoint host %q", host)
	}
	// Prefer IPv4 for broad mobile/NAT64 compatibility, fall back to first returned address.
	chosen := ips[0].IP
	for _, ip := range ips {
		if v4 := ip.IP.To4(); v4 != nil {
			chosen = v4
			break
		}
	}
	return net.JoinHostPort(chosen.String(), strconv.Itoa(port)), nil
}

// buildAwgUapi builds the UAPI set payload for amneziawg-go.
// Returned string CONTAINS SECRETS — never log it!
func buildAwgUapi(cfg *AmneziaWgConfig, resolvedEndpoint string) (string, error) {
	return awg.BuildUapi(toInternalAwgConfig(cfg), resolvedEndpoint, awgErrPrefix)
}

// parseAwgIpcStats parses tx_bytes, rx_bytes, and max last_handshake_time_sec from device.IpcGet().
func parseAwgIpcStats(ipcText string) (txBytes uint64, rxBytes uint64, lastHandshakeSec int64) {
	return awg.ParseStatsText(ipcText)
}

func redactAwgLog(msg string) string {
	return awg.RedactLog(msg)
}

func newAwgLogger(engine *VelaEngine) *awgdevice.Logger {
	emit := func(level string, format string, args ...any) {
		if engine == nil {
			return
		}
		cb := engine.getCallback()
		if cb == nil {
			return
		}
		cb.OnLog(level, redactAwgLog(fmt.Sprintf(format, args...)))
	}
	return &awgdevice.Logger{
		Verbosef: func(format string, args ...any) {
			// Suppress noisy verbose logs on mobile.
		},
		Errorf: func(format string, args ...any) {
			emit("error", "awg: "+format, args...)
		},
	}
}

// protectingBind wraps an amneziawg-go conn.Bind and ensures every opened UDP
// socket fd is protected via Android VpnService.protect() before packets flow.
type protectingBind struct {
	inner   awgconn.Bind
	protect func(fd int32) bool
	onLog   func(level, msg string)
}

func newProtectingBind(engine *VelaEngine) *protectingBind {
	return &protectingBind{
		inner: awgconn.NewDefaultBind(),
		protect: func(fd int32) bool {
			if engine == nil {
				return true
			}
			cb := engine.getCallback()
			if cb == nil {
				return true
			}
			return cb.Protect(fd)
		},
		onLog: func(level, msg string) {
			if engine != nil {
				if cb := engine.getCallback(); cb != nil {
					cb.OnLog(level, msg)
				}
			}
		},
	}
}

func (b *protectingBind) Open(port uint16) ([]awgconn.ReceiveFunc, uint16, error) {
	fns, actualPort, err := b.inner.Open(port)
	if err != nil {
		return nil, 0, err
	}
	if err := protectAwgBindSockets(b.inner, b.protect); err != nil {
		_ = b.inner.Close()
		if b.onLog != nil {
			b.onLog("error", err.Error())
		}
		return nil, 0, err
	}
	return fns, actualPort, nil
}

func (b *protectingBind) Close() error {
	return b.inner.Close()
}

func (b *protectingBind) SetMark(mark uint32) error {
	return b.inner.SetMark(mark)
}

func (b *protectingBind) Send(bufs [][]byte, ep awgconn.Endpoint) error {
	return b.inner.Send(bufs, ep)
}

func (b *protectingBind) ParseEndpoint(s string) (awgconn.Endpoint, error) {
	return b.inner.ParseEndpoint(s)
}

func (b *protectingBind) BatchSize() int {
	return b.inner.BatchSize()
}

// discardTun is a minimal in-memory awgtun.Device used solely for stateless
// AmneziaWG handshake RTT probes (zero packet forwarding, zero gVisor overhead).
type discardTun struct {
	mtu    int
	events chan awgtun.Event
	closed chan struct{}
	once   sync.Once
}

func newDiscardTun(mtu int) *discardTun {
	if mtu < awgMinMTU || mtu > awgMaxMTU {
		mtu = awgDefaultMTU
	}
	return &discardTun{
		mtu:    mtu,
		events: make(chan awgtun.Event, 1),
		closed: make(chan struct{}),
	}
}

func (d *discardTun) File() *os.File { return nil }
func (d *discardTun) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	<-d.closed
	return 0, os.ErrClosed
}
func (d *discardTun) Write(bufs [][]byte, offset int) (int, error) { return len(bufs), nil }
func (d *discardTun) MTU() (int, error)                            { return d.mtu, nil }
func (d *discardTun) Name() (string, error)                        { return "vela-awg-probe", nil }
func (d *discardTun) Events() <-chan awgtun.Event                  { return d.events }
func (d *discardTun) Close() error {
	d.once.Do(func() {
		close(d.closed)
		close(d.events)
	})
	return nil
}
func (d *discardTun) BatchSize() int { return 1 }

// StartAmneziaWG starts an in-process amneziawg-go device directly over a dup'd tunFd.
func (e *VelaEngine) StartAmneziaWG(
	awgConfigJson string,
	tunFd int32,
	callback PlatformCallback,
) error {
	e.SetCallback(callback)

	e.lifecycleMu.Lock()
	defer e.lifecycleMu.Unlock()

	if err := e.stopLocked(); err != nil {
		teardownErr := fmt.Errorf("velatun/awg: teardown before start failed: %w", err)
		if cb := e.getCallback(); cb != nil {
			cb.OnLog("error", teardownErr.Error())
		}
		return teardownErr
	}

	if tunFd < 0 {
		return fmt.Errorf("velatun/awg: invalid tun fd %d", tunFd)
	}

	cfg, err := parseAwgConfigJSON(awgConfigJson)
	if err != nil {
		return err
	}

	resolvedEndpoint, err := resolveEndpointIP(context.Background(), cfg.Endpoint)
	if err != nil {
		return err
	}
	pubHex, err := decodeWgKeyToHex(cfg.PublicKey, "publicKey")
	if err != nil {
		return err
	}
	uapi, err := buildAwgUapi(cfg, resolvedEndpoint)
	if err != nil {
		return err
	}

	tunDev, _, err := openAwgTunFromFd(tunFd)
	if err != nil {
		return err
	}

	bind := newProtectingBind(e)
	dev := awgdevice.NewDevice(tunDev, bind, newAwgLogger(e))
	awgProbeMu.Lock()
	if err := dev.IpcSet(uapi); err != nil {
		awgProbeMu.Unlock()
		dev.Close()
		return errors.New("velatun/awg: failed to apply AmneziaWG configuration")
	}

	if err := claimActiveEngine(e); err != nil {
		awgProbeMu.Unlock()
		dev.Close()
		return err
	}
	awgActive.Store(e)
	if err := dev.Up(); err != nil {
		awgActive.CompareAndSwap(e, nil)
		releaseActiveEngine(e)
		awgProbeMu.Unlock()
		dev.Close()
		return fmt.Errorf("velatun/awg: failed to bring up device: %w", err)
	}
	awgProbeMu.Unlock()

	e.mu.Lock()
	e.awgDevice = dev
	e.awgTun = tunDev
	e.awgBind = bind
	e.awgMode = true
	e.awgEndpoint = strings.TrimSpace(cfg.Endpoint)
	e.awgPeerPubHex = pubHex
	e.awgResolvedEP = resolvedEndpoint
	e.uplink.Store(0)
	e.downlink.Store(0)
	e.awgStatsAtNano.Store(0)
	e.awgStatsGen.Add(1)
	e.starting = false
	e.running = true
	e.mu.Unlock()

	if cb := e.getCallback(); cb != nil {
		cb.OnLog("info", "velatun/awg: AmneziaWG started (Direct L3 TUN)")
	}
	return nil
}

func (e *VelaEngine) refreshAwgStatsLockedOrCached() {
	now := time.Now().UnixNano()
	last := e.awgStatsAtNano.Load()
	if now-last < awgStatsCacheNanos {
		return
	}
	e.mu.Lock()
	dev := e.awgDevice
	isAwg := e.awgMode && e.running
	gen := e.awgStatsGen.Load()
	e.mu.Unlock()
	if !isAwg || dev == nil {
		return
	}
	if !e.awgStatsAtNano.CompareAndSwap(last, now) {
		return
	}
	ipcText, err := dev.IpcGet()
	if err != nil {
		return
	}
	tx, rx, _ := parseAwgIpcStats(ipcText)
	if e.awgStatsGen.Load() != gen {
		return
	}
	e.uplink.Store(tx)
	e.downlink.Store(rx)
}

// MeasureDelayAmneziaWG performs a real AmneziaWG handshake RTT probe without
// touching lifecycleMu or interfering with an active AmneziaWG tunnel.
func (e *VelaEngine) MeasureDelayAmneziaWG(awgConfigJson string, timeoutMs int32) int32 {
	if e == nil {
		return -1
	}
	// amneziawg-go v1.0.4 uses global H1..H4 magic headers; never mutate them
	// while an active AmneziaWG tunnel is running.
	if awgActive.Load() != nil {
		return -1
	}
	awgProbeMu.Lock()
	defer awgProbeMu.Unlock()
	if awgActive.Load() != nil {
		return -1
	}

	cfg, err := parseAwgConfigJSON(awgConfigJson)
	if err != nil {
		return -1
	}

	timeout := time.Duration(timeoutMs) * time.Millisecond
	if timeout <= 0 {
		timeout = 4 * time.Second
	}
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()

	resolvedEndpoint, err := resolveEndpointIP(ctx, cfg.Endpoint)
	if err != nil {
		return -1
	}
	uapi, err := buildAwgUapi(cfg, resolvedEndpoint)
	if err != nil {
		return -1
	}

	probeTun := newDiscardTun(cfg.MTU)
	bind := newProtectingBind(activeEngine.Load())
	quietLogger := &awgdevice.Logger{
		Verbosef: func(string, ...any) {},
		Errorf:   func(string, ...any) {},
	}
	dev := awgdevice.NewDevice(probeTun, bind, quietLogger)
	defer dev.Close()

	if err := dev.IpcSet(uapi); err != nil {
		return -1
	}
	start := time.Now()
	if err := dev.Up(); err != nil {
		return -1
	}
	dev.SendKeepalivesToPeersWithCurrentKeypair()

	// Trigger initiation explicitly by sending a handshake initiation via peer lookup.
	// SendHandshakeInitiation is triggered automatically by keepalive or packet;
	// keepalive when no current keypair triggers an initiation immediately in wg-go.
	ticker := time.NewTicker(40 * time.Millisecond)
	defer ticker.Stop()

	// First send a tiny keepalive packet? Trigger via UAPI persistent_keepalive_interval=1
	// if caller didn't set keepalive so amneziawg-go immediately initiates a handshake.
	if cfg.PersistentKeepalive <= 0 {
		pubHex, pubErr := decodeWgKeyToHex(cfg.PublicKey, "publicKey")
		if pubErr == nil {
			_ = dev.IpcSet(fmt.Sprintf("public_key=%s\npersistent_keepalive_interval=1\n", pubHex))
		}
	}

	for {
		ipcText, gErr := dev.IpcGet()
		if gErr == nil {
			_, _, hsSec := parseAwgIpcStats(ipcText)
			if hsSec > 0 {
				elapsed := time.Since(start).Milliseconds()
				if elapsed < 1 {
					elapsed = 1
				}
				return int32(elapsed)
			}
		}
		select {
		case <-ctx.Done():
			return -1
		case <-ticker.C:
		}
	}
}
