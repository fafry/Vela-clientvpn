package velatun

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	tun "github.com/sagernet/sing-tun"
	singbuf "github.com/sagernet/sing/common/buf"
	singbufio "github.com/sagernet/sing/common/bufio"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"

	commonlog "github.com/xtls/xray-core/common/log"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
)

type tunHandler struct {
	engine *VelaEngine
}

var _ tun.Handler = (*tunHandler)(nil)

// JudgeFlow rejects trapped IPv6 flows when blockIpv6 is enabled (IPv4-only mode),
// sets a short 10s timeout for UDP:53 DNS flows, and accepts everything else into Xray.
func (h *tunHandler) JudgeFlow(
	network uint8,
	source netip.AddrPort,
	destination netip.AddrPort,
	firstPacket []byte,
) tun.FlowVerdict {
	if h.engine != nil && h.engine.blockIpv6.Load() && destination.Addr().Is6() {
		return tun.FlowVerdict{Action: tun.ActionReject}
	}
	// IPPROTO_UDP = 17: expire DNS NAT mappings promptly to save sockets/RAM.
	if network == 17 && destination.Port() == 53 {
		return tun.FlowVerdict{
			Action:     tun.ActionAccept,
			UDPTimeout: 10 * time.Second,
		}
	}
	return tun.FlowVerdict{Action: tun.ActionAccept}
}

// NewDNSPacket is a no-op because JudgeFlow uses ActionAccept.
func (h *tunHandler) NewDNSPacket(payload []byte, source M.Socksaddr, destination M.Socksaddr, writer N.PacketWriter) {
}

func (h *tunHandler) NewConnectionEx(
	ctx context.Context,
	conn net.Conn,
	source M.Socksaddr,
	destination M.Socksaddr,
	onClose N.CloseHandlerFunc,
) {
	var finalErr error
	defer func() {
		_ = conn.Close()
		if onClose != nil {
			onClose(finalErr)
		}
	}()

	if h.engine != nil && h.engine.blockIpv6.Load() && destination.Addr.Is6() {
		if tc, ok := conn.(*net.TCPConn); ok {
			_ = tc.SetLinger(0)
		}
		finalErr = errors.New("ipv6 blocked in ipv4-only mode")
		return
	}

	inst := h.engine.getInstance()
	if inst == nil {
		finalErr = errors.New("xray not running")
		return
	}

	srcDest := socksaddrToXrayDest(source, xnet.Network_TCP)
	dstDest := socksaddrToXrayDest(destination, xnet.Network_TCP)

	dCtx := session.ContextWithInbound(ctx, &session.Inbound{
		Tag:    "tun-in",
		Source: srcDest,
		Local:  dstDest,
	})
	dCtx = session.ContextWithContent(dCtx, &session.Content{
		SniffingRequest: session.SniffingRequest{
			Enabled:                        true,
			OverrideDestinationForProtocol: []string{"http", "tls", "quic", "fakedns"},
		},
	})

	ob := &session.Outbound{}
	dCtx = session.ContextWithOutbounds(dCtx, []*session.Outbound{ob})
	accessMsg := &commonlog.AccessMessage{
		From:   srcDest,
		To:     dstDest,
		Status: commonlog.AccessAccepted,
	}
	dCtx = commonlog.ContextWithAccessMessage(dCtx, accessMsg)
	// Captured once inside xrayLogHandler.Handle when routedDispatch finishes
	// sniffing + routing; zero per-packet hooks or allocations.
	pendingRoutes.Store(accessMsg, &pendingRoute{
		engine:         h.engine,
		network:        "tcp",
		fallbackTarget: destination.String(),
		outbound:       ob,
	})
	defer func() {
		if v, loaded := pendingRoutes.LoadAndDelete(accessMsg); loaded {
			if pr, ok := v.(*pendingRoute); ok && pr != nil && pr.engine != nil {
				pr.engine.emitConnEvent(pr.network, pr.fallbackTarget, "UNKNOWN")
			}
		}
	}()

	outConn, err := core.Dial(dCtx, inst, dstDest)
	if err != nil {
		finalErr = err
		return
	}
	defer outConn.Close()

	wrapped := singbufio.NewCounterConn(
		conn,
		[]N.CountFunc{func(n int64) { h.engine.uplink.Add(uint64(n)) }},
		[]N.CountFunc{func(n int64) { h.engine.downlink.Add(uint64(n)) }},
	)
	finalErr = singbufio.CopyConn(dCtx, wrapped, outConn)
}

