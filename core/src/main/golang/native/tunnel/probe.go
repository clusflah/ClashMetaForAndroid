package tunnel

import (
	"context"
	"crypto/tls"
	"io"
	"net"
	"net/http"
	"regexp"
	"strings"
	"time"

	"github.com/metacubex/mihomo/adapter/outboundgroup"
	"github.com/metacubex/mihomo/component/ca"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/tunnel"
)

var (
	reProbeYtGl         = regexp.MustCompile(`"INNERTUBE_CONTEXT_GL"\s*:\s*"([A-Z]{2})"`)
	reProbeNfReqCountry = regexp.MustCompile(`"requestCountry"\s*:\s*\{[^}]{0,120}"id"\s*:\s*"([A-Z]{2})"`)
	reProbeNfCountry    = regexp.MustCompile(`"countryCode"\s*:\s*"([A-Z]{2})"`)
	reProbeDpAkamai     = regexp.MustCompile(`"akamaiRegion"\s*:\s*"([A-Z]{2})"`)
	reProbeDpLocale     = regexp.MustCompile(`"locale"\s*:\s*"[a-z]{2}-([a-zA-Z]{2})"`)
	reProbeDpSupported  = regexp.MustCompile(`"inSupportedLocation"\s*:\s*(true|false)`)
	reProbeDpCountry    = regexp.MustCompile(`"countryCode"\s*:\s*"([A-Z]{2})"`)
	reProbeDpAsn        = regexp.MustCompile(`"asn"\s*:\s*(\d+)`)
	reProbeGmCountry3   = regexp.MustCompile(`,2,1,200,"([A-Z]{3})"`)
	reProbeTtRegion     = regexp.MustCompile(`"region"\s*:\s*"([A-Z]{2})"`)
)

