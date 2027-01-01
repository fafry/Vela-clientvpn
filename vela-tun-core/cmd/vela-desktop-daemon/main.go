package main

import (
	"bufio"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"os/signal"
	"regexp"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	velatun "vela-tun-core"
)

const (
	maxConfigBytes   = 8 * 1024 * 1024 // 8 MiB CLI safety cap
	maxIPCConfigSize = 256 * 1024      // 256 KiB IPC service safety cap
	defaultDelayURL  = "https://www.gstatic.com/generate_204"
	defaultTimeoutMs = 5000
	defaultMemMB     = 128
	defaultStatsIntv = time.Second
)

var (
	uuidPattern   = regexp.MustCompile(`(?i)\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b`)
	uriPattern    = regexp.MustCompile(`(?i)\b(?:vless|vmess|trojan|hysteria2|hy2|ss|ssr|wg|awg|wireguard|amneziawg|vela|happ)://\S+`)
	secretKVRe    = regexp.MustCompile(`(?i)(^|[^A-Za-z0-9_])(password|passwd|secret|private[_-]?key|preshared[_-]?key|token|auth|uuid|pbk|sid|obfs-password)(\\?["']?\s*[:=]\s*)(?:\\"(?:[^"\\]|\\\\|\\"|\\[^"\\])*\\"|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|[^\s"',;&}\])]+)`)
	bearerRe      = regexp.MustCompile(`(?i)(bearer\s+)[A-Za-z0-9._\-+/=]+`)
	urlQueryToken = regexp.MustCompile(`(?i)(https?://[^\s"'<>]+)\?([^\s"'<>]+)`)
)

// logEvent is written as single-line JSON to stdout for the Tauri host.
type logEvent struct {
	Type    string `json:"type"`
	Ts      int64  `json:"ts"`
	Level   string `json:"level"`
	Message string `json:"message"`
}

// stateEvent reports lifecycle transitions of the daemon.
type stateEvent struct {
	Type     string `json:"type"`
	Ts       int64  `json:"ts"`
	State    string `json:"state"`
	Mode     string `json:"mode,omitempty"`
	Protocol string `json:"protocol,omitempty"`
	Version  string `json:"version,omitempty"`
	Error    string `json:"error,omitempty"`
}

// statsEvent reports live throughput and session totals.
type statsEvent struct {
	Type    string `json:"type"`
	Ts      int64  `json:"ts"`
	RxBytes uint64 `json:"rxBytes"`
	TxBytes uint64 `json:"txBytes"`
	RxBps   uint64 `json:"rxBps"`
	TxBps   uint64 `json:"txBps"`
}

// delayResult is emitted when running with --measure-delay or --measure-delay-awg.
type delayResult struct {
	OK    bool   `json:"ok"`
	RttMs int32  `json:"rttMs"`
	Error string `json:"error,omitempty"`
}

// desktopMetadata carries optional Vela Desktop options (stripped before passing to Xray-core).
type desktopMetadata struct {
	SplitTunnelEnabled bool     `json:"splitTunnelEnabled"`
	SplitTunnelMode    string   `json:"splitTunnelMode"`
	SplitTunnelApps    []string `json:"splitTunnelApps"`
	KillSwitchEnabled  bool     `json:"killSwitchEnabled"`
	DnsPreset          string   `json:"dnsPreset"`
	BypassAddresses    []string `json:"bypassAddresses"`
}

type jsonEmitter struct {
	mu  sync.Mutex
	out io.Writer
}

func newEmitter(w io.Writer) *jsonEmitter {
	return &jsonEmitter{out: w}
}

func (e *jsonEmitter) emit(v any) {
	data, err := json.Marshal(v)
	if err != nil {
		return
	}
	e.mu.Lock()
	defer e.mu.Unlock()
	_, _ = e.out.Write(append(data, '\n'))
}

func (e *jsonEmitter) log(level, msg string) {
	clean := redactSecrets(strings.TrimSpace(msg))
	if clean == "" {
		return
	}
	e.emit(logEvent{
		Type:    "log",
		Ts:      time.Now().UnixMilli(),
		Level:   level,
		Message: clean,
	})
}

func (e *jsonEmitter) state(state, mode, protocol, version, errMsg string) {
	e.emit(stateEvent{
		Type:     "state",
		Ts:       time.Now().UnixMilli(),
		State:    state,
		Mode:     mode,
		Protocol: protocol,
		Version:  version,
		Error:    redactSecrets(errMsg),
	})
}

