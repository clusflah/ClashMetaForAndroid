package config

import (
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/netip"
	"net/url"
	"os"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"

	"cfa/native/app"
	"cfa/native/tunnel"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/common/convert"
	"github.com/metacubex/mihomo/common/utils"
	"github.com/metacubex/mihomo/common/yaml"
	"github.com/metacubex/mihomo/config"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/log"
	RC "github.com/metacubex/mihomo/rules/common"
	T "github.com/metacubex/mihomo/tunnel"
)

const defaultCustomTopology = `{"nodes":[],"chains":[]}`

type CustomNodeEntry struct {
	ID         string `json:"id"`
	Name       string `json:"name"`
	Type       string `json:"type"`
	Server     string `json:"server"`
	Port       int    `json:"port"`
	UDP        bool   `json:"udp"`
	TLS        bool   `json:"tls"`
	Network    string `json:"network,omitempty"`
	Enabled    bool   `json:"enabled"`
	SourceURI  string `json:"sourceUri,omitempty"`
	ConfigJSON string `json:"configJson"`
	CreatedAt  int64  `json:"createdAt"`
}

type ProxyChainEntry struct {
	ID          string `json:"id"`
	Name        string `json:"name"`
	FrontNode   string `json:"frontNode"`
	LandingNode string `json:"landingNode"`
	Enabled     bool   `json:"enabled"`
	TargetGroup string `json:"targetGroup,omitempty"`
	CreatedAt   int64  `json:"createdAt"`
}

type CustomTopology struct {
	Nodes  []CustomNodeEntry `json:"nodes"`
	Chains []ProxyChainEntry `json:"chains"`
}

type ParseNodesResponse struct {
	OK    bool              `json:"ok"`
	Nodes []CustomNodeEntry `json:"nodes"`
	Error string            `json:"error,omitempty"`
}

func customTopologyPath() string {
	return C.Path.Resolve("custom_topology.json")
}

func ReadCustomTopology() string {
	file, err := os.OpenFile(customTopologyPath(), os.O_RDONLY, 0600)
	if err != nil {
		return defaultCustomTopology
	}
	defer file.Close()

	buf, err := io.ReadAll(file)
	if err != nil || len(strings.TrimSpace(string(buf))) == 0 {
		return defaultCustomTopology
	}
	return string(buf)
}

func WriteCustomTopology(content string) {
	file, err := os.OpenFile(customTopologyPath(), os.O_WRONLY|os.O_TRUNC|os.O_CREATE, 0600)
	if err != nil {
		return
	}
	defer file.Close()
	_, _ = file.Write([]byte(content))
}

func ClearCustomTopology() {
	_ = os.Remove(customTopologyPath())
}

func ParseCustomTopology() CustomTopology {
	var topo CustomTopology
	raw := ReadCustomTopology()
	if raw == "" {
		return topo
	}
	_ = json.Unmarshal([]byte(raw), &topo)
	return topo
}

func CustomAndChainNameSets() (map[string]bool, map[string]bool) {
	topo := ParseCustomTopology()
	cMap := make(map[string]bool, len(topo.Nodes))
	chMap := make(map[string]bool, len(topo.Chains))
	for _, n := range topo.Nodes {
		if n.Name != "" {
			cMap[n.Name] = true
		}
	}
	for _, c := range topo.Chains {
		name := strings.TrimSpace(c.Name)
		if name == "" && c.FrontNode != "" && c.LandingNode != "" {
			name = fmt.Sprintf("⛓️ %s ➔ %s", c.FrontNode, c.LandingNode)
		}
		if name != "" {
			chMap[name] = true
		}
	}
	return cMap, chMap
}

func extractIntPort(v any) int {
	switch p := v.(type) {
	case int:
		return p
	case int64:
		return int(p)
	case float64:
		return int(p)
	case string:
		n, _ := strconv.Atoi(strings.TrimSpace(p))
		return n
	default:
		return 0
	}
}

func extractBoolField(v any, def bool) bool {
	switch b := v.(type) {
	case bool:
		return b
	case string:
		parsed, err := strconv.ParseBool(strings.TrimSpace(b))
		if err == nil {
			return parsed
		}
		return def
	default:
		return def
	}
}

func normalizeValueForJSON(v any) any {
	switch val := v.(type) {
	case map[string]any:
		out := make(map[string]any, len(val))
		for k, sub := range val {
			out[k] = normalizeValueForJSON(sub)
		}
		return out
	case map[any]any:
		out := make(map[string]any, len(val))
		for k, sub := range val {
			out[fmt.Sprint(k)] = normalizeValueForJSON(sub)
		}
		return out
	case []any:
		out := make([]any, len(val))
		for i, sub := range val {
			out[i] = normalizeValueForJSON(sub)
		}
		return out
	default:
		return val
	}
}

