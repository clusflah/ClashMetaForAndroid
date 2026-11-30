package tunnel

import (
	"context"
	"net"
	"net/netip"
	"net/url"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/metacubex/mihomo/adapter/outboundgroup"
	"github.com/metacubex/mihomo/component/resolver"
	C "github.com/metacubex/mihomo/constant"
	P "github.com/metacubex/mihomo/constant/provider"
	"github.com/metacubex/mihomo/tunnel"
)

type RuleItem struct {
	Index            int    `json:"index"`
	Type             string `json:"type"`
	Payload          string `json:"payload"`
	Proxy            string `json:"proxy"`
	ResolvedProxy    string `json:"resolvedProxy,omitempty"`
	Size             int    `json:"size"`
	Disabled         bool   `json:"disabled"`
	HitCount         uint64 `json:"hitCount"`
	HitAtMs          int64  `json:"hitAtMs"`
	MissCount        uint64 `json:"missCount"`
	ProviderBehavior string `json:"providerBehavior,omitempty"`
}

type RulesSnapshot struct {
	Live               bool        `json:"live"`
	Mode               string      `json:"mode"`
	TotalCount         int         `json:"totalCount"`
	HitRulesCount      int         `json:"hitRulesCount"`
	TotalHits          uint64      `json:"totalHits"`
	RuleProvidersCount int         `json:"ruleProvidersCount"`
	Rules              []*RuleItem `json:"rules"`
	Error              string      `json:"error,omitempty"`
}

type RuleMatchHit struct {
	Index         int    `json:"index"`
	Type          string `json:"type"`
	Payload       string `json:"payload"`
	Proxy         string `json:"proxy"`
	ResolvedProxy string `json:"resolvedProxy,omitempty"`
}

type RuleMatchResult struct {
	OK                bool            `json:"ok"`
	Live              bool            `json:"live"`
	Mode              string          `json:"mode"`
	NormalizedHost    string          `json:"normalizedHost"`
	NormalizedIP      string          `json:"normalizedIp,omitempty"`
	ResolvedIP        string          `json:"resolvedIp,omitempty"`
	Network           string          `json:"network"`
	Port              int             `json:"port"`
	Matched           bool            `json:"matched"`
	MatchedIndex      int             `json:"matchedIndex"`
	RuleType          string          `json:"ruleType"`
	Payload           string          `json:"payload"`
	Proxy             string          `json:"proxy"`
	EffectiveProxy    string          `json:"effectiveProxy"`
	Chain             []string        `json:"chain"`
	AllMatchedIndices []int           `json:"allMatchedIndices"`
	MatchedRules      []*RuleMatchHit `json:"matchedRules"`
	Error             string          `json:"error,omitempty"`
}

type SelectableNodeItem struct {
	Name         string `json:"name"`
	Title        string `json:"title"`
	Type         string `json:"type"`
	Server       string `json:"server"`
	Delay        int    `json:"delay"`
	UDP          bool   `json:"udp"`
	DialerProxy  string `json:"dialerProxy,omitempty"`
	ProviderName string `json:"providerName,omitempty"`
	IsGroup      bool   `json:"isGroup"`
	IsCustom     bool   `json:"isCustom"`
	IsChain      bool   `json:"isChain"`
}

func resolveProxyChain(proxies map[string]C.Proxy, rootName string) ([]string, string) {
	if rootName == "" {
		return nil, ""
	}
	p, ok := proxies[rootName]
	if !ok || p == nil {
		return []string{rootName}, rootName
	}
	chain := []string{p.Name()}
	leaf := p.Name()
	g, ok := p.Adapter().(outboundgroup.ProxyGroup)
	if !ok {
		if dp := p.ProxyInfo().DialerProxy; dp != "" && !strings.HasPrefix(dp, "__chain_front__") {
			chain = append(chain, "via "+dp)
		}
		return chain, leaf
	}

	cur := g
	for depth := 0; depth < 6; depth++ {
		nextName := cur.Now()
		if nextName == "" {
			break
		}
		nextProxy, exists := proxies[nextName]
		if !exists || nextProxy == nil {
			chain = append(chain, nextName)
			leaf = nextName
			break
		}
		chain = append(chain, nextProxy.Name())
		leaf = nextProxy.Name()
		nextGroup, isGrp := nextProxy.Adapter().(outboundgroup.ProxyGroup)
		if !isGrp {
			break
		}
		cur = nextGroup
	}
	return chain, leaf
}

