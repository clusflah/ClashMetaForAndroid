package com.github.kr328.clash.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.getSystemService
import com.github.kr328.clash.ClashAppWidgetProvider
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.remote.StatusClient
import com.github.kr328.clash.service.store.ServiceStore
import kotlinx.coroutines.launch

/**
 * Monitors Wi-Fi / Cellular network changes for On-Demand automation:
 * - Entering a trusted Wi-Fi SSID pauses Clash or switches to Direct mode.
 * - Leaving trusted Wi-Fi (or moving to Cellular) automatically restores previous state.
 */
object OnDemandMonitor {
    @Volatile
    private var registered = false

    @Volatile
    private var pausedByOnDemand = false

    @Volatile
    private var previousModeBeforeDirect: TunnelState.Mode? = null

    @Volatile
    private var lastAppliedTrustedState: Boolean? = null

    fun start(context: Context) {
        if (registered) return
        val appCtx = context.applicationContext
        val cm = appCtx.getSystemService<ConnectivityManager>() ?: return

        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        val callback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    runCatching { evaluate(appCtx, caps) }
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
                    runCatching { evaluate(appCtx, caps) }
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
        val cm = context.getSystemService<ConnectivityManager>() ?: return
        val activeCaps = cm.allNetworks
            .mapNotNull { cm.getNetworkCapabilities(it) }
            .firstOrNull {
                !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        evaluate(context, activeCaps)
    }

    private fun evaluate(context: Context, caps: NetworkCapabilities?) {
        val store = ServiceStore(context)
        if (!store.onDemandEnabled || store.onDemandTrustedSsids.isEmpty()) {
            lastAppliedTrustedState = null
            return
        }

        val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val ssid = if (isWifi) readCurrentWifiSsid(context, caps) else null
        val onTrustedWifi = ssid != null && store.onDemandTrustedSsids.any { it.equals(ssid, ignoreCase = true) }

        if (lastAppliedTrustedState == onTrustedWifi) return
        lastAppliedTrustedState = onTrustedWifi

        Global.launch {
            val running = runCatching { StatusClient(context).currentProfile() != null }.getOrDefault(false)
            if (onTrustedWifi) {
                Log.i("OnDemand: entered trusted Wi-Fi '$ssid', action=${store.onDemandAction}")
                if (store.onDemandAction == "pause") {
                    if (running) {
                        pausedByOnDemand = true
                        context.stopClashService()
                    }
                } else {
                    if (running) {
                        runCatching {
                            withClash {
                                val currentMode = queryTunnelState().mode
                                if (currentMode != TunnelState.Mode.Direct) {
                                    previousModeBeforeDirect = currentMode
                                    val o = queryOverride(Clash.OverrideSlot.Session)
                                    o.mode = TunnelState.Mode.Direct
                                    patchOverride(Clash.OverrideSlot.Session, o)
                                }
                            }
                        }
                    }
                }
            } else {
                Log.i("OnDemand: left trusted Wi-Fi (current=${ssid ?: "cellular/other"}), restoring")
                if (pausedByOnDemand) {
                    pausedByOnDemand = false
                    if (!running) {
                        context.startClashServiceChecked()
                    }
                } else if (previousModeBeforeDirect != null && running) {
                    val restoreMode = previousModeBeforeDirect ?: TunnelState.Mode.Rule
                    previousModeBeforeDirect = null
                    runCatching {
                        withClash {
                            val o = queryOverride(Clash.OverrideSlot.Session)
                            o.mode = restoreMode
                            patchOverride(Clash.OverrideSlot.Session, o)
                        }
                    }
                }
            }
            ClashAppWidgetProvider.requestUpdate(context)
        }
    }
}
