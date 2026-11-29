package com.github.kr328.clash.util

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import com.github.kr328.clash.RestartReceiver
import com.github.kr328.clash.common.compat.startForegroundServiceCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.common.util.componentName
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.service.ClashService
import com.github.kr328.clash.service.TunService
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.service.util.sendBroadcastSelf

sealed class StartClashResult {
    object Started : StartClashResult()
    data class NeedsVpnConsent(val intent: Intent) : StartClashResult()
    data class VpnUnsupported(val cause: Throwable?) : StartClashResult()
}

const val DEFAULT_PURE_PROXY_PORT = 7890

fun Context.startClashServiceChecked(): StartClashResult {
    val startTun = UiStore(this).enableVpn

    if (startTun) {
        val vpnRequest = try {
            VpnService.prepare(this)
        } catch (e: Throwable) {
            Log.w("VpnService.prepare() failed on this firmware: ${e.message}", e)
            return StartClashResult.VpnUnsupported(e)
        }

        if (vpnRequest != null) {
            val resolved = runCatching {
                vpnRequest.resolveActivity(packageManager)
            }.getOrNull()
            if (resolved == null) {
                Log.w("VPN consent dialog component (com.android.vpndialogs) is missing on this firmware")
                return StartClashResult.VpnUnsupported(null)
            }
            return StartClashResult.NeedsVpnConsent(vpnRequest)
        }

        return try {
            startForegroundServiceCompat(TunService::class.intent)
            StartClashResult.Started
        } catch (e: Throwable) {
            Log.w("Failed to start TunService: ${e.message}", e)
            StartClashResult.VpnUnsupported(e)
        }
    } else {
        startForegroundServiceCompat(ClashService::class.intent)
        return StartClashResult.Started
    }
}

fun Context.startClashService(): Intent? {
    return when (val result = startClashServiceChecked()) {
        StartClashResult.Started -> null
        is StartClashResult.NeedsVpnConsent -> result.intent
        is StartClashResult.VpnUnsupported -> {
            throw IllegalStateException(
                result.cause?.message ?: "VPN dialog component unavailable on this device",
                result.cause
            )
        }
    }
}

/**
 * Switch to TUN-less Pure Proxy listening mode (ClashService only) and ensure
 * Mixed Port (default 7890) + allow-lan are enabled in persistent overrides so
 * local TV players or LAN devices can connect directly without VpnService.
 */
suspend fun Context.enablePureProxyModeAndStart(
    mixedPort: Int = DEFAULT_PURE_PROXY_PORT,
    allowLan: Boolean = true,
): Int {
    val targetPort = if (mixedPort in 1..65535) mixedPort else DEFAULT_PURE_PROXY_PORT
    UiStore(this).enableVpn = false

    val effectivePort = runCatching {
        withClash {
            val persist = queryOverride(Clash.OverrideSlot.Persist)
            val resolvedPort = persist.mixedPort?.takeIf { it in 1..65535 } ?: targetPort
            persist.mixedPort = resolvedPort
            persist.allowLan = allowLan
            if (persist.bindAddress.isNullOrBlank()) {
                persist.bindAddress = "*"
            }
            patchOverride(Clash.OverrideSlot.Persist, persist)
            resolvedPort
        }
    }.getOrDefault(targetPort)

    startForegroundServiceCompat(ClashService::class.intent)
    return effectivePort
}

suspend fun Context.queryPureProxyPort(): Int {
    return runCatching {
        withClash {
            queryOverride(Clash.OverrideSlot.Persist).mixedPort?.takeIf { it in 1..65535 }
        }
    }.getOrNull() ?: DEFAULT_PURE_PROXY_PORT
}

fun Context.isBootAutoStartEnabled(): Boolean {
    val status = packageManager.getComponentEnabledSetting(RestartReceiver::class.componentName)
    return status == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
}

fun Context.setBootAutoStartEnabled(enabled: Boolean) {
    val status = if (enabled)
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    else
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED

    packageManager.setComponentEnabledSetting(
        RestartReceiver::class.componentName,
        status,
        PackageManager.DONT_KILL_APP,
    )
    ServiceStore(this).startOnBoot = enabled
}

fun Context.stopClashService() {
    sendBroadcastSelf(
        Intent(Intents.ACTION_CLASH_REQUEST_STOP)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
    )
}
