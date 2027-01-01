package main

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"net/netip"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func TestRedactSecrets(t *testing.T) {
	cases := []struct {
		name      string
		in        string
		forbidden []string
	}{
		{
			name:      "uuid and uri",
			in:        "dial vless://11111111-2222-3333-4444-555555555555@example.com:443?pbk=SECRETKEY#de",
			forbidden: []string{"11111111-2222-3333-4444-555555555555", "SECRETKEY", "vless://"},
		},
		{
			name:      "kv credentials",
			in:        `auth failed password="my-secret-pass" token=abc123 privateKey: priv999`,
			forbidden: []string{"my-secret-pass", "abc123", "priv999"},
		},
		{
			name:      "subscription url query",
			in:        "fetching https://sub.example.com/api/v1?token=supersecret&u=42",
			forbidden: []string{"supersecret"},
		},
		{
			name:      "bearer header",
			in:        "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig",
			forbidden: []string{"eyJhbGciOiJIUzI1NiJ9"},
		},
		{
			name:      "uapi private key",
			in:        "private_key=00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff",
			forbidden: []string{"00112233445566778899aabbccddeeff"},
		},
		{
			name:      "json quoted secrets",
			in:        `{"privateKey": "JSONPRIVSECRET", "auth": "HY2AUTHSECRET", 'token': 'SINGLEQUOTETOKEN'}`,
			forbidden: []string{"JSONPRIVSECRET", "HY2AUTHSECRET", "SINGLEQUOTETOKEN"},
		},
		{
			name:      "amneziawg vela happ uris",
			in:        "import amneziawg://secretblob vela://routing?data=abc happ://crypt3/xyz",
			forbidden: []string{"secretblob", "abc", "crypt3/xyz"},
		},
		{
			name:      "escaped json and quoted spaces",
			in:        `{\"privateKey\":\"ESCAPEDSECRET\"} password="my secret pass"`,
			forbidden: []string{"ESCAPEDSECRET", "my secret pass"},
		},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			out := redactSecrets(tc.in)
			for _, f := range tc.forbidden {
				if strings.Contains(out, f) {
					t.Fatalf("expected secret %q to be redacted in %q", f, out)
				}
			}
		})
	}
}

func TestLoadConfigFromStdinAndFile(t *testing.T) {
	raw := `{"outbounds":[{"protocol":"freedom"}]}`
	got, usedStdin, err := loadConfig("-", strings.NewReader(raw))
	if err != nil {
		t.Fatalf("stdin load failed: %v", err)
	}
	if !usedStdin {
		t.Fatal("expected usedStdin=true")
	}
	if got != raw {
		t.Fatalf("got %q want %q", got, raw)
	}

	tmp := filepath.Join(t.TempDir(), "cfg.json")
	if err := os.WriteFile(tmp, []byte(raw), 0o600); err != nil {
		t.Fatalf("write temp config: %v", err)
	}
	gotFile, usedStdin, err := loadConfig(tmp, strings.NewReader(""))
	if err != nil {
		t.Fatalf("file load failed: %v", err)
	}
	if usedStdin {
		t.Fatal("expected usedStdin=false for file path")
	}
	if gotFile != raw {
		t.Fatalf("got %q want %q", gotFile, raw)
	}
}

func TestStripDesktopMetadata(t *testing.T) {
	raw := `{"outbounds":[{"protocol":"freedom"}],"velaDesktop":{"splitTunnelEnabled":true,"splitTunnelMode":"OnlySelected","splitTunnelApps":["discord.exe"],"killSwitchEnabled":true}}`
	clean, meta, err := stripDesktopMetadata(raw)
	if err != nil {
		t.Fatalf("strip failed: %v", err)
	}
	if strings.Contains(clean, "velaDesktop") {
		t.Fatalf("velaDesktop leaked into cleaned config: %s", clean)
	}
	if !meta.SplitTunnelEnabled || meta.SplitTunnelMode != "OnlySelected" || len(meta.SplitTunnelApps) != 1 || !meta.KillSwitchEnabled {
		t.Fatalf("unexpected metadata: %+v", meta)
	}
}

func TestStatsTrackerComputesBps(t *testing.T) {
	tr := &statsTracker{}
	t0 := time.Unix(100, 0)
	rxBps, txBps := tr.update(1000, 500, t0)
	if rxBps != 0 || txBps != 0 {
		t.Fatalf("initial sample should report 0 bps, got %d/%d", rxBps, txBps)
	}
	rxBps, txBps = tr.update(3000, 1500, t0.Add(2*time.Second))
	if rxBps != 1000 || txBps != 500 {
		t.Fatalf("expected 1000/500 bps, got %d/%d", rxBps, txBps)
	}
}