const maxReturnedRules = 4000

func ruleMatchesQuery(qLower string, idx int, tp, payload, proxy, resolved string) bool {
	if qLower == "" {
		return true
	}
	if strings.HasPrefix(qLower, "#") {
		idxStr := strconv.Itoa(idx + 1)
		rawIdxStr := strconv.Itoa(idx)
		needle := strings.TrimPrefix(qLower, "#")
		if needle != "" && (idxStr == needle || rawIdxStr == needle) {
			return true
		}
	}
	return strings.Contains(strings.ToLower(payload), qLower) ||
		strings.Contains(strings.ToLower(tp), qLower) ||
		strings.Contains(strings.ToLower(proxy), qLower) ||
		(resolved != "" && strings.Contains(strings.ToLower(resolved), qLower))
}

func QueryLiveRules(filterQuery string) *RulesSnapshot {
	rawRules := tunnel.Rules()
	if len(rawRules) == 0 {
		return nil
	}

	summaryOnly := filterQuery == "__SUMMARY_ONLY__"
	qLower := ""
	if !summaryOnly {
		qLower = strings.ToLower(strings.TrimSpace(filterQuery))
	}
	proxies := tunnel.Proxies()
	ruleProviders := tunnel.RuleProviders()
	resolvedCache := make(map[string]string, 32)
	resolveLeaf := func(adapterName string) string {
		if cached, ok := resolvedCache[adapterName]; ok {
			return cached
		}
		_, leaf := resolveProxyChain(proxies, adapterName)
		if leaf == adapterName {
			leaf = ""
		}
		resolvedCache[adapterName] = leaf
		return leaf
	}

	capHint := 0
	if !summaryOnly {
		capHint = len(rawRules)
		if capHint > maxReturnedRules {
			capHint = maxReturnedRules
		}
	}
	items := make([]*RuleItem, 0, capHint)
	var totalHits uint64
	hitRules := 0

	for idx, r := range rawRules {
		var disabled bool
		var hitCount, missCount uint64
		var hitAtMs int64
		inner := r
		if rw, ok := r.(C.RuleWrapper); ok {
			disabled = rw.IsDisabled()
			hitCount = rw.HitCount()
			missCount = rw.MissCount()
			if hitCount > 0 {
				t := rw.HitAt()
				if !t.IsZero() && t.Unix() > 0 {
					hitAtMs = t.UnixMilli()
				}
			}
			inner = rw.Unwrap()
		}
		if hitCount > 0 {
			hitRules++
			totalHits += hitCount
		}

		if summaryOnly || len(items) >= maxReturnedRules {
			continue
		}

		adapterName := r.Adapter()
		leafName := resolveLeaf(adapterName)
		tpStr := inner.RuleType().String()
		payloadStr := inner.Payload()
		if !ruleMatchesQuery(qLower, idx, tpStr, payloadStr, adapterName, leafName) {
			continue
		}

		size := -1
		providerBehavior := ""
		switch inner.RuleType() {
		case C.GEOIP, C.GEOSITE:
			if rg, ok := inner.(C.RuleGroup); ok {
				size = rg.GetRecodeSize()
			}
		case C.RuleSet:
			for _, pName := range inner.ProviderNames() {
				if rp, ok := ruleProviders[pName]; ok && rp != nil {
					size = rp.Count()
					providerBehavior = rp.Behavior().String()
					break
				}
			}
			if size < 0 && payloadStr != "" {
				if rp, ok := ruleProviders[payloadStr]; ok && rp != nil {
					size = rp.Count()
					providerBehavior = rp.Behavior().String()
				}
			}
		}

		items = append(items, &RuleItem{
			Index:            idx,
			Type:             tpStr,
			Payload:          payloadStr,
			Proxy:            adapterName,
			ResolvedProxy:    leafName,
			Size:             size,
			Disabled:         disabled,
			HitCount:         hitCount,
			HitAtMs:          hitAtMs,
			MissCount:        missCount,
			ProviderBehavior: providerBehavior,
		})
	}

	return &RulesSnapshot{
		Live:               true,
		Mode:               QueryMode(),
		TotalCount:         len(rawRules),
		HitRulesCount:      hitRules,
		TotalHits:          totalHits,
		RuleProvidersCount: len(ruleProviders),
		Rules:              items,
	}
}

