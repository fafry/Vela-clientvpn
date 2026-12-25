//go:build !android

package velatun

import awgconn "github.com/amnezia-vpn/amneziawg-go/conn"

func protectAwgBindSockets(bind awgconn.Bind, protect func(fd int32) bool) error {
	return nil
}
