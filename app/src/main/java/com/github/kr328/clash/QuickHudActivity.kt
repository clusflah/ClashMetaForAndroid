package com.github.kr328.clash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.compat.startForegroundServiceCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ConnectionInfo
import com.github.kr328.clash.core.model.LogMessage
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.core.model.ProxyGroup
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.core.util.trafficDownload
import com.github.kr328.clash.core.util.trafficUpload
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.remote.Remote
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
import com.github.kr328.clash.util.StartClashResult
import com.github.kr328.clash.util.startClashServiceChecked
import com.github.kr328.clash.util.stopClashService
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

enum class QuickHudTab { PROXIES, CONNECTIONS, LOGS, SHORTCUTS }

private val QHUD_REGEX_PROTO = Regex("\\[(TCP|UDP|DNS|APP|TUN|ICMP|DOH|DOT)\\]", RegexOption.IGNORE_CASE)
private val QHUD_REGEX_TARGET = Regex("-->\\s*([^\\s]+)")
private val QHUD_REGEX_RULE = Regex("match\\s+([A-Za-z0-9_-]+(?:\\([^)]*\\))?)")
private val QHUD_REGEX_CHAIN = Regex("using\\s+(.+)$")

/**
 * Floating iOS-Shortcuts / Control-Center style Translucent Glass HUD Pod.
 * Appears directly over the user's current foreground app when triggered from the Notification Shade.
 */
class QuickHudActivity : BaseComposeActivity() {

    private val connJson = Json { ignoreUnknownKeys = true }

    private var activeTab by mutableStateOf(QuickHudTab.PROXIES)
    private var isRunning by mutableStateOf(false)
    private var currentMode by mutableStateOf(TunnelState.Mode.Rule)
    private var upSpeed by mutableStateOf("0 B/s")
    private var downSpeed by mutableStateOf("0 B/s")

    // Proxies state
    private var groupNames by mutableStateOf<List<String>>(emptyList())
    private var selectedGroupIndex by mutableIntStateOf(0)
    private var activeGroup by mutableStateOf<ProxyGroup?>(null)
    private var testingLatency by mutableStateOf(false)

    // Connections state
    private var connections by mutableStateOf<List<ConnectionInfo>>(emptyList())
    private var connRates by mutableStateOf<Map<String, ConnRate>>(emptyMap())
    private var connFilter by mutableStateOf(ConnProtoFilter.ALL)
    private var prevBytesById: Map<String, Pair<Long, Long>> = emptyMap()
    private var prevSampleMs: Long = 0L

    // Logs state
    private var logMessages by mutableStateOf<List<LogMessage>>(emptyList())
    private var logPaused by mutableStateOf(false)
    private var bgLogRecording by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyTabFromIntent(intent)
        isRunning = Remote.broadcasts.clashRunning
        bgLogRecording = LogcatService.running || ServiceStore(this).logcatRunning

