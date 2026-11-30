package com.github.kr328.clash

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.kr328.clash.common.util.TvDeviceInfo
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.core.model.ProxyGroup
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.DelayTestCombinedHudDialog
import com.github.kr328.clash.ui.delayTestModeShortLabel
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.RemoteInputController
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.launch

private const val MAX_VALID_DELAY = 65535

class ProxyActivity : BaseComposeActivity() {

    private var groupNames by mutableStateOf<List<String>>(emptyList())
    private var selectedTabIndex by mutableIntStateOf(0)
    private var groupsData by mutableStateOf<Map<String, ProxyGroup>>(emptyMap())
    private var searchQuery by mutableStateOf("")
    private var sortMode by mutableStateOf(ProxySort.Default)
    private var hideTimeout by mutableStateOf(false)
    private var favorites by mutableStateOf<Set<String>>(emptySet())
    private var testingGroup by mutableStateOf<String?>(null)
    private var inspectingNode by mutableStateOf<Pair<String, Proxy>?>(null)
    private var customNodeNames by mutableStateOf<Set<String>>(emptySet())
    private var chainNodeNames by mutableStateOf<Set<String>>(emptySet())
    private var delayTestMode by mutableStateOf(ServiceStore.DELAY_TEST_MODE_HTTP)
    private var delayTestUrl by mutableStateOf(ServiceStore.DEFAULT_DELAY_TEST_URL)
    private var showDelayConfigDialog by mutableStateOf(false)
    private val autoTestedGroups = mutableSetOf<String>()
    private lateinit var srvStore: ServiceStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        srvStore = ServiceStore(this)
        sortMode = uiStore.proxySort
        hideTimeout = uiStore.proxyHideTimeout
        favorites = uiStore.proxyFavorites
        delayTestMode = srvStore.delayTestMode
        delayTestUrl = srvStore.delayTestUrl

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
                    customNodeNames = customNodeNames,
                    chainNodeNames = chainNodeNames,
                    testingGroup = testingGroup,
                    delayTestMode = delayTestMode,
                    onBack = { finish() },
                    onOpenAddNode = {
                        startActivity(
                            Intent(this@ProxyActivity, NodeWorkshopActivity::class.java)
                                .putExtra(NodeWorkshopActivity.EXTRA_INITIAL_TAB, "nodes")
                        )
                    },
                    onOpenChainBuilder = {
                        startActivity(
                            Intent(this@ProxyActivity, NodeWorkshopActivity::class.java)
                                .putExtra(NodeWorkshopActivity.EXTRA_INITIAL_TAB, "chain")
                        )
                    },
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
                    onInspectProxy = { groupName, proxy ->
                        inspectingNode = groupName to proxy
                    },
                    onClearFixedPin = { groupName ->
                        selectProxy(groupName, "")
                    },
                    onRunUrlTest = { groupName ->
                        runUrlTest(groupName)
                    },
                    onOpenDelayConfig = {
                        showDelayConfigDialog = true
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

                inspectingNode?.let { (gName, node) ->
                    val grp = groupsData[gName]
                    val canSel = grp?.type in listOf("Selector", "URLTest", "Fallback")
                    NodeInspectorDialog(
                        proxy = node,
                        canSelect = canSel,
                        isAlreadySelected = grp?.now == node.name,
                        onSelectNode = { selectProxy(gName, node.name) },
                        onDismiss = { inspectingNode = null },
                    )
                }

                if (showDelayConfigDialog) {
                    DelayTestCombinedHudDialog(
                        initialMode = delayTestMode,
                        initialUrl = delayTestUrl,
                        onSave = { nextMode, nextUrl, runNow ->
                            showDelayConfigDialog = false
                            delayTestMode = nextMode
                            delayTestUrl = nextUrl
                            srvStore.delayTestMode = nextMode
                            srvStore.delayTestUrl = nextUrl
                            launch {
                                runCatching {
                                    withClash { setDelayTestConfig(nextMode, nextUrl) }
                                }
                                Toast.makeText(
                                    this@ProxyActivity,
                                    DesignR.string.opt_delay_applied_toast,
                                    Toast.LENGTH_SHORT
                                ).show()
                                if (runNow) {
                                    groupNames.getOrNull(selectedTabIndex)?.let(::runUrlTest)
                                } else {
                                    reloadAllGroups()
                                }
                            }
                        },
                        onDismiss = { showDelayConfigDialog = false }
                    )
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            groupNames.getOrNull(selectedTabIndex)?.let(::runUrlTest)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onStart() {
        super.onStart()
        delayTestMode = srvStore.delayTestMode
        delayTestUrl = srvStore.delayTestUrl
        loadGroups()
    }

    override fun onProfileLoaded() {
        autoTestedGroups.clear()
        loadGroups()
    }

    private fun loadGroups() {
        launch {
            runCatching {
                val topo = withClash { queryCustomTopology() }
                customNodeNames = topo.nodes.filter { it.enabled }.map { it.name }.toSet()
                chainNodeNames = topo.chains.filter { it.enabled }.map { it.name }.toSet()
            }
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
        val names = groupNames
        if (names.isEmpty()) return
        val activeName = names.getOrNull(selectedTabIndex)
        launch {
            // Fast-path: load currently visible tab first so initial render is instantaneous
            if (activeName != null) {
                runCatching {
                    withClash { queryProxyGroup(activeName, sortMode) }
                }.getOrNull()?.let { grp ->
                    groupsData = groupsData + (activeName to grp)
                    maybeAutoTestUntestedGroup(activeName, grp)
                }
            }
            // Batch-fetch all groups in a single service session and update Compose state once
            val batch = runCatching {
                withClash {
                    names.mapNotNull { n ->
                        runCatching { n to queryProxyGroup(n, sortMode) }.getOrNull()
                    }.toMap()
                }
            }.getOrNull()
            if (!batch.isNullOrEmpty()) {
                groupsData = groupsData + batch
            }
        }
    }

    private fun reloadGroup(groupName: String) {
        launch {
            val group = runCatching {
                withClash { queryProxyGroup(groupName, sortMode) }
            }.getOrNull() ?: return@launch
            groupsData = groupsData + (groupName to group)
            maybeAutoTestUntestedGroup(groupName, group)
        }
    }

    private fun maybeAutoTestUntestedGroup(groupName: String, group: ProxyGroup) {
        if (testingGroup != null || !autoTestedGroups.add(groupName)) return
        val leaves = group.proxies.filter {
            !it.isGroup &&
                !it.type.equals("Direct", ignoreCase = true) &&
                !it.type.equals("Reject", ignoreCase = true)
        }
        if (leaves.isNotEmpty() && leaves.all { it.delay <= 0 }) {
            runUrlTest(groupName)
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

private fun Proxy.hasValidDelay(): Boolean = delay in 1 until MAX_VALID_DELAY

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
    customNodeNames: Set<String>,
    chainNodeNames: Set<String>,
    testingGroup: String?,
    delayTestMode: String,
    onBack: () -> Unit,
    onOpenAddNode: () -> Unit,
    onOpenChainBuilder: () -> Unit,
    onSelectTab: (Int) -> Unit,
    onSearchChange: (String) -> Unit,
    onChangeSort: (ProxySort) -> Unit,
    onToggleHideTimeout: () -> Unit,
    onToggleFavorite: (String) -> Unit,
    onSelectProxy: (String, String) -> Unit,
    onInspectProxy: (String, Proxy) -> Unit,
    onClearFixedPin: (String) -> Unit,
    onRunUrlTest: (String) -> Unit,
    onOpenDelayConfig: () -> Unit,
    onOpenRemote: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val activeGroupName = groupNames.getOrNull(selectedTabIndex)
    val activeGroup = activeGroupName?.let { groupsData[it] }
    val isWide = LocalConfiguration.current.screenWidthDp >= 640
    val columns = if (isWide) 3 else 2

    val filteredProxies = remember(activeGroup, searchQuery, hideTimeout, favorites, sortMode) {
        val raw = activeGroup?.proxies.orEmpty()
        val q = searchQuery.trim()
        raw
            .filter { p ->
                val matchesQuery = q.isEmpty() ||
                    p.name.contains(q, ignoreCase = true) ||
                    p.title.contains(q, ignoreCase = true) ||
                    p.type.contains(q, ignoreCase = true)
                val matchesAlive = !hideTimeout || p.delay < MAX_VALID_DELAY || p.isGroup || p.name == activeGroup?.now
                matchesQuery && matchesAlive
            }
            .let { list ->
                if (sortMode == ProxySort.Delay) {
                    list.sortedWith(
                        compareByDescending<Proxy> { it.name in favorites }
                            .thenBy { if (it.hasValidDelay()) it.delay else Int.MAX_VALUE }
                    )
                } else {
                    list.sortedByDescending { it.name in favorites }
                }
            }
    }

    val context = LocalContext.current
    val isTvHardware = remember(context) { TvDeviceInfo.isTelevisionHardware(context) }
    val firstContentFocus = remember { FocusRequester() }

    HudBackground(active = groupNames.isNotEmpty()) {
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
                                text = stringResource(DesignR.string.opt_proxy_title),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            activeGroup?.let {
                                Text(
                                    text = "${it.type} · ${it.now}",
                                    style = HudMonoTextStyle.copy(fontSize = 11.sp),
                                    color = ext.accentCyan,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = onOpenAddNode, modifier = Modifier.tvFocusHighlight(24)) {
                            Icon(
                                Icons.Rounded.AddCircleOutline,
                                contentDescription = stringResource(DesignR.string.opt_proxy_btn_add_node),
                                tint = ext.accentCyan
                            )
                        }
                        IconButton(onClick = onOpenChainBuilder, modifier = Modifier.tvFocusHighlight(24)) {
                            Icon(
                                Icons.Rounded.Hub,
                                contentDescription = stringResource(DesignR.string.opt_proxy_btn_chain),
                                tint = ext.accentViolet
                            )
                        }
                        if (isTvHardware) {
                            IconButton(onClick = onOpenRemote, modifier = Modifier.tvFocusHighlight(24)) {
                                Icon(
                                    Icons.Rounded.QrCode2,
                                    contentDescription = stringResource(DesignR.string.opt_tile_remote)
                                )
                            }
                        }
                        if (activeGroupName != null) {
                            IconButton(
                                onClick = { onRunUrlTest(activeGroupName) },
                                enabled = testingGroup == null,
                                modifier = Modifier.tvFocusHighlight(24)
                            ) {
                                if (testingGroup == activeGroupName) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = ext.accentCyan
                                    )
                                } else {
                                    Icon(
                                        Icons.Rounded.Speed,
                                        contentDescription = stringResource(DesignR.string.opt_proxy_url_test),
                                        tint = ext.accentCyan
                                    )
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
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp)
                    ) {
                        Text(
                            text = stringResource(DesignR.string.opt_proxy_empty),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            HudFilterPill(
                                label = stringResource(DesignR.string.opt_proxy_btn_add_node),
                                selected = true,
                                leadingIcon = Icons.Rounded.AddCircleOutline,
                                accentColor = ext.accentCyan,
                                onClick = onOpenAddNode
                            )
                            HudFilterPill(
                                label = stringResource(DesignR.string.opt_proxy_btn_chain),
                                selected = true,
                                leadingIcon = Icons.Rounded.Hub,
                                accentColor = ext.accentViolet,
                                onClick = onOpenChainBuilder
                            )
                        }
                    }
                    return@Scaffold
                }

                val safeIdx = selectedTabIndex.coerceIn(0, (groupNames.size - 1).coerceAtLeast(0))
                ScrollableTabRow(
                    selectedTabIndex = safeIdx,
                    edgePadding = 12.dp,
                    containerColor = Color.Transparent,
                    divider = { HorizontalDivider(color = ext.cardBorder) },
                    indicator = { tabPositions ->
                        if (safeIdx in tabPositions.indices) {
                            Box(
                                modifier = Modifier
                                    .tabIndicatorOffset(tabPositions[safeIdx])
                                    .height(2.5.dp)
                                    .padding(horizontal = 12.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(Brush.horizontalGradient(listOf(ext.accentCyan, ext.accentViolet)))
                            )
                        }
                    }
                ) {
                    groupNames.forEachIndexed { index, name ->
                        val selected = index == safeIdx
                        Tab(
                            selected = selected,
                            onClick = { onSelectTab(index) },
                            modifier = Modifier
                                .then(if (selected) Modifier.focusRequester(firstContentFocus) else Modifier)
                                .tvFocusHighlight(10),
                            text = {
                                Text(
                                    text = name,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) {
                                        if (ext.isDark) ext.accentCyan else MaterialTheme.colorScheme.primary
                                    } else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HudSearchBar(
                        value = searchQuery,
                        onValueChange = onSearchChange,
                        placeholder = stringResource(DesignR.string.opt_proxy_search_hint),
                        clearDescription = stringResource(DesignR.string.opt_clear)
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        listOf(
                            ProxySort.Default to stringResource(DesignR.string.opt_proxy_sort_default),
                            ProxySort.Delay to stringResource(DesignR.string.opt_proxy_sort_delay),
                            ProxySort.Title to stringResource(DesignR.string.opt_proxy_sort_name),
                        ).forEach { (mode, label) ->
                            HudFilterPill(
                                label = label,
                                selected = sortMode == mode,
                                onClick = { onChangeSort(mode) },
                                accentColor = ext.accentCyan
                            )
                        }
                        HudFilterPill(
                            label = stringResource(DesignR.string.opt_proxy_hide_timeout),
                            selected = hideTimeout,
                            onClick = onToggleHideTimeout,
                            leadingIcon = if (hideTimeout) Icons.Rounded.VisibilityOff else null,
                            accentColor = ext.accentViolet
                        )
                        HudFilterPill(
                            label = stringResource(
                                DesignR.string.opt_proxy_delay_pill_fmt,
                                delayTestModeShortLabel(delayTestMode)
                            ),
                            selected = delayTestMode != ServiceStore.DELAY_TEST_MODE_HTTP,
                            onClick = onOpenDelayConfig,
                            leadingIcon = Icons.Rounded.Speed,
                            accentColor = ext.accentCyan
                        )
                    }

                    // URLTest / Fallback manual pin indicator banner
                    val isAutoGroup = activeGroup?.type.equals("URLTest", ignoreCase = true) ||
                        activeGroup?.type.equals("Fallback", ignoreCase = true)
                    if (activeGroupName != null && isAutoGroup) {
                        val fixedNode = activeGroup?.fixed.orEmpty()
                        HudGlassSurface(
                            cornerRadius = 11.dp,
                            highlighted = fixedNode.isNotBlank(),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (fixedNode.isNotBlank()) {
                                        stringResource(DesignR.string.opt_proxy_pinned, fixedNode)
                                    } else {
                                        stringResource(DesignR.string.opt_proxy_auto_hint, activeGroup?.type.orEmpty())
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (fixedNode.isNotBlank()) ext.accentCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                if (fixedNode.isNotBlank()) {
                                    TextButton(onClick = { onClearFixedPin(activeGroupName) }) {
                                        Text(
                                            text = stringResource(DesignR.string.opt_proxy_restore_auto),
                                            color = ext.accentCyan,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                val selectable = activeGroup?.type in listOf("Selector", "URLTest", "Fallback")
                val keyedProxies = remember(filteredProxies) {
                    val counts = HashMap<String, Int>(filteredProxies.size)
                    filteredProxies.map { p ->
                        val occ = (counts[p.name] ?: 0) + 1
                        counts[p.name] = occ
                        val key = if (occ == 1) p.name else "${p.name}#$occ"
                        key to p
                    }
                }

                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(
                        items = keyedProxies,
                        key = { it.first }
                    ) { (_, proxy) ->
                        val isSelected = activeGroup?.now == proxy.name
                        val isFixed = activeGroup?.fixed == proxy.name && proxy.name.isNotBlank()
                        val isFav = proxy.name in favorites
                        val isChain = proxy.name in chainNodeNames || proxy.name.startsWith("⛓")
                        val isCustom = proxy.name in customNodeNames

                        ProxyNodeHudCard(
                            proxy = proxy,
                            isSelected = isSelected,
                            isFixed = isFixed,
                            isFavorite = isFav,
                            isChain = isChain,
                            isCustom = isCustom,
                            selectable = selectable,
                            onSelect = {
                                if (activeGroupName != null && selectable) {
                                    onSelectProxy(activeGroupName, proxy.name)
                                }
                            },
                            onInspect = {
                                if (activeGroupName != null) {
                                    onInspectProxy(activeGroupName, proxy)
                                }
                            },
                            onToggleFavorite = { onToggleFavorite(proxy.name) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProxyNodeHudCard(
    proxy: Proxy,
    isSelected: Boolean,
    isFixed: Boolean,
    isFavorite: Boolean,
    isChain: Boolean,
    isCustom: Boolean,
    selectable: Boolean,
    onSelect: () -> Unit,
    onInspect: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val bgColor by animateColorAsState(
        targetValue = if (isSelected) {
            if (ext.isDark) Color(0xFF0E2336).copy(alpha = 0.88f)
            else Color(0xFFEFF6FF).copy(alpha = 0.96f)
        } else {
            ext.cardSurface
        },
        label = "proxyHudBg"
    )
    val starScale by animateFloatAsState(
        targetValue = if (isFavorite) 1.18f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "starBounce"
    )

    val validDelay = proxy.hasValidDelay()
    val delayText = when {
        validDelay -> "${proxy.delay} ms"
        proxy.isGroup || proxy.type.equals("Direct", ignoreCase = true) || proxy.type.equals("Reject", ignoreCase = true) ->
            stringResource(DesignR.string.opt_proxy_untested)
        proxy.delay >= MAX_VALID_DELAY -> stringResource(DesignR.string.opt_proxy_timeout)
        else -> stringResource(DesignR.string.opt_proxy_untested)
    }
    val (delayColor, signalLevel) = when {
        !validDelay -> MaterialTheme.colorScheme.outline to 0
        proxy.delay < 500 -> ext.success to 3
        proxy.delay <= 800 -> ext.warning to 2
        else -> ext.danger to 1
    }

    val shape = RoundedCornerShape(12.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .tvFocusHighlight(12)
            .clip(shape)
            .background(bgColor)
            .border(cmfaCardBorder(highlighted = isSelected), shape)
            .then(
                if (isSelected) Modifier.hudCornerReticles(
                    color = ext.accentCyan.copy(alpha = 0.58f),
                    cornerRadius = 12.dp,
                    tailLength = 5.dp,
                    strokeWidth = 1.2.dp
                ) else Modifier
            )
            .bouncyCombinedClickable(
                clickEnabled = selectable,
                pressedScale = 0.96f,
                onLongClick = onInspect,
                onClick = onSelect
            )
    ) {
        // Top glowing link-locked light bar when selected
        if (isSelected) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .align(Alignment.TopCenter)
                    .background(Brush.horizontalGradient(listOf(ext.accentCyan, ext.accentViolet)))
            )
        }

        Column(
            modifier = Modifier
                .animateContentSize()
                .padding(horizontal = 11.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = proxy.title.ifBlank { proxy.name },
                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.sp),
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = if (isSelected && ext.isDark) ext.accentCyan else MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    minLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onToggleFavorite,
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        contentDescription = stringResource(DesignR.string.opt_proxy_favorite),
                        tint = if (isFavorite) ext.warning else MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
                        modifier = Modifier
                            .size(16.dp)
                            .graphicsLayer {
                                scaleX = starScale
                                scaleY = starScale
                            }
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
                    HudTechBadge(
                        text = proxy.subtitle.ifBlank { proxy.type },
                        accent = if (isSelected) ext.accentCyan else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (isChain) {
                        HudTechBadge(
                            text = stringResource(DesignR.string.opt_proxy_chain_badge),
                            accent = ext.accentViolet
                        )
                    } else if (isCustom) {
                        HudTechBadge(
                            text = stringResource(DesignR.string.opt_proxy_custom_badge),
                            accent = ext.success
                        )
                    }
                    if (isFixed) {
                        Icon(
                            imageVector = Icons.Rounded.PushPin,
                            contentDescription = null,
                            tint = ext.accentViolet,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
                Spacer(Modifier.width(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (validDelay) {
                        HudSignalBars(level = signalLevel, activeColor = delayColor)
                    }
                    Text(
                        text = delayText,
                        style = HudMonoTextStyle.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = delayColor,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}