func tryParseSpecialLine(line string) (map[string]any, bool) {
	trimmed := strings.TrimSpace(line)
	if trimmed == "" || strings.HasPrefix(trimmed, "#") {
		return nil, false
	}

	lower := strings.ToLower(trimmed)

	// 1. Explicit plain-credential socks5/http URLs so user:pass is never mangled by base64 guessing
	if strings.HasPrefix(lower, "socks5://") || strings.HasPrefix(lower, "socks://") ||
		strings.HasPrefix(lower, "socks5h://") || strings.HasPrefix(lower, "http://") ||
		strings.HasPrefix(lower, "https://") {
		u, err := url.Parse(trimmed)
		if err == nil && u.Hostname() != "" && u.Port() != "" && u.User != nil {
			if pass, hasPass := u.User.Password(); hasPass {
				user, _ := url.QueryUnescape(u.User.Username())
				unescPass, _ := url.QueryUnescape(pass)
				remarks, _ := url.QueryUnescape(u.Fragment)
				if remarks == "" {
					remarks = fmt.Sprintf("%s:%s", u.Hostname(), u.Port())
				}
				tp := "socks5"
				isTLS := false
				if strings.HasPrefix(lower, "http://") {
					tp = "http"
				} else if strings.HasPrefix(lower, "https://") {
					tp = "http"
					isTLS = true
				}
				portNum, _ := strconv.Atoi(u.Port())
				m := map[string]any{
					"name":             remarks,
					"type":             tp,
					"server":           u.Hostname(),
					"port":             portNum,
					"username":         user,
					"password":         unescPass,
					"udp":              tp == "socks5",
					"tls":              isTLS,
					"skip-cert-verify": true,
				}
				return m, true
			}
		}
	}

	// 2. WireGuard share URI: wireguard://privateKey@server:port?address=10.x.x.x/32&publickey=...&mtu=1420#Name
	if strings.HasPrefix(lower, "wireguard://") || strings.HasPrefix(lower, "wg://") {
		u, err := url.Parse(trimmed)
		if err == nil && u.Hostname() != "" && u.Port() != "" {
			privKey, _ := url.QueryUnescape(u.User.Username())
			q := u.Query()
			pubKey := q.Get("publickey")
			if pubKey == "" {
				pubKey = q.Get("public-key")
			}
			addrRaw := q.Get("address")
			if addrRaw == "" {
				addrRaw = "10.0.0.2/32"
			}
			ipPart := strings.Split(addrRaw, ",")[0]
			ipPart = strings.Split(strings.TrimSpace(ipPart), "/")[0]
			remarks, _ := url.QueryUnescape(u.Fragment)
			if remarks == "" {
				remarks = fmt.Sprintf("WG-%s:%s", u.Hostname(), u.Port())
			}
			portNum, _ := strconv.Atoi(u.Port())
			wg := map[string]any{
				"name":               remarks,
				"type":               "wireguard",
				"server":             u.Hostname(),
				"port":               portNum,
				"ip":                 ipPart,
				"private-key":        privKey,
				"public-key":         pubKey,
				"udp":                true,
				"remote-dns-resolve": true,
			}
			if psk := q.Get("presharedkey"); psk != "" {
				wg["pre-shared-key"] = psk
			}
			if mtuStr := q.Get("mtu"); mtuStr != "" {
				if mtu, err := strconv.Atoi(mtuStr); err == nil && mtu > 0 {
					wg["mtu"] = mtu
				}
			}
			if reservedStr := q.Get("reserved"); reservedStr != "" {
				parts := strings.Split(reservedStr, ",")
				if len(parts) == 3 {
					b0, e0 := strconv.Atoi(strings.TrimSpace(parts[0]))
					b1, e1 := strconv.Atoi(strings.TrimSpace(parts[1]))
					b2, e2 := strconv.Atoi(strings.TrimSpace(parts[2]))
					if e0 == nil && e1 == nil && e2 == nil {
						wg["reserved"] = []int{b0, b1, b2}
					}
				}
			}
			return wg, true
		}
	}

	// 3. Residential landing shorthand: host:port:username:password (defaults to socks5)
	if !strings.Contains(trimmed, "://") && !strings.Contains(trimmed, " ") && !strings.HasPrefix(trimmed, "{") && !strings.HasPrefix(trimmed, "-") {
		parts := strings.Split(trimmed, ":")
		if len(parts) == 4 {
			host := strings.TrimSpace(parts[0])
			portNum, pErr := strconv.Atoi(strings.TrimSpace(parts[1]))
			user := strings.TrimSpace(parts[2])
			pass := strings.TrimSpace(parts[3])
			if host != "" && pErr == nil && portNum > 0 && portNum <= 65535 && user != "" {
				return map[string]any{
					"name":     fmt.Sprintf("Socks5-%s:%d", host, portNum),
					"type":     "socks5",
					"server":   host,
					"port":     portNum,
					"username": user,
					"password": pass,
					"udp":      true,
				}, true
			}
		}
	}

	return nil, false
}

