package velatun

import (
	"errors"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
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

func TestNewAndIdempotentStop(t *testing.T) {
	e := NewVelaEngine()
	if e == nil {
		t.Fatal("NewVelaEngine returned nil")
	}
	if e.throttler == nil {
		t.Fatal("throttler not initialized")
	}

	if err := e.Stop(); err != nil {
		t.Fatalf("Stop before Start: %v", err)
	}
	if err := e.Stop(); err != nil {
		t.Fatalf("second Stop: %v", err)
	}
	if err := e.Stop(); err != nil {
		t.Fatalf("third Stop: %v", err)
	}

	version := e.GetVersion()
	if !strings.Contains(version, "VelaTUN") {
		t.Fatalf("version missing VelaTUN: %q", version)
	}
	if !strings.Contains(version, "Xray-core") {
		t.Fatalf("version missing Xray-core: %q", version)
	}

	if err := e.Start("", -1, 1500, "10.0.0.2/30", "gvisor", nil); err == nil {
		t.Fatal("expected error for empty config")
	}
	if err := e.Start("{}", -1, 1500, "10.0.0.2/30", "gvisor", nil); err == nil {
		t.Fatal("expected error for invalid tun fd")
	}
	if err := e.Start("{}", 0, 1500, "10.0.0.2/30", "gvisor", nil); err == nil {
		t.Fatal("expected error for invalid config json")
	}

	if err := e.Stop(); err != nil {
		t.Fatalf("Stop after failed Start: %v", err)
	}
	if e.GetUplinkBytes() != 0 || e.GetDownlinkBytes() != 0 {
		t.Fatalf("counters should be zero: up=%d down=%d", e.GetUplinkBytes(), e.GetDownlinkBytes())
	}
}

type mockPacketConn struct{}

func (mockPacketConn) Read([]byte) (int, error)         { return 0, io.EOF }
func (mockPacketConn) Write(b []byte) (int, error)      { return len(b), nil }
func (mockPacketConn) Close() error                     { return nil }
func (mockPacketConn) LocalAddr() net.Addr              { return &net.UDPAddr{} }
func (mockPacketConn) RemoteAddr() net.Addr             { return &net.UDPAddr{} }
func (mockPacketConn) SetDeadline(time.Time) error      { return nil }
func (mockPacketConn) SetReadDeadline(time.Time) error  { return nil }
func (mockPacketConn) SetWriteDeadline(time.Time) error { return nil }
func (mockPacketConn) ReadPacketBuffer(*singbuf.Buffer) (*singbuf.Buffer, M.Socksaddr, error) {
	return nil, M.Socksaddr{}, io.EOF
}
func (mockPacketConn) ReadPacket(buffer *singbuf.Buffer) (M.Socksaddr, error) {
	_, _ = buffer.Write([]byte("payload"))
	return M.Socksaddr{}, nil
}
func (mockPacketConn) WritePacket(*singbuf.Buffer, M.Socksaddr) error { return nil }

func TestTrafficCountersAndThrottler(t *testing.T) {
	var up, down atomic.Uint64

	c1, c2 := net.Pipe()
	cc := &countingConn{Conn: c1, up: &up, down: &down}
	go func() {
		_, _ = c2.Write([]byte("hello"))
		_ = c2.Close()
	}()
	buf := make([]byte, 32)
	n, err := cc.Read(buf)
	_ = cc.Close()
	if err != nil {
		t.Fatalf("Read: %v", err)
	}
	if n != 5 || up.Load() != 5 {
		t.Fatalf("uplink = %d (read %d), want 5", up.Load(), n)
	}

	r2, w2 := net.Pipe()
	cc2 := &countingConn{Conn: w2, up: &up, down: &down}
	go func() {
		_, _ = io.ReadAll(r2)
	}()
	if _, err := cc2.Write([]byte("12345678")); err != nil {
		t.Fatalf("Write: %v", err)
	}
	_ = cc2.Close()
	_ = r2.Close()
	if down.Load() != 8 {
		t.Fatalf("downlink = %d, want 8", down.Load())
	}

	var pUp, pDown atomic.Uint64
	pc := &countingPacketConn{PacketConn: mockPacketConn{}, up: &pUp, down: &pDown}
	b := singbuf.New()
	if _, err := pc.ReadPacket(b); err != nil {
		t.Fatalf("ReadPacket: %v", err)
	}
	if pUp.Load() != 7 {
		t.Fatalf("packet uplink = %d, want 7", pUp.Load())
	}

	wb := singbuf.New()
	_, _ = wb.Write([]byte("response-pkt"))
	if err := pc.WritePacket(wb, M.Socksaddr{}); err != nil {
		t.Fatalf("WritePacket: %v", err)
	}
	if pDown.Load() != 12 {
		t.Fatalf("packet downlink = %d, want 12", pDown.Load())
	}

	th := newEventThrottler()
	allowed := 0
	for i := 0; i < 40; i++ {
		if th.allow("tcp|1.1.1.1:" + string(rune('a'+i))) {
			allowed++
		}
	}
	if allowed != 24 {
		t.Fatalf("allowed = %d, want 24", allowed)
	}

	th2 := newEventThrottler()
	if !th2.allow("udp|8.8.8.8") {
		t.Fatal("first event should be allowed")
	}
	if th2.allow("udp|8.8.8.8") {
		t.Fatal("second identical event should be throttled by cooldown")
	}
}

func TestValidateTunInConfig(t *testing.T) {
	cfg := `{
		"inbounds": [
			{ "tag": "socks-in", "listen": "127.0.0.1", "port": 10808, "protocol": "socks" }
		],
		"outbounds": [
			{ "protocol": "freedom", "tag": "proxy", "settings": {} },
			{ "protocol": "dns", "tag": "dns-out", "settings": {} }
		],
		"routing": {
			"domainStrategy": "AsIs",
			"rules": [
				{ "type": "field", "inboundTag": ["socks-in", "tun-in"], "port": 53, "outboundTag": "dns-out" },
				{ "type": "field", "port": "0-65535", "outboundTag": "proxy" }
			]
		}
	}`

	if _, err := core.LoadConfig("json", strings.NewReader(cfg)); err != nil {
		t.Fatalf("LoadConfig failed: %v", err)
	}
}

func TestParseTunPrefixAndStackMode(t *testing.T) {
	cases := []struct {
		in   string
		want string
		ok   bool
	}{
		{"", "10.0.0.1/30", true},
		{"10.0.0.2", "10.0.0.2/30", true},
		{"10.0.0.2/30", "10.0.0.2/30", true},
		{"10.0.0.2/24", "10.0.0.2/24", true},
		{"not-an-ip", "", false},
		{"10.0.0.2/33", "", false},
	}
	for _, c := range cases {
		p, err := parseTunPrefix(c.in)
		if c.ok {
			if err != nil {
				t.Fatalf("parseTunPrefix(%q) error: %v", c.in, err)
			}
			if p.String() != c.want {
				t.Fatalf("parseTunPrefix(%q) = %s, want %s", c.in, p.String(), c.want)
			}
		} else if err == nil {
			t.Fatalf("parseTunPrefix(%q) expected error", c.in)
		}
	}

	modes := []struct {
		in   string
		want string
		ok   bool
	}{
		{"", "gvisor", true},
		{"gVisor", "gvisor", true},
		{"mixed", "mixed", true},
		{"system", "system", true},
		{"invalid", "", false},
	}
	for _, m := range modes {
		got, err := normalizeStackMode(m.in)
		if m.ok {
			if err != nil {
				t.Fatalf("normalizeStackMode(%q) error: %v", m.in, err)
			}
			if got != m.want {
				t.Fatalf("normalizeStackMode(%q) = %q, want %q", m.in, got, m.want)
			}
		} else if err == nil {
			t.Fatalf("normalizeStackMode(%q) expected error", m.in)
		}
	}
}

func TestParseTunPrefixesMultiStack(t *testing.T) {
	v4, v6, err := parseTunPrefixes("10.0.0.2/30, fdfe:dcba:9876::1/126")
	if err != nil {
		t.Fatalf("dual stack parse failed: %v", err)
	}
	if len(v4) != 1 || v4[0].String() != "10.0.0.2/30" {
		t.Fatalf("unexpected v4: %v", v4)
	}
	if len(v6) != 1 || v6[0].String() != "fdfe:dcba:9876::1/126" {
		t.Fatalf("unexpected v6: %v", v6)
	}

	v4, v6, err = parseTunPrefixes("fdfe:dcba:9876::1")
	if err != nil {
		t.Fatalf("v6 default mask failed: %v", err)
	}
	if len(v4) != 0 || len(v6) != 1 || v6[0].String() != "fdfe:dcba:9876::1/126" {
		t.Fatalf("unexpected v6 default: v4=%v v6=%v", v4, v6)
	}

	v4, v6, err = parseTunPrefixes("")
	if err != nil {
		t.Fatalf("empty fallback failed: %v", err)
	}
	if len(v4) != 1 || v4[0].String() != "10.0.0.1/30" || len(v6) != 0 {
		t.Fatalf("unexpected empty fallback: v4=%v v6=%v", v4, v6)
	}

	if !isNextAddrBroadcast(netip.MustParsePrefix("10.0.0.2/30")) {
		t.Fatal("10.0.0.2/30 next addr (10.0.0.3) must be detected as broadcast")
	}
	if isNextAddrBroadcast(netip.MustParsePrefix("10.0.0.1/30")) {
		t.Fatal("10.0.0.1/30 next addr (10.0.0.2) must NOT be broadcast")
	}
	if isNextAddrBroadcast(netip.MustParsePrefix("172.19.0.1/30")) {
		t.Fatal("172.19.0.1/30 next addr (172.19.0.2) must NOT be broadcast")
	}

	eff, warn := resolveEffectiveStackMode("mixed", "android", []netip.Prefix{netip.MustParsePrefix("10.0.0.1/30")})
	if eff != "gvisor" || warn == "" {
		t.Fatalf("expected android mixed -> gvisor with warning, got eff=%q warn=%q", eff, warn)
	}
	eff, warn = resolveEffectiveStackMode("system", "android", []netip.Prefix{netip.MustParsePrefix("10.0.0.1/30")})
	if eff != "gvisor" || warn == "" {
		t.Fatalf("expected android system -> gvisor with warning, got eff=%q warn=%q", eff, warn)
	}
	eff, warn = resolveEffectiveStackMode("mixed", "linux", []netip.Prefix{netip.MustParsePrefix("10.0.0.1/30")})
	if eff != "mixed" || warn != "" {
		t.Fatalf("expected linux mixed with 10.0.0.1/30 to stay mixed, got eff=%q warn=%q", eff, warn)
	}
	eff, warn = resolveEffectiveStackMode("mixed", "linux", []netip.Prefix{netip.MustParsePrefix("10.0.0.2/30")})
	if eff != "gvisor" || warn == "" {
		t.Fatalf("expected linux mixed with broadcast next addr -> gvisor, got eff=%q warn=%q", eff, warn)
	}

	for _, bad := range []string{"not-an-ip", "10.0.0.2/33", "not-an-ip,also-bad"} {
		if _, _, err := parseTunPrefixes(bad); err == nil {
			t.Fatalf("expected error for %q", bad)
		}
	}
}

type stubCallback struct{}

func (stubCallback) Protect(fd int32) bool                                   { return true }
func (stubCallback) OnLog(level string, message string)                      {}
func (stubCallback) OnConnectionEvent(network, target, outbound string)      {}

func TestActiveEngineIsolationOnDelayAndFailedStart(t *testing.T) {
	t.Cleanup(func() { activeEngine.Store(nil) })

	a := NewVelaEngine()
	a.SetCallback(stubCallback{})
	a.mu.Lock()
	a.running = true
	a.mu.Unlock()
	activeEngine.Store(a)

	b := NewVelaEngine()
	b.InitEnvForDelay("", 45)

	if got := activeEngine.Load(); got != a {
		t.Fatalf("InitEnvForDelay must not replace active engine: got %p want %p", got, a)
	}
	if activeCallback() == nil {
		t.Fatal("activeCallback must still resolve engine A's callback")
	}

	b.InitRuntime("", 45)
	if got := activeEngine.Load(); got != a {
		t.Fatalf("InitRuntime must not replace a running active engine: got %p want %p", got, a)
	}

	activeEngine.Store(nil)

	if err := b.Start("{}", 0, 1500, "10.0.0.2/30", "gvisor", nil); err == nil {
		t.Fatal("expected error for invalid config json")
	}
	if got := activeEngine.Load(); got != nil {
		t.Fatalf("failed Start must not leave activeEngine set: got %p", got)
	}

	if err := b.Start("{\"inbounds\":[]}", -1, 1500, "10.0.0.2/30", "gvisor", nil); err == nil {
		t.Fatal("expected error for invalid tun fd")
	}
	if got := activeEngine.Load(); got != nil {
		t.Fatalf("failed Start must not leave activeEngine set: got %p", got)
	}

	_ = b.MeasureDelay("{}", "", 100)
	if got := activeEngine.Load(); got != nil {
		t.Fatalf("MeasureDelay must not touch activeEngine: got %p", got)
	}
}

func TestBlockIpv6JudgeFlowAndResetNetwork(t *testing.T) {
	e := NewVelaEngine()
	// ResetNetwork must be safe when stopped or nil.
	e.ResetNetwork()
	var nilEngine *VelaEngine
	nilEngine.ResetNetwork()
	nilEngine.SetBlockIpv6(true)

	h := &tunHandler{engine: e}
	src4 := netip.MustParseAddrPort("10.0.0.2:12345")
	dst4 := netip.MustParseAddrPort("1.1.1.1:443")
	src6 := netip.MustParseAddrPort("[fdfe:dcba:9876::1]:12345")
	dst6 := netip.MustParseAddrPort("[2606:4700:4700::1111]:443")

	if v := h.JudgeFlow(6, src6, dst6, nil); v.Action != tun.ActionAccept {
		t.Fatalf("expected ActionAccept for IPv6 when blockIpv6=false, got %v", v.Action)
	}

	e.SetBlockIpv6(true)
	if v := h.JudgeFlow(6, src6, dst6, nil); v.Action != tun.ActionReject {
		t.Fatalf("expected ActionReject for IPv6 when blockIpv6=true, got %v", v.Action)
	}
	if v := h.JudgeFlow(6, src4, dst4, nil); v.Action != tun.ActionAccept {
		t.Fatalf("expected ActionAccept for IPv4 when blockIpv6=true, got %v", v.Action)
	}
	dns4 := netip.MustParseAddrPort("1.1.1.1:53")
	if v := h.JudgeFlow(17, src4, dns4, nil); v.Action != tun.ActionAccept || v.UDPTimeout != 10*time.Second {
		t.Fatalf("expected ActionAccept + 10s UDPTimeout for UDP:53, got %+v", v)
	}
}

func TestValidateGeneratedRealityConfigWithDnsInternalAndSockopt(t *testing.T) {
	cfg := `{
		"log": { "loglevel": "info" },
		"dns": {
			"tag": "dns-internal",
			"servers": ["https://1.1.1.1/dns-query", "tcp://8.8.8.8"],
			"queryStrategy": "UseIPv4"
		},
		"inbounds": [
			{ "tag": "socks-in", "listen": "127.0.0.1", "port": 10808, "protocol": "socks", "settings": { "auth": "noauth", "udp": true }, "sniffing": { "enabled": true, "destOverride": ["http", "tls", "quic", "fakedns"] } }
		],
		"outbounds": [
			{
				"protocol": "vless",
				"tag": "proxy",
				"settings": { "vnext": [{ "address": "1.2.3.4", "port": 443, "users": [{ "id": "11111111-1111-1111-1111-111111111111", "encryption": "none" }] }] },
				"streamSettings": {
					"network": "raw",
					"security": "reality",
					"realitySettings": { "serverName": "example.com", "fingerprint": "chrome", "publicKey": "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", "shortId": "01", "spiderX": "/" },
					"sockopt": { "tcpNoDelay": true, "tcpKeepAliveInterval": 15 }
				}
			},
			{ "protocol": "dns", "tag": "dns-out" },
			{ "protocol": "freedom", "tag": "direct" },
			{ "protocol": "blackhole", "tag": "block" }
		],
		"routing": {
			"domainStrategy": "IPIfNonMatch",
			"rules": [
				{ "type": "field", "inboundTag": ["socks-in", "tun-in"], "port": 53, "outboundTag": "dns-out" },
				{ "type": "field", "inboundTag": ["dns-internal"], "outboundTag": "proxy" },
				{ "type": "field", "network": "udp", "port": 443, "outboundTag": "block" },
				{ "type": "field", "ip": ["10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "127.0.0.0/8", "169.254.0.0/16", "fc00::/7", "fe80::/10"], "outboundTag": "direct" },
				{ "type": "field", "ip": ["::/0"], "outboundTag": "block" },
				{ "type": "field", "port": "0-65535", "outboundTag": "proxy" }
			]
		}
	}`
	if _, err := core.LoadConfig("json", strings.NewReader(cfg)); err != nil {
		t.Fatalf("LoadConfig failed for generated Reality config: %v", err)
	}
}

type mockRawConn struct {
	controlErr error
	fd         uintptr
}

func (m mockRawConn) Control(f func(fd uintptr)) error {
	if m.controlErr != nil {
		return m.controlErr
	}
	f(m.fd)
	return nil
}

func (m mockRawConn) Read(f func(fd uintptr) (done bool)) error  { return nil }
func (m mockRawConn) Write(f func(fd uintptr) (done bool)) error { return nil }

type protectControlCallback struct {
	protectResult bool
	logs          []string
	mu            sync.Mutex
}

func (c *protectControlCallback) Protect(fd int32) bool { return c.protectResult }
func (c *protectControlCallback) OnLog(level, msg string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.logs = append(c.logs, level+":"+msg)
}
func (c *protectControlCallback) OnConnectionEvent(network, target, outbound string) {}

func TestListenerControllerProtectFailClosed(t *testing.T) {
	t.Cleanup(func() { activeEngine.Store(nil) })

	e := NewVelaEngine()
	cb := &protectControlCallback{protectResult: false}
	e.SetCallback(cb)
	activeEngine.Store(e)

	if err := protectSocketController("listener", "tcp", "0.0.0.0:10808", mockRawConn{fd: 42}); err == nil {
		t.Fatal("expected error when Protect returns false for listener")
	}

	controlErr := errors.New("bad fd")
	if err := protectSocketController("listener", "tcp", "0.0.0.0:10808", mockRawConn{controlErr: controlErr}); !errors.Is(err, controlErr) {
		t.Fatalf("expected control error %v, got %v", controlErr, err)
	}

	cb.protectResult = true
	if err := protectSocketController("listener", "tcp", "0.0.0.0:10808", mockRawConn{fd: 42}); err != nil {
		t.Fatalf("expected nil when Protect returns true, got %v", err)
	}
}

type mockTunStack struct {
	closed      atomic.Bool
	resetOnDead atomic.Bool
	closeErr    error
}

func (m *mockTunStack) Start() error { return nil }
func (m *mockTunStack) Close() error {
	m.closed.Store(true)
	return m.closeErr
}
func (m *mockTunStack) ResetNetwork() {
	if m.closed.Load() {
		m.resetOnDead.Store(true)
	}
}

type mockCloseOnlyTun struct {
	tun.Tun
	closeErr error
}

func (m *mockCloseOnlyTun) Close() error { return m.closeErr }

type recordingConnCallback struct {
	mu     sync.Mutex
	events []string
	logs   []string
}

func (c *recordingConnCallback) Protect(fd int32) bool { return true }
func (c *recordingConnCallback) OnLog(level, message string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.logs = append(c.logs, level+":"+message)
}
func (c *recordingConnCallback) OnConnectionEvent(network, target, outbound string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.events = append(c.events, network+"|"+target+"|"+outbound)
}

func TestStopLockedErrorsAbortStart(t *testing.T) {
	t.Cleanup(func() { activeEngine.Store(nil) })

	stackErr := errors.New("stack close boom")
	nativeErr := errors.New("native fd close boom")
	e := NewVelaEngine()
	cb := &recordingConnCallback{}
	e.SetCallback(cb)

	e.mu.Lock()
	e.tunStack = &mockTunStack{closeErr: stackErr}
	e.nativeTun = &mockCloseOnlyTun{closeErr: nativeErr}
	e.running = true
	e.mu.Unlock()

	err := e.Start(`{"inbounds":[],"outbounds":[]}`, 10, 1400, "10.0.0.1/30", "gvisor", cb)
	if err == nil {
		t.Fatal("expected Start to fail when teardown returns close errors")
	}
	if !errors.Is(err, stackErr) || !errors.Is(err, nativeErr) {
		t.Fatalf("expected joined close errors from Start, got: %v", err)
	}
	if got := activeEngine.Load(); got != nil {
		t.Fatalf("failed Start must clear activeEngine, got %p", got)
	}

	cb.mu.Lock()
	defer cb.mu.Unlock()
	if len(cb.logs) < 2 {
		t.Fatalf("expected close error logs to be emitted, got: %v", cb.logs)
	}
}

func TestResolveConnEventAndAccessMessageCallback(t *testing.T) {
	t.Cleanup(func() { activeEngine.Store(nil) })

	e := NewVelaEngine()
	cb := &recordingConnCallback{}
	e.SetCallback(cb)
	activeEngine.Store(e)
	h := &xrayLogHandler{}

	// 1. Sniffed domain in ob.Target + real outbound tag "proxy".
	ob1 := &session.Outbound{
		Tag:            "proxy",
		OriginalTarget: xnet.TCPDestination(xnet.ParseAddress("1.1.1.1"), 443),
		Target:         xnet.TCPDestination(xnet.DomainAddress("example.com"), 443),
	}
	am1 := &commonlog.AccessMessage{Detour: "tun-in -> proxy"}
	pendingRoutes.Store(am1, &pendingRoute{
		engine:         e,
		network:        "tcp",
		fallbackTarget: "1.1.1.1:443",
		outbound:       ob1,
	})
	h.Handle(am1)
	// Duplicate Handle must not fire twice.
	h.Handle(am1)

	// 2. RouteOnly sniffed domain in ob.RouteTarget + "direct".
	ob2 := &session.Outbound{
		Tag:         "direct",
		Target:      xnet.TCPDestination(xnet.ParseAddress("77.88.8.8"), 443),
		RouteTarget: xnet.TCPDestination(xnet.DomainAddress("ya.ru"), 443),
	}
	am2 := &commonlog.AccessMessage{Detour: "tun-in -> direct"}
	pendingRoutes.Store(am2, &pendingRoute{
		engine:         e,
		network:        "tcp",
		fallbackTarget: "77.88.8.8:443",
		outbound:       ob2,
	})
	h.Handle(am2)

	// 3. Fallback to detour when ob.Tag is empty.
	ob3 := &session.Outbound{
		Target: xnet.UDPDestination(xnet.DomainAddress("ads.example.net"), 443),
	}
	am3 := &commonlog.AccessMessage{Detour: "tun-in -> block"}
	pendingRoutes.Store(am3, &pendingRoute{
		engine:         e,
		network:        "udp",
		fallbackTarget: "2.2.2.2:443",
		outbound:       ob3,
	})
	h.Handle(am3)

	// 4. Unknown route must NEVER be masked as "tun-in".
	target4, out4 := resolveConnEvent(&session.Outbound{}, "8.8.8.8:53", "tun-in")
	if target4 != "8.8.8.8:53" || out4 != "UNKNOWN" {
		t.Fatalf("expected (8.8.8.8:53, UNKNOWN), got (%q, %q)", target4, out4)
	}

	cb.mu.Lock()
	defer cb.mu.Unlock()
	want := []string{
		"tcp|example.com:443|proxy",
		"tcp|ya.ru:443|direct",
		"udp|ads.example.net:443|block",
	}
	if len(cb.events) != len(want) {
		t.Fatalf("events count = %d (%v), want %d (%v)", len(cb.events), cb.events, len(want), want)
	}
	for i := range want {
		if cb.events[i] != want[i] {
			t.Fatalf("event[%d] = %q, want %q", i, cb.events[i], want[i])
		}
	}
}

func TestClampGoMemoryLimitMB(t *testing.T) {
	if got := clampGoMemoryLimitMB(0); got != 96 {
		t.Fatalf("0 -> %d, want 96", got)
	}
	if got := clampGoMemoryLimitMB(64); got != 96 {
		t.Fatalf("64 -> %d, want 96", got)
	}
	if got := clampGoMemoryLimitMB(160); got != 160 {
		t.Fatalf("160 -> %d, want 160", got)
	}
	if got := clampGoMemoryLimitMB(512); got != 256 {
		t.Fatalf("512 -> %d, want 256", got)
	}
}

func TestResetNetworkConcurrentWithStartStop(t *testing.T) {
	e := NewVelaEngine()
	stack := &mockTunStack{}

	e.lifecycleMu.Lock()
	e.mu.Lock()
	e.tunStack = stack
	e.running = true
	e.mu.Unlock()
	e.lifecycleMu.Unlock()

	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for j := 0; j < 50; j++ {
				e.ResetNetwork()
			}
		}()
	}

	wg.Add(1)
	go func() {
		defer wg.Done()
		for j := 0; j < 20; j++ {
			_ = e.Stop()
			_ = e.Start("{}", -1, 1500, "10.0.0.1/30", "gvisor", nil)
			nextStack := &mockTunStack{}
			e.lifecycleMu.Lock()
			e.mu.Lock()
			if e.tunStack == nil {
				e.tunStack = nextStack
				e.running = true
			}
			e.mu.Unlock()
			e.lifecycleMu.Unlock()
		}
	}()

	wg.Wait()
	_ = e.Stop()

	if stack.resetOnDead.Load() {
		t.Fatal("ResetNetwork called on already-closed stack")
	}
}