func (h *tunHandler) NewPacketConnectionEx(
	ctx context.Context,
	conn N.PacketConn,
	source M.Socksaddr,
	destination M.Socksaddr,
	onClose N.CloseHandlerFunc,
) {
	var finalErr error
	defer func() {
		_ = conn.Close()
		if onClose != nil {
			onClose(finalErr)
		}
	}()

	if h.engine != nil && h.engine.blockIpv6.Load() && destination.Addr.Is6() {
		finalErr = errors.New("ipv6 blocked in ipv4-only mode")
		return
	}

	inst := h.engine.getInstance()
	if inst == nil {
		finalErr = errors.New("xray not running")
		return
	}

	srcDest := socksaddrToXrayDest(source, xnet.Network_UDP)
	dstDest := socksaddrToXrayDest(destination, xnet.Network_UDP)

	dCtx := session.ContextWithInbound(ctx, &session.Inbound{
		Tag:    "tun-in",
		Source: srcDest,
		Local:  dstDest,
	})
	dCtx = session.ContextWithContent(dCtx, &session.Content{
		SniffingRequest: session.SniffingRequest{
			Enabled:                        true,
			OverrideDestinationForProtocol: []string{"http", "tls", "quic", "fakedns"},
		},
	})

	ob := &session.Outbound{}
	dCtx = session.ContextWithOutbounds(dCtx, []*session.Outbound{ob})
	accessMsg := &commonlog.AccessMessage{
		From:   srcDest,
		To:     dstDest,
		Status: commonlog.AccessAccepted,
	}
	dCtx = commonlog.ContextWithAccessMessage(dCtx, accessMsg)
	// Fired once when the UDP session's first packet goes through routedDispatch.
	pendingRoutes.Store(accessMsg, &pendingRoute{
		engine:         h.engine,
		network:        "udp",
		fallbackTarget: destination.String(),
		outbound:       ob,
	})
	defer func() {
		if v, loaded := pendingRoutes.LoadAndDelete(accessMsg); loaded {
			if pr, ok := v.(*pendingRoute); ok && pr != nil && pr.engine != nil {
				pr.engine.emitConnEvent(pr.network, pr.fallbackTarget, "UNKNOWN")
			}
		}
	}()

	xrayPktConn, err := core.DialUDP(dCtx, inst)
	if err != nil {
		finalErr = err
		return
	}
	defer xrayPktConn.Close()

	countedPkt := singbufio.NewCounterPacketConn(
		conn,
		[]N.CountFunc{func(n int64) { h.engine.uplink.Add(uint64(n)) }},
		[]N.CountFunc{func(n int64) { h.engine.downlink.Add(uint64(n)) }},
	)
	finalErr = singbufio.CopyPacketConn(dCtx, countedPkt, singbufio.NewPacketConn(xrayPktConn))
}

type countingConn struct {
	net.Conn
	up   *atomic.Uint64
	down *atomic.Uint64
}

func (c *countingConn) Read(p []byte) (int, error) {
	n, err := c.Conn.Read(p)
	if n > 0 && c.up != nil {
		c.up.Add(uint64(n))
	}
	return n, err
}

func (c *countingConn) Write(p []byte) (int, error) {
	n, err := c.Conn.Write(p)
	if n > 0 && c.down != nil {
		c.down.Add(uint64(n))
	}
	return n, err
}

type countingPacketConn struct {
	N.PacketConn
	up   *atomic.Uint64
	down *atomic.Uint64
}

func (c *countingPacketConn) ReadPacket(buffer *singbuf.Buffer) (M.Socksaddr, error) {
	dest, err := c.PacketConn.ReadPacket(buffer)
	if err == nil && buffer != nil && buffer.Len() > 0 && c.up != nil {
		c.up.Add(uint64(buffer.Len()))
	}
	return dest, err
}

func (c *countingPacketConn) WritePacket(buffer *singbuf.Buffer, destination M.Socksaddr) error {
	var n uint64
	if buffer != nil {
		n = uint64(buffer.Len())
	}
	err := c.PacketConn.WritePacket(buffer, destination)
	if err == nil && n > 0 && c.down != nil {
		c.down.Add(n)
	}
	return err
}

type eventThrottler struct {
	mu       sync.Mutex
	last     map[string]time.Time
	window   []time.Time
	cooldown time.Duration
	limit    int
}

func newEventThrottler() *eventThrottler {
	return &eventThrottler{
		last:     make(map[string]time.Time),
		window:   make([]time.Time, 0, 32),
		cooldown: 2 * time.Second,
		limit:    24,
	}
}

func (t *eventThrottler) allow(key string) bool {
	now := time.Now()
	t.mu.Lock()
	defer t.mu.Unlock()

	if len(t.last) > 512 {
		for k, ts := range t.last {
			if now.Sub(ts) > t.cooldown {
				delete(t.last, k)
			}
		}
	}

	if ts, ok := t.last[key]; ok && now.Sub(ts) < t.cooldown {
		return false
	}

	cutoff := now.Add(-time.Second)
	kept := 0
	for _, ts := range t.window {
		if ts.After(cutoff) {
			t.window[kept] = ts
			kept++
		}
	}
	t.window = t.window[:kept]
	if len(t.window) >= t.limit {
		return false
	}

	t.last[key] = now
	t.window = append(t.window, now)
	return true
}