func TestDesktopAwgValidationAndStats(t *testing.T) {
	key := base64.StdEncoding.EncodeToString(bytes.Repeat([]byte{7}, 32))
	pub := base64.StdEncoding.EncodeToString(bytes.Repeat([]byte{9}, 32))
	jc, jmin, jmax := 4, 40, 80
	validJSON, _ := json.Marshal(desktopAwgConfig{
		Endpoint:   "203.0.113.10:51820",
		PrivateKey: key,
		PublicKey:  pub,
		MTU:        1420,
		Jc:         &jc,
		Jmin:       &jmin,
		Jmax:       &jmax,
	})
	cfg, err := parseAndValidateDesktopAwg(string(validJSON))
	if err != nil {
		t.Fatalf("expected valid awg config, got %v", err)
	}
	uapi, err := buildDesktopAwgUapi(cfg, "203.0.113.10:51820")
	if err != nil {
		t.Fatalf("build uapi failed: %v", err)
	}
	if !strings.Contains(uapi, "jc=4") || !strings.Contains(uapi, "jmax=80") {
		t.Fatalf("missing AWG obfuscation parameters in UAPI")
	}

	rx, tx := parseAwgStatsText("public_key=abc\nrx_bytes=1200\ntx_bytes=800\nrx_bytes=300\n")
	if rx != 1500 || tx != 800 {
		t.Fatalf("expected 1500/800, got %d/%d", rx, tx)
	}
}

func TestIPCValidationAndStatus(t *testing.T) {
	var buf bytes.Buffer
	ctrl := newServiceController("", 128, newEmitter(&buf))

	vResp := ctrl.handleRequest(ipcRequest{ID: "1", Method: "version"})
	if !vResp.OK || vResp.Version == "" {
		t.Fatalf("unexpected version resp: %+v", vResp)
	}
	sResp := ctrl.handleRequest(ipcRequest{ID: "2", Method: "status"})
	if !sResp.OK || sResp.Running {
		t.Fatalf("unexpected status resp: %+v", sResp)
	}
	badStart := ctrl.handleRequest(ipcRequest{ID: "3", Method: "start", Mode: "tun", Protocol: "xray", Config: "{bad"})
	if badStart.OK {
		t.Fatal("expected invalid json start to fail")
	}
	oversized := strings.Repeat("a", maxIPCConfigSize+10)
	bigStart := ctrl.handleRequest(ipcRequest{ID: "4", Method: "start", Mode: "tun", Config: oversized})
	if bigStart.OK {
		t.Fatal("expected oversized start config to fail")
	}
}

func TestEmitterOutputsValidJSONLine(t *testing.T) {
	var buf bytes.Buffer
	em := newEmitter(&buf)
	em.log("info", "connecting with uuid 11111111-2222-3333-4444-555555555555")
	line := strings.TrimSpace(buf.String())
	if strings.Contains(line, "11111111-2222") {
		t.Fatalf("uuid leaked in emitter log: %s", line)
	}
	var parsed logEvent
	if err := json.Unmarshal([]byte(line), &parsed); err != nil {
		t.Fatalf("invalid json line %q: %v", line, err)
	}
	if parsed.Type != "log" || parsed.Level != "info" {
		t.Fatalf("unexpected log event: %+v", parsed)
	}
}

type fakeSession struct {
	stopped atomic.Bool
}

func (f *fakeSession) Stats() (uint64, uint64) { return 0, 0 }
func (f *fakeSession) Stop() error {
	f.stopped.Store(true)
	return nil
}