func SetRuleDisabled(index int, disabled bool) bool {
	rules := tunnel.Rules()
	if index < 0 || index >= len(rules) {
		return false
	}
	if rw, ok := rules[index].(C.RuleWrapper); ok {
		rw.SetDisabled(disabled)
		return true
	}
	return false
}

func NormalizeRuleTarget(rawTarget string, defaultPort int) (host string, ip netip.Addr, port int, errStr string) {
	trimmed := strings.TrimSpace(rawTarget)
	if trimmed == "" {
		return "", netip.Addr{}, 0, "empty target"
	}

	port = defaultPort
	if port <= 0 || port > 65535 {
		port = 443
	}

	if strings.Contains(trimmed, "://") {
		u, err := url.Parse(trimmed)
		if err != nil {
			return "", netip.Addr{}, 0, err.Error()
		}
		h := u.Hostname()
		if h == "" {
			return "", netip.Addr{}, 0, "invalid URL host"
		}
		if pStr := u.Port(); pStr != "" {
			if pNum, err := strconv.Atoi(pStr); err == nil && pNum > 0 && pNum <= 65535 {
				port = pNum
			}
		} else if strings.EqualFold(u.Scheme, "http") && defaultPort <= 0 {
			port = 80
		} else if strings.EqualFold(u.Scheme, "https") && defaultPort <= 0 {
			port = 443
		}
		trimmed = h
	} else {
		// Strip trailing path if user pasted "example.com/path"
		if slashIdx := strings.IndexByte(trimmed, '/'); slashIdx > 0 {
			// Make sure it's not CIDR
			if _, cidrErr := netip.ParsePrefix(trimmed); cidrErr != nil {
				trimmed = trimmed[:slashIdx]
			}
		}
		if h, pStr, splitErr := net.SplitHostPort(trimmed); splitErr == nil && h != "" {
			trimmed = h
			if pNum, pErr := strconv.Atoi(pStr); pErr == nil && pNum > 0 && pNum <= 65535 {
				port = pNum
			}
		}
	}

	trimmed = strings.TrimPrefix(strings.TrimSuffix(trimmed, "]"), "[")
	if parsedIP, ipErr := netip.ParseAddr(trimmed); ipErr == nil {
		return "", parsedIP.Unmap(), port, ""
	}
	cleanHost := strings.ToLower(strings.TrimSuffix(trimmed, "."))
	return cleanHost, netip.Addr{}, port, ""
}

