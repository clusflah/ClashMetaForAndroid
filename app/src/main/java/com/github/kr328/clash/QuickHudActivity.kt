package com.github.kr328.clash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.getSystemService
import com.github.kr328.clash.ai.AiLogContextHolder
import com.github.kr328.clash.common.compat.startForegroundServiceCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ConnectionInfo
import com.github.kr328.clash.core.model.LogMessage
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.core.model.ProxyGroup
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.core.util.trafficDownload
import com.github.kr328.clash.core.util.trafficUpload
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.util.TvCompat
import com.github.kr328.clash.remote.Broadcasts
import com.github.kr328.clash.remote.Remote
import com.github.kr328.clash.remote.StatusClient
import com.github.kr328.clash.service.RemoteService
import com.github.kr328.clash.service.remote.ILogObserver
import com.github.kr328.clash.service.remote.IRemoteService
import com.github.kr328.clash.service.remote.unwrap
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.service.util.sendBroadcastSelf
import com.github.kr328.clash.service.util.sendOverrideChanged
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.HudDialogCard
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.ForegroundAppTracker
import com.github.kr328.clash.util.OnDemandMonitor
import com.github.kr328.clash.util.StartClashResult
import com.github.kr328.clash.util.startClashServiceChecked
import com.github.kr328.clash.util.stopClashService
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.roundToInt

enum class QuickHudTab { PROXIES, CONNECTIONS, LOGS, SHORTCUTS }

internal fun parseQuickHudTab(raw: String?): QuickHudTab {
    return when (raw?.lowercase(Locale.ROOT)) {
        "connections", "conns" -> QuickHudTab.CONNECTIONS
        "logs", "logcat" -> QuickHudTab.LOGS
        "shortcuts", "actions", "overview" -> QuickHudTab.SHORTCUTS
        else -> QuickHudTab.PROXIES
    }
}

internal fun QuickHudTab.toExtraKey(): String = when (this) {
    QuickHudTab.PROXIES -> "proxies"
    QuickHudTab.CONNECTIONS -> "connections"
    QuickHudTab.LOGS -> "logs"
    QuickHudTab.SHORTCUTS -> "shortcuts"
}

internal fun hasSystemOverlayPermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
    } else {
        true
    }
}

internal fun canDrawQuickHudOverlay(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1 &&
        CmfaAccessibilityService.isConnected
    ) {
        return true
    }
    return hasSystemOverlayPermission(context)
}

internal fun startQuickHudOverlay(context: Context, tab: String?): Boolean {
    if (!canDrawQuickHudOverlay(context)) return false
    val a11y = CmfaAccessibilityService.instance
    val store = ServiceStore(context)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1 &&
        a11y != null &&
        (store.preferAccessibilityOverlay || !hasSystemOverlayPermission(context))
    ) {
        val shown = QuickHudOverlayHost.show(
            context = a11y,
            tab = parseQuickHudTab(tab),
            interactiveFocus = TvCompat.isTelevision(context),
            onDismissed = null
        )
        if (shown) return true
    }

    val intent = Intent(context, QuickHudOverlayService::class.java).apply {
        if (!tab.isNullOrBlank()) {
            putExtra(Intents.EXTRA_QUICK_HUD_TAB, tab)
        }
        putExtra(Intents.EXTRA_QUICK_HUD_INTERACTIVE_FOCUS, TvCompat.isTelevision(context))
    }
    return runCatching {
        context.startForegroundServiceCompat(intent)
        true
    }.getOrElse {
        runCatching {
            context.startService(intent)
            true
        }.getOrDefault(false)
    }
}

internal fun formatCompactHudTraffic(raw: String): String {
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
    if (unit == "B") return "${value.roundToInt()}B"
    return when {
        value >= 100.0 -> "${value.roundToInt()}$unit"
        unit == "K" && value >= 10.0 -> "${value.roundToInt()}K"
        else -> String.format(Locale.US, "%.1f%s", value, unit)
    }
}

private val QHUD_REGEX_PROTO = Regex("\\[(TCP|UDP|DNS|APP|TUN|ICMP|DOH|DOT)\\]", RegexOption.IGNORE_CASE)
private val QHUD_REGEX_TARGET = Regex("-->\\s*([^\\s]+)")
private val QHUD_REGEX_RULE = Regex("match\\s+([A-Za-z0-9_-]+(?:\\([^)]*\\))?)")
private val QHUD_REGEX_CHAIN = Regex("using\\s+(.+)$")

/**
 * Shared stateful controller powering both [QuickHudOverlayService] (true non-blocking system
 * floating overlay) and [QuickHudActivity] (fallback modal when overlay permission is not granted).
 */