type pendingRoute struct {
	engine         *VelaEngine
	network        string
	fallbackTarget string
	outbound       *session.Outbound
}

// pendingRoutes maps in-flight *commonlog.AccessMessage instances (attached
// once per TCP connection / UDP session) to their route tracking metadata.
// Entries are popped via LoadAndDelete inside xrayLogHandler.Handle once Xray's
// routedDispatch finishes sniffing and picking the outbound handler.
var pendingRoutes sync.Map

func normalizeOutboundTag(raw string) string {
	tag := strings.TrimSpace(raw)
	if tag == "" || strings.EqualFold(tag, "tun-in") || strings.EqualFold(tag, "unknown") {
		return "UNKNOWN"
	}
	return tag
}

func extractOutboundFromDetour(detour string) string {
	d := strings.TrimSpace(detour)
	if d == "" {
		return ""
	}
	for _, sep := range []string{" -> ", " >> ", " ==> "} {
		if idx := strings.LastIndex(d, sep); idx >= 0 {
			candidate := strings.TrimSpace(d[idx+len(sep):])
			if candidate != "" && !strings.EqualFold(candidate, "tun-in") {
				return candidate
			}
		}
	}
	if strings.EqualFold(d, "tun-in") {
		return ""
	}
	return d
}

func formatXrayDest(dest xnet.Destination) string {
	if dest.Address == nil || dest.Port == 0 {
		return ""
	}
	return dest.NetAddr()
}

// resolveConnEvent extracts the real outbound tag and sniffed destination
// (preferring domain over IP) written by Xray's routedDispatch into ob/detour.
// If the route cannot be determined, outbound is explicitly "UNKNOWN" (never "tun-in").
func resolveConnEvent(ob *session.Outbound, fallbackTarget string, detour string) (target string, outbound string) {
	if ob != nil {
		if ob.RouteTarget.Address != nil && ob.RouteTarget.Address.Family().IsDomain() {
			target = formatXrayDest(ob.RouteTarget)
		}
		if target == "" && ob.Target.Address != nil && ob.Target.Address.Family().IsDomain() {
			target = formatXrayDest(ob.Target)
		}
		if target == "" && ob.Target.Address != nil && ob.Target.Port > 0 {
			target = formatXrayDest(ob.Target)
		}
		outbound = normalizeOutboundTag(ob.Tag)
	} else {
		outbound = "UNKNOWN"
	}

	if target == "" {
		target = strings.TrimSpace(fallbackTarget)
	}
	if outbound == "UNKNOWN" {
		if fromDetour := extractOutboundFromDetour(detour); fromDetour != "" {
			outbound = normalizeOutboundTag(fromDetour)
		}
	}
	return target, outbound
}

func socksaddrToXrayDest(addr M.Socksaddr, network xnet.Network) xnet.Destination {
	dest := xnet.Destination{
		Network: network,
		Port:    xnet.Port(addr.Port),
	}
	if addr.IsFqdn() {
		dest.Address = xnet.DomainAddress(addr.Fqdn)
	} else {
		dest.Address = xnet.ParseAddress(addr.AddrString())
	}
	return dest
}

func parseTunPrefix(tunAddress string) (netip.Prefix, error) {
	tunAddress = strings.TrimSpace(tunAddress)
	if tunAddress == "" {
		tunAddress = "10.0.0.1/30"
	}
	if !strings.Contains(tunAddress, "/") {
		tunAddress += "/30"
	}
	return netip.ParsePrefix(tunAddress)
}

// isNextAddrBroadcast reports whether addr.Next() lands on the IPv4 subnet
// broadcast address (e.g. 10.0.0.2/30 -> 10.0.0.3), which breaks sing-tun's
// System/Mixed TCP NAT rewrite on Linux/Android because the kernel drops
// packets sourced from a broadcast IP.
func isNextAddrBroadcast(p netip.Prefix) bool {
	if !p.IsValid() || !p.Addr().Is4() || p.Bits() >= 31 {
		return false
	}
	next := p.Addr().Next()
	if !p.Contains(next) {
		return false
	}
	return next == tun.BroadcastAddr([]netip.Prefix{p})
}

