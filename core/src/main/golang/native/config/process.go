package config

import (
	"encoding/json"
	"errors"
	"fmt"
	"strings"

	"github.com/dlclark/regexp2"

	"cfa/native/common"

	"github.com/metacubex/mihomo/common/utils"
	"github.com/metacubex/mihomo/config"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/log"
)

var processors = []processor{
	patchExternalController, // must before patchOverride, so we only apply ExternalController in Override settings
	patchExtendedOverride,
	patchOverride,
	patchGeneral,
	patchProfile,
	patchDns,
	patchLoopbackRules,
	patchTun,
	patchListeners,
	patchProviders,
	patchCustomTopology,
	patchQuickRules, // must after patchCustomTopology so chain groups can be referenced as targets
	validConfig,
}

type processor func(cfg *config.RawConfig, profileDir string) error

func patchOverride(cfg *config.RawConfig, _ string) error {
	if err := json.NewDecoder(strings.NewReader(ReadOverride(OverrideSlotPersist))).Decode(cfg); err != nil {
		log.Warnln("Apply persist override: %s", err.Error())
	}
	if err := json.NewDecoder(strings.NewReader(ReadOverride(OverrideSlotSession))).Decode(cfg); err != nil {
		log.Warnln("Apply session override: %s", err.Error())
	}

	return nil
}

func patchExtendedOverride(cfg *config.RawConfig, _ string) error {
	ext := ParseExtendedOverride()
	if !ext.Enabled {
		return nil
	}

	// 1. Prefer .mrs binary rule-set / memory-conservative geodata loader
	if ext.PreferMrsBinary {
		cfg.GeodataMode = true
		if cfg.GeodataLoader == "" {
			cfg.GeodataLoader = "memconservative"
		}
	}

	// 2. DNS Template presets
	switch strings.ToLower(strings.TrimSpace(ext.DnsTemplate)) {
	case "china_doh":
		cfg.DNS.Enable = true
		cfg.DNS.EnhancedMode = C.DNSFakeIP
		cfg.DNS.DefaultNameserver = []string{"223.5.5.5", "119.29.29.29"}
		cfg.DNS.NameServer = []string{
			"https://dns.alidns.com/dns-query",
			"https://doh.pub/dns-query",
		}
		cfg.DNS.Fallback = []string{
			"https://cloudflare-dns.com/dns-query",
			"https://dns.google/dns-query",
		}
		cfg.DNS.FallbackFilter.GeoIP = true
		cfg.DNS.FallbackFilter.GeoIPCode = "CN"
	case "privacy_dot":
		cfg.DNS.Enable = true
		cfg.DNS.EnhancedMode = C.DNSFakeIP
		cfg.DNS.DefaultNameserver = []string{"1.1.1.1", "8.8.8.8"}
		cfg.DNS.NameServer = []string{
			"tls://1.1.1.1:853",
			"tls://8.8.8.8:853",
		}
	}

	// 3. Regex proxy filtering (include / exclude) with safe proxy-group reference cleanup
	if ext.ProxyIncludeRegex != "" || ext.ProxyExcludeRegex != "" {
		var incRe, excRe *regexp2.Regexp
		var err error
		if ext.ProxyIncludeRegex != "" {
			incRe, err = regexp2.Compile(ext.ProxyIncludeRegex, regexp2.IgnoreCase)
			if err != nil {
				return fmt.Errorf("extended override proxy-include-regex: %w", err)
			}
		}
		if ext.ProxyExcludeRegex != "" {
			excRe, err = regexp2.Compile(ext.ProxyExcludeRegex, regexp2.IgnoreCase)
			if err != nil {
				return fmt.Errorf("extended override proxy-exclude-regex: %w", err)
			}
		}

		if len(cfg.Proxy) > 0 {
			removed := map[string]struct{}{}
			filtered := make([]map[string]any, 0, len(cfg.Proxy))

			for _, proxy := range cfg.Proxy {
				name, _ := proxy["name"].(string)
				keep := true
				if incRe != nil {
					if matched, _ := incRe.MatchString(name); !matched {
						keep = false
					}
				}
				if keep && excRe != nil {
					if matched, _ := excRe.MatchString(name); matched {
						keep = false
					}
				}
				if keep {
					filtered = append(filtered, proxy)
				} else if name != "" {
					removed[name] = struct{}{}
				}
			}

			// Guard: only apply filter if at least one proxy remains (or proxy-providers exist)
			if len(filtered) > 0 || len(cfg.ProxyProvider) > 0 {
				cfg.Proxy = filtered
				if len(removed) > 0 {
					pruneRemovedProxiesFromGroups(cfg, removed)
				}
			} else {
				log.Warnln("Extended override proxy regex filtered out all proxies; keeping original proxy list")
			}
		}
	}

	// 4. Prepend & Append custom rules
	if len(ext.PrependRules) > 0 {
		clean := cleanRuleLines(ext.PrependRules)
		if len(clean) > 0 {
			cfg.Rule = append(clean, cfg.Rule...)
		}
	}

	if len(ext.AppendRules) > 0 {
		clean := cleanRuleLines(ext.AppendRules)
		if len(clean) > 0 {
			insertIdx := len(cfg.Rule)
			for i := len(cfg.Rule) - 1; i >= 0; i-- {
				trimmed := strings.ToUpper(strings.TrimSpace(cfg.Rule[i]))
				if strings.HasPrefix(trimmed, "MATCH,") {
					insertIdx = i
				} else {
					break
				}
			}
			merged := make([]string, 0, len(cfg.Rule)+len(clean))
			merged = append(merged, cfg.Rule[:insertIdx]...)
			merged = append(merged, clean...)
			merged = append(merged, cfg.Rule[insertIdx:]...)
			cfg.Rule = merged
		}
	}

	return nil
}

