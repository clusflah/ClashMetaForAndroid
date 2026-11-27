package com.github.kr328.clash

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.core.model.ProxyGroup
import com.github.kr328.clash.core.model.ProxySort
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

    val filteredProxies = remember(activeGroup, searchQuery, hideTimeout, favorites, sortMode) {
        val raw = activeGroup?.proxies.orEmpty()
        val q = searchQuery.trim()
        raw
            .filter { p ->
                val matchesQuery = q.isEmpty() ||
                    p.name.contains(q, ignoreCase = true) ||
                    p.title.contains(q, ignoreCase = true) ||
                    p.type.contains(q, ignoreCase = true)
                val matchesAlive = !hideTimeout || p.hasValidDelay() || p.isGroup || p.name == activeGroup?.now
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
                            text = stringResource(DesignR.string.opt_proxy_title),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        activeGroup?.let {
                            Text(
                                text = "${it.type} · ${it.now}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onOpenRemote, modifier = Modifier.tvFocusHighlight(24)) {
                        Icon(
                            Icons.Rounded.QrCode2,
                            contentDescription = stringResource(DesignR.string.opt_tile_remote)
                        )
                    }
                    if (activeGroupName != null) {
                        IconButton(
                            onClick = { onRunUrlTest(activeGroupName) },
                            enabled = testingGroup == null,
                            modifier = Modifier.tvFocusHighlight(24)
                        ) {
                            if (testingGroup == activeGroupName) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    Icons.Rounded.Speed,
                                    contentDescription = stringResource(DesignR.string.opt_proxy_url_test)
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
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(DesignR.string.opt_proxy_empty),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp)
                    )
                }
                return@Scaffold
            }

            ScrollableTabRow(
                selectedTabIndex = selectedTabIndex.coerceIn(0, (groupNames.size - 1).coerceAtLeast(0)),
                edgePadding = 12.dp,
                containerColor = MaterialTheme.colorScheme.background
            ) {
                groupNames.forEachIndexed { index, name ->
                    Tab(
                        selected = index == selectedTabIndex,
                        onClick = { onSelectTab(index) },
                        modifier = Modifier
                            .then(if (index == selectedTabIndex) Modifier.focusRequester(firstContentFocus) else Modifier)
                            .tvFocusHighlight(10),
                        text = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    placeholder = {
                        Text(
                            text = stringResource(DesignR.string.opt_proxy_search_hint),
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                ) {
                    listOf(
                        ProxySort.Default to stringResource(DesignR.string.opt_proxy_sort_default),
                        ProxySort.Delay to stringResource(DesignR.string.opt_proxy_sort_delay),
                        ProxySort.Title to stringResource(DesignR.string.opt_proxy_sort_name),
                    ).forEach { (mode, label) ->
                        val chipInteraction = remember { MutableInteractionSource() }
                        FilterChip(
                            selected = sortMode == mode,
                            onClick = { onChangeSort(mode) },
                            interactionSource = chipInteraction,
                            modifier = Modifier.pressScale(chipInteraction, 0.94f),
                            label = {
                                Text(label, maxLines = 1, softWrap = false)
                            }
                        )
                    }
                    val hideInteraction = remember { MutableInteractionSource() }
                    FilterChip(
                        selected = hideTimeout,
                        onClick = onToggleHideTimeout,
                        interactionSource = hideInteraction,
                        modifier = Modifier.pressScale(hideInteraction, 0.94f),
                        label = {
                            Text(
                                text = stringResource(DesignR.string.opt_proxy_hide_timeout),
                                maxLines = 1,
                                softWrap = false
                            )
                        },
                        leadingIcon = if (hideTimeout) {
                            {
                                Icon(
                                    Icons.Rounded.VisibilityOff,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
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
                            LocalCmfaColors.current.cardSurface
                        },
                        border = cmfaCardBorder(),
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
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            if (fixedNode.isNotBlank()) {
                                TextButton(onClick = { onClearFixedPin(activeGroupName) }) {
                                    Text(
                                        text = stringResource(DesignR.string.opt_proxy_restore_auto),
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

            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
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
    val extColors = LocalCmfaColors.current
    val bgColor by animateColorAsState(
        targetValue = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (extColors.isDark) 0.55f else 0.72f)
        } else {
            extColors.cardSurface
        },
        label = "proxyCardBg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (isSelected) MaterialTheme.colorScheme.primary else extColors.cardBorder,
        label = "proxyCardBorderColor"
    )
    val borderWidth by animateDpAsState(
        targetValue = if (isSelected) 1.6.dp else 0.8.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "proxyCardBorderWidth"
    )
    val starScale by animateFloatAsState(
        targetValue = if (isFavorite) 1.15f else 1f,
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
    val delayColor = when {
        !validDelay -> MaterialTheme.colorScheme.outline
        proxy.delay < 150 -> extColors.success
        proxy.delay < 400 -> extColors.warning
        else -> MaterialTheme.colorScheme.error
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = bgColor),
        border = BorderStroke(borderWidth, borderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier
            .fillMaxWidth()
            .tvFocusHighlight(16)
            .clip(RoundedCornerShape(16.dp))
            .bouncyClickable(enabled = selectable, pressedScale = 0.96f, onClick = onSelect)
    ) {
        Column(
            modifier = Modifier
                .animateContentSize()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = proxy.title.ifBlank { proxy.name },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 2,
                    minLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onToggleFavorite,
                    modifier = Modifier.size(26.dp)
                ) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        contentDescription = stringResource(DesignR.string.opt_proxy_favorite),
                        tint = if (isFavorite) Color(0xFFF59E0B) else MaterialTheme.colorScheme.outline,
                        modifier = Modifier
                            .size(18.dp)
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
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = delayColor.copy(alpha = 0.12f)
                ) {
                    Text(
                        text = delayText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = delayColor,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }
}
