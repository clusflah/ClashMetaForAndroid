package config

import (
	"fmt"
	"os"
	P "path"
	"runtime"
	"strings"

	"cfa/native/app"
	"cfa/native/proxy"
	"cfa/native/tunnel"

	"github.com/metacubex/mihomo/common/yaml"
	"github.com/metacubex/mihomo/component/geodata"
	"github.com/metacubex/mihomo/component/mmdb"
	"github.com/metacubex/mihomo/config"
	"github.com/metacubex/mihomo/hub"
	"github.com/metacubex/mihomo/log"
)

func logDns(cfg *config.RawConfig) {
	bytes, err := yaml.Marshal(&cfg.DNS)
	if err != nil {
		log.Warnln("Marshal dns: %s", err.Error())

		return
	}

	log.Infoln("dns:")

	for _, line := range strings.Split(string(bytes), "\n") {
		log.Infoln("  %s", line)
	}
}

func deepMergeMaps(base, overlay map[string]any) map[string]any {
	if base == nil {
		base = map[string]any{}
	}
	for k, v := range overlay {
		if overlayMap, ok := v.(map[string]any); ok {
			if baseMap, ok2 := base[k].(map[string]any); ok2 {
				base[k] = deepMergeMaps(baseMap, overlayMap)
				continue
			}
		}
		base[k] = v
	}
	return base
}

func applyMergeYamlIfEnabled(configData []byte) ([]byte, error) {
	ext := ParseExtendedOverride()
	if !ext.Enabled || strings.TrimSpace(ext.MergeYaml) == "" {
		return configData, nil
	}

	var baseMap map[string]any
	if err := yaml.Unmarshal(configData, &baseMap); err != nil {
		return nil, err
	}

	var overlayMap map[string]any
	if err := yaml.Unmarshal([]byte(ext.MergeYaml), &overlayMap); err != nil {
		return nil, fmt.Errorf("extended merge-yaml parse error: %w", err)
	}

	if len(overlayMap) == 0 {
		return configData, nil
	}

	merged := deepMergeMaps(baseMap, overlayMap)
	out, err := yaml.Marshal(merged)
	if err != nil {
		return nil, fmt.Errorf("extended merge-yaml marshal error: %w", err)
	}
	return out, nil
}

func ValidateYaml(content string) error {
	_, err := config.UnmarshalRawConfig([]byte(content))
	return err
}

func UnmarshalAndPatch(profilePath string) (*config.RawConfig, error) {
	configPath := P.Join(profilePath, "config.yaml")

	configData, err := os.ReadFile(configPath)
	if err != nil {
		return nil, err
	}

	configData, err = applyMergeYamlIfEnabled(configData)
	if err != nil {
		return nil, err
	}

	rawConfig, err := config.UnmarshalRawConfig(configData)
	if err != nil {
		return nil, err
	}

	if err := process(rawConfig, profilePath); err != nil {
		return nil, err
	}

	return rawConfig, nil
}

func Parse(rawConfig *config.RawConfig) (*config.Config, error) {
	cfg, err := config.ParseRawConfig(rawConfig)
	if err != nil {
		return nil, err
	}

	return cfg, nil
}

func Load(path string) error {
	rawCfg, err := UnmarshalAndPatch(path)
	if err != nil {
		log.Errorln("Load %s: %s", path, err.Error())

		return err
	}

	logDns(rawCfg)

	// Reset cached GeoIP/GeoSite/MMDB/ASN readers so newly downloaded or imported
	// Geo databases take effect immediately when configuration reloads.
	mmdb.ReloadIP()
	mmdb.ReloadASN()
	geodata.ClearGeoIPCache()
	geodata.ClearGeoSiteCache()

	cfg, err := Parse(rawCfg)
	if err != nil {
		log.Errorln("Load %s: %s", path, err.Error())

		return err
	}

	// like hub.Parse()
	hub.ApplyConfig(cfg)
	proxy.SetInboundPorts(cfg.General.Port, cfg.General.SocksPort, cfg.General.MixedPort)
	tunnel.ResetTcpDelays()

	app.ApplySubtitlePattern(rawCfg.ClashForAndroid.UiSubtitlePattern)

	runtime.GC()

	return nil
}

func LoadDefault() {
	cfg, err := config.Parse([]byte{})
	if err != nil {
		panic(err.Error())
	}

	hub.ApplyConfig(cfg)
	proxy.SetInboundPorts(0, 0, 0)
}
