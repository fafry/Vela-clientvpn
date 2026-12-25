package velatun

import (
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net"
	"strconv"
	"strings"
	"testing"

	awgconn "github.com/amnezia-vpn/amneziawg-go/conn"
	awgdevice "github.com/amnezia-vpn/amneziawg-go/device"
	"golang.org/x/crypto/curve25519"
)

func genWgKeyPair(t *testing.T) (privB64 string, pubB64 string) {
	t.Helper()
	var priv [32]byte
	if _, err := rand.Read(priv[:]); err != nil {
		t.Fatalf("rand.Read: %v", err)
	}
	priv[0] &= 248
	priv[31] &= 127
	priv[31] |= 64
	pub, err := curve25519.X25519(priv[:], curve25519.Basepoint)
	if err != nil {
		t.Fatalf("X25519: %v", err)
	}
	return base64.StdEncoding.EncodeToString(priv[:]), base64.StdEncoding.EncodeToString(pub)
}

func intPtr(v int) *int          { return &v }
func u32Ptr(v uint32) *uint32    { return &v }

func TestAmneziaWgConfigValidationAndUapi(t *testing.T) {
	priv, pub := genWgKeyPair(t)
	_, serverPub := genWgKeyPair(t)
	pskBytes := make([]byte, 32)
	_, _ = rand.Read(pskBytes)
	psk := base64.StdEncoding.EncodeToString(pskBytes)

	cfg := &AmneziaWgConfig{
		Endpoint:            "127.0.0.1:51821",
		PrivateKey:          priv,
		PublicKey:           serverPub,
		PresharedKey:        psk,
		Addresses:           []string{"10.8.1.2/32"},
		DNS:                 []string{"1.1.1.1"},
		AllowedIPs:          []string{"0.0.0.0/0", "::/0"},
		MTU:                 1360,
		PersistentKeepalive: 20,
		Jc:                  intPtr(4),
		Jmin:                intPtr(40),
		Jmax:                intPtr(70),
		S1:                  intPtr(15),
		S2:                  intPtr(25),
		H1:                  u32Ptr(123456789),
		H2:                  u32Ptr(223456789),
		H3:                  u32Ptr(323456789),
		H4:                  u32Ptr(3000000000),
	}

	raw, err := json.Marshal(cfg)
	if err != nil {
		t.Fatalf("marshal: %v", err)
	}
	parsed, err := parseAwgConfigJSON(string(raw))
	if err != nil {
		t.Fatalf("valid config rejected: %v", err)
	}

	uapi, err := buildAwgUapi(parsed, "127.0.0.1:51821")
	if err != nil {
		t.Fatalf("buildAwgUapi: %v", err)
	}
	privRaw, _ := base64.StdEncoding.DecodeString(priv)
	pubRaw, _ := base64.StdEncoding.DecodeString(serverPub)
	pskRaw, _ := base64.StdEncoding.DecodeString(psk)
	for _, expect := range []string{
		"private_key=" + hex.EncodeToString(privRaw),
		"public_key=" + hex.EncodeToString(pubRaw),
		"preshared_key=" + hex.EncodeToString(pskRaw),
		"jc=4",
		"jmin=40",
		"jmax=70",
		"s1=15",
		"s2=25",
		"h1=123456789",
		"h2=223456789",
		"h3=323456789",
		"h4=3000000000",
		"persistent_keepalive_interval=20",
		"endpoint=127.0.0.1:51821",
	} {
		if !strings.Contains(uapi, expect) {
			t.Fatalf("UAPI missing %q", expect)
		}
	}
	_ = pub

	// Invalid cases: errors must never leak privateKey / presharedKey
	badCases := []struct {
		name   string
		mutate func(c *AmneziaWgConfig)
	}{
		{"bad private key", func(c *AmneziaWgConfig) { c.PrivateKey = "short-secret-key" }},
		{"negative jc", func(c *AmneziaWgConfig) { c.Jc = intPtr(-1) }},
		{"jmin > jmax", func(c *AmneziaWgConfig) { c.Jmin = intPtr(90); c.Jmax = intPtr(40) }},
		{"jc > 0 and jmax == 0", func(c *AmneziaWgConfig) { c.Jc = intPtr(2); c.Jmin = intPtr(0); c.Jmax = intPtr(0) }},
		{"duplicate h1 h2", func(c *AmneziaWgConfig) { c.H2 = u32Ptr(123456789) }},
		{"reserved h1 <= 4", func(c *AmneziaWgConfig) { c.H1 = u32Ptr(3) }},
		{"bad mtu", func(c *AmneziaWgConfig) { c.MTU = 200 }},
		{"bad endpoint", func(c *AmneziaWgConfig) { c.Endpoint = "not-an-endpoint" }},
		{"huge s1", func(c *AmneziaWgConfig) { c.S1 = intPtr(70000) }},
	}
	for _, tc := range badCases {
		copyCfg := *cfg
		tc.mutate(&copyCfg)
		b, _ := json.Marshal(&copyCfg)
		_, err := parseAwgConfigJSON(string(b))
		if err == nil {
			t.Fatalf("case %q: expected error, got nil", tc.name)
		}
		if strings.Contains(err.Error(), priv) || strings.Contains(err.Error(), psk) {
			t.Fatalf("case %q: error leaked secret material: %v", tc.name, err)
		}
	}
}

