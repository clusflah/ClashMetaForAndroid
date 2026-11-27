package com.github.kr328.clash.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.service.clash.module.HudNotificationEngine
import com.github.kr328.clash.service.util.sendBroadcastSelf
import com.github.kr328.clash.service.util.sendOverrideChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Runs inside :background process to execute 0ms in-shade Notification HUD actions
 * without opening an Activity or collapsing the Android notification shade.
 */
class HudNotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (!StatusProvider.serviceRunning) return
        val action = intent.action ?: return

        val pendingResult = goAsync()
        Global.launch(Dispatchers.IO) {
            try {
                when (action) {
                    Intents.ACTION_HUD_SET_MODE -> {
                        val raw = intent.getStringExtra(Intents.EXTRA_HUD_MODE).orEmpty()
                        val targetMode = when {
                            raw.equals("Global", ignoreCase = true) -> TunnelState.Mode.Global
                            raw.equals("Direct", ignoreCase = true) -> TunnelState.Mode.Direct
                            else -> TunnelState.Mode.Rule
                        }
                        runCatching {
                            val session = Clash.queryOverride(Clash.OverrideSlot.Session)
                            session.mode = targetMode
                            Clash.patchOverride(Clash.OverrideSlot.Session, session)
                        }
                        context.sendOverrideChanged()
                        context.sendBroadcastSelf(Intent(Intents.ACTION_HUD_REFRESH))
                    }

                    Intents.ACTION_HUD_CYCLE_NODE -> {
                        runCatching {
                            val tunnel = Clash.queryTunnelState()
                            val candidates = if (tunnel.mode == TunnelState.Mode.Global) {
                                listOf("GLOBAL") + Clash.queryGroupNames(true)
                            } else {
                                Clash.queryGroupNames(true)
                            }
                            var targetGroup = ""
                            var nextNode = ""
                            for (gName in candidates) {
                                val grp = Clash.queryGroup(gName, ProxySort.Default)
                                if (grp.type == "Selector" && grp.proxies.size > 1) {
                                    val pool = grp.proxies.filter {
                                        !it.name.equals("REJECT", ignoreCase = true) &&
                                            !it.name.equals("REJECT-DROP", ignoreCase = true)
                                    }.ifEmpty { grp.proxies }
                                    val testedHealthy = pool.filter { it.delay in 1 until 65535 }
                                    val effectivePool = if (testedHealthy.size >= 2) testedHealthy else pool
                                    val curIdx = effectivePool.indexOfFirst { it.name == grp.now }
                                    val nextIdx = if (curIdx < 0) 0 else (curIdx + 1) % effectivePool.size
                                    targetGroup = gName
                                    nextNode = effectivePool[nextIdx].name
                                    break
                                }
                            }
                            if (targetGroup.isNotBlank() && nextNode.isNotBlank()) {
                                if (Clash.patchSelector(targetGroup, nextNode)) {
                                    HudNotificationEngine.postTransientNodeFeedback(
                                        context.getString(R.string.hud_switched_node_fmt, nextNode)
                                    )
                                }
                            }
                        }
                        context.sendBroadcastSelf(Intent(Intents.ACTION_HUD_REFRESH))
                    }

                    Intents.ACTION_HUD_CUT_CONNECTIONS -> {
                        runCatching {
                            val count = Clash.queryConnections().size
                            Clash.closeAllConnections()
                            HudNotificationEngine.postTransientConnFeedback(
                                context.getString(R.string.hud_cut_done_fmt, count)
                            )
                        }
                        context.sendBroadcastSelf(Intent(Intents.ACTION_HUD_REFRESH))
                    }

                    Intents.ACTION_CLASH_REQUEST_STOP -> {
                        context.sendBroadcastSelf(Intent(Intents.ACTION_CLASH_REQUEST_STOP))
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
