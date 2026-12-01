package tun

import (
	"encoding/json"
	"io"
	"net"
	"net/netip"
	"strings"
	"sync/atomic"
	"time"

	"github.com/metacubex/mihomo/common/utils"
	C "github.com/metacubex/mihomo/constant"
	P "github.com/metacubex/mihomo/constant/provider"
	LC "github.com/metacubex/mihomo/listener/config"
	"github.com/metacubex/mihomo/listener/sing_tun"
	"github.com/metacubex/mihomo/log"
	"github.com/metacubex/mihomo/tunnel"
)

type tunGuardState struct {
	prefixes []netip.Prefix
	portals  []netip.Addr
}

func (g *tunGuardState) contains(addr netip.Addr) bool {
	if g == nil || !addr.IsValid() {
		return false
	}
	unmapped := addr.Unmap()
	for _, p := range g.prefixes {
		if p.Contains(unmapped) {
			return true
		}
	}
	for _, portal := range g.portals {
		if portal == unmapped {
			return true
		}
	}
	return false
}

var activeTunGuard atomic.Pointer[tunGuardState]

// IsTunSubnetEndpoint returns true when address targets an IP inside the active TUN
// interface subnet or virtual DNS portal, which would loop back into tun0 on Android
// even on VpnService.protect() sockets.
func IsTunSubnetEndpoint(address string) bool {
	if address == "" {
		return false
	}
	g := activeTunGuard.Load()
	if g == nil {
		return false
	}
	host := address
	if h, _, err := net.SplitHostPort(address); err == nil {
		host = h
	} else {
		host = strings.Trim(address, "[]")
	}
	ip, err := netip.ParseAddr(host)
	if err != nil {
		return false
	}
	return g.contains(ip)
}

type tunLoopGuardTunnel struct {
	base       C.Tunnel
	rp         P.Tunnel
	guard      *tunGuardState
	lastLogNs  atomic.Int64
	suppressed atomic.Int64
}

var _ C.Tunnel = (*tunLoopGuardTunnel)(nil)
var _ P.Tunnel = (*tunLoopGuardTunnel)(nil)

func (t *tunLoopGuardTunnel) logDrop(proto string, metadata *C.Metadata) {
	now := time.Now().UnixNano()
	prev := t.lastLogNs.Load()
	if now-prev >= int64(30*time.Second) && t.lastLogNs.CompareAndSwap(prev, now) {
		dropped := t.suppressed.Swap(0)
		log.Warnln("[TUN] Dropped non-DNS %s traffic targeting TUN subnet %s:%d (prevented routing loop; suppressed=%d)",
			proto, metadata.DstIP.String(), metadata.DstPort, dropped)
	} else {
		t.suppressed.Add(1)
	}
}

func (t *tunLoopGuardTunnel) HandleTCPConn(conn net.Conn, metadata *C.Metadata) {
	if metadata != nil && t.guard.contains(metadata.DstIP) {
		t.logDrop("TCP", metadata)
		_ = conn.Close()
		return
	}
	t.base.HandleTCPConn(conn, metadata)
}

func (t *tunLoopGuardTunnel) HandleUDPPacket(packet C.UDPPacket, metadata *C.Metadata) {
	if metadata != nil && t.guard.contains(metadata.DstIP) {
		t.logDrop("UDP", metadata)
		packet.Drop()
		return
	}
	t.base.HandleUDPPacket(packet, metadata)
}

func (t *tunLoopGuardTunnel) NatTable() C.NatTable {
	return t.base.NatTable()
}

func (t *tunLoopGuardTunnel) Providers() map[string]P.ProxyProvider {
	return t.rp.Providers()
}

func (t *tunLoopGuardTunnel) RuleProviders() map[string]P.RuleProvider {
	return t.rp.RuleProviders()
}

func (t *tunLoopGuardTunnel) RuleUpdateCallback() *utils.Callback[P.RuleProvider] {
	return t.rp.RuleUpdateCallback()
}

type guardedTunCloser struct {
	closer io.Closer
	guard  *tunGuardState
}

func (c *guardedTunCloser) Close() error {
	activeTunGuard.CompareAndSwap(c.guard, nil)
	if c.closer != nil {
		return c.closer.Close()
	}
	return nil
}

func Start(fd int, stack, gateway, portal, dns string, mtu uint32) (io.Closer, error) {
	if mtu == 0 {
		mtu = 9000
	}

	log.Debugln("TUN: fd = %d, stack = %s, gateway = %s, portal = %s, dns = %s, mtu = %d", fd, stack, gateway, portal, dns, mtu)

	tunStack, ok := C.StackTypeMapping[strings.ToLower(stack)]
	if !ok {
		tunStack = C.TunSystem
	}

	var prefix4 []netip.Prefix
	var prefix6 []netip.Prefix
	guard := &tunGuardState{}
	for _, gatewayStr := range strings.Split(gateway, ",") {
		gatewayStr = strings.TrimSpace(gatewayStr)
		if len(gatewayStr) == 0 {
			continue
		}
		prefix, err := netip.ParsePrefix(gatewayStr)
		if err != nil {
			log.Errorln("TUN:", err)
			return nil, err
		}

		guard.prefixes = append(guard.prefixes, prefix.Masked())
		if prefix.Addr().Is4() {
			prefix4 = append(prefix4, prefix)
		} else {
			prefix6 = append(prefix6, prefix)
		}
	}

	for _, portalStr := range strings.Split(portal, ",") {
		portalStr = strings.TrimSpace(portalStr)
		if len(portalStr) == 0 {
			continue
		}
		if ip, err := netip.ParseAddr(portalStr); err == nil {
			guard.portals = append(guard.portals, ip.Unmap())
		}
	}

	var dnsHijack []string
	for _, dnsStr := range strings.Split(dns, ",") {
		dnsStr = strings.TrimSpace(dnsStr)
		if len(dnsStr) == 0 {
			continue
		}
		dnsHijack = append(dnsHijack, net.JoinHostPort(dnsStr, "53"))
	}

	options := LC.Tun{
		Enable:              true,
		Device:              sing_tun.InterfaceName,
		Stack:               tunStack,
		DNSHijack:           dnsHijack,
		AutoRoute:           false, // had set route in TunService.kt
		AutoDetectInterface: false, // implements by VpnService::protect
		Inet4Address:        prefix4,
		Inet6Address:        prefix6,
		MTU:                 mtu,
		FileDescriptor:      fd,
	}

	tunOptions, _ := json.Marshal(options)
	log.Debugln(string(tunOptions))

	activeTunGuard.Store(guard)
	guardedTunnel := &tunLoopGuardTunnel{
		base:  tunnel.Tunnel,
		rp:    tunnel.Tunnel,
		guard: guard,
	}

	listener, err := sing_tun.New(options, guardedTunnel)
	if err != nil {
		activeTunGuard.CompareAndSwap(guard, nil)
		log.Errorln("TUN:", err)
		return nil, err
	}

	return &guardedTunCloser{
		closer: listener,
		guard:  guard,
	}, nil
}