func parseRawProxyMaps(rawInput string) ([]map[string]any, error) {
	trimmed := strings.TrimSpace(rawInput)
	if trimmed == "" {
		return nil, fmt.Errorf("empty node input")
	}

	// 1. Check line-by-line special URIs / shorthand + standard ConvertsV2Ray
	lines := strings.Split(trimmed, "\n")
	specialMaps := make([]map[string]any, 0)
	remainingLines := make([]string, 0, len(lines))
	for _, line := range lines {
		l := strings.TrimSpace(line)
		if l == "" || strings.HasPrefix(l, "#") {
			continue
		}
		if m, ok := tryParseSpecialLine(l); ok {
			specialMaps = append(specialMaps, m)
		} else {
			remainingLines = append(remainingLines, l)
		}
	}

	if len(remainingLines) > 0 {
		joined := strings.Join(remainingLines, "\n")
		if v2Maps, err := convert.ConvertsV2Ray([]byte(joined)); err == nil && len(v2Maps) > 0 {
			return append(specialMaps, v2Maps...), nil
		}
	} else if len(specialMaps) > 0 {
		return specialMaps, nil
	}

	// 2. Try YAML / JSON parsing: full Clash config (`proxies:`), list (`- name: ...`), or single proxy object (`name: ...`)
	var asRawCfg config.RawConfig
	if err := yaml.Unmarshal([]byte(trimmed), &asRawCfg); err == nil && len(asRawCfg.Proxy) > 0 {
		return append(specialMaps, asRawCfg.Proxy...), nil
	}

	var asList []map[string]any
	if err := yaml.Unmarshal([]byte(trimmed), &asList); err == nil && len(asList) > 0 {
		validList := make([]map[string]any, 0, len(asList))
		for _, item := range asList {
			norm, _ := normalizeValueForJSON(item).(map[string]any)
			if norm != nil && norm["type"] != nil {
				validList = append(validList, norm)
			}
		}
		if len(validList) > 0 {
			return append(specialMaps, validList...), nil
		}
	}

	var asSingle map[string]any
	if err := yaml.Unmarshal([]byte(trimmed), &asSingle); err == nil && len(asSingle) > 0 {
		norm, _ := normalizeValueForJSON(asSingle).(map[string]any)
		if norm != nil && norm["type"] != nil {
			return append(specialMaps, norm), nil
		}
	}

	if len(specialMaps) > 0 {
		return specialMaps, nil
	}

	return nil, fmt.Errorf("unrecognized node format (supported: vless/vmess/ss/ssr/trojan/hy2/tuic/socks5/http/anytls/wireguard URI, host:port:user:pass, or Clash YAML)")
}

func ParseCustomNodesInput(rawInput string, customName string) *ParseNodesResponse {
	maps, err := parseRawProxyMaps(rawInput)
	if err != nil {
		return &ParseNodesResponse{OK: false, Nodes: []CustomNodeEntry{}, Error: err.Error()}
	}

	nowMs := time.Now().UnixMilli()
	overrideName := strings.TrimSpace(customName)
	entries := make([]CustomNodeEntry, 0, len(maps))

	for idx, rawMap := range maps {
		norm, _ := normalizeValueForJSON(rawMap).(map[string]any)
		if norm == nil {
			continue
		}

		if overrideName != "" {
			if len(maps) == 1 {
				norm["name"] = overrideName
			} else {
				norm["name"] = fmt.Sprintf("%s-%02d", overrideName, idx+1)
			}
		}

		nameStr, _ := norm["name"].(string)
		nameStr = strings.TrimSpace(nameStr)
		if nameStr == "" {
			tp, _ := norm["type"].(string)
			srv, _ := norm["server"].(string)
			nameStr = fmt.Sprintf("%s-%s", strings.ToUpper(tp), srv)
			norm["name"] = nameStr
		}

		// Validate against Mihomo's real proxy adapter parser
		parsedProxy, parseErr := adapter.ParseProxy(norm, adapter.WithTunnelForAPI(T.Tunnel))
		if parseErr != nil {
			return &ParseNodesResponse{
				OK:    false,
				Nodes: []CustomNodeEntry{},
				Error: fmt.Sprintf("[%s] %s", nameStr, parseErr.Error()),
			}
		}

		cfgBytes, mErr := json.Marshal(norm)
		if mErr != nil {
			return &ParseNodesResponse{OK: false, Nodes: []CustomNodeEntry{}, Error: mErr.Error()}
		}

		serverStr, _ := norm["server"].(string)
		netStr, _ := norm["network"].(string)
		entries = append(entries, CustomNodeEntry{
			ID:         utils.NewUUIDV4().String(),
			Name:       parsedProxy.Name(),
			Type:       parsedProxy.Type().String(),
			Server:     serverStr,
			Port:       extractIntPort(norm["port"]),
			UDP:        parsedProxy.SupportUDP(),
			TLS:        extractBoolField(norm["tls"], false),
			Network:    netStr,
			Enabled:    true,
			SourceURI:  "",
			ConfigJSON: string(cfgBytes),
			CreatedAt:  nowMs + int64(idx),
		})
	}

	if len(entries) == 0 {
		return &ParseNodesResponse{OK: false, Nodes: []CustomNodeEntry{}, Error: "no valid proxy nodes found"}
	}

	return &ParseNodesResponse{
		OK:    true,
		Nodes: entries,
	}
}

func cloneProxyMap(src map[string]any) map[string]any {
	raw, err := json.Marshal(src)
	if err != nil {
		cp := make(map[string]any, len(src))
		for k, v := range src {
			cp[k] = v
		}
		return cp
	}
	var dst map[string]any
	if err := json.Unmarshal(raw, &dst); err != nil {
		return map[string]any{}
	}
	return dst
}