func (e *jsonEmitter) stats(rxBytes, txBytes, rxBps, txBps uint64) {
	e.emit(statsEvent{
		Type:    "stats",
		Ts:      time.Now().UnixMilli(),
		RxBytes: rxBytes,
		TxBytes: txBytes,
		RxBps:   rxBps,
		TxBps:   txBps,
	})
}

// redactSecrets strips UUIDs, proxy URIs, key/password assignments, bearer tokens,
// and URL query strings so credentials never reach desktop logs.
func redactSecrets(input string) string {
	if input == "" {
		return ""
	}
	s := uriPattern.ReplaceAllString(input, "[REDACTED_URI]")
	s = uuidPattern.ReplaceAllString(s, "[REDACTED_UUID]")
	s = bearerRe.ReplaceAllString(s, "${1}[REDACTED]")
	s = secretKVRe.ReplaceAllString(s, "${1}${2}${3}[REDACTED]")
	s = urlQueryToken.ReplaceAllString(s, "${1}?[REDACTED]")
	return s
}

type desktopCallback struct {
	emitter *jsonEmitter
}

func (c *desktopCallback) Protect(fd int32) bool {
	return true
}

func (c *desktopCallback) OnLog(level string, message string) {
	c.emitter.log(level, message)
}

func (c *desktopCallback) OnConnectionEvent(network string, target string, outbound string) {
	msg := fmt.Sprintf("%s %s -> %s", strings.ToUpper(network), target, outbound)
	c.emitter.log("debug", msg)
}

// statsTracker computes per-interval byte rates from cumulative counters.
type statsTracker struct {
	mu      sync.Mutex
	lastRx  uint64
	lastTx  uint64
	lastAt  time.Time
	started bool
}

func (t *statsTracker) update(rx, tx uint64, now time.Time) (rxBps, txBps uint64) {
	t.mu.Lock()
	defer t.mu.Unlock()
	if !t.started {
		t.lastRx = rx
		t.lastTx = tx
		t.lastAt = now
		t.started = true
		return 0, 0
	}
	dt := now.Sub(t.lastAt).Seconds()
	if dt <= 0.05 {
		return 0, 0
	}
	if rx >= t.lastRx {
		rxBps = uint64(float64(rx-t.lastRx) / dt)
	}
	if tx >= t.lastTx {
		txBps = uint64(float64(tx-t.lastTx) / dt)
	}
	t.lastRx = rx
	t.lastTx = tx
	t.lastAt = now
	return rxBps, txBps
}

// stripDesktopMetadata extracts optional "velaDesktop" metadata from an Xray
// config JSON and returns the cleaned Xray config ready for core.StartInstance.
func stripDesktopMetadata(raw string) (cleaned string, meta desktopMetadata, err error) {
	var root map[string]any
	if err = json.Unmarshal([]byte(raw), &root); err != nil {
		return "", meta, fmt.Errorf("parse json config: %w", err)
	}
	if rawMeta, ok := root["velaDesktop"]; ok {
		if encoded, mErr := json.Marshal(rawMeta); mErr == nil {
			_ = json.Unmarshal(encoded, &meta)
		}
		delete(root, "velaDesktop")
	}
	out, err := json.Marshal(root)
	if err != nil {
		return "", meta, fmt.Errorf("encode xray config: %w", err)
	}
	return string(out), meta, nil
}

// activeSession represents one running tunnel (proxy-only, Xray TUN, or AmneziaWG TUN).
type activeSession interface {
	Stats() (rxBytes uint64, txBytes uint64)
	Stop() error
}

type proxySession struct {
	engine *velatun.VelaEngine
}

func (p *proxySession) Stats() (uint64, uint64) {
	rx := p.engine.GetDownlinkBytes()
	tx := p.engine.GetUplinkBytes()
	if rx < 0 {
		rx = 0
	}
	if tx < 0 {
		tx = 0
	}
	return uint64(rx), uint64(tx)
}

func (p *proxySession) Stop() error {
	return p.engine.Stop()
}

