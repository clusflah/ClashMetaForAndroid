package com.github.kr328.clash

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AltRoute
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.getSystemService
import com.github.kr328.clash.ai.*
import com.github.kr328.clash.common.util.TvDeviceInfo
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.HudComposeDialog
import com.github.kr328.clash.ui.HudModalPrimaryButton
import com.github.kr328.clash.ui.HudModalSecondaryButton
import com.github.kr328.clash.ui.TvWirelessAdbGrantDialog
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.NetworkIpUtils
import kotlinx.coroutines.launch

class AiSettingsActivity : BaseComposeActivity() {

    private val providerDrafts = mutableStateMapOf<String, AiProviderSavedProfile>()
    private var currentSlotKey by mutableStateOf("custom")

    private var baseUrl by mutableStateOf("")
    private var apiKey by mutableStateOf("")
    private var modelName by mutableStateOf("")
    private var routeMode by mutableStateOf(AiConfig.ROUTE_AUTO)
    private var sanitizeStrict by mutableStateOf(true)
    private var enableTools by mutableStateOf(true)

    private var testing by mutableStateOf(false)
    private var fetchingModels by mutableStateOf(false)
    private val fetchedModelsBySlot = mutableStateMapOf<String, List<String>>()
    private var showModelPickerDialog by mutableStateOf(false)
    private var statusBanner by mutableStateOf<Pair<Boolean, String>?>(null)

    private var privSnap by mutableStateOf(SystemPrivilegeSnapshot())
    private var grantingShizuku by mutableStateOf(false)
    private var showAdbGrantDialog by mutableStateOf(false)
    private var unregisterShizukuListeners: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadFromStore()
        privSnap = SystemPrivilegeManager.inspect(this)
        unregisterShizukuListeners = SystemPrivilegeManager.registerBinderListeners {
            runOnUiThread {
                privSnap = SystemPrivilegeManager.inspect(this@AiSettingsActivity)
            }
        }