func readProviderProxyMaps(cfg *config.RawConfig) map[string]map[string]any {
	result := make(map[string]map[string]any)
	for provName, prov := range cfg.ProxyProvider {
		if payload, ok := prov["payload"].([]any); ok {
			for _, item := range payload {
				if m, ok := normalizeValueForJSON(item).(map[string]any); ok {
					if n, _ := m["name"].(string); n != "" {
						m["_provider"] = provName
						result[n] = m
					}
				}
			}
		}
		pathStr, _ := prov["path"].(string)
		if pathStr == "" {
			continue
		}
		data, err := os.ReadFile(pathStr)
		if err != nil || len(data) == 0 {
			continue
		}
		var subCfg struct {
			Proxies []map[string]any `yaml:"proxies"`
		}
		if err := yaml.Unmarshal(data, &subCfg); err == nil && len(subCfg.Proxies) > 0 {
			for _, m := range subCfg.Proxies {
				norm, _ := normalizeValueForJSON(m).(map[string]any)
				if norm != nil {
					if n, _ := norm["name"].(string); n != "" {
						norm["_provider"] = provName
						result[n] = norm
					}
				}
			}
			continue
		}
		if v2Maps, err := convert.ConvertsV2Ray(data); err == nil {
			for _, m := range v2Maps {
				if n, _ := m["name"].(string); n != "" {
					m["_provider"] = provName
					result[n] = m
				}
			}
		}
	}
	return result
}

func isPureBuiltInRejectOrDirectGroup(group map[string]any) bool {
	if _, hasUse := group["use"]; hasUse {
		return false
	}
	if incAll, _ := group["include-all"].(bool); incAll {
		return false
	}
	if incProxies, _ := group["include-all-proxies"].(bool); incProxies {
		return false
	}
	rawList, ok := group["proxies"].([]any)
	if !ok || len(rawList) == 0 {
		return false
	}
	for _, item := range rawList {
		s, _ := item.(string)
		switch strings.ToUpper(strings.TrimSpace(s)) {
		case "DIRECT", "REJECT", "REJECT-DROP", "PASS", "PASS-RULE", "COMPATIBLE":
		default:
			return false
		}
	}
	return true
}

func groupCoversAllProxiesUnfiltered(group map[string]any) bool {
	incAll, _ := group["include-all"].(bool)
	incProxies, _ := group["include-all-proxies"].(bool)
	if !incAll && !incProxies {
		return false
	}
	filterStr, _ := group["filter"].(string)
	excStr, _ := group["exclude-filter"].(string)
	return strings.TrimSpace(filterStr) == "" && strings.TrimSpace(excStr) == ""
}

func insertNodesIntoGroup(group map[string]any, namesToPrepend []string) {
	if len(namesToPrepend) == 0 {
		return
	}
	var existing []any
	if raw, ok := group["proxies"].([]any); ok {
		existing = raw
	} else if rawStrs, ok := group["proxies"].([]string); ok {
		existing = make([]any, len(rawStrs))
		for i, s := range rawStrs {
			existing[i] = s
		}
	}

	present := make(map[string]bool, len(existing))
	for _, v := range existing {
		if s, ok := v.(string); ok {
			present[s] = true
		}
	}

	toAdd := make([]any, 0, len(namesToPrepend))
	for _, n := range namesToPrepend {
		if !present[n] {
			toAdd = append(toAdd, n)
			present[n] = true
		}
	}
	if len(toAdd) == 0 {
		return
	}

	merged := make([]any, 0, len(toAdd)+len(existing))
	merged = append(merged, toAdd...)
	merged = append(merged, existing...)
	group["proxies"] = merged
}