func startSession(
	mode string,
	protocol string,
	configJSON string,
	assetDir string,
	memLimitMB int,
	emitter *jsonEmitter,
) (activeSession, string, error) {
	mode = strings.ToLower(strings.TrimSpace(mode))
	if mode == "" {
		mode = "proxy"
	}
	protocol = strings.ToLower(strings.TrimSpace(protocol))
	if protocol == "" {
		protocol = "xray"
	}

	engine := velatun.NewVelaEngine()
	engine.InitRuntime(assetDir, int32(memLimitMB))
	version := engine.GetVersion()
	cb := &desktopCallback{emitter: emitter}

	switch mode {
	case "proxy":
		if protocol != "xray" {
			return nil, version, errors.New("proxy mode only supports --protocol xray")
		}
		cleanCfg, _, err := stripDesktopMetadata(configJSON)
		if err != nil {
			return nil, version, err
		}
		if err := engine.StartProxyOnly(cleanCfg, cb); err != nil {
			return nil, version, fmt.Errorf("start proxy engine: %w", err)
		}
		return &proxySession{engine: engine}, version, nil

	case "tun":
		switch protocol {
		case "xray":
			cleanCfg, meta, err := stripDesktopMetadata(configJSON)
			if err != nil {
				return nil, version, err
			}
			sess, err := startXrayTun(cleanCfg, meta, emitter)
			if err != nil {
				return nil, version, err
			}
			return sess, version, nil

		case "amneziawg", "awg":
			sess, err := startDesktopAwg(configJSON, emitter)
			if err != nil {
				return nil, version, err
			}
			return sess, version, nil

		default:
			return nil, version, fmt.Errorf("unsupported TUN protocol %q", protocol)
		}

	default:
		return nil, version, fmt.Errorf("unsupported mode %q (expected proxy or tun)", mode)
	}
}

func loadConfig(path string, stdin io.Reader) (string, bool, error) {
	if path == "-" {
		data, err := io.ReadAll(io.LimitReader(stdin, maxConfigBytes+1))
		if err != nil {
			return "", true, fmt.Errorf("read config from stdin: %w", err)
		}
		if len(data) > maxConfigBytes {
			return "", true, fmt.Errorf("config exceeds max size (%d bytes)", maxConfigBytes)
		}
		trimmed := strings.TrimSpace(string(data))
		if trimmed == "" {
			return "", true, errors.New("config from stdin is empty")
		}
		return trimmed, true, nil
	}

	if strings.TrimSpace(path) == "" {
		return "", false, errors.New("missing required --config <path> (or --config - for stdin)")
	}
	info, err := os.Stat(path)
	if err != nil {
		return "", false, fmt.Errorf("stat config file: %w", err)
	}
	if info.Size() > maxConfigBytes {
		return "", false, fmt.Errorf("config file exceeds max size (%d bytes)", maxConfigBytes)
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return "", false, fmt.Errorf("read config file: %w", err)
	}
	trimmed := strings.TrimSpace(string(data))
	if trimmed == "" {
		return "", false, errors.New("config file is empty")
	}
	return trimmed, false, nil
}

func watchStdinEOF(done chan<- struct{}) {
	go func() {
		reader := bufio.NewReader(os.Stdin)
		buf := make([]byte, 256)
		for {
			_, err := reader.Read(buf)
			if err != nil {
				select {
				case done <- struct{}{}:
				default:
				}
				return
			}
		}
	}()
}