func TestParseTunPrefixesRejectsPartialInvalid(t *testing.T) {
	for _, input := range []string{
		"10.0.0.1/30,invalid-ipv6",
		"bad-v4,fdfe:dcba:9876::1/126",
	} {
		if _, _, err := parseTunPrefixes(input); err == nil {
			t.Fatalf("expected error for partial invalid %q", input)
		}
	}
}

func TestXrayLogHandlerFiltersDebug(t *testing.T) {
	t.Cleanup(func() { activeEngine.Store(nil) })

	e := NewVelaEngine()
	cb := &protectControlCallback{protectResult: true}
	e.SetCallback(cb)
	activeEngine.Store(e)

	h := &xrayLogHandler{}
	h.Handle(&commonlog.GeneralMessage{Severity: commonlog.Severity_Debug, Content: "verbose debug msg"})
	h.Handle(&commonlog.GeneralMessage{Severity: commonlog.Severity_Info, Content: "accepted tcp:example.com:443"})
	h.Handle(&commonlog.GeneralMessage{Severity: commonlog.Severity_Warning, Content: "tls warning"})

	cb.mu.Lock()
	defer cb.mu.Unlock()
	if len(cb.logs) != 2 {
		t.Fatalf("expected 2 non-debug logs, got %d: %v", len(cb.logs), cb.logs)
	}
	if !strings.HasPrefix(cb.logs[0], "info:") || !strings.HasPrefix(cb.logs[1], "warning:") {
		t.Fatalf("unexpected log levels: %v", cb.logs)
	}
}

