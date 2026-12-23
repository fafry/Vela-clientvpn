//go:build !linux && !android

package velatun

import (
	"context"
	"errors"

	tun "github.com/sagernet/sing-tun"
)

// ErrUnsupportedPlatform is returned when opening a raw TUN descriptor outside linux/android.
var ErrUnsupportedPlatform = errors.New("velatun: native TUN descriptor is only supported on linux and android")

func openTunAndStack(ctx context.Context, tunFd int32, mtu int32, tunAddress string, stackMode string, handler tun.Handler) (tun.Stack, tun.Tun, error) {
	return nil, nil, ErrUnsupportedPlatform
}