func run() int {
	var (
		configPath      = flag.String("config", "", "Path to JSON config file, or '-' to read from stdin")
		mode            = flag.String("mode", "proxy", "Tunnel mode: proxy or tun")
		protocol        = flag.String("protocol", "xray", "Protocol: xray or amneziawg")
		assetDir        = flag.String("asset-dir", "", "Optional directory with geoip/geosite assets")
		memLimitMB      = flag.Int("memory-limit-mb", defaultMemMB, "Go runtime soft memory limit in MiB")
		statsInterval   = flag.Duration("stats-interval", defaultStatsIntv, "Interval for JSON stats output (0 to disable)")
		measureDelay    = flag.Bool("measure-delay", false, "Probe Xray outbound delay and print JSON result")
		measureDelayAwg = flag.Bool("measure-delay-awg", false, "Probe AmneziaWG handshake RTT and print JSON result")
		testURL         = flag.String("url", defaultDelayURL, "Probe URL used with --measure-delay")
		timeoutMs       = flag.Int("timeout-ms", defaultTimeoutMs, "Probe timeout in milliseconds")
		serviceMode     = flag.Bool("service", false, "Run privileged IPC service mode (Named Pipe / Unix Socket)")
		showVersion     = flag.Bool("version", false, "Print embedded Xray-core + VelaTUN version and exit")
	)
	flag.Parse()

	engine := velatun.NewVelaEngine()
	if *showVersion {
		fmt.Println(engine.GetVersion())
		return 0
	}

	emitter := newEmitter(os.Stdout)

	if *serviceMode {
		if err := runServiceMode(*assetDir, *memLimitMB, emitter); err != nil {
			emitter.log("error", "service mode failed: "+err.Error())
			return 1
		}
		return 0
	}

	configJSON, usedStdin, err := loadConfig(*configPath, os.Stdin)
	if err != nil {
		if *measureDelay || *measureDelayAwg {
			emitter.emit(delayResult{OK: false, RttMs: -1, Error: redactSecrets(err.Error())})
		} else {
			emitter.state("error", *mode, *protocol, "", err.Error())
		}
		return 2
	}

	if !json.Valid([]byte(configJSON)) {
		msg := "config payload is not valid JSON"
		if *measureDelay || *measureDelayAwg {
			emitter.emit(delayResult{OK: false, RttMs: -1, Error: msg})
		} else {
			emitter.state("error", *mode, *protocol, "", msg)
		}
		return 2
	}

	if *measureDelayAwg {
		engine.InitEnvForDelay(*assetDir, int32(*memLimitMB))
		rtt := engine.MeasureDelayAmneziaWG(configJSON, int32(*timeoutMs))
		if rtt < 0 {
			emitter.emit(delayResult{OK: false, RttMs: -1, Error: "awg handshake probe failed or timed out"})
			return 1
		}
		emitter.emit(delayResult{OK: true, RttMs: rtt})
		return 0
	}

	if *measureDelay {
		cleanCfg, _, cErr := stripDesktopMetadata(configJSON)
		if cErr != nil {
			emitter.emit(delayResult{OK: false, RttMs: -1, Error: redactSecrets(cErr.Error())})
			return 2
		}
		engine.InitEnvForDelay(*assetDir, int32(*memLimitMB))
		rtt := engine.MeasureDelay(cleanCfg, *testURL, int32(*timeoutMs))
		if rtt < 0 {
			emitter.emit(delayResult{OK: false, RttMs: -1, Error: "probe failed or timed out"})
			return 1
		}
		emitter.emit(delayResult{OK: true, RttMs: rtt})
		return 0
	}

	emitter.state("starting", *mode, *protocol, engine.GetVersion(), "")
	sess, version, err := startSession(*mode, *protocol, configJSON, *assetDir, *memLimitMB, emitter)
	if err != nil {
		emitter.log("error", "failed to start engine: "+err.Error())
		emitter.state("error", *mode, *protocol, version, err.Error())
		return 1
	}

	emitter.log("info", fmt.Sprintf("started %s (mode=%s, protocol=%s)", version, *mode, *protocol))
	emitter.state("running", *mode, *protocol, version, "")

	var stopStats atomic.Bool
	if *statsInterval > 0 {
		tracker := &statsTracker{}
		go func() {
			ticker := time.NewTicker(*statsInterval)
			defer ticker.Stop()
			for range ticker.C {
				if stopStats.Load() {
					return
				}
				rx, tx := sess.Stats()
				rxBps, txBps := tracker.update(rx, tx, time.Now())
				emitter.stats(rx, tx, rxBps, txBps)
			}
		}()
	}

	sigCh := make(chan os.Signal, 2)
	signal.Notify(sigCh, os.Interrupt, syscall.SIGTERM)
	defer signal.Stop(sigCh)

	stdinClosed := make(chan struct{}, 1)
	if !usedStdin {
		watchStdinEOF(stdinClosed)
	}

	reason := "signal"
	select {
	case sig := <-sigCh:
		reason = "signal " + sig.String()
	case <-stdinClosed:
		reason = "stdin closed"
	}

	stopStats.Store(true)
	emitter.log("info", "stopping daemon ("+reason+")")
	if err := sess.Stop(); err != nil {
		emitter.log("warning", "stop error: "+err.Error())
	}
	emitter.state("stopped", *mode, *protocol, version, "")
	return 0
}

func main() {
	os.Exit(run())
}
