package velatun

import (
	"context"
	"errors"
	"fmt"
	"os"
	"runtime/debug"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	_ "github.com/xtls/xray-core/main/distro/all"

	awgconn "github.com/amnezia-vpn/amneziawg-go/conn"
	awgdevice "github.com/amnezia-vpn/amneziawg-go/device"
	awgtun "github.com/amnezia-vpn/amneziawg-go/tun"
	tun "github.com/sagernet/sing-tun"
	commonlog "github.com/xtls/xray-core/common/log"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/transport/internet"
)

// PlatformCallback bridges Go tunnel events back into Android (VpnService.protect, logs, Live Connections).
type PlatformCallback interface {
	Protect(fd int32) bool
	OnLog(level string, message string)
	OnConnectionEvent(network string, target string, outbound string)
}

type callbackBox struct {
	cb PlatformCallback
}

var (
	globalControllersOnce sync.Once
	globalEnvMu           sync.Mutex
	lastAssetDir          string
	delayMemoryApplied    bool
	startInstanceMu       sync.Mutex
	activeEngineMu        sync.Mutex
	activeEngine          atomic.Pointer[VelaEngine]
)

func claimActiveEngine(e *VelaEngine) error {
	activeEngineMu.Lock()
	defer activeEngineMu.Unlock()
	prev := activeEngine.Load()
	if prev != nil && prev != e && (prev.isRunning() || prev.isStarting()) {
		return errors.New("velatun: another engine instance is already running")
	}
	e.mu.Lock()
	e.starting = true
	e.mu.Unlock()
	activeEngine.Store(e)
	return nil
}

func releaseActiveEngine(e *VelaEngine) {
	activeEngineMu.Lock()
	defer activeEngineMu.Unlock()
	e.mu.Lock()
	e.starting = false
	e.mu.Unlock()
	activeEngine.CompareAndSwap(e, nil)
}

func (e *VelaEngine) isStarting() bool {
	if e == nil {
		return false
	}
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.starting
}

// VelaEngine owns an in-process Xray-core instance bound directly to a sing-tun stack.
type VelaEngine struct {
	mu          sync.Mutex
	lifecycleMu sync.Mutex // serializes Start/Stop across goroutines and threads
	callback    atomic.Value // *callbackBox

	instance       *core.Instance
	nativeTun      tun.Tun
	tunStack       tun.Stack
	awgDevice      *awgdevice.Device
	awgTun         awgtun.Device
	awgBind        awgconn.Bind
	awgMode        bool
	awgEndpoint    string
	awgPeerPubHex  string
	awgResolvedEP  string
	awgStatsAtNano atomic.Int64
	awgStatsGen    atomic.Uint64
	cancel         context.CancelFunc
	starting       bool
	running        bool

	// Separate hot atomic counters onto distinct 64-byte cache lines to prevent
	// false sharing across ARM64 big.LITTLE cores during full-duplex transfers.
	uplink    atomic.Uint64
	_         [56]byte
	downlink  atomic.Uint64
	_         [56]byte
	blockIpv6 atomic.Bool

	throttler *eventThrottler
}

// NewVelaEngine creates an engine ready for InitRuntime and Start.
func NewVelaEngine() *VelaEngine {
	return &VelaEngine{
		throttler: newEventThrottler(),
	}
}

// SetCallback stores the platform callback safely (nil-safe).
func (e *VelaEngine) SetCallback(callback PlatformCallback) {
	if e == nil {
		return
	}
	e.callback.Store(&callbackBox{cb: callback})
}

func (e *VelaEngine) getCallback() PlatformCallback {
	if e == nil {
		return nil
	}
	if box, ok := e.callback.Load().(*callbackBox); ok && box != nil {
		return box.cb
	}
	return nil
}

func activeCallback() PlatformCallback {
	if e := activeEngine.Load(); e != nil {
		return e.getCallback()
	}
	return nil
}

func (e *VelaEngine) emitConnEvent(network string, target string, outbound string) {
	cb := e.getCallback()
	if cb == nil || e.throttler == nil || !e.throttler.allow(network+"|"+target) {
		return
	}
	cb.OnConnectionEvent(network, target, outbound)
}