func MatchLiveRules(rawTarget string, network string, dstPort int) *RuleMatchResult {
	rawRules := tunnel.Rules()
	if len(rawRules) == 0 {
		return nil
	}

	host, parsedIP, port, errStr := NormalizeRuleTarget(rawTarget, dstPort)
	netUpper := "TCP"
	netEnum := C.TCP
	if strings.EqualFold(strings.TrimSpace(network), "udp") {
		netUpper = "UDP"
		netEnum = C.UDP
	}
	modeStr := QueryMode()

	if errStr != "" {
		return &RuleMatchResult{
			OK:             false,
			Live:           true,
			Mode:           modeStr,
			Network:        netUpper,
			Port:           port,
			MatchedIndex:   -1,
			AllMatchedIndices: []int{},
			MatchedRules:   []*RuleMatchHit{},
			Error:          errStr,
		}
	}

	metadata := &C.Metadata{
		NetWork: netEnum,
		Type:    C.HTTPS,
		Host:    host,
		DstIP:   parsedIP,
		DstPort: uint16(port),
	}

	proxies := tunnel.Proxies()
	var resolveOnce sync.Once
	var resolvedIPStr string

	res := &RuleMatchResult{
		OK:                true,
		Live:              true,
		Mode:              modeStr,
		NormalizedHost:    host,
		Network:           netUpper,
		Port:              port,
		MatchedIndex:      -1,
		AllMatchedIndices: make([]int, 0, 8),
		MatchedRules:      make([]*RuleMatchHit, 0, 8),
	}
	if parsedIP.IsValid() {
		res.NormalizedIP = parsedIP.String()
	}

	helper := C.RuleMatchHelper{
		ResolveIP: func() {
			// Skip expensive live DNS lookup if an earlier domain rule has already won routing
			if res.Matched {
				return
			}
			resolveOnce.Do(func() {
				if metadata.Resolved() || metadata.Host == "" {
					return
				}
				ctx, cancel := context.WithTimeout(context.Background(), 2500*time.Millisecond)
				defer cancel()
				ip, err := resolver.ResolveIP(ctx, metadata.Host)
				if err == nil && ip.IsValid() && !resolver.IsFakeIP(ip) {
					metadata.DstIP = ip.Unmap()
					resolvedIPStr = metadata.DstIP.String()
				}
			})
		},
		FindProcess: func() {},
		CheckPassRule: func(adapterName string) bool {
			adapter, ok := proxies[adapterName]
			if !ok {
				return false
			}
			for a := adapter; a != nil; a = a.Unwrap(metadata, false) {
				if a.Type() == C.Pass || a.Type() == C.PassRule {
					return true
				}
			}
			return false
		},
	}

	for idx, r := range rawRules {
		inner := r
		if rw, ok := r.(C.RuleWrapper); ok {
			if rw.IsDisabled() {
				continue
			}
			inner = rw.Unwrap()
		}

		matched, ada := inner.Match(metadata, helper)
		if !matched {
			continue
		}

		adapter, ok := proxies[ada]
		if !ok {
			continue
		}
		isPass := false
		for a := adapter; a != nil; a = a.Unwrap(metadata, false) {
			if a.Type() == C.Pass || a.Type() == C.PassRule {
				isPass = true
				break
			}
		}
		if isPass {
			continue
		}
		if metadata.NetWork == C.UDP && !adapter.SupportUDP() {
			continue
		}

		res.AllMatchedIndices = append(res.AllMatchedIndices, idx)
		if len(res.MatchedRules) < 25 {
			_, leaf := resolveProxyChain(proxies, ada)
			if leaf == ada {
				leaf = ""
			}
			res.MatchedRules = append(res.MatchedRules, &RuleMatchHit{
				Index:         idx,
				Type:          inner.RuleType().String(),
				Payload:       inner.Payload(),
				Proxy:         ada,
				ResolvedProxy: leaf,
			})
		}

		if !res.Matched {
			res.Matched = true
			res.MatchedIndex = idx
			res.RuleType = inner.RuleType().String()
			res.Payload = inner.Payload()
			res.Proxy = ada
		}
	}

	res.ResolvedIP = resolvedIPStr
	if !res.Matched {
		res.Proxy = "DIRECT"
		res.RuleType = "FallbackDirect"
	}

	switch tunnel.Mode() {
	case tunnel.Global:
		res.EffectiveProxy = "GLOBAL"
		res.Chain, _ = resolveProxyChain(proxies, "GLOBAL")
	case tunnel.Direct:
		res.EffectiveProxy = "DIRECT"
		res.Chain = []string{"DIRECT"}
	default:
		res.EffectiveProxy = res.Proxy
		res.Chain, _ = resolveProxyChain(proxies, res.Proxy)
	}

	return res
}

