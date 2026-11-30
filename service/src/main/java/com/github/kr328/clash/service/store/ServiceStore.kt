package com.github.kr328.clash.service.store

import android.content.Context
import com.github.kr328.clash.common.store.Store
import com.github.kr328.clash.common.store.asStoreProvider
import com.github.kr328.clash.common.util.TvDeviceInfo
import com.github.kr328.clash.service.PreferenceProvider
import com.github.kr328.clash.service.model.AccessControlMode
import java.util.*

class ServiceStore(context: Context) {
    private val store = Store(
        PreferenceProvider
            .createSharedPreferencesFromContext(context)
            .asStoreProvider()
    )

    var activeProfile: UUID? by store.typedString(
        key = "active_profile",
        from = { if (it.isBlank()) null else UUID.fromString(it) },
        to = { it?.toString() ?: "" }
    )

    var bypassPrivateNetwork: Boolean by store.boolean(
        key = "bypass_private_network",
        defaultValue = true
    )

    var accessControlMode: AccessControlMode by store.enum(
        key = "access_control_mode",
        defaultValue = AccessControlMode.AcceptAll,
        values = AccessControlMode.values()
    )

    var accessControlPackages by store.stringSet(
        key = "access_control_packages",
        defaultValue = emptySet()
    )

    var dnsHijacking by store.boolean(
        key = "dns_hijacking",
        defaultValue = true
    )

    var systemProxy by store.boolean(
        key = "system_proxy",
        defaultValue = true
    )

    var allowBypass by store.boolean(
        key = "allow_bypass",
        defaultValue = true
    )

    var allowIpv6 by store.boolean(
        key = "allow_ipv6",
        defaultValue = false
    )

    var tunStackMode by store.string(
        key = "tun_stack_mode",
        defaultValue = "mips"
    )

    var tunIpv4Cidr by store.string(
        key = "tun_ipv4_cidr",
        defaultValue = "172.19.0.1/30"
    )

    var tunIpv6Cidr by store.string(
        key = "tun_ipv6_cidr",
        defaultValue = "fdfe:dcba:9876::1/126"
    )

    var tunMtu by store.int(
        key = "tun_mtu",
        defaultValue = 9000
    )

    var dynamicNotification by store.boolean(
        key = "dynamic_notification",
        defaultValue = true
    )

    var tvLowMemoryMode by store.boolean(
        key = "tv_low_memory_mode",
        defaultValue = TvDeviceInfo.shouldDefaultLowMemoryMode(context)
    )

    // -1 = Auto (based on tvLowMemoryMode / RAM), 0 = Unlimited, >0 = explicit MiB limit
    var goMemoryLimitMb by store.int(
        key = "go_memory_limit_mb",
        defaultValue = -1
    )

    var goGcPercent by store.int(
        key = "go_gc_percent",
        defaultValue = 50
    )

    var preferMrsBinary by store.boolean(
        key = "prefer_mrs_binary",
        defaultValue = true
    )

    // Delay test mode: "http" (standard HTTP HEAD), "unified" (Mihomo unified-delay), "tcp" (TCP dial ping)
    var delayTestMode by store.string(
        key = "delay_test_mode",
        defaultValue = DELAY_TEST_MODE_HTTP
    )

    // Custom latency / speed test URL
    var delayTestUrl by store.string(
        key = "delay_test_url",
        defaultValue = DEFAULT_DELAY_TEST_URL
    )

    // Periodic background refresh interval for external rule/proxy providers in hours (0 = disabled)
    var backgroundProviderUpdateHours by store.int(
        key = "background_provider_update_hours",
        defaultValue = 12
    )

    var onDemandEnabled by store.boolean(
        key = "on_demand_enabled",
        defaultValue = false
    )

    var onDemandTrustedSsids by store.stringSet(
        key = "on_demand_trusted_ssids",
        defaultValue = emptySet()
    )

    // "direct" = switch Clash mode to Direct on trusted Wi-Fi; "pause" = stop VPN service on trusted Wi-Fi
    var onDemandAction by store.string(
        key = "on_demand_action",
        defaultValue = "direct"
    )

    // --- Accessibility Scene Automation (Per-App Start/Stop & Per-App Mode) ---