func patchCustomTopology(cfg *config.RawConfig, _ string) error {
	topo := ParseCustomTopology()
	hasActiveNodes := false
	for _, n := range topo.Nodes {
		if n.Enabled && n.ConfigJSON != "" {
			hasActiveNodes = true
			break
		}
	}
	hasActiveChains := false
	for _, c := range topo.Chains {
		if c.Enabled && c.FrontNode != "" && c.LandingNode != "" {
			hasActiveChains = true
			break
		}
	}
	if !hasActiveNodes && !hasActiveChains {
		return nil
	}

	rawProxyByName := make(map[string]map[string]any, len(cfg.Proxy)+len(topo.Nodes))
	groupNames := make(map[string]bool, len(cfg.ProxyGroup)+4)
	groupNames["GLOBAL"] = true

	for _, g := range cfg.ProxyGroup {
		if gName, _ := g["name"].(string); gName != "" {
			groupNames[gName] = true
		}
	}
	for _, p := range cfg.Proxy {
		if pName, _ := p["name"].(string); pName != "" {
			rawProxyByName[pName] = p
		}
	}

	injectedCustomNames := make([]string, 0, len(topo.Nodes))

	// 1. Inject enabled Custom Single Nodes
	for _, n := range topo.Nodes {
		if !n.Enabled || strings.TrimSpace(n.ConfigJSON) == "" {
			continue
		}
		var nodeMap map[string]any
		if err := json.Unmarshal([]byte(n.ConfigJSON), &nodeMap); err != nil || len(nodeMap) == 0 {
			log.Warnln("Custom node [%s] invalid JSON: %v", n.Name, err)
			continue
		}
		finalName := strings.TrimSpace(n.Name)
		if finalName == "" {
			finalName, _ = nodeMap["name"].(string)
		}
		if finalName == "" {
			continue
		}
		if groupNames[finalName] {
			finalName = finalName + " (节点)"
		}
		nodeMap["name"] = finalName

		if _, err := adapter.ParseProxy(nodeMap, adapter.WithTunnelForAPI(T.Tunnel)); err != nil {
			log.Warnln("Custom node [%s] parse skipped: %v", finalName, err)
			continue
		}

		if _, exists := rawProxyByName[finalName]; exists {
			// Replace existing raw proxy with same name
			for i, existing := range cfg.Proxy {
				if en, _ := existing["name"].(string); en == finalName {
					cfg.Proxy[i] = nodeMap
					break
				}
			}
		} else {
			cfg.Proxy = append(cfg.Proxy, nodeMap)
		}
		rawProxyByName[finalName] = nodeMap
		injectedCustomNames = append(injectedCustomNames, finalName)
	}

	// 2. Synthesize enabled Front -> Landing Chain Proxies
	type chainPlacement struct {
		name        string
		targetGroup string
	}
	injectedChains := make([]chainPlacement, 0, len(topo.Chains))

	if hasActiveChains {
		var providerProxies map[string]map[string]any
		ensureProviderProxies := func() map[string]map[string]any {
			if providerProxies == nil {
				providerProxies = readProviderProxyMaps(cfg)
			}
			return providerProxies
		}

		dialerGraph := make(map[string]string)
		for pName, pMap := range rawProxyByName {
			if dp, _ := pMap["dialer-proxy"].(string); dp != "" {
				dialerGraph[pName] = dp
			}
		}

		wouldCycle := func(newNode, frontRef string) bool {
			cur := frontRef
			for step := 0; step < 32 && cur != ""; step++ {
				if cur == newNode {
					return true
				}
				cur = dialerGraph[cur]
			}
			return false
		}

		for _, ch := range topo.Chains {
			if !ch.Enabled {
				continue
			}
			front := strings.TrimSpace(ch.FrontNode)
			landing := strings.TrimSpace(ch.LandingNode)
			if front == "" || landing == "" || front == landing {
				continue
			}

			// Locate landing raw proxy map (must be a concrete proxy, not a group)
			landingSrc, ok := rawProxyByName[landing]
			if !ok {
				if provMap, ok2 := ensureProviderProxies()[landing]; ok2 {
					landingSrc = provMap
				}
			}
			if landingSrc == nil {
				log.Warnln("Chain proxy [%s]: landing node [%s] not found, skipping", ch.Name, landing)
				continue
			}

			// Ensure front node exists in top-level proxies (either raw proxy or proxy group)
			frontRef := front
			if _, inRaw := rawProxyByName[front]; !inRaw && !groupNames[front] {
				if provFront, ok2 := ensureProviderProxies()[front]; ok2 {
					helperName := "__chain_front__" + front
					if _, helperExists := rawProxyByName[helperName]; !helperExists {
						frontCopy := cloneProxyMap(provFront)
						delete(frontCopy, "_provider")
						frontCopy["name"] = helperName
						if _, err := adapter.ParseProxy(frontCopy, adapter.WithTunnelForAPI(T.Tunnel)); err == nil {
							cfg.Proxy = append(cfg.Proxy, frontCopy)
							rawProxyByName[helperName] = frontCopy
						} else {
							log.Warnln("Chain proxy [%s]: front provider node [%s] invalid: %v", ch.Name, front, err)
							continue
						}
					}
					frontRef = helperName
				} else {
					log.Warnln("Chain proxy [%s]: front node [%s] not found, skipping", ch.Name, front)
					continue
				}
			}

			chainName := strings.TrimSpace(ch.Name)
			if chainName == "" {
				chainName = fmt.Sprintf("⛓️ %s ➔ %s", front, landing)
			}
			if groupNames[chainName] || rawProxyByName[chainName] != nil {
				chainName = chainName + " [链式]"
			}

			if wouldCycle(chainName, frontRef) {
				log.Warnln("Chain proxy [%s] skipped due to dialer-proxy cycle", chainName)
				continue
			}

			chainedMap := cloneProxyMap(landingSrc)
			delete(chainedMap, "_provider")
			delete(chainedMap, "interface-name")
			delete(chainedMap, "routing-mark")
			chainedMap["name"] = chainName
			chainedMap["dialer-proxy"] = frontRef

			if _, err := adapter.ParseProxy(chainedMap, adapter.WithTunnelForAPI(T.Tunnel)); err != nil {
				log.Warnln("Chain proxy [%s] parse error: %v", chainName, err)
				continue
			}

			cfg.Proxy = append(cfg.Proxy, chainedMap)
			rawProxyByName[chainName] = chainedMap
			dialerGraph[chainName] = frontRef
			injectedChains = append(injectedChains, chainPlacement{
				name:        chainName,
				targetGroup: strings.TrimSpace(ch.TargetGroup),
			})
		}
	}

	if len(injectedCustomNames) == 0 && len(injectedChains) == 0 {
		return nil
	}

	// 3. Ensure proxy-groups and basic rules exist if user started from an empty/standalone profile
	if len(cfg.ProxyGroup) == 0 && len(cfg.Proxy) > 0 {
		allNames := make([]any, 0, len(cfg.Proxy)+2)
		autoNames := make([]any, 0, len(cfg.Proxy))
		for _, p := range cfg.Proxy {
			n, _ := p["name"].(string)
			if n == "" || strings.HasPrefix(n, "__chain_front__") {
				continue
			}
			allNames = append(allNames, n)
			autoNames = append(autoNames, n)
		}
		mainProxies := make([]any, 0, len(allNames)+2)
		if len(autoNames) > 1 {
			mainProxies = append(mainProxies, "♻️ 自动选择")
		}
		mainProxies = append(mainProxies, allNames...)
		mainProxies = append(mainProxies, "DIRECT")

		cfg.ProxyGroup = append(cfg.ProxyGroup, map[string]any{
			"name":    "🚀 节点选择",
			"type":    "select",
			"proxies": mainProxies,
		})
		if len(autoNames) > 1 {
			cfg.ProxyGroup = append(cfg.ProxyGroup, map[string]any{
				"name":     "♻️ 自动选择",
				"type":     "url-test",
				"proxies":  autoNames,
				"url":      app.DelayTestUrl(),
				"interval": 300,
			})
		}
		if len(cfg.Rule) == 0 {
			cfg.Rule = []string{
				"IP-CIDR,127.0.0.0/8,DIRECT,no-resolve",
				"IP-CIDR,192.168.0.0/16,DIRECT,no-resolve",
				"IP-CIDR,10.0.0.0/8,DIRECT,no-resolve",
				"IP-CIDR,172.16.0.0/12,DIRECT,no-resolve",
				"GEOIP,CN,DIRECT",
				"MATCH,🚀 节点选择",
			}
		}
		return nil
	}

	// 4. Inject Chain Proxies & Custom Single Nodes into existing selectable proxy-groups
	hasSelectGroup := false
	for _, g := range cfg.ProxyGroup {
		gType, _ := g["type"].(string)
		if strings.EqualFold(gType, "select") && !isPureBuiltInRejectOrDirectGroup(g) {
			hasSelectGroup = true
			break
		}
	}

	for _, g := range cfg.ProxyGroup {
		gName, _ := g["name"].(string)
		gType, _ := g["type"].(string)
		if isPureBuiltInRejectOrDirectGroup(g) {
			continue
		}

		isSelect := strings.EqualFold(gType, "select")
		isFallbackAuto := !hasSelectGroup && (strings.EqualFold(gType, "url-test") || strings.EqualFold(gType, "fallback"))

		toInsert := make([]string, 0, len(injectedChains)+len(injectedCustomNames))
		for _, ch := range injectedChains {
			if ch.targetGroup != "" {
				if ch.targetGroup == gName && !groupCoversAllProxiesUnfiltered(g) {
					toInsert = append(toInsert, ch.name)
				}
			} else if (isSelect || isFallbackAuto) && !groupCoversAllProxiesUnfiltered(g) {
				toInsert = append(toInsert, ch.name)
			}
		}
		if (isSelect || isFallbackAuto) && !groupCoversAllProxiesUnfiltered(g) {
			toInsert = append(toInsert, injectedCustomNames...)
		}

		insertNodesIntoGroup(g, toInsert)
	}

	return nil
}

