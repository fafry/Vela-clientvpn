package main

import (
	"bufio"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/netip"
	"strings"
	"sync"
	"time"

	velatun "vela-tun-core"
)

const (
	serviceName     = "VelaVpnService"
	windowsPipePath = `\\.\pipe\vela-vpn-service`
	linuxSocketPath = "/run/vela-vpn/service.sock"
)

// ipcRequest represents a single line-delimited JSON-RPC command sent to the service.
type ipcRequest struct {
	ID         string   `json:"id,omitempty"`
	Method     string   `json:"method"`
	Mode       string   `json:"mode,omitempty"`
	Protocol   string   `json:"protocol,omitempty"`
	Config     string   `json:"config,omitempty"`
	KillSwitch bool     `json:"killSwitch,omitempty"`
	ServerIPs  []string `json:"serverIps,omitempty"`
}

// ipcResponse represents a single line-delimited JSON-RPC response from the service.
type ipcResponse struct {
	ID                string `json:"id,omitempty"`
	OK                bool   `json:"ok"`
	Error             string `json:"error,omitempty"`
	Version           string `json:"version,omitempty"`
	Running           bool   `json:"running"`
	Mode              string `json:"mode,omitempty"`
	Protocol          string `json:"protocol,omitempty"`
	KillSwitchApplied bool   `json:"killSwitchApplied,omitempty"`
	RxBytes           uint64 `json:"rxBytes,omitempty"`
	TxBytes           uint64 `json:"txBytes,omitempty"`
	RxBps             uint64 `json:"rxBps,omitempty"`
	TxBps             uint64 `json:"txBps,omitempty"`
}

type bypassReporter interface {
	BypassIPs() []netip.Addr
}

type serviceController struct {
	opMu       sync.Mutex // serializes start/stop lifecycle transitions
	mu         sync.Mutex
	session    activeSession
	mode       string
	protocol   string
	version    string
	assetDir   string
	memLimitMB int
	tracker    statsTracker
	emitter    *jsonEmitter
	ks         *daemonKillSwitch
	starter    func(mode, protocol, configJSON, assetDir string, memLimitMB int, emitter *jsonEmitter) (activeSession, string, error)
}

func newServiceController(assetDir string, memLimitMB int, emitter *jsonEmitter) *serviceController {
	return &serviceController{
		version:    velatun.NewVelaEngine().GetVersion(),
		assetDir:   assetDir,
		memLimitMB: memLimitMB,
		emitter:    emitter,
		ks:         newDaemonKillSwitch(),
		starter:    startSession,
	}
}

func validateIPCStart(req *ipcRequest) error {
	if len(req.Config) == 0 {
		return errors.New("missing config payload")
	}
	if len(req.Config) > maxIPCConfigSize {
		return fmt.Errorf("config exceeds max IPC limit (%d bytes)", maxIPCConfigSize)
	}
	if !json.Valid([]byte(req.Config)) {
		return errors.New("config is not valid JSON")
	}
	mode := strings.ToLower(strings.TrimSpace(req.Mode))
	if mode != "" && mode != "proxy" && mode != "tun" {
		return fmt.Errorf("unsupported mode %q", mode)
	}
	proto := strings.ToLower(strings.TrimSpace(req.Protocol))
	if proto != "" && proto != "xray" && proto != "amneziawg" && proto != "awg" {
		return fmt.Errorf("unsupported protocol %q", proto)
	}
	// Reject log.access / log.error file paths in privileged IPC configs (blocks arbitrary file writes as SYSTEM/root).
	var top struct {
		Log struct {
			Access string `json:"access"`
			Error  string `json:"error"`
		} `json:"log"`
	}
	if err := json.Unmarshal([]byte(req.Config), &top); err == nil {
		if a := strings.TrimSpace(top.Log.Access); a != "" && !strings.EqualFold(a, "none") {
			return errors.New("log.access file path is forbidden in IPC mode")
		}
		if e := strings.TrimSpace(top.Log.Error); e != "" && !strings.EqualFold(e, "none") {
			return errors.New("log.error file path is forbidden in IPC mode")
		}
	}
	return nil
}

