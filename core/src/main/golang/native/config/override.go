package config

import (
	"encoding/json"
	"io"
	"os"
	"sync"

	"cfa/native/app"

	"github.com/metacubex/mihomo/constant"
)

type OverrideSlot int

const (
	OverrideSlotPersist OverrideSlot = iota
	OverrideSlotSession
)

const defaultPersistOverride = `{}`
const defaultSessionOverride = `{}`
const defaultExtendedOverride = `{}`

var (
	overrideMu            sync.RWMutex
	sessionOverride       = defaultSessionOverride
	cachedExtOverride     ExtendedOverride
	cachedExtOverrideInit bool
)

type ExtendedOverride struct {
	Enabled               bool     `json:"enabled"`
	SubscriptionUserAgent string   `json:"subscriptionUserAgent,omitempty"`
	PrependRules          []string `json:"prependRules,omitempty"`
	AppendRules           []string `json:"appendRules,omitempty"`
	ProxyIncludeRegex     string   `json:"proxyIncludeRegex,omitempty"`
	ProxyExcludeRegex     string   `json:"proxyExcludeRegex,omitempty"`
	PreferMrsBinary       bool     `json:"preferMrsBinary,omitempty"`
	DnsTemplate           string   `json:"dnsTemplate,omitempty"`
	MergeYaml             string   `json:"mergeYaml,omitempty"`
	// QuickRules are user rules added from Connections / Logs. They are always applied
	// (independent of Enabled) at the very top of the rule list after validation.
	QuickRules []string `json:"quickRules,omitempty"`
}

func overridePersistPath() string {
	return constant.Path.Resolve("override.json")
}

func extendedOverridePath() string {
	return constant.Path.Resolve("extended_override.json")
}

func ReadOverride(slot OverrideSlot) string {
	switch slot {
	case OverrideSlotPersist:
		file, err := os.OpenFile(overridePersistPath(), os.O_RDONLY, 0600)
		if err != nil {
			return defaultPersistOverride
		}
		defer file.Close()

		buf, err := io.ReadAll(file)
		if err != nil {
			return defaultPersistOverride
		}

		return string(buf)
	case OverrideSlotSession:
		overrideMu.RLock()
		s := sessionOverride
		overrideMu.RUnlock()
		return s
	}

	return ""
}

func WriteOverride(slot OverrideSlot, content string) {
	switch slot {
	case OverrideSlotPersist:
		overrideMu.Lock()
		defer overrideMu.Unlock()
		file, err := os.OpenFile(overridePersistPath(), os.O_WRONLY|os.O_TRUNC|os.O_CREATE, 0600)
		if err != nil {
			return
		}
		defer file.Close()

		_, _ = file.Write([]byte(content))
	case OverrideSlotSession:
		overrideMu.Lock()
		sessionOverride = content
		overrideMu.Unlock()
	}
}

func ClearOverride(slot OverrideSlot) {
	switch slot {
	case OverrideSlotPersist:
		overrideMu.Lock()
		_ = os.Remove(overridePersistPath())
		overrideMu.Unlock()
	case OverrideSlotSession:
		overrideMu.Lock()
		sessionOverride = defaultSessionOverride
		overrideMu.Unlock()
	}
}

func ReadExtendedOverride() string {
	overrideMu.RLock()
	defer overrideMu.RUnlock()

	file, err := os.OpenFile(extendedOverridePath(), os.O_RDONLY, 0600)
	if err != nil {
		return defaultExtendedOverride
	}
	defer file.Close()

	buf, err := io.ReadAll(file)
	if err != nil {
		return defaultExtendedOverride
	}

	return string(buf)
}

func WriteExtendedOverride(content string) {
	var parsed ExtendedOverride
	if content != "" && content != "{}" {
		_ = json.Unmarshal([]byte(content), &parsed)
	}

	overrideMu.Lock()
	file, err := os.OpenFile(extendedOverridePath(), os.O_WRONLY|os.O_TRUNC|os.O_CREATE, 0600)
	if err == nil {
		_, _ = file.Write([]byte(content))
		_ = file.Close()
	}
	cachedExtOverride = parsed
	cachedExtOverrideInit = true
	overrideMu.Unlock()

	if parsed.Enabled {
		app.SetSubscriptionUserAgent(parsed.SubscriptionUserAgent)
	} else {
		app.SetSubscriptionUserAgent("")
	}
}

func ClearExtendedOverride() {
	overrideMu.Lock()
	_ = os.Remove(extendedOverridePath())
	cachedExtOverride = ExtendedOverride{}
	cachedExtOverrideInit = true
	overrideMu.Unlock()

	app.SetSubscriptionUserAgent("")
}

func ParseExtendedOverride() ExtendedOverride {
	overrideMu.RLock()
	if cachedExtOverrideInit {
		ext := cachedExtOverride
		overrideMu.RUnlock()
		return ext
	}
	overrideMu.RUnlock()

	raw := ReadExtendedOverride()
	var ext ExtendedOverride
	if raw != "" && raw != "{}" {
		_ = json.Unmarshal([]byte(raw), &ext)
	}

	overrideMu.Lock()
	if !cachedExtOverrideInit {
		cachedExtOverride = ext
		cachedExtOverrideInit = true
	} else {
		ext = cachedExtOverride
	}
	overrideMu.Unlock()
	return ext
}
