package com.github.kr328.clash

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.core.model.ProxyGroup
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.CmfaTheme
import com.github.kr328.clash.ui.theme.tvFocusHighlight
import com.github.kr328.clash.util.RemoteInputController
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.launch

class ProxyActivity : BaseComposeActivity() {

    private var groupNames by mutableStateOf<List<String>>(emptyList())
    private var selectedTabIndex by mutableIntStateOf(0)
    private var groupsData by mutableStateOf<Map<String, ProxyGroup>>(emptyMap())
    private var searchQuery by mutableStateOf("")
    private var sortMode by mutableStateOf(ProxySort.Default)
    private var hideTimeout by mutableStateOf(false)
    private var favorites by mutableStateOf<Set<String>>(emptySet())
    private var testingGroup by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sortMode = uiStore.proxySort
        hideTimeout = uiStore.proxyHideTimeout
        favorites = uiStore.proxyFavorites

        setContent {
            CmfaTheme {
                ProxyManagerScreen(
                    groupNames = groupNames,
                    selectedTabIndex = selectedTabIndex,
                    groupsData = groupsData,
                    searchQuery = searchQuery,
                    sortMode = sortMode,
                    hideTimeout = hideTimeout,
                    favorites = favorites,
                    testingGroup = testingGroup,
                    onBack = { finish() },
                    onSelectTab = { idx ->
                        selectedTabIndex = idx
                        groupNames.getOrNull(idx)?.let {
                            uiStore.proxyLastGroup = it
                            reloadGroup(it)
                        }
                    },
                    onSearchChange = { searchQuery = it },
                    onChangeSort = { newSort ->
                        sortMode = newSort
                        uiStore.proxySort = newSort
                        reloadAllGroups()
                    },
                    onToggleHideTimeout = {
                        hideTimeout = !hideTimeout
                        uiStore.proxyHideTimeout = hideTimeout
                    },
                    onToggleFavorite = { nodeName ->
                        val next = favorites.toMutableSet()
                        if (!next.add(nodeName)) next.remove(nodeName)
                        favorites = next
                        uiStore.proxyFavorites = next
                    },
                    onSelectProxy = { groupName, proxyName ->
                        selectProxy(groupName, proxyName)
                    },
                    onClearFixedPin = { groupName ->
                        selectProxy(groupName, "")
                    },
                    onRunUrlTest = { groupName ->
                        runUrlTest(groupName)
                    },
                    onOpenRemote = {
                        launch {
                            RemoteInputController.showRemoteConsole(
                                activity = this@ProxyActivity,
                                initialTab = "proxies",
                                onStateChanged = { reloadAllGroups() }
                            )
                        }
                    }
                )
            }
        }

        loadGroups()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            groupNames.getOrNull(selectedTabIndex)?.let(::runUrlTest)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onProfileLoaded() {
        loadGroups()
    }

    private fun loadGroups() {
        launch {
            val names = runCatching {
                withClash { queryProxyGroupNames(uiStore.proxyExcludeNotSelectable) }
            }.getOrDefault(emptyList())
            groupNames = names
            val savedIdx = names.indexOf(uiStore.proxyLastGroup).takeIf { it >= 0 } ?: 0
            selectedTabIndex = savedIdx.coerceAtMost((names.size - 1).coerceAtLeast(0))
            reloadAllGroups()
        }
    }

    private fun reloadAllGroups() {
        groupNames.forEach(::reloadGroup)
    }

    private fun reloadGroup(groupName: String) {
        launch {
            val group = runCatching {
                withClash { queryProxyGroup(groupName, sortMode) }
            }.getOrNull() ?: return@launch
            groupsData = groupsData + (groupName to group)
        }
    }

    private fun selectProxy(groupName: String, proxyName: String) {
        launch {
            val ok = runCatching {
                withClash { patchSelector(groupName, proxyName) }
            }.getOrDefault(false)
            if (ok) {
                reloadGroup(groupName)
            }
        }
    }

