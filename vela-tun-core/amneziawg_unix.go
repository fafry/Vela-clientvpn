//go:build linux || android

package velatun

import (
	"fmt"

	awgtun "github.com/amnezia-vpn/amneziawg-go/tun"
	"golang.org/x/sys/unix"
)

func openAwgTunFromFd(tunFd int32) (awgtun.Device, string, error) {
	dupFd, err := unix.Dup(int(tunFd))
	if err != nil {
		return nil, "", fmt.Errorf("velatun/awg: dup tun fd %d: %w", tunFd, err)
	}
	dev, name, err := awgtun.CreateUnmonitoredTUNFromFD(dupFd)
	if err != nil {
		_ = unix.Close(dupFd)
		return nil, "", fmt.Errorf("velatun/awg: create unmonitored tun: %w", err)
	}
	return dev, name, nil
}
