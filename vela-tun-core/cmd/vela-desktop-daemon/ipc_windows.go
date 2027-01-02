//go:build windows

package main

import (
	"fmt"
	"os"
	"os/signal"
	"path/filepath"
	"sync"
	"syscall"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/svc"
)

// Restrict pipe access to LocalSystem (SY), Administrators (BA), and Interactive Users (IU).
const (
	windowsPipeSDDL          = "D:P(A;;GA;;;SY)(A;;GA;;;BA)(A;;GRGW;;;IU)"
	maxWindowsIPCConcurrency = 16
	windowsIPCIOTimeoutMs    = 30000
	maxFirstPipeRetries      = 5
)

// configureWindowsServiceDllDir ensures wintun.dll is resolved strictly from
// the daemon executable directory (e.g. C:\ProgramData\VelaVPN\service\).
func configureWindowsServiceDllDir(emitter *jsonEmitter) {
	exePath, err := os.Executable()
	if err != nil {
		if emitter != nil {
			emitter.log("warning", "cannot resolve executable path: "+err.Error())
		}
		return
	}
	exeDir := filepath.Dir(exePath)
	if setErr := windows.SetDllDirectory(exeDir); setErr != nil && emitter != nil {
		emitter.log("warning", "SetDllDirectory failed: "+setErr.Error())
	}
	_ = os.Chdir(exeDir)
	if emitter != nil {
		wintunPath := filepath.Join(exeDir, "wintun.dll")
		if _, statErr := os.Stat(wintunPath); statErr == nil {
			emitter.log("info", "wintun.dll found in service directory")
		} else {
			emitter.log("warning", "wintun.dll not found next to service executable")
		}
	}
}

type pipeConn struct {
	h         windows.Handle
	stopEvent windows.Handle
}

func (p *pipeConn) waitOverlapped(ov *windows.Overlapped) (uint32, error) {
	events := [2]windows.Handle{p.stopEvent, ov.HEvent}
	res, err := windows.WaitForMultipleObjects(events[:], false, windowsIPCIOTimeoutMs)
	if err != nil {
		_ = windows.CancelIoEx(p.h, ov)
		var dummy uint32
		_ = windows.GetOverlappedResult(p.h, ov, &dummy, true)
		return 0, err
	}
	if res == windows.WAIT_OBJECT_0 || res == uint32(windows.WAIT_TIMEOUT) {
		_ = windows.CancelIoEx(p.h, ov)
		var dummy uint32
		_ = windows.GetOverlappedResult(p.h, ov, &dummy, true)
		if res == uint32(windows.WAIT_TIMEOUT) {
			return 0, fmt.Errorf("windows IPC pipe I/O timeout")
		}
		return 0, fmt.Errorf("windows IPC service stopping")
	}
	var n uint32
	if rErr := windows.GetOverlappedResult(p.h, ov, &n, false); rErr != nil {
		return 0, rErr
	}
	return n, nil
}

func (p *pipeConn) Read(b []byte) (int, error) {
	if len(b) == 0 {
		return 0, nil
	}
	ev, err := windows.CreateEvent(nil, 1, 0, nil)
	if err != nil {
		return 0, err
	}
	defer windows.CloseHandle(ev)

	ov := windows.Overlapped{HEvent: ev}
	var n uint32
	err = windows.ReadFile(p.h, b, &n, &ov)
	if err == windows.ERROR_IO_PENDING {
		n, err = p.waitOverlapped(&ov)
	}
	return int(n), err
}

func (p *pipeConn) Write(b []byte) (int, error) {
	if len(b) == 0 {
		return 0, nil
	}
	ev, err := windows.CreateEvent(nil, 1, 0, nil)
	if err != nil {
		return 0, err
	}
	defer windows.CloseHandle(ev)

	ov := windows.Overlapped{HEvent: ev}
	var n uint32
	err = windows.WriteFile(p.h, b, &n, &ov)
	if err == windows.ERROR_IO_PENDING {
		n, err = p.waitOverlapped(&ov)
	}
	return int(n), err
}

