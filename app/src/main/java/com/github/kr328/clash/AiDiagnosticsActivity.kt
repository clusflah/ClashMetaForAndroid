package com.github.kr328.clash

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.getSystemService
import com.github.kr328.clash.ai.*
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.LogMessage
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.HudComposeDialog
import com.github.kr328.clash.ui.HudModalPrimaryButton
import com.github.kr328.clash.ui.HudModalSecondaryButton
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class AiDiagnosticsActivity : BaseComposeActivity() {

    private var aiConfig by mutableStateOf(AiConfig("", "", ""))
    private var selectedScenario by mutableStateOf(AiScenario.FULL)
    private var customTargetQuery by mutableStateOf("")
    private var showCustomTargetDialog by mutableStateOf(false)
    private var targetCandidates by mutableStateOf<List<AiTargetCandidate>>(emptyList())

    private var bundle by mutableStateOf<AiCollectedBundle?>(null)
    private var collecting by mutableStateOf(false)
    private var analyzing by mutableStateOf(false)
    private var activeToolCallText by mutableStateOf<String?>(null)
    private var report by mutableStateOf<AiDiagnosisReport?>(null)
    private var errorMessage by mutableStateOf<String?>(null)
    private var showPayloadPreview by mutableStateOf(false)
    private var quickRuleSeedDialog by mutableStateOf<QuickRuleSeed?>(null)
    private var privSnap by mutableStateOf(SystemPrivilegeSnapshot())
    private var unregisterShizukuListeners: (() -> Unit)? = null

    private var retainedSeedLogs: Pair<List<LogMessage>, String>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        aiConfig = AiConfig.fromStore(uiStore)
        privSnap = SystemPrivilegeManager.inspect(this)
        unregisterShizukuListeners = SystemPrivilegeManager.registerBinderListeners {
            runOnUiThread {
                privSnap = SystemPrivilegeManager.inspect(this@AiDiagnosticsActivity)
            }
        }
        val fromLogcat = intent?.getBooleanExtra(AiLogContextHolder.EXTRA_FROM_LOGCAT, false) == true
        val initialTarget = intent?.getStringExtra(AiLogContextHolder.EXTRA_TARGET_QUERY)?.trim().orEmpty()

        if (fromLogcat) {
            retainedSeedLogs = AiLogContextHolder.consumeLogs()
            selectedScenario = AiScenario.LOGS_ONLY
        } else {
            // Still consume any attached QuickHud logs if present
            AiLogContextHolder.consumeLogs()?.let { retainedSeedLogs = it }
        }

        if (initialTarget.isNotBlank()) {
            customTargetQuery = initialTarget
            selectedScenario = AiScenario.CUSTOM_TARGET
        }

        setContent {
            CmfaTheme {
                AiDiagnosticsScreen(
                    aiConfig = aiConfig,
                    scenario = selectedScenario,
                    customTargetQuery = customTargetQuery,
                    bundle = bundle,
                    collecting = collecting,
                    analyzing = analyzing,
                    activeToolCallText = activeToolCallText,
                    report = report,
                    errorMessage = errorMessage,
                    onBack = { finish() },
                    onSelectScenario = { next ->
                        if (next == AiScenario.CUSTOM_TARGET) {
                            openCustomTargetPicker()
                        } else {
                            selectedScenario = next
                            customTargetQuery = ""
                            runPipeline(triggerLlm = aiConfig.isConfigured)
                        }
                    },
                    onEditCustomTarget = ::openCustomTargetPicker,
                    onRunAnalyze = {
                        if (!aiConfig.isConfigured) {
                            launchQrSetupAndAnalyze()
                        } else {
                            runPipeline(triggerLlm = true)
                        }
                    },
                    onScanQrSetup = ::launchQrSetupAndAnalyze,
                    onOpenSettings = { startActivity(AiSettingsActivity::class.intent) },
                    onPreviewPayload = { showPayloadPreview = true },
                    onExecuteSuggestion = ::executeSuggestionAction,
                    showShizukuQuickAuth = privSnap.shizukuRunning && (!privSnap.shizukuGranted || !privSnap.hasAllPermanent),
                    onQuickAuthorizeShizuku = ::quickAuthorizeShizuku,
                )

                if (showCustomTargetDialog) {
                    CustomTargetPickerDialog(
                        initialValue = customTargetQuery,
                        candidates = targetCandidates,
                        onConfirm = { target ->
                            showCustomTargetDialog = false
                            val cleaned = target.trim()
                            if (cleaned.isNotBlank()) {
                                customTargetQuery = cleaned
                                selectedScenario = AiScenario.CUSTOM_TARGET
                                runPipeline(triggerLlm = aiConfig.isConfigured)
                            }
                        },
                        onDismiss = { showCustomTargetDialog = false }
                    )
                }

                if (showPayloadPreview && bundle != null) {
                    SanitizedPayloadPreviewDialog(
                        jsonText = bundle!!.sanitizedPayloadJson,
                        onCopy = {
                            val clip = ClipData.newPlainText("ai_sanitized_snapshot", bundle!!.sanitizedPayloadJson)
                            getSystemService<ClipboardManager>()?.setPrimaryClip(clip)
                            Toast.makeText(this@AiDiagnosticsActivity, DesignR.string.copied, Toast.LENGTH_SHORT).show()
                        },
                        onDismiss = { showPayloadPreview = false }
                    )
                }

                quickRuleSeedDialog?.let { seed ->
                    QuickRuleAddDialog(
                        seed = seed,
                        showJumpToRules = true,
                        onDismiss = { quickRuleSeedDialog = null }
                    )
                }
            }
        }

        runPipeline(triggerLlm = aiConfig.isConfigured)
    }

    override fun onResume() {
        super.onResume()
        privSnap = SystemPrivilegeManager.inspect(this)
        val latest = AiConfig.fromStore(uiStore)
        val becameConfigured = !aiConfig.isConfigured && latest.isConfigured
        aiConfig = latest
        if (becameConfigured && report == null && !analyzing) {
            runPipeline(triggerLlm = true)
        }
    }

    override fun onDestroy() {
        unregisterShizukuListeners?.invoke()
        unregisterShizukuListeners = null
        super.onDestroy()
    }

    private fun quickAuthorizeShizuku() {
        launch {
            val res = SystemPrivilegeManager.requestShizukuAndGrantPermanent(this@AiDiagnosticsActivity)
            privSnap = SystemPrivilegeManager.inspect(this@AiDiagnosticsActivity)
            res.fold(
                onSuccess = {
                    Toast.makeText(this@AiDiagnosticsActivity, DesignR.string.opt_priv_grant_ok, Toast.LENGTH_SHORT).show()
                    if (!collecting && !analyzing) {
                        runPipeline(triggerLlm = aiConfig.isConfigured)
                    }
                },
                onFailure = { err ->
                    Toast.makeText(
                        this@AiDiagnosticsActivity,
                        getString(DesignR.string.opt_priv_grant_fail, err.message ?: err.toString()),
                        Toast.LENGTH_LONG
                    ).show()
                }
            )
        }
    }

    private fun openCustomTargetPicker() {
        showCustomTargetDialog = true
        launch {
            targetCandidates = AiDiagnosticCollector.listRecentCandidates(
                context = this@AiDiagnosticsActivity,
                seedLogs = retainedSeedLogs,
            )
        }
    }

    private fun launchQrSetupAndAnalyze() {
        launch {
            AiRemoteConfigController.showQrConfigDialog(this@AiDiagnosticsActivity) { synced ->
                aiConfig = synced
                runPipeline(triggerLlm = true)
            }
        }
    }

    private fun runPipeline(triggerLlm: Boolean) {
        if (collecting || analyzing) return
        launch {
            collecting = true
            activeToolCallText = null
            errorMessage = null
            val cfg = AiConfig.fromStore(uiStore)
            aiConfig = cfg

            val collected = runCatching {
                AiDiagnosticCollector.collect(
                    context = this@AiDiagnosticsActivity,
                    scenario = selectedScenario,
                    strictSanitize = cfg.sanitizeStrict,
                    customTargetQuery = if (selectedScenario == AiScenario.CUSTOM_TARGET) customTargetQuery else "",
                    seedLogs = retainedSeedLogs,
                )
            }.getOrElse { err ->
                collecting = false
                errorMessage = err.message ?: err.toString()
                return@launch
            }

            bundle = collected
            collecting = false

            if (triggerLlm && cfg.isConfigured) {
                analyzing = true
                report = null
                val res = AiApiClient.analyzeSnapshot(
                    context = this@AiDiagnosticsActivity,
                    config = cfg,
                    bundle = collected,
                    onToolProgress = { callName ->
                        launch(Dispatchers.Main.immediate) {
                            activeToolCallText = callName
                        }
                    }
                )
                activeToolCallText = null
                res.fold(
                    onSuccess = { report = it },
                    onFailure = { err ->
                        errorMessage = getString(DesignR.string.opt_ai_test_fail, err.message ?: err.toString())
                    }
                )
                analyzing = false
            }
        }
    }

    private fun executeSuggestionAction(s: AiSuggestion) {
        when (s.actionType.lowercase(Locale.ROOT)) {
            "switch_node" -> {
                if (s.group.isBlank() || s.node.isBlank()) {
                    startActivity(ProxyActivity::class.intent)
                    return
                }
                launch {
                    val ok = runCatching {
                        withClash { patchSelector(s.group, s.node) }
                    }.getOrDefault(false)
                    if (ok) {
                        ClashAppWidgetProvider.requestUpdate(this@AiDiagnosticsActivity)
                        TileService.requestUpdate(this@AiDiagnosticsActivity)
                        Toast.makeText(
                            this@AiDiagnosticsActivity,
                            getString(DesignR.string.opt_ai_act_done_node, s.group, s.node),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        startActivity(ProxyActivity::class.intent)
                    }
                }
            }

            "switch_mode" -> {
                val targetMode = when (s.mode.lowercase(Locale.ROOT)) {
                    "global" -> TunnelState.Mode.Global
                    "direct" -> TunnelState.Mode.Direct
                    else -> TunnelState.Mode.Rule
                }
                launch {
                    runCatching {
                        withClash {
                            val ov = queryOverride(Clash.OverrideSlot.Session)
                            ov.mode = targetMode
                            patchOverride(Clash.OverrideSlot.Session, ov)
                        }
                        ClashAppWidgetProvider.requestUpdate(this@AiDiagnosticsActivity)
                        TileService.requestUpdate(this@AiDiagnosticsActivity)
                        Toast.makeText(
                            this@AiDiagnosticsActivity,
                            getString(DesignR.string.opt_ai_act_done_mode, targetMode.name),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }

            "add_rule" -> {
                if (s.domain.isNotBlank()) {
                    quickRuleSeedDialog = QuickRuleSeed(
                        host = s.domain.trim().removePrefix("*."),
                        currentOutbound = s.targetOutbound,
                    )
                } else {
                    startActivity(RulesActivity::class.intent)
                }
            }

            "health_check" -> {
                val g = s.group.trim()
                if (g.isBlank()) {
                    startActivity(ProxyActivity::class.intent)
                    return
                }
                launch {
                    runCatching {
                        withClash { healthCheck(g) }
                        Toast.makeText(
                            this@AiDiagnosticsActivity,
                            getString(DesignR.string.opt_ai_act_done_health, g),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }

            "open_proxies" -> startActivity(ProxyActivity::class.intent)
            "open_network_settings" -> startActivity(NetworkSettingsActivity::class.intent)
            "open_override" -> startActivity(ExtendedOverrideActivity::class.intent)
            "open_profiles" -> startActivity(ProfilesActivity::class.intent)
            "clear_global_proxy" -> runPrivilegedRepair(DesignR.string.opt_priv_fix_proxy_done) {
                SystemPrivilegeManager.clearGlobalHttpProxy(this@AiDiagnosticsActivity)
            }
            "disable_private_dns" -> runPrivilegedRepair(DesignR.string.opt_priv_fix_pdns_done) {
                SystemPrivilegeManager.disablePrivateDns(this@AiDiagnosticsActivity)
            }
            "fix_captive_portal" -> runPrivilegedRepair(DesignR.string.opt_priv_fix_portal_done) {
                SystemPrivilegeManager.fixTvCaptivePortalUrls(this@AiDiagnosticsActivity)
            }
            "enable_accessibility" -> runPrivilegedRepair(DesignR.string.opt_priv_fix_a11y_done) {
                SystemPrivilegeManager.enableAccessibilityServiceDirectly(this@AiDiagnosticsActivity)
            }
        }
    }

    private fun runPrivilegedRepair(doneMsgRes: Int, action: suspend () -> Result<Unit>) {
        launch {
            val firstTry = action()
            if (firstTry.isSuccess) {
                Toast.makeText(this@AiDiagnosticsActivity, doneMsgRes, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val snap = SystemPrivilegeManager.inspect(this@AiDiagnosticsActivity)
            if (snap.shizukuRunning) {
                val grantRes = SystemPrivilegeManager.requestShizukuAndGrantPermanent(this@AiDiagnosticsActivity)
                if (grantRes.isSuccess && action().isSuccess) {
                    Toast.makeText(this@AiDiagnosticsActivity, doneMsgRes, Toast.LENGTH_SHORT).show()
                    return@launch
                }
            }
            Toast.makeText(this@AiDiagnosticsActivity, DesignR.string.opt_priv_fix_need_perm, Toast.LENGTH_LONG).show()
            startActivity(AiSettingsActivity::class.intent)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AiDiagnosticsScreen(
    aiConfig: AiConfig,
    scenario: AiScenario,
    customTargetQuery: String,
    bundle: AiCollectedBundle?,
    collecting: Boolean,
    analyzing: Boolean,
    activeToolCallText: String?,
    report: AiDiagnosisReport?,
    errorMessage: String?,
    onBack: () -> Unit,
    onSelectScenario: (AiScenario) -> Unit,
    onEditCustomTarget: () -> Unit,
    onRunAnalyze: () -> Unit,
    onScanQrSetup: () -> Unit,
    onOpenSettings: () -> Unit,
    onPreviewPayload: () -> Unit,
    onExecuteSuggestion: (AiSuggestion) -> Unit,
    showShizukuQuickAuth: Boolean = false,
    onQuickAuthorizeShizuku: () -> Unit = {},
) {
    val ext = LocalCmfaColors.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val firstFocus = remember { FocusRequester() }
    val busy = collecting || analyzing

    HudBackground(active = busy || report != null) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    modifier = Modifier.tvTopBarDownTarget(
                        target = firstFocus,
                        onMoveDown = {
                            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
                                scope.launch {
                                    listState.scrollToItem(0)
                                    delay(32)
                                    runCatching { firstFocus.requestFocus() }
                                }
                                true
                            } else {
                                runCatching { firstFocus.requestFocus(); true }.getOrDefault(false)
                            }
                        }
                    ),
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
                                text = stringResource(DesignR.string.opt_ai_diag_title),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (aiConfig.isConfigured) {
                                Text(
                                    text = aiConfig.model,
                                    style = HudMonoTextStyle.copy(fontSize = 11.sp),
                                    color = ext.accentCyan,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    actions = {
                        if (bundle != null) {
                            IconButton(
                                onClick = onPreviewPayload,
                                modifier = Modifier.tvFocusHighlight(24)
                            ) {
                                Icon(
                                    Icons.Rounded.Code,
                                    contentDescription = stringResource(DesignR.string.opt_ai_btn_preview_payload),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        IconButton(
                            onClick = onOpenSettings,
                            modifier = Modifier.tvFocusHighlight(24)
                        ) {
                            Icon(
                                Icons.Rounded.Settings,
                                contentDescription = stringResource(DesignR.string.opt_ai_settings_title),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = onRunAnalyze,
                            enabled = !busy,
                            modifier = Modifier.tvFocusHighlight(24)
                        ) {
                            if (busy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = ext.accentCyan
                                )
                            } else {
                                Icon(
                                    Icons.Rounded.Refresh,
                                    contentDescription = stringResource(DesignR.string.opt_ai_btn_reanalyze),
                                    tint = ext.accentCyan
                                )
                            }
                        }
                    }
                )
            }
        ) { padding ->
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                // 1. Scenario Selector Bar (FlowRow avoids right-edge border clipping and exposes all scenarios)
                item(key = "scenarios") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            val scenarios = listOf(
                                Triple(AiScenario.FULL, stringResource(DesignR.string.opt_ai_scenario_full), Icons.Rounded.HealthAndSafety),
                                Triple(AiScenario.LOGS_ONLY, stringResource(DesignR.string.opt_ai_scenario_logs), Icons.Rounded.Terminal),
                                Triple(AiScenario.GLOBAL_WEB, stringResource(DesignR.string.opt_ai_scenario_global_web), Icons.Rounded.Public),
                                Triple(AiScenario.MEDIA, stringResource(DesignR.string.opt_ai_scenario_media), Icons.Rounded.PlayCircle),
                                Triple(AiScenario.DOMESTIC_CN, stringResource(DesignR.string.opt_ai_scenario_cn), Icons.Rounded.Speed),
                                Triple(AiScenario.CUSTOM_TARGET, stringResource(DesignR.string.opt_ai_scenario_custom), Icons.Rounded.TravelExplore),
                            )
                            scenarios.forEachIndexed { idx, (sc, label, icon) ->
                                HudFilterPill(
                                    label = label,
                                    selected = scenario == sc,
                                    onClick = { if (!busy) onSelectScenario(sc) },
                                    leadingIcon = icon,
                                    accentColor = if (sc == AiScenario.CUSTOM_TARGET) ext.accentViolet else ext.accentCyan,
                                    modifier = if (idx == 0) Modifier.focusRequester(firstFocus) else Modifier
                                )
                            }
                        }

                        if (scenario == AiScenario.CUSTOM_TARGET && customTargetQuery.isNotBlank()) {
                            HudFilterPill(
                                label = stringResource(DesignR.string.opt_ai_custom_target_chip_fmt, customTargetQuery),
                                selected = true,
                                leadingIcon = Icons.Rounded.Edit,
                                accentColor = ext.accentViolet,
                                onClick = { if (!busy) onEditCustomTarget() }
                            )
                        }
                    }
                }

                // 1b. Live Shizuku 1-Tap Authorization Banner (Phone & TV)
                if (showShizukuQuickAuth) {
                    item(key = "shizuku_quick_auth") {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = ext.accentViolet.copy(alpha = if (ext.isDark) 0.16f else 0.10f),
                            border = BorderStroke(0.9.dp, ext.accentViolet.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .tvFocusHighlight(12)
                                .bouncyClickable(pressedScale = 0.98f) { onQuickAuthorizeShizuku() }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.VerifiedUser,
                                    contentDescription = null,
                                    tint = ext.accentViolet,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = stringResource(DesignR.string.opt_priv_diag_banner_shizuku),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    imageVector = Icons.Rounded.ChevronRight,
                                    contentDescription = null,
                                    tint = ext.accentViolet,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                // 2. Unconfigured Prompt Card OR Analyzing Progress OR AI Report Card
                if (!aiConfig.isConfigured) {
                    item(key = "unconfigured") {
                        HudGlassSurface(
                            cornerRadius = 16.dp,
                            highlighted = true,
                            elevated = true,
                            showReticles = true,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    HudIconBadge(icon = Icons.Rounded.AutoAwesome, tint = ext.accentCyan)
                                    Text(
                                        text = stringResource(DesignR.string.opt_ai_unconfigured_title),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_unconfigured_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    val qrInt = remember { MutableInteractionSource() }
                                    Button(
                                        onClick = onScanQrSetup,
                                        interactionSource = qrInt,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 11.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .pressScale(qrInt, 0.95f)
                                            .tvFocusHighlight(12)
                                    ) {
                                        Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            text = stringResource(DesignR.string.opt_ai_qr_btn),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    val cfgInt = remember { MutableInteractionSource() }
                                    FilledTonalButton(
                                        onClick = onOpenSettings,
                                        interactionSource = cfgInt,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 11.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .pressScale(cfgInt, 0.95f)
                                            .tvFocusHighlight(12)
                                    ) {
                                        Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            text = stringResource(DesignR.string.opt_ai_btn_manual_config),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else if (busy) {
                    item(key = "analyzing") {
                        HudGlassSurface(
                            cornerRadius = 16.dp,
                            highlighted = true,
                            elevated = true,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                modifier = Modifier.padding(16.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(28.dp),
                                    strokeWidth = 2.6.dp,
                                    color = ext.accentCyan
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = if (!activeToolCallText.isNullOrBlank()) {
                                            stringResource(DesignR.string.opt_ai_tool_running_fmt, activeToolCallText)
                                        } else {
                                            stringResource(DesignR.string.opt_ai_analyzing_title)
                                        },
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = if (!activeToolCallText.isNullOrBlank()) ext.accentCyan else MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = stringResource(DesignR.string.opt_ai_analyzing_sub),
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                // Error banner if LLM request failed
                if (!errorMessage.isNullOrBlank()) {
                    item(key = "error") {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = ext.danger.copy(alpha = if (ext.isDark) 0.14f else 0.10f),
                            border = BorderStroke(1.dp, ext.danger.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = ext.danger, modifier = Modifier.size(20.dp))
                                    Text(
                                        text = errorMessage,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    val retryInt = remember { MutableInteractionSource() }
                                    FilledTonalButton(
                                        onClick = onRunAnalyze,
                                        interactionSource = retryInt,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .pressScale(retryInt, 0.95f)
                                            .tvFocusHighlight(10)
                                    ) {
                                        Text(
                                            text = stringResource(DesignR.string.opt_ai_btn_reanalyze),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    val setInt = remember { MutableInteractionSource() }
                                    OutlinedButton(
                                        onClick = onOpenSettings,
                                        interactionSource = setInt,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .pressScale(setInt, 0.95f)
                                            .tvFocusHighlight(10)
                                    ) {
                                        Text(
                                            text = stringResource(DesignR.string.opt_ai_btn_manual_config),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. AI Diagnosis Report Card
                if (report != null) {
                    item(key = "ai_report") {
                        AiDiagnosisReportCard(
                            report = report,
                            onExecuteSuggestion = onExecuteSuggestion,
                        )
                    }
                }

                // 4. Instant Local Pre-Checks Section
                val preChecks = bundle?.preChecks.orEmpty()
                if (preChecks.isNotEmpty()) {
                    item(key = "precheck_header") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                        ) {
                            Text(
                                text = stringResource(DesignR.string.opt_ai_local_precheck_title),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (bundle != null) {
                                TextButton(
                                    onClick = onPreviewPayload,
                                    modifier = Modifier.tvFocusHighlight(10)
                                ) {
                                    Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = stringResource(DesignR.string.opt_ai_btn_preview_payload),
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                            }
                        }
                    }

                    itemsIndexed(preChecks, key = { idx, item -> "pre_${idx}_${item.title}" }) { _, item ->
                        val (icon, tint, badgeText) = when (item.status) {
                            DiagStatus.PASS -> Triple(Icons.Rounded.CheckCircle, ext.success, stringResource(DesignR.string.opt_diag_pass))
                            DiagStatus.WARN -> Triple(Icons.Rounded.Warning, ext.warning, stringResource(DesignR.string.opt_diag_warn))
                            DiagStatus.FAIL -> Triple(Icons.Rounded.Error, ext.danger, stringResource(DesignR.string.opt_diag_fail))
                            DiagStatus.RUNNING -> Triple(Icons.Rounded.HourglassTop, ext.accentCyan, stringResource(DesignR.string.opt_diag_checking))
                        }

                        HudGlassSurface(
                            cornerRadius = 14.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .tvFocusHighlight(14)
                                .focusable()
                        ) {
                            Column(
                                modifier = Modifier.padding(13.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
                                    Text(
                                        text = item.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    HudTechBadge(text = badgeText, accent = tint)
                                }
                                Text(
                                    text = item.summary,
                                    style = HudMonoTextStyle.copy(fontSize = 12.sp),
                                    color = tint
                                )
                                if (item.detail.isNotBlank()) {
                                    Text(
                                        text = item.detail,
                                        style = HudMonoTextStyle.copy(fontSize = 11.sp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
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
private fun AiDiagnosisReportCard(
    report: AiDiagnosisReport,
    onExecuteSuggestion: (AiSuggestion) -> Unit,
) {
    val ext = LocalCmfaColors.current
    val (sevColor, sevLabel, sevIcon) = when (report.severity.uppercase(Locale.US)) {
        "HEALTHY" -> Triple(ext.success, stringResource(DesignR.string.opt_ai_severity_healthy), Icons.Rounded.Verified)
        "CRITICAL" -> Triple(ext.danger, stringResource(DesignR.string.opt_ai_severity_critical), Icons.Rounded.ReportProblem)
        else -> Triple(ext.warning, stringResource(DesignR.string.opt_ai_severity_warning), Icons.Rounded.AutoAwesome)
    }
    val routeText = stringResource(
        if (report.usedDirectRoute) DesignR.string.opt_ai_route_used_direct
        else DesignR.string.opt_ai_route_used_proxy
    )

    HudGlassSurface(
        cornerRadius = 16.dp,
        highlighted = true,
        elevated = true,
        showReticles = true,
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header row (responsive so badges never crush headline on portrait screens)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudIconBadge(icon = sevIcon, tint = sevColor)
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        text = report.headline,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        HudTechBadge(text = sevLabel, accent = sevColor)
                        HudTechBadge(
                            text = stringResource(DesignR.string.opt_ai_confidence_fmt, report.confidence),
                            accent = ext.accentCyan
                        )
                        Text(
                            text = "$routeText · ${report.latencyMs}ms",
                            style = HudMonoTextStyle.copy(fontSize = 10.5.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Root cause explanation box
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = ext.recessedSurface,
                border = BorderStroke(0.8.dp, ext.cardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = report.rootCause,
                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(12.dp)
                )
            }

            // Autonomous Tool Call Trace
            if (report.toolTraces.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(DesignR.string.opt_ai_tool_trace_title, report.toolTraces.size),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = ext.accentCyan
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = ext.terminalBg,
                        border = BorderStroke(0.8.dp, ext.cardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            report.toolTraces.forEachIndexed { i, tr ->
                                Text(
                                    text = "${i + 1}. ${tr.toolName}(${tr.argsSummary}) → ${tr.resultSummary} [${tr.durationMs}ms]",
                                    style = HudMonoTextStyle.copy(fontSize = 10.5.sp, lineHeight = 15.sp),
                                    color = Color(0xFF93C5FD)
                                )
                            }
                        }
                    }
                }
            }

            // Evidence list
            if (report.evidence.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        text = stringResource(DesignR.string.opt_ai_evidence_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = ext.accentCyan
                    )
                    report.evidence.forEach { ev ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("•", color = ext.accentCyan, fontWeight = FontWeight.Bold)
                            Text(
                                text = ev,
                                style = HudMonoTextStyle.copy(fontSize = 11.5.sp, lineHeight = 17.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // Actionable suggestions
            if (report.suggestions.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(DesignR.string.opt_ai_suggestions_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = ext.accentCyan
                    )
                    report.suggestions.forEach { sug ->
                        val actionLabel = resolveSuggestionButtonLabel(sug)
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = ext.accentViolet.copy(alpha = if (ext.isDark) 0.13f else 0.08f),
                            border = BorderStroke(0.8.dp, ext.accentViolet.copy(alpha = 0.28f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = sug.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                if (sug.reason.isNotBlank()) {
                                    Text(
                                        text = sug.reason,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (actionLabel != null) {
                                    val btnInt = remember { MutableInteractionSource() }
                                    FilledTonalButton(
                                        onClick = { onExecuteSuggestion(sug) },
                                        interactionSource = btnInt,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier
                                            .pressScale(btnInt, 0.95f)
                                            .tvFocusHighlight(10)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.AutoFixHigh,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            text = actionLabel,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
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
}

@Composable
private fun CustomTargetPickerDialog(
    initialValue: String,
    candidates: List<AiTargetCandidate>,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val accent = ext.accentViolet
    var text by remember(initialValue) { mutableStateOf(initialValue) }
    val primaryFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { primaryFocus.requestFocus() }
    }

    HudComposeDialog(
        onDismissRequest = onDismiss,
        accentColor = accent,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudIconBadge(icon = Icons.Rounded.TravelExplore, tint = accent)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(DesignR.string.opt_ai_custom_dialog_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(DesignR.string.opt_ai_custom_dialog_sub),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            TvOutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(DesignR.string.opt_ai_custom_input_label)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )

            if (candidates.isNotEmpty()) {
                Text(
                    text = stringResource(DesignR.string.opt_ai_custom_recent_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = ext.accentCyan,
                    fontWeight = FontWeight.SemiBold
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 210.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    candidates.forEachIndexed { idx, cand ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(ext.recessedSurface)
                                .border(0.8.dp, ext.cardBorder, RoundedCornerShape(10.dp))
                                .then(if (idx == 0) Modifier.focusRequester(primaryFocus) else Modifier)
                                .tvFocusHighlight(10)
                                .bouncyClickable(pressedScale = 0.98f) {
                                    onConfirm(cand.domainOrPkg)
                                }
                                .padding(horizontal = 11.dp, vertical = 8.dp)
                        ) {
                            Icon(
                                imageVector = if (cand.isAppPackage) Icons.Rounded.Apps else Icons.Rounded.Language,
                                contentDescription = null,
                                tint = if (cand.isAppPackage) ext.success else ext.accentCyan,
                                modifier = Modifier.size(16.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = cand.domainOrPkg,
                                    style = HudMonoTextStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = cand.subtitle,
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.cancel),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                HudModalPrimaryButton(
                    text = stringResource(DesignR.string.opt_ai_custom_btn_diagnose),
                    icon = Icons.Rounded.AutoAwesome,
                    accentColor = accent,
                    focusRequester = if (candidates.isEmpty()) primaryFocus else null,
                    onClick = { onConfirm(text) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun resolveSuggestionButtonLabel(s: AiSuggestion): String? {
    return when (s.actionType.lowercase(Locale.ROOT)) {
        "switch_node" -> if (s.group.isNotBlank() && s.node.isNotBlank()) {
            stringResource(DesignR.string.opt_ai_act_switch_node, s.group, s.node)
        } else {
            stringResource(DesignR.string.opt_ai_act_open_proxies)
        }
        "switch_mode" -> stringResource(DesignR.string.opt_ai_act_switch_mode, s.mode.ifBlank { "Rule" })
        "add_rule" -> if (s.domain.isNotBlank()) {
            stringResource(DesignR.string.opt_ai_act_add_rule, s.domain)
        } else null
        "health_check" -> if (s.group.isNotBlank()) {
            stringResource(DesignR.string.opt_ai_act_health_check, s.group)
        } else null
        "open_proxies" -> stringResource(DesignR.string.opt_ai_act_open_proxies)
        "open_network_settings" -> stringResource(DesignR.string.opt_ai_act_open_network)
        "open_override" -> stringResource(DesignR.string.opt_ai_act_open_override)
        "open_profiles" -> stringResource(DesignR.string.opt_ai_act_open_profiles)
        "clear_global_proxy" -> stringResource(DesignR.string.opt_priv_fix_proxy_title)
        "disable_private_dns" -> stringResource(DesignR.string.opt_priv_fix_pdns_title)
        "fix_captive_portal" -> stringResource(DesignR.string.opt_priv_fix_portal_title)
        "enable_accessibility" -> stringResource(DesignR.string.opt_priv_fix_a11y_title)
        else -> null
    }
}

@Composable
private fun SanitizedPayloadPreviewDialog(
    jsonText: String,
    onCopy: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent
    val closeFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { closeFocus.requestFocus() }
    }

    HudComposeDialog(
        onDismissRequest = onDismiss,
        accentColor = accent,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudIconBadge(icon = Icons.Rounded.Shield, tint = accent)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(DesignR.string.opt_ai_payload_preview_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(DesignR.string.opt_ai_payload_preview_sub, jsonText.length),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 300.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(ext.terminalBg)
                    .border(0.8.dp, ext.cardBorder, RoundedCornerShape(10.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(10.dp)
            ) {
                Text(
                    text = jsonText,
                    style = HudMonoTextStyle.copy(fontSize = 10.5.sp, lineHeight = 15.sp),
                    color = Color(0xFFE2E8F0)
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalSecondaryButton(
                    text = stringResource(android.R.string.copy),
                    icon = Icons.Rounded.ContentCopy,
                    onClick = onCopy,
                    modifier = Modifier.weight(1f)
                )
                HudModalPrimaryButton(
                    text = stringResource(DesignR.string.close),
                    onClick = onDismiss,
                    focusRequester = closeFocus,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}
