package com.github.kr328.clash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.getSystemService
import com.github.kr328.clash.core.model.RuleItem
import com.github.kr328.clash.core.model.RuleMatchHit
import com.github.kr328.clash.core.model.RuleMatchResult
import com.github.kr328.clash.core.model.RulesSnapshot
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.HudComposeDialog
import com.github.kr328.clash.ui.HudModalPrimaryButton
import com.github.kr328.clash.ui.HudModalSecondaryButton
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.util.RemoteInputController
import com.github.kr328.clash.util.withClash
import com.github.kr328.clash.util.withProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

enum class RuleCategoryFilter {
    ALL, DOMAIN, IP_GEO, RULESET, PROCESS_PORT, HIT_ACTIVE, MATCH_TESTED
}

enum class RuleSortOrder {
    PRIORITY, HITS
}

private val MATCH_PRESET_TARGETS = listOf(
    "youtube.com",
    "chatgpt.com",
    "netflix.com",
    "google.com",
    "github.com",
    "bilibili.com",
    "baidu.com",
    "1.1.1.1",
)

class RulesActivity : BaseComposeActivity() {

    private val json = Json { ignoreUnknownKeys = true }

    private var snapshot by mutableStateOf(RulesSnapshot())
    private var loading by mutableStateOf(true)
    private var hasActiveProfile by mutableStateOf(true)
    private var activeTab by mutableIntStateOf(0) // 0 = Browse & Search, 1 = Match Simulator

    private var searchQuery by mutableStateOf("")
    private var categoryFilter by mutableStateOf(RuleCategoryFilter.ALL)
    private var sortOrder by mutableStateOf(RuleSortOrder.PRIORITY)
    private var selectedRule by mutableStateOf<RuleItem?>(null)

    private var matchInput by mutableStateOf("youtube.com")
    private var matchNetwork by mutableStateOf("TCP")
    private var matchingInProgress by mutableStateOf(false)
    private var matchResult by mutableStateOf<RuleMatchResult?>(null)
    private var quickRules by mutableStateOf<List<String>>(emptyList())
    private var quickRuleSeed by mutableStateOf<QuickRuleSeed?>(null)
    private var showQuickRulesManager by mutableStateOf(false)

    private var backendSearchJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        QuickRuleSeed.fromIntent(intent)?.let { quickRuleSeed = it }

