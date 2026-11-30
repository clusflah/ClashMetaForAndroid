package com.github.kr328.clash

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.compat.pendingIntentFlags
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.remote.Remote
import com.github.kr328.clash.remote.StatusClient
import com.github.kr328.clash.service.remote.IClashManager
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class ClashAppWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        updateWidgets(context, appWidgetManager, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            actionCycleMode(context) -> {
                val pendingResult = goAsync()
                Global.launch {
                    try {
                        withBoundClash {
                            val current = queryTunnelState().mode
                            val next = when (current) {
                                TunnelState.Mode.Rule -> TunnelState.Mode.Global
                                TunnelState.Mode.Global -> TunnelState.Mode.Direct
                                else -> TunnelState.Mode.Rule
                            }
                            val o = queryOverride(Clash.OverrideSlot.Session)
                            o.mode = next
                            patchOverride(Clash.OverrideSlot.Session, o)
                        }
                        requestUpdate(context)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
            actionRefresh(context) -> {
                requestUpdate(context)
            }
        }
    }

    companion object {
        fun actionCycleMode(context: Context) = "${context.packageName}.widget.CYCLE_MODE"
        fun actionRefresh(context: Context) = "${context.packageName}.widget.REFRESH"

        private suspend fun <T> withBoundClash(block: suspend IClashManager.() -> T): T? {
            Remote.acquireOverlayBinding()
            return try {
                withTimeoutOrNull(2500L) {
                    runCatching { withClash { block() } }.getOrNull()
                }
            } finally {
                Remote.releaseOverlayBinding()
            }
        }

        fun requestUpdate(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, ClashAppWidgetProvider::class.java))
            if (ids.isNotEmpty()) {
                updateWidgets(context, manager, ids)
            }
        }

        private fun localizedModeName(context: Context, mode: TunnelState.Mode): String = when (mode) {
            TunnelState.Mode.Global -> context.getString(DesignR.string.opt_mode_global)
            TunnelState.Mode.Direct -> context.getString(DesignR.string.opt_mode_direct)
            else -> context.getString(DesignR.string.opt_mode_rule)
        }

        private fun updateWidgets(
            context: Context,
            manager: AppWidgetManager,
            appWidgetIds: IntArray,
        ) {
            Global.launch {
                val currentProfile = runCatching { StatusClient(context).currentProfile() }.getOrNull()
                val running = currentProfile != null
                val mode = if (running) {
                    withBoundClash { queryTunnelState().mode } ?: TunnelState.Mode.Rule
                } else {
                    TunnelState.Mode.Rule
                }
                val modeName = localizedModeName(context, mode)

                val openMainPi = PendingIntent.getActivity(
                    context,
                    100,
                    Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
                )

                val togglePi = PendingIntent.getActivity(
                    context,
                    101,
                    Intent(Intents.ACTION_TOGGLE_CLASH)
                        .setClass(context, ExternalControlActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                    pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
                )

                val cycleModePi = PendingIntent.getBroadcast(
                    context,
                    102,
                    Intent(context, ClashAppWidgetProvider::class.java).setAction(actionCycleMode(context)),
                    pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
                )

                val openProxiesPi = PendingIntent.getActivity(
                    context,
                    103,
                    Intent(context, ProxyActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
                )

                val views = RemoteViews(context.packageName, R.layout.widget_clash_control).apply {
                    setTextViewText(
                        R.id.widget_status,
                        context.getString(
                            if (running) DesignR.string.opt_widget_status_running
                            else DesignR.string.opt_widget_status_stopped
                        )
                    )
                    setTextViewText(
                        R.id.widget_profile,
                        currentProfile?.takeIf { it.isNotBlank() }
                            ?: context.getString(
                                if (running) DesignR.string.loading else DesignR.string.opt_tap_start
                            )
                    )
                    setTextViewText(
                        R.id.widget_toggle_btn,
                        context.getString(if (running) DesignR.string.opt_btn_stop else DesignR.string.opt_btn_start)
                    )
                    setTextViewText(
                        R.id.widget_mode_btn,
                        context.getString(DesignR.string.opt_widget_mode_fmt, modeName)
                    )
                    setTextViewText(
                        R.id.widget_proxies_btn,
                        context.getString(DesignR.string.opt_tile_proxy)
                    )

                    setOnClickPendingIntent(R.id.widget_root, openMainPi)
                    setOnClickPendingIntent(R.id.widget_toggle_btn, togglePi)
                    setOnClickPendingIntent(R.id.widget_mode_btn, cycleModePi)
                    setOnClickPendingIntent(R.id.widget_proxies_btn, openProxiesPi)
                }

                appWidgetIds.forEach { id ->
                    manager.updateAppWidget(id, views)
                }
            }
        }
    }
}
