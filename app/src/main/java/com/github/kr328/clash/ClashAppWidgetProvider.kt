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
import com.github.kr328.clash.remote.StatusClient
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.launch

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
                        runCatching {
                            withClash {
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

        fun requestUpdate(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, ClashAppWidgetProvider::class.java))
            if (ids.isNotEmpty()) {
                updateWidgets(context, manager, ids)
            }
        }

        private fun updateWidgets(
            context: Context,
            manager: AppWidgetManager,
            appWidgetIds: IntArray,
        ) {
            Global.launch {
                val currentProfile = runCatching { StatusClient(context).currentProfile() }.getOrNull()
                val running = currentProfile != null
                val modeName = if (running) {
                    runCatching { withClash { queryTunnelState().mode.name } }.getOrDefault("Rule")
                } else {
                    "Rule"
                }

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
                        if (running) "Clash Meta • Running" else "Clash Meta • Stopped"
                    )
                    setTextViewText(
                        R.id.widget_profile,
                        currentProfile ?: "Tap Start to connect"
                    )
                    setTextViewText(
                        R.id.widget_toggle_btn,
                        if (running) "Stop" else "Start"
                    )
                    setTextViewText(
                        R.id.widget_mode_btn,
                        "Mode: $modeName"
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
