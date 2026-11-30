package com.github.kr328.clash

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AltRoute
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.model.ConnectionInfo
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.ForegroundAppTracker
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.Locale

private const val SYSTEM_UNKNOWN_KEY = "System / Unknown"

enum class ConnProtoFilter { ALL, TCP, UDP, DNS }
enum class ConnSortMode { TIME, SPEED, TRAFFIC }

data class ConnRate(
    val upBytesPerSec: Long = 0L,
    val downBytesPerSec: Long = 0L,
) {
    val totalBytesPerSec: Long get() = upBytesPerSec + downBytesPerSec
}

private fun ConnectionInfo.isDnsTraffic(): Boolean {
    return destinationPort == "53" ||
        destinationPort == "853" ||
        type.contains("dns", ignoreCase = true) ||
        host.contains("dns", ignoreCase = true) ||
        displayRule.contains("dns", ignoreCase = true)
}

class ConnectionsActivity : BaseComposeActivity() {

    private val json = Json { ignoreUnknownKeys = true }
    private var connections by mutableStateOf<List<ConnectionInfo>>(emptyList())
    private var connRates by mutableStateOf<Map<String, ConnRate>>(emptyMap())
    private var paused by mutableStateOf(false)
    private var groupByApp by mutableStateOf(true)
    private var protoFilter by mutableStateOf(ConnProtoFilter.ALL)
    private var sortMode by mutableStateOf(ConnSortMode.TIME)
    private var searchQuery by mutableStateOf("")
    private var appLabelCache = mutableStateMapOf<String, String>()
    private var appIconCache = mutableStateMapOf<String, ImageBitmap?>()
    private var quickRuleTarget by mutableStateOf<Pair<QuickRuleSeed, String>?>(null)

