package awg

import (
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"regexp"
	"strconv"
	"strings"

	awgdevice "github.com/amnezia-vpn/amneziawg-go/device"
)

const (
	DefaultMTU     = 1420
	MinMTU         = 576
	MaxMTU         = 9000
	MaxSegmentSize = awgdevice.MaxSegmentSize
)

var (
	secretKVRe = regexp.MustCompile(`(?i)(^|[^A-Za-z0-9_])(private[_-]?key|preshared[_-]?key|secret|password|passwd|token)(\\?["']?\s*[:=]\s*)(?:\\"(?:[^"\\]|\\\\|\\"|\\[^"\\])*\\"|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|[^\s"',;&}\])]+)`)
	uriRe      = regexp.MustCompile(`(?i)\b(?:awg|wg|wireguard|amneziawg|vela|happ|vless|vmess|trojan|hysteria2|hy2|ss)://\S+`)
	uuidRe     = regexp.MustCompile(`(?i)\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b`)
)

// Config is the shared AmneziaWG JSON configuration used by both Android and Desktop.
// Keys must NEVER be logged or embedded in returned error messages.
type Config struct {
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

func ParseJSON(rawJSON string, errPrefix string) (*Config, error) {
	if strings.TrimSpace(rawJSON) == "" {
		return nil, fmt.Errorf("%s: config json is empty", errPrefix)
	}
	var cfg Config
	if err := json.Unmarshal([]byte(rawJSON), &cfg); err != nil {
		return nil, fmt.Errorf("%s: invalid config json: %w", errPrefix, err)
	}
	if err := Validate(&cfg, errPrefix); err != nil {
		return nil, err
	}
	return &cfg, nil
}

func DecodeKeyToHex(raw string, fieldName string, errPrefix string) (string, error) {
	cleaned := strings.ReplaceAll(strings.TrimSpace(raw), " ", "+")
	if cleaned == "" {
		return "", fmt.Errorf("%s: missing %s", errPrefix, fieldName)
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
		return "", fmt.Errorf("%s: invalid %s (expected 32-byte base64 key)", errPrefix, fieldName)
	}
	return hex.EncodeToString(b), nil
}

func SplitEndpointHostPort(endpoint string, errPrefix string) (string, int, error) {
	trimmed := strings.TrimSpace(endpoint)
	if trimmed == "" {
		return "", 0, fmt.Errorf("%s: missing endpoint", errPrefix)
	}
	host, portStr, err := net.SplitHostPort(trimmed)
	if err != nil {
		return "", 0, fmt.Errorf("%s: invalid endpoint (expected host:port)", errPrefix)
	}
	host = strings.TrimSpace(host)
	if host == "" {
		return "", 0, fmt.Errorf("%s: endpoint host is empty", errPrefix)
	}
	port, err := strconv.Atoi(portStr)
	if err != nil || port < 1 || port > 65535 {
		return "", 0, fmt.Errorf("%s: endpoint port must be 1..65535", errPrefix)
	}
	return host, port, nil
}

func IsHostnameEndpoint(endpoint string) bool {
	host, _, err := SplitEndpointHostPort(endpoint, "awg")
	if err != nil {
		return false
	}
	_, parseErr := netip.ParseAddr(host)
	return parseErr != nil
}

func Validate(cfg *Config, errPrefix string) error {
	if cfg == nil {
		return errors.New(errPrefix + ": config is nil")
	}
	if _, err := DecodeKeyToHex(cfg.PrivateKey, "privateKey", errPrefix); err != nil {
		return err
	}
	if _, err := DecodeKeyToHex(cfg.PublicKey, "publicKey", errPrefix); err != nil {
		return err
	}
	if strings.TrimSpace(cfg.PresharedKey) != "" {
		if _, err := DecodeKeyToHex(cfg.PresharedKey, "presharedKey", errPrefix); err != nil {
			return err
		}
	}
	if _, _, err := SplitEndpointHostPort(cfg.Endpoint, errPrefix); err != nil {
		return err
	}
	if cfg.MTU != 0 && (cfg.MTU < MinMTU || cfg.MTU > MaxMTU) {
		return fmt.Errorf("%s: mtu must be %d..%d", errPrefix, MinMTU, MaxMTU)
	}
	if cfg.PersistentKeepalive < 0 || cfg.PersistentKeepalive > 65535 {
		return fmt.Errorf("%s: persistentKeepalive must be 0..65535", errPrefix)
	}

	jc, jmin, jmax := 0, 0, 0
	if cfg.Jc != nil {
		if *cfg.Jc < 0 {
			return fmt.Errorf("%s: jc must be >= 0", errPrefix)
		}
		jc = *cfg.Jc
	}
	if cfg.Jmin != nil {
		if *cfg.Jmin < 0 {
			return fmt.Errorf("%s: jmin must be >= 0", errPrefix)
		}
		jmin = *cfg.Jmin
	}
	if cfg.Jmax != nil {
		if *cfg.Jmax < 0 {
			return fmt.Errorf("%s: jmax must be >= 0", errPrefix)
		}
		jmax = *cfg.Jmax
	}
	if jmax >= MaxSegmentSize {
		return fmt.Errorf("%s: jmax must be < %d", errPrefix, MaxSegmentSize)
	}
	if cfg.Jmin != nil && cfg.Jmax != nil && jmax < jmin {
		return fmt.Errorf("%s: jmax must be >= jmin", errPrefix)
	}
	if jc > 0 && jmax == 0 {
		return fmt.Errorf("%s: jmax must be > 0 when jc > 0", errPrefix)
	}

	if cfg.S1 != nil {
		if *cfg.S1 < 0 {
			return fmt.Errorf("%s: s1 must be >= 0", errPrefix)
		}
		if awgdevice.MessageInitiationSize+*cfg.S1 >= MaxSegmentSize {
			return fmt.Errorf("%s: s1 too large (148 + s1 must be < %d)", errPrefix, MaxSegmentSize)
		}
	}
	if cfg.S2 != nil {
		if *cfg.S2 < 0 {
			return fmt.Errorf("%s: s2 must be >= 0", errPrefix)
		}
		if awgdevice.MessageResponseSize+*cfg.S2 >= MaxSegmentSize {
			return fmt.Errorf("%s: s2 too large (92 + s2 must be < %d)", errPrefix, MaxSegmentSize)
		}
	}

	hVals := []struct {
		name string
		val  *uint32
		def  uint32
	}{
		{"h1", cfg.H1, awgdevice.DefaultMessageInitiationType},
		{"h2", cfg.H2, awgdevice.DefaultMessageResponseType},
		{"h3", cfg.H3, awgdevice.DefaultMessageCookieReplyType},
		{"h4", cfg.H4, awgdevice.DefaultMessageTransportType},
	}
	seen := make(map[uint32]string, 4)
	for _, h := range hVals {
		effective := h.def
		if h.val != nil && *h.val != 0 {
			if *h.val <= 4 {
				return fmt.Errorf("%s: %s must be > 4 (reserved types 1..4)", errPrefix, h.name)
			}
			effective = *h.val
		}
		if prev, exists := seen[effective]; exists {
			return fmt.Errorf("%s: %s and %s must be distinct", errPrefix, prev, h.name)
		}
		seen[effective] = h.name
	}

	for _, allowed := range cfg.AllowedIPs {
		a := strings.TrimSpace(allowed)
		if a == "" {
			continue
		}
		if _, err := netip.ParsePrefix(a); err != nil {
			return fmt.Errorf("%s: invalid allowedIP %q", errPrefix, a)
		}
	}

	for _, sig := range []struct {
		name string
		val  string
	}{
		{"i1", cfg.I1},
		{"i2", cfg.I2},
		{"i3", cfg.I3},
		{"i4", cfg.I4},
		{"i5", cfg.I5},
	} {
		if strings.ContainsAny(sig.val, "\r\n\x00") {
			return fmt.Errorf("%s: %s must not contain newline or NUL characters", errPrefix, sig.name)
		}
	}
	return nil
}

// BuildUapi builds the UAPI set payload for amneziawg-go.
// Returned string CONTAINS SECRETS — never log it!
func BuildUapi(cfg *Config, resolvedEndpoint string, errPrefix string) (string, error) {
	privHex, err := DecodeKeyToHex(cfg.PrivateKey, "privateKey", errPrefix)
	if err != nil {
		return "", err
	}
	pubHex, err := DecodeKeyToHex(cfg.PublicKey, "publicKey", errPrefix)
	if err != nil {
		return "", err
	}
	var pskHex string
	if strings.TrimSpace(cfg.PresharedKey) != "" {
		pskHex, err = DecodeKeyToHex(cfg.PresharedKey, "presharedKey", errPrefix)
		if err != nil {
			return "", err
		}
	}

	var b strings.Builder
	b.Grow(512)
	fmt.Fprintf(&b, "private_key=%s\n", privHex)
	b.WriteString("replace_peers=true\n")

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
	for _, sig := range []struct {
		k string
		v string
	}{
		{"i1", cfg.I1},
		{"i2", cfg.I2},
		{"i3", cfg.I3},
		{"i4", cfg.I4},
		{"i5", cfg.I5},
	} {
		if trimmed := strings.TrimSpace(sig.v); trimmed != "" {
			fmt.Fprintf(&b, "%s=%s\n", sig.k, trimmed)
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
	for _, ip := range allowed {
		if trimmed := strings.TrimSpace(ip); trimmed != "" {
			fmt.Fprintf(&b, "allowed_ip=%s\n", trimmed)
		}
	}
	if cfg.PersistentKeepalive > 0 {
		fmt.Fprintf(&b, "persistent_keepalive_interval=%d\n", cfg.PersistentKeepalive)
	}
	return b.String(), nil
}

// ParseStatsText parses tx_bytes, rx_bytes, and max last_handshake_time_sec from device.IpcGet().
func ParseStatsText(ipcText string) (txBytes uint64, rxBytes uint64, lastHandshakeSec int64) {
	for _, line := range strings.Split(ipcText, "\n") {
		key, val, ok := strings.Cut(strings.TrimSpace(line), "=")
		if !ok {
			continue
		}
		switch key {
		case "tx_bytes":
			if v, err := strconv.ParseUint(val, 10, 64); err == nil {
				txBytes += v
			}
		case "rx_bytes":
			if v, err := strconv.ParseUint(val, 10, 64); err == nil {
				rxBytes += v
			}
		case "last_handshake_time_sec":
			if v, err := strconv.ParseInt(val, 10, 64); err == nil && v > lastHandshakeSec {
				lastHandshakeSec = v
			}
		}
	}
	return txBytes, rxBytes, lastHandshakeSec
}

func RedactLog(msg string) string {
	if msg == "" {
		return ""
	}
	lower := strings.ToLower(msg)
	if strings.Contains(lower, "private_key=") ||
		strings.Contains(lower, "preshared_key=") ||
		strings.Contains(lower, "privatekey") ||
		strings.Contains(lower, "presharedkey") {
		return "awg: <REDACTED>"
	}
	s := uriRe.ReplaceAllString(msg, "[REDACTED_URI]")
	s = uuidRe.ReplaceAllString(s, "[REDACTED_UUID]")
	s = secretKVRe.ReplaceAllString(s, "${1}${2}${3}[REDACTED]")
	return s
}
