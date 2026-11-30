package proxy

import (
	"net"
	"net/netip"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"

	"github.com/metacubex/mihomo/listener/http"
	"github.com/metacubex/mihomo/tunnel"
)

var (
	listener      *http.Listener
	lock          sync.Mutex
	activeHttpAddr atomic.Value // string
	httpPort      atomic.Int32
	cfgHttpPort   atomic.Int32
	cfgSocksPort  atomic.Int32
	cfgMixedPort  atomic.Int32
)

func Start(listen string) (listenAt string, err error) {
	lock.Lock()
	defer lock.Unlock()

	stopLocked()

	listener, err = http.NewWithAuthenticate(listen, tunnel.Tunnel, false)
	if err == nil {
		listenAt = listener.Address()
		activeHttpAddr.Store(listenAt)
		if _, portStr, splitErr := net.SplitHostPort(listenAt); splitErr == nil {
			if p, pErr := strconv.Atoi(portStr); pErr == nil && p > 0 {
				httpPort.Store(int32(p))
			}
		}
	}

	return
}

func Stop() {
	lock.Lock()
	defer lock.Unlock()

	stopLocked()
}

func stopLocked() {
	if listener != nil {
		listener.Close()
	}

	listener = nil
	activeHttpAddr.Store("")
	httpPort.Store(0)
}

func SetInboundPorts(port, socksPort, mixedPort int) {
	cfgHttpPort.Store(int32(port))
	cfgSocksPort.Store(int32(socksPort))
	cfgMixedPort.Store(int32(mixedPort))
}

func IsSelfListenerEndpoint(address string) bool {
	if address == "" {
		return false
	}
	if cur, ok := activeHttpAddr.Load().(string); ok && cur != "" && address == cur {
		return true
	}

	p0 := int(httpPort.Load())
	p1 := int(cfgHttpPort.Load())
	p2 := int(cfgSocksPort.Load())
	p3 := int(cfgMixedPort.Load())
	if p0 <= 0 && p1 <= 0 && p2 <= 0 && p3 <= 0 {
		return false
	}

	host, portStr, err := net.SplitHostPort(address)
	if err != nil {
		return false
	}
	port, err := strconv.Atoi(portStr)
	if err != nil || port <= 0 {
		return false
	}
	if port != p0 && port != p1 && port != p2 && port != p3 {
		return false
	}

	if strings.EqualFold(host, "localhost") {
		return true
	}
	if ip, ipErr := netip.ParseAddr(host); ipErr == nil {
		return ip.IsLoopback() || ip.IsUnspecified()
	}
	return false
}