        setContent {
            CmfaTheme {
                QuickHudOverlayScreen(
                    activeTab = activeTab,
                    running = isRunning,
                    mode = currentMode,
                    upSpeed = upSpeed,
                    downSpeed = downSpeed,
                    groupNames = groupNames,
                    selectedGroupIndex = selectedGroupIndex,
                    activeGroup = activeGroup,
                    testingLatency = testingLatency,
                    connections = connections,
                    connRates = connRates,
                    connFilter = connFilter,
                    logMessages = logMessages,
                    logPaused = logPaused,
                    bgLogRecording = bgLogRecording,
                    onSelectTab = { tab ->
                        activeTab = tab
                        if (tab == QuickHudTab.PROXIES) refreshProxies()
                    },
                    onToggleCore = ::toggleCore,
                    onSwitchMode = ::switchTunnelMode,
                    onSelectGroup = { idx ->
                        selectedGroupIndex = idx
                        refreshSelectedGroup(idx)
                    },
                    onSelectNode = ::selectNode,
                    onRunSpeedTest = ::runGroupSpeedTest,
                    onChangeConnFilter = { connFilter = it },
                    onCutSingleConn = ::cutSingleConnection,
                    onCutAllConns = ::cutAllConnections,
                    onToggleBgLogRec = ::toggleBackgroundLogRecording,
                    onToggleLogPause = { logPaused = !logPaused },
                    onCopyLogs = ::copyRecentLogs,
                    onClearLogs = ::clearLogsBuffer,
                    onOpenFullLogs = {
                        if (bgLogRecording) {
                            startActivity(LogcatActivity::class.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } else {
                            startActivity(LogsActivity::class.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                        finish()
                    },
                    onOpenDiagnostics = {
                        startActivity(NetworkDiagnosticsActivity::class.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        finish()
                    },
                    onOpenDashboard = {
                        startActivity(MainActivity::class.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        finish()
                    },
                    onDismiss = { finish() }
                )
            }
        }

        startTelemetryLoop()
        startLiveLogLoop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyTabFromIntent(intent)
    }

    override fun onStarted() {
        isRunning = true
        refreshProxies()
    }

    override fun onStopped(cause: String?) {
        isRunning = false
    }

    override fun onProfileLoaded() {
        isRunning = true
        refreshProxies()
    }

    private fun applyTabFromIntent(intent: Intent?) {
        val raw = intent?.getStringExtra(Intents.EXTRA_QUICK_HUD_TAB)?.lowercase(Locale.ROOT)
        activeTab = when (raw) {
            "connections", "conns" -> QuickHudTab.CONNECTIONS
            "logs", "logcat" -> QuickHudTab.LOGS
            "shortcuts", "actions", "overview" -> QuickHudTab.SHORTCUTS
            else -> QuickHudTab.PROXIES
        }
    }

    private fun startTelemetryLoop() {
        launch {
            refreshProxies()
            while (isActive) {
                isRunning = Remote.broadcasts.clashRunning
                bgLogRecording = LogcatService.running || ServiceStore(this@QuickHudActivity).logcatRunning
                if (isRunning) {
                    runCatching {
                        withClash {
                            val now = queryTrafficNow()
                            upSpeed = "${now.trafficUpload()}/s"
                            downSpeed = "${now.trafficDownload()}/s"
                            currentMode = queryTunnelState().mode

                            val rawJson = queryConnectionsJson()
                            val parsed = withContext(Dispatchers.Default) {
                                runCatching {
                                    connJson.decodeFromString(
                                        ListSerializer(ConnectionInfo.serializer()),
                                        rawJson
                                    )
                                }.getOrDefault(emptyList())
                            }
                            updateConnectionsWithRates(parsed)
                        }
                    }
                    if (activeTab == QuickHudTab.PROXIES && groupNames.isEmpty()) {
                        refreshProxies()
                    }
                } else {
                    upSpeed = "0 B/s"
                    downSpeed = "0 B/s"
                    connections = emptyList()
                    connRates = emptyMap()
                }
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
        launch {
            while (isActive) {
                if (activeTab != QuickHudTab.LOGS || !Remote.broadcasts.clashRunning) {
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
                        conn?.let { runCatching { unbindService(it) } }
                    }
                } else {
                    // Ephemeral zero-disk live stream directly from RemoteService while Logs tab is open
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
                                    Remote.broadcasts.clashRunning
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
                        remoteConn?.let { runCatching { unbindService(it) } }
                    }
                }
            }
        }
    }

    private suspend fun bindExistingLogcatService(
        assignConn: (ServiceConnection) -> Unit
    ): LogcatService? = suspendCoroutine { cont ->
        val sc = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val srv = runCatching { service?.queryLocalInterface("") as? LogcatService }.getOrNull()
                cont.resume(srv)
            }

            override fun onServiceDisconnected(name: ComponentName?) {}
        }
        assignConn(sc)
        val bound = runCatching { bindService(LogcatService::class.intent, sc, 0) }.getOrDefault(false)
        if (!bound) cont.resume(null)
    }

    private suspend fun bindRemoteServiceBinder(
        assignConn: (ServiceConnection) -> Unit
    ): IBinder? = suspendCoroutine { cont ->
        var resumed = false
        val sc = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (!resumed) {
                    resumed = true
                    cont.resume(service)
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {}
        }
        assignConn(sc)
        val bound = runCatching {
            bindService(RemoteService::class.intent, sc, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound && !resumed) {
            resumed = true
            cont.resume(null)
        }
    }

    private fun refreshProxies() {
        if (!Remote.broadcasts.clashRunning) return
        launch {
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
                    activeGroup = names.getOrNull(idx)?.let { queryProxyGroup(it, uiStore.proxySort) }
                }
            }
        }
    }

    private fun refreshSelectedGroup(idx: Int) {
        val gName = groupNames.getOrNull(idx) ?: return
        launch {
            runCatching {
                activeGroup = withClash { queryProxyGroup(gName, uiStore.proxySort) }
            }
        }
    }

    private fun selectNode(nodeName: String) {
        val gName = groupNames.getOrNull(selectedGroupIndex) ?: return
        launch {
            runCatching {
                val ok = withClash { patchSelector(gName, nodeName) }
                if (ok) {
                    activeGroup = withClash { queryProxyGroup(gName, uiStore.proxySort) }
                    sendBroadcastSelf(Intent(Intents.ACTION_HUD_REFRESH))
                }
            }
        }
    }

    private fun runGroupSpeedTest() {
        val gName = groupNames.getOrNull(selectedGroupIndex) ?: return
        if (testingLatency) return
        launch {
            testingLatency = true
            try {
                runCatching {
                    withClash { healthCheck(gName) }
                    activeGroup = withClash { queryProxyGroup(gName, uiStore.proxySort) }
                }
                sendBroadcastSelf(Intent(Intents.ACTION_HUD_REFRESH))
            } finally {
                testingLatency = false
            }
        }
    }

    private fun toggleCore() {
        if (isRunning) {
            stopClashService()
            isRunning = false
        } else {
            when (startClashServiceChecked()) {
                StartClashResult.Started -> {
                    isRunning = true
                    launch {
                        delay(500L)
                        refreshProxies()
                    }
                }
                else -> {
                    startActivity(MainActivity::class.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    finish()
                }
            }
        }
    }

    private fun switchTunnelMode(target: TunnelState.Mode) {
        currentMode = target
        launch {
            runCatching {
                withClash {
                    val session = queryOverride(Clash.OverrideSlot.Session)
                    session.mode = target
                    patchOverride(Clash.OverrideSlot.Session, session)
                }
                sendOverrideChanged()
                sendBroadcastSelf(Intent(Intents.ACTION_HUD_REFRESH))
                refreshProxies()
            }
        }
    }

    private fun cutSingleConnection(id: String) {
        launch {
            runCatching {
                withClash { closeConnection(id) }
                connections = connections.filterNot { it.id == id }
                sendBroadcastSelf(Intent(Intents.ACTION_HUD_REFRESH))
            }
        }
    }

    private fun cutAllConnections() {
        val count = connections.size
        launch {
            runCatching {
                withClash { closeAllConnections() }
                connections = emptyList()
                connRates = emptyMap()
                sendBroadcastSelf(Intent(Intents.ACTION_HUD_REFRESH))
                Toast.makeText(
                    this@QuickHudActivity,
                    getString(DesignR.string.opt_qhud_severed_toast, count),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun toggleBackgroundLogRecording() {
        if (!isRunning) return
        if (bgLogRecording) {
            runCatching { stopService(LogcatService::class.intent) }
            ServiceStore(this).logcatRunning = false
            bgLogRecording = false
            sendBroadcastSelf(
                Intent(Intents.ACTION_LOGCAT_STATE_CHANGED).putExtra(Intents.EXTRA_LOGCAT_RUNNING, false)
            )
            Toast.makeText(this, DesignR.string.opt_qhud_log_stopped_toast, Toast.LENGTH_SHORT).show()
        } else {
            val ok = runCatching {
                startForegroundServiceCompat(LogcatService::class.intent)
                true
            }.getOrDefault(false)
            if (ok) {
                ServiceStore(this).logcatRunning = true
                bgLogRecording = true
                sendBroadcastSelf(
                    Intent(Intents.ACTION_LOGCAT_STATE_CHANGED).putExtra(Intents.EXTRA_LOGCAT_RUNNING, true)
                )
                Toast.makeText(this, DesignR.string.opt_qhud_log_started_toast, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun copyRecentLogs() {
        if (logMessages.isEmpty()) return
        val recent = logMessages.takeLast(50)
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val text = recent.joinToString("\n") { m ->
            "${fmt.format(m.time)} [${m.level.name}] ${m.message}"
        }
        getSystemService<ClipboardManager>()?.setPrimaryClip(ClipData.newPlainText("clash_logs", text))
        Toast.makeText(
            this,
            getString(DesignR.string.opt_qhud_log_copied_toast, recent.size),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun clearLogsBuffer() {
        logMessages = emptyList()
        if (LogcatService.running) {
            launch {
                var sc: ServiceConnection? = null
                try {
                    bindExistingLogcatService { sc = it }?.clearCache()
                } finally {
                    sc?.let { runCatching { unbindService(it) } }
                }
            }
        }
    }
}

@Composable
private fun QuickHudOverlayScreen(
    activeTab: QuickHudTab,
    running: Boolean,
    mode: TunnelState.Mode,
    upSpeed: String,
    downSpeed: String,
    groupNames: List<String>,
    selectedGroupIndex: Int,
    activeGroup: ProxyGroup?,
    testingLatency: Boolean,
    connections: List<ConnectionInfo>,
    connRates: Map<String, ConnRate>,
    connFilter: ConnProtoFilter,
    logMessages: List<LogMessage>,
    logPaused: Boolean,
    bgLogRecording: Boolean,
    onSelectTab: (QuickHudTab) -> Unit,
    onToggleCore: () -> Unit,
    onSwitchMode: (TunnelState.Mode) -> Unit,
    onSelectGroup: (Int) -> Unit,
    onSelectNode: (String) -> Unit,
    onRunSpeedTest: () -> Unit,
    onChangeConnFilter: (ConnProtoFilter) -> Unit,
    onCutSingleConn: (String) -> Unit,
    onCutAllConns: () -> Unit,
    onToggleBgLogRec: () -> Unit,
    onToggleLogPause: () -> Unit,
    onCopyLogs: () -> Unit,
    onClearLogs: () -> Unit,
    onOpenFullLogs: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenDashboard: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent
    val cfg = LocalConfiguration.current
    val maxPodWidth = if (cfg.screenWidthDp >= 600) 560.dp else 440.dp
    val maxPodHeight = (cfg.screenHeightDp * 0.80f).dp.coerceIn(380.dp, 640.dp)

    // Translucent backdrop: tap outside the HUD Pod to close immediately back into previous app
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
                    onClick = {} // Consume clicks inside the HUD Pod
                )
        ) {
            HudDialogCard(
                cornerRadius = 24.dp,
                accentColor = accent,
            ) {
                // 1. Top Cockpit Header
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    LivePulseDot(
                        color = if (running) ext.success else MaterialTheme.colorScheme.outline,
                        dotSize = 7.dp
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(DesignR.string.opt_qhud_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                        )
                        Text(
                            text = "↑ $upSpeed   ↓ $downSpeed",
                            style = HudMonoTextStyle.copy(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold),
                            color = accent,
                            maxLines = 1,
                        )
                    }

                    // Power Toggle Capsule
                    val powerColor = if (running) ext.danger else accent
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(powerColor.copy(alpha = if (ext.isDark) 0.16f else 0.12f))
                            .border(0.9.dp, powerColor.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                            .tvFocusHighlight(10)
                            .bouncyClickable(pressedScale = 0.94f, onClick = onToggleCore)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = if (running) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = powerColor,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = stringResource(
                                if (running) DesignR.string.opt_btn_stop else DesignR.string.opt_btn_start
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = powerColor,
                        )
                    }

                    // Open Full App
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(ext.recessedSurface)
                            .border(0.8.dp, ext.cardBorder, RoundedCornerShape(9.dp))
                            .tvFocusHighlight(9)
                            .bouncyClickable(pressedScale = 0.92f, onClick = onOpenDashboard)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp)
                        )
                    }

                    // Dismiss Close
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(ext.recessedSurface)
                            .border(0.8.dp, ext.cardBorder, RoundedCornerShape(9.dp))
                            .tvFocusHighlight(9)
                            .bouncyClickable(pressedScale = 0.92f, onClick = onDismiss)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(DesignR.string.close),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                // 2. Pinned iOS Segmented Mode Switcher (Rule / Global / Direct)
                QuickHudModeBar(
                    mode = mode,
                    enabled = running,
                    accent = accent,
                    onSelectMode = onSwitchMode,
                )

                Spacer(Modifier.height(10.dp))

                // 3. 4-Tab Pill Bar (Nodes | Conns | Logs | Shortcuts)
                QuickHudTabBar(
                    activeTab = activeTab,
                    connCount = connections.size,
                    recOn = bgLogRecording,
                    accent = accent,
                    onSelectTab = onSelectTab,
                )

                Spacer(Modifier.height(10.dp))

                // 4. Tab Content Area
                if (!running && activeTab != QuickHudTab.SHORTCUTS) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(ext.recessedSurface.copy(alpha = 0.7f))
                            .border(0.8.dp, ext.cardBorder, RoundedCornerShape(14.dp))
                            .padding(20.dp)
                    ) {
                        Text(
                            text = stringResource(DesignR.string.opt_qhud_core_stopped_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    when (activeTab) {
                        QuickHudTab.PROXIES -> QuickHudProxiesPane(
                            groupNames = groupNames,
                            selectedGroupIndex = selectedGroupIndex,
                            activeGroup = activeGroup,
                            testing = testingLatency,
                            accent = accent,
                            onSelectGroup = onSelectGroup,
                            onSelectNode = onSelectNode,
                            onRunSpeedTest = onRunSpeedTest,
                        )
                        QuickHudTab.CONNECTIONS -> QuickHudConnectionsPane(
                            connections = connections,
                            connRates = connRates,
                            filter = connFilter,
                            accent = accent,
                            onChangeFilter = onChangeConnFilter,
                            onCutSingle = onCutSingleConn,
                            onCutAll = onCutAllConns,
                        )
                        QuickHudTab.LOGS -> QuickHudLogsPane(
                            messages = logMessages,
                            paused = logPaused,
                            recOn = bgLogRecording,
                            accent = accent,
                            onToggleRec = onToggleBgLogRec,
                            onTogglePause = onToggleLogPause,
                            onCopy = onCopyLogs,
                            onClear = onClearLogs,
                            onFullscreen = onOpenFullLogs,
                        )
                        QuickHudTab.SHORTCUTS -> QuickHudShortcutsPane(
                            running = running,
                            connCount = connections.size,
                            recOn = bgLogRecording,
                            testing = testingLatency,
                            accent = accent,
                            onFlushConns = onCutAllConns,
                            onSpeedTest = onRunSpeedTest,
                            onToggleLogRec = onToggleBgLogRec,
                            onOpenDiagnostics = onOpenDiagnostics,
                            onOpenDashboard = onOpenDashboard,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickHudModeBar(
    mode: TunnelState.Mode,
    enabled: Boolean,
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
            .clip(RoundedCornerShape(12.dp))
            .background(ext.recessedSurface)
            .border(0.8.dp, ext.cardBorder, RoundedCornerShape(12.dp))
            .padding(3.dp)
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
                    .clip(RoundedCornerShape(9.dp))
                    .background(bg)
                    .tvFocusHighlight(9)
                    .bouncyClickable(enabled = enabled, pressedScale = 0.95f) {
                        onSelectMode(m)
                    }
                    .padding(vertical = 7.dp)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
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
    accent: Color,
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
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        items.forEach { (tab, icon, label) ->
            val selected = activeTab == tab
            val shape = RoundedCornerShape(10.dp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                modifier = Modifier
                    .weight(1f)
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
                    .tvFocusHighlight(10)
                    .bouncyClickable(pressedScale = 0.94f) { onSelectTab(tab) }
                    .padding(horizontal = 6.dp, vertical = 7.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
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
    accent: Color,
    onSelectGroup: (Int) -> Unit,
    onSelectNode: (String) -> Unit,
    onRunSpeedTest: () -> Unit,
) {
    val ext = LocalCmfaColors.current

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 210.dp, max = 330.dp)
    ) {
        // Group selector pills + URL Speedtest button
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                    .clip(RoundedCornerShape(10.dp))
                    .background(accent.copy(alpha = if (ext.isDark) 0.16f else 0.12f))
                    .border(0.9.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .tvFocusHighlight(10)
                    .bouncyClickable(enabled = !testing, pressedScale = 0.94f, onClick = onRunSpeedTest)
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Speed,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(14.dp)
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
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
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
                    onClick = { if (selectable) onSelectNode(proxy.name) }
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
) {
    val ext = LocalCmfaColors.current
    val shape = RoundedCornerShape(12.dp)
    val validDelay = proxy.delay in 1 until 65535
    val (level, delayColor) = when {
        !validDelay -> 0 to MaterialTheme.colorScheme.outline
        proxy.delay < 500 -> 3 to ext.success
        proxy.delay <= 800 -> 2 to ext.warning
        else -> 1 to ext.danger
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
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
            .tvFocusHighlight(12)
            .bouncyClickable(enabled = selectable, pressedScale = 0.96f, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp)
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
    accent: Color,
    onChangeFilter: (ConnProtoFilter) -> Unit,
    onCutSingle: (String) -> Unit,
    onCutAll: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val filtered = remember(connections, connRates, filter) {
        connections
            .filter { c ->
                when (filter) {
                    ConnProtoFilter.ALL -> true
                    ConnProtoFilter.TCP -> c.network.equals("tcp", ignoreCase = true)
                    ConnProtoFilter.UDP -> c.network.equals("udp", ignoreCase = true)
                    ConnProtoFilter.DNS -> c.destinationPort == "53" || c.destinationPort == "853" ||
                        c.host.contains("dns", ignoreCase = true)
                }
            }
            .sortedByDescending { c ->
                (connRates[c.id]?.totalBytesPerSec ?: 0L) * 1000L + (c.download + c.upload)
            }
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 210.dp, max = 330.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.weight(1f)
            ) {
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
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(ext.danger.copy(alpha = if (ext.isDark) 0.16f else 0.11f))
                        .border(0.9.dp, ext.danger.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                        .tvFocusHighlight(10)
                        .bouncyClickable(pressedScale = 0.94f, onClick = onCutAll)
                        .padding(horizontal = 9.dp, vertical = 7.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = ext.danger,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = stringResource(DesignR.string.opt_qhud_cut_all_fmt, connections.size),
                        style = MaterialTheme.typography.labelSmall,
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
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                items(filtered, key = { it.id }) { c ->
                    val rate = connRates[c.id]
                    QuickConnRow(
                        conn = c,
                        rate = rate,
                        accent = accent,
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
    accent: Color,
    onCut: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val shape = RoundedCornerShape(11.dp)
    val speedText = if (rate != null && rate.totalBytesPerSec > 0L) {
        "↓${rate.downBytesPerSec.trafficDownload()}/s"
    } else {
        conn.download.trafficDownload()
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(ext.recessedSurface.copy(alpha = if (ext.isDark) 0.90f else 0.74f))
            .border(0.8.dp, ext.cardBorder, shape)
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = conn.displayTarget,
                style = HudMonoTextStyle.copy(fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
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
            style = HudMonoTextStyle.copy(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold),
            color = if (rate != null && rate.totalBytesPerSec > 0L) accent else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(ext.cardSurface)
                .border(0.8.dp, ext.cardBorder, CircleShape)
                .tvFocusHighlight(13)
                .bouncyClickable(pressedScale = 0.90f, onClick = onCut)
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@Composable
private fun QuickHudLogsPane(
    messages: List<LogMessage>,
    paused: Boolean,
    recOn: Boolean,
    accent: Color,
    onToggleRec: () -> Unit,
    onTogglePause: () -> Unit,
    onCopy: () -> Unit,
    onClear: () -> Unit,
    onFullscreen: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val listState = rememberLazyListState()
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    LaunchedEffect(messages.size, paused) {
        if (!paused && messages.isNotEmpty()) {
            runCatching { listState.scrollToItem(messages.lastIndex) }
        }
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 210.dp, max = 330.dp)
    ) {
        // Log operations action bar
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
        ) {
            val recColor = if (recOn) ext.success else accent
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(recColor.copy(alpha = if (ext.isDark) 0.16f else 0.12f))
                    .border(0.9.dp, recColor.copy(alpha = 0.45f), RoundedCornerShape(9.dp))
                    .tvFocusHighlight(9)
                    .bouncyClickable(pressedScale = 0.94f, onClick = onToggleRec)
                    .padding(horizontal = 9.dp, vertical = 6.dp)
            ) {
                Text(
                    text = stringResource(if (recOn) DesignR.string.opt_qhud_rec_on else DesignR.string.opt_qhud_rec_off),
                    style = HudMonoTextStyle.copy(fontSize = 10.5.sp, fontWeight = FontWeight.Bold),
                    color = recColor,
                )
            }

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

        // Embedded dark syntax-highlighted mini terminal
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(13.dp))
                .background(ext.terminalBg)
                .border(0.9.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(13.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            if (messages.isEmpty()) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Text(
                        text = stringResource(DesignR.string.opt_qhud_log_empty),
                        style = HudMonoTextStyle.copy(fontSize = 11.sp),
                        color = Color(0xFF94A3B8),
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(messages) { msg ->
                        val lvlColor = when (msg.level) {
                            LogMessage.Level.Error -> Color(0xFFFB7185)
                            LogMessage.Level.Warning -> Color(0xFFFBBF24)
                            LogMessage.Level.Debug -> Color(0xFF94A3B8)
                            else -> Color(0xFF38BDF8)
                        }
                        val ts = remember(msg.time) { timeFmt.format(msg.time ?: Date()) }
                        Text(
                            text = buildAnnotatedString {
                                pushStyle(SpanStyle(color = Color(0xFF64748B)))
                                append(ts)
                                append(" ")
                                pop()
                                pushStyle(SpanStyle(color = lvlColor, fontWeight = FontWeight.Bold))
                                append(msg.level.name.take(3).uppercase())
                                append(" ")
                                pop()
                                append(highlightQuickLog(msg.message))
                            },
                            style = HudMonoTextStyle.copy(fontSize = 10.5.sp, lineHeight = 15.sp),
                            color = Color(0xFFE2E8F0),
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
    onClick: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(ext.recessedSurface)
            .border(0.8.dp, ext.cardBorder, RoundedCornerShape(9.dp))
            .tvFocusHighlight(9)
            .bouncyClickable(pressedScale = 0.94f, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(13.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun QuickHudShortcutsPane(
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
    val ext = LocalCmfaColors.current

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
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
            horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                icon = Icons.Rounded.Shield,
                title = stringResource(DesignR.string.opt_qhud_sc_diag_title),
                subtitle = stringResource(DesignR.string.opt_qhud_sc_diag_sub),
                tint = accent,
                enabled = true,
                onClick = onOpenDiagnostics,
                modifier = Modifier.weight(1f)
            )
        }

        // Bottom Full Dashboard Strip
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            accent.copy(alpha = if (ext.isDark) 0.18f else 0.12f),
                            ext.accentViolet.copy(alpha = if (ext.isDark) 0.18f else 0.12f)
                        )
                    )
                )
                .border(0.9.dp, accent.copy(alpha = 0.38f), RoundedCornerShape(12.dp))
                .tvFocusHighlight(12)
                .bouncyClickable(pressedScale = 0.97f, onClick = onOpenDashboard)
                .padding(vertical = 10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.SpaceDashboard,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = stringResource(DesignR.string.opt_qhud_open_console),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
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
    val shape = RoundedCornerShape(14.dp)
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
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
            .tvFocusHighlight(14)
            .bouncyClickable(enabled = enabled, pressedScale = 0.96f, onClick = onClick)
            .padding(12.dp)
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
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun highlightQuickLog(raw: String): AnnotatedString = buildAnnotatedString {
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