    private var prevBytesById: Map<String, Pair<Long, Long>> = emptyMap()
    private var prevSampleTimeMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            CmfaTheme {
                ConnectionsScreen(
                    connections = connections,
                    connRates = connRates,
                    appLabels = appLabelCache,
                    appIcons = appIconCache,
                    paused = paused,
                    groupByApp = groupByApp,
                    protoFilter = protoFilter,
                    sortMode = sortMode,
                    searchQuery = searchQuery,
                    clashRunning = clashRunning,
                    onBack = { finish() },
                    onTogglePause = { paused = !paused },
                    onToggleGroupByApp = { groupByApp = !groupByApp },
                    onChangeProtoFilter = { protoFilter = it },
                    onChangeSortMode = { sortMode = it },
                    onSearchChange = { searchQuery = it },
                    onCloseConnection = { id ->
                        launch {
                            runCatching { withClash { closeConnection(id) } }
                            refreshOnce()
                        }
                    },
                    onCloseAppConnections = { ids ->
                        launch {
                            runCatching {
                                withClash {
                                    ids.forEach { closeConnection(it) }
                                }
                            }
                            refreshOnce()
                        }
                    },
                    onCloseAll = {
                        launch {
                            runCatching { withClash { closeAllConnections() } }
                            refreshOnce()
                        }
                    },
                    onAddRule = { conn ->
                        val seed = QuickRuleSeed.fromConnection(conn)
                        if (seed.hasAnyTarget) {
                            quickRuleTarget = seed to conn.id
                        }
                    },
                    onOpenRules = {
                        startActivity(RulesActivity::class.intent)
                    }
                )

                quickRuleTarget?.let { (seed, connId) ->
                    QuickRuleAddDialog(
                        seed = seed,
                        showJumpToRules = true,
                        onDismiss = { quickRuleTarget = null },
                        onRuleAdded = {
                            launch {
                                runCatching { withClash { closeConnection(connId) } }
                                refreshOnce()
                            }
                        }
                    )
                }
            }
        }

        launch {
            while (isActive) {
                if (isActivityStarted && !paused) {
                    val runningNow = clashRunning || withContext(Dispatchers.IO) {
                        com.github.kr328.clash.remote.StatusClient(this@ConnectionsActivity)
                            .queryRunningAndProfile()?.first == true
                    }.also { ok ->
                        if (ok) com.github.kr328.clash.remote.Remote.broadcasts.clashRunning = true
                    }
                    if (runningNow) {
                        refreshOnce()
                    } else if (connections.isNotEmpty()) {
                        connections = emptyList()
                        connRates = emptyMap()
                    }
                }
                delay(1200)
            }
        }
    }

    private suspend fun refreshOnce() {
        val nowMs = System.currentTimeMillis()
        val raw = runCatching { withClash { queryConnectionsJson() } }
            .onFailure { com.github.kr328.clash.common.log.Log.w("queryConnectionsJson failed: ${it.message}") }
            .getOrNull() ?: return
        val prevSnapshot = prevBytesById
        val prevTime = prevSampleTimeMs

        val (list, newRates, nextPrevBytes) = withContext(Dispatchers.Default) {
            val decoded = runCatching {
                json.decodeFromString(ListSerializer(ConnectionInfo.serializer()), raw)
            }.getOrNull() ?: return@withContext null

            val dtSec = ((nowMs - prevTime).coerceAtLeast(250L)) / 1000.0
            val rates = if (prevTime > 0L) {
                decoded.associate { c ->
                    val prev = prevSnapshot[c.id]
                    if (prev != null) {
                        val dUp = ((c.upload - prev.first).coerceAtLeast(0L) / dtSec).toLong()
                        val dDown = ((c.download - prev.second).coerceAtLeast(0L) / dtSec).toLong()
                        c.id to ConnRate(dUp, dDown)
                    } else {
                        c.id to ConnRate()
                    }
                }
            } else {
                emptyMap()
            }
            val nextBytes = decoded.associate { it.id to (it.upload to it.download) }
            Triple(decoded, rates, nextBytes)
        } ?: return

        prevBytesById = nextPrevBytes
        prevSampleTimeMs = nowMs
        connRates = newRates

        val unknownLabel = getString(DesignR.string.opt_conn_system_unknown)
        val missingPkgs = list.map { it.packageKey }.distinct().filter { it !in appLabelCache }
        if (missingPkgs.isNotEmpty()) {
            val resolved = withContext(Dispatchers.IO) {
                missingPkgs.associateWith { pkg ->
                    if (pkg == SYSTEM_UNKNOWN_KEY) {
                        unknownLabel to null
                    } else {
                        val label = ForegroundAppTracker.resolveAppLabel(this@ConnectionsActivity, pkg)
                        val icon = ForegroundAppTracker.resolveAppIcon(this@ConnectionsActivity, pkg)
                        label to icon
                    }
                }
            }
            resolved.forEach { (pkg, pair) ->
                appLabelCache[pkg] = pair.first
                appIconCache[pkg] = pair.second
            }
        }
        connections = list
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConnectionsScreen(
    connections: List<ConnectionInfo>,
    connRates: Map<String, ConnRate>,
    appLabels: Map<String, String>,
    appIcons: Map<String, ImageBitmap?>,
    paused: Boolean,
    groupByApp: Boolean,
    protoFilter: ConnProtoFilter,
    sortMode: ConnSortMode,
    searchQuery: String,
    clashRunning: Boolean,
    onBack: () -> Unit,
    onTogglePause: () -> Unit,
    onToggleGroupByApp: () -> Unit,
    onChangeProtoFilter: (ConnProtoFilter) -> Unit,
    onChangeSortMode: (ConnSortMode) -> Unit,
    onSearchChange: (String) -> Unit,
    onCloseConnection: (String) -> Unit,
    onCloseAppConnections: (List<String>) -> Unit,
    onCloseAll: () -> Unit,
    onAddRule: (ConnectionInfo) -> Unit,
    onOpenRules: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val unknownLabel = stringResource(DesignR.string.opt_conn_system_unknown)
    val speedSortDependency = if (sortMode == ConnSortMode.SPEED) connRates else emptyMap()

    val filtered = remember(connections, searchQuery, appLabels, protoFilter, sortMode, speedSortDependency) {
        val q = searchQuery.trim()
        connections
            .filter { c ->
                val protoOk = when (protoFilter) {
                    ConnProtoFilter.ALL -> true
                    ConnProtoFilter.DNS -> c.isDnsTraffic()
                    ConnProtoFilter.TCP -> c.network.equals("tcp", ignoreCase = true)
                    ConnProtoFilter.UDP -> c.network.equals("udp", ignoreCase = true)
                }
                if (!protoOk) return@filter false
                if (q.isEmpty()) return@filter true
                val label = appLabels[c.packageKey].orEmpty()
                c.displayTarget.contains(q, ignoreCase = true) ||
                    c.packageKey.contains(q, ignoreCase = true) ||
                    label.contains(q, ignoreCase = true) ||
                    c.displayRule.contains(q, ignoreCase = true) ||
                    c.chains.any { it.contains(q, ignoreCase = true) }
            }
            .let { list ->
                when (sortMode) {
                    ConnSortMode.SPEED -> list.sortedWith(
                        compareByDescending<ConnectionInfo> { connRates[it.id]?.totalBytesPerSec ?: 0L }
                            .thenByDescending { it.upload + it.download }
                    )
                    ConnSortMode.TRAFFIC -> list.sortedByDescending { it.upload + it.download }
                    ConnSortMode.TIME -> list.sortedByDescending { it.start }
                }
            }
    }

    val totalUp = remember(filtered) { filtered.sumOf { it.upload } }
    val totalDown = remember(filtered) { filtered.sumOf { it.download } }

    var expandedApps by remember { mutableStateOf<Set<String>>(emptySet()) }
    val firstContentFocus = remember { FocusRequester() }

    HudBackground(active = clashRunning && !paused) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    modifier = Modifier.tvTopBarDownTarget(target = firstContentFocus),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent
                    ),
                    navigationIcon = {
                        IconButton(onClick = onBack, modifier = Modifier.tvFocusHighlight(24)) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(DesignR.string.opt_back)
                            )
                        }
                    },
                    title = {
                        Column {
                            Text(
                                text = stringResource(DesignR.string.opt_connections),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (clashRunning && !paused) {
                                    LivePulseDot(color = ext.accentCyan, dotSize = 5.dp)
                                }
                                Text(
                                    text = stringResource(
                                        DesignR.string.opt_conn_subtitle,
                                        filtered.size,
                                        formatCompactBytes(totalUp),
                                        formatCompactBytes(totalDown)
                                    ),
                                    style = HudMonoTextStyle.copy(fontSize = 10.5.sp),
                                    color = if (clashRunning) ext.accentCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = onOpenRules,
                            modifier = Modifier
                                .size(38.dp)
                                .tvFocusHighlight(19)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.AltRoute,
                                contentDescription = stringResource(DesignR.string.opt_rules_title),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(
                            onClick = onTogglePause,
                            modifier = Modifier
                                .size(38.dp)
                                .tvFocusHighlight(19)
                        ) {
                            Icon(
                                imageVector = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                contentDescription = stringResource(
                                    if (paused) DesignR.string.opt_conn_resume else DesignR.string.opt_conn_pause
                                ),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(
                            onClick = onCloseAll,
                            enabled = connections.isNotEmpty(),
                            modifier = Modifier
                                .size(38.dp)
                                .tvFocusHighlight(19)
                        ) {
                            Icon(
                                Icons.Rounded.DeleteSweep,
                                contentDescription = stringResource(DesignR.string.opt_conn_close_all),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                )
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Console-style Protocol Quick Filter Bar: ALL | TCP | UDP | DNS
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(ext.recessedSurface)
                            .border(0.8.dp, ext.cardBorder, RoundedCornerShape(10.dp))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        ConnProtoFilter.entries.forEachIndexed { idx, filter ->
                            val selected = protoFilter == filter
                            val segBg by animateColorAsState(
                                targetValue = if (selected) ext.cardSurfaceElevated else Color.Transparent,
                                label = "protoSegBg"
                            )
                            val segFg by animateColorAsState(
                                targetValue = if (selected) {
                                    if (ext.isDark) ext.accentCyan else MaterialTheme.colorScheme.primary
                                } else MaterialTheme.colorScheme.onSurfaceVariant,
                                label = "protoSegFg"
                            )
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .then(if (idx == 0) Modifier.focusRequester(firstContentFocus) else Modifier)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(segBg)
                                    .then(
                                        if (selected) Modifier.border(
                                            0.8.dp,
                                            ext.accentCyan.copy(alpha = 0.45f),
                                            RoundedCornerShape(7.dp)
                                        ) else Modifier
                                    )
                                    .tvFocusHighlight(7)
                                    .bouncyClickable(pressedScale = 0.94f) { onChangeProtoFilter(filter) }
                                    .padding(vertical = 6.dp)
                            ) {
                                Text(
                                    text = filter.name,
                                    style = HudMonoTextStyle.copy(
                                        fontSize = 11.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        letterSpacing = 0.8.sp
                                    ),
                                    color = segFg,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }

                    HudSearchBar(
                        value = searchQuery,
                        onValueChange = onSearchChange,
                        placeholder = stringResource(DesignR.string.opt_conn_search_hint),
                        clearDescription = stringResource(DesignR.string.opt_clear)
                    )

                    // View Mode + Sort Selector Row
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        HudFilterPill(
                            label = stringResource(DesignR.string.opt_conn_by_app),
                            selected = groupByApp,
                            onClick = { if (!groupByApp) onToggleGroupByApp() },
                            leadingIcon = Icons.Rounded.Apps,
                            accentColor = ext.accentCyan
                        )
                        HudFilterPill(
                            label = stringResource(DesignR.string.opt_conn_all),
                            selected = !groupByApp,
                            onClick = { if (groupByApp) onToggleGroupByApp() },
                            leadingIcon = Icons.AutoMirrored.Rounded.ViewList,
                            accentColor = ext.accentViolet
                        )

                        Box(
                            modifier = Modifier
                                .padding(horizontal = 2.dp)
                                .width(1.dp)
                                .height(18.dp)
                                .background(ext.cardBorder)
                        )

                        listOf(
                            ConnSortMode.TIME to stringResource(DesignR.string.opt_conn_sort_time),
                            ConnSortMode.SPEED to stringResource(DesignR.string.opt_conn_sort_speed),
                            ConnSortMode.TRAFFIC to stringResource(DesignR.string.opt_conn_sort_traffic),
                        ).forEach { (mode, label) ->
                            HudFilterPill(
                                label = label,
                                selected = sortMode == mode,
                                onClick = { onChangeSortMode(mode) },
                                accentColor = ext.accentCyan
                            )
                        }
                    }
                }

                if (!clashRunning) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = stringResource(DesignR.string.opt_conn_not_running),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else if (filtered.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = stringResource(DesignR.string.opt_conn_empty),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else if (groupByApp) {
                    val grouped = remember(filtered, sortMode, speedSortDependency) {
                        filtered.groupBy { it.packageKey }
                            .entries
                            .let { entries ->
                                when (sortMode) {
                                    ConnSortMode.SPEED -> entries.sortedByDescending { entry ->
                                        entry.value.sumOf { connRates[it.id]?.totalBytesPerSec ?: 0L }
                                    }
                                    ConnSortMode.TIME -> entries.sortedByDescending { entry ->
                                        entry.value.maxOfOrNull { it.start } ?: 0L
                                    }
                                    ConnSortMode.TRAFFIC -> entries.sortedByDescending { entry ->
                                        entry.value.sumOf { it.upload + it.download }
                                    }
                                }
                            }
                    }
                    val maxAppTraffic = remember(grouped) {
                        grouped.maxOfOrNull { entry -> entry.value.sumOf { it.upload + it.download } }
                            ?.coerceAtLeast(1L) ?: 1L
                    }

                    LazyColumn(
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(grouped, key = { it.key }) { (pkg, itemsForApp) ->
                            val isExpanded = pkg in expandedApps
                            val appLabel = appLabels[pkg] ?: if (pkg == SYSTEM_UNKNOWN_KEY) unknownLabel else pkg
                            val appIcon = appIcons[pkg]
                            val displayPkg = if (pkg == SYSTEM_UNKNOWN_KEY) null else pkg
                            val appUp = itemsForApp.sumOf { it.upload }
                            val appDown = itemsForApp.sumOf { it.download }
                            val appSpeed = itemsForApp.sumOf { connRates[it.id]?.totalBytesPerSec ?: 0L }
                            val appTotal = appUp + appDown

                            val chevronRotation by animateFloatAsState(
                                targetValue = if (isExpanded) 180f else 0f,
                                animationSpec = spring(stiffness = Spring.StiffnessMedium),
                                label = "connChevron"
                            )

                            HudGlassSurface(
                                cornerRadius = 14.dp,
                                highlighted = isExpanded,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .tvFocusHighlight(14)
                            ) {
                                Column {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .bouncyClickable(pressedScale = 0.98f) {
                                                    expandedApps = if (isExpanded) expandedApps - pkg else expandedApps + pkg
                                                }
                                        ) {
                                            AppIdentityIcon(icon = appIcon)

                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(2.dp)
                                            ) {
                                                Text(
                                                    text = appLabel,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                if (displayPkg != null && displayPkg != appLabel) {
                                                    Text(
                                                        text = displayPkg,
                                                        style = HudMonoTextStyle.copy(fontSize = 10.sp),
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Text(
                                                        text = stringResource(DesignR.string.opt_conn_count, itemsForApp.size),
                                                        style = HudMonoTextStyle.copy(fontSize = 10.5.sp),
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                    Text(
                                                        text = "↑${formatCompactBytes(appUp)}",
                                                        style = HudMonoTextStyle.copy(fontSize = 10.5.sp, fontWeight = FontWeight.Medium),
                                                        color = ext.accentCyan
                                                    )
                                                    Text(
                                                        text = "↓${formatCompactBytes(appDown)}",
                                                        style = HudMonoTextStyle.copy(fontSize = 10.5.sp, fontWeight = FontWeight.Medium),
                                                        color = ext.accentViolet
                                                    )
                                                    if (appSpeed > 0L) {
                                                        Text(
                                                            text = "${formatCompactBytes(appSpeed)}/s",
                                                            style = HudMonoTextStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                                                            color = ext.success
                                                        )
                                                    }
                                                }
                                            }
                                            SubtleCloseButton(
                                                onClick = { onCloseAppConnections(itemsForApp.map { it.id }) },
                                                contentDescription = stringResource(DesignR.string.opt_conn_close_all)
                                            )
                                            Icon(
                                                imageVector = Icons.Rounded.ExpandMore,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier
                                                    .size(20.dp)
                                                    .graphicsLayer { rotationZ = chevronRotation }
                                            )
                                        }

                                        AnimatedVisibility(
                                            visible = isExpanded,
                                            enter = expandVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
                                            exit = shrinkVertically(spring(stiffness = Spring.StiffnessMedium)) + fadeOut()
                                        ) {
                                            Column {
                                                HorizontalDivider(
                                                    modifier = Modifier.padding(vertical = 8.dp),
                                                    color = ext.cardBorder
                                                )
                                                itemsForApp.forEach { conn ->
                                                    ConnectionRowItem(
                                                        conn = conn,
                                                        rate = connRates[conn.id],
                                                        appLabel = null,
                                                        onAddRule = { onAddRule(conn) },
                                                        onClose = { onCloseConnection(conn.id) }
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    DualTrafficMicroBar(
                                        upload = appUp,
                                        download = appDown,
                                        maxReference = maxAppTraffic,
                                        visible = appTotal > 0L
                                    )
                                }
                            }
                        }
                    }
                } else {
                    val maxConnTraffic = remember(filtered) {
                        filtered.maxOfOrNull { it.upload + it.download }?.coerceAtLeast(1L) ?: 1L
                    }
                    LazyColumn(
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(filtered, key = { it.id }) { conn ->
                            val label = appLabels[conn.packageKey]
                                ?: if (conn.packageKey == SYSTEM_UNKNOWN_KEY) unknownLabel else conn.packageKey
                            val icon = appIcons[conn.packageKey]
                            HudGlassSurface(
                                cornerRadius = 12.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .tvFocusHighlight(12)
                            ) {
                                Column {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.padding(10.dp)
                                    ) {
                                        AppIdentityIcon(icon = icon, size = 30.dp)
                                        Box(modifier = Modifier.weight(1f)) {
                                            ConnectionRowItem(
                                                conn = conn,
                                                rate = connRates[conn.id],
                                                appLabel = label,
                                                onAddRule = { onAddRule(conn) },
                                                onClose = { onCloseConnection(conn.id) }
                                            )
                                        }
                                    }
                                    DualTrafficMicroBar(
                                        upload = conn.upload,
                                        download = conn.download,
                                        maxReference = maxConnTraffic,
                                        visible = (conn.upload + conn.download) > 0L
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubtleCloseButton(
    onClick: () -> Unit,
    contentDescription: String,
) {
    val ext = LocalCmfaColors.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(ext.recessedSurface)
            .border(0.6.dp, ext.cardBorder, CircleShape)
            .tvFocusHighlight(13)
            .bouncyClickable(pressedScale = 0.90f, onClick = onClick)
    ) {
        Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = contentDescription,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            modifier = Modifier.size(14.dp)
        )
    }
}

@Composable
private fun AppIdentityIcon(
    icon: ImageBitmap?,
    size: androidx.compose.ui.unit.Dp = 36.dp,
) {
    val ext = LocalCmfaColors.current
    if (icon != null) {
        Image(
            bitmap = icon,
            contentDescription = null,
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(9.dp))
                .border(0.6.dp, ext.cardBorder, RoundedCornerShape(9.dp))
        )
    } else {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(9.dp))
                .background(ext.accentCyan.copy(alpha = if (ext.isDark) 0.14f else 0.10f))
                .border(0.8.dp, ext.accentCyan.copy(alpha = 0.35f), RoundedCornerShape(9.dp))
        ) {
            Icon(
                imageVector = Icons.Rounded.Memory,
                contentDescription = null,
                tint = ext.accentCyan,
                modifier = Modifier.size(size * 0.56f)
            )
        }
    }
}

@Composable
private fun DualTrafficMicroBar(
    upload: Long,
    download: Long,
    maxReference: Long,
    visible: Boolean,
) {
    val ext = LocalCmfaColors.current
    val total = upload + download
    val totalFraction = (total.toFloat() / maxReference.coerceAtLeast(1L).toFloat()).coerceIn(0.03f, 1f)
    val upPart = if (total > 0L) (upload.toFloat() / total.toFloat()) * totalFraction else 0f
    val downPart = if (total > 0L) (download.toFloat() / total.toFloat()) * totalFraction else 0f

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(2.5.dp)
            .background(ext.recessedSurface.copy(alpha = 0.65f))
    ) {
        if (visible && total > 0L) {
            Row(modifier = Modifier.fillMaxSize()) {
                if (upPart > 0.005f) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(upPart)
                            .background(ext.accentCyan)
                    )
                }
                if (downPart > 0.005f) {
                    val remainingWidthFraction = (downPart / (1f - upPart).coerceAtLeast(0.01f)).coerceIn(0f, 1f)
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(remainingWidthFraction)
                            .background(ext.accentViolet)
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectionRowItem(
    conn: ConnectionInfo,
    rate: ConnRate?,
    appLabel: String?,
    onAddRule: () -> Unit,
    onClose: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val rulePrefix = stringResource(DesignR.string.opt_conn_rule_prefix)
    val badgeText = if (conn.isDnsTraffic()) "DNS" else conn.network.ifBlank { "TCP" }
    val badgeAccent = if (badgeText == "DNS") ext.success else ext.accentCyan

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .tvFocusHighlight(8)
            .bouncyClickable(pressedScale = 0.985f, onClick = onAddRule)
            .padding(vertical = 3.dp, horizontal = 2.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                HudTechBadge(
                    text = badgeText,
                    accent = badgeAccent
                )
                Text(
                    text = conn.displayTarget,
                    style = HudMonoTextStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!appLabel.isNullOrBlank()) {
                    Text(
                        text = appLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
                Text(
                    text = "↑${formatCompactBytes(conn.upload)}",
                    style = HudMonoTextStyle.copy(fontSize = 10.5.sp),
                    color = ext.accentCyan,
                    maxLines = 1,
                    softWrap = false
                )
                Text(
                    text = "↓${formatCompactBytes(conn.download)}",
                    style = HudMonoTextStyle.copy(fontSize = 10.5.sp),
                    color = ext.accentViolet,
                    maxLines = 1,
                    softWrap = false
                )
                if (rate != null && rate.totalBytesPerSec > 0L) {
                    Text(
                        text = "${formatCompactBytes(rate.totalBytesPerSec)}/s",
                        style = HudMonoTextStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                        color = ext.success,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            Text(
                text = "$rulePrefix: ${conn.displayRule} → ${conn.chains.reversed().joinToString(" → ").ifBlank { conn.outboundNode }}",
                style = HudMonoTextStyle.copy(fontSize = 10.5.sp),
                color = ext.accentViolet,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(ext.accentCyan.copy(alpha = if (ext.isDark) 0.14f else 0.10f))
                .border(0.6.dp, ext.accentCyan.copy(alpha = 0.35f), CircleShape)
                .tvFocusHighlight(13)
                .bouncyClickable(pressedScale = 0.90f, onClick = onAddRule)
        ) {
            Icon(
                imageVector = Icons.Rounded.AddModerator,
                contentDescription = stringResource(DesignR.string.opt_qr_dialog_title),
                tint = ext.accentCyan,
                modifier = Modifier.size(13.5.dp)
            )
        }
        SubtleCloseButton(
            onClick = onClose,
            contentDescription = stringResource(DesignR.string.opt_conn_close_all)
        )
    }
}

private fun formatCompactBytes(bytes: Long): String {
    return when {
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2fGB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1fMB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1fKB", bytes / 1024.0)
        else -> "${bytes}B"
    }
}
