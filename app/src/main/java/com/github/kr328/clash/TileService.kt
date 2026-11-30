package com.github.kr328.clash

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.compat.registerReceiverCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.constants.Permissions
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.remote.Remote
import com.github.kr328.clash.remote.StatusClient
import com.github.kr328.clash.service.R
import com.github.kr328.clash.util.startClashService
import com.github.kr328.clash.util.stopClashService
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@RequiresApi(Build.VERSION_CODES.N)
class TileService : TileService() {
    private var currentProfile = ""
    private var currentSubtitle = ""
    private var clashRunning = false

    override fun onClick() {
        val tile = qsTile ?: return

        when (tile.state) {
            Tile.STATE_INACTIVE -> {
                runCatching { startClashService() }
            }
            Tile.STATE_ACTIVE -> {
                stopClashService()
            }
        }
    }

    override fun onStartListening() {
        super.onStartListening()

        registerReceiverCompat(
            receiver,
            IntentFilter().apply {
                addAction(Intents.ACTION_CLASH_STARTED)
                addAction(Intents.ACTION_CLASH_STOPPED)
                addAction(Intents.ACTION_PROFILE_LOADED)
                addAction(Intents.ACTION_OVERRIDE_CHANGED)
                addAction(Intents.ACTION_HUD_REFRESH)
                addAction(Intents.ACTION_SERVICE_RECREATED)
            },
            Permissions.RECEIVE_SELF_BROADCASTS,
            null
        )

        refreshStateAsync()
    }

    override fun onStopListening() {
        super.onStopListening()

        runCatching { unregisterReceiver(receiver) }
    }

    private fun refreshStateAsync() {
        val name = StatusClient(this).currentProfile()
        clashRunning = name != null
        currentProfile = name ?: ""
        updateTile()

        if (clashRunning && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Global.launch {
                Remote.acquireOverlayBinding()
                val sub = try {
                    withTimeoutOrNull(2500L) {
                        runCatching {
                            withClash {
                                val mode = queryTunnelState().mode
                                val modeText = when (mode) {
                                    TunnelState.Mode.Global -> getString(DesignR.string.opt_mode_global)
                                    TunnelState.Mode.Direct -> getString(DesignR.string.opt_mode_direct)
                                    else -> getString(DesignR.string.opt_mode_rule)
                                }
                                if (mode == TunnelState.Mode.Direct) {
                                    modeText
                                } else {
                                    val firstGroup = queryProxyGroupNames(true).firstOrNull()
                                    val activeNode = firstGroup?.let { queryProxyGroup(it, ProxySort.Default).now }.orEmpty()
                                    if (activeNode.isNotBlank()) "$modeText · $activeNode" else modeText
                                }
                            }
                        }.getOrNull()
                    }.orEmpty()
                } finally {
                    Remote.releaseOverlayBinding()
                }
                currentSubtitle = sub
                updateTile()
            }
        } else {
            currentSubtitle = ""
            updateTile()
        }
    }

    private fun updateTile() {
        val tile = qsTile ?: return

        tile.state = if (clashRunning)
            Tile.STATE_ACTIVE
        else
            Tile.STATE_INACTIVE

        tile.label = if (currentProfile.isEmpty())
            getText(R.string.launch_name)
        else
            currentProfile

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (clashRunning && currentSubtitle.isNotBlank()) {
                currentSubtitle
            } else {
                ""
            }
        }

        tile.icon = Icon.createWithResource(this, R.drawable.ic_logo_service)

        tile.updateTile()
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshStateAsync()
        }
    }

    companion object {
        fun requestUpdate(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching {
                    requestListeningState(
                        context.applicationContext,
                        ComponentName(context.applicationContext, TileService::class.java)
                    )
                }
            }
        }
    }
}