    var appAutoStartEnabled by store.boolean(
        key = "app_auto_start_enabled",
        defaultValue = false
    )

    // "whitelist" = start on target apps & stop after delay on leave;
    // "start_only" = auto-start on target apps without stopping on leave;
    // "pause_blacklist" = pause Clash while target apps are in foreground & resume on leave
    var appAutoStartStrategy by store.string(
        key = "app_auto_start_strategy",
        defaultValue = "whitelist"
    )

    var appAutoStartPackages by store.stringSet(
        key = "app_auto_start_packages",
        defaultValue = emptySet()
    )

    var appAutoStopDelaySec by store.int(
        key = "app_auto_stop_delay_sec",
        defaultValue = 15
    )

    var appModeSwitchEnabled by store.boolean(
        key = "app_mode_switch_enabled",
        defaultValue = false
    )

    // "restore" = restore previous session mode on leave; or explicit "Rule", "Global", "Direct"
    var appModeFallback by store.string(
        key = "app_mode_fallback",
        defaultValue = "restore"
    )

    // Stored as "packageName|Mode" entries (e.g. "com.netflix.ninja|Global")
    var appModeRulesRaw by store.stringSet(
        key = "app_mode_rules_raw",
        defaultValue = emptySet()
    )

    var appModeRules: Map<String, String>
        get() = buildMap {
            appModeRulesRaw.forEach { entry ->
                val idx = entry.indexOf('|')
                if (idx > 0 && idx < entry.lastIndex) {
                    val pkg = entry.substring(0, idx).trim()
                    val mode = entry.substring(idx + 1).trim()
                    if (pkg.isNotEmpty() && mode.isNotEmpty()) {
                        put(pkg, mode)
                    }
                }
            }
        }
        set(value) {
            appModeRulesRaw = value.entries
                .filter { it.key.isNotBlank() && it.value.isNotBlank() }
                .map { "${it.key.trim()}|${it.value.trim()}" }
                .toSet()
        }

    // --- Global Shortcuts & TV Accessibility Overlay Enhancements ---

    var tvShortcutEnabled by store.boolean(
        key = "a11y_tv_shortcut_enabled",
        defaultValue = true
    )

    // "double_menu", "long_menu", "prog_red", "prog_green", "prog_yellow", "prog_blue", "info", "custom"
    var tvShortcutPreset by store.string(
        key = "a11y_tv_shortcut_preset",
        defaultValue = "double_menu"
    )

    var tvShortcutCustomKeyCode by store.int(
        key = "a11y_tv_shortcut_custom_keycode",
        defaultValue = 0
    )

    var tvShortcutCustomDoubleTap by store.boolean(
        key = "a11y_tv_shortcut_custom_double",
        defaultValue = false
    )

    var phoneVolumeChordEnabled by store.boolean(
        key = "a11y_phone_volume_chord_enabled",
        defaultValue = true
    )

    // "vol_down_double" (Double tap Vol-), "vol_up_long" (Long press Vol+), "vol_chord" (Vol+ & Vol-)
    var phoneVolumeTriggerMode by store.string(
        key = "a11y_phone_volume_trigger_mode",
        defaultValue = "vol_down_double"
    )

    var preferAccessibilityOverlay by store.boolean(
        key = "a11y_prefer_overlay",
        defaultValue = true
    )

    // "top_end", "bottom_end", "bottom_start", "top_start", "center"
    var tvOverlayCorner by store.string(
        key = "a11y_tv_overlay_corner",
        defaultValue = "top_end"
    )

    var tvCloseToMiniCapsule by store.boolean(
        key = "a11y_tv_close_to_mini",
        defaultValue = false
    )

    var startOnBoot by store.boolean(
        key = "start_on_boot",
        defaultValue = false
    )

    var logcatRunning by store.boolean(
        key = "logcat_running_flag",
        defaultValue = false
    )

    companion object {
        const val DELAY_TEST_MODE_HTTP = "http"
        const val DELAY_TEST_MODE_UNIFIED = "unified"
        const val DELAY_TEST_MODE_TCP = "tcp"
        const val DEFAULT_DELAY_TEST_URL = "https://www.gstatic.com/generate_204"
    }
}