func TestStartProxyOnlyAndConcurrentMeasureDelay(t *testing.T) {
	t.Cleanup(func() { activeEngine.Store(nil) })

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))
	defer srv.Close()

	freedomCfg := `{"outbounds":[{"protocol":"freedom","tag":"direct","settings":{}}]}`

	// 1. Inactive engine: nil-safe and concurrent MeasureDelay calls succeed without blocking or claiming activeEngine.
	var nilEngine *VelaEngine
	if got := nilEngine.MeasureDelay(freedomCfg, srv.URL, 1000); got != -1 {
		t.Fatalf("nil MeasureDelay = %d, want -1", got)
	}

	probeEngine := NewVelaEngine()
	var wg sync.WaitGroup
	errs := make(chan string, 16)
	for i := 0; i < 6; i++ {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			probeEngine.InitEnvForDelay("", 128)
			d := probeEngine.MeasureDelay(freedomCfg, srv.URL, 3000)
			if d <= 0 {
				errs <- "inactive concurrent MeasureDelay returned <= 0"
			}
			if idx == 0 {
				if bad := probeEngine.MeasureDelay("not-json", srv.URL, 500); bad != -1 {
					errs <- "invalid config should return -1"
				}
			}
		}(i)
	}
	wg.Wait()
	close(errs)
	for msg := range errs {
		t.Fatal(msg)
	}
	if got := activeEngine.Load(); got != nil {
		t.Fatalf("MeasureDelay with inactive engine must leave activeEngine nil, got %p", got)
	}

	// 2. Active proxy-only engine: StartProxyOnly works without TUN fd, and concurrent MeasureDelay never disturbs it.
	active := NewVelaEngine()
	if err := active.StartProxyOnly("", nil); err == nil {
		t.Fatal("StartProxyOnly with empty config must fail")
	}
	if err := active.StartProxyOnly(freedomCfg, stubCallback{}); err != nil {
		t.Fatalf("StartProxyOnly failed: %v", err)
	}
	if activeEngine.Load() != active {
		t.Fatal("StartProxyOnly must claim activeEngine")
	}

	var activeWg sync.WaitGroup
	activeErrs := make(chan string, 12)
	for i := 0; i < 6; i++ {
		activeWg.Add(1)
		go func() {
			defer activeWg.Done()
			probeEngine.InitEnvForDelay("", 96)
			if d := probeEngine.MeasureDelay(freedomCfg, srv.URL, 3000); d <= 0 {
				activeErrs <- "active concurrent MeasureDelay returned <= 0"
			}
		}()
	}
	activeWg.Wait()
	close(activeErrs)
	for msg := range activeErrs {
		t.Fatal(msg)
	}
	if activeEngine.Load() != active || !active.isRunning() {
		t.Fatal("concurrent MeasureDelay must not stop or replace active proxy-only engine")
	}

	if err := active.Stop(); err != nil {
		t.Fatalf("Stop proxy-only failed: %v", err)
	}
	if err := active.Stop(); err != nil {
		t.Fatalf("idempotent second Stop failed: %v", err)
	}
	if activeEngine.Load() != nil {
		t.Fatal("Stop must clear activeEngine")
	}
}

