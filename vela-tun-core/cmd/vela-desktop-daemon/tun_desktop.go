package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	tun "github.com/sagernet/sing-tun"
	singbuf "github.com/sagernet/sing/common/buf"
	singbufio "github.com/sagernet/sing/common/bufio"
	singlogger "github.com/sagernet/sing/common/logger"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"

	commonlog "github.com/xtls/xray-core/common/log"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
	_ "github.com/xtls/xray-core/main/distro/all"
)

const (
	desktopTunAddrV4 = "172.19.0.1/30"
	desktopTunAddrV6 = "fdfe:dcba:9876::1/126"
	desktopTunDNSV4  = "1.1.1.1"
	desktopTunDNSV6  = "2606:4700:4700::1111"
	desktopTunMTU    = 1420
)

type desktopTunSession struct {
	mu           sync.Mutex
	instance     *core.Instance
	nativeTun    tun.Tun
	stack        tun.Stack
	cancel       context.CancelFunc
	bypassRoutes []bypassRouteEntry
	resolvedIPs  []netip.Addr
	gateway      netip.Addr
	rxBytes      atomic.Uint64
	txBytes      atomic.Uint64
	stopped      bool
	emitter      *jsonEmitter
}

func desktopTunInterfaceName() string {
	if runtime.GOOS == "windows" {
		return "VelaXray"
	}
	return "vela0"
}

// extractXrayServerHosts inspects outbounds in an Xray JSON config and collects
// remote server hostnames/IPs (skipping freedom/blackhole/dns/loopback).
func extractXrayServerHosts(configJSON string) []string {
	var root struct {
		Outbounds []map[string]any `json:"outbounds"`
	}
	if err := json.Unmarshal([]byte(configJSON), &root); err != nil {
		return nil
	}
	seen := make(map[string]struct{})
	var out []string
	add := func(host string) {
		h := strings.Trim(strings.TrimSpace(host), "[]")
		if h == "" || strings.EqualFold(h, "localhost") || h == "127.0.0.1" || h == "::1" {
			return
		}
		if _, ok := seen[h]; !ok {
			seen[h] = struct{}{}
			out = append(out, h)
		}
	}

	for _, ob := range root.Outbounds {
		proto, _ := ob["protocol"].(string)
		switch strings.ToLower(proto) {
		case "freedom", "blackhole", "dns", "loopback":
			continue
		}
		settings, ok := ob["settings"].(map[string]any)
		if !ok {
			continue
		}
		if vnext, ok := settings["vnext"].([]any); ok {
			for _, item := range vnext {
				if m, ok := item.(map[string]any); ok {
					if addr, ok := m["address"].(string); ok {
						add(addr)
					}
				}
			}
		}
		if servers, ok := settings["servers"].([]any); ok {
			for _, item := range servers {
				if m, ok := item.(map[string]any); ok {
					if addr, ok := m["address"].(string); ok {
						add(addr)
					}
				}
			}
		}
		if addr, ok := settings["address"].(string); ok {
			trimmed := strings.TrimSpace(addr)
			if h, _, err := net.SplitHostPort(trimmed); err == nil {
				add(h)
			} else {
				add(trimmed)
			}
		}
		if peers, ok := settings["peers"].([]any); ok {
			for _, item := range peers {
				if m, ok := item.(map[string]any); ok {
					if ep, ok := m["endpoint"].(string); ok {
						if h, _, err := net.SplitHostPort(ep); err == nil {
							add(h)
						}
					}
				}
			}
		}
	}
	return out
}

func resolveAllIPAddrs(ctx context.Context, hosts []string) []netip.Addr {
	seen := make(map[netip.Addr]struct{})
	var addrs []netip.Addr
	for _, h := range hosts {
		if ip, err := netip.ParseAddr(h); err == nil {
			ip = ip.Unmap()
			if !ip.IsLoopback() && !ip.IsUnspecified() {
				if _, ok := seen[ip]; !ok {
					seen[ip] = struct{}{}
					addrs = append(addrs, ip)
				}
			}
			continue
		}
		rCtx, cancel := context.WithTimeout(ctx, 4*time.Second)
		ips, err := net.DefaultResolver.LookupIPAddr(rCtx, h)
		cancel()
		if err != nil {
			continue
		}
		for _, ip := range ips {
			addr, ok := netip.AddrFromSlice(ip.IP)
			if !ok {
				continue
			}
			addr = addr.Unmap()
			if !addr.IsLoopback() && !addr.IsUnspecified() {
				if _, exists := seen[addr]; !exists {
					seen[addr] = struct{}{}
					addrs = append(addrs, addr)
				}
			}
		}
	}
	return addrs
}