func QueryOfflineSelectableNodes(profilePath string) []*tunnel.SelectableNodeItem {
	customNames, chainNames := CustomAndChainNameSets()
	topo := ParseCustomTopology()
	seen := make(map[string]bool, 64)
	out := make([]*tunnel.SelectableNodeItem, 0, 64)

	// 1. Enabled custom nodes first
	for _, n := range topo.Nodes {
		if !n.Enabled || n.Name == "" || seen[n.Name] {
			continue
		}
		seen[n.Name] = true
		addr := n.Server
		if n.Port > 0 && addr != "" {
			addr = fmt.Sprintf("%s:%d", addr, n.Port)
		}
		out = append(out, &tunnel.SelectableNodeItem{
			Name:     n.Name,
			Title:    n.Name,
			Type:     n.Type,
			Server:   addr,
			Delay:    0,
			UDP:      n.UDP,
			IsGroup:  false,
			IsCustom: true,
			IsChain:  false,
		})
	}

	if strings.TrimSpace(profilePath) == "" {
		return out
	}

	rawCfg, err := UnmarshalAndPatch(profilePath)
	if err != nil || rawCfg == nil {
		return out
	}

	for _, p := range rawCfg.Proxy {
		name, _ := p["name"].(string)
		if name == "" || seen[name] || strings.HasPrefix(name, "__chain_front__") {
			continue
		}
		tp, _ := p["type"].(string)
		srv, _ := p["server"].(string)
		port := extractIntPort(p["port"])
		addr := srv
		if port > 0 && srv != "" {
			addr = fmt.Sprintf("%s:%d", srv, port)
		}
		dp, _ := p["dialer-proxy"].(string)
		if strings.HasPrefix(dp, "__chain_front__") {
			dp = strings.TrimPrefix(dp, "__chain_front__")
		}
		seen[name] = true
		out = append(out, &tunnel.SelectableNodeItem{
			Name:        name,
			Title:       name,
			Type:        tp,
			Server:      addr,
			Delay:       0,
			UDP:         extractBoolField(p["udp"], true),
			DialerProxy: dp,
			IsGroup:     false,
			IsCustom:    customNames[name],
			IsChain:     chainNames[name] || dp != "",
		})
	}

	provMaps := readProviderProxyMaps(rawCfg)
	provKeys := make([]string, 0, len(provMaps))
	for k := range provMaps {
		provKeys = append(provKeys, k)
	}
	sort.Strings(provKeys)
	for _, name := range provKeys {
		if seen[name] {
			continue
		}
		p := provMaps[name]
		tp, _ := p["type"].(string)
		srv, _ := p["server"].(string)
		port := extractIntPort(p["port"])
		provName, _ := p["_provider"].(string)
		addr := srv
		if port > 0 && srv != "" {
			addr = fmt.Sprintf("%s:%d", srv, port)
		}
		seen[name] = true
		out = append(out, &tunnel.SelectableNodeItem{
			Name:         name,
			Title:        name,
			Type:         tp,
			Server:       addr,
			Delay:        0,
			UDP:          extractBoolField(p["udp"], true),
			ProviderName: provName,
			IsGroup:      false,
			IsCustom:     false,
			IsChain:      false,
		})
	}

	for _, g := range rawCfg.ProxyGroup {
		gName, _ := g["name"].(string)
		gType, _ := g["type"].(string)
		if gName == "" || seen[gName] || isPureBuiltInRejectOrDirectGroup(g) {
			continue
		}
		seen[gName] = true
		out = append(out, &tunnel.SelectableNodeItem{
			Name:    gName,
			Title:   gName,
			Type:    gType,
			IsGroup: true,
		})
	}

	return out
}