func QueryLiveSelectableNodes(customNames map[string]bool, chainNames map[string]bool) []*SelectableNodeItem {
	proxies := tunnel.Proxies()
	if len(proxies) == 0 {
		return nil
	}

	seen := make(map[string]bool, 128)
	out := make([]*SelectableNodeItem, 0, 128)

	isBuiltInSkip := func(name string, tp C.AdapterType) bool {
		if strings.HasPrefix(name, "__chain_front__") {
			return true
		}
		switch name {
		case "DIRECT", "REJECT", "REJECT-DROP", "COMPATIBLE", "PASS", "PASS-RULE", "GLOBAL":
			return true
		}
		switch tp {
		case C.Direct, C.Reject, C.RejectDrop, C.Compatible, C.Pass, C.PassRule:
			return true
		}
		return false
	}

	extractDelay := func(px C.Proxy) int {
		return ResolveProxyDelay(px)
	}

	// 1. Concrete proxies & selectable groups from top-level tunnel.Proxies()
	for name, px := range proxies {
		if px == nil || isBuiltInSkip(name, px.Type()) {
			continue
		}
		_, isGrp := px.Adapter().(outboundgroup.ProxyGroup)
		if isGrp {
			if g, ok := px.Adapter().(outboundgroup.ProxyGroup); ok && g.Hidden() {
				continue
			}
		}
		info := px.ProxyInfo()
		dp := info.DialerProxy
		if strings.HasPrefix(dp, "__chain_front__") {
			dp = strings.TrimPrefix(dp, "__chain_front__")
		}
		seen[name] = true
		out = append(out, &SelectableNodeItem{
			Name:         name,
			Title:        name,
			Type:         px.Type().String(),
			Server:       px.Addr(),
			Delay:        extractDelay(px),
			UDP:          px.SupportUDP(),
			DialerProxy:  dp,
			ProviderName: info.ProviderName,
			IsGroup:      isGrp,
			IsCustom:     customNames[name],
			IsChain:      chainNames[name] || dp != "",
		})
	}

	// 2. Concrete nodes from non-compatible ProxyProviders
	for provName, prov := range tunnel.Providers() {
		if prov == nil || prov.VehicleType() == P.Compatible {
			continue
		}
		for _, px := range prov.Proxies() {
			if px == nil {
				continue
			}
			name := px.Name()
			if seen[name] || isBuiltInSkip(name, px.Type()) {
				continue
			}
			if _, isGrp := px.Adapter().(outboundgroup.ProxyGroup); isGrp {
				continue
			}
			info := px.ProxyInfo()
			dp := info.DialerProxy
			if strings.HasPrefix(dp, "__chain_front__") {
				dp = strings.TrimPrefix(dp, "__chain_front__")
			}
			seen[name] = true
			out = append(out, &SelectableNodeItem{
				Name:         name,
				Title:        name,
				Type:         px.Type().String(),
				Server:       px.Addr(),
				Delay:        extractDelay(px),
				UDP:          px.SupportUDP(),
				DialerProxy:  dp,
				ProviderName: provName,
				IsGroup:      false,
				IsCustom:     customNames[name],
				IsChain:      chainNames[name] || dp != "",
			})
		}
	}

	sort.SliceStable(out, func(i, j int) bool {
		a, b := out[i], out[j]
		if a.IsGroup != b.IsGroup {
			return !a.IsGroup // Concrete nodes first, groups second
		}
		if a.IsCustom != b.IsCustom {
			return a.IsCustom
		}
		if a.IsChain != b.IsChain {
			return !a.IsChain // Non-chain raw nodes before existing chains for picking
		}
		return strings.Compare(a.Name, b.Name) < 0
	})

	return out
}
