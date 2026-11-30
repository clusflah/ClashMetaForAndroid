package com.github.kr328.clash.service.clash.module

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import com.github.kr328.clash.common.compat.getColorCompat
import com.github.kr328.clash.common.compat.pendingIntentFlags
import com.github.kr328.clash.common.constants.Components
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.core.util.trafficDownload
import com.github.kr328.clash.core.util.trafficTotal
import com.github.kr328.clash.core.util.trafficUpload
import com.github.kr328.clash.service.HudNotificationActionReceiver
import com.github.kr328.clash.service.R
import com.github.kr328.clash.service.StatusProvider
import com.github.kr328.clash.service.store.ServiceStore
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Builds the iOS-Shortcuts / Live-Activity style Futuristic HUD Notification
 * supporting 0ms in-shade Mode switching, Node cycling, Connection severing,
 * Log recording toggle, and 1-tap launch into the Floating Quick HUD Pod.
 *
 * All dynamic visual states toggle pre-styled XML views via View.VISIBLE/GONE so
 * SystemUI always resolves day/night colors and drawables consistently from the
 * same Configuration (preventing dark-on-dark mismatches on frosted/OEM shades).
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
    private var lastRenderedSignature: String = ""

    private val rulePi by lazy { buildModePendingIntent(201, "Rule") }
    private val globalPi by lazy { buildModePendingIntent(202, "Global") }
    private val directPi by lazy { buildModePendingIntent(203, "Direct") }
    private val stopPi by lazy { buildServiceReceiverPendingIntent(204, Intents.ACTION_CLASH_REQUEST_STOP) }
    private val cycleNodePi by lazy { buildServiceReceiverPendingIntent(205, Intents.ACTION_HUD_CYCLE_NODE) }
    private val openProxiesPodPi by lazy { buildQuickHudPendingIntent(206, "proxies") }
    private val cutConnPi by lazy { buildServiceReceiverPendingIntent(207, Intents.ACTION_HUD_CUT_CONNECTIONS) }
    private val openConnsPodPi by lazy { buildQuickHudPendingIntent(208, "connections") }
    private val openLogsPodPi by lazy { buildQuickHudPendingIntent(209, "logs") }
    private val toggleLogPi by lazy { buildToggleLogcatPendingIntent(210) }
    private val openShortcutsPodPi by lazy { buildQuickHudPendingIntent(211, "shortcuts") }
    private val mainContentIntent by lazy {
        PendingIntent.getActivity(
            service,
            R.id.nf_clash_status,
            Intent().setComponent(Components.MAIN_ACTIVITY)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        )
    }

    fun buildNotification(forceTopologyRefresh: Boolean = false): Notification {
        return buildNotificationInternal(forceTopologyRefresh = forceTopologyRefresh, skipIfUnchanged = false)!!
    }

    fun buildNotificationIfChanged(forceTopologyRefresh: Boolean = false): Notification? {
        return buildNotificationInternal(
            forceTopologyRefresh = forceTopologyRefresh,
            skipIfUnchanged = !forceTopologyRefresh
        )
    }

    private fun buildNotificationInternal(
        forceTopologyRefresh: Boolean,
        skipIfUnchanged: Boolean,
    ): Notification? {
        val nowMs = System.currentTimeMillis()
        if (forceTopologyRefresh || nowMs - lastTopologyRefreshMs >= 1800L) {
            refreshTopologySnapshot()
            lastTopologyRefreshMs = nowMs
        }

        val nowTraffic = runCatching { Clash.queryTrafficNow() }.getOrDefault(0L)
        val totalTraffic = runCatching { Clash.queryTrafficTotal() }.getOrDefault(0L)

        val compactUp = compactTraffic(nowTraffic.trafficUpload())
        val compactDown = compactTraffic(nowTraffic.trafficDownload())
        val upRate = "$compactUp/s"
        val downRate = "$compactDown/s"
        val totalUp = compactTraffic(totalTraffic.trafficUpload())
        val totalDown = compactTraffic(totalTraffic.trafficDownload())
        val totalAll = compactTraffic(totalTraffic.trafficTotal())

        val profileName = StatusProvider.currentProfile ?: "Clash Meta"
        val mode = cachedMode
        val modeLabel = when (mode) {
            TunnelState.Mode.Global -> service.getString(R.string.hud_mode_global)
            TunnelState.Mode.Direct -> service.getString(R.string.hud_mode_direct)
            else -> service.getString(R.string.hud_mode_rule)
        }

        val hasNodeFeedback = nowMs < transientNodeUntilMs && transientNodeMessage.isNotBlank()
        val activeNodeDisplay = when {
            mode == TunnelState.Mode.Direct -> service.getString(R.string.hud_direct_mode_node)
            cachedNodeName.isNotBlank() && cachedGroupName.isNotBlank() ->
                "$cachedNodeName · $cachedGroupName"
            cachedNodeName.isNotBlank() -> cachedNodeName
            else -> profileName
        }

        val compactNodeDisplay = when {
            mode == TunnelState.Mode.Direct -> service.getString(R.string.hud_direct_mode_node)
            cachedNodeName.isNotBlank() -> cachedNodeName
            else -> profileName
        }

        val hasConnFeedback = nowMs < transientConnUntilMs && transientConnMessage.isNotBlank()
        val connDetailText = when {
            cachedConnCount <= 0 -> service.getString(R.string.hud_conn_idle)
            cachedTopHost.isNotBlank() -> cachedTopHost
            else -> service.getString(R.string.hud_conn_count_short, cachedConnCount)
        }

        val logRecording = store.logcatRunning

        val sig = "$profileName|$mode|$compactUp|$compactDown|$totalAll|$activeNodeDisplay|$cachedNodeDelay|" +
            "${if (hasNodeFeedback) transientNodeMessage else ""}|$cachedConnCount|$connDetailText|" +
            "${if (hasConnFeedback) transientConnMessage else ""}|$logRecording"
        if (skipIfUnchanged && sig == lastRenderedSignature) {
            return null
        }
        lastRenderedSignature = sig

        val compactViews = RemoteViews(service.packageName, R.layout.notif_hud_collapsed).apply {
            setTextViewText(R.id.tv_hud_compact_mode, modeLabel)
            setTextViewText(R.id.tv_hud_compact_node, compactNodeDisplay)
            setTextViewText(R.id.tv_hud_compact_up, "↑$compactUp")
            setTextViewText(R.id.tv_hud_compact_down, "↓$compactDown")
        }

        val expandedViews = RemoteViews(service.packageName, R.layout.notif_hud_expanded).apply {
            // Row 1: Symmetrical Segmented Mode Switcher (pure XML visibility toggle)
            val isRule = mode != TunnelState.Mode.Global && mode != TunnelState.Mode.Direct
            val isGlobal = mode == TunnelState.Mode.Global
            val isDirect = mode == TunnelState.Mode.Direct

            setViewVisibility(R.id.btn_hud_mode_rule_active, if (isRule) View.VISIBLE else View.GONE)
            setViewVisibility(R.id.btn_hud_mode_rule_idle, if (isRule) View.GONE else View.VISIBLE)

            setViewVisibility(R.id.btn_hud_mode_global_active, if (isGlobal) View.VISIBLE else View.GONE)
            setViewVisibility(R.id.btn_hud_mode_global_idle, if (isGlobal) View.GONE else View.VISIBLE)

            setViewVisibility(R.id.btn_hud_mode_direct_active, if (isDirect) View.VISIBLE else View.GONE)
            setViewVisibility(R.id.btn_hud_mode_direct_idle, if (isDirect) View.GONE else View.VISIBLE)

            // Row 2: Live Speed Telemetry Strip
            setTextViewText(R.id.tv_hud_exp_up, "↑ $upRate")
            setTextViewText(R.id.tv_hud_exp_down, "↓ $downRate")
            setTextViewText(R.id.tv_hud_exp_total, service.getString(R.string.hud_total_fmt, totalAll))

            // Row 3 Left: Node Bento Tile
            val showDelay = mode != TunnelState.Mode.Direct && cachedNodeDelay in 1 until 65535
            val delayText = if (showDelay) "${cachedNodeDelay}ms" else ""
            val isGoodDelay = showDelay && cachedNodeDelay < 500
            val isWarnDelay = showDelay && cachedNodeDelay in 500..800
            val isBadDelay = showDelay && cachedNodeDelay > 800

            setViewVisibility(R.id.tv_hud_node_delay_good, if (isGoodDelay) View.VISIBLE else View.GONE)
            setViewVisibility(R.id.tv_hud_node_delay_warn, if (isWarnDelay) View.VISIBLE else View.GONE)
            setViewVisibility(R.id.tv_hud_node_delay_bad, if (isBadDelay) View.VISIBLE else View.GONE)
            if (isGoodDelay) setTextViewText(R.id.tv_hud_node_delay_good, delayText)
            if (isWarnDelay) setTextViewText(R.id.tv_hud_node_delay_warn, delayText)
            if (isBadDelay) setTextViewText(R.id.tv_hud_node_delay_bad, delayText)

            if (hasNodeFeedback) {
                setViewVisibility(R.id.tv_hud_node_name, View.GONE)
                setViewVisibility(R.id.tv_hud_node_feedback, View.VISIBLE)
                setTextViewText(R.id.tv_hud_node_feedback, transientNodeMessage)
            } else {
                setViewVisibility(R.id.tv_hud_node_name, View.VISIBLE)
                setViewVisibility(R.id.tv_hud_node_feedback, View.GONE)
                setTextViewText(R.id.tv_hud_node_name, activeNodeDisplay)
            }

            // Row 3 Right: Connections Bento Tile
            setTextViewText(R.id.tv_hud_conn_count, cachedConnCount.toString())
            if (hasConnFeedback) {
                setViewVisibility(R.id.tv_hud_conn_summary, View.GONE)
                setViewVisibility(R.id.tv_hud_conn_feedback, View.VISIBLE)
                setTextViewText(R.id.tv_hud_conn_feedback, transientConnMessage)
            } else {
                setViewVisibility(R.id.tv_hud_conn_summary, View.VISIBLE)
                setViewVisibility(R.id.tv_hud_conn_feedback, View.GONE)
                setTextViewText(R.id.tv_hud_conn_summary, connDetailText)
            }

            // Row 4: Logs Capture Pill Toggle
            setViewVisibility(R.id.btn_hud_toggle_log_idle, if (logRecording) View.GONE else View.VISIBLE)
            setViewVisibility(R.id.btn_hud_toggle_log_rec, if (logRecording) View.VISIBLE else View.GONE)

            // Bind cached PendingIntents (zero per-second Binder IPC)
            setOnClickPendingIntent(R.id.btn_hud_mode_rule_active, rulePi)
            setOnClickPendingIntent(R.id.btn_hud_mode_rule_idle, rulePi)
            setOnClickPendingIntent(R.id.btn_hud_mode_global_active, globalPi)
            setOnClickPendingIntent(R.id.btn_hud_mode_global_idle, globalPi)
            setOnClickPendingIntent(R.id.btn_hud_mode_direct_active, directPi)
            setOnClickPendingIntent(R.id.btn_hud_mode_direct_idle, directPi)

            setOnClickPendingIntent(R.id.btn_hud_stop, stopPi)

            setOnClickPendingIntent(R.id.btn_hud_cycle_node, cycleNodePi)
            setOnClickPendingIntent(R.id.btn_hud_open_node_top, openProxiesPodPi)
            setOnClickPendingIntent(R.id.tv_hud_node_name, openProxiesPodPi)
            setOnClickPendingIntent(R.id.tv_hud_node_feedback, openProxiesPodPi)

            setOnClickPendingIntent(R.id.btn_hud_cut_conn, cutConnPi)
            setOnClickPendingIntent(R.id.btn_hud_open_conn_top, openConnsPodPi)
            setOnClickPendingIntent(R.id.tv_hud_conn_summary, openConnsPodPi)
            setOnClickPendingIntent(R.id.tv_hud_conn_feedback, openConnsPodPi)

            setOnClickPendingIntent(R.id.btn_hud_open_logs, openLogsPodPi)
            setOnClickPendingIntent(R.id.btn_hud_toggle_log_idle, toggleLogPi)
            setOnClickPendingIntent(R.id.btn_hud_toggle_log_rec, toggleLogPi)
            setOnClickPendingIntent(R.id.btn_hud_open_pod, openShortcutsPodPi)
        }

        return NotificationCompat.Builder(service, StaticNotificationModule.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_logo_service)
            .setOngoing(true)
            .setColor(service.getColorCompat(R.color.color_clash))
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentTitle("$profileName · $modeLabel")
            .setContentText("↑$upRate ↓$downRate · $compactNodeDisplay")
            .setSubText("↑$totalUp ↓$totalDown")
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
                        val directLeaf = grp.proxies.firstOrNull { it.name == grp.now }
                        pickedDelay = when {
                            directLeaf == null -> 0
                            !directLeaf.isGroup -> if (directLeaf.delay in 1 until 65535) directLeaf.delay else 0
                            else -> resolveLeafDelayInProcess(directLeaf.name, 0)
                        }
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
            cachedTopHost = hottest?.displayHost?.take(28).orEmpty()
        }
    }

    private fun resolveLeafDelayInProcess(targetName: String, depth: Int): Int {
        if (depth > 4 || targetName.isBlank()) return 0
        val sub = runCatching { Clash.queryGroup(targetName, ProxySort.Default) }.getOrNull()
        if (sub != null && sub.proxies.isNotEmpty() && sub.now.isNotBlank() && sub.now != targetName) {
            val matched = sub.proxies.firstOrNull { it.name == sub.now } ?: return 0
            if (!matched.isGroup) {
                return if (matched.delay in 1 until 65535) matched.delay else 0
            }
            return resolveLeafDelayInProcess(matched.name, depth + 1)
        }
        return 0
    }

    private fun compactTraffic(raw: String): String {
        val parts = raw.trim().split(' ')
        if (parts.size < 2) return raw
        val value = parts[0].toDoubleOrNull() ?: return raw
        val unit = when (parts[1]) {
            "GiB", "GB" -> "G"
            "MiB", "MB" -> "M"
            "KiB", "KB" -> "K"
            "Bytes", "B" -> "B"
            else -> parts[1]
        }
        if (unit == "B") {
            return "${value.roundToInt()}B"
        }
        return when {
            value >= 100.0 -> "${value.roundToInt()}$unit"
            unit == "K" && value >= 10.0 -> "${value.roundToInt()}K"
            else -> String.format(Locale.US, "%.1f%s", value, unit)
        }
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