func canonicalRuleTypeName(rawUpper string) string {
	switch rawUpper {
	case "DOMAIN":
		return "Domain"
	case "DOMAIN-SUFFIX":
		return "DomainSuffix"
	case "DOMAIN-KEYWORD":
		return "DomainKeyword"
	case "DOMAIN-REGEX":
		return "DomainRegex"
	case "DOMAIN-WILDCARD":
		return "DomainWildcard"
	case "GEOSITE":
		return "GeoSite"
	case "GEOIP":
		return "GeoIP"
	case "SRC-GEOIP":
		return "SrcGeoIP"
	case "IP-ASN":
		return "IPASN"
	case "IP-CIDR", "IP-CIDR6":
		return "IPCIDR"
	case "SRC-IP-CIDR":
		return "SrcIPCIDR"
	case "DST-PORT":
		return "DstPort"
	case "SRC-PORT":
		return "SrcPort"
	case "IN-PORT":
		return "InPort"
	case "PROCESS-NAME":
		return "ProcessName"
	case "PROCESS-PATH":
		return "ProcessPath"
	case "RULE-SET":
		return "RuleSet"
	case "SUB-RULE":
		return "SubRules"
	case "MATCH":
		return "Match"
	default:
		return rawUpper
	}
}

func PreviewOfflineRules(profilePath string, filterQuery string) *tunnel.RulesSnapshot {
	if strings.TrimSpace(profilePath) == "" {
		return &tunnel.RulesSnapshot{
			Live:  false,
			Mode:  "Rule",
			Rules: []*tunnel.RuleItem{},
		}
	}

	rawCfg, err := UnmarshalAndPatch(profilePath)
	if err != nil {
		return &tunnel.RulesSnapshot{
			Live:  false,
			Mode:  "Rule",
			Rules: []*tunnel.RuleItem{},
			Error: err.Error(),
		}
	}

	summaryOnly := filterQuery == "__SUMMARY_ONLY__"
	qLower := ""
	if !summaryOnly {
		qLower = strings.ToLower(strings.TrimSpace(filterQuery))
	}
	const maxOfflineRules = 4000
	capHint := 0
	if !summaryOnly {
		capHint = len(rawCfg.Rule)
		if capHint > maxOfflineRules {
			capHint = maxOfflineRules
		}
	}
	items := make([]*tunnel.RuleItem, 0, capHint)
	totalValid := 0
	for idx, line := range rawCfg.Rule {
		tp, payload, target, _ := RC.ParseRulePayload(line, true)
		if target == "" {
			continue
		}
		totalValid++
		if summaryOnly || len(items) >= maxOfflineRules {
			continue
		}
		cType := canonicalRuleTypeName(tp)
		if qLower != "" {
			matched := strings.Contains(strings.ToLower(payload), qLower) ||
				strings.Contains(strings.ToLower(cType), qLower) ||
				strings.Contains(strings.ToLower(target), qLower)
			if !matched && strings.HasPrefix(qLower, "#") {
				needle := strings.TrimPrefix(qLower, "#")
				matched = needle != "" && (strconv.Itoa(idx+1) == needle || strconv.Itoa(idx) == needle)
			}
			if !matched {
				continue
			}
		}
		provBehavior := ""
		if tp == "RULE-SET" && rawCfg.RuleProvider != nil {
			if rp, ok := rawCfg.RuleProvider[payload]; ok {
				if b, _ := rp["behavior"].(string); b != "" {
					provBehavior = b
				}
			}
		}
		items = append(items, &tunnel.RuleItem{
			Index:            idx,
			Type:             cType,
			Payload:          payload,
			Proxy:            target,
			Size:             -1,
			ProviderBehavior: provBehavior,
		})
	}

	return &tunnel.RulesSnapshot{
		Live:               false,
		Mode:               rawCfg.Mode.String(),
		TotalCount:         totalValid,
		RuleProvidersCount: len(rawCfg.RuleProvider),
		Rules:              items,
	}
}