func (c *serviceController) handleRequest(req ipcRequest) ipcResponse {
	resp := ipcResponse{ID: req.ID}
	method := strings.ToLower(strings.TrimSpace(req.Method))

	switch method {
	case "version":
		resp.OK = true
		resp.Version = c.version
		return resp

	case "status":
		c.mu.Lock()
		running := c.session != nil
		mode := c.mode
		proto := c.protocol
		c.mu.Unlock()
		resp.OK = true
		resp.Version = c.version
		resp.Running = running
		resp.Mode = mode
		resp.Protocol = proto
		return resp

	case "stats":
		c.mu.Lock()
		sess := c.session
		c.mu.Unlock()
		resp.OK = true
		if sess != nil {
			rx, tx := sess.Stats()
			rxBps, txBps := c.tracker.update(rx, tx, time.Now())
			resp.Running = true
			resp.RxBytes = rx
			resp.TxBytes = tx
			resp.RxBps = rxBps
			resp.TxBps = txBps
		}
		return resp

	case "start":
		if err := validateIPCStart(&req); err != nil {
			resp.Error = redactSecrets(err.Error())
			return resp
		}
		mode := strings.ToLower(strings.TrimSpace(req.Mode))
		if mode == "" {
			mode = "tun"
		}
		proto := strings.ToLower(strings.TrimSpace(req.Protocol))
		if proto == "" {
			proto = "xray"
		}

		c.opMu.Lock()
		defer c.opMu.Unlock()

		c.stopActiveUnlocked()

		startFn := c.starter
		if startFn == nil {
			startFn = startSession
		}
		sess, version, err := startFn(mode, proto, req.Config, c.assetDir, c.memLimitMB, c.emitter)
		if err != nil {
			resp.Error = redactSecrets(err.Error())
			return resp
		}

		c.mu.Lock()
		c.session = sess
		c.mode = mode
		c.protocol = proto
		c.version = version
		c.tracker = statsTracker{}
		c.mu.Unlock()

		resp.OK = true
		resp.Running = true
		resp.Mode = mode
		resp.Protocol = proto
		resp.Version = version
		if req.KillSwitch && mode == "tun" && c.ks != nil {
			var ips []netip.Addr
			if br, ok := sess.(bypassReporter); ok {
				ips = br.BypassIPs()
			}
			// Never accept client-supplied serverIps (prevents arbitrary firewall allowlists).
			if ksErr := c.ks.Enable(ips); ksErr != nil {
				c.emitter.log("warning", "kill switch enable failed: "+redactSecrets(ksErr.Error()))
			} else {
				resp.KillSwitchApplied = true
				c.emitter.log("info", "Kill Switch enabled by privileged service")
			}
		}
		return resp

	case "killswitch_enable":
		c.opMu.Lock()
		defer c.opMu.Unlock()
		c.mu.Lock()
		sess := c.session
		mode := c.mode
		c.mu.Unlock()
		if sess == nil || mode != "tun" {
			resp.Error = "kill switch requires an active TUN session"
			return resp
		}
		var ips []netip.Addr
		if br, ok := sess.(bypassReporter); ok {
			ips = append(ips, br.BypassIPs()...)
		}
		if c.ks == nil {
			resp.Error = "kill switch controller unavailable"
			return resp
		}
		if err := c.ks.Enable(ips); err != nil {
			resp.Error = redactSecrets(err.Error())
			return resp
		}
		resp.OK = true
		resp.KillSwitchApplied = true
		return resp

	case "killswitch_disable":
		c.opMu.Lock()
		defer c.opMu.Unlock()
		if c.ks != nil {
			if err := c.ks.Disable(); err != nil {
				resp.Error = redactSecrets(err.Error())
				return resp
			}
		}
		resp.OK = true
		return resp

	case "stop":
		c.stopActive()
		resp.OK = true
		resp.Running = false
		return resp

	default:
		resp.Error = fmt.Sprintf("unknown method %q", method)
		return resp
	}
}

func (c *serviceController) stopActive() {
	c.opMu.Lock()
	defer c.opMu.Unlock()
	c.stopActiveUnlocked()
}

func (c *serviceController) stopActiveUnlocked() {
	c.mu.Lock()
	sess := c.session
	c.session = nil
	c.mode = ""
	c.protocol = ""
	c.mu.Unlock()
	if sess != nil {
		_ = sess.Stop()
	}
	// Restore firewall only after the tunnel session has stopped to avoid teardown leaks.
	if c.ks != nil {
		if err := c.ks.Disable(); err != nil && c.emitter != nil {
			c.emitter.log("warning", "kill switch rollback failed: "+redactSecrets(err.Error()))
		}
	}
}

func isPeerAuthorized(uid, gid uint32, allowedGid int) bool {
	if uid == 0 {
		return true
	}
	if allowedGid >= 0 && gid == uint32(allowedGid) {
		return true
	}
	return false
}

func isPeerAuthorizedWithGroups(uid, gid uint32, allowedGid int, lookupGroups func(uid uint32) ([]string, error)) bool {
	if isPeerAuthorized(uid, gid, allowedGid) {
		return true
	}
	if allowedGid < 0 || lookupGroups == nil {
		return false
	}
	gids, err := lookupGroups(uid)
	if err != nil {
		return false
	}
	target := fmt.Sprintf("%d", allowedGid)
	for _, g := range gids {
		if g == target {
			return true
		}
	}
	return false
}

func serveIPCConnection(rw io.ReadWriter, ctrl *serviceController) {
	reader := bufio.NewReaderSize(io.LimitReader(rw, maxIPCConfigSize+4096), 64*1024)
	line, err := reader.ReadBytes('\n')
	if err != nil && len(line) == 0 {
		return
	}
	var req ipcRequest
	if uErr := json.Unmarshal(line, &req); uErr != nil {
		out, _ := json.Marshal(ipcResponse{OK: false, Error: "invalid JSON request"})
		_, _ = rw.Write(append(out, '\n'))
		return
	}
	resp := ctrl.handleRequest(req)
	out, mErr := json.Marshal(resp)
	if mErr != nil {
		return
	}
	_, _ = rw.Write(append(out, '\n'))
}