func createSecureNamedPipe(firstInstance bool) (windows.Handle, error) {
	namePtr, err := windows.UTF16PtrFromString(windowsPipePath)
	if err != nil {
		return 0, err
	}
	sd, err := windows.SecurityDescriptorFromString(windowsPipeSDDL)
	if err != nil {
		return 0, fmt.Errorf("parse pipe SDDL: %w", err)
	}
	sa := windows.SecurityAttributes{
		Length:             uint32(unsafe.Sizeof(windows.SecurityAttributes{})),
		SecurityDescriptor: sd,
		InheritHandle:      0,
	}
	openMode := uint32(windows.PIPE_ACCESS_DUPLEX | windows.FILE_FLAG_OVERLAPPED)
	if firstInstance {
		openMode |= windows.FILE_FLAG_FIRST_PIPE_INSTANCE
	}
	h, err := windows.CreateNamedPipe(
		namePtr,
		openMode,
		windows.PIPE_TYPE_BYTE|windows.PIPE_READMODE_BYTE|windows.PIPE_WAIT|windows.PIPE_REJECT_REMOTE_CLIENTS,
		windows.PIPE_UNLIMITED_INSTANCES,
		64*1024,
		maxIPCConfigSize+4096,
		0,
		&sa,
	)
	if err != nil {
		return 0, fmt.Errorf("CreateNamedPipe: %w", err)
	}
	return h, nil
}

func serveWindowsPipeLoop(stopCh <-chan struct{}, ctrl *serviceController, emitter *jsonEmitter) {
	emitter.log("info", "Windows IPC pipe listening on "+windowsPipePath)

	stopEvent, err := windows.CreateEvent(nil, 1, 0, nil)
	if err != nil {
		emitter.log("error", "CreateEvent(stop) failed: "+err.Error())
		ctrl.stopActive()
		return
	}
	defer windows.CloseHandle(stopEvent)

	connectEvent, err := windows.CreateEvent(nil, 1, 0, nil)
	if err != nil {
		emitter.log("error", "CreateEvent(connect) failed: "+err.Error())
		ctrl.stopActive()
		return
	}
	defer windows.CloseHandle(connectEvent)

	sem := make(chan struct{}, maxWindowsIPCConcurrency)
	var wg sync.WaitGroup
	loopDone := make(chan struct{})
	wg.Add(1)
	go func() {
		defer wg.Done()
		select {
		case <-stopCh:
			_ = windows.SetEvent(stopEvent)
		case <-loopDone:
		}
	}()
	defer func() {
		close(loopDone)
		_ = windows.SetEvent(stopEvent)
		wg.Wait()
	}()

	events := [2]windows.Handle{stopEvent, connectEvent}
	first := true
	firstFailures := 0
	for {
		select {
		case <-stopCh:
			ctrl.stopActive()
			return
		default:
		}

		h, err := createSecureNamedPipe(first)
		if err != nil {
			emitter.log("error", "pipe error: "+err.Error())
			if first {
				firstFailures++
				if firstFailures >= maxFirstPipeRetries {
					emitter.log("error", "giving up after repeated first-instance pipe conflicts")
					ctrl.stopActive()
					return
				}
				select {
				case <-stopCh:
					ctrl.stopActive()
					return
				case <-time.After(time.Second):
				}
			} else {
				select {
				case <-stopCh:
					ctrl.stopActive()
					return
				case <-time.After(500 * time.Millisecond):
				}
			}
			continue
		}
		first = false

		_ = windows.ResetEvent(connectEvent)
		ov := windows.Overlapped{HEvent: connectEvent}
		err = windows.ConnectNamedPipe(h, &ov)
		connected := false
		switch err {
		case nil, windows.ERROR_PIPE_CONNECTED:
			connected = true
		case windows.ERROR_IO_PENDING:
			waitRes, wErr := windows.WaitForMultipleObjects(events[:], false, windows.INFINITE)
			if wErr != nil {
				_ = windows.CancelIoEx(h, &ov)
				var dummy uint32
				_ = windows.GetOverlappedResult(h, &ov, &dummy, true)
				_ = windows.CloseHandle(h)
				continue
			}
			if waitRes == windows.WAIT_OBJECT_0 {
				// Stop signaled while waiting for a client.
				_ = windows.CancelIoEx(h, &ov)
				var dummy uint32
				_ = windows.GetOverlappedResult(h, &ov, &dummy, true)
				_ = windows.CloseHandle(h)
				ctrl.stopActive()
				return
			}
			if waitRes == windows.WAIT_OBJECT_0+1 {
				var dummy uint32
				if rErr := windows.GetOverlappedResult(h, &ov, &dummy, false); rErr == nil || rErr == windows.ERROR_PIPE_CONNECTED {
					connected = true
				}
			}
		default:
			_ = windows.CloseHandle(h)
			continue
		}
		if !connected {
			_ = windows.CloseHandle(h)
			continue
		}

		select {
		case sem <- struct{}{}:
			wg.Add(1)
			go func(handle windows.Handle) {
				defer func() {
					_ = windows.CloseHandle(handle)
					<-sem
					wg.Done()
				}()
				serveIPCConnection(&pipeConn{h: handle, stopEvent: stopEvent}, ctrl)
			}(h)
		default:
			emitter.log("warning", "Windows IPC concurrency limit reached; dropping connection")
			_ = windows.CloseHandle(h)
		}
	}
}