func cleanRuleLines(rules []string) []string {
	out := make([]string, 0, len(rules))
	for _, r := range rules {
		t := strings.TrimSpace(r)
		if t == "" || strings.HasPrefix(t, "#") {
			continue
		}
		out = append(out, t)
	}
	return out
}

func pruneRemovedProxiesFromGroups(cfg *config.RawConfig, removed map[string]struct{}) {
	for _, group := range cfg.ProxyGroup {
		rawProxies, ok := group["proxies"].([]any)
		if !ok || len(rawProxies) == 0 {
			continue
		}
		kept := make([]any, 0, len(rawProxies))
		for _, item := range rawProxies {
			s, ok := item.(string)
			if !ok {
				continue
			}
			if _, isRemoved := removed[s]; !isRemoved {
				kept = append(kept, s)
			}
		}
		if len(kept) == 0 {
			_, hasUse := group["use"]
			_, hasIncludeAll := group["include-all"]
			if !hasUse && !hasIncludeAll {
				kept = append(kept, "DIRECT")
			}
		}
		group["proxies"] = kept
	}
}

func patchLoopbackRules(cfg *config.RawConfig, _ string) error {
	// Prevent loopback traffic (e.g. System Proxy + TUN local listener 127.x.y.z)
	// from matching remote proxy rules and causing EOF loopback deadlocks.
	if len(cfg.Rule) == 0 {
		return nil
	}

	hasV4 := false
	hasV6 := false
	for _, r := range cfg.Rule {
		t := strings.TrimSpace(r)
		if !hasV4 && len(t) >= 20 && strings.EqualFold(t[:20], "IP-CIDR,127.0.0.0/8,") {
			hasV4 = true
		} else if !hasV6 && len(t) >= 17 && strings.EqualFold(t[:17], "IP-CIDR6,::1/128,") {
			hasV6 = true
		}
		if hasV4 && hasV6 {
			break
		}
	}

	prefix := make([]string, 0, 2)
	if !hasV4 {
		prefix = append(prefix, "IP-CIDR,127.0.0.0/8,DIRECT,no-resolve")
	}
	if !hasV6 {
		prefix = append(prefix, "IP-CIDR6,::1/128,DIRECT,no-resolve")
	}
	if len(prefix) > 0 {
		cfg.Rule = append(prefix, cfg.Rule...)
	}

	return nil
}

func patchExternalController(cfg *config.RawConfig, _ string) error {
	cfg.ExternalController = ""
	cfg.ExternalControllerTLS = ""

	return nil
}

func patchGeneral(cfg *config.RawConfig, profileDir string) error {
	cfg.Interface = ""
	cfg.RoutingMark = 0
	if cfg.ExternalController != "" || cfg.ExternalControllerTLS != "" {
		cfg.ExternalUI = profileDir + "/ui"
	}

	return nil
}

func patchProfile(cfg *config.RawConfig, _ string) error {
	cfg.Profile.StoreSelected = false
	cfg.Profile.StoreFakeIP = true

	return nil
}

