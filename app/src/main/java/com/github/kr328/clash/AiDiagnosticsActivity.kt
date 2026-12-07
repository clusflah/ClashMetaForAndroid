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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.getSystemService
import com.github.kr328.clash.ai.*
import com.github.kr328.clash.common.util.TvDeviceInfo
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private enum class AiHubTab { DIAGNOSE, CHAT }

class AiDiagnosticsActivity : BaseComposeActivity() {

    private var activeTab by mutableStateOf(AiHubTab.DIAGNOSE)
    private var aiConfig by mutableStateOf(AiConfig("", "", ""))

    // --- Tab 1: Smart Diagnostics State (Manual Start) ---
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

    // --- Tab 2: Privacy-Safe AI Config Chat Assistant State ---
    private val chatMessages = mutableStateListOf<AiChatMessage>()
    private var chatInput by mutableStateOf("")
    private var chatSending by mutableStateOf(false)
    private var chatToolProgress by mutableStateOf<String?>(null)
    private var chatError by mutableStateOf<String?>(null)
    private var lastUndoSnapshot by mutableStateOf<AiOverrideUndoSnapshot?>(null)
    private var lastAppliedMessageId by mutableStateOf<String?>(null)
    private var chatSanitizer = AiSanitizer(strict = true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        aiConfig = AiConfig.fromStore(uiStore)
        chatSanitizer = AiSanitizer(strict = aiConfig.sanitizeStrict)
        privSnap = SystemPrivilegeManager.inspect(this)
        unregisterShizukuListeners = SystemPrivilegeManager.registerBinderListeners {
            runOnUiThread {
                privSnap = SystemPrivilegeManager.inspect(this@AiDiagnosticsActivity)
            }
        }

        val initialTabExtra = intent?.getStringExtra(AiConfigChatEngine.EXTRA_INITIAL_TAB).orEmpty()
        if (initialTabExtra.equals(AiConfigChatEngine.TAB_CHAT, ignoreCase = true)) {
            activeTab = AiHubTab.CHAT
        }

        val fromLogcat = intent?.getBooleanExtra(AiLogContextHolder.EXTRA_FROM_LOGCAT, false) == true
        val initialTarget = intent?.getStringExtra(AiLogContextHolder.EXTRA_TARGET_QUERY)?.trim().orEmpty()

        if (fromLogcat) {
            retainedSeedLogs = AiLogContextHolder.consumeLogs()
            selectedScenario = AiScenario.LOGS_ONLY
        } else {
            AiLogContextHolder.consumeLogs()?.let { retainedSeedLogs = it }
        }

        if (initialTarget.isNotBlank()) {
            customTargetQuery = initialTarget
            selectedScenario = AiScenario.CUSTOM_TARGET
        }

        // NOTE: Do NOT auto-run diagnosis on entry! User selects scenario/tab first and clicks Start.
        setContent {
            CmfaTheme {
                AiDiagnosticsScreen(
                    activeTab = activeTab,
                    onSelectTab = { activeTab = it },
                    aiConfig = aiConfig,
                    scenario = selectedScenario,
                    customTargetQuery = customTargetQuery,
                    bundle = bundle,
                    collecting = collecting,
                    analyzing = analyzing,
                    activeToolCallText = activeToolCallText,
                    report = report,
                    errorMessage = errorMessage,
                    chatMessages = chatMessages,
                    chatInput = chatInput,
                    chatSending = chatSending,
                    chatToolProgress = chatToolProgress,
                    chatError = chatError,
                    canUndoChat = lastUndoSnapshot != null,
                    onBack = { finish() },
                    onSelectScenario = { next ->
                        if (next == AiScenario.CUSTOM_TARGET) {
                            openCustomTargetPicker()
                        } else if (selectedScenario != next) {
                            selectedScenario = next
                            customTargetQuery = ""
                            // Clear previous report so the manual Start card is ready for the newly chosen scenario
                            report = null
                            errorMessage = null
                        }
                    },
                    onEditCustomTarget = ::openCustomTargetPicker,
                    onStartDiagnose = {
                        if (!aiConfig.isConfigured) {
                            launchQrSetupOnly()
                        } else {
                            runPipeline(triggerLlm = true)
                        }
                    },
                    onStartLocalPreCheckOnly = {
                        runPipeline(triggerLlm = false)
                    },
                    onScanQrSetup = ::launchQrSetupOnly,
                    onOpenSettings = { startActivity(AiSettingsActivity::class.intent) },
                    onPreviewPayload = { showPayloadPreview = true },
                    onExecuteSuggestion = ::executeSuggestionAction,
                    showShizukuQuickAuth = privSnap.shizukuRunning && (!privSnap.shizukuGranted || !privSnap.hasAllPermanent),
                    onQuickAuthorizeShizuku = ::quickAuthorizeShizuku,
                    onChatInputChange = { chatInput = it },
                    onSendChatMessage = { prompt ->
                        sendChatTurn(prompt)
                    },
                    onApplyChatProposal = { msgId ->
                        applyChatProposalById(msgId)
                    },
                    onUndoLastChatApply = ::undoLastChatProposal,
                    onClearChat = {
                        chatMessages.clear()
                        chatError = null
                        chatSanitizer = AiSanitizer(strict = aiConfig.sanitizeStrict)
                    },
                    onOpenPhoneQrChat = ::launchPhoneQrChat,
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
                                report = null
                                errorMessage = null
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
    }

    override fun onResume() {
        super.onResume()
        privSnap = SystemPrivilegeManager.inspect(this)
        val latest = AiConfig.fromStore(uiStore)
        if (latest.sanitizeStrict != aiConfig.sanitizeStrict && chatMessages.isEmpty()) {
            chatSanitizer = AiSanitizer(strict = latest.sanitizeStrict)
        }
        aiConfig = latest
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

    private fun launchQrSetupOnly() {
        launch {
            AiRemoteConfigController.showQrConfigDialog(this@AiDiagnosticsActivity) { synced ->
                aiConfig = synced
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

    // --- Tab 2: Conversational Config Assistant Actions ---

    private fun sendChatTurn(rawPrompt: String) {
        val trimmed = rawPrompt.trim()
        if (trimmed.isEmpty() || chatSending) return
        val cfg = AiConfig.fromStore(uiStore)
        aiConfig = cfg
        if (!cfg.isConfigured) {
            launchQrSetupOnly()
            return
        }
        chatInput = ""
        launch {
            executeChatTurnSuspend(trimmed)
        }
    }

    private suspend fun executeChatTurnSuspend(trimmedPrompt: String): Result<AiChatMessage> {
        return withContext(Dispatchers.Main) {
            if (chatSending) {
                return@withContext Result.failure(IllegalStateException("Busy"))
            }
            val cfg = AiConfig.fromStore(uiStore)
            aiConfig = cfg
            if (!cfg.isConfigured) {
                return@withContext Result.failure(IllegalStateException(getString(DesignR.string.opt_ai_error_missing_cfg)))
            }

            chatSending = true
            chatError = null
            chatToolProgress = null

            val historySnapshot = chatMessages.toList()
            val pendingUserMsg = AiChatMessage(
                isUser = true,
                text = trimmedPrompt,
                sanitizedTextForHistory = chatSanitizer.sanitizeText(trimmedPrompt),
            )
            chatMessages.add(pendingUserMsg)

            val res = AiConfigChatEngine.sendChatMessage(
                context = this@AiDiagnosticsActivity,
                config = cfg,
                history = historySnapshot,
                userRawMessage = trimmedPrompt,
                sanitizer = chatSanitizer,
                onToolProgress = { toolLabel ->
                    launch(Dispatchers.Main.immediate) {
                        chatToolProgress = toolLabel
                    }
                }
            )
            chatToolProgress = null
            chatSending = false

            res.fold(
                onSuccess = { (sanitizedUser, assistantReply) ->
                    val uIdx = chatMessages.indexOfFirst { it.id == pendingUserMsg.id }
                    if (uIdx >= 0) {
                        chatMessages[uIdx] = pendingUserMsg.copy(sanitizedTextForHistory = sanitizedUser)
                    }
                    chatMessages.add(assistantReply)
                    Result.success(assistantReply)
                },
                onFailure = { err ->
                    val errText = getString(DesignR.string.opt_ai_test_fail, err.message ?: err.toString())
                    chatError = errText
                    Result.failure(err)
                }
            )
        }
    }

    private fun applyChatProposalById(messageId: String) {
        launch {
            applyChatProposalSuspend(messageId)
        }
    }

    private suspend fun applyChatProposalSuspend(messageId: String): Result<Unit> {
        return withContext(Dispatchers.Main) {
            val idx = chatMessages.indexOfFirst { it.id == messageId }
            if (idx < 0) return@withContext Result.failure(IllegalArgumentException("Message not found"))
            val targetMsg = chatMessages[idx]
            val proposal = targetMsg.proposal ?: return@withContext Result.failure(IllegalArgumentException("No proposal"))

            val res = AiConfigChatEngine.applyProposal(this@AiDiagnosticsActivity, proposal)
            res.fold(
                onSuccess = { undoSnap ->
                    lastUndoSnapshot = undoSnap
                    lastAppliedMessageId = messageId
                    chatMessages[idx] = targetMsg.copy(applied = true, undone = false)
                    Toast.makeText(this@AiDiagnosticsActivity, DesignR.string.opt_ai_chat_applied_toast, Toast.LENGTH_SHORT).show()
                    Result.success(Unit)
                },
                onFailure = { err ->
                    val msg = err.message ?: err.toString()
                    chatError = msg
                    Toast.makeText(this@AiDiagnosticsActivity, msg, Toast.LENGTH_LONG).show()
                    Result.failure(err)
                }
            )
        }
    }

    private fun undoLastChatProposal() {
        launch {
            undoLastChatProposalSuspend()
        }
    }

    private suspend fun undoLastChatProposalSuspend(): Result<Unit> {
        return withContext(Dispatchers.Main) {
            val snap = lastUndoSnapshot ?: return@withContext Result.failure(IllegalStateException("Nothing to undo"))
            val res = AiConfigChatEngine.undoSnapshot(this@AiDiagnosticsActivity, snap)
            res.fold(
                onSuccess = {
                    lastUndoSnapshot = null
                    lastAppliedMessageId?.let { appliedId ->
                        val idx = chatMessages.indexOfFirst { it.id == appliedId }
                        if (idx >= 0) {
                            chatMessages[idx] = chatMessages[idx].copy(undone = true)
                        }
                    }
                    lastAppliedMessageId = null
                    Toast.makeText(this@AiDiagnosticsActivity, DesignR.string.opt_ai_chat_undone_toast, Toast.LENGTH_SHORT).show()
                    Result.success(Unit)
                },
                onFailure = { err ->
                    Toast.makeText(this@AiDiagnosticsActivity, err.message ?: err.toString(), Toast.LENGTH_LONG).show()
                    Result.failure(err)
                }
            )
        }
    }

    private fun launchPhoneQrChat() {
        if (!aiConfig.isConfigured) {
            launchQrSetupOnly()
            return
        }
        launch {
            AiRemoteChatController.showQrChatDialog(
                activity = this@AiDiagnosticsActivity,
                queryMessages = { chatMessages.toList() },
                queryBusy = { chatSending },
                canUndo = { lastUndoSnapshot != null },
                onSendPrompt = { prompt ->
                    val deferred = CompletableDeferred<Result<AiChatMessage>>()
                    launch(Dispatchers.Main) {
                        deferred.complete(executeChatTurnSuspend(prompt))
                    }
                    deferred.await()
                },
                onApplyMessage = { id ->
                    val deferred = CompletableDeferred<Result<Unit>>()
                    launch(Dispatchers.Main) {
                        deferred.complete(applyChatProposalSuspend(id))
                    }
                    deferred.await()
                },
                onUndoLast = {
                    val deferred = CompletableDeferred<Result<Unit>>()
                    launch(Dispatchers.Main) {
                        deferred.complete(undoLastChatProposalSuspend())
                    }
                    deferred.await()
                }
            )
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
            "open_connections" -> startActivity(ConnectionsActivity::class.intent)
            "close_all_connections" -> {
                launch {
                    runCatching {
                        withClash { closeAllConnections() }
                        Toast.makeText(
                            this@AiDiagnosticsActivity,
                            DesignR.string.opt_ai_act_done_close_conns,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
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
    activeTab: AiHubTab,
    onSelectTab: (AiHubTab) -> Unit,
    aiConfig: AiConfig,
    scenario: AiScenario,
    customTargetQuery: String,
    bundle: AiCollectedBundle?,
    collecting: Boolean,
    analyzing: Boolean,
    activeToolCallText: String?,
    report: AiDiagnosisReport?,
    errorMessage: String?,
    chatMessages: List<AiChatMessage>,
    chatInput: String,
    chatSending: Boolean,
    chatToolProgress: String?,
    chatError: String?,
    canUndoChat: Boolean,
    onBack: () -> Unit,
    onSelectScenario: (AiScenario) -> Unit,
    onEditCustomTarget: () -> Unit,
    onStartDiagnose: () -> Unit,
    onStartLocalPreCheckOnly: () -> Unit,
    onScanQrSetup: () -> Unit,
    onOpenSettings: () -> Unit,
    onPreviewPayload: () -> Unit,
    onExecuteSuggestion: (AiSuggestion) -> Unit,
    showShizukuQuickAuth: Boolean = false,
    onQuickAuthorizeShizuku: () -> Unit = {},
    onChatInputChange: (String) -> Unit,
    onSendChatMessage: (String) -> Unit,
    onApplyChatProposal: (String) -> Unit,
    onUndoLastChatApply: () -> Unit,
    onClearChat: () -> Unit,
    onOpenPhoneQrChat: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val firstFocus = remember { FocusRequester() }
    val diagBusy = collecting || analyzing

    HudBackground(active = diagBusy || chatSending || report != null) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    modifier = Modifier.tvTopBarDownTarget(target = firstFocus),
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
                                text = stringResource(
                                    if (activeTab == AiHubTab.DIAGNOSE) DesignR.string.opt_ai_diag_title
                                    else DesignR.string.opt_ai_tab_chat
                                ),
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
                        if (activeTab == AiHubTab.CHAT) {
                            if (canUndoChat) {
                                IconButton(
                                    onClick = onUndoLastChatApply,
                                    modifier = Modifier.tvFocusHighlight(24)
                                ) {
                                    Icon(
                                        Icons.Rounded.Undo,
                                        contentDescription = stringResource(DesignR.string.opt_ai_chat_btn_undo),
                                        tint = ext.warning
                                    )
                                }
                            }
                            if (chatMessages.isNotEmpty()) {
                                IconButton(
                                    onClick = onClearChat,
                                    enabled = !chatSending,
                                    modifier = Modifier.tvFocusHighlight(24)
                                ) {
                                    Icon(
                                        Icons.Rounded.DeleteSweep,
                                        contentDescription = stringResource(DesignR.string.opt_ai_chat_clear),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        } else {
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
                        if (activeTab == AiHubTab.DIAGNOSE && (report != null || bundle != null)) {
                            IconButton(
                                onClick = onStartDiagnose,
                                enabled = !diagBusy,
                                modifier = Modifier.tvFocusHighlight(24)
                            ) {
                                if (diagBusy) {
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
                    }
                )
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .imePadding()
            ) {
                // Top Segmented Hub Switcher: [Smart Diagnostics] | [AI Config Chat]
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                ) {
                    val tabs = listOf(
                        Triple(AiHubTab.DIAGNOSE, stringResource(DesignR.string.opt_ai_tab_diagnose), Icons.Rounded.HealthAndSafety),
                        Triple(AiHubTab.CHAT, stringResource(DesignR.string.opt_ai_tab_chat), Icons.Rounded.AutoAwesome),
                    )
                    tabs.forEachIndexed { idx, (tab, title, icon) ->
                        val selected = activeTab == tab
                        val accent = if (tab == AiHubTab.CHAT) ext.accentViolet else ext.accentCyan
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) accent.copy(alpha = if (ext.isDark) 0.18f else 0.12f) else ext.recessedSurface,
                            border = BorderStroke(
                                width = if (selected) 1.2.dp else 0.8.dp,
                                color = if (selected) accent.copy(alpha = 0.72f) else ext.cardBorder
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .then(if (idx == 0) Modifier.focusRequester(firstFocus) else Modifier)
                                .clip(RoundedCornerShape(12.dp))
                                .tvFocusHighlight(12)
                                .bouncyClickable(pressedScale = 0.97f) { onSelectTab(tab) }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                when (activeTab) {
                    AiHubTab.DIAGNOSE -> DiagnoseModePane(
                        aiConfig = aiConfig,
                        scenario = scenario,
                        customTargetQuery = customTargetQuery,
                        bundle = bundle,
                        collecting = collecting,
                        analyzing = analyzing,
                        activeToolCallText = activeToolCallText,
                        report = report,
                        errorMessage = errorMessage,
                        showShizukuQuickAuth = showShizukuQuickAuth,
                        onQuickAuthorizeShizuku = onQuickAuthorizeShizuku,
                        onSelectScenario = onSelectScenario,
                        onEditCustomTarget = onEditCustomTarget,
                        onStartDiagnose = onStartDiagnose,
                        onStartLocalPreCheckOnly = onStartLocalPreCheckOnly,
                        onScanQrSetup = onScanQrSetup,
                        onOpenSettings = onOpenSettings,
                        onPreviewPayload = onPreviewPayload,
                        onExecuteSuggestion = onExecuteSuggestion,
                    )

                    AiHubTab.CHAT -> AiConfigChatPane(
                        aiConfig = aiConfig,
                        messages = chatMessages,
                        inputText = chatInput,
                        sending = chatSending,
                        toolProgress = chatToolProgress,
                        errorText = chatError,
                        onInputChange = onChatInputChange,
                        onSend = onSendChatMessage,
                        onApplyProposal = onApplyChatProposal,
                        onUndo = onUndoLastChatApply,
                        onScanQrSetup = onScanQrSetup,
                        onOpenSettings = onOpenSettings,
                        onOpenPhoneQrChat = onOpenPhoneQrChat,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiagnoseModePane(
    aiConfig: AiConfig,
    scenario: AiScenario,
    customTargetQuery: String,
    bundle: AiCollectedBundle?,
    collecting: Boolean,
    analyzing: Boolean,
    activeToolCallText: String?,
    report: AiDiagnosisReport?,
    errorMessage: String?,
    showShizukuQuickAuth: Boolean,
    onQuickAuthorizeShizuku: () -> Unit,
    onSelectScenario: (AiScenario) -> Unit,
    onEditCustomTarget: () -> Unit,
    onStartDiagnose: () -> Unit,
    onStartLocalPreCheckOnly: () -> Unit,
    onScanQrSetup: () -> Unit,
    onOpenSettings: () -> Unit,
    onPreviewPayload: () -> Unit,
    onExecuteSuggestion: (AiSuggestion) -> Unit,
) {
    val ext = LocalCmfaColors.current
    val isTv = TvDeviceInfo.isTelevisionHardware(LocalContext.current)
    val listState = rememberLazyListState()
    val busy = collecting || analyzing
    val compactBtnPadding = PaddingValues(horizontal = 12.dp, vertical = 11.dp)

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        // 1. Scenario Selector Bar (selecting only updates state — never auto-runs)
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
                    scenarios.forEach { (sc, label, icon) ->
                        HudFilterPill(
                            label = label,
                            selected = scenario == sc,
                            onClick = { if (!busy) onSelectScenario(sc) },
                            leadingIcon = icon,
                            accentColor = if (sc == AiScenario.CUSTOM_TARGET) ext.accentViolet else ext.accentCyan,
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

        // 2. Manual Start Card OR Analyzing Progress Card
        if (busy) {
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
        } else if (!aiConfig.isConfigured) {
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
                        if (isTv) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                val qrInt = remember { MutableInteractionSource() }
                                Button(
                                    onClick = onScanQrSetup,
                                    interactionSource = qrInt,
                                    contentPadding = compactBtnPadding,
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
                                    contentPadding = compactBtnPadding,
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
                        } else {
                            val cfgInt = remember { MutableInteractionSource() }
                            Button(
                                onClick = onOpenSettings,
                                interactionSource = cfgInt,
                                contentPadding = compactBtnPadding,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .pressScale(cfgInt, 0.96f)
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

                        val localInt = remember { MutableInteractionSource() }
                        OutlinedButton(
                            onClick = onStartLocalPreCheckOnly,
                            interactionSource = localInt,
                            contentPadding = compactBtnPadding,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .pressScale(localInt, 0.96f)
                                .tvFocusHighlight(12)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = stringResource(DesignR.string.opt_ai_btn_local_precheck_only),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        } else if (report == null) {
            // Manual Start Launch Card when configured and waiting for user confirmation
            item(key = "ready_to_start") {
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
                            HudIconBadge(icon = Icons.Rounded.RocketLaunch, tint = ext.accentCyan)
                            Text(
                                text = stringResource(DesignR.string.opt_ai_ready_card_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Text(
                            text = stringResource(DesignR.string.opt_ai_ready_card_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val startInt = remember { MutableInteractionSource() }
                        Button(
                            onClick = onStartDiagnose,
                            interactionSource = startInt,
                            contentPadding = compactBtnPadding,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .pressScale(startInt, 0.96f)
                                .tvFocusHighlight(12)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(DesignR.string.opt_ai_btn_start_diag),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        val localInt = remember { MutableInteractionSource() }
                        OutlinedButton(
                            onClick = onStartLocalPreCheckOnly,
                            interactionSource = localInt,
                            contentPadding = compactBtnPadding,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .pressScale(localInt, 0.96f)
                                .tvFocusHighlight(12)
                        ) {
                            Icon(Icons.Rounded.FactCheck, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = stringResource(DesignR.string.opt_ai_btn_local_precheck_only),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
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
                            SelectionContainer(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = errorMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            val retryInt = remember { MutableInteractionSource() }
                            FilledTonalButton(
                                onClick = onStartDiagnose,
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

        // 4. Local Pre-Checks Section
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AiConfigChatPane(
    aiConfig: AiConfig,
    messages: List<AiChatMessage>,
    inputText: String,
    sending: Boolean,
    toolProgress: String?,
    errorText: String?,
    onInputChange: (String) -> Unit,
    onSend: (String) -> Unit,
    onApplyProposal: (String) -> Unit,
    onUndo: () -> Unit,
    onScanQrSetup: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPhoneQrChat: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val isTv = TvDeviceInfo.isTelevisionHardware(LocalContext.current)
    val listState = rememberLazyListState()
    val compactBtnPadding = PaddingValues(horizontal = 12.dp, vertical = 11.dp)
    var inputExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(messages.size, sending) {
        if (messages.isNotEmpty()) {
            delay(40)
            runCatching { listState.animateScrollToItem(messages.lastIndex) }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val expandedFieldMaxHeight = (maxHeight * 0.56f).coerceIn(150.dp, 340.dp)
        Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            // Privacy guarantee & quick requirement chips card
            item(key = "chat_welcome") {
                HudGlassSurface(
                    cornerRadius = 15.dp,
                    highlighted = messages.isEmpty(),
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
                            Icon(
                                imageVector = Icons.Rounded.Shield,
                                contentDescription = null,
                                tint = ext.success,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(DesignR.string.opt_ai_chat_welcome_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Text(
                            text = stringResource(DesignR.string.opt_ai_chat_welcome_desc),
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 17.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        if (!aiConfig.isConfigured) {
                            if (isTv) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Button(
                                        onClick = onScanQrSetup,
                                        contentPadding = compactBtnPadding,
                                        shape = RoundedCornerShape(11.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .tvFocusHighlight(11)
                                    ) {
                                        Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text(stringResource(DesignR.string.opt_ai_qr_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    FilledTonalButton(
                                        onClick = onOpenSettings,
                                        contentPadding = compactBtnPadding,
                                        shape = RoundedCornerShape(11.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .tvFocusHighlight(11)
                                    ) {
                                        Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text(stringResource(DesignR.string.opt_ai_btn_manual_config), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            } else {
                                Button(
                                    onClick = onOpenSettings,
                                    contentPadding = compactBtnPadding,
                                    shape = RoundedCornerShape(11.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .tvFocusHighlight(11)
                                ) {
                                    Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text(stringResource(DesignR.string.opt_ai_btn_manual_config), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        } else {
                            val quickPrompts = listOf(
                                stringResource(DesignR.string.opt_ai_chat_q1),
                                stringResource(DesignR.string.opt_ai_chat_q2),
                                stringResource(DesignR.string.opt_ai_chat_q3),
                                stringResource(DesignR.string.opt_ai_chat_q4),
                                stringResource(DesignR.string.opt_ai_chat_q5),
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                quickPrompts.forEach { q ->
                                    HudFilterPill(
                                        label = q,
                                        selected = false,
                                        onClick = { if (!sending) onSend(q) },
                                        leadingIcon = Icons.Rounded.AutoFixHigh,
                                        accentColor = ext.accentViolet,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            itemsIndexed(messages, key = { _, m -> m.id }) { _, msg ->
                if (msg.isUser) {
                    Row(
                        horizontalArrangement = Arrangement.End,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Surface(
                            shape = RoundedCornerShape(topStart = 14.dp, topEnd = 4.dp, bottomStart = 14.dp, bottomEnd = 14.dp),
                            color = ext.accentCyan.copy(alpha = if (ext.isDark) 0.17f else 0.12f),
                            border = BorderStroke(0.9.dp, ext.accentCyan.copy(alpha = 0.55f)),
                            modifier = Modifier.widthIn(max = 520.dp)
                        ) {
                            SelectionContainer {
                                Text(
                                    text = msg.text,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp)
                                )
                            }
                        }
                    }
                } else {
                    HudGlassSurface(
                        cornerRadius = 15.dp,
                        highlighted = msg.proposal != null && !msg.applied,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        SelectionContainer {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = msg.text,
                                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                                    color = MaterialTheme.colorScheme.onSurface
                                )

                                if (msg.toolTraces.isNotEmpty()) {
                                    Surface(
                                        shape = RoundedCornerShape(9.dp),
                                        color = ext.terminalBg,
                                        border = BorderStroke(0.7.dp, ext.cardBorder),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            msg.toolTraces.forEachIndexed { i, tr ->
                                                Text(
                                                    text = "${i + 1}. ${tr.toolName}(${tr.argsSummary}) → ${tr.resultSummary}",
                                                    style = HudMonoTextStyle.copy(fontSize = 10.sp),
                                                    color = Color(0xFF93C5FD)
                                                )
                                            }
                                        }
                                    }
                                }

                                val prop = msg.proposal
                                if (prop != null && prop.hasAnyMutation) {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = ext.recessedSurface,
                                        border = BorderStroke(0.9.dp, ext.accentViolet.copy(alpha = 0.45f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            DisableSelection {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    modifier = Modifier.fillMaxWidth()
                                                ) {
                                                    Text(
                                                        text = stringResource(DesignR.string.opt_ai_chat_diff_title),
                                                        style = MaterialTheme.typography.labelLarge,
                                                        fontWeight = FontWeight.Bold,
                                                        color = ext.accentCyan,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    if (prop.yamlValidationPassed) {
                                                        HudTechBadge(
                                                            text = stringResource(DesignR.string.opt_ai_chat_yaml_ok),
                                                            accent = ext.success
                                                        )
                                                    }
                                                }
                                            }

                                            Surface(
                                                shape = RoundedCornerShape(9.dp),
                                                color = ext.terminalBg,
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Column(
                                                    modifier = Modifier.padding(10.dp),
                                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    prop.diffLines.forEach { dLine ->
                                                        val lineColor = when {
                                                            dLine.startsWith("+") -> Color(0xFF34D399)
                                                            dLine.startsWith("-") -> Color(0xFFFB7185)
                                                            else -> Color(0xFF7DD3FC)
                                                        }
                                                        Text(
                                                            text = dLine,
                                                            style = HudMonoTextStyle.copy(fontSize = 11.sp, lineHeight = 16.sp),
                                                            color = lineColor
                                                        )
                                                    }
                                                }
                                            }

                                            if (!prop.yamlValidationPassed && prop.validationWarning.isNotBlank()) {
                                                Text(
                                                    text = prop.validationWarning,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = ext.danger
                                                )
                                            }

                                            DisableSelection {
                                                Row(
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    modifier = Modifier.fillMaxWidth()
                                                ) {
                                                    if (msg.applied && !msg.undone) {
                                                        HudTechBadge(
                                                            text = "✓ " + stringResource(DesignR.string.opt_ai_chat_btn_applied),
                                                            accent = ext.success
                                                        )
                                                        Spacer(Modifier.weight(1f))
                                                        OutlinedButton(
                                                            onClick = onUndo,
                                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                                            shape = RoundedCornerShape(10.dp),
                                                            modifier = Modifier.tvFocusHighlight(10)
                                                        ) {
                                                            Icon(Icons.Rounded.Undo, contentDescription = null, modifier = Modifier.size(15.dp))
                                                            Spacer(Modifier.width(4.dp))
                                                            Text(
                                                                text = stringResource(DesignR.string.opt_ai_chat_btn_undo),
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis
                                                            )
                                                        }
                                                    } else {
                                                        val appInt = remember { MutableInteractionSource() }
                                                        Button(
                                                            onClick = { onApplyProposal(msg.id) },
                                                            enabled = prop.yamlValidationPassed,
                                                            interactionSource = appInt,
                                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
                                                            shape = RoundedCornerShape(10.dp),
                                                            modifier = Modifier
                                                                .pressScale(appInt, 0.95f)
                                                                .tvFocusHighlight(10)
                                                        ) {
                                                            Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                                            Spacer(Modifier.width(5.dp))
                                                            Text(
                                                                text = stringResource(DesignR.string.opt_ai_chat_btn_apply),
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
                }
            }

            if (sending) {
                item(key = "chat_sending") {
                    HudGlassSurface(cornerRadius = 14.dp, highlighted = true, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(13.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.2.dp,
                                color = ext.accentViolet
                            )
                            Text(
                                text = if (!toolProgress.isNullOrBlank()) {
                                    stringResource(DesignR.string.opt_ai_tool_running_fmt, toolProgress)
                                } else {
                                    stringResource(DesignR.string.opt_ai_chat_thinking)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = ext.accentCyan
                            )
                        }
                    }
                }
            }

            if (!errorText.isNullOrBlank()) {
                item(key = "chat_error") {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = ext.danger.copy(alpha = 0.14f),
                        border = BorderStroke(0.9.dp, ext.danger.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        SelectionContainer {
                            Text(
                                text = errorText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }
            }
        }

        // Bottom Input Bar (Auto-expanding multi-line + Explicit Expand/Collapse + TV Confirm-to-Edit)
        Surface(
            color = ext.cardSurfaceElevated,
            border = BorderStroke(0.8.dp, ext.cardBorder),
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
        ) {
            if (inputExpanded) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(DesignR.string.opt_ai_chat_input_expanded_title),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = ext.accentCyan,
                            modifier = Modifier.weight(1f)
                        )
                        if (inputText.isNotEmpty()) {
                            Text(
                                text = "${inputText.length}",
                                style = HudMonoTextStyle.copy(fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            IconButton(
                                onClick = { onInputChange("") },
                                modifier = Modifier
                                    .size(32.dp)
                                    .tvFocusHighlight(10)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Clear,
                                    contentDescription = stringResource(DesignR.string.opt_ai_chat_clear_input),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                        IconButton(
                            onClick = { inputExpanded = false },
                            modifier = Modifier
                                .size(32.dp)
                                .tvFocusHighlight(10)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CloseFullscreen,
                                contentDescription = stringResource(DesignR.string.opt_ai_chat_collapse_input),
                                tint = ext.accentCyan,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    TvOutlinedTextField(
                        value = inputText,
                        onValueChange = onInputChange,
                        placeholder = {
                            Text(text = stringResource(DesignR.string.opt_ai_chat_input_hint))
                        },
                        singleLine = false,
                        minLines = 6,
                        maxLines = 14,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = expandedFieldMaxHeight)
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (isTv) {
                            IconButton(
                                onClick = onOpenPhoneQrChat,
                                modifier = Modifier
                                    .size(40.dp)
                                    .tvFocusHighlight(12)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.QrCode2,
                                    contentDescription = stringResource(DesignR.string.opt_ai_chat_qr_btn),
                                    tint = ext.accentCyan
                                )
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        val sendInt = remember { MutableInteractionSource() }
                        Button(
                            onClick = {
                                inputExpanded = false
                                onSend(inputText)
                            },
                            enabled = !sending && inputText.isNotBlank(),
                            interactionSource = sendInt,
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .pressScale(sendInt, 0.95f)
                                .tvFocusHighlight(12)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.Send,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(text = stringResource(DesignR.string.opt_ai_chat_send))
                        }
                    }
                }
            } else {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    if (isTv) {
                        IconButton(
                            onClick = onOpenPhoneQrChat,
                            modifier = Modifier
                                .padding(bottom = 4.dp)
                                .size(40.dp)
                                .tvFocusHighlight(12)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.QrCode2,
                                contentDescription = stringResource(DesignR.string.opt_ai_chat_qr_btn),
                                tint = ext.accentCyan
                            )
                        }
                    }

                    TvOutlinedTextField(
                        value = inputText,
                        onValueChange = onInputChange,
                        placeholder = {
                            Text(
                                text = stringResource(DesignR.string.opt_ai_chat_input_hint),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        singleLine = false,
                        minLines = 1,
                        maxLines = 5,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    )

                    IconButton(
                        onClick = { inputExpanded = true },
                        modifier = Modifier
                            .padding(bottom = 4.dp)
                            .size(38.dp)
                            .tvFocusHighlight(10)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.OpenInFull,
                            contentDescription = stringResource(DesignR.string.opt_ai_chat_expand_input),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp)
                        )
                    }

                    val sendInt = remember { MutableInteractionSource() }
                    Button(
                        onClick = { onSend(inputText) },
                        enabled = !sending && inputText.isNotBlank(),
                        interactionSource = sendInt,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .padding(bottom = 2.dp)
                            .pressScale(sendInt, 0.95f)
                            .tvFocusHighlight(12)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.Send,
                            contentDescription = stringResource(DesignR.string.opt_ai_chat_send),
                            modifier = Modifier.size(17.dp)
                        )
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
        SelectionContainer {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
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
                        DisableSelection {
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
                }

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

                if (report.toolTraces.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        DisableSelection {
                            Text(
                                text = stringResource(DesignR.string.opt_ai_tool_trace_title, report.toolTraces.size),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = ext.accentCyan
                            )
                        }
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

                if (report.evidence.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        DisableSelection {
                            Text(
                                text = stringResource(DesignR.string.opt_ai_evidence_title),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = ext.accentCyan
                            )
                        }
                        report.evidence.forEach { ev ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                DisableSelection {
                                    Text("•", color = ext.accentCyan, fontWeight = FontWeight.Bold)
                                }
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

                if (report.suggestions.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        DisableSelection {
                            Text(
                                text = stringResource(DesignR.string.opt_ai_suggestions_title),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = ext.accentCyan
                            )
                        }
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
                                        DisableSelection {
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
                    text = stringResource(DesignR.string.ok),
                    icon = Icons.Rounded.Check,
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
        "open_connections" -> stringResource(DesignR.string.opt_ai_act_open_connections)
        "close_all_connections" -> stringResource(DesignR.string.opt_ai_act_close_all_conns)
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
                SelectionContainer {
                    Text(
                        text = jsonText,
                        style = HudMonoTextStyle.copy(fontSize = 10.5.sp, lineHeight = 15.sp),
                        color = Color(0xFFE2E8F0)
                    )
                }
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
