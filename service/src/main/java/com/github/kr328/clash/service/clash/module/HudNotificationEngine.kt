package com.github.kr328.clash.service.clash.module

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.github.kr328.clash.common.compat.getColorCompat
import com.github.kr328.clash.common.compat.pendingIntentFlags
import com.github.kr328.clash.common.constants.Components
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.core.util.trafficDownload
import com.github.kr328.clash.core.util.trafficUpload
import com.github.kr328.clash.service.HudNotificationActionReceiver
import com.github.kr328.clash.service.R
import com.github.kr328.clash.service.StatusProvider
import com.github.kr328.clash.service.store.ServiceStore

/**
 * Builds the iOS-Shortcuts / Live-Activity style Futuristic HUD Notification
 * supporting 0ms in-shade Mode switching, Node cycling, Connection severing,
 * Log recording toggle, and 1-tap launch into the Floating Quick HUD Pod.
 */
class HudNotificationEngine(private val service: Service) {

    private val store = ServiceStore(service)

    private var cachedMode: TunnelState.Mode = TunnelState.Mode.Rule
    private var cachedGroupName: String = ""
    private var cachedNodeName: String = ""
    private var cachedNodeDelay: Int = 0
    private var cachedConnCount: Int = 0
    private var cachedTopHost: String = ""
    private var lastTopologyRefreshMs: Long = 0L