func TestValidateGeneratedWireGuardConfig(t *testing.T) {
	cfg := `{
		"log": { "loglevel": "info" },
		"outbounds": [
			{
				"protocol": "wireguard",
				"tag": "proxy",
				"settings": {
					"secretKey": "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=",
					"address": ["10.0.0.2/32", "fd00::2/128"],
					"peers": [
						{
							"publicKey": "AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI=",
							"preSharedKey": "AwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwM=",
							"endpoint": "wg.example.com:51820",
							"keepAlive": 25,
							"allowedIPs": ["0.0.0.0/0", "::/0"]
						}
					],
					"mtu": 1420,
					"noKernelTun": true,
					"reserved": [1, 2, 3]
				}
			},
			{ "protocol": "freedom", "tag": "direct" }
		]
	}`
	if _, err := core.LoadConfig("json", strings.NewReader(cfg)); err != nil {
		t.Fatalf("LoadConfig failed for generated WireGuard config: %v", err)
	}
}

func TestValidateGeneratedHysteria2Config(t *testing.T) {
	cfg := `{
		"outbounds": [
			{
				"protocol": "hysteria",
				"tag": "proxy",
				"settings": {
					"version": 2,
					"address": "hy.example.com",
					"port": 443
				},
				"streamSettings": {
					"network": "hysteria",
					"security": "tls",
					"tlsSettings": {
						"serverName": "sni.example.com",
						"alpn": ["h3"],
						"pinnedPeerCertSha256": "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff"
					},
					"hysteriaSettings": {
						"version": 2,
						"auth": "secret-auth-password"
					},
					"finalmask": {
						"udp": [
							{ "type": "salamander", "settings": { "password": "obfs-pass" } }
						],
						"quicParams": {
							"congestion": "brutal",
							"brutalUp": "50 mbps",
							"brutalDown": "200 mbps",
							"udpHop": { "ports": "20000-40000" }
						}
					}
				}
			},
			{ "protocol": "freedom", "tag": "direct" }
		]
	}`
	if _, err := core.LoadConfig("json", strings.NewReader(cfg)); err != nil {
		t.Fatalf("LoadConfig failed for generated Hysteria2 config: %v", err)
	}
}

