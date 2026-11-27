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

    var startOnBoot by store.boolean(
        key = "start_on_boot",
        defaultValue = false
    )

    var logcatRunning by store.boolean(
        key = "logcat_running_flag",
        defaultValue = false
    )
}
