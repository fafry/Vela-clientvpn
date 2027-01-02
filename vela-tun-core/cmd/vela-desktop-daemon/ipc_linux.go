//go:build !windows

package main

import (
	"fmt"
	"net"
	"os"
	"os/signal"
	"os/user"
	"path/filepath"
	"strconv"
	"syscall"
)

const linuxServiceGroupName = "velavpn"

func lookupServiceGroupGid() int {
	grp, err := user.LookupGroup(linuxServiceGroupName)
	if err != nil || grp == nil {
		return -1
	}
	gid, err := strconv.Atoi(grp.Gid)
	if err != nil || gid < 0 {
		return -1
	}
	return gid
}

func runServiceMode(assetDir string, memLimitMB int, emitter *jsonEmitter) error {
	ctrl := newServiceController(assetDir, memLimitMB, emitter)
	if ctrl.ks != nil {
		if rErr := ctrl.ks.Disable(); rErr != nil {
			emitter.log("warning", "stale kill switch recovery failed: "+redactSecrets(rErr.Error()))
		}
	}
	allowedGid := lookupServiceGroupGid()

	dir := filepath.Dir(linuxSocketPath)
	dirMode := os.FileMode(0o700)
	sockMode := os.FileMode(0o600)
	if allowedGid >= 0 {
		dirMode = 0o750
		sockMode = 0o660
	}

	if err := os.MkdirAll(dir, dirMode); err != nil {
		return fmt.Errorf("mkdir %s: %w", dir, err)
	}
	if allowedGid >= 0 {
		if err := os.Chown(dir, 0, allowedGid); err != nil {
			emitter.log("warning", fmt.Sprintf("chown %s to group %s failed: %v", dir, linuxServiceGroupName, err))
			allowedGid = -1
			dirMode = 0o700
			sockMode = 0o600
		}
	}
	_ = os.Chmod(dir, dirMode)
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

	if allowedGid >= 0 {
		if err := os.Chown(linuxSocketPath, 0, allowedGid); err != nil {
			return fmt.Errorf("chown %s: %w", linuxSocketPath, err)
		}
	}
	if err := os.Chmod(linuxSocketPath, sockMode); err != nil {
		return fmt.Errorf("chmod %s: %w", linuxSocketPath, err)
	}

	emitter.log("info", fmt.Sprintf("Linux IPC socket listening on %s (group=%s, gid=%d)", linuxSocketPath, linuxServiceGroupName, allowedGid))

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
				var allowed bool
				if raw, rErr := uc.SyscallConn(); rErr == nil {
					_ = raw.Control(func(fd uintptr) {
						cred, cErr := syscall.GetsockoptUcred(int(fd), syscall.SOL_SOCKET, syscall.SO_PEERCRED)
						if cErr == nil && cred != nil {
							allowed = isPeerAuthorizedWithGroups(cred.Uid, cred.Gid, allowedGid, func(uid uint32) ([]string, error) {
								u, uErr := user.LookupId(strconv.FormatUint(uint64(uid), 10))
								if uErr != nil || u == nil {
									return nil, uErr
								}
								return u.GroupIds()
							})
						}
					})
				}
				if !allowed {
					emitter.log("warning", "rejected unauthorized IPC peer connection")
					return
				}
			}
			serveIPCConnection(c, ctrl)
		}(conn)
	}
}