func TestAmneziaWgLoopbackHandshakeWithObfuscation(t *testing.T) {
	clientPriv, clientPub := genWgKeyPair(t)
	serverPriv, serverPub := genWgKeyPair(t)
	pskBytes := make([]byte, 32)
	_, _ = rand.Read(pskBytes)
	psk := base64.StdEncoding.EncodeToString(pskBytes)

	// Pick an ephemeral localhost UDP port for the mock AWG server peer.
	udpProbe, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 0})
	if err != nil {
		t.Fatalf("ListenUDP probe: %v", err)
	}
	serverPort := udpProbe.LocalAddr().(*net.UDPAddr).Port
	_ = udpProbe.Close()

	quiet := &awgdevice.Logger{
		Verbosef: func(string, ...any) {},
		Errorf:   func(string, ...any) {},
	}

	serverPrivHex, _ := decodeWgKeyToHex(serverPriv, "privateKey")
	clientPubHex, _ := decodeWgKeyToHex(clientPub, "publicKey")
	pskHex, _ := decodeWgKeyToHex(psk, "presharedKey")

	serverUapi := fmt.Sprintf(
		"private_key=%s\nlisten_port=%d\nreplace_peers=true\njc=4\njmin=40\njmax=70\ns1=15\ns2=25\nh1=123456789\nh2=223456789\nh3=323456789\nh4=3000000000\npublic_key=%s\npreshared_key=%s\nreplace_allowed_ips=true\nallowed_ip=10.8.1.2/32\n",
		serverPrivHex,
		serverPort,
		clientPubHex,
		pskHex,
	)

	// Hold awgProbeMu to avoid racing with any other package-level magic header test.
	awgProbeMu.Lock()
	defer awgProbeMu.Unlock()

	serverTun := newDiscardTun(1360)
	serverDev := awgdevice.NewDevice(serverTun, awgconn.NewDefaultBind(), quiet)
	defer serverDev.Close()

	if err := serverDev.IpcSet(serverUapi); err != nil {
		t.Fatalf("server IpcSet: %v", err)
	}
	if err := serverDev.Up(); err != nil {
		t.Fatalf("server Up: %v", err)
	}

	clientCfg := &AmneziaWgConfig{
		Endpoint:            net.JoinHostPort("127.0.0.1", strconv.Itoa(serverPort)),
		PrivateKey:          clientPriv,
		PublicKey:           serverPub,
		PresharedKey:        psk,
		Addresses:           []string{"10.8.1.2/32"},
		AllowedIPs:          []string{"0.0.0.0/0"},
		MTU:                 1360,
		PersistentKeepalive: 1,
		Jc:                  intPtr(4),
		Jmin:                intPtr(40),
		Jmax:                intPtr(70),
		S1:                  intPtr(15),
		S2:                  intPtr(25),
		H1:                  u32Ptr(123456789),
		H2:                  u32Ptr(223456789),
		H3:                  u32Ptr(323456789),
		H4:                  u32Ptr(3000000000),
	}
	clientJSON, _ := json.Marshal(clientCfg)
	clientUapi, err := buildAwgUapi(clientCfg, clientCfg.Endpoint)
	if err != nil {
		t.Fatalf("client buildAwgUapi: %v", err)
	}

	// Verify real loopback handshake via MeasureDelayAmneziaWG itself!
	eng := NewVelaEngine()
	// Unlock awgProbeMu before calling MeasureDelayAmneziaWG (which acquires it).
	awgProbeMu.Unlock()
	rtt := eng.MeasureDelayAmneziaWG(string(clientJSON), 4000)
	awgProbeMu.Lock()
	if rtt <= 0 {
		t.Fatalf("expected positive loopback AWG handshake RTT, got %d (uapi len=%d)", rtt, len(clientUapi))
	}

	// Verify server recorded the handshake and bytes exchanged.
	ipcText, err := serverDev.IpcGet()
	if err != nil {
		t.Fatalf("server IpcGet: %v", err)
	}
	tx, rx, hsSec := parseAwgIpcStats(ipcText)
	if hsSec <= 0 {
		t.Fatalf("expected server handshake timestamp > 0, got %d", hsSec)
	}
	if tx == 0 && rx == 0 {
		t.Fatalf("expected non-zero handshake bytes on server, got tx=%d rx=%d", tx, rx)
	}
	t.Logf("AWG loopback handshake OK: rtt=%dms, server tx=%d rx=%d hs=%d", rtt, tx, rx, hsSec)
}

func TestAmneziaWgLifecycleAndRedaction(t *testing.T) {
	eng := NewVelaEngine()
	if err := eng.StartAmneziaWG("", -1, nil); err == nil {
		t.Fatal("expected error for invalid tunFd")
	}
	if activeEngine.Load() == eng || awgActive.Load() == eng {
		t.Fatal("failed StartAmneziaWG must not leave engine active")
	}
	eng.ResetNetwork()
	if err := eng.Stop(); err != nil {
		t.Fatalf("first Stop: %v", err)
	}
	if err := eng.Stop(); err != nil {
		t.Fatalf("second idempotent Stop: %v", err)
	}
	if got := redactAwgLog("private_key=deadbeef"); got != "awg: <REDACTED>" {
		t.Fatalf("private_key was not redacted: %q", got)
	}
	if got := redactAwgLog("preshared_key=cafebabe"); got != "awg: <REDACTED>" {
		t.Fatalf("preshared_key was not redacted: %q", got)
	}
}
