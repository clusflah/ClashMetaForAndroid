package config

import (
	"encoding/json"
	"io"
	"os"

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

var sessionOverride = defaultSessionOverride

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
		return sessionOverride
	}

	return ""
}

func WriteOverride(slot OverrideSlot, content string) {
	switch slot {
	case OverrideSlotPersist:
		file, err := os.OpenFile(overridePersistPath(), os.O_WRONLY|os.O_TRUNC|os.O_CREATE, 0600)
		if err != nil {
			return
		}
		defer file.Close()

		_, _ = file.Write([]byte(content))
	case OverrideSlotSession:
		sessionOverride = content
	}
}

func ClearOverride(slot OverrideSlot) {
	switch slot {
	case OverrideSlotPersist:
		_ = os.Remove(overridePersistPath())
	case OverrideSlotSession:
		sessionOverride = defaultSessionOverride
	}
}

func ReadExtendedOverride() string {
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
	file, err := os.OpenFile(extendedOverridePath(), os.O_WRONLY|os.O_TRUNC|os.O_CREATE, 0600)
	if err != nil {
		return
	}
	defer file.Close()

	_, _ = file.Write([]byte(content))

	ext := ParseExtendedOverride()
	if ext.Enabled {
		app.SetSubscriptionUserAgent(ext.SubscriptionUserAgent)
	} else {
		app.SetSubscriptionUserAgent("")
	}
}

func ClearExtendedOverride() {
	_ = os.Remove(extendedOverridePath())
	app.SetSubscriptionUserAgent("")
}

func ParseExtendedOverride() ExtendedOverride {
	var ext ExtendedOverride
	raw := ReadExtendedOverride()
	if raw == "" || raw == "{}" {
		return ext
	}
	_ = json.Unmarshal([]byte(raw), &ext)
	return ext
}
