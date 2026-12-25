//go:build !linux && !android

package velatun

import (
	"errors"

	awgtun "github.com/amnezia-vpn/amneziawg-go/tun"
)

func openAwgTunFromFd(tunFd int32) (awgtun.Device, string, error) {
	return nil, "", errors.New("velatun/awg: native TUN descriptor is only supported on linux and android")
}
