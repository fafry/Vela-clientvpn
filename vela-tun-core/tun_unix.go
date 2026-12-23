//go:build linux || android

package velatun

import (
	"context"
	"fmt"
	"runtime"
	"time"

	tun "github.com/sagernet/sing-tun"
	"github.com/sagernet/sing/common/control"
	"github.com/sagernet/sing/common/logger"
	"golang.org/x/sys/unix"
)

// openTunAndStack duplicates the Android TUN descriptor, creates a sing-tun
// device, and starts the selected packet stack ("gvisor", "mixed", or "system").
func openTunAndStack(ctx context.Context, tunFd int32, mtu int32, tunAddress string, stackMode string, handler tun.Handler) (tun.Stack, tun.Tun, error) {
	v4, v6, err := parseTunPrefixes(tunAddress)
	if err != nil {
		return nil, nil, fmt.Errorf("velatun: invalid tun address %q: %w", tunAddress, err)
	}

	mode, err := normalizeStackMode(stackMode)
	if err != nil {
		return nil, nil, err
	}

	mode, fallbackReason := resolveEffectiveStackMode(mode, runtime.GOOS, v4)
	if fallbackReason != "" {
		if th, ok := handler.(*tunHandler); ok && th.engine != nil {
			if cb := th.engine.getCallback(); cb != nil {
				cb.OnLog("warning", fallbackReason)
			}
		}
	}

	effMtu := int(mtu)
	if effMtu <= 0 {
		effMtu = 1400
	}

	// Duplicate Android's ParcelFileDescriptor fd so Go and Android close
	// independent descriptors without EBADF.
	dupFd, err := unix.Dup(int(tunFd))
	if err != nil {
		return nil, nil, fmt.Errorf("velatun: dup tun fd %d: %w", tunFd, err)
	}

	tunOpts := tun.Options{
		Name:                      "tun0",
		FileDescriptor:            dupFd,
		MTU:                       uint32(effMtu),
		Inet4Address:              v4,
		Inet6Address:              v6,
		Logger:                    logger.NOP(),
		EXP_ExternalConfiguration: true,
		EXP_MultiPendingPackets:   effMtu < 32768,
	}

	nativeTun, err := tun.New(tunOpts)
	if err != nil {
		if closeErr := unix.Close(dupFd); closeErr != nil {
			return nil, nil, fmt.Errorf("velatun: tun.New: %w (close dupFd: %v)", err, closeErr)
		}
		return nil, nil, fmt.Errorf("velatun: tun.New: %w", err)
	}

	if err = nativeTun.Start(); err != nil {
		_ = nativeTun.Close()
		return nil, nil, fmt.Errorf("velatun: start tun: %w", err)
	}

	startStack := func(stackName string) (tun.Stack, error) {
		st, stErr := tun.NewStack(stackName, tun.StackOptions{
			Context:                ctx,
			Tun:                    nativeTun,
			TunOptions:             tunOpts,
			UDPTimeout:             2 * time.Minute,
			ICMPTimeout:            time.Minute,
			Handler:                handler,
			Logger:                 logger.NOP(),
			ForwarderBindInterface: false,
			IncludeAllNetworks:     stackName == "gvisor",
			InterfaceFinder:        control.NewDefaultInterfaceFinder(),
		})
		if stErr != nil {
			return nil, fmt.Errorf("velatun: tun.NewStack(%s): %w", stackName, stErr)
		}
		if stErr = st.Start(); stErr != nil {
			_ = st.Close()
			return nil, fmt.Errorf("velatun: start stack %s: %w", stackName, stErr)
		}
		return st, nil
	}

	tunStack, err := startStack(mode)
	if err != nil && mode == "mixed" {
		if th, ok := handler.(*tunHandler); ok && th.engine != nil {
			if cb := th.engine.getCallback(); cb != nil {
				cb.OnLog("warning", fmt.Sprintf("velatun: mixed stack failed (%v); falling back to gvisor", err))
			}
		}
		tunStack, err = startStack("gvisor")
	}
	if err != nil {
		_ = nativeTun.Close()
		return nil, nil, err
	}

	return tunStack, nativeTun, nil
}