func resolveIPv4Addrs(ctx context.Context, hosts []string) []netip.Addr {
	seen := make(map[netip.Addr]struct{})
	var addrs []netip.Addr
	for _, h := range hosts {
		if ip, err := netip.ParseAddr(h); err == nil {
			if ip.Is4() && !ip.IsLoopback() {
				if _, ok := seen[ip]; !ok {
					seen[ip] = struct{}{}
					addrs = append(addrs, ip)
				}
			}
			continue
		}
		rCtx, cancel := context.WithTimeout(ctx, 4*time.Second)
		ips, err := net.DefaultResolver.LookupIPAddr(rCtx, h)
		cancel()
		if err != nil {
			continue
		}
		for _, ip := range ips {
			if v4 := ip.IP.To4(); v4 != nil {
				addr, ok := netip.AddrFromSlice(v4)
				if ok && addr.Is4() && !addr.IsLoopback() {
					if _, exists := seen[addr]; !exists {
						seen[addr] = struct{}{}
						addrs = append(addrs, addr)
					}
				}
			}
		}
	}
	return addrs
}

func buildExcludePrefixes(bypassIPs []netip.Addr) []netip.Prefix {
	defaults := []string{
		"127.0.0.0/8",
		"10.0.0.0/8",
		"172.16.0.0/12",
		"192.168.0.0/16",
		"169.254.0.0/16",
	}
	prefixes := make([]netip.Prefix, 0, len(defaults)+len(bypassIPs))
	for _, d := range defaults {
		if p, err := netip.ParsePrefix(d); err == nil {
			prefixes = append(prefixes, p)
		}
	}
	for _, ip := range bypassIPs {
		if ip.Is4() {
			prefixes = append(prefixes, netip.PrefixFrom(ip, 32))
		}
	}
	return prefixes
}

func resolveDesktopTunDNS(preset string) []netip.Addr {
	switch strings.ToUpper(strings.TrimSpace(preset)) {
	case "GOOGLE", "GOOGLE_DOH":
		return []netip.Addr{netip.MustParseAddr("8.8.8.8"), netip.MustParseAddr("2001:4860:4860::8888")}
	case "QUAD9", "QUAD9_DOH":
		return []netip.Addr{netip.MustParseAddr("9.9.9.9"), netip.MustParseAddr("2620:fe::fe")}
	case "ADGUARD", "ADGUARD_DOH", "ADGUARD_DOQ":
		return []netip.Addr{netip.MustParseAddr("94.140.14.14"), netip.MustParseAddr("2a10:50c0::ad1:ff")}
	default:
		return []netip.Addr{netip.MustParseAddr(desktopTunDNSV4), netip.MustParseAddr(desktopTunDNSV6)}
	}
}

func buildExcludePrefixesV6(bypassIPs []netip.Addr) []netip.Prefix {
	defaults := []string{
		"::1/128",
		"fc00::/7",
		"fe80::/10",
	}
	prefixes := make([]netip.Prefix, 0, len(defaults)+len(bypassIPs))
	for _, d := range defaults {
		if p, err := netip.ParsePrefix(d); err == nil {
			prefixes = append(prefixes, p)
		}
	}
	for _, ip := range bypassIPs {
		if ip.Is6() {
			prefixes = append(prefixes, netip.PrefixFrom(ip, 128))
		}
	}
	return prefixes
}

var desktopStartInstanceMu sync.Mutex