        setContent {
            CmfaTheme {
                AiSettingsScreen(
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    modelName = modelName,
                    routeMode = routeMode,
                    sanitizeStrict = sanitizeStrict,
                    enableTools = enableTools,
                    savedKeySlots = providerDrafts.filterValues { it.apiKey.isNotBlank() }.keys,
                    testing = testing,
                    fetchingModels = fetchingModels,
                    fetchedModelCount = fetchedModelsBySlot[currentSlotKey]?.size ?: 0,
                    statusBanner = statusBanner,
                    privSnap = privSnap,
                    grantingShizuku = grantingShizuku,
                    onBack = { finish() },
                    onScanQr = {
                        launch {
                            AiRemoteConfigController.showQrConfigDialog(this@AiSettingsActivity) { synced ->
                                reloadSavedProfilesAndApply(synced)
                                statusBanner = true to getString(DesignR.string.opt_ai_qr_saved, synced.model)
                            }
                        }
                    },
                    onSelectPreset = ::handleSelectPreset,
                    onBaseUrlChange = ::handleBaseUrlChange,
                    onApiKeyChange = {
                        apiKey = it
                        syncCurrentDraft()
                    },
                    onModelChange = {
                        modelName = it
                        syncCurrentDraft()
                    },
                    onRouteModeChange = {
                        routeMode = it
                        syncCurrentDraft()
                    },
                    onSanitizeChange = {
                        sanitizeStrict = it
                        uiStore.aiSanitizeStrict = it
                    },
                    onEnableToolsChange = {
                        enableTools = it
                        uiStore.aiEnableTools = it
                    },
                    onFetchModels = ::handleFetchModelsOnline,
                    onTest = ::runConnectionTest,
                    onSave = {
                        val cfg = currentConfig()
                        if (!cfg.isConfigured) {
                            statusBanner = false to getString(DesignR.string.opt_ai_error_missing_cfg)
                            Toast.makeText(this, DesignR.string.opt_ai_error_missing_cfg, Toast.LENGTH_SHORT).show()
                            return@AiSettingsScreen
                        }
                        persistAllDraftsAndCurrent(cfg)
                        Toast.makeText(this, DesignR.string.opt_ai_saved_toast, Toast.LENGTH_SHORT).show()
                        statusBanner = true to getString(DesignR.string.opt_ai_saved_toast)
                    },
                    onClear = {
                        val urlToClear = baseUrl.trim()
                        providerDrafts.remove(currentSlotKey)
                        AiConfig.clearProviderFromStore(uiStore, urlToClear)
                        AiConfig.saveProviderProfilesMap(uiStore, providerDrafts)
                        baseUrl = ""
                        apiKey = ""
                        modelName = ""
                        currentSlotKey = "custom"
                        statusBanner = null
                        Toast.makeText(this, DesignR.string.opt_ai_cleared_toast, Toast.LENGTH_SHORT).show()
                    },
                    onGrantShizukuPermanent = ::handleShizukuPermanentGrant,
                    onOpenAdbGrantDialog = { showAdbGrantDialog = true },
                    onRepairEnableA11y = {
                        runToolkitRepair(DesignR.string.opt_priv_fix_a11y_done) {
                            SystemPrivilegeManager.enableAccessibilityServiceDirectly(this@AiSettingsActivity)
                        }
                    },
                    onRepairClearGlobalProxy = {
                        runToolkitRepair(DesignR.string.opt_priv_fix_proxy_done) {
                            SystemPrivilegeManager.clearGlobalHttpProxy(this@AiSettingsActivity)
                        }
                    },
                    onRepairCaptivePortal = {
                        runToolkitRepair(DesignR.string.opt_priv_fix_portal_done) {
                            SystemPrivilegeManager.fixTvCaptivePortalUrls(this@AiSettingsActivity)
                        }
                    },
                    onRepairDisablePrivateDns = {
                        runToolkitRepair(DesignR.string.opt_priv_fix_pdns_done) {
                            SystemPrivilegeManager.disablePrivateDns(this@AiSettingsActivity)
                        }
                    },
                )

                if (showModelPickerDialog) {
                    val models = fetchedModelsBySlot[currentSlotKey].orEmpty()
                    AiModelPickerDialog(
                        models = models,
                        currentModel = modelName,
                        onRefresh = { handleFetchModelsOnline(forceRefresh = true) },
                        refreshing = fetchingModels,
                        onSelectModel = { picked ->
                            modelName = picked
                            syncCurrentDraft()
                            showModelPickerDialog = false
                            statusBanner = true to getString(DesignR.string.opt_ai_model_selected_fmt, picked)
                        },
                        onDismiss = { showModelPickerDialog = false }
                    )
                }

                if (showAdbGrantDialog) {
                    if (TvDeviceInfo.isTelevisionHardware(this@AiSettingsActivity)) {
                        LanAdbGrantDialog(
                            commandsText = remember { SystemPrivilegeManager.buildLanAdbGrantCommands(this@AiSettingsActivity) },
                            singleLineText = remember { SystemPrivilegeManager.buildSingleShellGrantLine(packageName) },
                            onCopy = { text ->
                                val clip = ClipData.newPlainText("cmfa_adb_grant", text)
                                getSystemService<ClipboardManager>()?.setPrimaryClip(clip)
                                Toast.makeText(this@AiSettingsActivity, DesignR.string.opt_priv_adb_copy_toast, Toast.LENGTH_SHORT).show()
                            },
                            onDismiss = {
                                showAdbGrantDialog = false
                                privSnap = SystemPrivilegeManager.inspect(this@AiSettingsActivity)
                            }
                        )
                    } else {
                        TvWirelessAdbGrantDialog(
                            uiStore = uiStore,
                            onDismiss = {
                                showAdbGrantDialog = false
                                privSnap = SystemPrivilegeManager.inspect(this@AiSettingsActivity)
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        privSnap = SystemPrivilegeManager.inspect(this)
    }

    override fun onDestroy() {
        unregisterShizukuListeners?.invoke()
        unregisterShizukuListeners = null
        super.onDestroy()
    }

    private fun loadFromStore() {
        providerDrafts.clear()
        providerDrafts.putAll(AiConfig.loadAllProviderProfiles(uiStore))
        applyConfigToFields(AiConfig.fromStore(uiStore))
    }

    private fun reloadSavedProfilesAndApply(cfg: AiConfig) {
        providerDrafts.clear()
        providerDrafts.putAll(AiConfig.loadAllProviderProfiles(uiStore))
        applyConfigToFields(cfg)
    }

    private fun applyConfigToFields(cfg: AiConfig) {
        baseUrl = cfg.baseUrl
        apiKey = cfg.apiKey
        modelName = cfg.model
        routeMode = cfg.routeMode
        sanitizeStrict = cfg.sanitizeStrict
        enableTools = cfg.enableTools
        currentSlotKey = AiConfig.resolveProviderKey(cfg.baseUrl)
        syncCurrentDraft()
    }

    private fun syncCurrentDraft() {
        val cleanUrl = baseUrl.trim()
        if (cleanUrl.isBlank()) return
        val slot = AiConfig.resolveProviderKey(cleanUrl)
        currentSlotKey = slot
        providerDrafts[slot] = AiProviderSavedProfile(
            baseUrl = cleanUrl,
            apiKey = apiKey.trim(),
            model = modelName.trim(),
            routeMode = routeMode.ifBlank { AiConfig.ROUTE_AUTO },
        )
    }

    private fun persistAllDraftsAndCurrent(cfg: AiConfig) {
        syncCurrentDraft()
        AiConfig.saveProviderProfilesMap(uiStore, providerDrafts)
        AiConfig.saveToStore(uiStore, cfg)
    }

    private fun defaultUrlForPreset(preset: AiProviderPreset): String {
        return if (preset.id == "ollama") {
            val lanPrefix = NetworkIpUtils.listLanIpv4Addresses().firstOrNull()
                ?.substringBeforeLast('.', "192.168.1")
                ?: "192.168.1"
            "http://$lanPrefix.100:11434/v1"
        } else {
            preset.baseUrl
        }
    }

    private fun handleSelectPreset(preset: AiProviderPreset) {
        // 1. Preserve edits made on the previous provider before switching
        syncCurrentDraft()

        // 2. Load the target provider's independent saved profile (key + custom model + route)
        val saved = providerDrafts[preset.id]
        currentSlotKey = preset.id
        baseUrl = saved?.baseUrl?.takeIf { it.isNotBlank() } ?: defaultUrlForPreset(preset)
        apiKey = saved?.apiKey.orEmpty()
        modelName = saved?.model?.takeIf { it.isNotBlank() } ?: preset.defaultModel
        routeMode = saved?.routeMode?.takeIf { it.isNotBlank() } ?: preset.recommendedRoute
        statusBanner = null
    }

    private fun handleBaseUrlChange(newUrl: String) {
        val knownIds = AI_PROVIDER_PRESETS.mapTo(HashSet()) { it.id }
        val newSlot = AiConfig.resolveProviderKey(newUrl)
        if (newSlot != currentSlotKey && newSlot in knownIds && currentSlotKey in knownIds) {
            // User pasted another known provider's URL directly; isolate keys across slots
            syncCurrentDraft()
            val saved = providerDrafts[newSlot]
            currentSlotKey = newSlot
            baseUrl = newUrl
            apiKey = saved?.apiKey.orEmpty()
            if (!saved?.model.isNullOrBlank()) {
                modelName = saved!!.model
            }
            statusBanner = null
        } else {
            baseUrl = newUrl
            currentSlotKey = newSlot
            syncCurrentDraft()
        }
    }

    private fun currentConfig() = AiConfig(
        baseUrl = baseUrl.trim(),
        apiKey = apiKey.trim(),
        model = modelName.trim(),
        routeMode = routeMode,
        sanitizeStrict = sanitizeStrict,
        enableTools = enableTools,
    )

    private fun handleFetchModelsOnline(forceRefresh: Boolean = false) {
        if (fetchingModels) return
        val cleanUrl = baseUrl.trim()
        if (cleanUrl.isEmpty()) {
            val msg = getString(DesignR.string.opt_ai_error_missing_cfg)
            statusBanner = false to msg
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            return
        }
        val cached = fetchedModelsBySlot[currentSlotKey]
        if (!forceRefresh && !cached.isNullOrEmpty()) {
            showModelPickerDialog = true
            return
        }
        val cfg = currentConfig()
        launch {
            fetchingModels = true
            statusBanner = true to getString(DesignR.string.opt_ai_fetching_models)
            try {
                val res = try {
                    AiApiClient.fetchModels(this@AiSettingsActivity, cfg)
                } catch (t: Throwable) {
                    Result.failure(t)
                }
                res.fold(
                    onSuccess = { list ->
                        if (list.isEmpty()) {
                            val msg = getString(DesignR.string.opt_ai_fetch_models_empty)
                            statusBanner = false to msg
                            Toast.makeText(this@AiSettingsActivity, msg, Toast.LENGTH_SHORT).show()
                        } else {
                            fetchedModelsBySlot[currentSlotKey] = list
                            statusBanner = null
                            showModelPickerDialog = true
                        }
                    },
                    onFailure = { err ->
                        val msg = getString(DesignR.string.opt_ai_fetch_models_fail, err.message ?: err.toString())
                        statusBanner = false to msg
                        Toast.makeText(this@AiSettingsActivity, msg, Toast.LENGTH_LONG).show()
                    }
                )
            } finally {
                fetchingModels = false
            }
        }
    }

    private fun runConnectionTest() {
        if (testing) return
        val cfg = currentConfig()
        if (!cfg.isConfigured) {
            val msg = getString(DesignR.string.opt_ai_error_missing_cfg)
            statusBanner = false to msg
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            return
        }
        persistAllDraftsAndCurrent(cfg)
        launch {
            testing = true
            statusBanner = true to getString(DesignR.string.opt_ai_test_running)
            try {
                val res = try {
                    AiApiClient.testConnection(this@AiSettingsActivity, cfg)
                } catch (t: Throwable) {
                    Result.failure(t)
                }
                res.fold(
                    onSuccess = { ok ->
                        val routeLabel = getString(
                            if (ok.usedDirectRoute) DesignR.string.opt_ai_route_used_direct
                            else DesignR.string.opt_ai_route_used_proxy
                        )
                        val msg = getString(DesignR.string.opt_ai_test_ok, ok.latencyMs, routeLabel, ok.replyPreview)
                        statusBanner = true to msg
                        Toast.makeText(this@AiSettingsActivity, msg, Toast.LENGTH_SHORT).show()
                    },
                    onFailure = { err ->
                        val msg = getString(DesignR.string.opt_ai_test_fail, err.message ?: err.toString())
                        statusBanner = false to msg
                        Toast.makeText(this@AiSettingsActivity, msg, Toast.LENGTH_LONG).show()
                    }
                )
            } finally {
                testing = false
            }
        }
    }

    private fun handleShizukuPermanentGrant() {
        if (grantingShizuku) return
        val latest = SystemPrivilegeManager.inspect(this)
        privSnap = latest
        if (!latest.shizukuRunning) {
            if (latest.shizukuInstalled && SystemPrivilegeManager.openShizukuApp(this)) {
                Toast.makeText(this, DesignR.string.opt_priv_shizuku_start_hint, Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, DesignR.string.opt_priv_shizuku_missing_hint, Toast.LENGTH_LONG).show()
            }
            return
        }
        launch {
            grantingShizuku = true
            val res = SystemPrivilegeManager.requestShizukuAndGrantPermanent(this@AiSettingsActivity)
            grantingShizuku = false
            res.fold(
                onSuccess = { updated ->
                    privSnap = updated
                    Toast.makeText(this@AiSettingsActivity, DesignR.string.opt_priv_grant_ok, Toast.LENGTH_LONG).show()
                },
                onFailure = { err ->
                    privSnap = SystemPrivilegeManager.inspect(this@AiSettingsActivity)
                    Toast.makeText(
                        this@AiSettingsActivity,
                        getString(DesignR.string.opt_priv_grant_fail, err.message ?: err.toString()),
                        Toast.LENGTH_LONG
                    ).show()
                }
            )
        }
    }

    private fun runToolkitRepair(doneMsgRes: Int, action: suspend () -> Result<Unit>) {
        launch {
            val first = action()
            if (first.isSuccess) {
                privSnap = SystemPrivilegeManager.inspect(this@AiSettingsActivity)
                Toast.makeText(this@AiSettingsActivity, doneMsgRes, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val currentPriv = SystemPrivilegeManager.inspect(this@AiSettingsActivity)
            if (currentPriv.shizukuRunning) {
                val grantRes = SystemPrivilegeManager.requestShizukuAndGrantPermanent(this@AiSettingsActivity)
                if (grantRes.isSuccess && action().isSuccess) {
                    privSnap = SystemPrivilegeManager.inspect(this@AiSettingsActivity)
                    Toast.makeText(this@AiSettingsActivity, doneMsgRes, Toast.LENGTH_SHORT).show()
                    return@launch
                }
            }
            privSnap = SystemPrivilegeManager.inspect(this@AiSettingsActivity)
            Toast.makeText(this@AiSettingsActivity, DesignR.string.opt_priv_fix_need_perm, Toast.LENGTH_LONG).show()
            showAdbGrantDialog = true
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AiSettingsScreen(
    baseUrl: String,
    apiKey: String,
    modelName: String,
    routeMode: String,
    sanitizeStrict: Boolean,
    enableTools: Boolean,
    savedKeySlots: Set<String>,
    testing: Boolean,
    fetchingModels: Boolean,
    fetchedModelCount: Int,
    statusBanner: Pair<Boolean, String>?,
    privSnap: SystemPrivilegeSnapshot,
    grantingShizuku: Boolean,
    onBack: () -> Unit,
    onScanQr: () -> Unit,
    onSelectPreset: (AiProviderPreset) -> Unit,
    onBaseUrlChange: (String) -> Unit,
    onApiKeyChange: (String) -> Unit,
    onModelChange: (String) -> Unit,
    onRouteModeChange: (String) -> Unit,
    onSanitizeChange: (Boolean) -> Unit,
    onEnableToolsChange: (Boolean) -> Unit,
    onFetchModels: () -> Unit,
    onTest: () -> Unit,
    onSave: () -> Unit,
    onClear: () -> Unit,
    onGrantShizukuPermanent: () -> Unit,
    onOpenAdbGrantDialog: () -> Unit,
    onRepairEnableA11y: () -> Unit,
    onRepairClearGlobalProxy: () -> Unit,
    onRepairCaptivePortal: () -> Unit,
    onRepairDisablePrivateDns: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val isWide = LocalConfiguration.current.screenWidthDp >= 560
    val firstFocus = remember { FocusRequester() }
    var showKeyPlain by remember { mutableStateOf(false) }
    val compactBtnPadding = PaddingValues(horizontal = 12.dp, vertical = 11.dp)

    HudBackground(active = false) {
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
                        Text(
                            text = stringResource(DesignR.string.opt_ai_settings_title),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    actions = {
                        if (TvDeviceInfo.isTelevisionHardware(LocalContext.current)) {
                            IconButton(onClick = onScanQr, modifier = Modifier.tvFocusHighlight(24)) {
                                Icon(
                                    Icons.Rounded.QrCodeScanner,
                                    contentDescription = stringResource(DesignR.string.opt_ai_qr_btn),
                                    tint = ext.accentCyan
                                )
                            }
                        }
                    }
                )
            }
        ) { padding ->
            val isTv = TvDeviceInfo.isTelevisionHardware(LocalContext.current)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .animateContentSize()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 1. Hero Phone QR Setup Card (TV-only: lets TV users scan from phone)
                if (isTv) {
                    HudGlassSurface(
                        cornerRadius = 16.dp,
                        highlighted = true,
                        elevated = true,
                        showReticles = true,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val qrInt = remember { MutableInteractionSource() }
                        if (isWide) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp)
                            ) {
                                HudIconBadge(icon = Icons.Rounded.QrCode2, tint = ext.accentCyan)
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = stringResource(DesignR.string.opt_ai_qr_card_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = stringResource(DesignR.string.opt_ai_qr_card_desc),
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Button(
                                    onClick = onScanQr,
                                    interactionSource = qrInt,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 11.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .focusRequester(firstFocus)
                                        .pressScale(qrInt, 0.95f)
                                        .tvFocusHighlight(12)
                                ) {
                                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(DesignR.string.opt_ai_qr_btn),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        } else {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    HudIconBadge(icon = Icons.Rounded.QrCode2, tint = ext.accentCyan)
                                    Text(
                                        text = stringResource(DesignR.string.opt_ai_qr_card_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_qr_card_desc),
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(
                                    onClick = onScanQr,
                                    interactionSource = qrInt,
                                    contentPadding = compactBtnPadding,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .focusRequester(firstFocus)
                                        .pressScale(qrInt, 0.96f)
                                        .tvFocusHighlight(12)
                                ) {
                                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(DesignR.string.opt_ai_qr_btn),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                // 2. Endpoint Presets & Independent Per-Provider Parameters
                HudGlassSurface(cornerRadius = 16.dp, modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = stringResource(DesignR.string.opt_ai_presets_title),
                            style = MaterialTheme.typography.labelLarge,
                            color = ext.accentCyan,
                            fontWeight = FontWeight.SemiBold
                        )
                        val activeSlot = AiConfig.resolveProviderKey(baseUrl)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            AI_PROVIDER_PRESETS.forEach { preset ->
                                val selected = activeSlot == preset.id
                                val hasKey = preset.id in savedKeySlots
                                HudFilterPill(
                                    label = preset.label,
                                    selected = selected,
                                    onClick = { onSelectPreset(preset) },
                                    leadingIcon = if (hasKey) Icons.Rounded.CheckCircle else Icons.Rounded.AutoAwesome,
                                )
                            }
                        }

                        HorizontalDivider(thickness = 0.5.dp, color = ext.cardBorder)

                        Text(
                            text = stringResource(DesignR.string.opt_ai_endpoint_section),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )

                        TvOutlinedTextField(
                            value = baseUrl,
                            onValueChange = onBaseUrlChange,
                            label = {
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_base_url_label),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            placeholder = {
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_base_url_hint),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        TvOutlinedTextField(
                            value = apiKey,
                            onValueChange = onApiKeyChange,
                            label = {
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_api_key_label),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            placeholder = {
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_api_key_hint),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            visualTransformation = if (showKeyPlain) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(
                                    onClick = { showKeyPlain = !showKeyPlain },
                                    modifier = Modifier.tvFocusHighlight(18)
                                ) {
                                    Icon(
                                        imageVector = if (showKeyPlain) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = null
                                    )
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        TvOutlinedTextField(
                            value = modelName,
                            onValueChange = onModelChange,
                            label = {
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_model_label),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            placeholder = {
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_model_hint),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            trailingIcon = {
                                IconButton(
                                    onClick = onFetchModels,
                                    enabled = !fetchingModels,
                                    modifier = Modifier.tvFocusHighlight(18)
                                ) {
                                    if (fetchingModels) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = ext.accentCyan
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Rounded.CloudDownload,
                                            contentDescription = stringResource(DesignR.string.opt_ai_fetch_models_btn),
                                            tint = ext.accentCyan
                                        )
                                    }
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        val fetchInt = remember { MutableInteractionSource() }
                        OutlinedButton(
                            onClick = onFetchModels,
                            enabled = !fetchingModels && !testing,
                            interactionSource = fetchInt,
                            contentPadding = compactBtnPadding,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(0.9.dp, ext.accentCyan.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .pressScale(fetchInt, 0.96f)
                                .tvFocusHighlight(12)
                        ) {
                            if (fetchingModels) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(15.dp),
                                    strokeWidth = 2.dp,
                                    color = ext.accentCyan
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.CloudDownload,
                                    contentDescription = null,
                                    tint = ext.accentCyan,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = when {
                                    fetchingModels -> stringResource(DesignR.string.opt_ai_fetching_models)
                                    fetchedModelCount > 0 -> stringResource(DesignR.string.opt_ai_models_fetched_btn_fmt, fetchedModelCount)
                                    else -> stringResource(DesignR.string.opt_ai_fetch_models_btn)
                                },
                                color = ext.accentCyan,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        val hasAnyInput = baseUrl.isNotBlank() || apiKey.isNotBlank() || modelName.isNotBlank()
                        if (isWide) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                val saveInt = remember { MutableInteractionSource() }
                                Button(
                                    onClick = onSave,
                                    enabled = !testing,
                                    interactionSource = saveInt,
                                    contentPadding = compactBtnPadding,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .pressScale(saveInt, 0.95f)
                                        .tvFocusHighlight(12)
                                ) {
                                    Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        text = stringResource(DesignR.string.opt_ai_btn_save),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                val testInt = remember { MutableInteractionSource() }
                                FilledTonalButton(
                                    onClick = onTest,
                                    enabled = !testing,
                                    interactionSource = testInt,
                                    contentPadding = compactBtnPadding,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .pressScale(testInt, 0.95f)
                                        .tvFocusHighlight(12)
                                ) {
                                    if (testing) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(15.dp),
                                            strokeWidth = 2.dp,
                                            color = ext.accentCyan
                                        )
                                    } else {
                                        Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                                    }
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        text = stringResource(
                                            if (testing) DesignR.string.opt_ai_test_running
                                            else DesignR.string.opt_ai_btn_test
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                if (hasAnyInput) {
                                    val clrInt = remember { MutableInteractionSource() }
                                    OutlinedButton(
                                        onClick = onClear,
                                        enabled = !testing,
                                        interactionSource = clrInt,
                                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 11.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .pressScale(clrInt, 0.95f)
                                            .tvFocusHighlight(12)
                                    ) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = stringResource(DesignR.string.opt_ai_btn_clear),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        } else {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    val saveInt = remember { MutableInteractionSource() }
                                    Button(
                                        onClick = onSave,
                                        enabled = !testing,
                                        interactionSource = saveInt,
                                        contentPadding = compactBtnPadding,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .pressScale(saveInt, 0.95f)
                                            .tvFocusHighlight(12)
                                    ) {
                                        Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            text = stringResource(DesignR.string.opt_ai_btn_save),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    val testInt = remember { MutableInteractionSource() }
                                    FilledTonalButton(
                                        onClick = onTest,
                                        enabled = !testing,
                                        interactionSource = testInt,
                                        contentPadding = compactBtnPadding,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .pressScale(testInt, 0.95f)
                                            .tvFocusHighlight(12)
                                    ) {
                                        if (testing) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(15.dp),
                                                strokeWidth = 2.dp,
                                                color = ext.accentCyan
                                            )
                                        } else {
                                            Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                                        }
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            text = stringResource(
                                                if (testing) DesignR.string.opt_ai_test_running
                                                else DesignR.string.opt_ai_btn_test
                                            ),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                if (hasAnyInput) {
                                    val clrInt = remember { MutableInteractionSource() }
                                    OutlinedButton(
                                        onClick = onClear,
                                        enabled = !testing,
                                        interactionSource = clrInt,
                                        contentPadding = compactBtnPadding,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .pressScale(clrInt, 0.96f)
                                            .tvFocusHighlight(12)
                                    ) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            text = stringResource(DesignR.string.opt_ai_btn_clear),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }

                        // Inline status feedback right below Save / Test buttons (always visible in viewport!)
                        statusBanner?.let { (ok, msg) ->
                            val tone = if (testing) ext.accentCyan else if (ok) ext.success else ext.danger
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = tone.copy(alpha = if (ext.isDark) 0.15f else 0.10f),
                                border = BorderStroke(0.9.dp, tone.copy(alpha = 0.45f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.padding(12.dp)
                                ) {
                                    if (testing) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = ext.accentCyan
                                        )
                                    } else {
                                        Icon(
                                            imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                            contentDescription = null,
                                            tint = tone,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Text(
                                        text = msg,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }

                // 3. Anti-Deadlock Routing Strategy
                HudPreferenceGroup(title = stringResource(DesignR.string.opt_ai_route_title)) {
                    val options = listOf(
                        Triple(
                            AiConfig.ROUTE_AUTO,
                            stringResource(DesignR.string.opt_ai_route_auto),
                            stringResource(DesignR.string.opt_ai_route_auto_desc)
                        ),
                        Triple(
                            AiConfig.ROUTE_DIRECT,
                            stringResource(DesignR.string.opt_ai_route_direct),
                            stringResource(DesignR.string.opt_ai_route_direct_desc)
                        ),
                        Triple(
                            AiConfig.ROUTE_PROXY,
                            stringResource(DesignR.string.opt_ai_route_proxy),
                            stringResource(DesignR.string.opt_ai_route_proxy_desc)
                        ),
                    )
                    options.forEachIndexed { idx, (key, title, desc) ->
                        val active = routeMode == key
                        HudPreferenceRow(
                            icon = when (key) {
                                AiConfig.ROUTE_DIRECT -> Icons.Rounded.SettingsEthernet
                                AiConfig.ROUTE_PROXY -> Icons.Rounded.VpnLock
                                else -> Icons.AutoMirrored.Rounded.AltRoute
                            },
                            title = title,
                            subtitle = desc,
                            showDivider = idx < options.lastIndex,
                            onClick = { onRouteModeChange(key) },
                            trailing = {
                                RadioButton(selected = active, onClick = null)
                            }
                        )
                    }
                }

                // 4. Autonomous Tool Calling & Privacy Sanitization Switches
                HudGlassSurface(cornerRadius = 14.dp, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HudPreferenceRow(
                            icon = Icons.Rounded.TravelExplore,
                            title = stringResource(DesignR.string.opt_ai_tools_title),
                            subtitle = stringResource(DesignR.string.opt_ai_tools_desc),
                            showDivider = true,
                            onClick = { onEnableToolsChange(!enableTools) },
                            trailing = {
                                Switch(checked = enableTools, onCheckedChange = null)
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Shield,
                            title = stringResource(DesignR.string.opt_ai_privacy_title),
                            subtitle = stringResource(DesignR.string.opt_ai_privacy_desc),
                            showDivider = false,
                            onClick = { onSanitizeChange(!sanitizeStrict) },
                            trailing = {
                                Switch(checked = sanitizeStrict, onCheckedChange = null)
                            }
                        )
                    }
                }

                // 5. System-Level Deep Diagnostics Privileges (LAN ADB on TV / Shizuku on TV & Phone)
                SystemPrivilegeCard(
                    privSnap = privSnap,
                    grantingShizuku = grantingShizuku,
                    isWide = isWide,
                    isTv = isTv,
                    onGrantShizukuPermanent = onGrantShizukuPermanent,
                    onOpenAdbGrantDialog = onOpenAdbGrantDialog,
                )

                // 6. System Troubleshooting 1-Click Repair Toolkit
                HudPreferenceGroup(
                    title = stringResource(
                        if (isTv) DesignR.string.opt_priv_toolkit_title
                        else DesignR.string.opt_priv_toolkit_title_phone
                    )
                ) {
                    HudPreferenceRow(
                        icon = Icons.Rounded.AccessibilityNew,
                        title = stringResource(DesignR.string.opt_priv_fix_a11y_title),
                        subtitle = stringResource(
                            if (isTv) DesignR.string.opt_priv_fix_a11y_sub
                            else DesignR.string.opt_priv_fix_a11y_sub_phone
                        ),
                        showDivider = true,
                        onClick = onRepairEnableA11y,
                        trailing = if (privSnap.accessibilityEnabled) {
                            { HudTechBadge(text = "ON", accent = ext.success) }
                        } else null
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.CleaningServices,
                        title = stringResource(DesignR.string.opt_priv_fix_proxy_title),
                        subtitle = if (privSnap.globalHttpProxy.isNotBlank()) {
                            stringResource(DesignR.string.opt_priv_fix_proxy_sub, privSnap.globalHttpProxy)
                        } else {
                            stringResource(DesignR.string.opt_priv_fix_proxy_none)
                        },
                        showDivider = true,
                        onClick = onRepairClearGlobalProxy,
                    )
                    if (isTv) {
                        HudPreferenceRow(
                            icon = Icons.Rounded.WifiFind,
                            title = stringResource(DesignR.string.opt_priv_fix_portal_title),
                            subtitle = stringResource(DesignR.string.opt_priv_fix_portal_sub),
                            showDivider = true,
                            onClick = onRepairCaptivePortal,
                        )
                    }
                    HudPreferenceRow(
                        icon = Icons.Rounded.Dns,
                        title = stringResource(DesignR.string.opt_priv_fix_pdns_title),
                        subtitle = stringResource(DesignR.string.opt_priv_fix_pdns_sub, privSnap.privateDnsMode),
                        showDivider = false,
                        onClick = onRepairDisablePrivateDns,
                    )
                }

                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun SystemPrivilegeCard(
    privSnap: SystemPrivilegeSnapshot,
    grantingShizuku: Boolean,
    isWide: Boolean,
    isTv: Boolean,
    onGrantShizukuPermanent: () -> Unit,
    onOpenAdbGrantDialog: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val compactBtnPadding = PaddingValues(horizontal = 12.dp, vertical = 11.dp)

    val (badgeText, badgeColor, statusLine) = when {
        privSnap.hasAllPermanent -> Triple(
            "PERM 3/3",
            ext.success,
            stringResource(DesignR.string.opt_priv_status_permanent)
        )
        privSnap.shizukuRunning -> Triple(
            "SHIZUKU",
            ext.accentCyan,
            stringResource(DesignR.string.opt_priv_status_shizuku_ready)
        )
        privSnap.permanentGrantedCount > 0 -> Triple(
            "PERM ${privSnap.permanentGrantedCount}/3",
            ext.warning,
            stringResource(DesignR.string.opt_priv_status_partial, privSnap.permanentGrantedCount)
        )
        else -> Triple(
            "SANDBOX",
            MaterialTheme.colorScheme.onSurfaceVariant,
            stringResource(DesignR.string.opt_priv_status_ungranted)
        )
    }

    HudGlassSurface(
        cornerRadius = 16.dp,
        highlighted = privSnap.hasAllPermanent || privSnap.shizukuRunning,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudIconBadge(
                    icon = Icons.Rounded.AdminPanelSettings,
                    tint = if (privSnap.hasAllPermanent) ext.success else ext.accentViolet
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(
                            if (isTv) DesignR.string.opt_priv_section_title
                            else DesignR.string.opt_priv_section_title_phone
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = statusLine,
                        style = HudMonoTextStyle.copy(fontSize = 11.sp),
                        color = badgeColor
                    )
                }
                HudTechBadge(text = badgeText, accent = badgeColor)
            }

            Text(
                text = stringResource(
                    if (isTv) DesignR.string.opt_priv_desc
                    else DesignR.string.opt_priv_desc_phone
                ),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 17.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            val shizukuLabel = when {
                privSnap.shizukuRunning && privSnap.shizukuGranted -> stringResource(DesignR.string.opt_priv_btn_shizuku_grant)
                privSnap.shizukuRunning -> stringResource(DesignR.string.opt_priv_btn_shizuku_auth)
                privSnap.shizukuInstalled -> stringResource(DesignR.string.opt_priv_btn_shizuku_open)
                else -> stringResource(DesignR.string.opt_priv_btn_shizuku_not_installed)
            }

            if (isTv && isWide) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val szInt = remember { MutableInteractionSource() }
                    Button(
                        onClick = onGrantShizukuPermanent,
                        enabled = !grantingShizuku,
                        interactionSource = szInt,
                        contentPadding = compactBtnPadding,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .pressScale(szInt, 0.95f)
                            .tvFocusHighlight(12)
                    ) {
                        Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = shizukuLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    val adbInt = remember { MutableInteractionSource() }
                    FilledTonalButton(
                        onClick = onOpenAdbGrantDialog,
                        interactionSource = adbInt,
                        contentPadding = compactBtnPadding,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .pressScale(adbInt, 0.95f)
                            .tvFocusHighlight(12)
                    ) {
                        Icon(Icons.Rounded.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = stringResource(DesignR.string.opt_priv_btn_adb_guide),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val szInt = remember { MutableInteractionSource() }
                    Button(
                        onClick = onGrantShizukuPermanent,
                        enabled = !grantingShizuku,
                        interactionSource = szInt,
                        contentPadding = compactBtnPadding,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .pressScale(szInt, 0.96f)
                            .tvFocusHighlight(12)
                    ) {
                        Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = shizukuLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    val adbInt = remember { MutableInteractionSource() }
                    FilledTonalButton(
                        onClick = onOpenAdbGrantDialog,
                        interactionSource = adbInt,
                        contentPadding = compactBtnPadding,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .pressScale(adbInt, 0.96f)
                            .tvFocusHighlight(12)
                    ) {
                        Icon(
                            imageVector = if (isTv) Icons.Rounded.Terminal else Icons.Rounded.CastConnected,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = stringResource(
                                if (isTv) DesignR.string.opt_priv_btn_adb_guide
                                else DesignR.string.opt_priv_btn_phone_grant_tv
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LanAdbGrantDialog(
    commandsText: String,
    singleLineText: String,
    onCopy: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val accent = ext.accentViolet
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
                HudIconBadge(icon = Icons.Rounded.Terminal, tint = accent)
                Text(
                    text = stringResource(DesignR.string.opt_priv_adb_dialog_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
            }

            Text(
                text = stringResource(DesignR.string.opt_priv_adb_dialog_desc),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 17.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(ext.terminalBg)
                    .border(0.8.dp, ext.cardBorder, RoundedCornerShape(10.dp))
                    .padding(10.dp)
            ) {
                Text(
                    text = commandsText,
                    style = HudMonoTextStyle.copy(fontSize = 11.sp, lineHeight = 16.sp),
                    color = Color(0xFFE2E8F0)
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.close),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                HudModalPrimaryButton(
                    text = stringResource(android.R.string.copy),
                    icon = Icons.Rounded.ContentCopy,
                    accentColor = accent,
                    focusRequester = primaryFocus,
                    onClick = { onCopy(singleLineText) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun AiModelPickerDialog(
    models: List<String>,
    currentModel: String,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onSelectModel: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent
    var query by remember { mutableStateOf("") }
    val firstItemFocus = remember { FocusRequester() }

    val filtered = remember(models, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) models else models.filter { it.lowercase().contains(q) }
    }

    LaunchedEffect(filtered.size) {
        if (filtered.isNotEmpty()) {
            runCatching { firstItemFocus.requestFocus() }
        }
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
                HudIconBadge(icon = Icons.Rounded.AutoAwesome, tint = accent)
                Text(
                    text = stringResource(DesignR.string.opt_ai_model_picker_title, models.size),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onRefresh,
                    enabled = !refreshing,
                    modifier = Modifier
                        .size(34.dp)
                        .tvFocusHighlight(17)
                ) {
                    if (refreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = accent
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            HudSearchBar(
                value = query,
                onValueChange = { query = it },
                placeholder = stringResource(DesignR.string.opt_ai_model_picker_search),
                clearDescription = stringResource(DesignR.string.close),
            )

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp)
            ) {
                itemsIndexed(filtered, key = { _, m -> m }) { idx, modelId ->
                    val selected = modelId.equals(currentModel.trim(), ignoreCase = true)
                    val rowShape = RoundedCornerShape(10.dp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(rowShape)
                            .background(
                                if (selected) accent.copy(alpha = if (ext.isDark) 0.16f else 0.12f)
                                else ext.recessedSurface
                            )
                            .border(
                                width = if (selected) 1.dp else 0.8.dp,
                                color = if (selected) accent.copy(alpha = 0.65f) else ext.cardBorder,
                                shape = rowShape
                            )
                            .then(if (idx == 0) Modifier.focusRequester(firstItemFocus) else Modifier)
                            .tvFocusHighlight(10)
                            .bouncyClickable(pressedScale = 0.98f) {
                                onSelectModel(modelId)
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Icon(
                            imageVector = if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.Memory,
                            contentDescription = null,
                            tint = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = modelId,
                            style = HudMonoTextStyle.copy(
                                fontSize = 12.5.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = if (selected) accent else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            HudModalSecondaryButton(
                text = stringResource(DesignR.string.close),
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
