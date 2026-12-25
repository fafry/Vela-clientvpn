//go:build android

package velatun

import (
	"errors"
	"fmt"

	awgconn "github.com/amnezia-vpn/amneziawg-go/conn"
)

func protectAwgBindSockets(bind awgconn.Bind, protect func(fd int32) bool) error {
	if protect == nil {
		return nil
	}
	peeker, ok := bind.(awgconn.PeekLookAtSocketFd)
	if !ok {
		return errors.New("velatun/awg: bind does not expose socket fds on android")
	}
	protectedAny := false
	if fd4, err := peeker.PeekLookAtSocketFd4(); err == nil && fd4 >= 0 {
		if !protect(int32(fd4)) {
			return fmt.Errorf("velatun/awg: VpnService.protect failed for IPv4 fd %d", fd4)
		}
		protectedAny = true
	}
	if fd6, err := peeker.PeekLookAtSocketFd6(); err == nil && fd6 >= 0 {
		if !protect(int32(fd6)) {
			return fmt.Errorf("velatun/awg: VpnService.protect failed for IPv6 fd %d", fd6)
		}
		protectedAny = true
	}
	if !protectedAny {
		return errors.New("velatun/awg: no open UDP sockets found to protect")
	}
	return nil
}