func startXrayTun(configJSON string, meta desktopMetadata, emitter *jsonEmitter) (activeSession, error) {
	ctx, cancel := context.WithCancel(context.Background())

	// Collect server IPs before TUN alters the routing table.
	hosts := extractXrayServerHosts(configJSON)
	bypassIPs := resolveAllIPAddrs(ctx, hosts)
	seenBypass := make(map[netip.Addr]struct{}, len(bypassIPs))
	for _, ip := range bypassIPs {
		seenBypass[ip] = struct{}{}
	}
	for _, rawIP := range meta.BypassAddresses {
		if addr, err := netip.ParseAddr(strings.TrimSpace(rawIP)); err == nil {
			addr = addr.Unmap()
			if !addr.IsLoopback() && !addr.IsUnspecified() {
				if _, exists := seenBypass[addr]; !exists {
					seenBypass[addr] = struct{}{}
					bypassIPs = append(bypassIPs, addr)
				}
			}
		}
	}

	gateway4, _ := getDefaultGatewayV4()
	gateway6, gw6IfRef, _ := getDefaultGatewayV6WithInterface()
	enableIPv6 := gateway6.IsValid()
	addedBypass := make([]bypassRouteEntry, 0, len(bypassIPs))
	for _, ip := range bypassIPs {
		if ip.Is4() && gateway4.IsValid() {
			if err := addHostBypassRouteWithInterface(ip, gateway4, ""); err == nil {
				addedBypass = append(addedBypass, bypassRouteEntry{ip: ip})
			}
		} else if ip.Is6() && gateway6.IsValid() {
			if err := addHostBypassRouteWithInterface(ip, gateway6, gw6IfRef); err == nil {
				addedBypass = append(addedBypass, bypassRouteEntry{ip: ip, ifRef: gw6IfRef})
			}
		}
	}
	cleanupRoutes := func() {
		for _, entry := range addedBypass {
			_ = removeHostBypassRouteWithInterface(entry.ip, entry.ifRef)
		}
	}

	if meta.SplitTunnelEnabled && len(meta.SplitTunnelApps) > 0 {
		emitter.log("warning", fmt.Sprintf("split tunneling per-app filtering is not yet enforced in Desktop TUN mode (configured: %s, %d apps; use domain/IP routing profiles)", meta.SplitTunnelMode, len(meta.SplitTunnelApps)))
	}

	desktopStartInstanceMu.Lock()
	inst, err := core.StartInstance("json", []byte(configJSON))
	commonlog.RegisterHandler(&desktopXrayLogHandler{emitter: emitter})
	desktopStartInstanceMu.Unlock()
	if err != nil {
		cleanupRoutes()
		cancel()
		return nil, fmt.Errorf("start xray instance: %w", err)
	}

	tunPrefixV4 := netip.MustParsePrefix(desktopTunAddrV4)
	allDNS := resolveDesktopTunDNS(meta.DnsPreset)
	dnsAddrs := make([]netip.Addr, 0, len(allDNS))
	for _, d := range allDNS {
		if d.Is4() || enableIPv6 {
			dnsAddrs = append(dnsAddrs, d)
		}
	}
	// StrictRoute remains false until nativeTun.Start() is wired with a valid InterfaceMonitor.
	tunOpts := tun.Options{
		Name:                     desktopTunInterfaceName(),
		Inet4Address:             []netip.Prefix{tunPrefixV4},
		MTU:                      desktopTunMTU,
		AutoRoute:                true,
		StrictRoute:              false,
		DNSAddress:               dnsAddrs,
		Inet4RouteExcludeAddress: buildExcludePrefixes(bypassIPs),
		Logger:                   singlogger.NOP(),
	}
	if enableIPv6 {
		tunOpts.Inet6Address = []netip.Prefix{netip.MustParsePrefix(desktopTunAddrV6)}
		tunOpts.Inet6RouteExcludeAddress = buildExcludePrefixesV6(bypassIPs)
	}

	nativeTun, err := tun.New(tunOpts)
	if err != nil {
		_ = inst.Close()
		cleanupRoutes()
		cancel()
		return nil, fmt.Errorf("open desktop TUN (%s): %w (check administrator/root privileges and wintun.dll)", tunOpts.Name, err)
	}

	sess := &desktopTunSession{
		instance:     inst,
		nativeTun:    nativeTun,
		cancel:       cancel,
		bypassRoutes: addedBypass,
		resolvedIPs:  bypassIPs,
		gateway:      gateway4,
		emitter:      emitter,
	}

	stack, err := tun.NewStack("gvisor", tun.StackOptions{
		Context:    ctx,
		Tun:        nativeTun,
		TunOptions: tunOpts,
		Handler:    &desktopTunHandler{sess: sess},
		Logger:     singlogger.NOP(),
	})
	if err != nil {
		_ = nativeTun.Close()
		_ = inst.Close()
		cleanupRoutes()
		cancel()
		return nil, fmt.Errorf("create gvisor stack: %w", err)
	}

	if err := stack.Start(); err != nil {
		_ = stack.Close()
		_ = nativeTun.Close()
		_ = inst.Close()
		cleanupRoutes()
		cancel()
		return nil, fmt.Errorf("start gvisor stack: %w", err)
	}

	sess.stack = stack
	emitter.log("info", fmt.Sprintf("TUN active on %s (bypass routes: %d)", tunOpts.Name, len(addedBypass)))
	return sess, nil
}