    fun buildNotification(forceTopologyRefresh: Boolean = false): Notification {
        val nowMs = System.currentTimeMillis()
        if (forceTopologyRefresh || nowMs - lastTopologyRefreshMs >= 1800L) {
            refreshTopologySnapshot()
            lastTopologyRefreshMs = nowMs
        }

        val uiCtx = resolveLiveUiContext(service)
        val nowTraffic = runCatching { Clash.queryTrafficNow() }.getOrDefault(0L)
        val totalTraffic = runCatching { Clash.queryTrafficTotal() }.getOrDefault(0L)
        val upRate = "${nowTraffic.trafficUpload()}/s"
        val downRate = "${nowTraffic.trafficDownload()}/s"
        val totalUp = totalTraffic.trafficUpload()
        val totalDown = totalTraffic.trafficDownload()

        val profileName = StatusProvider.currentProfile ?: "Clash Meta Pro"
        val mode = cachedMode
        val modeLabel = when (mode) {
            TunnelState.Mode.Global -> uiCtx.getString(R.string.hud_mode_global)
            TunnelState.Mode.Direct -> uiCtx.getString(R.string.hud_mode_direct)
            else -> uiCtx.getString(R.string.hud_mode_rule)
        }

        val activeNodeDisplay = when {
            nowMs < transientNodeUntilMs && transientNodeMessage.isNotBlank() -> transientNodeMessage
            mode == TunnelState.Mode.Direct -> uiCtx.getString(R.string.hud_direct_mode_node)
            cachedNodeName.isNotBlank() && cachedGroupName.isNotBlank() ->
                "$cachedNodeName · $cachedGroupName"
            cachedNodeName.isNotBlank() -> cachedNodeName
            else -> profileName
        }

        val compactNodeDisplay = when {
            mode == TunnelState.Mode.Direct -> uiCtx.getString(R.string.hud_direct_mode_node)
            cachedNodeName.isNotBlank() -> cachedNodeName
            else -> profileName
        }

        val connSummary = when {
            nowMs < transientConnUntilMs && transientConnMessage.isNotBlank() -> transientConnMessage
            cachedConnCount <= 0 -> uiCtx.getString(R.string.hud_conn_idle)
            cachedTopHost.isNotBlank() ->
                uiCtx.getString(R.string.hud_conn_active_fmt, cachedConnCount, cachedTopHost)
            else -> uiCtx.getString(R.string.hud_conn_count_short, cachedConnCount)
        }

        val logRecording = store.logcatRunning

        val compactViews = RemoteViews(service.packageName, R.layout.notif_hud_collapsed).apply {
            setTextViewText(R.id.tv_hud_compact_mode, modeLabel)
            setTextViewText(R.id.tv_hud_compact_node, compactNodeDisplay)
            setTextViewText(
                R.id.tv_hud_compact_speed,
                "↑$upRate ↓$downRate · $cachedConnCount"
            )
        }

        val expandedViews = RemoteViews(service.packageName, R.layout.notif_hud_expanded).apply {
            setTextViewText(R.id.tv_hud_exp_speed, "↑ $upRate   ↓ $downRate")

            // Segmented Mode Switcher styling
            val activeText = ContextCompat.getColor(uiCtx, R.color.hud_notif_accent_on_fill)
            val idleText = ContextCompat.getColor(uiCtx, R.color.hud_notif_text_secondary)

            val isRule = mode != TunnelState.Mode.Global && mode != TunnelState.Mode.Direct
            val isGlobal = mode == TunnelState.Mode.Global
            val isDirect = mode == TunnelState.Mode.Direct

            setInt(
                R.id.btn_hud_mode_rule,
                "setBackgroundResource",
                if (isRule) R.drawable.bg_hud_notif_seg_active else R.drawable.bg_hud_notif_seg_idle
            )
            setTextColor(R.id.btn_hud_mode_rule, if (isRule) activeText else idleText)

            setInt(
                R.id.btn_hud_mode_global,
                "setBackgroundResource",
                if (isGlobal) R.drawable.bg_hud_notif_seg_active else R.drawable.bg_hud_notif_seg_idle
            )
            setTextColor(R.id.btn_hud_mode_global, if (isGlobal) activeText else idleText)

            setInt(
                R.id.btn_hud_mode_direct,
                "setBackgroundResource",
                if (isDirect) R.drawable.bg_hud_notif_seg_active else R.drawable.bg_hud_notif_seg_idle
            )
            setTextColor(R.id.btn_hud_mode_direct, if (isDirect) activeText else idleText)

            // Node Bento Tile
            setTextViewText(R.id.tv_hud_node_name, activeNodeDisplay)
            if (mode == TunnelState.Mode.Direct || cachedNodeDelay <= 0 || cachedNodeDelay >= 65535) {
                setTextViewText(R.id.tv_hud_node_delay, "")
            } else {
                setTextViewText(R.id.tv_hud_node_delay, "${cachedNodeDelay}ms")
                val delayColor = when {
                    cachedNodeDelay < 500 -> ContextCompat.getColor(uiCtx, R.color.hud_notif_emerald_text)
                    cachedNodeDelay <= 800 -> ContextCompat.getColor(uiCtx, R.color.hud_notif_amber_text)
                    else -> ContextCompat.getColor(uiCtx, R.color.hud_notif_danger_text)
                }
                setTextColor(R.id.tv_hud_node_delay, delayColor)
            }

            // Connections Bento Tile
            setTextViewText(R.id.tv_hud_conn_summary, connSummary)
            val connTextColor = if (nowMs < transientConnUntilMs) {
                ContextCompat.getColor(uiCtx, R.color.hud_notif_emerald_text)
            } else {
                ContextCompat.getColor(uiCtx, R.color.hud_notif_text_primary)
            }
            setTextColor(R.id.tv_hud_conn_summary, connTextColor)

            // Logs Shortcut Strip
            setTextViewText(
                R.id.btn_hud_toggle_log,
                uiCtx.getString(if (logRecording) R.string.hud_btn_rec_on else R.string.hud_btn_rec_idle)
            )
            setInt(
                R.id.btn_hud_toggle_log,
                "setBackgroundResource",
                if (logRecording) R.drawable.bg_hud_notif_pill_emerald else R.drawable.bg_hud_notif_pill_cyan
            )
            setTextColor(
                R.id.btn_hud_toggle_log,
                ContextCompat.getColor(
                    uiCtx,
                    if (logRecording) R.color.hud_notif_emerald_text else R.color.hud_notif_cyan_text
                )
            )

            // Bind PendingIntents
            setOnClickPendingIntent(R.id.btn_hud_mode_rule, buildModePendingIntent(201, "Rule"))
            setOnClickPendingIntent(R.id.btn_hud_mode_global, buildModePendingIntent(202, "Global"))
            setOnClickPendingIntent(R.id.btn_hud_mode_direct, buildModePendingIntent(203, "Direct"))
            setOnClickPendingIntent(
                R.id.btn_hud_stop,
                buildServiceReceiverPendingIntent(204, Intents.ACTION_CLASH_REQUEST_STOP)
            )

            setOnClickPendingIntent(
                R.id.btn_hud_cycle_node,
                buildServiceReceiverPendingIntent(205, Intents.ACTION_HUD_CYCLE_NODE)
            )
            val openProxiesPodPi = buildQuickHudPendingIntent(206, "proxies")
            setOnClickPendingIntent(R.id.btn_hud_open_node_top, openProxiesPodPi)
            setOnClickPendingIntent(R.id.tv_hud_node_name, openProxiesPodPi)

            setOnClickPendingIntent(
                R.id.btn_hud_cut_conn,
                buildServiceReceiverPendingIntent(207, Intents.ACTION_HUD_CUT_CONNECTIONS)
            )
            val openConnsPodPi = buildQuickHudPendingIntent(208, "connections")
            setOnClickPendingIntent(R.id.btn_hud_open_conn_top, openConnsPodPi)
            setOnClickPendingIntent(R.id.tv_hud_conn_summary, openConnsPodPi)

            setOnClickPendingIntent(R.id.btn_hud_open_logs, buildQuickHudPendingIntent(209, "logs"))
            setOnClickPendingIntent(R.id.btn_hud_toggle_log, buildToggleLogcatPendingIntent(210))
            setOnClickPendingIntent(R.id.btn_hud_open_pod, buildQuickHudPendingIntent(211, "shortcuts"))
        }

        val mainContentIntent = PendingIntent.getActivity(
            service,
            R.id.nf_clash_status,
            Intent().setComponent(Components.MAIN_ACTIVITY)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        )

        return NotificationCompat.Builder(service, StaticNotificationModule.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_logo_service)
            .setOngoing(true)
            .setColor(service.getColorCompat(R.color.color_clash))
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentTitle("$profileName · $modeLabel")
            .setContentText("↑ $upRate  ↓ $downRate · $compactNodeDisplay")
            .setSubText("↑ $totalUp  ↓ $totalDown")
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(compactViews)
            .setCustomBigContentView(expandedViews)
            .setContentIntent(mainContentIntent)
            .build()
    }