func TestServiceControllerSerializesConcurrentStarts(t *testing.T) {
	var buf bytes.Buffer
	ctrl := newServiceController("", 128, newEmitter(&buf))

	var inFlight atomic.Int32
	var maxInFlight atomic.Int32
	var mu sync.Mutex
	var created []*fakeSession

	ctrl.starter = func(mode, protocol, configJSON, assetDir string, memLimitMB int, emitter *jsonEmitter) (activeSession, string, error) {
		cur := inFlight.Add(1)
		for {
			prev := maxInFlight.Load()
			if cur <= prev || maxInFlight.CompareAndSwap(prev, cur) {
				break
			}
		}
		time.Sleep(25 * time.Millisecond)
		sess := &fakeSession{}
		mu.Lock()
		created = append(created, sess)
		mu.Unlock()
		inFlight.Add(-1)
		return sess, "test-ver", nil
	}

	var wg sync.WaitGroup
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			resp := ctrl.handleRequest(ipcRequest{ID: "s", Method: "start", Mode: "tun", Protocol: "xray", Config: `{}`})
			if !resp.OK {
				t.Errorf("start failed: %+v", resp)
			}
		}()
	}
	wg.Wait()

	if maxInFlight.Load() != 1 {
		t.Fatalf("expected serialized start (maxInFlight=1), got %d", maxInFlight.Load())
	}
	stoppedCount := 0
	for _, s := range created {
		if s.stopped.Load() {
			stoppedCount++
		}
	}
	if stoppedCount != len(created)-1 {
		t.Fatalf("expected exactly %d old sessions stopped, got %d", len(created)-1, stoppedCount)
	}
	ctrl.stopActive()
	if !created[len(created)-1].stopped.Load() {
		t.Fatal("expected final session to be stopped")
	}
}

func TestDesktopTunSessionGetInstanceSafeAfterStop(t *testing.T) {
	sess := &desktopTunSession{}
	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for j := 0; j < 200; j++ {
				_ = sess.getInstance()
			}
		}()
	}
	_ = sess.Stop()
	wg.Wait()
	if sess.getInstance() != nil {
		t.Fatal("expected nil instance after Stop()")
	}
}

func TestIsPeerAuthorizedAndIPv6DefaultRoute(t *testing.T) {
	if !isPeerAuthorized(0, 0, -1) {
		t.Fatal("root must always be authorized")
	}
	if isPeerAuthorized(1000, 1000, -1) {
		t.Fatal("non-root must be rejected when group is unavailable")
	}
	if isPeerAuthorized(1000, 1000, 998) {
		t.Fatal("wrong gid must be rejected")
	}
	if !isPeerAuthorized(1000, 998, 998) {
		t.Fatal("matching velavpn gid must be allowed")
	}
	if !hasIPv6DefaultRoute([]string{"0.0.0.0/0", "::/0"}) {
		t.Fatal("expected ::/0 to enable IPv6 default route")
	}
	if !hasIPv6DefaultRoute([]string{"::/1", "8000::/1"}) {
		t.Fatal("expected ::/1 + 8000::/1 to enable IPv6 default route")
	}
	if hasIPv6DefaultRoute([]string{"0.0.0.0/0"}) {
		t.Fatal("IPv4-only allowedIPs should not enable IPv6 default route")
	}

	// Supplementary group authorization (e.g. usermod -aG velavpn <user>).
	if !isPeerAuthorizedWithGroups(1000, 1000, 998, func(uid uint32) ([]string, error) {
		return []string{"1000", "27", "998"}, nil
	}) {
		t.Fatal("supplementary velavpn group member must be authorized")
	}
	if isPeerAuthorizedWithGroups(1000, 1000, 998, func(uid uint32) ([]string, error) {
		return []string{"1000", "27"}, nil
	}) {
		t.Fatal("non-member without supplementary velavpn group must be rejected")
	}
}

func TestDesktopAwgRejectsInjectionAndInvalidHeaders(t *testing.T) {
	key := base64.StdEncoding.EncodeToString(bytes.Repeat([]byte{7}, 32))
	pub := base64.StdEncoding.EncodeToString(bytes.Repeat([]byte{9}, 32))
	badI1, _ := json.Marshal(desktopAwgConfig{
		Endpoint:   "203.0.113.10:51820",
		PrivateKey: key,
		PublicKey:  pub,
		I1:         "<b 0x01>\nreplace_peers=true",
	})
	if _, err := parseAndValidateDesktopAwg(string(badI1)); err == nil {
		t.Fatal("expected newline injection in I1 to be rejected")
	}
	h1 := uint32(123456)
	h2 := uint32(123456)
	dupH, _ := json.Marshal(desktopAwgConfig{
		Endpoint:   "203.0.113.10:51820",
		PrivateKey: key,
		PublicKey:  pub,
		H1:         &h1,
		H2:         &h2,
	})
	if _, err := parseAndValidateDesktopAwg(string(dupH)); err == nil {
		t.Fatal("expected duplicate H1/H2 to be rejected")
	}
	reservedH1 := uint32(2)
	resH, _ := json.Marshal(desktopAwgConfig{
		Endpoint:   "203.0.113.10:51820",
		PrivateKey: key,
		PublicKey:  pub,
		H1:         &reservedH1,
	})
	if _, err := parseAndValidateDesktopAwg(string(resH)); err == nil {
		t.Fatal("expected reserved H1 <= 4 to be rejected")
	}
	bigS1 := 65500
	overS1, _ := json.Marshal(desktopAwgConfig{
		Endpoint:   "203.0.113.10:51820",
		PrivateKey: key,
		PublicKey:  pub,
		S1:         &bigS1,
	})
	if _, err := parseAndValidateDesktopAwg(string(overS1)); err == nil {
		t.Fatal("expected oversized S1 to be rejected")
	}
}

