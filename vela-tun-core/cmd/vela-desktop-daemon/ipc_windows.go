//go:build windows

package main

import (
	"fmt"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/svc"
)

// Restrict pipe access to LocalSystem (SY), Administrators (BA), and Interactive Users (IU).
const windowsPipeSDDL = "D:P(A;;GA;;;SY)(A;;GA;;;BA)(A;;GRGW;;;IU)"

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
	h windows.Handle
}

func (p *pipeConn) Read(b []byte) (int, error) {
	var n uint32
	err := windows.ReadFile(p.h, b, &n, nil)
	return int(n), err
}

func (p *pipeConn) Write(b []byte) (int, error) {
	var n uint32
	err := windows.WriteFile(p.h, b, &n, nil)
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
	openMode := uint32(windows.PIPE_ACCESS_DUPLEX)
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
	first := true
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
				// Fail loudly or back off if another process squatted the pipe name.
				time.Sleep(time.Second)
			} else {
				time.Sleep(500 * time.Millisecond)
			}
			continue
		}
		first = false

		err = windows.ConnectNamedPipe(h, nil)
		if err != nil && err != windows.ERROR_PIPE_CONNECTED {
			_ = windows.CloseHandle(h)
			continue
		}

		go func(handle windows.Handle) {
			defer func() {
				_ = windows.FlushFileBuffers(handle)
				_ = windows.DisconnectNamedPipe(handle)
				_ = windows.CloseHandle(handle)
			}()
			serveIPCConnection(&pipeConn{h: handle}, ctrl)
		}(h)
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
	go serveWindowsPipeLoop(stopCh, s.ctrl, s.emitter)

	status <- svc.Status{State: svc.Running, Accepts: accepted}

	for req := range r {
		switch req.Cmd {
		case svc.Interrogate:
			status <- req.CurrentStatus
		case svc.Stop, svc.Shutdown:
			status <- svc.Status{State: svc.StopPending}
			close(stopCh)
			s.ctrl.stopActive()
			status <- svc.Status{State: svc.Stopped}
			return false, 0
		}
	}
	return false, 0
}

func runServiceMode(assetDir string, memLimitMB int, emitter *jsonEmitter) error {
	configureWindowsServiceDllDir(emitter)
	ctrl := newServiceController(assetDir, memLimitMB, emitter)

	isSvc, err := svc.IsWindowsService()
	if err == nil && isSvc {
		return svc.Run(serviceName, &velaWindowsService{ctrl: ctrl, emitter: emitter})
	}

	stopCh := make(chan struct{})
	sigCh := make(chan os.Signal, 2)
	signal.Notify(sigCh, os.Interrupt, syscall.SIGTERM)
	defer signal.Stop(sigCh)

	go func() {
		<-sigCh
		close(stopCh)
		ctrl.stopActive()
		os.Exit(0)
	}()

	serveWindowsPipeLoop(stopCh, ctrl, emitter)
	return nil
}