func patchDns(cfg *config.RawConfig, _ string) error {
	if !cfg.DNS.Enable {
		cfg.DNS = config.DefaultRawConfig().DNS
		cfg.DNS.Enable = true
		cfg.DNS.NameServer = defaultNameServers
		cfg.DNS.EnhancedMode = C.DNSFakeIP
		cfg.DNS.FakeIPRange = defaultFakeIPRange
		cfg.DNS.FakeIPFilter = defaultFakeIPFilter

		cfg.ClashForAndroid.AppendSystemDNS = true
	}

	if cfg.ClashForAndroid.AppendSystemDNS {
		cfg.DNS.NameServer = append(cfg.DNS.NameServer, "system://")
	}

	return nil
}

func patchTun(cfg *config.RawConfig, _ string) error {
	cfg.Tun.Enable = false
	cfg.Tun.AutoRoute = false
	cfg.Tun.AutoDetectInterface = false
	return nil
}

func patchListeners(cfg *config.RawConfig, _ string) error {
	newListeners := make([]map[string]any, 0, len(cfg.Listeners))
	for _, mapping := range cfg.Listeners {
		if proxyType, existType := mapping["type"].(string); existType {
			switch proxyType {
			case "tproxy", "redir", "tun":
				continue // remove those listeners which is not supported
			}
		}
		newListeners = append(newListeners, mapping)
	}
	cfg.Listeners = newListeners
	return nil
}

func patchProviders(cfg *config.RawConfig, profileDir string) error {
	forEachProviders(cfg, func(index int, total int, key string, provider map[string]any, prefix string) {
		path, _ := provider["path"].(string)
		if len(path) > 0 {
			path = common.ResolveAsRoot(path)
		} else if url, ok := provider["url"].(string); ok {
			path = prefix + "/" + utils.MakeHash([]byte(url)).String() // same as C.GetPathByHash
		} else {
			return // both path and url are empty, maybe inline provider
		}
		provider["path"] = profileDir + "/providers/" + path
	})

	return nil
}

func patchQuickRules(cfg *config.RawConfig, _ string) error {
	ext := ParseExtendedOverride()
	if len(ext.QuickRules) == 0 {
		return nil
	}
	clean := cleanRuleLines(ext.QuickRules)
	if len(clean) == 0 {
		return nil
	}

	knownTargets := map[string]struct{}{
		"DIRECT":      {},
		"REJECT":      {},
		"REJECT-DROP": {},
		"PASS":        {},
		"COMPATIBLE":  {},
	}
	for _, p := range cfg.Proxy {
		if name, ok := p["name"].(string); ok && name != "" {
			knownTargets[name] = struct{}{}
		}
	}
	for _, g := range cfg.ProxyGroup {
		if name, ok := g["name"].(string); ok && name != "" {
			knownTargets[name] = struct{}{}
		}
	}
	hasProviders := len(cfg.ProxyProvider) > 0

	valid := make([]string, 0, len(clean))
	for _, line := range clean {
		target := extractRuleTarget(line)
		if target == "" {
			log.Warnln("Skip malformed quick rule: %s", line)
			continue
		}
		if _, ok := knownTargets[target]; !ok && !hasProviders {
			log.Warnln("Skip quick rule with unknown target %q: %s", target, line)
			continue
		}
		valid = append(valid, line)
	}
	if len(valid) > 0 {
		cfg.Rule = append(valid, cfg.Rule...)
	}
	return nil
}

func extractRuleTarget(rule string) string {
	parts := strings.Split(rule, ",")
	if len(parts) < 2 {
		return ""
	}
	// Strip optional trailing modifiers such as no-resolve, src, etc.
	end := len(parts) - 1
	for end >= 2 {
		p := strings.ToLower(strings.TrimSpace(parts[end]))
		if p == "no-resolve" || p == "src" {
			end--
			continue
		}
		break
	}
	return strings.TrimSpace(parts[end])
}

func validConfig(cfg *config.RawConfig, _ string) error {
	if len(cfg.Proxy) == 0 && len(cfg.ProxyProvider) == 0 {
		return errors.New("profile does not contain `proxies` or `proxy-providers`")
	}

	if _, err := regexp2.Compile(cfg.ClashForAndroid.UiSubtitlePattern, 0); err != nil {
		return fmt.Errorf("compile ui-subtitle-pattern: %s", err.Error())
	}

	return nil
}

func process(cfg *config.RawConfig, profileDir string) error {
	for _, p := range processors {
		if err := p(cfg, profileDir); err != nil {
			return err
		}
	}

	return nil
}
