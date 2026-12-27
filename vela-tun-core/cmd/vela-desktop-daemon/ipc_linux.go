//go:build !windows

package main

import (
	"fmt"
	"net"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"
)

func runServiceMode(assetDir string, memLimitMB int, emitter *jsonEmitter) error {
	ctrl := newServiceController(assetDir, memLimitMB, emitter)

	dir := filepath.Dir(linuxSocketPath)
	if err := os.MkdirAll(dir, 0o750); err != nil {
		return fmt.Errorf("mkdir %s: %w", dir, err)
	}
	_ = os.Remove(linuxSocketPath)

	ln, err := net.Listen("unix", linuxSocketPath)
	if err != nil {
		return fmt.Errorf("listen %s: %w", linuxSocketPath, err)
	}
	defer func() {
		_ = ln.Close()
		_ = os.Remove(linuxSocketPath)
		ctrl.stopActive()
	}()

	if err := os.Chmod(linuxSocketPath, 0o660); err != nil {
		return fmt.Errorf("chmod %s: %w", linuxSocketPath, err)
	}

	emitter.log("info", "Linux IPC socket listening on "+linuxSocketPath)

	sigCh := make(chan os.Signal, 2)
	signal.Notify(sigCh, os.Interrupt, syscall.SIGTERM)
	defer signal.Stop(sigCh)

	go func() {
		<-sigCh
		_ = ln.Close()
	}()

	for {
		conn, err := ln.Accept()
		if err != nil {
			return nil
		}
		go func(c net.Conn) {
			defer c.Close()
			if uc, ok := c.(*net.UnixConn); ok {
				if raw, rErr := uc.SyscallConn(); rErr == nil {
					var allowed bool
					_ = raw.Control(func(fd uintptr) {
						cred, cErr := syscall.GetsockoptUcred(int(fd), syscall.SOL_SOCKET, syscall.SO_PEERCRED)
						if cErr == nil && cred != nil {
							allowed = true
						}
					})
					if !allowed {
						return
					}
				}
			}
			serveIPCConnection(c, ctrl)
		}(conn)
	}
}