    private fun runUrlTest(groupName: String) {
        if (testingGroup != null) return
        testingGroup = groupName
        launch {
            try {
                withClash { healthCheck(groupName) }
                reloadGroup(groupName)
            } finally {
                testingGroup = null
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProxyManagerScreen(
    groupNames: List<String>,
    selectedTabIndex: Int,
    groupsData: Map<String, ProxyGroup>,
    searchQuery: String,
    sortMode: ProxySort,
    hideTimeout: Boolean,
    favorites: Set<String>,
    testingGroup: String?,
    onBack: () -> Unit,
    onSelectTab: (Int) -> Unit,
    onSearchChange: (String) -> Unit,
    onChangeSort: (ProxySort) -> Unit,
    onToggleHideTimeout: () -> Unit,
    onToggleFavorite: (String) -> Unit,
    onSelectProxy: (String, String) -> Unit,
    onClearFixedPin: (String) -> Unit,
    onRunUrlTest: (String) -> Unit,
    onOpenRemote: () -> Unit,
) {
    val activeGroupName = groupNames.getOrNull(selectedTabIndex)
    val activeGroup = activeGroupName?.let { groupsData[it] }
    val isWide = LocalConfiguration.current.screenWidthDp >= 640
    val columns = if (isWide) 3 else 2

    val filteredProxies = remember(activeGroup, searchQuery, hideTimeout, favorites) {
        val raw = activeGroup?.proxies.orEmpty()
        val q = searchQuery.trim()
        raw
            .filter { p ->
                val matchesQuery = q.isEmpty() ||
                    p.name.contains(q, ignoreCase = true) ||
                    p.title.contains(q, ignoreCase = true) ||
                    p.type.contains(q, ignoreCase = true)
                val matchesAlive = !hideTimeout || p.delay > 0 || p.isGroup || p.name == activeGroup?.now
                matchesQuery && matchesAlive
            }
            .sortedByDescending { it.name in favorites }
    }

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
                        Text("Proxies / 节点管理", fontWeight = FontWeight.Bold)
                        activeGroup?.let {
                            Text(
                                text = "${it.type} • ${it.now}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onOpenRemote) {
                        Icon(Icons.Rounded.QrCode2, contentDescription = "Remote Control")
                    }
                    if (activeGroupName != null) {
                        IconButton(
                            onClick = { onRunUrlTest(activeGroupName) },
                            enabled = testingGroup == null
                        ) {
                            if (testingGroup == activeGroupName) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(Icons.Rounded.Speed, contentDescription = "URL Test")
                            }
                        }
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
            if (groupNames.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "No proxy groups available (Start core or switch away from Direct mode)",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp)
                    )
                }
                return@Scaffold
            }

            ScrollableTabRow(
                selectedTabIndex = selectedTabIndex.coerceIn(0, (groupNames.size - 1).coerceAtLeast(0)),
                edgePadding = 12.dp
            ) {
                groupNames.forEachIndexed { index, name ->
                    Tab(
                        selected = index == selectedTabIndex,
                        onClick = { onSelectTab(index) },
                        text = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }

            // Search + Sort + Hide Timeout toolbar
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    placeholder = { Text("Search nodes / 搜索节点名称或协议...") },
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
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    listOf(
                        ProxySort.Default to "Default",
                        ProxySort.Delay to "Delay",
                        ProxySort.Title to "Name",
                    ).forEach { (mode, label) ->
                        FilterChip(
                            selected = sortMode == mode,
                            onClick = { onChangeSort(mode) },
                            label = { Text(label) }
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    FilterChip(
                        selected = hideTimeout,
                        onClick = onToggleHideTimeout,
                        label = { Text("Hide Timeout") },
                        leadingIcon = if (hideTimeout) {
                            { Icon(Icons.Rounded.VisibilityOff, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null
                    )
                }

                // URLTest / Fallback manual pin indicator banner
                val isAutoGroup = activeGroup?.type.equals("URLTest", ignoreCase = true) ||
                    activeGroup?.type.equals("Fallback", ignoreCase = true)
                if (activeGroupName != null && isAutoGroup) {
                    val fixedNode = activeGroup?.fixed.orEmpty()
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (fixedNode.isNotBlank()) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (fixedNode.isNotBlank()) {
                                    "Manual Pin / 已临时固定: $fixedNode"
                                } else {
                                    "Auto (${activeGroup?.type}): Tap any node to temporarily pin it"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            if (fixedNode.isNotBlank()) {
                                TextButton(onClick = { onClearFixedPin(activeGroupName) }) {
                                    Text("Restore Auto")
                                }
                            }
                        }
                    }
                }
            }

            val selectable = activeGroup?.type in listOf("Selector", "URLTest", "Fallback")

            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(filteredProxies, key = { it.name }) { proxy ->
                    val isSelected = activeGroup?.now == proxy.name
                    val isFixed = activeGroup?.fixed == proxy.name && proxy.name.isNotBlank()
                    val isFav = proxy.name in favorites

                    ProxyNodeCard(
                        proxy = proxy,
                        isSelected = isSelected,
                        isFixed = isFixed,
                        isFavorite = isFav,
                        selectable = selectable,
                        onSelect = {
                            if (activeGroupName != null && selectable) {
                                onSelectProxy(activeGroupName, proxy.name)
                            }
                        },
                        onToggleFavorite = { onToggleFavorite(proxy.name) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ProxyNodeCard(
    proxy: Proxy,
    isSelected: Boolean,
    isFixed: Boolean,
    isFavorite: Boolean,
    selectable: Boolean,
    onSelect: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    val bgColor = when {
        isSelected -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
    }
    val delayColor = when {
        proxy.delay <= 0 -> MaterialTheme.colorScheme.outline
        proxy.delay < 150 -> Color(0xFF2E7D32)
        proxy.delay < 400 -> Color(0xFFEF6C00)
        else -> MaterialTheme.colorScheme.error
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = bgColor),
        modifier = Modifier
            .fillMaxWidth()
            .tvFocusHighlight(16)
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = selectable, onClick = onSelect)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = proxy.title.ifBlank { proxy.name },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onToggleFavorite,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        contentDescription = "Favorite",
                        tint = if (isFavorite) Color(0xFFFFB300) else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = proxy.subtitle.ifBlank { proxy.type },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (isFixed) {
                        Icon(
                            imageVector = Icons.Rounded.PushPin,
                            contentDescription = "Pinned",
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
                Text(
                    text = if (proxy.delay > 0) "${proxy.delay} ms" else "Timeout",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = delayColor
                )
            }
        }
    }
}