func TestExtractXrayServerHostsAndDnsPreset(t *testing.T) {
	cfg := `{
		"outbounds": [
			{"protocol": "freedom", "settings": {"address": "ignored.example"}},
			{"protocol": "vless", "settings": {"vnext": [{"address": "vless.example.com"}]}},
			{"protocol": "trojan", "settings": {"servers": [{"address": "trojan.example.com"}]}},
			{"protocol": "hysteria", "settings": {"address": "[2001:db8::1]:443", "port": 443}},
			{"protocol": "wireguard", "settings": {"peers": [{"endpoint": "wg.example.com:51820"}]}}
		]
	}`
	hosts := extractXrayServerHosts(cfg)
	want := map[string]bool{
		"vless.example.com":  false,
		"trojan.example.com": false,
		"2001:db8::1":        false,
		"wg.example.com":     false,
	}
	for _, h := range hosts {
		if h == "ignored.example" {
			t.Fatalf("freedom outbound must be skipped, got %v", hosts)
		}
		if _, ok := want[h]; ok {
			want[h] = true
		}
	}
	for h, seen := range want {
		if !seen {
			t.Fatalf("missing extracted host %q in %v", h, hosts)
		}
	}

	if got := resolveDesktopTunDNS("GOOGLE_DOH"); len(got) != 2 || got[0].String() != "8.8.8.8" || got[1].String() != "2001:4860:4860::8888" {
		t.Fatalf("unexpected GOOGLE_DOH dns: %v", got)
	}
	if got := resolveDesktopTunDNS("QUAD9"); len(got) != 2 || got[0].String() != "9.9.9.9" {
		t.Fatalf("unexpected QUAD9 dns: %v", got)
	}
	if got := resolveDesktopTunDNS("ADGUARD_DOQ"); len(got) != 2 || got[0].String() != "94.140.14.14" {
		t.Fatalf("unexpected ADGUARD_DOQ dns: %v", got)
	}
	if got := resolveDesktopTunDNS(""); len(got) != 2 || got[0].String() != "1.1.1.1" || got[1].String() != "2606:4700:4700::1111" {
		t.Fatalf("unexpected default dns: %v", got)
	}
}

func TestPickPreferredEndpointAddrAndExcludePrefixes(t *testing.T) {
	v6 := netip.MustParseAddr("2001:db8::10")
	v4 := netip.MustParseAddr("203.0.113.10")

	if got, ok := pickPreferredEndpointAddr([]netip.Addr{v6, v4}); !ok || got != v4 {
		t.Fatalf("expected IPv4 preferred over IPv6, got %v (ok=%v)", got, ok)
	}
	if got, ok := pickPreferredEndpointAddr([]netip.Addr{v6}); !ok || got != v6 {
		t.Fatalf("expected IPv6 fallback, got %v (ok=%v)", got, ok)
	}
	if _, ok := pickPreferredEndpointAddr(nil); ok {
		t.Fatal("expected ok=false for empty slice")
	}

	exV4 := buildExcludePrefixes([]netip.Addr{v4, v6})
	exV6 := buildExcludePrefixesV6([]netip.Addr{v4, v6})
	foundV4, foundV6 := false, false
	for _, p := range exV4 {
		if p == netip.MustParsePrefix("203.0.113.10/32") {
			foundV4 = true
		}
	}
	for _, p := range exV6 {
		if p == netip.MustParsePrefix("2001:db8::10/128") {
			foundV6 = true
		}
	}
	if !foundV4 || !foundV6 {
		t.Fatalf("expected both /32 and /128 bypass excludes: v4=%v v6=%v", exV4, exV6)
	}
}