type velaWindowsService struct {
	ctrl    *serviceController
	emitter *jsonEmitter
}

func (s *velaWindowsService) Execute(args []string, r <-chan svc.ChangeRequest, status chan<- svc.Status) (bool, uint32) {
	const accepted = svc.AcceptStop | svc.AcceptShutdown
	status <- svc.Status{State: svc.StartPending, CheckPoint: 1, WaitHint: 5000}

	stopCh := make(chan struct{})
	doneCh := make(chan struct{})
	go func() {
		defer close(doneCh)
		serveWindowsPipeLoop(stopCh, s.ctrl, s.emitter)
	}()

	status <- svc.Status{State: svc.Running, Accepts: accepted}

	for {
		select {
		case <-doneCh:
			status <- svc.Status{State: svc.StopPending}
			s.ctrl.stopActive()
			status <- svc.Status{State: svc.Stopped}
			return true, 1
		case req, ok := <-r:
			if !ok {
				close(stopCh)
				<-doneCh
				s.ctrl.stopActive()
				status <- svc.Status{State: svc.Stopped}
				return false, 0
			}
			switch req.Cmd {
			case svc.Interrogate:
				status <- req.CurrentStatus
			case svc.Stop, svc.Shutdown:
				status <- svc.Status{State: svc.StopPending}
				close(stopCh)
				<-doneCh
				s.ctrl.stopActive()
				status <- svc.Status{State: svc.Stopped}
				return false, 0
			}
		}
	}
}

func runServiceMode(assetDir string, memLimitMB int, emitter *jsonEmitter) error {
	configureWindowsServiceDllDir(emitter)
	ctrl := newServiceController(assetDir, memLimitMB, emitter)
	if ctrl.ks != nil {
		if rErr := ctrl.ks.Disable(); rErr != nil {
			emitter.log("warning", "stale kill switch recovery failed: "+redactSecrets(rErr.Error()))
		}
	}

	isSvc, err := svc.IsWindowsService()
	if err == nil && isSvc {
		return svc.Run(serviceName, &velaWindowsService{ctrl: ctrl, emitter: emitter})
	}

	stopCh := make(chan struct{})
	var stopOnce sync.Once
	sigCh := make(chan os.Signal, 2)
	signal.Notify(sigCh, os.Interrupt, syscall.SIGTERM)
	defer signal.Stop(sigCh)

	go func() {
		<-sigCh
		stopOnce.Do(func() { close(stopCh) })
	}()

	serveWindowsPipeLoop(stopCh, ctrl, emitter)
	stopOnce.Do(func() { close(stopCh) })
	return nil
}