const (
	disneyGraphqlURL  = "https://disney.api.edge.bamgrid.com/graph/v1/device/graphql"
	disneyGraphqlAuth = "ZGlzbmV5JmJyb3dzZXImMS4wLjA.Cu56AgSfBTDag5NiRA81oLHkDZfu5L3CKadnefEAY84"
	disneyGraphqlBody = `{"query":"mutation registerDevice($input: RegisterDeviceInput!) { registerDevice(registerDevice: $input) { grant { grantType assertion } } }","variables":{"input":{"applicationRuntime":"chrome","attributes":{"browserName":"chrome","browserVersion":"131.0.0.0","manufacturer":"apple","model":null,"operatingSystem":"macintosh","operatingSystemVersion":"10.15.7","osDeviceIds":[]},"deviceFamily":"browser","deviceLanguage":"en","deviceProfile":"macosx"}}}`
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
	OK         bool              `json:"ok"`
	StatusCode int               `json:"statusCode"`
	LatencyMs  int64             `json:"latencyMs"`
	FinalUrl   string            `json:"finalUrl"`
	Location   string            `json:"location"`
	Body       string            `json:"body"`
	Error      string            `json:"error"`
	Hints      map[string]string `json:"hints,omitempty"`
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

	var req *http.Request
	var err error
	isDisneyGraphql := strings.HasPrefix(rawUrl, disneyGraphqlURL)
	if isDisneyGraphql {
		req, err = http.NewRequestWithContext(ctx, http.MethodPost, rawUrl, strings.NewReader(disneyGraphqlBody))
	} else {
		req, err = http.NewRequestWithContext(ctx, http.MethodGet, rawUrl, nil)
	}
	if err != nil {
		return &ProxyHttpProbeResult{OK: false, Error: err.Error()}
	}
	if strings.TrimSpace(userAgent) != "" {
		req.Header.Set("User-Agent", userAgent)
	}
	if isDisneyGraphql {
		req.Header.Set("Authorization", disneyGraphqlAuth)
		req.Header.Set("Content-Type", "application/json")
		req.Header.Set("Accept", "application/json")
	} else {
		req.Header.Set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,application/json,*/*;q=0.8")
	}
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

	finalUrl := rawUrl
	host := strings.ToLower(req.URL.Hostname())
	if resp.Request != nil && resp.Request.URL != nil {
		finalUrl = resp.Request.URL.String()
		if h := strings.ToLower(resp.Request.URL.Hostname()); h != "" {
			host = h
		}
	}

	// Keep IPC response body capped to 48 KB for Binder safety, while scanning up to
	// 1 MB in-process for streaming/AI pages whose region tokens appear deeper in HTML.
	const maxBodyBytes = 48 * 1024
	const maxScanBytes = 1024 * 1024
	readLimit := int64(maxBodyBytes)
	needsDeepScan := strings.Contains(host, "youtube.com") ||
		strings.Contains(host, "netflix.com") ||
		strings.Contains(host, "disneyplus.com") ||
		strings.Contains(host, "bamgrid.com") ||
		strings.Contains(host, "gemini.google.com") ||
		strings.Contains(host, "tiktok.com")
	if needsDeepScan {
		readLimit = maxScanBytes
	}

	fullBytes, _ := io.ReadAll(io.LimitReader(resp.Body, readLimit))
	hints := extractProbeHints(host, resp.Header, fullBytes)

	ipcBytes := fullBytes
	if len(ipcBytes) > maxBodyBytes {
		ipcBytes = ipcBytes[:maxBodyBytes]
	}

	return &ProxyHttpProbeResult{
		OK:         true,
		StatusCode: resp.StatusCode,
		LatencyMs:  latency,
		FinalUrl:   finalUrl,
		Location:   resp.Header.Get("Location"),
		Body:       string(ipcBytes),
		Hints:      hints,
	}
}

func extractProbeHints(host string, headers http.Header, bodyBytes []byte) map[string]string {
	hints := make(map[string]string)
	if cfMit := strings.TrimSpace(headers.Get("Cf-Mitigated")); cfMit != "" {
		hints["cf_mitigated"] = cfMit
	}
	if len(bodyBytes) == 0 {
		if len(hints) == 0 {
			return nil
		}
		return hints
	}

	body := string(bodyBytes)
	switch {
	case strings.Contains(host, "youtube.com"):
		if m := reProbeYtGl.FindStringSubmatch(body); len(m) > 1 {
			hints["yt_gl"] = strings.ToUpper(m[1])
		}
		lower := strings.ToLower(body)
		if strings.Contains(lower, "premium is not available in your country") ||
			strings.Contains(lower, "youtube premium is not available") {
			hints["yt_unavailable"] = "1"
		}

	case strings.Contains(host, "netflix.com"):
		if m := reProbeNfReqCountry.FindStringSubmatch(body); len(m) > 1 {
			hints["nf_country"] = strings.ToUpper(m[1])
		} else if m := reProbeNfCountry.FindStringSubmatch(body); len(m) > 1 {
			hints["nf_country"] = strings.ToUpper(m[1])
		}

	case strings.Contains(host, "bamgrid.com"):
		if m := reProbeDpSupported.FindStringSubmatch(body); len(m) > 1 {
			hints["dp_supported"] = strings.ToLower(m[1])
		}
		if m := reProbeDpCountry.FindStringSubmatch(body); len(m) > 1 {
			hints["dp_region"] = strings.ToUpper(m[1])
		}
		if m := reProbeDpAsn.FindStringSubmatch(body); len(m) > 1 {
			hints["dp_asn"] = m[1]
		}

	case strings.Contains(host, "disneyplus.com"):
		if physLoc := strings.TrimSpace(headers.Get("Physical-Location")); len(physLoc) == 2 {
			hints["dp_region"] = strings.ToUpper(physLoc)
		} else if m := reProbeDpAkamai.FindStringSubmatch(body); len(m) > 1 {
			hints["dp_region"] = strings.ToUpper(m[1])
		} else if m := reProbeDpLocale.FindStringSubmatch(body); len(m) > 1 {
			hints["dp_region"] = strings.ToUpper(m[1])
		}
		lower := strings.ToLower(body)
		// NOTE: Do NOT match bare "/welcome/unavailable" because unlocked Disney+ pages
		// embed `l.startsWith("/welcome/unavailable")` inside inline redirect JS!
		if strings.Contains(lower, "sorry, disney+ is not available") ||
			strings.Contains(lower, "disney+ is not available in your region") ||
			strings.Contains(lower, "href=\"https://www.disneyplus.com/welcome/unavailable\"") {
			hints["dp_unavailable"] = "1"
		}

	case strings.Contains(host, "gemini.google.com"):
		if strings.Contains(body, "45631641,null,true") {
			hints["gm_ok"] = "1"
		} else if strings.Contains(body, "45631641,null,false") {
			hints["gm_ok"] = "0"
		}
		if m := reProbeGmCountry3.FindStringSubmatch(body); len(m) > 1 {
			hints["gm_country3"] = strings.ToUpper(m[1])
		}
		lower := strings.ToLower(body)
		if strings.Contains(lower, "isn't currently supported in your country") ||
			strings.Contains(lower, "not available in your country") {
			hints["gm_unavailable"] = "1"
		}

	case strings.Contains(host, "tiktok.com"):
		if m := reProbeTtRegion.FindStringSubmatch(body); len(m) > 1 {
			hints["tt_region"] = strings.ToUpper(m[1])
		}
	}

	if len(hints) == 0 {
		return nil
	}
	return hints
}