        setContent {
            CmfaTheme {
                RulesScreen(
                    snapshot = snapshot,
                    loading = loading,
                    hasActiveProfile = hasActiveProfile,
                    activeTab = activeTab,
                    searchQuery = searchQuery,
                    categoryFilter = categoryFilter,
                    sortOrder = sortOrder,
                    matchInput = matchInput,
                    matchNetwork = matchNetwork,
                    matchingInProgress = matchingInProgress,
                    matchResult = matchResult,
                    quickRulesCount = quickRules.size,
                    onBack = { finish() },
                    onRefresh = { reloadRules(searchQuery) },
                    onOpenQuickRules = {
                        if (quickRules.isEmpty()) {
                            quickRuleSeed = QuickRuleSeed()
                        } else {
                            showQuickRulesManager = true
                        }
                    },
                    onOpenRemote = {
                        launch {
                            RemoteInputController.showRemoteConsole(
                                activity = this@RulesActivity,
                                initialTab = "control",
                                onStateChanged = { reloadRules(searchQuery) }
                            )
                        }
                    },
                    onOpenConnections = {
                        startActivity(ConnectionsActivity::class.intent)
                    },
                    onOpenExtendedOverride = {
                        startActivity(ExtendedOverrideActivity::class.intent)
                    },
                    onSelectTab = { tab -> activeTab = tab },
                    onSearchChange = { q ->
                        searchQuery = q
                        if (snapshot.totalCount > 4000) {
                            backendSearchJob?.cancel()
                            backendSearchJob = launch {
                                delay(220)
                                reloadRules(q)
                            }
                        }
                    },
                    onSelectCategory = { cat -> categoryFilter = cat },
                    onToggleSort = {
                        sortOrder = if (sortOrder == RuleSortOrder.PRIORITY) {
                            RuleSortOrder.HITS
                        } else {
                            RuleSortOrder.PRIORITY
                        }
                    },
                    onClickRule = { rule -> selectedRule = rule },
                    onMatchInputChange = { matchInput = it },
                    onMatchNetworkChange = { net ->
                        matchNetwork = net
                        if (matchInput.isNotBlank()) {
                            executeMatchTest(matchInput, net)
                        }
                    },
                    onRunMatch = { target ->
                        matchInput = target
                        executeMatchTest(target, matchNetwork)
                    },
                    onFilterToMatchedRules = {
                        if (matchResult?.allMatchedIndices?.isNotEmpty() == true) {
                            categoryFilter = RuleCategoryFilter.MATCH_TESTED
                            activeTab = 0
                        }
                    }
                )

                selectedRule?.let { rule ->
                    RuleActionDialog(
                        rule = rule,
                        isLive = snapshot.live,
                        onDismiss = { selectedRule = null },
                        onCopy = {
                            val line = buildRuleText(rule)
                            getSystemService<ClipboardManager>()?.setPrimaryClip(
                                ClipData.newPlainText("clash-rule", line)
                            )
                            Toast.makeText(
                                this@RulesActivity,
                                getString(DesignR.string.opt_rules_copied_toast, line),
                                Toast.LENGTH_SHORT
                            ).show()
                            selectedRule = null
                        },
                        onTestPayload = { sampleTarget ->
                            selectedRule = null
                            matchInput = sampleTarget
                            activeTab = 1
                            executeMatchTest(sampleTarget, matchNetwork)
                        },
                        onToggleDisabled = {
                            launch {
                                val nextDisabled = !rule.disabled
                                val ok = runCatching {
                                    withClash { setRuleDisabled(rule.index, nextDisabled) }
                                }.getOrDefault(false)
                                if (ok) {
                                    Toast.makeText(
                                        this@RulesActivity,
                                        getString(DesignR.string.opt_rules_toggled_toast, rule.index + 1),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    reloadRules(searchQuery)
                                }
                                selectedRule = null
                            }
                        }
                    )
                }

                if (showQuickRulesManager) {
                    QuickRulesManageDialog(
                        rules = quickRules,
                        onAddNew = {
                            showQuickRulesManager = false
                            quickRuleSeed = QuickRuleSeed()
                        },
                        onDeleteRule = { line ->
                            launch {
                                val ok = QuickRuleStore.removeQuickRule(line)
                                if (ok) {
                                    quickRules = QuickRuleStore.loadQuickRules()
                                    Toast.makeText(
                                        this@RulesActivity,
                                        DesignR.string.opt_qr_deleted_toast,
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    delay(450)
                                    reloadRules(searchQuery)
                                }
                            }
                        },
                        onDismiss = { showQuickRulesManager = false }
                    )
                }

                quickRuleSeed?.let { seed ->
                    QuickRuleAddDialog(
                        seed = seed,
                        showJumpToRules = false,
                        onDismiss = { quickRuleSeed = null },
                        onRuleAdded = {
                            launch {
                                quickRules = QuickRuleStore.loadQuickRules()
                                delay(450)
                                reloadRules(searchQuery)
                            }
                        }
                    )
                }
            }
        }

        launch {
            quickRules = QuickRuleStore.loadQuickRules()
        }
        reloadRules("")

        // Gentle live hit-counter refresh when viewing live rules
        launch {
            while (isActive) {
                delay(3000)
                if (isActivityStarted && clashRunning && activeTab == 0 && !matchingInProgress) {
                    reloadRulesQuietly(searchQuery)
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            launch {
                RemoteInputController.showRemoteConsole(
                    activity = this@RulesActivity,
                    initialTab = "control",
                    onStateChanged = { reloadRules(searchQuery) }
                )
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        QuickRuleSeed.fromIntent(intent)?.let { quickRuleSeed = it }
    }

    override fun onProfileLoaded() {
        launch { quickRules = QuickRuleStore.loadQuickRules() }
        reloadRules(searchQuery)
    }

    override fun onProfileChanged() {
        launch { quickRules = QuickRuleStore.loadQuickRules() }
        reloadRules(searchQuery)
    }

    private fun reloadRules(filterForLargeSet: String) {
        launch {
            loading = true
            reloadRulesQuietly(filterForLargeSet)
            loading = false
        }
    }

    private suspend fun reloadRulesQuietly(filterForLargeSet: String) {
        val active = runCatching { withProfile { queryActive() } }.getOrNull()
        hasActiveProfile = active != null && active.imported
        val effectiveBackendFilter = if (snapshot.totalCount > 4000) filterForLargeSet else ""
        val snap = runCatching {
            val raw = withClash { queryRulesJson(effectiveBackendFilter) }
            withContext(Dispatchers.Default) {
                json.decodeFromString(RulesSnapshot.serializer(), raw)
            }
        }.getOrDefault(RulesSnapshot())
        if (snap != snapshot) {
            snapshot = snap
        }
    }

    private fun executeMatchTest(target: String, network: String) {
        val trimmed = target.trim()
        if (trimmed.isEmpty() || matchingInProgress) return
        matchingInProgress = true
        launch {
            try {
                val res = runCatching {
                    val raw = withClash { matchRuleJson(trimmed, network, 443) }
                    withContext(Dispatchers.Default) {
                        json.decodeFromString(RuleMatchResult.serializer(), raw)
                    }
                }.getOrElse {
                    RuleMatchResult(ok = false, error = it.message ?: "Match error")
                }
                matchResult = res
            } finally {
                matchingInProgress = false
            }
        }
    }
}

private fun buildRuleText(rule: RuleItem): String {
    return if (rule.payload.isBlank()) {
        "${rule.type.uppercase()},${rule.proxy}"
    } else {
        "${rule.type.uppercase()},${rule.payload},${rule.proxy}"
    }
}

private fun inferSampleTestableTarget(rule: RuleItem): String? {
    val p = rule.payload.trim()
    if (p.isEmpty()) return null
    return when (rule.type.lowercase()) {
        "domain" -> p
        "domainsuffix" -> p.removePrefix(".")
        "domainkeyword" -> if (p.contains('.')) p else "www.$p.com"
        "ipcidr" -> p.substringBefore('/')
        else -> null
    }
}

private fun RuleItem.matchesCategory(
    cat: RuleCategoryFilter,
    matchedSet: Set<Int>,
): Boolean {
    return when (cat) {
        RuleCategoryFilter.ALL -> true
        RuleCategoryFilter.DOMAIN -> {
            val t = type.lowercase()
            t.startsWith("domain") || t == "geosite"
        }
        RuleCategoryFilter.IP_GEO -> {
            val t = type.lowercase()
            t.contains("ip") || t.contains("asn")
        }
        RuleCategoryFilter.RULESET -> {
            val t = type.lowercase()
            t == "ruleset" || t == "subrules"
        }
        RuleCategoryFilter.PROCESS_PORT -> {
            val t = type.lowercase()
            t.contains("process") || t.contains("port") || t == "uid" || t == "network"
        }
        RuleCategoryFilter.HIT_ACTIVE -> hitCount > 0L
        RuleCategoryFilter.MATCH_TESTED -> index in matchedSet
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RulesScreen(
    snapshot: RulesSnapshot,
    loading: Boolean,
    hasActiveProfile: Boolean,
    activeTab: Int,
    searchQuery: String,
    categoryFilter: RuleCategoryFilter,
    sortOrder: RuleSortOrder,
    matchInput: String,
    matchNetwork: String,
    matchingInProgress: Boolean,
    matchResult: RuleMatchResult?,
    quickRulesCount: Int,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpenQuickRules: () -> Unit,
    onOpenRemote: () -> Unit,
    onOpenConnections: () -> Unit,
    onOpenExtendedOverride: () -> Unit,
    onSelectTab: (Int) -> Unit,
    onSearchChange: (String) -> Unit,
    onSelectCategory: (RuleCategoryFilter) -> Unit,
    onToggleSort: () -> Unit,
    onClickRule: (RuleItem) -> Unit,
    onMatchInputChange: (String) -> Unit,
    onMatchNetworkChange: (String) -> Unit,
    onRunMatch: (String) -> Unit,
    onFilterToMatchedRules: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val firstContentFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    var showOverflowMenu by remember { mutableStateOf(false) }

    val matchedIndicesSet = remember(matchResult) {
        matchResult?.allMatchedIndices?.toSet().orEmpty()
    }

    val filteredRules = remember(snapshot.rules, searchQuery, categoryFilter, sortOrder, matchedIndicesSet) {
        val q = searchQuery.trim()
        val idxQuery = if (q.startsWith("#")) q.removePrefix("#").toIntOrNull() else null
        snapshot.rules
            .asSequence()
            .filter { r ->
                val catOk = r.matchesCategory(categoryFilter, matchedIndicesSet)
                val qOk = q.isEmpty() ||
                    (idxQuery != null && (r.index + 1 == idxQuery || r.index == idxQuery)) ||
                    r.payload.contains(q, ignoreCase = true) ||
                    r.type.contains(q, ignoreCase = true) ||
                    r.proxy.contains(q, ignoreCase = true) ||
                    r.resolvedProxy.contains(q, ignoreCase = true)
                catOk && qOk
            }
            .let { seq ->
                if (sortOrder == RuleSortOrder.HITS) {
                    seq.sortedWith(
                        compareByDescending<RuleItem> { it.hitCount }
                            .thenBy { it.index }
                    )
                } else {
                    seq
                }
            }
            .toList()
    }

    HudBackground(active = snapshot.live) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    modifier = Modifier.tvTopBarDownTarget(target = firstContentFocus),
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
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
                                text = stringResource(DesignR.string.opt_rules_title),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (snapshot.totalCount > 0) {
                                Text(
                                    text = if (snapshot.live) {
                                        stringResource(
                                            DesignR.string.opt_rules_sub_live,
                                            snapshot.totalCount,
                                            snapshot.hitRulesCount,
                                            snapshot.totalHits
                                        )
                                    } else {
                                        stringResource(DesignR.string.opt_rules_sub_offline, snapshot.totalCount)
                                    },
                                    style = HudMonoTextStyle.copy(fontSize = 10.5.sp),
                                    color = if (snapshot.live) ext.accentCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = onOpenQuickRules,
                            modifier = Modifier
                                .size(38.dp)
                                .tvFocusHighlight(19)
                        ) {
                            BadgedBox(
                                badge = {
                                    if (quickRulesCount > 0) {
                                        Badge(containerColor = ext.accentCyan) {
                                            Text(
                                                text = quickRulesCount.toString(),
                                                style = HudMonoTextStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                                                color = Color(0xFF031720)
                                            )
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    Icons.Rounded.AddModerator,
                                    contentDescription = stringResource(DesignR.string.opt_qr_dialog_title),
                                    tint = ext.accentCyan,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                        IconButton(
                            onClick = onRefresh,
                            modifier = Modifier
                                .size(38.dp)
                                .tvFocusHighlight(19)
                        ) {
                            Icon(
                                Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = ext.accentCyan,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Box {
                            IconButton(
                                onClick = { showOverflowMenu = true },
                                modifier = Modifier
                                    .size(38.dp)
                                    .tvFocusHighlight(19)
                            ) {
                                Icon(
                                    Icons.Rounded.MoreVert,
                                    contentDescription = stringResource(DesignR.string.opt_profiles_btn_more),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            DropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(DesignR.string.opt_connections)) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.SwapVert,
                                            contentDescription = null,
                                            tint = ext.accentViolet
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenConnections()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(DesignR.string.opt_extended_override)) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.Tune,
                                            contentDescription = null,
                                            tint = ext.accentCyan
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenExtendedOverride()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(DesignR.string.opt_tile_remote)) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.QrCode2,
                                            contentDescription = null
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenRemote()
                                    }
                                )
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
                // Segmented Mode Bar: [ 规则预览与检索 | 目标匹配测试 ]
                val tabs = listOf(
                    0 to stringResource(DesignR.string.opt_rules_tab_browse),
                    1 to stringResource(DesignR.string.opt_rules_tab_matcher),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(ext.recessedSurface)
                        .border(0.8.dp, ext.cardBorder, RoundedCornerShape(12.dp))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    tabs.forEach { (idx, label) ->
                        val selected = activeTab == idx
                        val segBg by animateColorAsState(
                            targetValue = if (selected) ext.cardSurfaceElevated else Color.Transparent,
                            label = "rulesTabBg"
                        )
                        val segFg by animateColorAsState(
                            targetValue = if (selected) {
                                if (ext.isDark) ext.accentCyan else MaterialTheme.colorScheme.primary
                            } else MaterialTheme.colorScheme.onSurfaceVariant,
                            label = "rulesTabFg"
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                            modifier = Modifier
                                .weight(1f)
                                .then(if (idx == 0) Modifier.focusRequester(firstContentFocus) else Modifier)
                                .clip(RoundedCornerShape(9.dp))
                                .background(segBg)
                                .then(
                                    if (selected) Modifier.border(
                                        0.8.dp,
                                        ext.accentCyan.copy(alpha = 0.40f),
                                        RoundedCornerShape(9.dp)
                                    ) else Modifier
                                )
                                .tvFocusHighlight(9)
                                .bouncyClickable(pressedScale = 0.96f) { onSelectTab(idx) }
                                .padding(vertical = 9.dp, horizontal = 8.dp)
                        ) {
                            Icon(
                                imageVector = if (idx == 0) Icons.Rounded.FormatListBulleted else Icons.Rounded.Radar,
                                contentDescription = null,
                                tint = segFg,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = segFg,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                if (!hasActiveProfile && snapshot.rules.isEmpty() && !loading) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = stringResource(DesignR.string.opt_rules_no_profile),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(24.dp)
                        )
                    }
                    return@Scaffold
                }

                if (activeTab == 0) {
                    // TAB 0: Rule List Preview & Instant Keyword/Category Search
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            HudSearchBar(
                                value = searchQuery,
                                onValueChange = onSearchChange,
                                placeholder = stringResource(DesignR.string.opt_rules_search_hint),
                                clearDescription = stringResource(DesignR.string.opt_clear),
                                modifier = Modifier.weight(1f)
                            )
                            // Quick shortcut: test current search text as a target domain/IP!
                            if (searchQuery.trim().contains('.') || searchQuery.trim().contains(':')) {
                                HudFilterPill(
                                    label = stringResource(DesignR.string.opt_rules_match_btn),
                                    selected = true,
                                    leadingIcon = Icons.Rounded.Radar,
                                    accentColor = ext.accentViolet,
                                    onClick = {
                                        val target = searchQuery.trim()
                                        onSelectTab(1)
                                        onRunMatch(target)
                                    }
                                )
                            }
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                        ) {
                            val categories = buildList {
                                add(RuleCategoryFilter.ALL to stringResource(DesignR.string.opt_rules_cat_all))
                                add(RuleCategoryFilter.DOMAIN to stringResource(DesignR.string.opt_rules_cat_domain))
                                add(RuleCategoryFilter.IP_GEO to stringResource(DesignR.string.opt_rules_cat_ip))
                                add(RuleCategoryFilter.RULESET to stringResource(DesignR.string.opt_rules_cat_ruleset))
                                add(RuleCategoryFilter.PROCESS_PORT to stringResource(DesignR.string.opt_rules_cat_process))
                                if (snapshot.live) {
                                    add(RuleCategoryFilter.HIT_ACTIVE to stringResource(DesignR.string.opt_rules_cat_hit))
                                }
                                if (matchedIndicesSet.isNotEmpty()) {
                                    add(
                                        RuleCategoryFilter.MATCH_TESTED to stringResource(
                                            DesignR.string.opt_rules_cat_matched_only,
                                            matchedIndicesSet.size
                                        )
                                    )
                                }
                            }

                            categories.forEach { (cat, label) ->
                                HudFilterPill(
                                    label = label,
                                    selected = categoryFilter == cat,
                                    onClick = { onSelectCategory(cat) },
                                    accentColor = if (cat == RuleCategoryFilter.MATCH_TESTED) ext.accentViolet else ext.accentCyan
                                )
                            }

                            if (snapshot.live) {
                                HudFilterPill(
                                    label = if (sortOrder == RuleSortOrder.HITS) {
                                        stringResource(DesignR.string.opt_rules_sort_hits)
                                    } else {
                                        stringResource(DesignR.string.opt_rules_sort_priority)
                                    },
                                    selected = sortOrder == RuleSortOrder.HITS,
                                    leadingIcon = Icons.Rounded.Sort,
                                    accentColor = ext.accentViolet,
                                    onClick = onToggleSort
                                )
                            }
                        }
                    }

                    if (loading && snapshot.rules.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = ext.accentCyan)
                        }
                    } else if (filteredRules.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                text = snapshot.error.ifBlank { stringResource(DesignR.string.opt_rules_empty) },
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(24.dp)
                            )
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(filteredRules, key = { it.index }) { rule ->
                                val isWinner = matchResult?.matchedIndex == rule.index
                                RuleHudRowCard(
                                    rule = rule,
                                    isLive = snapshot.live,
                                    isHighlightedMatch = isWinner,
                                    onClick = { onClickRule(rule) }
                                )
                            }
                        }
                    }
                } else {
                    // TAB 1: Real-time Target Match Simulator ("搜索匹配规则")
                    RuleMatchSimulatorPane(
                        matchInput = matchInput,
                        matchNetwork = matchNetwork,
                        matchingInProgress = matchingInProgress,
                        matchResult = matchResult,
                        onMatchInputChange = onMatchInputChange,
                        onMatchNetworkChange = onMatchNetworkChange,
                        onRunMatch = onRunMatch,
                        onFilterToMatchedRules = onFilterToMatchedRules,
                    )
                }
            }
        }
    }
}

@Composable
private fun RuleMatchSimulatorPane(
    matchInput: String,
    matchNetwork: String,
    matchingInProgress: Boolean,
    matchResult: RuleMatchResult?,
    onMatchInputChange: (String) -> Unit,
    onMatchNetworkChange: (String) -> Unit,
    onRunMatch: (String) -> Unit,
    onFilterToMatchedRules: () -> Unit,
) {
    val ext = LocalCmfaColors.current

    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            HudGlassSurface(
                cornerRadius = 14.dp,
                elevated = true,
                showReticles = true,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        HudSearchBar(
                            value = matchInput,
                            onValueChange = onMatchInputChange,
                            placeholder = stringResource(DesignR.string.opt_rules_match_input_hint),
                            clearDescription = stringResource(DesignR.string.opt_clear),
                            modifier = Modifier.weight(1f)
                        )
                        HudModalPrimaryButton(
                            text = if (matchingInProgress) {
                                stringResource(DesignR.string.opt_rules_match_testing)
                            } else {
                                stringResource(DesignR.string.opt_rules_match_btn)
                            },
                            icon = Icons.Rounded.Radar,
                            onClick = { onRunMatch(matchInput) }
                        )
                    }

                    // Protocol + TV Remote Quick Test Preset Chips
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        listOf("TCP", "UDP").forEach { net ->
                            HudFilterPill(
                                label = net,
                                selected = matchNetwork == net,
                                onClick = { onMatchNetworkChange(net) },
                                accentColor = ext.accentViolet
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        MATCH_PRESET_TARGETS.forEach { preset ->
                            HudFilterPill(
                                label = preset,
                                selected = matchInput.equals(preset, ignoreCase = true),
                                onClick = { onRunMatch(preset) },
                                accentColor = ext.accentCyan
                            )
                        }
                    }
                }
            }
        }

        matchResult?.let { res ->
            item {
                AnimatedVisibility(
                    visible = true,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    MatchVerdictHudCard(
                        result = res,
                        onFilterToMatchedRules = onFilterToMatchedRules
                    )
                }
            }

            if (res.matchedRules.isNotEmpty()) {
                item {
                    Text(
                        text = stringResource(DesignR.string.opt_rules_match_hits_count, res.allMatchedIndices.size),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = ext.accentCyan,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
                items(res.matchedRules, key = { it.index }) { hit ->
                    MatchedCandidateRow(
                        hit = hit,
                        isPrimaryWinner = hit.index == res.matchedIndex
                    )
                }
            }
        }
    }
}

@Composable
private fun MatchVerdictHudCard(
    result: RuleMatchResult,
    onFilterToMatchedRules: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    if (!result.ok) {
        HudGlassSurface(cornerRadius = 14.dp, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = result.error.ifBlank { "Invalid target" },
                color = ext.danger,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(14.dp)
            )
        }
        return
    }

    val routeColor = proxyAccentColor(result.effectiveProxy)

    HudGlassSurface(
        cornerRadius = 16.dp,
        highlighted = true,
        elevated = true,
        showReticles = true,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    HudIconBadge(icon = Icons.Rounded.AltRoute, tint = routeColor)
                    Column {
                        Text(
                            text = stringResource(DesignR.string.opt_rules_match_verdict),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = (result.normalizedHost.ifBlank { result.normalizedIp }) + ":${result.port} (${result.network})",
                            style = HudMonoTextStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (result.matchedIndex >= 0) {
                    HudTechBadge(
                        text = "#${result.matchedIndex + 1} · ${result.ruleType}",
                        accent = ext.accentCyan
                    )
                }
            }

            // Winning rule payload box
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = ext.recessedSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.8.dp, ext.cardBorder, RoundedCornerShape(10.dp))
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = if (result.matched) {
                            if (result.payload.isNotBlank()) {
                                "${result.ruleType}  •  ${result.payload}"
                            } else {
                                "${result.ruleType} (Final Fallback)"
                            }
                        } else {
                            stringResource(DesignR.string.opt_rules_match_none)
                        },
                        style = HudMonoTextStyle.copy(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold),
                        color = if (result.matched) ext.accentCyan else ext.warning
                    )
                    if (result.resolvedIp.isNotBlank()) {
                        Text(
                            text = stringResource(DesignR.string.opt_rules_match_resolved_ip, result.resolvedIp),
                            style = HudMonoTextStyle.copy(fontSize = 11.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Outbound chain pills
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(DesignR.string.opt_rules_match_outbound),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                ) {
                    val chainItems = result.chain.ifEmpty { listOf(result.effectiveProxy) }
                    chainItems.forEachIndexed { idx, hop ->
                        val isLast = idx == chainItems.lastIndex
                        HudTechBadge(
                            text = hop,
                            accent = if (isLast) routeColor else ext.accentCyan
                        )
                        if (!isLast) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                }
                if (!result.mode.equals("Rule", ignoreCase = true)) {
                    Text(
                        text = stringResource(
                            DesignR.string.opt_rules_match_mode_override,
                            result.mode,
                            result.effectiveProxy
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = ext.warning
                    )
                }
            }

            if (result.allMatchedIndices.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.End,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    HudModalSecondaryButton(
                        text = stringResource(DesignR.string.opt_rules_match_hits_count, result.allMatchedIndices.size),
                        icon = Icons.Rounded.FilterAlt,
                        tint = ext.accentCyan,
                        onClick = onFilterToMatchedRules
                    )
                }
            }
        }
    }
}

@Composable
private fun MatchedCandidateRow(
    hit: RuleMatchHit,
    isPrimaryWinner: Boolean,
) {
    val ext = LocalCmfaColors.current
    val proxyColor = proxyAccentColor(hit.proxy)

    HudGlassSurface(
        cornerRadius = 12.dp,
        highlighted = isPrimaryWinner,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Text(
                text = "#${hit.index + 1}",
                style = HudMonoTextStyle.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Bold),
                color = if (isPrimaryWinner) ext.accentCyan else MaterialTheme.colorScheme.outline
            )
            HudTechBadge(
                text = hit.type,
                accent = ruleTypeColor(hit.type)
            )
            Text(
                text = hit.payload.ifBlank { "*" },
                style = HudMonoTextStyle.copy(fontSize = 12.sp),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            HudTechBadge(
                text = if (hit.resolvedProxy.isNotBlank()) "${hit.proxy} ➔ ${hit.resolvedProxy}" else hit.proxy,
                accent = proxyColor
            )
        }
    }
}

@Composable
private fun RuleHudRowCard(
    rule: RuleItem,
    isLive: Boolean,
    isHighlightedMatch: Boolean,
    onClick: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val typeAccent = ruleTypeColor(rule.type)
    val outAccent = proxyAccentColor(rule.proxy)

    HudGlassSurface(
        cornerRadius = 12.dp,
        highlighted = isHighlightedMatch,
        modifier = Modifier
            .fillMaxWidth()
            .tvFocusHighlight(12)
            .clip(RoundedCornerShape(12.dp))
            .bouncyClickable(pressedScale = 0.985f, onClick = onClick)
            .graphicsLayer { alpha = if (rule.disabled) 0.48f else 1f }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            // Priority # index pill
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .widthIn(min = 42.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(ext.recessedSurface)
                    .border(0.7.dp, ext.cardBorder, RoundedCornerShape(7.dp))
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "#${rule.index + 1}",
                    style = HudMonoTextStyle.copy(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold),
                    color = if (isHighlightedMatch) ext.accentCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false
                )
            }

            // Rule Type + Payload + Provider size
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HudTechBadge(text = rule.type, accent = typeAccent)
                    if (rule.providerBehavior.isNotBlank()) {
                        HudTechBadge(text = rule.providerBehavior, accent = ext.accentViolet)
                    }
                    if (rule.size > 0) {
                        Text(
                            text = stringResource(DesignR.string.opt_rules_entries_badge, rule.size),
                            style = HudMonoTextStyle.copy(fontSize = 10.sp),
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                    if (rule.disabled) {
                        HudTechBadge(
                            text = stringResource(DesignR.string.opt_rules_disabled_badge),
                            accent = ext.danger
                        )
                    }
                }
                Text(
                    text = rule.payload.ifBlank { "MATCH (Default Fallback)" },
                    style = HudMonoTextStyle.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Target Policy Group + Resolved Exit Node + Live Hit Count
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                HudTechBadge(
                    text = rule.proxy,
                    accent = outAccent
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (rule.resolvedProxy.isNotBlank()) {
                        Text(
                            text = "➔ ${rule.resolvedProxy}",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 140.dp)
                        )
                    }
                    if (isLive && rule.hitCount > 0L) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(ext.success)
                            )
                            Text(
                                text = stringResource(DesignR.string.opt_rules_hits_badge, rule.hitCount),
                                style = HudMonoTextStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                                color = ext.success,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RuleActionDialog(
    rule: RuleItem,
    isLive: Boolean,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
    onTestPayload: (String) -> Unit,
    onToggleDisabled: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val sampleTarget = remember(rule) { inferSampleTestableTarget(rule) }

    HudComposeDialog(
        onDismissRequest = onDismiss,
        accentColor = ext.accentCyan
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudIconBadge(icon = Icons.Rounded.AltRoute, tint = ext.accentCyan)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "#${rule.index + 1} · ${rule.type}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (rule.resolvedProxy.isNotBlank()) {
                        Text(
                            text = "${rule.proxy} ➔ ${rule.resolvedProxy}",
                            style = HudMonoTextStyle.copy(fontSize = 11.sp),
                            color = ext.accentCyan
                        )
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = ext.recessedSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.8.dp, ext.cardBorder, RoundedCornerShape(10.dp))
            ) {
                Text(
                    text = buildRuleText(rule),
                    style = HudMonoTextStyle.copy(fontSize = 12.sp, lineHeight = 18.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(12.dp)
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
            ) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.close),
                    onClick = onDismiss
                )
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.opt_rules_action_copy),
                    icon = Icons.Rounded.ContentCopy,
                    onClick = onCopy
                )
                if (isLive) {
                    HudModalSecondaryButton(
                        text = stringResource(
                            if (rule.disabled) DesignR.string.opt_rules_action_enable
                            else DesignR.string.opt_rules_action_disable
                        ),
                        icon = if (rule.disabled) Icons.Rounded.CheckCircle else Icons.Rounded.Block,
                        tint = if (rule.disabled) ext.success else ext.warning,
                        onClick = onToggleDisabled
                    )
                }
                if (sampleTarget != null) {
                    HudModalPrimaryButton(
                        text = stringResource(DesignR.string.opt_rules_action_test_payload),
                        icon = Icons.Rounded.Radar,
                        onClick = { onTestPayload(sampleTarget) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ruleTypeColor(type: String): Color {
    val ext = LocalCmfaColors.current
    val t = type.lowercase()
    return when {
        t == "ruleset" || t == "subrules" -> ext.accentViolet
        t.startsWith("domain") || t == "geosite" -> ext.accentCyan
        t.contains("ip") || t.contains("asn") -> ext.warning
        t == "match" -> ext.success
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}

@Composable
private fun proxyAccentColor(proxyName: String): Color {
    val ext = LocalCmfaColors.current
    val u = proxyName.uppercase()
    return when {
        u == "DIRECT" || u.contains("直连") -> ext.success
        u.startsWith("REJECT") || u.contains("拦截") || u.contains("广告") -> ext.danger
        proxyName.contains("⛓") || proxyName.contains("➔") -> ext.accentViolet
        else -> ext.accentCyan
    }
}
