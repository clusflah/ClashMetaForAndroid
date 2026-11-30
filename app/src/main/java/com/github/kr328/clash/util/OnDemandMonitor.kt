package com.github.kr328.clash.util

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.getSystemService
import com.github.kr328.clash.ClashAppWidgetProvider
import com.github.kr328.clash.TileService
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.remote.Remote
import com.github.kr328.clash.remote.StatusClient
import com.github.kr328.clash.service.remote.IClashManager
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.service.util.sendBroadcastSelf
import com.github.kr328.clash.service.util.sendOverrideChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Unified Smart Scene Automation engine coordinating:
 * 1. Trusted Wi-Fi / Cellular network automation
 * 2. Per-App Auto Start / Stop (whitelist with grace stop, wake-only, blacklist pause/resume)
 * 3. Per-App Tunnel Mode Switching (Rule / Global / Direct with automatic baseline restore)
 */
object OnDemandMonitor {
    @Volatile
    private var registered = false

    @Volatile
    private var pausedByOnDemandWifi = false

    @Volatile
    private var previousModeBeforeWifiDirect: TunnelState.Mode? = null

    @Volatile
    private var lastAppliedTrustedWifiState: Boolean? = null

    // Per-App Start/Stop state & lock-free config cache for instant blacklist fast path
    @Volatile
    private var pausedByAppBlacklist = false

    @Volatile
    private var appStopOrResumeJob: Job? = null

    @Volatile
    private var cachedAutoStartEnabled = false

    @Volatile
    private var cachedAutoStartStrategy = "whitelist"

    @Volatile
    private var cachedAutoStartPackages: Set<String> = emptySet()

    @Volatile
    private var cachedAutoStopDelaySec: Int = 15

    @Volatile
    private var cachedAppModeSwitchEnabled = false

    @Volatile
    private var cachedAppModeFallback = "restore"

    @Volatile
    private var cachedAppModeRules: Map<String, String> = emptyMap()

    @Volatile
    private var cachedOnDemandEnabled = false

    @Volatile
    private var cachedOnDemandTrustedSsids: Set<String> = emptySet()

    @Volatile
    private var cachedOnDemandAction = "direct"

    // Per-App Mode Switching state
    @Volatile
    private var activeAppModePackage: String? = null

    @Volatile
    private var baselineModeBeforeAppRule: TunnelState.Mode? = null

    @Volatile
    private var appSceneEvalJob: Job? = null

    fun refreshConfigCache(context: Context) {
        runCatching {
            val store = ServiceStore(context.applicationContext)
            cachedAutoStartEnabled = store.appAutoStartEnabled
            cachedAutoStartStrategy = store.appAutoStartStrategy
            cachedAutoStartPackages = store.appAutoStartPackages
            cachedAutoStopDelaySec = store.appAutoStopDelaySec
            cachedAppModeSwitchEnabled = store.appModeSwitchEnabled
            cachedAppModeFallback = store.appModeFallback
            cachedAppModeRules = store.appModeRules
            cachedOnDemandEnabled = store.onDemandEnabled
            cachedOnDemandTrustedSsids = store.onDemandTrustedSsids
            cachedOnDemandAction = store.onDemandAction
        }
    }

    /**
     * Ultra-low-latency synchronous fast path called directly from the Accessibility callback
     * before any PackageManager / ContentProvider IPC or coroutine thread hop.
     */
    fun tryFastBlacklistPause(context: Context, foregroundPkg: String) {
        if (!cachedAutoStartEnabled || cachedAutoStartStrategy != "pause_blacklist") return
        if (foregroundPkg !in cachedAutoStartPackages) return

        appStopOrResumeJob?.cancel()
        appStopOrResumeJob = null

        if (Remote.broadcasts.clashRunning || hasActiveVpnNetwork(context)) {
            pausedByAppBlacklist = true
            context.stopClashService()
            Log.i("AppScene[fast-blacklist]: instant TUN stop dispatched for $foregroundPkg")
        }
    }

