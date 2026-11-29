package tunnel

import (
	"context"
	"crypto/tls"
	"io"
	"net"
	"net/http"
	"strings"
	"time"

	"github.com/metacubex/mihomo/adapter/outboundgroup"
	"github.com/metacubex/mihomo/component/ca"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/tunnel"
)

type ProxyDetail struct {
	Found        bool     `json:"found"`
	Name         string   `json:"name"`
	Type         string   `json:"type"`
	Addr         string   `json:"addr"`
	UDP          bool     `json:"udp"`
	XUDP         bool     `json:"xudp"`
	UOT          bool     `json:"uot"`
	TFO          bool     `json:"tfo"`
	MPTCP        bool     `json:"mptcp"`
	SMUX         bool     `json:"smux"`
	ProviderName string   `json:"providerName"`
	DialerProxy  string   `json:"dialerProxy"`
	IsGroup      bool     `json:"isGroup"`
	Now          string   `json:"now"`
	LeafName     string   `json:"leafName"`
	LeafType     string   `json:"leafType"`
	LeafAddr     string   `json:"leafAddr"`
	Chain        []string `json:"chain"`
	Delay        int      `json:"delay"`
}

type ProxyHttpProbeResult struct {
	OK         bool   `json:"ok"`
	StatusCode int    `json:"statusCode"`
	LatencyMs  int64  `json:"latencyMs"`
	FinalUrl   string `json:"finalUrl"`
	Location   string `json:"location"`
	Body       string `json:"body"`
	Error      string `json:"error"`
}

func QueryProxyDetail(name string) *ProxyDetail {
	proxies := tunnel.Proxies()
	p := proxies[name]
	if p == nil {
		return &ProxyDetail{Found: false, Name: name}
	}

	chain := []string{p.Name()}
	leaf := p
	_, isGroup := p.Adapter().(outboundgroup.ProxyGroup)
	nowName := ""
	if g, ok := p.Adapter().(outboundgroup.ProxyGroup); ok {
		nowName = g.Now()
		cur := g
		for depth := 0; depth < 6; depth++ {
			nextName := cur.Now()
			if nextName == "" {
				break
			}
			nextProxy := proxies[nextName]
			if nextProxy == nil {
				break
			}
			chain = append(chain, nextProxy.Name())
			leaf = nextProxy
			nextGroup, ok := nextProxy.Adapter().(outboundgroup.ProxyGroup)
			if !ok {
				break
			}
			cur = nextGroup
		}
	}

	info := leaf.ProxyInfo()
	testURL := "https://www.gstatic.com/generate_204"
	for k := range leaf.ExtraDelayHistories() {
		if len(k) > 0 {
			testURL = k
			break
		}
	}

	return &ProxyDetail{
		Found:        true,
		Name:         p.Name(),
		Type:         p.Type().String(),
		Addr:         leaf.Addr(),
		UDP:          leaf.SupportUDP(),
		XUDP:         info.XUDP,
		UOT:          leaf.SupportUOT(),
		TFO:          info.TFO,
		MPTCP:        info.MPTCP,
		SMUX:         info.SMUX,
		ProviderName: info.ProviderName,
		DialerProxy:  strings.TrimPrefix(info.DialerProxy, "__chain_front__"),
		IsGroup:      isGroup,
		Now:          nowName,
		LeafName:     leaf.Name(),
		LeafType:     leaf.Type().String(),
		LeafAddr:     leaf.Addr(),
		Chain:        chain,
		Delay:        int(leaf.LastDelayForTestUrl(testURL)),
	}
}

func ProbeProxyHttp(proxyName, rawUrl, userAgent string, timeoutMs int, followRedirects bool) *ProxyHttpProbeResult {
	p := tunnel.Proxies()[proxyName]
	if p == nil {
		return &ProxyHttpProbeResult{OK: false, Error: "proxy not found"}
	}

	if timeoutMs <= 0 {
		timeoutMs = 7000
	}
	if timeoutMs > 20000 {
		timeoutMs = 20000
	}
	timeout := time.Duration(timeoutMs) * time.Millisecond

	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()

	transport := &http.Transport{
		DialContext: func(dialCtx context.Context, network, addr string) (net.Conn, error) {
			var metadata C.Metadata
			if err := metadata.SetRemoteAddress(addr); err != nil {
				return nil, err
			}
			return p.DialContext(dialCtx, &metadata)
		},
		TLSHandshakeTimeout:   timeout,
		ResponseHeaderTimeout: timeout,
		DisableKeepAlives:     true,
		TLSClientConfig: &tls.Config{
			RootCAs: ca.GetCertPool(),
		},
	}
	defer transport.CloseIdleConnections()

	client := &http.Client{
		Timeout:   timeout,
		Transport: transport,
	}
	if !followRedirects {
		client.CheckRedirect = func(req *http.Request, via []*http.Request) error {
			return http.ErrUseLastResponse
		}
	} else {
		client.CheckRedirect = func(req *http.Request, via []*http.Request) error {
			if len(via) >= 5 {
				return http.ErrUseLastResponse
			}
			return nil
		}
	}

	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawUrl, nil)
	if err != nil {
		return &ProxyHttpProbeResult{OK: false, Error: err.Error()}
	}
	if strings.TrimSpace(userAgent) != "" {
		req.Header.Set("User-Agent", userAgent)
	}
	req.Header.Set("Accept", "application/json, text/html, */*;q=0.8")
	req.Header.Set("Accept-Language", "en-US,en;q=0.9")

	start := time.Now()
	resp, err := client.Do(req)
	latency := time.Since(start).Milliseconds()
	if err != nil {
		return &ProxyHttpProbeResult{
			OK:        false,
			LatencyMs: latency,
			Error:     err.Error(),
		}
	}
	defer resp.Body.Close()

	// Cap response body to 48 KB so large HTML pages remain fast and memory-safe
	const maxBodyBytes = 48 * 1024
	limited := io.LimitReader(resp.Body, maxBodyBytes)
	bodyBytes, _ := io.ReadAll(limited)

	finalUrl := rawUrl
	if resp.Request != nil && resp.Request.URL != nil {
		finalUrl = resp.Request.URL.String()
	}

	return &ProxyHttpProbeResult{
		OK:         true,
		StatusCode: resp.StatusCode,
		LatencyMs:  latency,
		FinalUrl:   finalUrl,
		Location:   resp.Header.Get("Location"),
		Body:       string(bodyBytes),
	}
}
