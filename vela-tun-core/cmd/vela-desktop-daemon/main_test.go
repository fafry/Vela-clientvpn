package main

import (
	"bytes"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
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