// parseTunPrefixes splits a comma-separated tunAddress list into IPv4 and IPv6
// prefixes. Entries without a mask default to /126 (IPv6) or /30 (IPv4); an
// empty tunAddress falls back to 10.0.0.1/30.
func parseTunPrefixes(tunAddress string) (v4 []netip.Prefix, v6 []netip.Prefix, err error) {
	raw := strings.TrimSpace(tunAddress)
	if raw == "" {
		p, perr := netip.ParsePrefix("10.0.0.1/30")
		if perr != nil {
			return nil, nil, perr
		}
		return []netip.Prefix{p}, nil, nil
	}

	var errs []error
	for _, item := range strings.Split(raw, ",") {
		item = strings.TrimSpace(item)
		if item == "" {
			continue
		}
		if !strings.Contains(item, "/") {
			if strings.Contains(item, ":") {
				item += "/126"
			} else {
				item += "/30"
			}
		}
		p, perr := netip.ParsePrefix(item)
		if perr != nil {
			errs = append(errs, fmt.Errorf("velatun: invalid tun address %q: %w", item, perr))
			continue
		}
		switch {
		case p.Addr().Is4():
			v4 = append(v4, p)
		case p.Addr().Is6():
			v6 = append(v6, p)
		}
	}

	if len(errs) > 0 {
		return nil, nil, errors.Join(errs...)
	}
	if len(v4) == 0 && len(v6) == 0 {
		return nil, nil, errors.New("velatun: no valid tun address")
	}

	return v4, v6, nil
}

func resolveEffectiveStackMode(mode string, goos string, v4 []netip.Prefix) (string, string) {
	if mode == "mixed" || mode == "system" {
		if goos == "android" {
			// Android's VpnService.Builder.addDisallowedApplication(packageName) punches
			// a uidrange hole around our app UID in policy routing (and places rule 32000
			// unreachable ahead of table main). Kernel TCP listeners in sing-tun's
			// mixed/system stacks therefore leak SYN-ACKs to wlan0 or hit ENETUNREACH.
			// gVisor terminates TCP/UDP completely in userspace on the tun0 fd.
			return "gvisor", fmt.Sprintf("velatun: %s stack is incompatible with Android excluded-app policy routing; using gvisor", mode)
		}
		if len(v4) > 0 && isNextAddrBroadcast(v4[0]) {
			return "gvisor", fmt.Sprintf("velatun: %s next addr hits subnet broadcast (%s); falling back to gvisor", mode, v4[0])
		}
	}
	return mode, ""
}

func normalizeStackMode(mode string) (string, error) {
	mode = strings.ToLower(strings.TrimSpace(mode))
	if mode == "" {
		return "gvisor", nil
	}
	switch mode {
	case "gvisor", "mixed", "system":
		return mode, nil
	default:
		return "", fmt.Errorf("velatun: unknown stack mode %q", mode)
	}
}

func measureDelayWithConfig(configJson string, testUrl string, timeoutMs int32) int32 {
	if strings.TrimSpace(testUrl) == "" {
		testUrl = "https://www.gstatic.com/generate_204"
	}

	var cfg map[string]any
	if err := json.Unmarshal([]byte(configJson), &cfg); err != nil || cfg == nil {
		return -1
	}
	delete(cfg, "inbounds")
	normalized, err := json.Marshal(cfg)
	if err != nil {
		return -1
	}

	timeout := time.Duration(timeoutMs) * time.Millisecond
	if timeout <= 0 {
		timeout = 5 * time.Second
	}
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()

	startInstanceMu.Lock()
	inst, err := core.StartInstance("json", normalized)
	commonlog.RegisterHandler(&xrayLogHandler{})
	startInstanceMu.Unlock()
	if err != nil || inst == nil {
		return -1
	}
	defer inst.Close()

	u, err := url.Parse(testUrl)
	if err != nil || u.Hostname() == "" {
		return -1
	}

	transport := &http.Transport{
		DisableKeepAlives: true,
		DialContext: func(dialCtx context.Context, network, addr string) (net.Conn, error) {
			host, portStr, splitErr := net.SplitHostPort(addr)
			if splitErr != nil {
				host = u.Hostname()
				if u.Scheme == "https" {
					portStr = "443"
				} else {
					portStr = "80"
				}
			}
			port, convErr := strconv.Atoi(portStr)
			if convErr != nil || port <= 0 || port > 65535 {
				return nil, fmt.Errorf("invalid port %q", portStr)
			}
			dest := xnet.TCPDestination(xnet.ParseAddress(host), xnet.Port(port))
			return core.Dial(dialCtx, inst, dest)
		},
	}
	client := &http.Client{
		Timeout:   timeout,
		Transport: transport,
	}
	defer client.CloseIdleConnections()

	req, err := http.NewRequestWithContext(ctx, http.MethodGet, testUrl, nil)
	if err != nil {
		return -1
	}

	start := time.Now()
	resp, err := client.Do(req)
	if err != nil {
		return -1
	}
	defer resp.Body.Close()
	_, _ = io.Copy(io.Discard, resp.Body)
	if resp.StatusCode < 200 || resp.StatusCode >= 400 {
		return -1
	}

	elapsed := time.Since(start).Milliseconds()
	if elapsed < 1 {
		elapsed = 1
	}
	return int32(elapsed)
}
