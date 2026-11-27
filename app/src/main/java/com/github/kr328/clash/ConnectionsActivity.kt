package com.github.kr328.clash

import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.kr328.clash.core.model.ConnectionInfo
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.CmfaTheme
import com.github.kr328.clash.ui.theme.tvFocusHighlight
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.Locale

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

        // Resolve human-readable app labels for new package names
        val missingPkgs = list.map { it.packageKey }.distinct().filter { it !in appLabelCache }
        if (missingPkgs.isNotEmpty()) {
            val resolved = withContext(Dispatchers.IO) {
                val pm = packageManager
                missingPkgs.associateWith { pkg ->
                    runCatching {
                        val ai = pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
                        pm.getApplicationLabel(ai).toString()
                    }.getOrDefault(pkg)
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

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text("Connections / 实时连接", fontWeight = FontWeight.Bold)
                        Text(
                            text = "${filtered.size} active • ↑ ${formatBytes(totalUp)}  ↓ ${formatBytes(totalDown)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onTogglePause) {
                        Icon(
                            imageVector = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            contentDescription = if (paused) "Resume" else "Pause"
                        )
                    }
                    IconButton(onClick = onCloseAll, enabled = connections.isNotEmpty()) {
                        Icon(Icons.Rounded.DeleteSweep, contentDescription = "Close All")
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
            // Search & Group toggle row
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    placeholder = { Text("Filter by host, app, rule, or node...") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { onSearchChange("") }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = groupByApp,
                        onClick = { if (!groupByApp) onToggleGroupByApp() },
                        label = { Text("By App / 按应用聚合") },
                        leadingIcon = { Icon(Icons.Rounded.Apps, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                    FilterChip(
                        selected = !groupByApp,
                        onClick = { if (groupByApp) onToggleGroupByApp() },
                        label = { Text("All / 全部连接") },
                        leadingIcon = { Icon(Icons.Rounded.ViewList, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                }
            }

            if (!clashRunning) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Clash core is not running / 核心未运行",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else if (filtered.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "No active connections / 暂无活跃连接",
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
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(grouped, key = { it.key }) { (pkg, itemsForApp) ->
                        val isExpanded = pkg in expandedApps
                        val appLabel = appLabels[pkg] ?: pkg
                        val appUp = itemsForApp.sumOf { it.upload }
                        val appDown = itemsForApp.sumOf { it.download }

                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .tvFocusHighlight(16)
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            expandedApps = if (isExpanded) expandedApps - pkg else expandedApps + pkg
                                        }
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = appLabel,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "$pkg • ${itemsForApp.size} conn • ↑${formatBytes(appUp)} ↓${formatBytes(appDown)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(onClick = { onCloseAppConnections(itemsForApp.map { it.id }) }) {
                                        Icon(Icons.Rounded.Close, contentDescription = "Close App Connections")
                                    }
                                    Icon(
                                        imageVector = if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                        contentDescription = null
                                    )
                                }

                                if (isExpanded) {
                                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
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
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(filtered, key = { it.id }) { conn ->
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .tvFocusHighlight(14)
                        ) {
                            Box(modifier = Modifier.padding(12.dp)) {
                                ConnectionRowItem(
                                    conn = conn,
                                    appLabel = appLabels[conn.packageKey] ?: conn.packageKey,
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
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                    if (!appLabel.isNullOrBlank()) append(" • $appLabel")
                    append(" • ↑${formatBytes(conn.upload)} ↓${formatBytes(conn.download)}")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "Rule: ${conn.displayRule}  →  ${conn.chains.reversed().joinToString(" → ").ifBlank { conn.outboundNode }}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
            Icon(
                imageVector = Icons.Rounded.Cancel,
                contentDescription = "Close connection",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

private fun formatBytes(bytes: Long): String {
    return when {
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GiB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MiB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KiB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