class QuickHudController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onLaunchActivity: (Intent) -> Unit,
    private val onDismiss: () -> Unit,
    private val onInlineInputModeChanged: (() -> Unit)? = null,
) : Broadcasts.Observer {

    private val uiStore = UiStore(context)
    private val serviceStore = ServiceStore(context)
    private val powerManager = context.getSystemService<PowerManager>()
    private val connJson = Json { ignoreUnknownKeys = true }

    var activeTab by mutableStateOf(QuickHudTab.PROXIES)
    var isRunning by mutableStateOf(Remote.broadcasts.clashRunning)
    var currentMode by mutableStateOf(TunnelState.Mode.Rule)
    var upSpeed by mutableStateOf("0B/s")
    var downSpeed by mutableStateOf("0B/s")
    var compactUp by mutableStateOf("0B")
    var compactDown by mutableStateOf("0B")

    // Proxies state
    var groupNames by mutableStateOf<List<String>>(emptyList())
    var selectedGroupIndex by mutableIntStateOf(0)
    var activeGroup by mutableStateOf<ProxyGroup?>(null)
    var activeNodeDisplay by mutableStateOf("")
    var testingLatency by mutableStateOf(false)
    var inspectingProxy by mutableStateOf<Proxy?>(null)

    // Inline Quick Rule creator & Foreground-App Awareness state
    private var _inlineQuickRuleSeed by mutableStateOf<QuickRuleSeed?>(null)
    var inlineQuickRuleSeed: QuickRuleSeed?
        get() = _inlineQuickRuleSeed
        set(value) {
            val changed = (_inlineQuickRuleSeed == null) != (value == null)
            _inlineQuickRuleSeed = value
            if (changed) onInlineInputModeChanged?.invoke()
        }

    var onlyForegroundAppConns by mutableStateOf(false)
    var onlyForegroundAppLogs by mutableStateOf(false)
    var fgSceneStateVersion by mutableIntStateOf(0)

    // Connections state
    var connections by mutableStateOf<List<ConnectionInfo>>(emptyList())
    var connRates by mutableStateOf<Map<String, ConnRate>>(emptyMap())
    var connFilter by mutableStateOf(ConnProtoFilter.ALL)
    private var prevBytesById: Map<String, Pair<Long, Long>> = emptyMap()
    private var prevSampleMs: Long = 0L

    // Logs state
    var logMessages by mutableStateOf<List<LogMessage>>(emptyList())
    var logPaused by mutableStateOf(false)
    var bgLogRecording by mutableStateOf(LogcatService.running || serviceStore.logcatRunning)

    private var telemetryJob: Job? = null
    private var liveLogJob: Job? = null

    fun start(initialTab: QuickHudTab) {
        activeTab = initialTab
        isRunning = Remote.broadcasts.clashRunning
        bgLogRecording = LogcatService.running || serviceStore.logcatRunning
        Remote.broadcasts.addObserver(this)
        startTelemetryLoop()
        startLiveLogLoop()
    }

    fun stop() {
        Remote.broadcasts.removeObserver(this)
        telemetryJob?.cancel()
        liveLogJob?.cancel()
        telemetryJob = null
        liveLogJob = null
    }

    fun selectTab(tab: QuickHudTab) {
        if (activeTab != tab) {
            inspectingProxy = null
            inlineQuickRuleSeed = null
        }
        activeTab = tab
        if (tab == QuickHudTab.PROXIES) refreshProxies()
    }

    override fun onServiceRecreated() {
        isRunning = false
    }

    override fun onStarted() {
        isRunning = true
        refreshProxies()
    }

    override fun onStopped(cause: String?) {
        isRunning = false
    }

    override fun onProfileChanged() {}
    override fun onProfileUpdateCompleted(uuid: UUID?) {}
    override fun onProfileUpdateFailed(uuid: UUID?, reason: String?) {}

    override fun onProfileLoaded() {
        isRunning = true
        refreshProxies()
    }

    private fun startTelemetryLoop() {
        telemetryJob?.cancel()
        telemetryJob = scope.launch {
            var tickCount = 0
            while (isActive) {
                if (powerManager?.isInteractive == false) {
                    delay(2500L)
                    continue
                }
                val liveSnap = withContext(Dispatchers.IO) {
                    StatusClient(context).queryRunningAndProfile()
                }
                val runningNow = liveSnap?.first ?: Remote.broadcasts.clashRunning
                Remote.broadcasts.clashRunning = runningNow
                isRunning = runningNow
                bgLogRecording = LogcatService.running || serviceStore.logcatRunning
                if (runningNow) {
                    val needFastConnections = !QuickHudOverlayHost.isMinimizedNow &&
                        (activeTab == QuickHudTab.CONNECTIONS || activeTab == QuickHudTab.SHORTCUTS)
                    val fetchConnectionsNow = needFastConnections || (tickCount % 4 == 0)
                    runCatching {
                        withClash {
                            val now = queryTrafficNow()
                            val up = formatCompactHudTraffic(now.trafficUpload())
                            val down = formatCompactHudTraffic(now.trafficDownload())
                            compactUp = up
                            compactDown = down
                            upSpeed = "$up/s"
                            downSpeed = "$down/s"
                            currentMode = queryTunnelState().mode

                            if (fetchConnectionsNow) {
                                val rawJson = queryConnectionsJson()
                                val parsed = withContext(Dispatchers.Default) {
                                    runCatching {
                                        connJson.decodeFromString(
                                            ListSerializer(ConnectionInfo.serializer()),
                                            rawJson
                                        )
                                    }.getOrNull()
                                }
                                if (parsed != null) {
                                    updateConnectionsWithRates(parsed)
                                }
                            }
                        }
                    }
                    if (groupNames.isEmpty() || activeGroup == null) {
                        refreshProxies()
                    }
                } else {
                    compactUp = "0B"
                    compactDown = "0B"
                    upSpeed = "0B/s"
                    downSpeed = "0B/s"
                    connections = emptyList()
                    connRates = emptyMap()
                    groupNames = emptyList()
                    activeGroup = null
                }
                tickCount++
                delay(1000L)
            }
        }
    }

    private fun updateConnectionsWithRates(latest: List<ConnectionInfo>) {
        val nowMs = System.currentTimeMillis()
        val dtSec = if (prevSampleMs > 0L) {
            ((nowMs - prevSampleMs) / 1000.0).coerceAtLeast(0.25)
        } else {
            0.0
        }
        if (dtSec > 0.0 && prevBytesById.isNotEmpty()) {
            val nextRates = HashMap<String, ConnRate>(latest.size)
            for (c in latest) {
                val prev = prevBytesById[c.id]
                if (prev != null) {
                    val dUp = ((c.upload - prev.first).coerceAtLeast(0L) / dtSec).toLong()
                    val dDown = ((c.download - prev.second).coerceAtLeast(0L) / dtSec).toLong()
                    nextRates[c.id] = ConnRate(dUp, dDown)
                }
            }
            connRates = nextRates
        }
        prevBytesById = latest.associate { it.id to (it.upload to it.download) }
        prevSampleMs = nowMs
        connections = latest
    }

    private fun startLiveLogLoop() {
        liveLogJob?.cancel()
        liveLogJob = scope.launch {
            while (isActive) {
                if (activeTab != QuickHudTab.LOGS || (!isRunning && !Remote.broadcasts.clashRunning)) {
                    delay(450L)
                    continue
                }

                if (LogcatService.running) {
                    var conn: ServiceConnection? = null
                    try {
                        val srv = bindExistingLogcatService { conn = it }
                        var full = true
                        while (isActive && activeTab == QuickHudTab.LOGS && LogcatService.running) {
                            if (!logPaused) {
                                srv?.snapshot(full)?.let { snap ->
                                    logMessages = snap.messages.takeLast(80)
                                    full = false
                                }
                            }
                            delay(500L)
                        }
                    } finally {
                        conn?.let { runCatching { context.unbindService(it) } }
                    }
                } else {
                    var remoteConn: ServiceConnection? = null
                    var remoteBinder: IBinder? = null
                    try {
                        remoteBinder = bindRemoteServiceBinder { remoteConn = it }
                        if (remoteBinder != null && remoteBinder.isBinderAlive) {
                            val manager = remoteBinder.unwrap(IRemoteService::class).clash()
                            val ch = Channel<LogMessage>(64)
                            val observer = object : ILogObserver {
                                override fun newItem(log: LogMessage) {
                                    ch.trySend(log)
                                }
                            }
                            manager.setLogObserver(observer)
                            try {
                                while (isActive &&
                                    activeTab == QuickHudTab.LOGS &&
                                    !LogcatService.running &&
                                    (isRunning || Remote.broadcasts.clashRunning)
                                ) {
                                    var drained = ch.tryReceive().getOrNull()
                                    if (drained == null) {
                                        delay(300L)
                                        continue
                                    }
                                    val batch = mutableListOf<LogMessage>()
                                    while (drained != null) {
                                        batch.add(drained)
                                        drained = ch.tryReceive().getOrNull()
                                    }
                                    if (!logPaused && batch.isNotEmpty()) {
                                        logMessages = (logMessages + batch).takeLast(80)
                                    }
                                }
                            } finally {
                                withContext(NonCancellable) {
                                    if (!LogcatService.running && remoteBinder.isBinderAlive) {
                                        runCatching { manager.setLogObserver(null) }
                                    }
                                }
                            }
                        } else {
                            delay(600L)
                        }
                    } catch (_: Exception) {
                        delay(600L)
                    } finally {
                        remoteConn?.let { runCatching { context.unbindService(it) } }
                    }
                }
            }
        }
    }

    private suspend fun bindExistingLogcatService(
        assignConn: (ServiceConnection) -> Unit
    ): LogcatService? = suspendCancellableCoroutine { cont ->
        var resumed = false
        val sc = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (!resumed && cont.isActive) {
                    resumed = true
                    val srv = runCatching { service?.queryLocalInterface("") as? LogcatService }.getOrNull()
                    cont.resume(srv)
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {}
        }
        assignConn(sc)
        cont.invokeOnCancellation {
            runCatching { context.unbindService(sc) }
        }
        val bound = runCatching { context.bindService(LogcatService::class.intent, sc, 0) }.getOrDefault(false)
        if (!bound && !resumed && cont.isActive) {
            resumed = true
            cont.resume(null)
        }
    }

    private suspend fun bindRemoteServiceBinder(
        assignConn: (ServiceConnection) -> Unit
    ): IBinder? = suspendCancellableCoroutine { cont ->
        var resumed = false
        val sc = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (!resumed && cont.isActive) {
                    resumed = true
                    cont.resume(service)
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {}
        }
        assignConn(sc)
        cont.invokeOnCancellation {
            runCatching { context.unbindService(sc) }
        }
        val bound = runCatching {
            context.bindService(RemoteService::class.intent, sc, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound && !resumed && cont.isActive) {
            resumed = true
            cont.resume(null)
        }
    }

    fun refreshProxies() {
        if (!isRunning && !Remote.broadcasts.clashRunning) return
        scope.launch {
            runCatching {
                withClash {
                    val mode = queryTunnelState().mode
                    currentMode = mode
                    val names = if (mode == TunnelState.Mode.Global) {
                        listOf("GLOBAL") + queryProxyGroupNames(true)
                    } else {
                        queryProxyGroupNames(true)
                    }
                    groupNames = names
                    val idx = selectedGroupIndex.coerceIn(0, (names.size - 1).coerceAtLeast(0))
                    selectedGroupIndex = idx
                    val grp = names.getOrNull(idx)?.let { queryProxyGroup(it, uiStore.proxySort) }
                    activeGroup = grp
                    val firstGrp = names.firstOrNull()?.let { first ->
                        if (first == names.getOrNull(idx)) grp else queryProxyGroup(first, uiStore.proxySort)
                    }
                    activeNodeDisplay = firstGrp?.now.orEmpty()
                }
            }
        }
    }

    fun selectGroup(idx: Int) {
        selectedGroupIndex = idx
        val gName = groupNames.getOrNull(idx) ?: return
        scope.launch {
            runCatching {
                activeGroup = withClash { queryProxyGroup(gName, uiStore.proxySort) }
            }
        }
    }

    fun selectNode(nodeName: String) {
        val gName = groupNames.getOrNull(selectedGroupIndex) ?: return
        scope.launch {
            runCatching {
                val ok = withClash { patchSelector(gName, nodeName) }
                if (ok) {
                    val grp = withClash { queryProxyGroup(gName, uiStore.proxySort) }
                    activeGroup = grp
                    if (selectedGroupIndex == 0) {
                        activeNodeDisplay = grp.now
                    }
                    context.sendBroadcastSelf(Intent(Intents.ACTION_HUD_REFRESH))
                }
            }
        }
    }

    fun runGroupSpeedTest() {
        val gName = groupNames.getOrNull(selectedGroupIndex) ?: return
        if (testingLatency) return
        scope.launch {
            testingLatency = true
            try {
                runCatching {
                    withClash { healthCheck(gName) }
                    activeGroup = withClash { queryProxyGroup(gName, uiStore.proxySort) }
                }
                context.sendBroadcastSelf(Intent(Intents.ACTION_HUD_REFRESH))
            } finally {
                testingLatency = false
            }
        }
    }

    fun toggleCore() {
        scope.launch {
            val liveSnap = withContext(Dispatchers.IO) {
                StatusClient(context).queryRunningAndProfile()
            }
            val currentlyRunning = liveSnap?.first ?: isRunning
            if (currentlyRunning) {
                context.stopClashService()
                Remote.broadcasts.clashRunning = false
                isRunning = false
                TileService.requestUpdate(context)
            } else {
                when (context.startClashServiceChecked()) {
                    StartClashResult.Started -> {
                        Remote.broadcasts.clashRunning = true
                        isRunning = true
                        TileService.requestUpdate(context)
                        delay(500L)
                        refreshProxies()
                    }
                    else -> {
                        onLaunchActivity(MainActivity::class.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        onDismiss()
                    }
                }
            }
        }
    }

    fun switchTunnelMode(target: TunnelState.Mode) {
        currentMode = target
        scope.launch {
            runCatching {
                withClash {
                    val session = queryOverride(Clash.OverrideSlot.Session)
                    session.mode = target
                    patchOverride(Clash.OverrideSlot.Session, session)
                }
                context.sendBroadcastSelf(Intent(Intents.ACTION_HUD_REFRESH))
                refreshProxies()
            }
        }
    }

    fun cutSingleConnection(id: String) {
        scope.launch {
            runCatching {
                withClash { closeConnection(id) }
                connections = connections.filterNot { it.id == id }
                context.sendBroadcastSelf(Intent(Intents.ACTION_HUD_REFRESH))
            }
        }
    }

    fun cutAllConnections() {
        val count = connections.size
        scope.launch {
            runCatching {
                withClash { closeAllConnections() }
                connections = emptyList()
                connRates = emptyMap()
                context.sendBroadcastSelf(Intent(Intents.ACTION_HUD_REFRESH))
                Toast.makeText(
                    context,
                    context.getString(DesignR.string.opt_qhud_severed_toast, count),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun toggleBackgroundLogRecording() {
        if (!isRunning) return
        if (bgLogRecording) {
            runCatching { context.stopService(LogcatService::class.intent) }
            serviceStore.logcatRunning = false
            bgLogRecording = false
            context.sendBroadcastSelf(
                Intent(Intents.ACTION_LOGCAT_STATE_CHANGED).putExtra(Intents.EXTRA_LOGCAT_RUNNING, false)
            )
            Toast.makeText(context, DesignR.string.opt_qhud_log_stopped_toast, Toast.LENGTH_SHORT).show()
        } else {
            val ok = runCatching {
                context.startForegroundServiceCompat(LogcatService::class.intent)
                true
            }.getOrDefault(false)
            if (ok) {
                serviceStore.logcatRunning = true
                bgLogRecording = true
                context.sendBroadcastSelf(
                    Intent(Intents.ACTION_LOGCAT_STATE_CHANGED).putExtra(Intents.EXTRA_LOGCAT_RUNNING, true)
                )
                Toast.makeText(context, DesignR.string.opt_qhud_log_started_toast, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun copyRecentLogs() {
        if (logMessages.isEmpty()) return
        val recent = logMessages.takeLast(50)
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val text = recent.joinToString("\n") { m ->
            "${fmt.format(m.time)} [${m.level.name}] ${m.message}"
        }
        context.getSystemService<ClipboardManager>()?.setPrimaryClip(ClipData.newPlainText("clash_logs", text))
        Toast.makeText(
            context,
            context.getString(DesignR.string.opt_qhud_log_copied_toast, recent.size),
            Toast.LENGTH_SHORT
        ).show()
    }

    fun clearLogsBuffer() {
        logMessages = emptyList()
        if (LogcatService.running) {
            scope.launch {
                var sc: ServiceConnection? = null
                try {
                    bindExistingLogcatService { sc = it }?.clearCache()
                } finally {
                    sc?.let { runCatching { context.unbindService(it) } }
                }
            }
        }
    }

    fun openFullLogs() {
        val target = if (bgLogRecording) LogcatActivity::class.intent else LogsActivity::class.intent
        onLaunchActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        onDismiss()
    }

    fun openDiagnostics() {
        onLaunchActivity(NetworkDiagnosticsActivity::class.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        onDismiss()
    }

    fun openAiDiagnostics(
        customLogs: List<LogMessage>? = null,
        fromLogs: Boolean = false,
        focusTarget: String = "",
    ) {
        val logsToPass = customLogs?.takeIf { it.isNotEmpty() } ?: logMessages
        if (logsToPass.isNotEmpty()) {
            AiLogContextHolder.putLogs(logsToPass, "quick_hud")
        }
        val intent = AiDiagnosticsActivity::class.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply {
            if (fromLogs) {
                putExtra(AiLogContextHolder.EXTRA_FROM_LOGCAT, true)
            }
            if (focusTarget.isNotBlank()) {
                putExtra(AiLogContextHolder.EXTRA_TARGET_QUERY, focusTarget)
            }
        }
        onLaunchActivity(intent)
        onDismiss()
    }

    fun openDashboard() {
        onLaunchActivity(MainActivity::class.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        onDismiss()
    }

    fun openSmartScenesSettings() {
        onLaunchActivity(OnDemandSettingsActivity::class.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        onDismiss()
    }

    fun openRulesWithSeed(seed: QuickRuleSeed) {
        val intent = Intent(context, RulesActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(QuickRuleSeed.EXTRA_OPEN_ADD_RULE, true)
            putExtra(QuickRuleSeed.EXTRA_HOST, seed.host)
            putExtra(QuickRuleSeed.EXTRA_IP, seed.ip)
            putExtra(QuickRuleSeed.EXTRA_PROCESS, seed.process)
            putExtra(QuickRuleSeed.EXTRA_CURRENT_RULE, seed.currentRule)
            putExtra(QuickRuleSeed.EXTRA_CURRENT_OUTBOUND, seed.currentOutbound)
        }
        onLaunchActivity(intent)
        onDismiss()
    }

    fun doesConnMatchApp(conn: ConnectionInfo, pkg: String): Boolean {
        if (pkg.isBlank()) return false
        return conn.packageKey.equals(pkg, ignoreCase = true) ||
            conn.process.contains(pkg, ignoreCase = true) ||
            conn.processPath.contains(pkg, ignoreCase = true)
    }

    fun openQuickRuleForApp(pkg: String) {
        val topConn = connections
            .filter { doesConnMatchApp(it, pkg) }
            .maxByOrNull { (connRates[it.id]?.totalBytesPerSec ?: 0L) * 1000L + it.download + it.upload }
        val seed = if (topConn != null) {
            QuickRuleSeed.fromConnection(topConn).copy(process = pkg)
        } else {
            QuickRuleSeed(process = pkg)
        }
        inlineQuickRuleSeed = seed
    }

    fun isAppInAutoStart(pkg: String): Boolean {
        if (pkg.isBlank()) return false
        return pkg in serviceStore.appAutoStartPackages
    }

    fun toggleAppAutoStart(pkg: String) {
        if (pkg.isBlank()) return
        val wasEmpty = serviceStore.appAutoStartPackages.isEmpty()
        val cur = serviceStore.appAutoStartPackages.toMutableSet()
        if (pkg in cur) {
            cur.remove(pkg)
            if (cur.isEmpty()) {
                serviceStore.appAutoStartEnabled = false
            }
        } else {
            cur.add(pkg)
            if (!serviceStore.appAutoStartEnabled) {
                // Quick HUD "自启" pill should default to wake-on-enter ("start_only") rather than
                // unexpectedly shutting down manually-started Clash 15s after leaving the app.
                if (wasEmpty && serviceStore.appAutoStartStrategy == "whitelist") {
                    serviceStore.appAutoStartStrategy = "start_only"
                }
                serviceStore.appAutoStartEnabled = true
            }
        }
        serviceStore.appAutoStartPackages = cur
        fgSceneStateVersion++
        OnDemandMonitor.evaluateCurrent(context)
    }

    fun getAppSceneMode(pkg: String): String? {
        if (pkg.isBlank()) return null
        return serviceStore.appModeRules[pkg]
    }

    fun setAppSceneMode(pkg: String, mode: String?) {
        if (pkg.isBlank()) return
        val rules = serviceStore.appModeRules.toMutableMap()
        if (mode.isNullOrBlank()) {
            rules.remove(pkg)
        } else {
            rules[pkg] = mode
            if (!serviceStore.appModeSwitchEnabled) {
                serviceStore.appModeSwitchEnabled = true
            }
            val parsed = when (mode) {
                "Global" -> TunnelState.Mode.Global
                "Direct" -> TunnelState.Mode.Direct
                else -> TunnelState.Mode.Rule
            }
            if (isRunning) {
                switchTunnelMode(parsed)
            }
        }
        serviceStore.appModeRules = rules
        fgSceneStateVersion++
        OnDemandMonitor.evaluateCurrent(context)
    }
}

/**
 * Entry point & fallback modal for the Quick HUD Control Pod.
 * When "Display over other apps" permission is granted, immediately launches the true non-blocking
 * [QuickHudOverlayService] so the user can interact with apps underneath while observing live logs
 * and connections. Otherwise falls back to a translucent modal with a 1-tap button to grant permission.
 */
class QuickHudActivity : BaseComposeActivity() {

    private var controller: QuickHudController? = null
    private var awaitingOverlayPermission = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val tabRaw = intent?.getStringExtra(Intents.EXTRA_QUICK_HUD_TAB)
        val forceDialog = intent?.getBooleanExtra(Intents.EXTRA_QUICK_HUD_FORCE_DIALOG, false) == true

        if (!forceDialog && startQuickHudOverlay(this, tabRaw)) {
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            return
        }

        val ctrl = QuickHudController(
            context = this,
            scope = this,
            onLaunchActivity = { startActivity(it) },
            onDismiss = { finish() }
        )
        controller = ctrl
        ctrl.start(parseQuickHudTab(tabRaw))

        setContent {
            CmfaTheme {
                QuickHudModalFallbackScreen(
                    controller = ctrl,
                    onRequestFloatingMode = ::requestOverlayPermission,
                    onDismiss = { finish() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val tabRaw = intent.getStringExtra(Intents.EXTRA_QUICK_HUD_TAB)
        val forceDialog = intent.getBooleanExtra(Intents.EXTRA_QUICK_HUD_FORCE_DIALOG, false)
        if (!forceDialog && startQuickHudOverlay(this, tabRaw)) {
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            return
        }
        controller?.selectTab(parseQuickHudTab(tabRaw))
    }

    override fun onResume() {
        super.onResume()
        if (awaitingOverlayPermission) {
            awaitingOverlayPermission = false
            if (canDrawQuickHudOverlay(this)) {
                val tabKey = controller?.activeTab?.toExtraKey()
                if (startQuickHudOverlay(this, tabKey)) {
                    finish()
                    @Suppress("DEPRECATION")
                    overridePendingTransition(0, 0)
                }
            }
        }
    }

    override fun onDestroy() {
        controller?.stop()
        controller = null
        super.onDestroy()
    }

    private fun requestOverlayPermission() {
        if (canDrawQuickHudOverlay(this)) {
            if (startQuickHudOverlay(this, controller?.activeTab?.toExtraKey())) {
                finish()
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            val launched = runCatching {
                awaitingOverlayPermission = true
                Toast.makeText(this, DesignR.string.opt_qhud_float_perm_hint, Toast.LENGTH_LONG).show()
                startActivity(permIntent)
                true
            }.getOrDefault(false)
            if (!launched) {
                awaitingOverlayPermission = false
                if (TvCompat.isTelevision(this)) {
                    startActivity(OnDemandSettingsActivity::class.intent)
                    finish()
                } else {
                    Toast.makeText(this, DesignR.string.opt_qhud_float_unsupported, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

@Composable
private fun QuickHudModalFallbackScreen(
    controller: QuickHudController,
    onRequestFloatingMode: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cfg = LocalConfiguration.current
    val maxPodWidth = if (cfg.screenWidthDp >= 600) 560.dp else 440.dp
    val maxPodHeight = (cfg.screenHeightDp * 0.80f).dp.coerceIn(380.dp, 640.dp)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.52f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            )
            .systemBarsPadding()
            .padding(horizontal = 14.dp, vertical = 18.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = maxPodWidth)
                .heightIn(max = maxPodHeight)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
        ) {
            QuickHudPodCard(
                controller = controller,
                isFloatingOverlay = false,
                overlayAlpha = 1f,
                contentHeightDp = 290.dp,
                onRequestFloatingMode = onRequestFloatingMode,
                onDismiss = onDismiss,
            )
        }
    }
}

@Composable
internal fun QuickHudPodCard(
    controller: QuickHudController,
    isFloatingOverlay: Boolean,
    isTvOverlay: Boolean = false,
    initialFocusTrigger: Int = 0,
    overlayAlpha: Float,
    contentHeightDp: Dp,
    onRequestFloatingMode: (() -> Unit)? = null,
    onCycleOpacity: (() -> Unit)? = null,
    onCycleCornerDock: (() -> Unit)? = null,
    onMinimize: (() -> Unit)? = null,
    onDragStart: (() -> Unit)? = null,
    onDragMove: (() -> Unit)? = null,
    onResizeStart: (() -> Unit)? = null,
    onResizeMove: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent
    val initialTabFocus = remember { FocusRequester() }
    val fgPkg = ForegroundAppTracker.lastTargetAppPackage
    val fgLabel = ForegroundAppTracker.rememberAppLabel(fgPkg)

    LaunchedEffect(isTvOverlay, initialFocusTrigger) {
        if (isTvOverlay) {
            delay(85L)
            runCatching { initialTabFocus.requestFocus() }
        }
    }
    val cardPadding = if (isFloatingOverlay) {
        PaddingValues(horizontal = 12.dp, vertical = 10.dp)
    } else {
        PaddingValues(horizontal = 18.dp, vertical = 16.dp)
    }

    HudDialogCard(
        cornerRadius = if (isFloatingOverlay) 20.dp else 24.dp,
        accentColor = accent,
        contentPadding = cardPadding,
        modifier = Modifier.graphicsLayer { alpha = overlayAlpha }
    ) {
        // Optional subtle drag handle pill for Floating Overlay mode (on touch devices)
        if (isFloatingOverlay && !isTvOverlay) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { onDragStart?.invoke() },
                            onDrag = { change, _ ->
                                change.consume()
                                onDragMove?.invoke()
                            }
                        )
                    }
                    .padding(bottom = 6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(38.dp)
                        .height(3.5.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f))
                )
            }
        }

        // 1. Top Cockpit Header (also draggable in overlay mode)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (isFloatingOverlay && !isTvOverlay) {
                        Modifier.pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { onDragStart?.invoke() },
                                onDrag = { change, _ ->
                                    change.consume()
                                    onDragMove?.invoke()
                                }
                            )
                        }
                    } else Modifier
                )
        ) {
            val headerIconSize = if (isFloatingOverlay && !isTvOverlay) 24.dp else 26.dp
            val headerSpacing = if (isFloatingOverlay && !isTvOverlay) 3.5.dp else 4.dp
            val hasModalFloatPill = !isFloatingOverlay && onRequestFloatingMode != null
            val showFullAiLabel = if (hasModalFloatPill) {
                maxWidth >= 370.dp
            } else {
                maxWidth >= 334.dp || !isFloatingOverlay
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(headerSpacing),
                modifier = Modifier.fillMaxWidth()
            ) {
                LivePulseDot(
                    color = if (controller.isRunning) ext.success else MaterialTheme.colorScheme.outline,
                    dotSize = 6.dp,
                    active = controller.isRunning,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            fgLabel.isNotBlank() && isFloatingOverlay -> "HUD · $fgLabel"
                            fgLabel.isNotBlank() -> "${stringResource(DesignR.string.opt_qhud_title)} · $fgLabel"
                            else -> stringResource(DesignR.string.opt_qhud_title)
                        },
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontSize = if (isFloatingOverlay) 12.5.sp else 14.sp
                        ),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "↑${controller.upSpeed} ↓${controller.downSpeed}",
                        style = HudMonoTextStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                        color = accent,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // In modal fallback mode, offer 1-tap "Float" pill to grant overlay permission
                if (!isFloatingOverlay && onRequestFloatingMode != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(accent.copy(alpha = if (ext.isDark) 0.16f else 0.12f))
                            .border(0.9.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(9.dp))
                            .tvFocusHighlight(9)
                            .bouncyClickable(pressedScale = 0.94f, onClick = onRequestFloatingMode)
                            .padding(horizontal = 7.dp, vertical = 4.5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PictureInPictureAlt,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = stringResource(DesignR.string.opt_qhud_float_enable),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            fontWeight = FontWeight.Bold,
                            color = accent,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }

                // 1-tap AI Smart Diagnostics entry (always visible across all HUD tabs)
                val aiColor = ext.accentViolet
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.5.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(aiColor.copy(alpha = if (ext.isDark) 0.18f else 0.12f))
                        .border(0.9.dp, aiColor.copy(alpha = 0.50f), RoundedCornerShape(8.dp))
                        .tvFocusHighlight(8)
                        .bouncyClickable(pressedScale = 0.94f) {
                            controller.openAiDiagnostics(
                                fromLogs = controller.activeTab == QuickHudTab.LOGS,
                                focusTarget = fgPkg,
                            )
                        }
                        .padding(
                            horizontal = if (isFloatingOverlay) 6.dp else 8.dp,
                            vertical = 4.5.dp
                        )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = stringResource(DesignR.string.opt_ai_diag_short),
                        tint = aiColor,
                        modifier = Modifier.size(12.5.dp)
                    )
                    Text(
                        text = if (showFullAiLabel) {
                            stringResource(DesignR.string.opt_ai_diag_short)
                        } else {
                            "AI"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        fontWeight = FontWeight.Bold,
                        color = aiColor,
                        maxLines = 1,
                        softWrap = false,
                    )
                }

                // Power Toggle Capsule
                val powerColor = if (controller.isRunning) ext.danger else accent
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.5.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(powerColor.copy(alpha = if (ext.isDark) 0.16f else 0.12f))
                        .border(0.9.dp, powerColor.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                        .tvFocusHighlight(8)
                        .bouncyClickable(pressedScale = 0.94f, onClick = controller::toggleCore)
                        .padding(horizontal = if (isFloatingOverlay) 6.dp else 9.dp, vertical = 4.5.dp)
                ) {
                    Icon(
                        imageVector = if (controller.isRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = powerColor,
                        modifier = Modifier.size(12.5.dp)
                    )
                    Text(
                        text = stringResource(
                            if (controller.isRunning) DesignR.string.opt_btn_stop else DesignR.string.opt_btn_start
                        ),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        fontWeight = FontWeight.Bold,
                        color = powerColor,
                        maxLines = 1,
                        softWrap = false,
                    )
                }

                // Floating overlay controls: Corner Dock cycle + Opacity cycle + Minimize to floating pill
                if (isFloatingOverlay) {
                    if (onCycleCornerDock != null) {
                        QuickHudHeaderIconButton(
                            icon = Icons.Rounded.OpenWith,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            highlighted = false,
                            accent = accent,
                            buttonSize = headerIconSize,
                            onClick = onCycleCornerDock
                        )
                    }
                    if (onCycleOpacity != null) {
                        val translucent = overlayAlpha < 0.88f
                        QuickHudHeaderIconButton(
                            icon = Icons.Rounded.Opacity,
                            tint = if (translucent) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                            highlighted = translucent,
                            accent = accent,
                            buttonSize = headerIconSize,
                            onClick = onCycleOpacity
                        )
                    }
                    if (onMinimize != null) {
                        QuickHudHeaderIconButton(
                            icon = Icons.Rounded.Remove,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            highlighted = false,
                            accent = accent,
                            buttonSize = headerIconSize,
                            onClick = onMinimize
                        )
                    }
                } else {
                    QuickHudHeaderIconButton(
                        icon = Icons.AutoMirrored.Rounded.OpenInNew,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        highlighted = false,
                        accent = accent,
                        buttonSize = headerIconSize,
                        onClick = controller::openDashboard
                    )
                }

                // Dismiss Close
                QuickHudHeaderIconButton(
                    icon = Icons.Rounded.Close,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    highlighted = false,
                    accent = accent,
                    buttonSize = headerIconSize,
                    onClick = onDismiss
                )
            }
        }

        Spacer(Modifier.height(if (isFloatingOverlay) 7.dp else 10.dp))

        // 2. Pinned iOS Segmented Mode Switcher (Rule / Global / Direct)
        QuickHudModeBar(
            mode = controller.currentMode,
            enabled = controller.isRunning,
            compact = isFloatingOverlay,
            accent = accent,
            onSelectMode = controller::switchTunnelMode,
        )

        Spacer(Modifier.height(if (isFloatingOverlay) 7.dp else 10.dp))

        // 3. 4-Tab Pill Bar (Nodes | Conns | Logs | Shortcuts)
        QuickHudTabBar(
            activeTab = controller.activeTab,
            connCount = controller.connections.size,
            recOn = controller.bgLogRecording,
            compact = isFloatingOverlay,
            accent = accent,
            initialFocus = initialTabFocus,
            onSelectTab = controller::selectTab,
        )

        Spacer(Modifier.height(if (isFloatingOverlay) 7.dp else 10.dp))

        // 4. Tab Content Area (with Inline QuickRule creator override)
        val inlineRuleSeed = controller.inlineQuickRuleSeed
        if (inlineRuleSeed != null) {
            QuickRuleInlinePane(
                seed = inlineRuleSeed,
                contentHeightDp = contentHeightDp,
                onBack = { controller.inlineQuickRuleSeed = null },
                onOpenInRules = { seedToOpen ->
                    controller.inlineQuickRuleSeed = null
                    controller.openRulesWithSeed(seedToOpen)
                },
                onRuleAdded = {
                    controller.inlineQuickRuleSeed = null
                }
            )
        } else if (!controller.isRunning && controller.activeTab != QuickHudTab.SHORTCUTS) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isFloatingOverlay) 120.dp else 180.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(ext.recessedSurface.copy(alpha = 0.7f))
                    .border(0.8.dp, ext.cardBorder, RoundedCornerShape(14.dp))
                    .padding(16.dp)
            ) {
                Text(
                    text = stringResource(DesignR.string.opt_qhud_core_stopped_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            when (controller.activeTab) {
                QuickHudTab.PROXIES -> {
                    val inspectTarget = controller.inspectingProxy
                    if (inspectTarget != null) {
                        val selectable = controller.activeGroup?.type == "Selector"
                        NodeInspectorInlinePane(
                            proxy = inspectTarget,
                            contentHeightDp = contentHeightDp,
                            canSelect = selectable,
                            isAlreadySelected = controller.activeGroup?.now == inspectTarget.name,
                            onSelectNode = { controller.selectNode(inspectTarget.name) },
                            onBack = { controller.inspectingProxy = null },
                        )
                    } else {
                        QuickHudProxiesPane(
                            groupNames = controller.groupNames,
                            selectedGroupIndex = controller.selectedGroupIndex,
                            activeGroup = controller.activeGroup,
                            testing = controller.testingLatency,
                            contentHeightDp = contentHeightDp,
                            accent = accent,
                            onSelectGroup = controller::selectGroup,
                            onSelectNode = controller::selectNode,
                            onInspectNode = { controller.inspectingProxy = it },
                            onRunSpeedTest = controller::runGroupSpeedTest,
                        )
                    }
                }
                QuickHudTab.CONNECTIONS -> QuickHudConnectionsPane(
                    connections = controller.connections,
                    connRates = controller.connRates,
                    filter = controller.connFilter,
                    fgPkg = fgPkg,
                    fgLabel = fgLabel,
                    onlyFgApp = controller.onlyForegroundAppConns,
                    contentHeightDp = contentHeightDp,
                    accent = accent,
                    onToggleOnlyFgApp = { controller.onlyForegroundAppConns = !controller.onlyForegroundAppConns },
                    onChangeFilter = { controller.connFilter = it },
                    onQuickRuleFromConn = { conn ->
                        controller.inlineQuickRuleSeed = QuickRuleSeed.fromConnection(conn)
                    },
                    onCutSingle = controller::cutSingleConnection,
                    onCutAll = controller::cutAllConnections,
                )
                QuickHudTab.LOGS -> QuickHudLogsPane(
                    messages = controller.logMessages,
                    connections = controller.connections,
                    fgPkg = fgPkg,
                    fgLabel = fgLabel,
                    onlyFgApp = controller.onlyForegroundAppLogs,
                    paused = controller.logPaused,
                    recOn = controller.bgLogRecording,
                    contentHeightDp = contentHeightDp,
                    accent = accent,
                    onToggleOnlyFgApp = { controller.onlyForegroundAppLogs = !controller.onlyForegroundAppLogs },
                    onQuickRuleFromLog = { seed ->
                        val enriched = if (seed.process.isBlank() && fgPkg.isNotBlank() && controller.onlyForegroundAppLogs) {
                            seed.copy(process = fgPkg)
                        } else seed
                        controller.inlineQuickRuleSeed = enriched
                    },
                    onToggleRec = controller::toggleBackgroundLogRecording,
                    onTogglePause = { controller.logPaused = !controller.logPaused },
                    onCopy = controller::copyRecentLogs,
                    onClear = controller::clearLogsBuffer,
                    onFullscreen = controller::openFullLogs,
                    onAiDiagnose = { targetMsgs ->
                        controller.openAiDiagnostics(
                            customLogs = targetMsgs,
                            fromLogs = true,
                            focusTarget = if (controller.onlyForegroundAppLogs) fgPkg else "",
                        )
                    },
                )
                QuickHudTab.SHORTCUTS -> QuickHudShortcutsPane(
                    controller = controller,
                    fgPkg = fgPkg,
                    fgLabel = fgLabel,
                    contentHeightDp = contentHeightDp,
                    running = controller.isRunning,
                    connCount = controller.connections.size,
                    recOn = controller.bgLogRecording,
                    testing = controller.testingLatency,
                    accent = accent,
                    onFlushConns = controller::cutAllConnections,
                    onSpeedTest = controller::runGroupSpeedTest,
                    onToggleLogRec = controller::toggleBackgroundLogRecording,
                    onOpenDiagnostics = controller::openDiagnostics,
                    onOpenDashboard = controller::openDashboard,
                )
            }
        }

        // Bottom vertical resize handle in Floating Overlay mode (adjust height without blocking apps)
        if (isFloatingOverlay && !isTvOverlay && controller.activeTab != QuickHudTab.SHORTCUTS) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { onResizeStart?.invoke() },
                            onDrag = { change, _ ->
                                change.consume()
                                onResizeMove?.invoke()
                            }
                        )
                    }
                    .padding(top = 7.dp, bottom = 1.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(46.dp)
                        .height(3.5.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.42f))
                )
            }
        }
    }
}

internal fun computeMiniCapsuleWidthDp(
    showActiveNode: Boolean,
    fontScale: Float = 1f,
): Float {
    val clampedScale = fontScale.coerceIn(0.90f, 1.35f)
    val baseDp = if (showActiveNode) 248f else 160f
    return baseDp * clampedScale
}

/**
 * Ultra-compact draggable floating telemetry capsule when the overlay HUD is minimized.
 * Uses a fixed outer width and fixed-proportion tabular slots so speed/connection updates
 * never cause the capsule to jitter or resize in peripheral vision. Tapping anywhere expands it.
 */
@Composable
internal fun QuickHudMiniCapsule(
    controller: QuickHudController,
    overlayAlpha: Float,
    showActiveNode: Boolean = false,
    onExpand: () -> Unit,
    onDragStart: () -> Unit,
    onDragMove: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val density = LocalDensity.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent
    val bg = if (ext.isDark) Color(0xFF0E1525) else Color(0xFFF3F6FB)
    val shape = RoundedCornerShape(999.dp)
    val fixedWidthDp = computeMiniCapsuleWidthDp(
        showActiveNode = showActiveNode,
        fontScale = density.fontScale,
    ).dp
    val connCount = controller.connections.size
    val connLabel = when {
        connCount > 999 -> "·999+"
        else -> "· $connCount"
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .widthIn(max = fixedWidthDp)
            .fillMaxWidth()
            .graphicsLayer { alpha = overlayAlpha.coerceAtLeast(0.60f) }
            .clip(shape)
            .background(bg)
            .border(1.1.dp, accent.copy(alpha = 0.65f), shape)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onExpand() })
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { onDragStart() },
                    onDrag = { change, _ ->
                        change.consume()
                        onDragMove()
                    }
                )
            }
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        LivePulseDot(
            color = if (controller.isRunning) ext.success else MaterialTheme.colorScheme.outline,
            dotSize = 6.dp,
            active = false,
        )
        if (showActiveNode) {
            val nodeText = if (controller.isRunning) {
                controller.activeNodeDisplay.ifBlank { "--" }
            } else {
                "--"
            }
            Text(
                text = nodeText,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                fontWeight = FontWeight.Bold,
                color = if (controller.isRunning) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1.85f),
            )
        }
        Text(
            text = "↑${controller.compactUp}",
            style = HudMonoTextStyle.copy(fontSize = 10.5.sp, fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            textAlign = TextAlign.Start,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "↓${controller.compactDown}",
            style = HudMonoTextStyle.copy(fontSize = 10.5.sp, fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            textAlign = TextAlign.Start,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = connLabel,
            style = HudMonoTextStyle.copy(fontSize = 10.5.sp, fontWeight = FontWeight.Bold),
            color = if (connCount > 0) accent else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            textAlign = TextAlign.Start,
            modifier = Modifier.weight(0.78f),
        )
    }
}

@Composable
private fun QuickHudHeaderIconButton(
    icon: ImageVector,
    tint: Color,
    highlighted: Boolean,
    accent: Color,
    buttonSize: Dp = 26.dp,
    onClick: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val shape = RoundedCornerShape(8.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(buttonSize)
            .clip(shape)
            .background(
                if (highlighted) accent.copy(alpha = if (ext.isDark) 0.18f else 0.13f)
                else ext.recessedSurface
            )
            .border(
                0.8.dp,
                if (highlighted) accent.copy(alpha = 0.6f) else ext.cardBorder,
                shape
            )
            .tvFocusHighlight(8)
            .bouncyClickable(pressedScale = 0.92f, onClick = onClick)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(if (buttonSize < 26.dp) 13.5.dp else 14.dp)
        )
    }
}

@Composable
private fun QuickHudModeBar(
    mode: TunnelState.Mode,
    enabled: Boolean,
    compact: Boolean,
    accent: Color,
    onSelectMode: (TunnelState.Mode) -> Unit,
) {
    val ext = LocalCmfaColors.current
    val modes = listOf(
        TunnelState.Mode.Rule to stringResource(DesignR.string.opt_mode_rule),
        TunnelState.Mode.Global to stringResource(DesignR.string.opt_mode_global),
        TunnelState.Mode.Direct to stringResource(DesignR.string.opt_mode_direct),
    )

    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .background(ext.recessedSurface)
            .border(0.8.dp, ext.cardBorder, RoundedCornerShape(11.dp))
            .padding(2.5.dp)
    ) {
        modes.forEach { (m, label) ->
            val selected = mode == m || (m == TunnelState.Mode.Rule && mode != TunnelState.Mode.Global && mode != TunnelState.Mode.Direct)
            val bg by animateColorAsState(
                targetValue = if (selected) accent else Color.Transparent,
                label = "qhudModeBg"
            )
            val fg = if (selected) {
                if (accent.luminance() > 0.45f) Color(0xFF031720) else Color.White
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.5.dp))
                    .background(bg)
                    .tvFocusHighlight(8)
                    .bouncyClickable(enabled = enabled, pressedScale = 0.95f) {
                        onSelectMode(m)
                    }
                    .padding(vertical = if (compact) 5.dp else 7.dp)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = if (compact) 11.5.sp else 12.sp
                    ),
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = fg,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun QuickHudTabBar(
    activeTab: QuickHudTab,
    connCount: Int,
    recOn: Boolean,
    compact: Boolean,
    accent: Color,
    initialFocus: FocusRequester? = null,
    onSelectTab: (QuickHudTab) -> Unit,
) {
    val ext = LocalCmfaColors.current
    val items = listOf(
        Triple(QuickHudTab.PROXIES, Icons.Rounded.Bolt, stringResource(DesignR.string.opt_qhud_tab_proxies)),
        Triple(
            QuickHudTab.CONNECTIONS,
            Icons.Rounded.SwapVert,
            if (connCount > 0) "${stringResource(DesignR.string.opt_qhud_tab_conns)} $connCount"
            else stringResource(DesignR.string.opt_qhud_tab_conns)
        ),
        Triple(
            QuickHudTab.LOGS,
            Icons.Rounded.Terminal,
            if (recOn) "${stringResource(DesignR.string.opt_qhud_tab_logs)} ●"
            else stringResource(DesignR.string.opt_qhud_tab_logs)
        ),
        Triple(QuickHudTab.SHORTCUTS, Icons.Rounded.GridView, stringResource(DesignR.string.opt_qhud_tab_shortcuts)),
    )

    Row(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        items.forEach { (tab, icon, label) ->
            val selected = activeTab == tab
            val shape = RoundedCornerShape(9.dp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally),
                modifier = Modifier
                    .weight(1f)
                    .then(
                        if (selected && initialFocus != null) Modifier.focusRequester(initialFocus)
                        else Modifier
                    )
                    .clip(shape)
                    .background(
                        if (selected) accent.copy(alpha = if (ext.isDark) 0.18f else 0.13f)
                        else ext.recessedSurface.copy(alpha = 0.72f)
                    )
                    .border(
                        0.9.dp,
                        if (selected) accent.copy(alpha = 0.65f) else ext.cardBorder,
                        shape
                    )
                    .tvFocusHighlight(9)
                    .bouncyClickable(pressedScale = 0.94f) { onSelectTab(tab) }
                    .padding(horizontal = 4.dp, vertical = if (compact) 5.5.dp else 7.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun QuickHudProxiesPane(
    groupNames: List<String>,
    selectedGroupIndex: Int,
    activeGroup: ProxyGroup?,
    testing: Boolean,
    contentHeightDp: Dp,
    accent: Color,
    onSelectGroup: (Int) -> Unit,
    onSelectNode: (String) -> Unit,
    onInspectNode: (Proxy) -> Unit,
    onRunSpeedTest: () -> Unit,
) {
    val ext = LocalCmfaColors.current

    Column(
        verticalArrangement = Arrangement.spacedBy(7.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(contentHeightDp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState())
            ) {
                groupNames.forEachIndexed { idx, gName ->
                    HudFilterPill(
                        label = gName,
                        selected = idx == selectedGroupIndex,
                        accentColor = accent,
                        onClick = { onSelectGroup(idx) }
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(accent.copy(alpha = if (ext.isDark) 0.16f else 0.12f))
                    .border(0.9.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(9.dp))
                    .tvFocusHighlight(9)
                    .bouncyClickable(enabled = !testing, pressedScale = 0.94f, onClick = onRunSpeedTest)
                    .padding(horizontal = 9.dp, vertical = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Speed,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = stringResource(
                        if (testing) DesignR.string.opt_qhud_testing else DesignR.string.opt_qhud_speed_test
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                    maxLines = 1,
                )
            }
        }

        val proxies = activeGroup?.proxies.orEmpty()
        val selectable = activeGroup?.type == "Selector"
        val currentNow = activeGroup?.now.orEmpty()

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            items(proxies, key = { it.name }) { proxy ->
                QuickNodeBentoCard(
                    proxy = proxy,
                    selected = proxy.name == currentNow,
                    selectable = selectable,
                    accent = accent,
                    onClick = { if (selectable) onSelectNode(proxy.name) },
                    onLongClick = { onInspectNode(proxy) },
                )
            }
        }
    }
}

@Composable
private fun QuickNodeBentoCard(
    proxy: Proxy,
    selected: Boolean,
    selectable: Boolean,
    accent: Color,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val shape = RoundedCornerShape(11.dp)
    val validDelay = proxy.delay in 1 until 65535
    val (level, delayColor) = when {
        !validDelay -> 0 to MaterialTheme.colorScheme.outline
        proxy.delay < 500 -> 3 to ext.success
        proxy.delay <= 800 -> 2 to ext.warning
        else -> 1 to ext.danger
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                if (selected) accent.copy(alpha = if (ext.isDark) 0.16f else 0.11f)
                else ext.recessedSurface.copy(alpha = if (ext.isDark) 0.90f else 0.72f)
            )
            .border(
                BorderStroke(
                    if (selected) 1.2.dp else 0.8.dp,
                    if (selected) accent else ext.cardBorder
                ),
                shape
            )
            .tvFocusHighlight(11)
            .bouncyCombinedClickable(
                clickEnabled = selectable,
                pressedScale = 0.96f,
                onLongClick = onLongClick,
                onClick = onClick
            )
            .padding(horizontal = 9.dp, vertical = 7.dp)
    ) {
        Text(
            text = proxy.title.ifBlank { proxy.name },
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) accent else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            HudTechBadge(
                text = proxy.type.take(8),
                accent = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                HudSignalBars(level = level, activeColor = delayColor)
                if (validDelay) {
                    Text(
                        text = "${proxy.delay}",
                        style = HudMonoTextStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                        color = delayColor,
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickHudConnectionsPane(
    connections: List<ConnectionInfo>,
    connRates: Map<String, ConnRate>,
    filter: ConnProtoFilter,
    fgPkg: String,
    fgLabel: String,
    onlyFgApp: Boolean,
    contentHeightDp: Dp,
    accent: Color,
    onToggleOnlyFgApp: () -> Unit,
    onChangeFilter: (ConnProtoFilter) -> Unit,
    onQuickRuleFromConn: (ConnectionInfo) -> Unit,
    onCutSingle: (String) -> Unit,
    onCutAll: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val fgConnCount = remember(connections, fgPkg) {
        if (fgPkg.isBlank()) 0
        else connections.count { c ->
            c.packageKey.equals(fgPkg, ignoreCase = true) ||
                c.process.contains(fgPkg, ignoreCase = true) ||
                c.processPath.contains(fgPkg, ignoreCase = true)
        }
    }

    val filtered = remember(connections, connRates, filter, fgPkg, onlyFgApp) {
        connections
            .filter { c ->
                val protoOk = when (filter) {
                    ConnProtoFilter.ALL -> true
                    ConnProtoFilter.TCP -> c.network.equals("tcp", ignoreCase = true)
                    ConnProtoFilter.UDP -> c.network.equals("udp", ignoreCase = true)
                    ConnProtoFilter.DNS -> c.destinationPort == "53" || c.destinationPort == "853" ||
                        c.host.contains("dns", ignoreCase = true)
                }
                val appOk = if (onlyFgApp && fgPkg.isNotBlank()) {
                    c.packageKey.equals(fgPkg, ignoreCase = true) ||
                        c.process.contains(fgPkg, ignoreCase = true) ||
                        c.processPath.contains(fgPkg, ignoreCase = true)
                } else true
                protoOk && appOk
            }
            .sortedWith(
                compareByDescending<ConnectionInfo> { c ->
                    if (fgPkg.isNotBlank() && (
                            c.packageKey.equals(fgPkg, ignoreCase = true) ||
                                c.process.contains(fgPkg, ignoreCase = true)
                        )
                    ) 1 else 0
                }.thenByDescending { c ->
                    (connRates[c.id]?.totalBytesPerSec ?: 0L) * 1000L + (c.download + c.upload)
                }
            )
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(7.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(contentHeightDp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState())
            ) {
                if (fgPkg.isNotBlank()) {
                    val chipText = if (fgConnCount > 0) {
                        "${fgLabel.ifBlank { stringResource(DesignR.string.opt_a11y_fg_filter_chip) }} · $fgConnCount"
                    } else {
                        fgLabel.ifBlank { stringResource(DesignR.string.opt_a11y_fg_filter_chip) }
                    }
                    HudFilterPill(
                        label = chipText,
                        selected = onlyFgApp,
                        accentColor = ext.success,
                        onClick = onToggleOnlyFgApp
                    )
                }
                ConnProtoFilter.values().forEach { pf ->
                    HudFilterPill(
                        label = pf.name,
                        selected = filter == pf,
                        accentColor = accent,
                        onClick = { onChangeFilter(pf) }
                    )
                }
            }

            if (connections.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(ext.danger.copy(alpha = if (ext.isDark) 0.16f else 0.11f))
                        .border(0.9.dp, ext.danger.copy(alpha = 0.45f), RoundedCornerShape(9.dp))
                        .tvFocusHighlight(9)
                        .bouncyClickable(pressedScale = 0.94f, onClick = onCutAll)
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = ext.danger,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = stringResource(DesignR.string.opt_qhud_cut_all_fmt, connections.size),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                        fontWeight = FontWeight.Bold,
                        color = ext.danger,
                        maxLines = 1,
                    )
                }
            }
        }

        if (filtered.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(ext.recessedSurface.copy(alpha = 0.65f))
                    .border(0.8.dp, ext.cardBorder, RoundedCornerShape(12.dp))
            ) {
                Text(
                    text = stringResource(DesignR.string.opt_qhud_no_conns),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                items(filtered, key = { it.id }) { c ->
                    val rate = connRates[c.id]
                    val isFgRow = fgPkg.isNotBlank() && (
                        c.packageKey.equals(fgPkg, ignoreCase = true) ||
                            c.process.contains(fgPkg, ignoreCase = true) ||
                            c.processPath.contains(fgPkg, ignoreCase = true)
                        )
                    QuickConnRow(
                        conn = c,
                        rate = rate,
                        isForegroundApp = isFgRow,
                        accent = accent,
                        onAddRule = { onQuickRuleFromConn(c) },
                        onCut = { onCutSingle(c.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickConnRow(
    conn: ConnectionInfo,
    rate: ConnRate?,
    isForegroundApp: Boolean,
    accent: Color,
    onAddRule: () -> Unit,
    onCut: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val shape = RoundedCornerShape(10.dp)
    val speedText = if (rate != null && rate.totalBytesPerSec > 0L) {
        "↓${formatCompactHudTraffic(rate.downBytesPerSec.trafficDownload())}/s"
    } else {
        formatCompactHudTraffic(conn.download.trafficDownload())
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                if (isForegroundApp) ext.success.copy(alpha = if (ext.isDark) 0.11f else 0.08f)
                else ext.recessedSurface.copy(alpha = if (ext.isDark) 0.90f else 0.74f)
            )
            .border(
                0.8.dp,
                if (isForegroundApp) ext.success.copy(alpha = 0.45f) else ext.cardBorder,
                shape
            )
            .tvFocusHighlight(10)
            .bouncyClickable(pressedScale = 0.98f, onClick = onAddRule)
            .padding(horizontal = 9.dp, vertical = 6.dp)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = conn.displayTarget,
                style = HudMonoTextStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (isForegroundApp) {
                    HudTechBadge(text = stringResource(DesignR.string.opt_a11y_fg_badge), accent = ext.success)
                }
                HudTechBadge(text = conn.network.ifBlank { "TCP" }, accent = accent)
                HudTechBadge(text = conn.outboundNode.take(12), accent = ext.accentViolet)
                Text(
                    text = conn.packageKey.substringAfterLast('.'),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
        }

        Text(
            text = speedText,
            style = HudMonoTextStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
            color = if (rate != null && rate.totalBytesPerSec > 0L) accent else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(ext.cardSurface)
                .border(0.8.dp, ext.cardBorder, CircleShape)
                .tvFocusHighlight(12)
                .bouncyClickable(pressedScale = 0.90f, onClick = onCut)
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(13.dp)
            )
        }
    }
}

@Composable
private fun QuickHudLogsPane(
    messages: List<LogMessage>,
    connections: List<ConnectionInfo>,
    fgPkg: String,
    fgLabel: String,
    onlyFgApp: Boolean,
    paused: Boolean,
    recOn: Boolean,
    contentHeightDp: Dp,
    accent: Color,
    onToggleOnlyFgApp: () -> Unit,
    onQuickRuleFromLog: (QuickRuleSeed) -> Unit,
    onToggleRec: () -> Unit,
    onTogglePause: () -> Unit,
    onCopy: () -> Unit,
    onClear: () -> Unit,
    onFullscreen: () -> Unit,
    onAiDiagnose: (List<LogMessage>) -> Unit,
) {
    val ext = LocalCmfaColors.current
    val listState = rememberLazyListState()
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    val fgActiveHosts = remember(connections, fgPkg) {
        if (fgPkg.isBlank()) emptySet()
        else buildSet {
            connections.forEach { c ->
                if (c.packageKey.equals(fgPkg, ignoreCase = true) ||
                    c.process.contains(fgPkg, ignoreCase = true)
                ) {
                    c.host.takeIf { it.isNotBlank() }?.let { add(it.lowercase(Locale.ROOT)) }
                    c.sniffHost.takeIf { it.isNotBlank() }?.let { add(it.lowercase(Locale.ROOT)) }
                    c.destinationIP.takeIf { it.isNotBlank() }?.let { add(it) }
                }
            }
        }
    }

    val displayedMessages = remember(messages, onlyFgApp, fgPkg, fgActiveHosts) {
        if (!onlyFgApp || fgPkg.isBlank()) {
            messages
        } else {
            messages.filter { msg ->
                val raw = msg.message
                raw.contains(fgPkg, ignoreCase = true) ||
                    fgActiveHosts.any { token -> raw.contains(token, ignoreCase = true) }
            }
        }
    }

    LaunchedEffect(displayedMessages.size, paused) {
        if (!paused && displayedMessages.isNotEmpty()) {
            runCatching { listState.scrollToItem(displayedMessages.lastIndex) }
        }
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(7.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(contentHeightDp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
        ) {
            if (fgPkg.isNotBlank()) {
                HudFilterPill(
                    label = fgLabel.ifBlank { stringResource(DesignR.string.opt_a11y_fg_filter_chip) },
                    selected = onlyFgApp,
                    accentColor = ext.success,
                    onClick = onToggleOnlyFgApp
                )
            }

            val recColor = if (recOn) ext.success else accent
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(recColor.copy(alpha = if (ext.isDark) 0.16f else 0.12f))
                    .border(0.9.dp, recColor.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                    .tvFocusHighlight(8)
                    .bouncyClickable(pressedScale = 0.94f, onClick = onToggleRec)
                    .padding(horizontal = 8.dp, vertical = 5.dp)
            ) {
                Text(
                    text = stringResource(if (recOn) DesignR.string.opt_qhud_rec_on else DesignR.string.opt_qhud_rec_off),
                    style = HudMonoTextStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                    color = recColor,
                )
            }

            SmallLogToolChip(
                icon = Icons.Rounded.AutoAwesome,
                label = stringResource(DesignR.string.opt_ai_diag_short),
                accentTint = ext.accentViolet,
                onClick = { onAiDiagnose(displayedMessages) }
            )
            SmallLogToolChip(
                icon = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                label = stringResource(if (paused) DesignR.string.opt_conn_resume else DesignR.string.opt_conn_pause),
                onClick = onTogglePause
            )
            SmallLogToolChip(
                icon = Icons.Rounded.ContentCopy,
                label = stringResource(DesignR.string.opt_qhud_btn_copy),
                onClick = onCopy
            )
            SmallLogToolChip(
                icon = Icons.Rounded.DeleteSweep,
                label = stringResource(DesignR.string.opt_qhud_btn_clear),
                onClick = onClear
            )
            SmallLogToolChip(
                icon = Icons.AutoMirrored.Rounded.OpenInNew,
                label = stringResource(DesignR.string.opt_qhud_btn_fullscreen),
                onClick = onFullscreen
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(12.dp))
                .background(ext.terminalBg)
                .border(0.9.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
                .padding(horizontal = 9.dp, vertical = 7.dp)
        ) {
            if (displayedMessages.isEmpty()) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Text(
                        text = stringResource(DesignR.string.opt_qhud_log_empty),
                        style = HudMonoTextStyle.copy(fontSize = 11.sp),
                        color = Color(0xFF94A3B8),
                    )
                }
            } else {
                val keyedLogs = remember(displayedMessages) {
                    val counts = HashMap<Int, Int>(displayedMessages.size)
                    displayedMessages.map { msg ->
                        val baseHash = ((msg.time?.time ?: 0L).hashCode() * 31 + msg.level.ordinal) * 31 + msg.message.hashCode()
                        val occ = (counts[baseHash] ?: 0) + 1
                        counts[baseHash] = occ
                        "${baseHash}_$occ" to msg
                    }
                }
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(3.5.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(keyedLogs, key = { it.first }) { (_, msg) ->
                        val lvlColor = when (msg.level) {
                            LogMessage.Level.Error -> Color(0xFFFB7185)
                            LogMessage.Level.Warning -> Color(0xFFFBBF24)
                            LogMessage.Level.Debug -> Color(0xFF94A3B8)
                            else -> Color(0xFF38BDF8)
                        }
                        val parsedSeed = remember(msg.message) { extractQuickRuleSeedFromLog(msg.message) }
                        val formattedLine = remember(msg.time, msg.level, msg.message) {
                            val ts = timeFmt.format(msg.time ?: Date())
                            buildAnnotatedString {
                                pushStyle(SpanStyle(color = Color(0xFF64748B)))
                                append(ts)
                                append(" ")
                                pop()
                                pushStyle(SpanStyle(color = lvlColor, fontWeight = FontWeight.Bold))
                                append(msg.level.name.take(3).uppercase())
                                append(" ")
                                pop()
                                append(highlightQuickLog(msg.message))
                            }
                        }
                        Text(
                            text = formattedLine,
                            style = HudMonoTextStyle.copy(fontSize = 10.sp, lineHeight = 14.sp),
                            color = Color(0xFFE2E8F0),
                            modifier = if (parsedSeed != null) {
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(4.dp))
                                    .tvFocusHighlight(4)
                                    .bouncyClickable(pressedScale = 0.99f) {
                                        onQuickRuleFromLog(parsedSeed)
                                    }
                            } else Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SmallLogToolChip(
    icon: ImageVector,
    label: String,
    accentTint: Color? = null,
    onClick: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val bgColor = accentTint?.copy(alpha = if (ext.isDark) 0.16f else 0.12f) ?: ext.recessedSurface
    val borderColor = accentTint?.copy(alpha = 0.50f) ?: ext.cardBorder
    val iconColor = accentTint ?: MaterialTheme.colorScheme.onSurfaceVariant
    val textColor = accentTint ?: MaterialTheme.colorScheme.onSurface
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .border(0.8.dp, borderColor, RoundedCornerShape(8.dp))
            .tvFocusHighlight(8)
            .bouncyClickable(pressedScale = 0.94f, onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconColor,
            modifier = Modifier.size(12.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            fontWeight = if (accentTint != null) FontWeight.Bold else FontWeight.Medium,
            color = textColor,
            maxLines = 1,
        )
    }
}

@Composable
private fun QuickHudShortcutsPane(
    controller: QuickHudController,
    fgPkg: String,
    fgLabel: String,
    contentHeightDp: Dp,
    running: Boolean,
    connCount: Int,
    recOn: Boolean,
    testing: Boolean,
    accent: Color,
    onFlushConns: () -> Unit,
    onSpeedTest: () -> Unit,
    onToggleLogRec: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenDashboard: () -> Unit,
) {
    val context = LocalContext.current
    val ext = LocalCmfaColors.current

    Column(
        verticalArrangement = Arrangement.spacedBy(7.dp),
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (fgPkg.isNotBlank()) {
                    Modifier
                        .heightIn(max = contentHeightDp.coerceAtLeast(220.dp))
                        .verticalScroll(rememberScrollState())
                } else Modifier
            )
    ) {
        // Foreground-App Context Console Pod (when Accessibility detected an external app)
        if (fgPkg.isNotBlank()) {
            val fgIcon = ForegroundAppTracker.rememberAppIcon(fgPkg)
            val fgConns = remember(controller.connections, fgPkg) {
                controller.connections.filter { controller.doesConnMatchApp(it, fgPkg) }
            }
            val topRoute = remember(fgConns) {
                fgConns.firstOrNull()?.outboundNode.orEmpty()
            }
            val inAutoStart = remember(fgPkg, controller.fgSceneStateVersion) {
                controller.isAppInAutoStart(fgPkg)
            }
            val assignedMode = remember(fgPkg, controller.fgSceneStateVersion) {
                controller.getAppSceneMode(fgPkg)
            }
            val podShape = RoundedCornerShape(13.dp)

            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(podShape)
                    .background(accent.copy(alpha = if (ext.isDark) 0.11f else 0.08f))
                    .border(0.9.dp, accent.copy(alpha = 0.42f), podShape)
                    .padding(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (fgIcon != null) {
                        Image(
                            bitmap = fgIcon,
                            contentDescription = null,
                            modifier = Modifier
                                .size(26.dp)
                                .clip(RoundedCornerShape(6.dp))
                        )
                    } else {
                        HudIconBadge(icon = Icons.Rounded.Apps, tint = accent)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(DesignR.string.opt_a11y_fg_card_title, fgLabel.ifBlank { fgPkg }),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (fgConns.isNotEmpty()) {
                                stringResource(
                                    DesignR.string.opt_a11y_fg_card_active_fmt,
                                    fgConns.size,
                                    topRoute.ifBlank { "DIRECT" }
                                )
                            } else {
                                stringResource(DesignR.string.opt_a11y_fg_card_idle)
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Quick actions strip for foreground app (AI Diagnostics | +Rule | Auto-Start)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    HudFilterPill(
                        label = stringResource(DesignR.string.opt_ai_diag_short),
                        selected = true,
                        leadingIcon = Icons.Rounded.AutoAwesome,
                        accentColor = ext.accentViolet,
                        onClick = { controller.openAiDiagnostics(focusTarget = fgPkg) },
                        modifier = Modifier.weight(1f)
                    )
                    HudFilterPill(
                        label = stringResource(DesignR.string.opt_a11y_fg_btn_add_rule),
                        selected = true,
                        accentColor = accent,
                        onClick = { controller.openQuickRuleForApp(fgPkg) },
                        modifier = Modifier.weight(1f)
                    )
                    HudFilterPill(
                        label = stringResource(
                            if (inAutoStart) DesignR.string.opt_a11y_fg_btn_autostart_on
                            else DesignR.string.opt_a11y_fg_btn_autostart_off
                        ),
                        selected = inAutoStart,
                        accentColor = ext.success,
                        onClick = { controller.toggleAppAutoStart(fgPkg) },
                        modifier = Modifier.weight(1f)
                    )
                }

                // Per-App Scene Mode quick-bind strip (Follow | Rule | Global | Direct)
                val modeChoices = listOf(
                    null to stringResource(DesignR.string.opt_a11y_fg_mode_follow),
                    "Rule" to stringResource(DesignR.string.opt_mode_rule),
                    "Global" to stringResource(DesignR.string.opt_mode_global),
                    "Direct" to stringResource(DesignR.string.opt_mode_direct),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    modeChoices.forEach { (modeKey, modeText) ->
                        val isSel = (modeKey == null && assignedMode == null) ||
                            (modeKey != null && assignedMode.equals(modeKey, ignoreCase = true))
                        HudFilterPill(
                            label = modeText,
                            selected = isSel,
                            accentColor = if (modeKey == "Direct") ext.success else ext.accentViolet,
                            onClick = { controller.setAppSceneMode(fgPkg, modeKey) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            ShortcutBentoActionTile(
                icon = Icons.Rounded.Autorenew,
                title = stringResource(DesignR.string.opt_qhud_sc_flush_title),
                subtitle = if (connCount > 0) "$connCount · ${stringResource(DesignR.string.opt_qhud_sc_flush_sub)}"
                else stringResource(DesignR.string.opt_qhud_sc_flush_sub),
                tint = ext.danger,
                enabled = running,
                onClick = onFlushConns,
                modifier = Modifier.weight(1f)
            )
            ShortcutBentoActionTile(
                icon = Icons.Rounded.Bolt,
                title = if (testing) stringResource(DesignR.string.opt_qhud_testing)
                else stringResource(DesignR.string.opt_qhud_sc_test_title),
                subtitle = stringResource(DesignR.string.opt_qhud_sc_test_sub),
                tint = accent,
                enabled = running && !testing,
                onClick = onSpeedTest,
                modifier = Modifier.weight(1f)
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            ShortcutBentoActionTile(
                icon = Icons.Rounded.FiberManualRecord,
                title = stringResource(DesignR.string.opt_qhud_sc_log_title),
                subtitle = stringResource(
                    if (recOn) DesignR.string.opt_qhud_sc_log_sub_on else DesignR.string.opt_qhud_sc_log_sub_off
                ),
                tint = if (recOn) ext.success else ext.accentViolet,
                activeHighlight = recOn,
                enabled = running,
                onClick = onToggleLogRec,
                modifier = Modifier.weight(1f)
            )
            ShortcutBentoActionTile(
                icon = Icons.Rounded.AutoAwesomeMotion,
                title = stringResource(DesignR.string.opt_on_demand),
                subtitle = stringResource(DesignR.string.opt_on_demand_summary),
                tint = accent,
                enabled = true,
                onClick = controller::openSmartScenesSettings,
                modifier = Modifier.weight(1f)
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(ext.recessedSurface.copy(alpha = if (ext.isDark) 0.90f else 0.78f))
                    .border(0.9.dp, ext.cardBorder, RoundedCornerShape(11.dp))
                    .tvFocusHighlight(11)
                    .bouncyClickable(pressedScale = 0.97f, onClick = onOpenDiagnostics)
                    .padding(vertical = 9.dp, horizontal = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.NetworkCheck,
                    contentDescription = null,
                    tint = ext.accentViolet,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = stringResource(DesignR.string.opt_qhud_sc_diag_title),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(accent.copy(alpha = if (ext.isDark) 0.14f else 0.10f))
                    .border(0.9.dp, accent.copy(alpha = 0.40f), RoundedCornerShape(11.dp))
                    .tvFocusHighlight(11)
                    .bouncyClickable(
                        pressedScale = 0.97f,
                        onClick = { controller.openAiDiagnostics(focusTarget = fgPkg) }
                    )
                    .padding(vertical = 9.dp, horizontal = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = stringResource(DesignR.string.opt_ai_diag_short),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .weight(1.3f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                accent.copy(alpha = if (ext.isDark) 0.18f else 0.12f),
                                ext.accentViolet.copy(alpha = if (ext.isDark) 0.18f else 0.12f)
                            )
                        )
                    )
                    .border(0.9.dp, accent.copy(alpha = 0.38f), RoundedCornerShape(11.dp))
                    .tvFocusHighlight(11)
                    .bouncyClickable(pressedScale = 0.97f, onClick = onOpenDashboard)
                    .padding(vertical = 9.dp, horizontal = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.SpaceDashboard,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(DesignR.string.opt_qhud_open_console),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ShortcutBentoActionTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tint: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    activeHighlight: Boolean = false,
) {
    val ext = LocalCmfaColors.current
    val shape = RoundedCornerShape(13.dp)
    Column(
        verticalArrangement = Arrangement.spacedBy(7.dp),
        modifier = modifier
            .clip(shape)
            .background(
                if (activeHighlight) tint.copy(alpha = if (ext.isDark) 0.16f else 0.11f)
                else ext.recessedSurface.copy(alpha = if (ext.isDark) 0.90f else 0.75f)
            )
            .border(
                0.9.dp,
                if (activeHighlight) tint.copy(alpha = 0.55f) else ext.cardBorder,
                shape
            )
            .tvFocusHighlight(13)
            .bouncyClickable(enabled = enabled, pressedScale = 0.96f, onClick = onClick)
            .padding(10.dp)
    ) {
        HudIconBadge(icon = icon, tint = tint)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.5.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private val quickLogHighlightCache = LruCache<String, AnnotatedString>(256)

private fun highlightQuickLog(raw: String): AnnotatedString {
    quickLogHighlightCache.get(raw)?.let { return it }
    val built = buildAnnotatedString {
        append(raw)
        QHUD_REGEX_PROTO.findAll(raw).forEach { m ->
            addStyle(
                SpanStyle(color = Color(0xFF00E5FF), fontWeight = FontWeight.Bold),
                m.range.first,
                m.range.last + 1
            )
        }
        QHUD_REGEX_TARGET.find(raw)?.groups?.get(1)?.let { g ->
            addStyle(
                SpanStyle(color = Color.White, fontWeight = FontWeight.SemiBold),
                g.range.first,
                g.range.last + 1
            )
        }
        QHUD_REGEX_RULE.find(raw)?.groups?.get(1)?.let { g ->
            addStyle(
                SpanStyle(color = Color(0xFFA78BFA), fontWeight = FontWeight.SemiBold),
                g.range.first,
                g.range.last + 1
            )
        }
        QHUD_REGEX_CHAIN.find(raw)?.groups?.get(1)?.let { g ->
            addStyle(
                SpanStyle(color = Color(0xFF34D399), fontWeight = FontWeight.SemiBold),
                g.range.first,
                g.range.last + 1
            )
        }
    }
    quickLogHighlightCache.put(raw, built)
    return built
}