type accessEventCallback struct {
	mu    sync.Mutex
	logs  []string
	conns []string
}

func (c *accessEventCallback) Protect(fd int32) bool { return true }
func (c *accessEventCallback) OnLog(level, msg string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.logs = append(c.logs, level+":"+msg)
}
func (c *accessEventCallback) OnConnectionEvent(network, target, outbound string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.conns = append(c.conns, network+"|"+target+"|"+outbound)
}

func TestAndroidSpeedAndStabilityImprovements(t *testing.T) {
	t.Cleanup(func() { activeEngine.Store(nil) })

	// 1. Adaptive GC tuning.
	if got := resolveGoGCPercent(96); got != 50 {
		t.Fatalf("96MB GCPercent = %d, want 50", got)
	}
	if got := resolveGoGCPercent(128); got != 75 {
		t.Fatalf("128MB GCPercent = %d, want 75", got)
	}
	if got := resolveGoGCPercent(192); got != 100 {
		t.Fatalf("192MB GCPercent = %d, want 100", got)
	}

	// 2. claimActiveEngine / releaseActiveEngine never clobber a running peer engine.
	a := NewVelaEngine()
	a.mu.Lock()
	a.running = true
	a.mu.Unlock()
	if err := claimActiveEngine(a); err != nil {
		t.Fatalf("claimActiveEngine(a) failed: %v", err)
	}
	b := NewVelaEngine()
	if err := claimActiveEngine(b); err == nil {
		t.Fatal("claimActiveEngine(b) must fail while a is running")
	}
	releaseActiveEngine(b)
	if got := activeEngine.Load(); got != a {
		t.Fatalf("releaseActiveEngine(b) cleared a: got %p want %p", got, a)
	}
	releaseActiveEngine(a)
	if got := activeEngine.Load(); got != nil {
		t.Fatalf("releaseActiveEngine(a) did not clear activeEngine: got %p", got)
	}

	// 3. AccessMessage triggers OnConnectionEvent without spamming OnLog over JNI.
	cb := &accessEventCallback{}
	a.SetCallback(cb)
	activeEngine.Store(a)
	ob := &session.Outbound{
		Tag:         "proxy",
		RouteTarget: xnet.TCPDestination(xnet.DomainAddress("example.com"), 443),
	}
	am := &commonlog.AccessMessage{
		From:   xnet.TCPDestination(xnet.ParseAddress("10.0.0.2"), 50000),
		To:     xnet.TCPDestination(xnet.ParseAddress("1.1.1.1"), 443),
		Status: commonlog.AccessAccepted,
		Detour: "tun-in -> proxy",
	}
	pendingRoutes.Store(am, &pendingRoute{
		engine:         a,
		network:        "tcp",
		fallbackTarget: "1.1.1.1:443",
		outbound:       ob,
	})
	(&xrayLogHandler{}).Handle(am)
	cb.mu.Lock()
	logCount := len(cb.logs)
	connCount := len(cb.conns)
	cb.mu.Unlock()
	if logCount != 0 {
		t.Fatalf("AccessMessage must not spam OnLog, got %d logs", logCount)
	}
	if connCount != 1 {
		t.Fatalf("AccessMessage must emit 1 connection event, got %d", connCount)
	}

	// 4. singbufio.NewCounterConn unwraps via N.UnwrapCountReader for zero-copy ReadWaiter.
	c1, c2 := net.Pipe()
	defer c1.Close()
	defer c2.Close()
	var up, down atomic.Uint64
	cc := singbufio.NewCounterConn(
		c1,
		[]N.CountFunc{func(n int64) { up.Add(uint64(n)) }},
		[]N.CountFunc{func(n int64) { down.Add(uint64(n)) }},
	)
	unwrapped, counters := N.UnwrapCountReader(cc, nil)
	if unwrapped == cc || len(counters) != 1 {
		t.Fatalf("CounterConn did not unwrap: same=%v counters=%d", unwrapped == cc, len(counters))
	}
	counters[0](42)
	if up.Load() != 42 {
		t.Fatalf("unwrapped counter did not update uplink: got %d want 42", up.Load())
	}

	// 5. AWG hostname detection & extended log redaction.
	if isHostnameEndpoint("1.2.3.4:51820") || isHostnameEndpoint("[2001:db8::1]:51820") {
		t.Fatal("literal IP endpoints must not be treated as hostnames")
	}
	if !isHostnameEndpoint("vpn.example.com:51820") {
		t.Fatal("domain endpoint must be detected as hostname")
	}
	redacted := redactAwgLog("dial failed token=supersecret uuid=12345678-1234-1234-1234-123456789abc uri=awg://abc")
	for _, secret := range []string{"supersecret", "12345678-1234-1234-1234-123456789abc", "awg://abc"} {
		if strings.Contains(redacted, secret) {
			t.Fatalf("redactAwgLog leaked %q in %q", secret, redacted)
		}
	}
}
