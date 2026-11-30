package tunnel

import (
	"context"
	"fmt"
	"net"
	"net/url"
	"sync"
	"time"

	"cfa/native/app"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outboundgroup"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/log"
	"github.com/metacubex/mihomo/tunnel"
)

const (
	delayTestConcurrency = 10
	delayTestTimeout     = 5 * time.Second
)

var (
	tcpDelayMu sync.RWMutex
	tcpDelays  = map[string]uint16{}
)

func ApplyDelayTestConfig(mode, rawUrl string) {
	app.SetDelayTestConfig(mode, rawUrl)

	resolvedMode := app.DelayTestMode()
	if resolvedMode == app.DelayTestModeUnified {
		adapter.UnifiedDelay.Store(true)
	} else if resolvedMode == app.DelayTestModeHttp {
		adapter.UnifiedDelay.Store(false)
	}

	ResetTcpDelays()
	log.Infoln("[APP] applied delay test config: mode=%s, url=%s", resolvedMode, app.DelayTestUrl())
}

func ResetTcpDelays() {
	tcpDelayMu.Lock()
	tcpDelays = map[string]uint16{}
	tcpDelayMu.Unlock()
}

func ResolveProxyDelay(p C.Proxy) int {
	return resolveProxyDelayDepth(p, 0)
}

func resolveProxyDelayDepth(p C.Proxy, depth int) int {
	if p == nil || depth > 6 {
		return 0
	}

	// For ProxyGroup (Selector / URLTest / Fallback), reflect its active leaf's valid latency if tested
	if g, isGrp := p.Adapter().(outboundgroup.ProxyGroup); isGrp {
		nowName := g.Now()
		if nowName == "" || nowName == p.Name() {
			return 0
		}
		if next, ok := tunnel.Proxies()[nowName]; ok && next != nil {
			d := resolveProxyDelayDepth(next, depth+1)
			if d > 0 && d < 0xffff {
				return d
			}
		}
		return 0
	}

	if app.DelayTestMode() == app.DelayTestModeTcp {
		tcpDelayMu.RLock()
		d, ok := tcpDelays[p.Name()]
		tcpDelayMu.RUnlock()
		if ok {
			return int(d)
		}
		return 0
	}

	configuredURL := app.DelayTestUrl()
	// Fast O(1) lookup first without cloning ExtraDelayHistories ring buffers
	if d := p.LastDelayForTestUrl(configuredURL); d != 0xffff {
		return int(d)
	}

	histories := p.ExtraDelayHistories()
	if st, ok := histories[configuredURL]; ok && len(st.History) > 0 {
		return int(p.LastDelayForTestUrl(configuredURL))
	}

	for k, st := range histories {
		if len(k) > 0 && len(st.History) > 0 {
			return int(p.LastDelayForTestUrl(k))
		}
	}

	if baseHistory := p.DelayHistory(); len(baseHistory) > 0 {
		last := baseHistory[len(baseHistory)-1]
		if last.Delay == 0 {
			return 0xffff
		}
		return int(last.Delay)
	}

	// Node has never been tested yet: return 0 ("untested / —"), NOT 0xffff ("timeout")
	return 0
}

func parseDelayTargetMetadata(rawURL string) (C.Metadata, error) {
	var addr C.Metadata
	u, err := url.Parse(rawURL)
	if err != nil {
		return addr, err
	}

	port := u.Port()
	if port == "" {
		switch u.Scheme {
		case "https":
			port = "443"
		case "http":
			port = "80"
		default:
			return addr, fmt.Errorf("unsupported delay test url scheme: %s", rawURL)
		}
	}

	err = addr.SetRemoteAddress(net.JoinHostPort(u.Hostname(), port))
	return addr, err
}

