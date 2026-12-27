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
	"syscall"
	"time"

	velatun "vela-tun-core"
)

const (
	maxConfigBytes   = 8 * 1024 * 1024 // 8 MiB safety cap
	defaultDelayURL  = "https://www.gstatic.com/generate_204"
	defaultTimeoutMs = 5000
	defaultMemMB     = 128
)

var (
	uuidPattern   = regexp.MustCompile(`(?i)\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b`)
	uriPattern    = regexp.MustCompile(`(?i)\b(?:vless|vmess|trojan|hysteria2|hy2|ss|ssr|wg|awg|wireguard)://\S+`)
	secretKVRe    = regexp.MustCompile(`(?i)(password|passwd|secret|private[_-]?key|preshared[_-]?key|token|auth|uuid|pbk|sid|obfs-password)\s*([:=])\s*["']?([^\s"',;&}]+)["']?`)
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
	Type    string `json:"type"`
	Ts      int64  `json:"ts"`
	State   string `json:"state"`
	Version string `json:"version,omitempty"`
	Error   string `json:"error,omitempty"`
}

// delayResult is emitted when running with --measure-delay.
type delayResult struct {
	OK    bool   `json:"ok"`
	RttMs int32  `json:"rttMs"`
	Error string `json:"error,omitempty"`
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

func (e *jsonEmitter) state(state, version, errMsg string) {
	e.emit(stateEvent{
		Type:    "state",
		Ts:      time.Now().UnixMilli(),
		State:   state,
		Version: version,
		Error:   redactSecrets(errMsg),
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
	s = secretKVRe.ReplaceAllString(s, "${1}${2}[REDACTED]")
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
		configPath   = flag.String("config", "", "Path to Xray JSON config file, or '-' to read from stdin")
		assetDir     = flag.String("asset-dir", "", "Optional directory with geoip/geosite assets")
		memLimitMB   = flag.Int("memory-limit-mb", defaultMemMB, "Go runtime soft memory limit in MiB")
		measureDelay = flag.Bool("measure-delay", false, "Probe delay through outbound and print JSON result")
		testURL      = flag.String("url", defaultDelayURL, "Probe URL used with --measure-delay")
		timeoutMs    = flag.Int("timeout-ms", defaultTimeoutMs, "Probe timeout in milliseconds for --measure-delay")
		showVersion  = flag.Bool("version", false, "Print embedded Xray-core + VelaTUN version and exit")
	)
	flag.Parse()

	engine := velatun.NewVelaEngine()
	if *showVersion {
		fmt.Println(engine.GetVersion())
		return 0
	}

	emitter := newEmitter(os.Stdout)

	configJSON, usedStdin, err := loadConfig(*configPath, os.Stdin)
	if err != nil {
		if *measureDelay {
			emitter.emit(delayResult{OK: false, RttMs: -1, Error: redactSecrets(err.Error())})
		} else {
			emitter.state("error", "", err.Error())
		}
		return 2
	}

	if !json.Valid([]byte(configJSON)) {
		msg := "config payload is not valid JSON"
		if *measureDelay {
			emitter.emit(delayResult{OK: false, RttMs: -1, Error: msg})
		} else {
			emitter.state("error", "", msg)
		}
		return 2
	}

	if *measureDelay {
		engine.InitEnvForDelay(*assetDir, int32(*memLimitMB))
		rtt := engine.MeasureDelay(configJSON, *testURL, int32(*timeoutMs))
		if rtt < 0 {
			emitter.emit(delayResult{OK: false, RttMs: -1, Error: "probe failed or timed out"})
			return 1
		}
		emitter.emit(delayResult{OK: true, RttMs: rtt})
		return 0
	}

	engine.InitRuntime(*assetDir, int32(*memLimitMB))
	cb := &desktopCallback{emitter: emitter}

	emitter.state("starting", engine.GetVersion(), "")
	if err := engine.StartProxyOnly(configJSON, cb); err != nil {
		emitter.log("error", "failed to start proxy engine: "+err.Error())
		emitter.state("error", engine.GetVersion(), err.Error())
		return 1
	}

	emitter.log("info", "started "+engine.GetVersion()+" (proxy-only)")
	emitter.state("running", engine.GetVersion(), "")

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

	emitter.log("info", "stopping daemon ("+reason+")")
	if err := engine.Stop(); err != nil {
		emitter.log("warning", "stop error: "+err.Error())
	}
	emitter.state("stopped", engine.GetVersion(), "")
	return 0
}

func main() {
	os.Exit(run())
}