    private fun refreshTopologySnapshot() {
        runCatching {
            val tunnel = Clash.queryTunnelState()
            cachedMode = tunnel.mode

            val groupNames = if (tunnel.mode == TunnelState.Mode.Global) {
                listOf("GLOBAL") + Clash.queryGroupNames(true)
            } else {
                Clash.queryGroupNames(true)
            }

            var pickedGroup = ""
            var pickedNode = ""
            var pickedDelay = 0
            for (gName in groupNames) {
                val grp = Clash.queryGroup(gName, ProxySort.Default)
                if (grp.proxies.isNotEmpty() && grp.now.isNotBlank()) {
                    if (pickedGroup.isEmpty() || grp.type == "Selector") {
                        pickedGroup = gName
                        pickedNode = grp.now
                        pickedDelay = resolveLeafDelayInProcess(grp.now, 0)
                        if (grp.type == "Selector") break
                    }
                }
            }
            cachedGroupName = pickedGroup
            cachedNodeName = pickedNode
            cachedNodeDelay = pickedDelay

            val conns = Clash.queryConnections()
            cachedConnCount = conns.size
            val hottest = conns.maxByOrNull { it.download + it.upload }
            cachedTopHost = hottest?.displayHost?.take(22).orEmpty()
        }
    }

    private fun resolveLeafDelayInProcess(targetName: String, depth: Int): Int {
        if (depth > 4 || targetName.isBlank()) return 0
        val sub = runCatching { Clash.queryGroup(targetName, ProxySort.Default) }.getOrNull()
        if (sub != null && sub.proxies.isNotEmpty() && sub.now.isNotBlank() && sub.now != targetName) {
            val matched = sub.proxies.firstOrNull { it.name == sub.now }
            if (matched != null && !matched.isGroup && matched.delay in 1 until 65535) {
                return matched.delay
            }
            return resolveLeafDelayInProcess(sub.now, depth + 1)
        }
        return 0
    }

    private fun buildModePendingIntent(reqCode: Int, modeName: String): PendingIntent {
        val intent = Intent(service, HudNotificationActionReceiver::class.java)
            .setAction(Intents.ACTION_HUD_SET_MODE)
            .putExtra(Intents.EXTRA_HUD_MODE, modeName)
        return PendingIntent.getBroadcast(
            service,
            reqCode,
            intent,
            pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        )
    }

    private fun buildServiceReceiverPendingIntent(reqCode: Int, action: String): PendingIntent {
        val intent = Intent(service, HudNotificationActionReceiver::class.java)
            .setAction(action)
        return PendingIntent.getBroadcast(
            service,
            reqCode,
            intent,
            pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        )
    }

    private fun buildToggleLogcatPendingIntent(reqCode: Int): PendingIntent {
        val intent = Intent(Intents.ACTION_HUD_TOGGLE_LOGCAT)
            .setComponent(Components.HUD_LOGCAT_RECEIVER)
        return PendingIntent.getBroadcast(
            service,
            reqCode,
            intent,
            pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        )
    }

    private fun buildQuickHudPendingIntent(reqCode: Int, tab: String): PendingIntent {
        val intent = Intent()
            .setComponent(Components.QUICK_HUD_ACTIVITY)
            .putExtra(Intents.EXTRA_QUICK_HUD_TAB, tab)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        return PendingIntent.getActivity(
            service,
            reqCode,
            intent,
            pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        )
    }

    private fun resolveLiveUiContext(base: Context): Context {
        return runCatching {
            val sysUiMode = Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            val curUiMode = base.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            if (sysUiMode != curUiMode) {
                val cfg = Configuration(base.resources.configuration)
                cfg.uiMode = (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or sysUiMode
                base.createConfigurationContext(cfg)
            } else {
                base
            }
        }.getOrDefault(base)
    }

    companion object {
        @Volatile
        private var transientConnMessage: String = ""

        @Volatile
        private var transientConnUntilMs: Long = 0L

        @Volatile
        private var transientNodeMessage: String = ""

        @Volatile
        private var transientNodeUntilMs: Long = 0L

        fun postTransientConnFeedback(msg: String, durationMs: Long = 2800L) {
            transientConnMessage = msg
            transientConnUntilMs = System.currentTimeMillis() + durationMs
        }

        fun postTransientNodeFeedback(msg: String, durationMs: Long = 2400L) {
            transientNodeMessage = msg
            transientNodeUntilMs = System.currentTimeMillis() + durationMs
        }
    }
}