func collectGroupProxies(g outboundgroup.ProxyGroup) []C.Proxy {
	seen := map[string]struct{}{}
	out := make([]C.Proxy, 0, 64)

	for _, pr := range g.Providers() {
		for _, px := range pr.Proxies() {
			if px == nil {
				continue
			}
			n := px.Name()
			if _, exists := seen[n]; exists {
				continue
			}
			seen[n] = struct{}{}
			out = append(out, px)
		}
	}

	if len(out) == 0 {
		for _, px := range g.Proxies() {
			if px == nil {
				continue
			}
			n := px.Name()
			if _, exists := seen[n]; exists {
				continue
			}
			seen[n] = struct{}{}
			out = append(out, px)
		}
	}

	return out
}

func runHealthCheckOnProxies(proxies []C.Proxy) {
	if len(proxies) == 0 {
		return
	}

	mode := app.DelayTestMode()
	testURL := app.DelayTestUrl()

	if mode == app.DelayTestModeTcp {
		meta, err := parseDelayTargetMetadata(testURL)
		if err != nil {
			log.Warnln("Invalid TCP delay test target %s: %s", testURL, err.Error())
			return
		}

		sem := make(chan struct{}, delayTestConcurrency)
		wg := &sync.WaitGroup{}

		for _, px := range proxies {
			px := px
			wg.Add(1)
			sem <- struct{}{}

			go func() {
				defer func() {
					<-sem
					wg.Done()
				}()

				ctx, cancel := context.WithTimeout(context.Background(), delayTestTimeout)
				defer cancel()

				m := meta
				start := time.Now()
				conn, dialErr := px.DialContext(ctx, &m)
				var delay uint16 = 0xffff
				if dialErr == nil && conn != nil {
					_ = conn.Close()
					ms := time.Since(start) / time.Millisecond
					if ms <= 0 {
						delay = 1
					} else if ms >= 0xffff {
						delay = 0xfffe
					} else {
						delay = uint16(ms)
					}
				}

				tcpDelayMu.Lock()
				tcpDelays[px.Name()] = delay
				tcpDelayMu.Unlock()
			}()
		}

		wg.Wait()
		return
	}

	adapter.UnifiedDelay.Store(mode == app.DelayTestModeUnified)

	sem := make(chan struct{}, delayTestConcurrency)
	wg := &sync.WaitGroup{}

	for _, px := range proxies {
		px := px
		wg.Add(1)
		sem <- struct{}{}

		go func() {
			defer func() {
				<-sem
				wg.Done()
			}()

			ctx, cancel := context.WithTimeout(context.Background(), delayTestTimeout)
			defer cancel()

			_, _ = px.URLTest(ctx, testURL, nil)
		}()
	}

	wg.Wait()
}

func HealthCheck(name string) {
	p := tunnel.Proxies()[name]

	if p == nil {
		log.Warnln("Request health check for `%s`: not found", name)

		return
	}

	g, ok := p.Adapter().(outboundgroup.ProxyGroup)
	if !ok {
		log.Warnln("Request health check for `%s`: invalid type %s", name, p.Type().String())

		return
	}

	runHealthCheckOnProxies(collectGroupProxies(g))
}

func HealthCheckAll() {
	if IsSuspended() {
		log.Debugln("[APP] skipping background healthCheckAll while screen is off")
		return
	}

	go func() {
		seen := map[string]struct{}{}
		unique := make([]C.Proxy, 0, 128)
		allProxies := tunnel.Proxies()

		for _, gName := range QueryProxyGroupNames(false) {
			p := allProxies[gName]
			if p == nil {
				continue
			}
			g, ok := p.Adapter().(outboundgroup.ProxyGroup)
			if !ok {
				continue
			}
			for _, px := range collectGroupProxies(g) {
				if _, isGrp := px.Adapter().(outboundgroup.ProxyGroup); isGrp {
					continue
				}
				n := px.Name()
				if _, exists := seen[n]; exists {
					continue
				}
				seen[n] = struct{}{}
				unique = append(unique, px)
			}
		}

		runHealthCheckOnProxies(unique)
	}()
}