// SetBlockIpv6 configures whether IPv6 packets trapped in TUN are immediately rejected (used in IPv4-only mode).
func (e *VelaEngine) SetBlockIpv6(block bool) {
	if e == nil {
		return
	}
	e.blockIpv6.Store(block)
}

// ResetNetwork resets the active stack or rebinds AmneziaWG UDP sockets
// (e.g. on Wi-Fi <-> LTE handoff).
func (e *VelaEngine) ResetNetwork() {
	if e == nil {
		return
	}
	e.lifecycleMu.Lock()
	defer e.lifecycleMu.Unlock()

	e.mu.Lock()
	stack := e.tunStack
	awgDev := e.awgDevice
	isAwg := e.awgMode
	awgEp := e.awgEndpoint
	awgPubHex := e.awgPeerPubHex
	awgResolved := e.awgResolvedEP
	running := e.running
	e.mu.Unlock()

	if !running {
		return
	}
	if isAwg && awgDev != nil {
		// Re-resolve hostname endpoints on Wi-Fi <-> LTE or IPv4 <-> NAT64 handoff
		// so AmneziaWG does not stay pinned to a stale IP address.
		if awgEp != "" && awgPubHex != "" && isHostnameEndpoint(awgEp) {
			rCtx, rCancel := context.WithTimeout(context.Background(), 2*time.Second)
			if newEp, rErr := resolveEndpointIP(rCtx, awgEp); rErr == nil && newEp != "" && newEp != awgResolved {
				if ipcErr := awgDev.IpcSet(fmt.Sprintf("public_key=%s\nendpoint=%s\n", awgPubHex, newEp)); ipcErr == nil {
					e.mu.Lock()
					if e.awgDevice == awgDev {
						e.awgResolvedEP = newEp
					}
					e.mu.Unlock()
					if cb := e.getCallback(); cb != nil {
						cb.OnLog("info", "velatun/awg: endpoint IP refreshed on network change")
					}
				}
			}
			rCancel()
		}

		bindErr := awgDev.BindUpdate()
		if bindErr != nil {
			// Retry once after a brief settle delay for transient Android handoff errors.
			time.Sleep(150 * time.Millisecond)
			bindErr = awgDev.BindUpdate()
		}
		if bindErr != nil {
			if cb := e.getCallback(); cb != nil {
				cb.OnLog("warning", fmt.Sprintf("velatun/awg: BindUpdate warning: %v", bindErr))
			}
		}
		awgDev.SendKeepalivesToPeersWithCurrentKeypair()
		if cb := e.getCallback(); cb != nil {
			cb.OnLog("info", "velatun/awg: ResetNetwork completed")
		}
		return
	}
	if stack != nil {
		stack.ResetNetwork()
		if cb := e.getCallback(); cb != nil {
			cb.OnLog("info", "velatun: ResetNetwork completed")
		}
	}
}

// isRunning reports whether this engine currently owns a live Xray instance/TUN stack.
func (e *VelaEngine) isRunning() bool {
	if e == nil {
		return false
	}
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.running
}

// Memory limit bounds (in MiB) applied via debug.SetMemoryLimit to the entire
// Go runtime inside the :xray process (Xray-core + gVisor + sing-tun).
const (
	minGoMemoryLimitMB int32 = 96
	maxGoMemoryLimitMB int32 = 256
)

func resolveGoGCPercent(memoryLimitMB int32) int {
	switch {
	case memoryLimitMB <= minGoMemoryLimitMB:
		return 50
	case memoryLimitMB <= 128:
		return 75
	default:
		return 100
	}
}

func clampGoMemoryLimitMB(memoryLimitMB int32) int32 {
	if memoryLimitMB <= 0 {
		return minGoMemoryLimitMB
	}
	if memoryLimitMB < minGoMemoryLimitMB {
		return minGoMemoryLimitMB
	}
	if memoryLimitMB > maxGoMemoryLimitMB {
		return maxGoMemoryLimitMB
	}
	return memoryLimitMB
}