func MatchOfflineRules(profilePath string, rawTarget string, network string, dstPort int) *tunnel.RuleMatchResult {
	host, parsedIP, port, errStr := tunnel.NormalizeRuleTarget(rawTarget, dstPort)
	netUpper := "TCP"
	if strings.EqualFold(strings.TrimSpace(network), "udp") {
		netUpper = "UDP"
	}

	res := &tunnel.RuleMatchResult{
		OK:                errStr == "",
		Live:              false,
		Mode:              "Rule",
		NormalizedHost:    host,
		Network:           netUpper,
		Port:              port,
		MatchedIndex:      -1,
		AllMatchedIndices: []int{},
		MatchedRules:      []*tunnel.RuleMatchHit{},
		Error:             errStr,
	}
	if !res.OK {
		return res
	}
	if parsedIP.IsValid() {
		res.NormalizedIP = parsedIP.String()
	}

	if strings.TrimSpace(profilePath) == "" {
		res.OK = false
		res.Error = "no active profile"
		return res
	}

	rawCfg, err := UnmarshalAndPatch(profilePath)
	if err != nil {
		res.OK = false
		res.Error = err.Error()
		return res
	}
	res.Mode = rawCfg.Mode.String()

	effectiveIP := parsedIP
	if !effectiveIP.IsValid() && host != "" {
		if addrs, lookupErr := net.LookupHost(host); lookupErr == nil {
			for _, a := range addrs {
				if ip, pErr := netip.ParseAddr(a); pErr == nil {
					effectiveIP = ip.Unmap()
					res.ResolvedIP = effectiveIP.String()
					break
				}
			}
		}
	}

	for idx, line := range rawCfg.Rule {
		tp, payload, target, _ := RC.ParseRulePayload(line, true)
		if target == "" {
			continue
		}
		pLower := strings.ToLower(strings.TrimSpace(payload))
		matched := false

		switch tp {
		case "DOMAIN":
			matched = host != "" && host == pLower
		case "DOMAIN-SUFFIX":
			cleanSuffix := strings.TrimPrefix(pLower, ".")
			matched = host != "" && (host == cleanSuffix || strings.HasSuffix(host, "."+cleanSuffix))
		case "DOMAIN-KEYWORD":
			matched = host != "" && pLower != "" && strings.Contains(host, pLower)
		case "DOMAIN-REGEX":
			if host != "" && payload != "" {
				if re, reErr := regexp.Compile("(?i)" + payload); reErr == nil {
					matched = re.MatchString(host)
				}
			}
		case "IP-CIDR", "IP-CIDR6":
			if effectiveIP.IsValid() {
				if prefix, cErr := netip.ParsePrefix(payload); cErr == nil {
					matched = prefix.Contains(effectiveIP)
				}
			}
		case "DST-PORT":
			matched = matchPortSpec(payload, port)
		case "NETWORK":
			matched = strings.EqualFold(payload, netUpper)
		case "MATCH":
			matched = true
		}

		if matched {
			cType := canonicalRuleTypeName(tp)
			res.AllMatchedIndices = append(res.AllMatchedIndices, idx)
			if len(res.MatchedRules) < 25 {
				res.MatchedRules = append(res.MatchedRules, &tunnel.RuleMatchHit{
					Index:   idx,
					Type:    cType,
					Payload: payload,
					Proxy:   target,
				})
			}
			if !res.Matched {
				res.Matched = true
				res.MatchedIndex = idx
				res.RuleType = cType
				res.Payload = payload
				res.Proxy = target
			}
		}
	}

	if !res.Matched {
		res.Proxy = "DIRECT"
		res.RuleType = "FallbackDirect"
	}
	res.EffectiveProxy = res.Proxy
	res.Chain = []string{res.EffectiveProxy}
	return res
}

func matchPortSpec(spec string, port int) bool {
	for _, token := range strings.Split(spec, "/") {
		for _, sub := range strings.Split(token, ",") {
			sub = strings.TrimSpace(sub)
			if sub == "" {
				continue
			}
			if strings.Contains(sub, "-") {
				bounds := strings.SplitN(sub, "-", 2)
				lo, e1 := strconv.Atoi(strings.TrimSpace(bounds[0]))
				hi, e2 := strconv.Atoi(strings.TrimSpace(bounds[1]))
				if e1 == nil && e2 == nil && port >= lo && port <= hi {
					return true
				}
			} else if p, e := strconv.Atoi(sub); e == nil && p == port {
				return true
			}
		}
	}
	return false
}
