package com.github.kr328.clash

import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.kr328.clash.core.model.ConnectionInfo
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.CmfaTheme
import com.github.kr328.clash.ui.theme.LocalCmfaColors
import com.github.kr328.clash.ui.theme.bouncyClickable
import com.github.kr328.clash.ui.theme.cmfaCardBorder
import com.github.kr328.clash.ui.theme.pressScale
import com.github.kr328.clash.ui.theme.tvDpadEscapeField
import com.github.kr328.clash.ui.theme.tvFocusHighlight
import com.github.kr328.clash.ui.theme.tvTopBarDownTarget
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

class ConnectionsActivity : BaseComposeActivity() {

    private val json = Json { ignoreUnknownKeys = true }
    private var connections by mutableStateOf<List<ConnectionInfo>>(emptyList())
    private var paused by mutableStateOf(false)
    private var groupByApp by mutableStateOf(true)
    private var searchQuery by mutableStateOf("")
    private var appLabelCache = mutableStateMapOf<String, String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            CmfaTheme {
                ConnectionsScreen(
                    connections = connections,
                    appLabels = appLabelCache,
                    paused = paused,
                    groupByApp = groupByApp,
                    searchQuery = searchQuery,
                    clashRunning = clashRunning,
                    onBack = { finish() },
                    onTogglePause = { paused = !paused },
                    onToggleGroupByApp = { groupByApp = !groupByApp },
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
                    }
                )
            }
        }

        launch {
            while (isActive) {
                if (!paused && clashRunning) {
                    refreshOnce()
                }
                delay(1200)
            }
        }
    }

    private suspend fun refreshOnce() {
        val list = runCatching {
            val raw = withClash { queryConnectionsJson() }
            json.decodeFromString(ListSerializer(ConnectionInfo.serializer()), raw)
        }.getOrDefault(emptyList())

        val unknownLabel = getString(DesignR.string.opt_conn_system_unknown)
        val missingPkgs = list.map { it.packageKey }.distinct().filter { it !in appLabelCache }
        if (missingPkgs.isNotEmpty()) {
            val resolved = withContext(Dispatchers.IO) {
                val pm = packageManager
                missingPkgs.associateWith { pkg ->
                    if (pkg == SYSTEM_UNKNOWN_KEY) {
                        unknownLabel
                    } else {
                        runCatching {
                            val ai = pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
                            pm.getApplicationLabel(ai).toString()
                        }.getOrDefault(pkg)
                    }
                }
            }
            appLabelCache.putAll(resolved)
        }
        connections = list.sortedByDescending { it.start }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConnectionsScreen(
    connections: List<ConnectionInfo>,
    appLabels: Map<String, String>,
    paused: Boolean,
    groupByApp: Boolean,
    searchQuery: String,
    clashRunning: Boolean,
    onBack: () -> Unit,
    onTogglePause: () -> Unit,
    onToggleGroupByApp: () -> Unit,
    onSearchChange: (String) -> Unit,
    onCloseConnection: (String) -> Unit,
    onCloseAppConnections: (List<String>) -> Unit,
    onCloseAll: () -> Unit,
) {
    val unknownLabel = stringResource(DesignR.string.opt_conn_system_unknown)
    val filtered = remember(connections, searchQuery, appLabels) {
        val q = searchQuery.trim()
        if (q.isEmpty()) connections
        else connections.filter { c ->
            val label = appLabels[c.packageKey].orEmpty()
            c.displayTarget.contains(q, ignoreCase = true) ||
                c.packageKey.contains(q, ignoreCase = true) ||
                label.contains(q, ignoreCase = true) ||
                c.displayRule.contains(q, ignoreCase = true) ||
                c.chains.any { it.contains(q, ignoreCase = true) }
        }
    }

    val totalUp = remember(filtered) { filtered.sumOf { it.upload } }
    val totalDown = remember(filtered) { filtered.sumOf { it.download } }

    var expandedApps by remember { mutableStateOf<Set<String>>(emptySet()) }
    val firstContentFocus = remember { FocusRequester() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                modifier = Modifier.tvTopBarDownTarget(target = firstContentFocus),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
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
                        Text(
                            text = stringResource(
                                DesignR.string.opt_conn_subtitle,
                                filtered.size,
                                formatCompactBytes(totalUp),
                                formatCompactBytes(totalDown)
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onTogglePause, modifier = Modifier.tvFocusHighlight(24)) {
                        Icon(
                            imageVector = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            contentDescription = stringResource(
                                if (paused) DesignR.string.opt_conn_resume else DesignR.string.opt_conn_pause
                            )
                        )
                    }
                    IconButton(
                        onClick = onCloseAll,
                        enabled = connections.isNotEmpty(),
                        modifier = Modifier.tvFocusHighlight(24)
                    ) {
                        Icon(
                            Icons.Rounded.DeleteSweep,
                            contentDescription = stringResource(DesignR.string.opt_conn_close_all)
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
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    placeholder = {
                        Text(
                            text = stringResource(DesignR.string.opt_conn_search_hint),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { onSearchChange("") }) {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = stringResource(DesignR.string.opt_clear)
                                )
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvDpadEscapeField()
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    val byAppInt = remember { MutableInteractionSource() }
                    FilterChip(
                        selected = groupByApp,
                        onClick = { if (!groupByApp) onToggleGroupByApp() },
                        interactionSource = byAppInt,
                        modifier = Modifier
                            .focusRequester(firstContentFocus)
                            .pressScale(byAppInt, 0.94f)
                            .tvFocusHighlight(10),
                        label = {
                            Text(
                                text = stringResource(DesignR.string.opt_conn_by_app),
                                maxLines = 1,
                                softWrap = false
                            )
                        },
                        leadingIcon = {
                            Icon(Icons.Rounded.Apps, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                    )
                    val allInt = remember { MutableInteractionSource() }
                    FilterChip(
                        selected = !groupByApp,
                        onClick = { if (groupByApp) onToggleGroupByApp() },
                        interactionSource = allInt,
                        modifier = Modifier.pressScale(allInt, 0.94f),
                        label = {
                            Text(
                                text = stringResource(DesignR.string.opt_conn_all),
                                maxLines = 1,
                                softWrap = false
                            )
                        },
                        leadingIcon = {
                            Icon(
                                Icons.AutoMirrored.Rounded.ViewList,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    )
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
                val grouped = remember(filtered) {
                    filtered.groupBy { it.packageKey }
                        .entries
                        .sortedByDescending { entry -> entry.value.sumOf { it.upload + it.download } }
                }
                LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(grouped, key = { it.key }) { (pkg, itemsForApp) ->
                        val isExpanded = pkg in expandedApps
                        val appLabel = appLabels[pkg] ?: if (pkg == SYSTEM_UNKNOWN_KEY) unknownLabel else pkg
                        val displayPkg = if (pkg == SYSTEM_UNKNOWN_KEY) null else pkg
                        val appUp = itemsForApp.sumOf { it.upload }
                        val appDown = itemsForApp.sumOf { it.download }

                        val chevronRotation by animateFloatAsState(
                            targetValue = if (isExpanded) 180f else 0f,
                            animationSpec = spring(stiffness = Spring.StiffnessMedium),
                            label = "connChevron"
                        )

                        Card(
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = LocalCmfaColors.current.cardSurface
                            ),
                            border = cmfaCardBorder(),
                            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .tvFocusHighlight(18)
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .bouncyClickable(pressedScale = 0.98f) {
                                            expandedApps = if (isExpanded) expandedApps - pkg else expandedApps + pkg
                                        }
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = appLabel,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (displayPkg != null && displayPkg != appLabel) {
                                            Text(
                                                text = displayPkg,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Text(
                                            text = "${stringResource(DesignR.string.opt_conn_count, itemsForApp.size)} · ↑ ${formatCompactBytes(appUp)}  ↓ ${formatCompactBytes(appDown)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(onClick = { onCloseAppConnections(itemsForApp.map { it.id }) }) {
                                        Icon(
                                            Icons.Rounded.Close,
                                            contentDescription = stringResource(DesignR.string.opt_conn_close_all),
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Rounded.ExpandMore,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.graphicsLayer { rotationZ = chevronRotation }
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
                                            color = LocalCmfaColors.current.cardBorder
                                        )
                                        itemsForApp.forEach { conn ->
                                            ConnectionRowItem(
                                                conn = conn,
                                                appLabel = null,
                                                onClose = { onCloseConnection(conn.id) }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(filtered, key = { it.id }) { conn ->
                        val label = appLabels[conn.packageKey]
                            ?: if (conn.packageKey == SYSTEM_UNKNOWN_KEY) unknownLabel else conn.packageKey
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = LocalCmfaColors.current.cardSurface
                            ),
                            border = cmfaCardBorder(),
                            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .tvFocusHighlight(16)
                        ) {
                            Box(modifier = Modifier.padding(12.dp)) {
                                ConnectionRowItem(
                                    conn = conn,
                                    appLabel = label,
                                    onClose = { onCloseConnection(conn.id) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionRowItem(
    conn: ConnectionInfo,
    appLabel: String?,
    onClose: () -> Unit,
) {
    val rulePrefix = stringResource(DesignR.string.opt_conn_rule_prefix)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = conn.displayTarget,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = buildString {
                    append(conn.network.uppercase(Locale.US))
                    if (!appLabel.isNullOrBlank()) append(" · $appLabel")
                    append(" · ↑ ${formatCompactBytes(conn.upload)}  ↓ ${formatCompactBytes(conn.download)}")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "$rulePrefix: ${conn.displayRule} → ${conn.chains.reversed().joinToString(" → ").ifBlank { conn.outboundNode }}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
            Icon(
                imageVector = Icons.Rounded.Cancel,
                contentDescription = stringResource(DesignR.string.opt_conn_close_all),
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

private fun formatCompactBytes(bytes: Long): String {
    return when {
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