// InitEnvForDelay configures xray.location.asset, Go GC/memory limits, and global
// socket protection controllers WITHOUT claiming activeEngine or clobbering a
// running tunnel's memory limit / asset directory.
//
// NOTE: debug.SetMemoryLimit is process-global and governs the entire Go runtime
// in the :xray process (Xray-core + gVisor + sing-tun), not just this engine.
func (e *VelaEngine) InitEnvForDelay(assetDir string, memoryLimitMB int32) {
	e.initEnv(assetDir, memoryLimitMB, false)
}

func (e *VelaEngine) initEnv(assetDir string, memoryLimitMB int32, force bool) {
	runningOther := func() bool {
		prev := activeEngine.Load()
		return prev != nil && prev.isRunning() && prev != e
	}()

	globalEnvMu.Lock()
	if dir := strings.TrimSpace(assetDir); dir != "" && dir != lastAssetDir && (force || !runningOther) {
		_ = os.Setenv("xray.location.asset", dir)
		_ = os.Setenv("xray.location.cert", dir)
		lastAssetDir = dir
	}

	if force || (!delayMemoryApplied && !runningOther) {
		memMB := clampGoMemoryLimitMB(memoryLimitMB)
		debug.SetMemoryLimit(int64(memMB) * 1024 * 1024)
		debug.SetGCPercent(resolveGoGCPercent(memMB))
		delayMemoryApplied = true
	}
	globalEnvMu.Unlock()

	globalControllersOnce.Do(func() {
		_ = internet.RegisterDialerController(func(network, address string, conn syscall.RawConn) error {
			return protectSocketController("dial", network, address, conn)
		})

		_ = internet.RegisterListenerController(func(network, address string, conn syscall.RawConn) error {
			return protectSocketController("listener", network, address, conn)
		})

		commonlog.RegisterHandler(&xrayLogHandler{})
	})
}

func protectSocketController(role, network, address string, conn syscall.RawConn) error {
	cb := activeCallback()
	if cb == nil {
		return nil
	}
	protectOk := true
	if err := conn.Control(func(fd uintptr) {
		if !cb.Protect(int32(fd)) {
			protectOk = false
		}
	}); err != nil {
		return err
	}
	if !protectOk {
		cb.OnLog("warning", fmt.Sprintf("velatun: VpnService.protect failed for %s %s %s", role, network, address))
		return fmt.Errorf("velatun: VpnService.protect failed for %s %s %s", role, network, address)
	}
	return nil
}

// InitRuntime configures xray.location.asset, Go GC/memory limits, socket protection, and log forwarding.
// It claims activeEngine only if no other engine is currently running.
func (e *VelaEngine) InitRuntime(assetDir string, memoryLimitMB int32) {
	prev := activeEngine.Load()
	force := prev == nil || prev == e || !prev.isRunning()
	e.initEnv(assetDir, memoryLimitMB, force)

	if force {
		activeEngine.Store(e)
	}
}

type xrayLogHandler struct{}