    private fun hasActiveVpnNetwork(context: Context): Boolean {
        val cm = context.getSystemService<ConnectivityManager>() ?: return false
        return runCatching {
            val active = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            if (active?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) return@runCatching true
            @Suppress("DEPRECATION")
            cm.allNetworks.any { net ->
                cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        }.getOrDefault(false)
    }

    fun start(context: Context) {
        val appCtx = context.applicationContext
        Global.launch(Dispatchers.IO) {
            refreshConfigCache(appCtx)
        }
        if (registered) return
        val cm = appCtx.getSystemService<ConnectivityManager>() ?: return

        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        val callback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    runCatching { evaluateWifi(appCtx, caps) }
                        .onFailure { Log.w("OnDemand evaluate failed: ${it.message}") }
                }

                override fun onLost(network: Network) {
                    runCatching { evaluateCurrent(appCtx) }
                        .onFailure { Log.w("OnDemand onLost failed: ${it.message}") }
                }
            }
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    runCatching { evaluateWifi(appCtx, caps) }
                        .onFailure { Log.w("OnDemand evaluate failed: ${it.message}") }
                }

                override fun onLost(network: Network) {
                    runCatching { evaluateCurrent(appCtx) }
                        .onFailure { Log.w("OnDemand onLost failed: ${it.message}") }
                }
            }
        }

        runCatching {
            cm.registerNetworkCallback(request, callback)
            registered = true
            Log.i("OnDemandMonitor registered")
        }.onFailure {
            Log.w("OnDemandMonitor failed to register: ${it.message}")
        }
    }

    fun readCurrentWifiSsid(context: Context, caps: NetworkCapabilities? = null): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val info = caps?.transportInfo as? WifiInfo
            val fromCaps = cleanSsid(info?.ssid)
            if (fromCaps != null) return fromCaps
        }
        val wm = context.applicationContext.getSystemService<WifiManager>()
        @Suppress("DEPRECATION")
        return cleanSsid(wm?.connectionInfo?.ssid)
    }

    private fun cleanSsid(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim().removePrefix("\"").removeSuffix("\"")
        if (trimmed.isBlank() || trimmed.equals("<unknown ssid>", ignoreCase = true)) {
            return null
        }
        return trimmed
    }

    fun evaluateCurrent(context: Context) {
        val appCtx = context.applicationContext
        refreshConfigCache(appCtx)
        val cm = appCtx.getSystemService<ConnectivityManager>()
        if (cm != null) {
            val activeCaps = cm.allNetworks
                .mapNotNull { cm.getNetworkCapabilities(it) }
                .firstOrNull {
                    !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                        it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                }
            evaluateWifi(appCtx, activeCaps)
        }
        val currentPkg = ForegroundAppTracker.activeWindowPackage
        if (currentPkg.isNotBlank()) {
            onForegroundAppChanged(appCtx, currentPkg)
        }
    }

    /**
     * Triggered by [ForegroundAppTracker] whenever the active foreground window package changes,
     * or when the user updates Per-App scene rules in settings / Quick HUD.
     */
    fun onForegroundAppChanged(context: Context, foregroundPkg: String) {
        val appCtx = context.applicationContext

        if (!cachedAutoStartEnabled && !cachedAppModeSwitchEnabled) {
            appStopOrResumeJob?.cancel()
            appStopOrResumeJob = null
            activeAppModePackage = null
            baselineModeBeforeAppRule = null
            return
        }

        // Ignore entering our own app so opening CMFA / QuickHudActivity never stops Clash or resets scenes
        if (foregroundPkg == appCtx.packageName) {
            appStopOrResumeJob?.cancel()
            appStopOrResumeJob = null
            return
        }

        appSceneEvalJob?.cancel()
        appSceneEvalJob = Global.launch(Dispatchers.IO) {
            val store = ServiceStore(appCtx)
            var startedJustNow = false

            // --- 1. Per-App Auto Start / Stop ---
            if (cachedAutoStartEnabled && cachedAutoStartPackages.isNotEmpty()) {
                val targets = cachedAutoStartPackages
                val inTarget = foregroundPkg in targets
                val running = isClashRunning(appCtx)
                val graceMs = (cachedAutoStopDelaySec.coerceIn(3, 120) * 1000L)

                when (cachedAutoStartStrategy) {
                    "whitelist" -> {
                        if (inTarget) {
                            appStopOrResumeJob?.cancel()
                            appStopOrResumeJob = null
                            if (!running && store.activeProfile != null) {
                                Log.i("AppScene[whitelist]: launching Clash for $foregroundPkg")
                                if (appCtx.startClashServiceChecked() == StartClashResult.Started) {
                                    startedJustNow = true
                                }
                            }
                        } else {
                            // Debounced stop so brief Home/notification/app-switch transitions don't tear down TUN
                            if (running && appStopOrResumeJob?.isActive != true) {
                                appStopOrResumeJob = Global.launch(Dispatchers.IO) {
                                    delay(graceMs)
                                    val screenInteractive = appCtx.getSystemService<PowerManager>()?.isInteractive != false
                                    val screenUnlocked = appCtx.getSystemService<KeyguardManager>()?.isKeyguardLocked != true
                                    val latestPkg = ForegroundAppTracker.activeWindowPackage
                                    if (screenInteractive &&
                                        screenUnlocked &&
                                        cachedAutoStartEnabled &&
                                        cachedAutoStartStrategy == "whitelist" &&
                                        latestPkg != appCtx.packageName &&
                                        latestPkg !in cachedAutoStartPackages &&
                                        isClashRunning(appCtx)
                                    ) {
                                        Log.i("AppScene[whitelist]: grace expired on $latestPkg, stopping Clash")
                                        appCtx.stopClashService()
                                        notifyUiChanged(appCtx)
                                    }
                                }
                            }
                        }
                    }

                    "start_only" -> {
                        appStopOrResumeJob?.cancel()
                        appStopOrResumeJob = null
                        if (inTarget && !running && store.activeProfile != null) {
                            Log.i("AppScene[start_only]: waking Clash for $foregroundPkg")
                            if (appCtx.startClashServiceChecked() == StartClashResult.Started) {
                                startedJustNow = true
                            }
                        }
                    }

                    "pause_blacklist" -> {
                        if (inTarget) {
                            appStopOrResumeJob?.cancel()
                            appStopOrResumeJob = null
                            if (running) {
                                Log.i("AppScene[pause_blacklist]: pausing Clash for $foregroundPkg")
                                pausedByAppBlacklist = true
                                appCtx.stopClashService()
                                notifyUiChanged(appCtx)
                            }
                        } else if (pausedByAppBlacklist) {
                            appStopOrResumeJob?.cancel()
                            val resumeDelayMs = graceMs.coerceAtMost(5_000L)
                            appStopOrResumeJob = Global.launch(Dispatchers.IO) {
                                delay(resumeDelayMs)
                                val latestStore = ServiceStore(appCtx)
                                val latestPkg = ForegroundAppTracker.activeWindowPackage
                                if (pausedByAppBlacklist &&
                                    latestPkg !in cachedAutoStartPackages
                                ) {
                                    pausedByAppBlacklist = false
                                    if (!isClashRunning(appCtx) && latestStore.activeProfile != null) {
                                        Log.i("AppScene[pause_blacklist]: resuming Clash on $latestPkg")
                                        appCtx.startClashServiceChecked()
                                        notifyUiChanged(appCtx)
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                appStopOrResumeJob?.cancel()
                appStopOrResumeJob = null
            }

            // --- 2. Per-App Tunnel Mode Switching ---
            if (cachedAppModeSwitchEnabled) {
                val mappedModeStr = cachedAppModeRules[foregroundPkg]
                val mappedMode = parseTunnelMode(mappedModeStr)

                if (startedJustNow) {
                    // Wait briefly for Clash runtime to finish initializing before patching session mode
                    repeat(8) {
                        if (isClashRunning(appCtx)) return@repeat
                        delay(200L)
                    }
                }

                if (isClashRunning(appCtx)) {
                    if (mappedMode != null) {
                        withBoundClash {
                            val curMode = queryTunnelState().mode
                            if (activeAppModePackage == null && baselineModeBeforeAppRule == null) {
                                baselineModeBeforeAppRule = curMode
                            }
                            activeAppModePackage = foregroundPkg
                            if (curMode != mappedMode) {
                                val session = queryOverride(Clash.OverrideSlot.Session)
                                session.mode = mappedMode
                                patchOverride(Clash.OverrideSlot.Session, session)
                                Log.i("AppScene[mode]: $foregroundPkg -> $mappedMode")
                            }
                        }
                        notifyUiChanged(appCtx)
                    } else if (activeAppModePackage != null) {
                        // Left a mapped app -> apply fallback or restore baseline mode
                        val targetFallback = when (cachedAppModeFallback) {
                            "Rule" -> TunnelState.Mode.Rule
                            "Global" -> TunnelState.Mode.Global
                            "Direct" -> TunnelState.Mode.Direct
                            else -> baselineModeBeforeAppRule ?: TunnelState.Mode.Rule
                        }
                        activeAppModePackage = null
                        baselineModeBeforeAppRule = null
                        withBoundClash {
                            val curMode = queryTunnelState().mode
                            if (curMode != targetFallback) {
                                val session = queryOverride(Clash.OverrideSlot.Session)
                                session.mode = targetFallback
                                patchOverride(Clash.OverrideSlot.Session, session)
                                Log.i("AppScene[mode]: left mapped app ($foregroundPkg) -> restored $targetFallback")
                            }
                        }
                        notifyUiChanged(appCtx)
                    }
                }
            }
        }
    }

    private fun evaluateWifi(context: Context, caps: NetworkCapabilities?) {
        if (!cachedOnDemandEnabled || cachedOnDemandTrustedSsids.isEmpty()) {
            lastAppliedTrustedWifiState = null
            return
        }

        val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val ssid = if (isWifi) readCurrentWifiSsid(context, caps) else null
        val onTrustedWifi = ssid != null && cachedOnDemandTrustedSsids.any { it.equals(ssid, ignoreCase = true) }

        if (lastAppliedTrustedWifiState == onTrustedWifi) return
        lastAppliedTrustedWifiState = onTrustedWifi

        Global.launch(Dispatchers.IO) {
            val running = isClashRunning(context)
            val action = cachedOnDemandAction
            if (onTrustedWifi) {
                Log.i("OnDemand: entered trusted Wi-Fi '$ssid', action=$action")
                if (action == "pause") {
                    if (running) {
                        pausedByOnDemandWifi = true
                        context.stopClashService()
                    }
                } else if (running) {
                    withBoundClash {
                        val currentMode = queryTunnelState().mode
                        if (currentMode != TunnelState.Mode.Direct) {
                            previousModeBeforeWifiDirect = currentMode
                            val o = queryOverride(Clash.OverrideSlot.Session)
                            o.mode = TunnelState.Mode.Direct
                            patchOverride(Clash.OverrideSlot.Session, o)
                        }
                    }
                }
            } else {
                Log.i("OnDemand: left trusted Wi-Fi (current=${ssid ?: "cellular/other"}), restoring")
                if (pausedByOnDemandWifi) {
                    pausedByOnDemandWifi = false
                    if (!running) {
                        context.startClashServiceChecked()
                    }
                } else if (previousModeBeforeWifiDirect != null && running) {
                    val restoreMode = previousModeBeforeWifiDirect ?: TunnelState.Mode.Rule
                    previousModeBeforeWifiDirect = null
                    withBoundClash {
                        val o = queryOverride(Clash.OverrideSlot.Session)
                        o.mode = restoreMode
                        patchOverride(Clash.OverrideSlot.Session, o)
                    }
                }
            }
            notifyUiChanged(context)
        }
    }

    private fun isClashRunning(context: Context): Boolean {
        return StatusClient(context).queryRunningAndProfile()?.first ?: false
    }

    private fun parseTunnelMode(raw: String?): TunnelState.Mode? {
        return when (raw?.trim()?.lowercase()) {
            "rule" -> TunnelState.Mode.Rule
            "global" -> TunnelState.Mode.Global
            "direct" -> TunnelState.Mode.Direct
            else -> null
        }
    }

    private suspend fun <T> withBoundClash(block: suspend IClashManager.() -> T): T? {
        Remote.acquireOverlayBinding()
        return try {
            withTimeoutOrNull(3500L) {
                runCatching { withClash { block() } }.getOrNull()
            }
        } finally {
            Remote.releaseOverlayBinding()
        }
    }

    private fun notifyUiChanged(context: Context) {
        runCatching {
            context.sendBroadcastSelf(Intent(Intents.ACTION_HUD_REFRESH))
            ClashAppWidgetProvider.requestUpdate(context)
            TileService.requestUpdate(context)
        }
    }
}