func (s *desktopTunSession) getInstance() *core.Instance {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.stopped {
		return nil
	}
	return s.instance
}

func (s *desktopTunSession) Stats() (uint64, uint64) {
	return s.rxBytes.Load(), s.txBytes.Load()
}

func (s *desktopTunSession) BypassIPs() []netip.Addr {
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

func (s *desktopTunSession) Stop() error {
	s.mu.Lock()
	if s.stopped {
		s.mu.Unlock()
		return nil
	}
	s.stopped = true
	cancel := s.cancel
	stack := s.stack
	native := s.nativeTun
	inst := s.instance
	bypass := s.bypassRoutes
	s.stack = nil
	s.nativeTun = nil
	s.instance = nil
	s.bypassRoutes = nil
	s.mu.Unlock()

	if cancel != nil {
		cancel()
	}
	var errs []error
	if stack != nil {
		if err := stack.Close(); err != nil {
			errs = append(errs, err)
		}
	}
	if native != nil {
		if err := native.Close(); err != nil {
			errs = append(errs, err)
		}
	}
	if inst != nil {
		if err := inst.Close(); err != nil {
			errs = append(errs, err)
		}
	}
	for _, entry := range bypass {
		_ = removeHostBypassRouteWithInterface(entry.ip, entry.ifRef)
	}
	return errors.Join(errs...)
}

type desktopXrayLogHandler struct {
	emitter *jsonEmitter
}

func (h *desktopXrayLogHandler) Handle(msg commonlog.Message) {
	if msg == nil {
		return
	}
	text := strings.TrimSpace(msg.String())
	if text == "" {
		return
	}
	lower := strings.ToLower(text)
	if strings.Contains(lower, "[debug]") {
		return
	}
	level := "info"
	switch {
	case strings.Contains(lower, "[error]"):
		level = "error"
	case strings.Contains(lower, "[warning]"):
		level = "warning"
	}
	h.emitter.log(level, text)
}

type desktopTunHandler struct {
	sess *desktopTunSession
}

func (h *desktopTunHandler) JudgeFlow(network uint8, source, destination netip.AddrPort, firstPacket []byte) tun.FlowVerdict {
	if network == 17 && destination.Port() == 53 {
		return tun.FlowVerdict{Action: tun.ActionAccept, UDPTimeout: 10 * time.Second}
	}
	return tun.FlowVerdict{Action: tun.ActionAccept}
}

func (h *desktopTunHandler) NewDNSPacket(payload []byte, source, destination M.Socksaddr, writer N.PacketWriter) {
}

func toXrayDest(addr M.Socksaddr, network xnet.Network) xnet.Destination {
	dest := xnet.Destination{Network: network, Port: xnet.Port(addr.Port)}
	if addr.IsFqdn() {
		dest.Address = xnet.DomainAddress(addr.Fqdn)
	} else {
		dest.Address = xnet.ParseAddress(addr.AddrString())
	}
	return dest
}

func (h *desktopTunHandler) NewConnectionEx(ctx context.Context, conn net.Conn, source, destination M.Socksaddr, onClose N.CloseHandlerFunc) {
	var finalErr error
	defer func() {
		_ = conn.Close()
		if onClose != nil {
			onClose(finalErr)
		}
	}()

	inst := h.sess.getInstance()
	if inst == nil {
		finalErr = errors.New("xray not running")
		return
	}
	srcDest := toXrayDest(source, xnet.Network_TCP)
	dstDest := toXrayDest(destination, xnet.Network_TCP)
	dCtx := session.ContextWithInbound(ctx, &session.Inbound{Tag: "tun-in", Source: srcDest, Local: dstDest})
	dCtx = session.ContextWithContent(dCtx, &session.Content{
		SniffingRequest: session.SniffingRequest{
			Enabled:                        true,
			OverrideDestinationForProtocol: []string{"http", "tls", "quic", "fakedns"},
		},
	})
	outConn, err := core.Dial(dCtx, inst, dstDest)
	if err != nil {
		finalErr = err
		return
	}
	defer outConn.Close()

	wrapped := &desktopCountingConn{Conn: conn, rx: &h.sess.rxBytes, tx: &h.sess.txBytes}
	finalErr = singbufio.CopyConn(dCtx, wrapped, outConn)
}

func (h *desktopTunHandler) NewPacketConnectionEx(ctx context.Context, conn N.PacketConn, source, destination M.Socksaddr, onClose N.CloseHandlerFunc) {
	var finalErr error
	defer func() {
		_ = conn.Close()
		if onClose != nil {
			onClose(finalErr)
		}
	}()

	inst := h.sess.getInstance()
	if inst == nil {
		finalErr = errors.New("xray not running")
		return
	}
	srcDest := toXrayDest(source, xnet.Network_UDP)
	dstDest := toXrayDest(destination, xnet.Network_UDP)
	dCtx := session.ContextWithInbound(ctx, &session.Inbound{Tag: "tun-in", Source: srcDest, Local: dstDest})
	dCtx = session.ContextWithContent(dCtx, &session.Content{
		SniffingRequest: session.SniffingRequest{
			Enabled:                        true,
			OverrideDestinationForProtocol: []string{"http", "tls", "quic", "fakedns"},
		},
	})
	xrayPkt, err := core.DialUDP(dCtx, inst)
	if err != nil {
		finalErr = err
		return
	}
	defer xrayPkt.Close()

	wrapped := &desktopCountingPktConn{PacketConn: conn, rx: &h.sess.rxBytes, tx: &h.sess.txBytes}
	finalErr = singbufio.CopyPacketConn(dCtx, wrapped, singbufio.NewPacketConn(xrayPkt))
}

type desktopCountingConn struct {
	net.Conn
	rx *atomic.Uint64
	tx *atomic.Uint64
}

func (c *desktopCountingConn) Read(p []byte) (int, error) {
	n, err := c.Conn.Read(p)
	if n > 0 {
		c.tx.Add(uint64(n))
	}
	return n, err
}

func (c *desktopCountingConn) Write(p []byte) (int, error) {
	n, err := c.Conn.Write(p)
	if n > 0 {
		c.rx.Add(uint64(n))
	}
	return n, err
}

type desktopCountingPktConn struct {
	N.PacketConn
	rx *atomic.Uint64
	tx *atomic.Uint64
}

func (c *desktopCountingPktConn) ReadPacket(buffer *singbuf.Buffer) (M.Socksaddr, error) {
	dest, err := c.PacketConn.ReadPacket(buffer)
	if err == nil && buffer != nil && buffer.Len() > 0 {
		c.tx.Add(uint64(buffer.Len()))
	}
	return dest, err
}

func (c *desktopCountingPktConn) WritePacket(buffer *singbuf.Buffer, destination M.Socksaddr) error {
	var n uint64
	if buffer != nil {
		n = uint64(buffer.Len())
	}
	err := c.PacketConn.WritePacket(buffer, destination)
	if err == nil && n > 0 {
		c.rx.Add(n)
	}
	return err
}