func (h *xrayLogHandler) Handle(msg commonlog.Message) {
	if msg == nil {
		return
	}
	// Intercept AccessMessage emitted synchronously at the end of Xray's
	// routedDispatch (after sniffing and router.PickRoute complete).
	// Pop once via LoadAndDelete so Live Connections gets the real outbound tag
	// and sniffed domain with zero per-packet hooks or races, and avoid
	// forwarding high-frequency per-connection access lines over JNI.
	if am, ok := msg.(*commonlog.AccessMessage); ok {
		if v, loaded := pendingRoutes.LoadAndDelete(am); loaded {
			if pr, ok := v.(*pendingRoute); ok && pr != nil && pr.engine != nil {
				target, out := resolveConnEvent(pr.outbound, pr.fallbackTarget, am.Detour)
				pr.engine.emitConnEvent(pr.network, target, out)
			}
		}
		return
	}

	// Fast path for GeneralMessage: skip debug formatting/allocations and JNI calls.
	if gm, ok := msg.(*commonlog.GeneralMessage); ok {
		if gm.Severity == commonlog.Severity_Debug {
			return
		}
		cb := activeCallback()
		if cb == nil {
			return
		}
		text := strings.TrimSpace(gm.String())
		if text == "" {
			return
		}
		level := "info"
		switch gm.Severity {
		case commonlog.Severity_Error:
			level = "error"
		case commonlog.Severity_Warning:
			level = "warning"
		}
		cb.OnLog(level, text)
		return
	}

	cb := activeCallback()
	if cb == nil {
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
	cb.OnLog(level, text)
}

// Start boots Xray-core from configJson and binds sing-tun directly onto tunFd.
func (e *VelaEngine) Start(
	configJson string,
	tunFd int32,
	mtu int32,
	tunAddress string,
	stackMode string,
	callback PlatformCallback,
) error {
	e.SetCallback(callback)

	// Serialize Start/Stop so concurrent callers cannot interleave teardown.
	e.lifecycleMu.Lock()
	defer e.lifecycleMu.Unlock()

	if err := e.stopLocked(); err != nil {
		teardownErr := fmt.Errorf("velatun: teardown before start failed: %w", err)
		if cb := e.getCallback(); cb != nil {
			cb.OnLog("error", teardownErr.Error())
		}
		return teardownErr
	}

	if strings.TrimSpace(configJson) == "" {
		return errors.New("velatun: config json is empty")
	}
	if tunFd < 0 {
		return fmt.Errorf("velatun: invalid tun fd %d", tunFd)
	}

	ctx, cancel := context.WithCancel(context.Background())

	// Claim activeEngine right before StartInstance so dialer controller protects startup sockets,
	// without ever clobbering a different already-running engine.
	if err := claimActiveEngine(e); err != nil {
		cancel()
		return err
	}

	startInstanceMu.Lock()
	instance, err := core.StartInstance("json", []byte(configJson))
	// core.StartInstance replaces the global Xray log handler even if startup fails later;
	// always re-register ours so an active tunnel never loses Live Connections/logging.
	commonlog.RegisterHandler(&xrayLogHandler{})
	startInstanceMu.Unlock()
	if err != nil {
		cancel()
		releaseActiveEngine(e)
		return fmt.Errorf("velatun: start xray instance: %w", err)
	}

	e.mu.Lock()
	e.instance = instance
	e.uplink.Store(0)
	e.downlink.Store(0)
	e.mu.Unlock()

	stack, native, err := openTunAndStack(ctx, tunFd, mtu, tunAddress, stackMode, &tunHandler{engine: e})
	if err != nil {
		e.mu.Lock()
		e.instance = nil
		e.mu.Unlock()
		_ = instance.Close()
		cancel()
		releaseActiveEngine(e)
		return err
	}

	e.mu.Lock()
	e.nativeTun = native
	e.tunStack = stack
	e.cancel = cancel
	e.starting = false
	e.running = true
	e.mu.Unlock()

	return nil
}

// StartProxyOnly boots Xray-core from configJson without opening a TUN interface.
// Used for TunnelMode.PROXY_ONLY where only local SOCKS5/HTTP inbounds are active.
func (e *VelaEngine) StartProxyOnly(
	configJson string,
	callback PlatformCallback,
) error {
	e.SetCallback(callback)

	e.lifecycleMu.Lock()
	defer e.lifecycleMu.Unlock()

	if err := e.stopLocked(); err != nil {
		teardownErr := fmt.Errorf("velatun: teardown before proxy-only start failed: %w", err)
		if cb := e.getCallback(); cb != nil {
			cb.OnLog("error", teardownErr.Error())
		}
		return teardownErr
	}

	if strings.TrimSpace(configJson) == "" {
		return errors.New("velatun: config json is empty")
	}

	if err := claimActiveEngine(e); err != nil {
		return err
	}

	startInstanceMu.Lock()
	instance, err := core.StartInstance("json", []byte(configJson))
	commonlog.RegisterHandler(&xrayLogHandler{})
	startInstanceMu.Unlock()
	if err != nil {
		releaseActiveEngine(e)
		return fmt.Errorf("velatun: start proxy-only xray instance: %w", err)
	}

	e.mu.Lock()
	e.instance = instance
	e.nativeTun = nil
	e.tunStack = nil
	e.cancel = nil
	e.uplink.Store(0)
	e.downlink.Store(0)
	e.starting = false
	e.running = true
	e.mu.Unlock()

	return nil
}

// Stop closes the TUN stack, native descriptor, and Xray instance idempotently.
func (e *VelaEngine) Stop() error {
	e.lifecycleMu.Lock()
	defer e.lifecycleMu.Unlock()
	return e.stopLocked()
}

// stopLocked performs teardown. Caller must hold lifecycleMu.
func (e *VelaEngine) stopLocked() error {
	e.mu.Lock()
	if e.instance == nil && e.tunStack == nil && e.nativeTun == nil && e.awgDevice == nil && e.awgTun == nil && !e.running {
		e.mu.Unlock()
		awgActive.CompareAndSwap(e, nil)
		releaseActiveEngine(e)
		return nil
	}
	cancel := e.cancel
	stack := e.tunStack
	native := e.nativeTun
	inst := e.instance
	awgDev := e.awgDevice
	awgTunDev := e.awgTun
	e.cancel = nil
	e.tunStack = nil
	e.nativeTun = nil
	e.instance = nil
	e.awgDevice = nil
	e.awgTun = nil
	e.awgBind = nil
	e.awgMode = false
	e.awgEndpoint = ""
	e.awgPeerPubHex = ""
	e.awgResolvedEP = ""
	e.running = false
	e.mu.Unlock()

	if cancel != nil {
		cancel()
	}

	var errs []error
	logCloseErr := func(err error) {
		if cb := e.getCallback(); cb != nil {
			cb.OnLog("error", "velatun: "+err.Error())
		}
	}
	if awgDev != nil {
		// Device.Close() also closes the attached awgTun device and its dup'd fd.
		awgDev.Close()
	} else if awgTunDev != nil {
		if err := awgTunDev.Close(); err != nil {
			wrapped := fmt.Errorf("close awg tun: %w", err)
			errs = append(errs, wrapped)
			logCloseErr(wrapped)
		}
	}
	if stack != nil {
		if err := stack.Close(); err != nil {
			wrapped := fmt.Errorf("close tun stack: %w", err)
			errs = append(errs, wrapped)
			logCloseErr(wrapped)
		}
	}
	if native != nil {
		if err := native.Close(); err != nil {
			wrapped := fmt.Errorf("close native tun: %w", err)
			errs = append(errs, wrapped)
			logCloseErr(wrapped)
		}
	}
	if inst != nil {
		if err := inst.Close(); err != nil {
			wrapped := fmt.Errorf("close xray instance: %w", err)
			errs = append(errs, wrapped)
			logCloseErr(wrapped)
		}
	}

	// A stopped engine must not stay the active one for global controllers.
	awgActive.CompareAndSwap(e, nil)
	releaseActiveEngine(e)

	return errors.Join(errs...)
}

func (e *VelaEngine) getInstance() *core.Instance {
	if e == nil {
		return nil
	}
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.instance
}

// GetUplinkBytes returns uploaded byte count since Start.
func (e *VelaEngine) GetUplinkBytes() int64 {
	if e == nil {
		return 0
	}
	e.refreshAwgStatsLockedOrCached()
	return int64(e.uplink.Load())
}

// GetDownlinkBytes returns downloaded byte count since Start.
func (e *VelaEngine) GetDownlinkBytes() int64 {
	if e == nil {
		return 0
	}
	e.refreshAwgStatsLockedOrCached()
	return int64(e.downlink.Load())
}

// MeasureDelay probes testUrl through a throwaway Xray outbound without opening TUN.
func (e *VelaEngine) MeasureDelay(configJson string, testUrl string, timeoutMs int32) int32 {
	if e == nil {
		return -1
	}
	return measureDelayWithConfig(configJson, testUrl, timeoutMs)
}

// GetVersion returns the embedded Xray-core and VelaTUN version tag.
func (e *VelaEngine) GetVersion() string {
	return "Xray-core " + core.Version() + " + VelaTUN"
}
