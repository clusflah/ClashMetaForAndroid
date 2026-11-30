package com.github.kr328.clash

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent as AndroidKeyEvent
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import com.github.kr328.clash.ai.SystemPrivilegeManager
import com.github.kr328.clash.common.util.TvDeviceInfo
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.HudComposeDialog
import com.github.kr328.clash.ui.HudModalPrimaryButton
import com.github.kr328.clash.ui.HudModalSecondaryButton
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.ForegroundAppTracker
import com.github.kr328.clash.util.OnDemandMonitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private enum class SmartSceneTab { APPS, HOTKEYS, WIFI }

private data class InstalledAppEntry(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
)

class OnDemandSettingsActivity : BaseComposeActivity() {

    private lateinit var srvStore: ServiceStore

    // Accessibility Engine status
    private var a11yEnabled by mutableStateOf(false)
    private var canSelfEnableA11y by mutableStateOf(false)

    // 1. Per-App Auto Start / Stop
    private var appAutoStartEnabled by mutableStateOf(false)
    private var appAutoStartStrategy by mutableStateOf("whitelist")
    private var appAutoStartPackages by mutableStateOf<Set<String>>(emptySet())
    private var appAutoStopDelaySec by mutableStateOf(15)

    // 2. Per-App Mode Switching
    private var appModeSwitchEnabled by mutableStateOf(false)
    private var appModeFallback by mutableStateOf("restore")
    private var appModeRules by mutableStateOf<Map<String, String>>(emptyMap())

    // 3 & 4. Global Hotkeys & TV Overlay Enhancements
    private var tvShortcutEnabled by mutableStateOf(true)
    private var tvShortcutPreset by mutableStateOf("double_menu")
    private var tvShortcutCustomKeyCode by mutableStateOf(0)
    private var tvShortcutCustomDoubleTap by mutableStateOf(false)
    private var phoneVolumeChordEnabled by mutableStateOf(true)
    private var phoneVolumeTriggerMode by mutableStateOf("vol_down_double")
    private var preferA11yOverlay by mutableStateOf(true)
    private var tvOverlayCorner by mutableStateOf("top_end")
    private var tvCloseToMini by mutableStateOf(false)

    // Wi-Fi Trusted SSIDs
    private var wifiEnabled by mutableStateOf(false)
    private var wifiAction by mutableStateOf("direct")
    private var ssids by mutableStateOf<List<String>>(emptyList())
    private var inputSsid by mutableStateOf("")
    private var detectedSsid by mutableStateOf<String?>(null)

    private val locationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            detectAndPopulateCurrentWifi()
        } else {
            Toast.makeText(
                this,
                DesignR.string.opt_od_perm_hint,
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        srvStore = ServiceStore(this)
        reloadStoreState()
        detectedSsid = OnDemandMonitor.readCurrentWifiSsid(this)

        setContent {
            CmfaTheme {
                SmartScenesHubScreen(
                    a11yActive = a11yEnabled || ForegroundAppTracker.serviceConnected,
                    canSelfEnableA11y = canSelfEnableA11y,
                    lastFgPkg = ForegroundAppTracker.lastTargetAppPackage,
                    // 1. App Auto Start/Stop
                    appAutoStartEnabled = appAutoStartEnabled,
                    appAutoStartStrategy = appAutoStartStrategy,
                    appAutoStartPackages = appAutoStartPackages,
                    appAutoStopDelaySec = appAutoStopDelaySec,
                    onToggleAppAutoStart = { v ->
                        appAutoStartEnabled = v
                        srvStore.appAutoStartEnabled = v
                        OnDemandMonitor.evaluateCurrent(this)
                    },
                    onSelectAppStrategy = { st ->
                        appAutoStartStrategy = st
                        srvStore.appAutoStartStrategy = st
                        OnDemandMonitor.evaluateCurrent(this)
                    },
                    onSelectStopDelay = { sec ->
                        appAutoStopDelaySec = sec
                        srvStore.appAutoStopDelaySec = sec
                    },
                    onUpdateAutoStartPackages = { nextSet ->
                        appAutoStartPackages = nextSet
                        srvStore.appAutoStartPackages = nextSet
                        OnDemandMonitor.evaluateCurrent(this)
                    },
                    // 2. App Mode Switching
                    appModeSwitchEnabled = appModeSwitchEnabled,
                    appModeFallback = appModeFallback,
                    appModeRules = appModeRules,
                    onToggleAppModeSwitch = { v ->
                        appModeSwitchEnabled = v
                        srvStore.appModeSwitchEnabled = v
                        OnDemandMonitor.evaluateCurrent(this)
                    },
                    onSelectModeFallback = { fb ->
                        appModeFallback = fb
                        srvStore.appModeFallback = fb
                    },
                    onSetAppModeRule = { pkg, mode ->
                        val next = appModeRules.toMutableMap()
                        if (mode == null) next.remove(pkg) else next[pkg] = mode
                        appModeRules = next
                        srvStore.appModeRules = next
                        OnDemandMonitor.evaluateCurrent(this)
                    },
                    // 3 & 4. Hotkeys & TV Overlay
                    tvShortcutEnabled = tvShortcutEnabled,
                    tvShortcutPreset = tvShortcutPreset,
                    tvShortcutCustomKeyCode = tvShortcutCustomKeyCode,
                    tvShortcutCustomDoubleTap = tvShortcutCustomDoubleTap,
                    phoneVolumeChordEnabled = phoneVolumeChordEnabled,
                    phoneVolumeTriggerMode = phoneVolumeTriggerMode,
                    preferA11yOverlay = preferA11yOverlay,
                    tvOverlayCorner = tvOverlayCorner,
                    tvCloseToMini = tvCloseToMini,
                    onToggleTvShortcut = { v ->
                        tvShortcutEnabled = v
                        srvStore.tvShortcutEnabled = v
                        CmfaAccessibilityService.refreshConfigCache(this)
                    },
                    onSelectTvPreset = { preset ->
                        tvShortcutPreset = preset
                        srvStore.tvShortcutPreset = preset
                        CmfaAccessibilityService.refreshConfigCache(this)
                    },
                    onSaveCustomTvKey = { code, doubleTap ->
                        tvShortcutCustomKeyCode = code
                        tvShortcutCustomDoubleTap = doubleTap
                        tvShortcutPreset = "custom"
                        srvStore.tvShortcutCustomKeyCode = code
                        srvStore.tvShortcutCustomDoubleTap = doubleTap
                        srvStore.tvShortcutPreset = "custom"
                        CmfaAccessibilityService.refreshConfigCache(this)
                    },
                    onTogglePhoneChord = { v ->
                        phoneVolumeChordEnabled = v
                        srvStore.phoneVolumeChordEnabled = v
                        CmfaAccessibilityService.refreshConfigCache(this)
                    },
                    onSelectPhoneVolumeMode = { mode ->
                        phoneVolumeTriggerMode = mode
                        srvStore.phoneVolumeTriggerMode = mode
                        CmfaAccessibilityService.refreshConfigCache(this)
                    },
                    onTogglePreferA11yOverlay = { v ->
                        preferA11yOverlay = v
                        srvStore.preferAccessibilityOverlay = v
                    },
                    onSelectTvCorner = { corner ->
                        tvOverlayCorner = corner
                        srvStore.tvOverlayCorner = corner
                    },
                    onToggleTvCloseToMini = { v ->
                        tvCloseToMini = v
                        srvStore.tvCloseToMiniCapsule = v
                    },
                    // Wi-Fi On-Demand
                    wifiEnabled = wifiEnabled,
                    wifiAction = wifiAction,
                    ssids = ssids,
                    inputSsid = inputSsid,
                    detectedSsid = detectedSsid,
                    onToggleWifiEnabled = { v ->
                        wifiEnabled = v
                        srvStore.onDemandEnabled = v
                        if (v) OnDemandMonitor.evaluateCurrent(this)
                    },
                    onSelectWifiAction = { act ->
                        wifiAction = act
                        srvStore.onDemandAction = act
                    },
                    onInputChange = { inputSsid = it },
                    onAddSsid = { name ->
                        val cleaned = name.trim()
                        if (cleaned.isNotEmpty() && cleaned !in ssids) {
                            val next = (ssids + cleaned).sorted()
                            ssids = next
                            srvStore.onDemandTrustedSsids = next.toSet()
                            inputSsid = ""
                            OnDemandMonitor.evaluateCurrent(this)
                        }
                    },
                    onRemoveSsid = { name ->
                        val next = ssids.filterNot { it == name }
                        ssids = next
                        srvStore.onDemandTrustedSsids = next.toSet()
                        OnDemandMonitor.evaluateCurrent(this)
                    },
                    onDetectWifi = {
                        if (ContextCompat.checkSelfPermission(
                                this,
                                Manifest.permission.ACCESS_FINE_LOCATION
                            ) != PackageManager.PERMISSION_GRANTED
                        ) {
                            locationPermLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                        } else {
                            detectAndPopulateCurrentWifi()
                        }
                    },
                    onOpenAccessibilitySettings = ::openSystemAccessibilitySettings,
                    onSelfEnableAccessibility = ::selfEnableAccessibilityViaPrivilege,
                    onOpenNetworkSettings = { startActivity(NetworkSettingsActivity::class.intent) },
                    onOpenQuickHud = {
                        if (!startQuickHudOverlay(this, null)) {
                            startActivity(QuickHudActivity::class.intent)
                        }
                    },
                    onBack = { finish() }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        ForegroundAppTracker.observeHardwareKeysEnabled = true
        reloadStoreState()
    }

    override fun onPause() {
        ForegroundAppTracker.observeHardwareKeysEnabled = false
        super.onPause()
    }

    private fun reloadStoreState() {
        a11yEnabled = ForegroundAppTracker.isAccessibilityEnabled(this)
        val priv = SystemPrivilegeManager.inspect(this)
        canSelfEnableA11y = priv.canModifySecureSettings || priv.shizukuRunning
        appAutoStartEnabled = srvStore.appAutoStartEnabled
        appAutoStartStrategy = srvStore.appAutoStartStrategy
        appAutoStartPackages = srvStore.appAutoStartPackages
        appAutoStopDelaySec = srvStore.appAutoStopDelaySec

        appModeSwitchEnabled = srvStore.appModeSwitchEnabled
        appModeFallback = srvStore.appModeFallback
        appModeRules = srvStore.appModeRules

        tvShortcutEnabled = srvStore.tvShortcutEnabled
        tvShortcutPreset = srvStore.tvShortcutPreset
        tvShortcutCustomKeyCode = srvStore.tvShortcutCustomKeyCode
        tvShortcutCustomDoubleTap = srvStore.tvShortcutCustomDoubleTap
        phoneVolumeChordEnabled = srvStore.phoneVolumeChordEnabled
        phoneVolumeTriggerMode = srvStore.phoneVolumeTriggerMode
        preferA11yOverlay = srvStore.preferAccessibilityOverlay
        tvOverlayCorner = srvStore.tvOverlayCorner
        tvCloseToMini = srvStore.tvCloseToMiniCapsule

        wifiEnabled = srvStore.onDemandEnabled
        wifiAction = srvStore.onDemandAction
        ssids = srvStore.onDemandTrustedSsids.sorted()
    }

    private fun openSystemAccessibilitySettings(): Boolean {
        return runCatching {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            true
        }.getOrElse {
            Toast.makeText(this, DesignR.string.opt_a11y_settings_unavailable, Toast.LENGTH_LONG).show()
            false
        }
    }

    private fun selfEnableAccessibilityViaPrivilege() {
        launch {
            val first = SystemPrivilegeManager.enableAccessibilityServiceDirectly(this@OnDemandSettingsActivity)
            if (first.isSuccess) {
                reloadStoreState()
                Toast.makeText(this@OnDemandSettingsActivity, DesignR.string.opt_priv_fix_a11y_done, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val snap = SystemPrivilegeManager.inspect(this@OnDemandSettingsActivity)
            if (snap.shizukuRunning) {
                val grantRes = SystemPrivilegeManager.requestShizukuAndGrantPermanent(this@OnDemandSettingsActivity)
                if (grantRes.isSuccess && SystemPrivilegeManager.enableAccessibilityServiceDirectly(this@OnDemandSettingsActivity).isSuccess) {
                    reloadStoreState()
                    Toast.makeText(this@OnDemandSettingsActivity, DesignR.string.opt_priv_fix_a11y_done, Toast.LENGTH_SHORT).show()
                    return@launch
                }
            }
            Toast.makeText(this@OnDemandSettingsActivity, DesignR.string.opt_priv_fix_need_perm, Toast.LENGTH_LONG).show()
        }
    }

    private fun detectAndPopulateCurrentWifi() {
        val current = OnDemandMonitor.readCurrentWifiSsid(this)
        detectedSsid = current
        if (current != null) {
            if (current !in ssids) {
                val next = (ssids + current).sorted()
                ssids = next
                srvStore.onDemandTrustedSsids = next.toSet()
                Toast.makeText(
                    this,
                    getString(DesignR.string.opt_od_added_toast, current),
                    Toast.LENGTH_SHORT
                ).show()
                OnDemandMonitor.evaluateCurrent(this)
            } else {
                Toast.makeText(
                    this,
                    getString(DesignR.string.opt_od_exists_toast, current),
                    Toast.LENGTH_SHORT
                ).show()
            }
        } else {
            Toast.makeText(
                this,
                DesignR.string.opt_od_not_detected,
                Toast.LENGTH_LONG
            ).show()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SmartScenesHubScreen(
    a11yActive: Boolean,
    canSelfEnableA11y: Boolean,
    lastFgPkg: String,
    appAutoStartEnabled: Boolean,
    appAutoStartStrategy: String,
    appAutoStartPackages: Set<String>,
    appAutoStopDelaySec: Int,
    onToggleAppAutoStart: (Boolean) -> Unit,
    onSelectAppStrategy: (String) -> Unit,
    onSelectStopDelay: (Int) -> Unit,
    onUpdateAutoStartPackages: (Set<String>) -> Unit,
    appModeSwitchEnabled: Boolean,
    appModeFallback: String,
    appModeRules: Map<String, String>,
    onToggleAppModeSwitch: (Boolean) -> Unit,
    onSelectModeFallback: (String) -> Unit,
    onSetAppModeRule: (String, String?) -> Unit,
    tvShortcutEnabled: Boolean,
    tvShortcutPreset: String,
    tvShortcutCustomKeyCode: Int,
    tvShortcutCustomDoubleTap: Boolean,
    phoneVolumeChordEnabled: Boolean,
    phoneVolumeTriggerMode: String,
    preferA11yOverlay: Boolean,
    tvOverlayCorner: String,
    tvCloseToMini: Boolean,
    onToggleTvShortcut: (Boolean) -> Unit,
    onSelectTvPreset: (String) -> Unit,
    onSaveCustomTvKey: (Int, Boolean) -> Unit,
    onTogglePhoneChord: (Boolean) -> Unit,
    onSelectPhoneVolumeMode: (String) -> Unit,
    onTogglePreferA11yOverlay: (Boolean) -> Unit,
    onSelectTvCorner: (String) -> Unit,
    onToggleTvCloseToMini: (Boolean) -> Unit,
    wifiEnabled: Boolean,
    wifiAction: String,
    ssids: List<String>,
    inputSsid: String,
    detectedSsid: String?,
    onToggleWifiEnabled: (Boolean) -> Unit,
    onSelectWifiAction: (String) -> Unit,
    onInputChange: (String) -> Unit,
    onAddSsid: (String) -> Unit,
    onRemoveSsid: (String) -> Unit,
    onDetectWifi: () -> Unit,
    onOpenAccessibilitySettings: () -> Boolean,
    onSelfEnableAccessibility: () -> Unit,
    onOpenNetworkSettings: () -> Unit,
    onOpenQuickHud: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent
    val firstFocus = remember { FocusRequester() }

    var activeTab by remember { mutableStateOf(SmartSceneTab.APPS) }
    var showAdbDialog by remember { mutableStateOf(false) }
    var showAutoStartPicker by remember { mutableStateOf(false) }
    var showModeAppPicker by remember { mutableStateOf(false) }
    var showKeyRecorder by remember { mutableStateOf(false) }

    val anySceneActive = a11yActive || wifiEnabled

    HudBackground(active = anySceneActive) {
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
                            text = stringResource(DesignR.string.opt_on_demand),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    actions = {
                        IconButton(onClick = onOpenNetworkSettings, modifier = Modifier.tvFocusHighlight(24)) {
                            Icon(
                                Icons.Rounded.VpnLock,
                                contentDescription = stringResource(DesignR.string.network),
                                tint = accent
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
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 1. Accessibility Engine Live Status Banner
                AccessibilityStatusBanner(
                    a11yActive = a11yActive,
                    canSelfEnableA11y = canSelfEnableA11y,
                    lastFgPkg = lastFgPkg,
                    firstFocus = firstFocus,
                    onSelfEnable = onSelfEnableAccessibility,
                    onOpenSettings = {
                        if (!onOpenAccessibilitySettings()) {
                            showAdbDialog = true
                        }
                    },
                    onShowAdbGuide = { showAdbDialog = true }
                )

                // 2. Segmented Tab Bar (App Scenes | Hotkeys & Overlay | Wi-Fi Scene)
                SmartSceneTabBar(
                    activeTab = activeTab,
                    accent = accent,
                    onSelectTab = { activeTab = it }
                )

                // 3. Tab Content
                when (activeTab) {
                    SmartSceneTab.APPS -> AppScenesPane(
                        appAutoStartEnabled = appAutoStartEnabled,
                        appAutoStartStrategy = appAutoStartStrategy,
                        appAutoStartPackages = appAutoStartPackages,
                        appAutoStopDelaySec = appAutoStopDelaySec,
                        onToggleAppAutoStart = onToggleAppAutoStart,
                        onSelectAppStrategy = onSelectAppStrategy,
                        onSelectStopDelay = onSelectStopDelay,
                        onOpenAutoStartPicker = { showAutoStartPicker = true },
                        onRemoveAutoStartPkg = { pkg ->
                            onUpdateAutoStartPackages(appAutoStartPackages - pkg)
                        },
                        appModeSwitchEnabled = appModeSwitchEnabled,
                        appModeFallback = appModeFallback,
                        appModeRules = appModeRules,
                        onToggleAppModeSwitch = onToggleAppModeSwitch,
                        onSelectModeFallback = onSelectModeFallback,
                        onOpenModeAppPicker = { showModeAppPicker = true },
                        onSetAppModeRule = onSetAppModeRule,
                    )

                    SmartSceneTab.HOTKEYS -> HotkeysAndOverlayPane(
                        tvShortcutEnabled = tvShortcutEnabled,
                        tvShortcutPreset = tvShortcutPreset,
                        tvShortcutCustomKeyCode = tvShortcutCustomKeyCode,
                        tvShortcutCustomDoubleTap = tvShortcutCustomDoubleTap,
                        phoneVolumeChordEnabled = phoneVolumeChordEnabled,
                        phoneVolumeTriggerMode = phoneVolumeTriggerMode,
                        preferA11yOverlay = preferA11yOverlay,
                        tvOverlayCorner = tvOverlayCorner,
                        tvCloseToMini = tvCloseToMini,
                        onOpenQuickHud = onOpenQuickHud,
                        onToggleTvShortcut = onToggleTvShortcut,
                        onSelectTvPreset = onSelectTvPreset,
                        onToggleCustomDoubleTap = { dbl ->
                            if (tvShortcutCustomKeyCode > 0) {
                                onSaveCustomTvKey(tvShortcutCustomKeyCode, dbl)
                            }
                        },
                        onOpenKeyRecorder = { showKeyRecorder = true },
                        onTogglePhoneChord = onTogglePhoneChord,
                        onSelectPhoneVolumeMode = onSelectPhoneVolumeMode,
                        onTogglePreferA11yOverlay = onTogglePreferA11yOverlay,
                        onSelectTvCorner = onSelectTvCorner,
                        onToggleTvCloseToMini = onToggleTvCloseToMini,
                    )

                    SmartSceneTab.WIFI -> TrustedWifiScenePane(
                        enabled = wifiEnabled,
                        action = wifiAction,
                        ssids = ssids,
                        inputSsid = inputSsid,
                        detectedSsid = detectedSsid,
                        onToggleEnabled = onToggleWifiEnabled,
                        onSelectAction = onSelectWifiAction,
                        onInputChange = onInputChange,
                        onAddSsid = onAddSsid,
                        onRemoveSsid = onRemoveSsid,
                        onDetectWifi = onDetectWifi,
                    )
                }

                Spacer(Modifier.height(18.dp))
            }
        }
    }

    if (showAdbDialog) {
        AdbActivationGuideDialog(
            commands = remember(context) { ForegroundAppTracker.buildAdbActivationCommands(context) },
            onDismiss = { showAdbDialog = false }
        )
    }

    if (showAutoStartPicker) {
        AppPickerHudDialog(
            selectedPackages = appAutoStartPackages,
            multiSelect = true,
            onTogglePackage = { pkg ->
                val next = if (pkg in appAutoStartPackages) appAutoStartPackages - pkg else appAutoStartPackages + pkg
                onUpdateAutoStartPackages(next)
            },
            onSelectSingle = {},
            onDismiss = { showAutoStartPicker = false }
        )
    }

    if (showModeAppPicker) {
        AppPickerHudDialog(
            selectedPackages = appModeRules.keys,
            multiSelect = false,
            onTogglePackage = {},
            onSelectSingle = { pkg ->
                val defaultMode = appModeRules[pkg] ?: "Global"
                onSetAppModeRule(pkg, defaultMode)
                showModeAppPicker = false
            },
            onDismiss = { showModeAppPicker = false }
        )
    }

    if (showKeyRecorder) {
        RemoteKeyRecorderDialog(
            initialKeyCode = tvShortcutCustomKeyCode,
            initialDoubleTap = tvShortcutCustomDoubleTap,
            onConfirm = { code, dbl ->
                onSaveCustomTvKey(code, dbl)
                showKeyRecorder = false
            },
            onDismiss = { showKeyRecorder = false }
        )
    }
}

@Composable
private fun AccessibilityStatusBanner(
    a11yActive: Boolean,
    canSelfEnableA11y: Boolean,
    lastFgPkg: String,
    firstFocus: FocusRequester,
    onSelfEnable: () -> Unit,
    onOpenSettings: () -> Unit,
    onShowAdbGuide: () -> Unit,
) {
    val context = LocalContext.current
    val isTv = remember(context) { TvDeviceInfo.isTelevisionHardware(context) }
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent
    val statusColor = if (a11yActive) ext.success else ext.warning
    val fgLabel = ForegroundAppTracker.rememberAppLabel(lastFgPkg)

    HudGlassSurface(
        cornerRadius = 15.dp,
        highlighted = a11yActive,
        elevated = true,
        showReticles = true,
        modifier = Modifier.fillMaxWidth()
    ) {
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
                LivePulseDot(color = statusColor, dotSize = 8.dp, active = a11yActive)
                Text(
                    text = stringResource(DesignR.string.opt_a11y_status_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                HudTechBadge(
                    text = stringResource(
                        if (a11yActive) DesignR.string.opt_a11y_status_active
                        else DesignR.string.opt_a11y_status_inactive
                    ),
                    accent = statusColor
                )
            }

            Text(
                text = stringResource(
                    when {
                        a11yActive -> DesignR.string.opt_a11y_status_desc_on
                        isTv -> DesignR.string.opt_a11y_status_desc_off_tv
                        else -> DesignR.string.opt_a11y_status_desc_off_phone
                    }
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (lastFgPkg.isNotBlank()) {
                Text(
                    text = stringResource(
                        DesignR.string.opt_a11y_current_fg_fmt,
                        "${fgLabel.ifBlank { lastFgPkg }} ($lastFgPkg)"
                    ),
                    style = HudMonoTextStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (!a11yActive && canSelfEnableA11y) {
                HudModalPrimaryButton(
                    text = stringResource(DesignR.string.opt_priv_fix_a11y_title),
                    icon = Icons.Rounded.VerifiedUser,
                    accentColor = ext.success,
                    onClick = onSelfEnable,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(firstFocus)
                )
            }

            if (isTv) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    HudModalPrimaryButton(
                        text = stringResource(DesignR.string.opt_a11y_btn_open_settings),
                        icon = Icons.Rounded.AccessibilityNew,
                        accentColor = accent,
                        onClick = onOpenSettings,
                        modifier = Modifier
                            .weight(1.2f)
                            .then(if (a11yActive || !canSelfEnableA11y) Modifier.focusRequester(firstFocus) else Modifier)
                    )
                    HudModalSecondaryButton(
                        text = stringResource(DesignR.string.opt_a11y_btn_adb_guide),
                        icon = Icons.Rounded.Terminal,
                        tint = ext.accentViolet,
                        onClick = onShowAdbGuide,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                HudModalPrimaryButton(
                    text = stringResource(DesignR.string.opt_a11y_btn_open_settings),
                    icon = Icons.Rounded.AccessibilityNew,
                    accentColor = accent,
                    onClick = onOpenSettings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (a11yActive || !canSelfEnableA11y) Modifier.focusRequester(firstFocus) else Modifier)
                )
            }
        }
    }
}

@Composable
private fun SmartSceneTabBar(
    activeTab: SmartSceneTab,
    accent: Color,
    onSelectTab: (SmartSceneTab) -> Unit,
) {
    val ext = LocalCmfaColors.current
    val items = listOf(
        SmartSceneTab.APPS to stringResource(DesignR.string.opt_a11y_tab_apps),
        SmartSceneTab.HOTKEYS to stringResource(DesignR.string.opt_a11y_tab_hotkeys),
        SmartSceneTab.WIFI to stringResource(DesignR.string.opt_a11y_tab_wifi),
    )

    Row(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ext.recessedSurface)
            .border(0.8.dp, ext.cardBorder, RoundedCornerShape(12.dp))
            .padding(3.dp)
    ) {
        items.forEach { (tab, label) ->
            val selected = activeTab == tab
            val bg by animateColorAsState(
                targetValue = if (selected) accent else Color.Transparent,
                label = "sceneTabBg"
            )
            val fg = if (selected) {
                if (accent.luminance() > 0.45f) Color(0xFF031720) else Color.White
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(bg)
                    .tvFocusHighlight(9)
                    .bouncyClickable(pressedScale = 0.96f) { onSelectTab(tab) }
                    .padding(vertical = 8.dp)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = fg,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun AppScenesPane(
    appAutoStartEnabled: Boolean,
    appAutoStartStrategy: String,
    appAutoStartPackages: Set<String>,
    appAutoStopDelaySec: Int,
    onToggleAppAutoStart: (Boolean) -> Unit,
    onSelectAppStrategy: (String) -> Unit,
    onSelectStopDelay: (Int) -> Unit,
    onOpenAutoStartPicker: () -> Unit,
    onRemoveAutoStartPkg: (String) -> Unit,
    appModeSwitchEnabled: Boolean,
    appModeFallback: String,
    appModeRules: Map<String, String>,
    onToggleAppModeSwitch: (Boolean) -> Unit,
    onSelectModeFallback: (String) -> Unit,
    onOpenModeAppPicker: () -> Unit,
    onSetAppModeRule: (String, String?) -> Unit,
) {
    val context = LocalContext.current
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Card 1: Per-App Auto Start / Stop
        HudGlassSurface(cornerRadius = 15.dp, highlighted = appAutoStartEnabled, modifier = Modifier.fillMaxWidth()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(11.dp),
                modifier = Modifier.padding(16.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = stringResource(DesignR.string.opt_a11y_autostart_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = stringResource(DesignR.string.opt_a11y_autostart_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = appAutoStartEnabled,
                        onCheckedChange = onToggleAppAutoStart,
                        modifier = Modifier.tvFocusHighlight(16)
                    )
                }

                Text(
                    text = stringResource(DesignR.string.opt_a11y_strategy_label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                ) {
                    HudFilterPill(
                        label = stringResource(DesignR.string.opt_a11y_strategy_whitelist),
                        selected = appAutoStartStrategy == "whitelist",
                        accentColor = accent,
                        onClick = { onSelectAppStrategy("whitelist") }
                    )
                    HudFilterPill(
                        label = stringResource(DesignR.string.opt_a11y_strategy_start_only),
                        selected = appAutoStartStrategy == "start_only",
                        accentColor = ext.success,
                        onClick = { onSelectAppStrategy("start_only") }
                    )
                    HudFilterPill(
                        label = stringResource(DesignR.string.opt_a11y_strategy_blacklist),
                        selected = appAutoStartStrategy == "pause_blacklist",
                        accentColor = ext.accentViolet,
                        onClick = { onSelectAppStrategy("pause_blacklist") }
                    )
                }

                val hintRes = when (appAutoStartStrategy) {
                    "start_only" -> DesignR.string.opt_a11y_strategy_start_only_hint
                    "pause_blacklist" -> DesignR.string.opt_a11y_strategy_blacklist_hint
                    else -> DesignR.string.opt_a11y_strategy_whitelist_hint
                }
                Text(
                    text = stringResource(hintRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (appAutoStartStrategy != "start_only") {
                    Text(
                        text = stringResource(DesignR.string.opt_a11y_delay_label),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(5, 15, 30, 60).forEach { sec ->
                            HudFilterPill(
                                label = stringResource(DesignR.string.opt_a11y_delay_sec_fmt, sec),
                                selected = appAutoStopDelaySec == sec,
                                accentColor = accent,
                                onClick = { onSelectStopDelay(sec) }
                            )
                        }
                    }
                }

                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.opt_a11y_pick_apps_btn, appAutoStartPackages.size),
                    icon = Icons.Rounded.Add,
                    tint = accent,
                    onClick = onOpenAutoStartPicker,
                    modifier = Modifier.fillMaxWidth()
                )

                if (appAutoStartPackages.isEmpty()) {
                    Text(
                        text = stringResource(DesignR.string.opt_a11y_autostart_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.animateContentSize()
                    ) {
                        appAutoStartPackages.sorted().forEach { pkg ->
                            val label = ForegroundAppTracker.rememberAppLabel(pkg)
                            val icon = ForegroundAppTracker.rememberAppIcon(pkg)
                            ConfiguredAppRow(
                                pkg = pkg,
                                label = label,
                                icon = icon,
                                onRemove = { onRemoveAutoStartPkg(pkg) }
                            )
                        }
                    }
                }
            }
        }

        // Card 2: Per-App Mode Switching
        HudGlassSurface(cornerRadius = 15.dp, highlighted = appModeSwitchEnabled, modifier = Modifier.fillMaxWidth()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(11.dp),
                modifier = Modifier.padding(16.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = stringResource(DesignR.string.opt_a11y_appmode_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = stringResource(DesignR.string.opt_a11y_appmode_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = appModeSwitchEnabled,
                        onCheckedChange = onToggleAppModeSwitch,
                        modifier = Modifier.tvFocusHighlight(16)
                    )
                }

                Text(
                    text = stringResource(DesignR.string.opt_a11y_fallback_label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                ) {
                    listOf(
                        "restore" to stringResource(DesignR.string.opt_a11y_fallback_restore),
                        "Rule" to stringResource(DesignR.string.opt_mode_rule),
                        "Global" to stringResource(DesignR.string.opt_mode_global),
                        "Direct" to stringResource(DesignR.string.opt_mode_direct),
                    ).forEach { (key, title) ->
                        HudFilterPill(
                            label = title,
                            selected = appModeFallback == key,
                            accentColor = accent,
                            onClick = { onSelectModeFallback(key) }
                        )
                    }
                }

                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.opt_a11y_add_mode_rule_btn),
                    icon = Icons.Rounded.Add,
                    tint = ext.accentViolet,
                    onClick = onOpenModeAppPicker,
                    modifier = Modifier.fillMaxWidth()
                )

                if (appModeRules.isEmpty()) {
                    Text(
                        text = stringResource(DesignR.string.opt_a11y_appmode_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier.animateContentSize()
                    ) {
                        appModeRules.entries.sortedBy { it.key }.forEach { (pkg, mode) ->
                            val label = ForegroundAppTracker.rememberAppLabel(pkg)
                            val icon = ForegroundAppTracker.rememberAppIcon(pkg)
                            ConfiguredAppModeRow(
                                pkg = pkg,
                                label = label,
                                icon = icon,
                                currentMode = mode,
                                onSelectMode = { nextMode -> onSetAppModeRule(pkg, nextMode) },
                                onRemove = { onSetAppModeRule(pkg, null) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfiguredAppRow(
    pkg: String,
    label: String,
    icon: androidx.compose.ui.graphics.ImageBitmap?,
    onRemove: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val shape = RoundedCornerShape(11.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(ext.recessedSurface.copy(alpha = 0.78f))
            .border(0.8.dp, ext.cardBorder, shape)
            .padding(start = 11.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
    ) {
        if (icon != null) {
            Image(
                bitmap = icon,
                contentDescription = null,
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(6.dp))
            )
        } else {
            Icon(Icons.Rounded.Apps, contentDescription = null, modifier = Modifier.size(24.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = pkg,
                style = HudMonoTextStyle.copy(fontSize = 10.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(onClick = onRemove, modifier = Modifier.tvFocusHighlight(14)) {
            Icon(
                Icons.Rounded.DeleteOutline,
                contentDescription = null,
                tint = ext.danger,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun ConfiguredAppModeRow(
    pkg: String,
    label: String,
    icon: androidx.compose.ui.graphics.ImageBitmap?,
    currentMode: String,
    onSelectMode: (String) -> Unit,
    onRemove: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent
    val shape = RoundedCornerShape(11.dp)

    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(ext.recessedSurface.copy(alpha = 0.78f))
            .border(0.8.dp, ext.cardBorder, shape)
            .padding(horizontal = 11.dp, vertical = 8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (icon != null) {
                Image(
                    bitmap = icon,
                    contentDescription = null,
                    modifier = Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(6.dp))
                )
            } else {
                Icon(Icons.Rounded.Apps, contentDescription = null, modifier = Modifier.size(22.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = pkg,
                    style = HudMonoTextStyle.copy(fontSize = 10.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onRemove,
                modifier = Modifier
                    .size(28.dp)
                    .tvFocusHighlight(14)
            ) {
                Icon(
                    Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    tint = ext.danger,
                    modifier = Modifier.size(17.dp)
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            listOf(
                Triple("Rule", stringResource(DesignR.string.opt_mode_rule), accent),
                Triple("Global", stringResource(DesignR.string.opt_mode_global), ext.accentViolet),
                Triple("Direct", stringResource(DesignR.string.opt_mode_direct), ext.success),
            ).forEach { (mKey, mLabel, mColor) ->
                HudFilterPill(
                    label = mLabel,
                    selected = currentMode.equals(mKey, ignoreCase = true),
                    accentColor = mColor,
                    onClick = { onSelectMode(mKey) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun HotkeysAndOverlayPane(
    tvShortcutEnabled: Boolean,
    tvShortcutPreset: String,
    tvShortcutCustomKeyCode: Int,
    tvShortcutCustomDoubleTap: Boolean,
    phoneVolumeChordEnabled: Boolean,
    phoneVolumeTriggerMode: String,
    preferA11yOverlay: Boolean,
    tvOverlayCorner: String,
    tvCloseToMini: Boolean,
    onOpenQuickHud: () -> Unit,
    onToggleTvShortcut: (Boolean) -> Unit,
    onSelectTvPreset: (String) -> Unit,
    onToggleCustomDoubleTap: (Boolean) -> Unit,
    onOpenKeyRecorder: () -> Unit,
    onTogglePhoneChord: (Boolean) -> Unit,
    onSelectPhoneVolumeMode: (String) -> Unit,
    onTogglePreferA11yOverlay: (Boolean) -> Unit,
    onSelectTvCorner: (String) -> Unit,
    onToggleTvCloseToMini: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val isTv = remember(context) { TvDeviceInfo.isTelevisionHardware(context) }
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HudModalPrimaryButton(
            text = stringResource(DesignR.string.opt_a11y_launch_qhud_btn),
            icon = Icons.Rounded.PictureInPictureAlt,
            accentColor = accent,
            onClick = onOpenQuickHud,
            modifier = Modifier.fillMaxWidth()
        )
        // 1. TV Remote 1-Key Quick HUD (TV-only)
        if (isTv) {
            HudGlassSurface(cornerRadius = 15.dp, highlighted = tvShortcutEnabled, modifier = Modifier.fillMaxWidth()) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(16.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = stringResource(DesignR.string.opt_a11y_tv_hotkey_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = stringResource(DesignR.string.opt_a11y_tv_hotkey_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = tvShortcutEnabled,
                            onCheckedChange = onToggleTvShortcut,
                            modifier = Modifier.tvFocusHighlight(16)
                        )
                    }

                    val presets = listOf(
                        "double_menu" to stringResource(DesignR.string.opt_a11y_tv_preset_double_menu),
                        "long_menu" to stringResource(DesignR.string.opt_a11y_tv_preset_long_menu),
                        "prog_red" to stringResource(DesignR.string.opt_a11y_tv_preset_red),
                        "prog_green" to stringResource(DesignR.string.opt_a11y_tv_preset_green),
                        "prog_yellow" to stringResource(DesignR.string.opt_a11y_tv_preset_yellow),
                        "prog_blue" to stringResource(DesignR.string.opt_a11y_tv_preset_blue),
                        "info" to stringResource(DesignR.string.opt_a11y_tv_preset_info),
                        "custom" to stringResource(DesignR.string.opt_a11y_tv_preset_custom),
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        presets.forEach { (key, label) ->
                            HudFilterPill(
                                label = label,
                                selected = tvShortcutPreset == key,
                                accentColor = accent,
                                onClick = { onSelectTvPreset(key) }
                            )
                        }
                    }

                    if (tvShortcutCustomKeyCode > 0) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(
                                    DesignR.string.opt_a11y_custom_key_fmt,
                                    ForegroundAppTracker.formatKeyCodeName(tvShortcutCustomKeyCode),
                                    stringResource(
                                        if (tvShortcutCustomDoubleTap) DesignR.string.opt_a11y_custom_double
                                        else DesignR.string.opt_a11y_custom_single
                                    )
                                ),
                                style = HudMonoTextStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                                color = ext.accentViolet,
                                modifier = Modifier.weight(1f)
                            )
                            HudFilterPill(
                                label = stringResource(DesignR.string.opt_a11y_custom_single),
                                selected = !tvShortcutCustomDoubleTap,
                                accentColor = accent,
                                onClick = { onToggleCustomDoubleTap(false) }
                            )
                            HudFilterPill(
                                label = stringResource(DesignR.string.opt_a11y_custom_double),
                                selected = tvShortcutCustomDoubleTap,
                                accentColor = ext.accentViolet,
                                onClick = { onToggleCustomDoubleTap(true) }
                            )
                        }
                    }

                    HudModalSecondaryButton(
                        text = stringResource(DesignR.string.opt_a11y_record_key_btn),
                        icon = Icons.Rounded.SettingsRemote,
                        tint = accent,
                        onClick = onOpenKeyRecorder,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // 2. Phone Volume Key Quick HUD Trigger (Phone-only)
        if (!isTv) {
            val lastObservedKey = ForegroundAppTracker.lastObservedKeyLabel
            HudGlassSurface(cornerRadius = 15.dp, highlighted = phoneVolumeChordEnabled, modifier = Modifier.fillMaxWidth()) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = stringResource(DesignR.string.opt_a11y_phone_chord_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = stringResource(DesignR.string.opt_a11y_phone_chord_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = phoneVolumeChordEnabled,
                            onCheckedChange = onTogglePhoneChord,
                            modifier = Modifier.tvFocusHighlight(16)
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        listOf(
                            "vol_down_double" to stringResource(DesignR.string.opt_a11y_phone_mode_vol_down_double),
                            "vol_up_long" to stringResource(DesignR.string.opt_a11y_phone_mode_vol_up_long),
                            "vol_chord" to stringResource(DesignR.string.opt_a11y_phone_mode_chord),
                        ).forEach { (mKey, mLabel) ->
                            HudFilterPill(
                                label = mLabel,
                                selected = phoneVolumeTriggerMode == mKey,
                                accentColor = accent,
                                onClick = { onSelectPhoneVolumeMode(mKey) }
                            )
                        }
                    }

                    if (lastObservedKey.isNotBlank()) {
                        Text(
                            text = stringResource(DesignR.string.opt_a11y_last_key_fmt, lastObservedKey),
                            style = HudMonoTextStyle.copy(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold),
                            color = ext.success,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // 3. TV Floating HUD Enhancements (TV-only)
        if (isTv) {
            HudGlassSurface(cornerRadius = 15.dp, modifier = Modifier.fillMaxWidth()) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(16.dp)
                ) {
                    Text(
                        text = stringResource(DesignR.string.opt_a11y_tv_overlay_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(DesignR.string.opt_a11y_prefer_overlay_title),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = stringResource(DesignR.string.opt_a11y_prefer_overlay_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = preferA11yOverlay,
                            onCheckedChange = onTogglePreferA11yOverlay,
                            modifier = Modifier.tvFocusHighlight(16)
                        )
                    }

                    HorizontalDivider(color = ext.cardBorder)

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(DesignR.string.opt_a11y_tv_mini_pin_title),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = stringResource(DesignR.string.opt_a11y_tv_mini_pin_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = tvCloseToMini,
                            onCheckedChange = onToggleTvCloseToMini,
                            modifier = Modifier.tvFocusHighlight(16)
                        )
                    }

                    Text(
                        text = stringResource(DesignR.string.opt_a11y_corner_label),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        listOf(
                            "top_end" to stringResource(DesignR.string.opt_a11y_corner_top_end),
                            "bottom_end" to stringResource(DesignR.string.opt_a11y_corner_bottom_end),
                            "bottom_start" to stringResource(DesignR.string.opt_a11y_corner_bottom_start),
                            "top_start" to stringResource(DesignR.string.opt_a11y_corner_top_start),
                            "center" to stringResource(DesignR.string.opt_a11y_corner_center),
                        ).forEach { (pos, label) ->
                            HudFilterPill(
                                label = label,
                                selected = tvOverlayCorner == pos,
                                accentColor = accent,
                                onClick = { onSelectTvCorner(pos) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrustedWifiScenePane(
    enabled: Boolean,
    action: String,
    ssids: List<String>,
    inputSsid: String,
    detectedSsid: String?,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectAction: (String) -> Unit,
    onInputChange: (String) -> Unit,
    onAddSsid: (String) -> Unit,
    onRemoveSsid: (String) -> Unit,
    onDetectWifi: () -> Unit,
) {
    val extColors = LocalCmfaColors.current

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HudGlassSurface(
            cornerRadius = 14.dp,
            highlighted = enabled,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(DesignR.string.opt_od_enable_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(DesignR.string.opt_od_enable_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.tvFocusHighlight(16)
                )
            }
        }

        HudGlassSurface(
            cornerRadius = 14.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(DesignR.string.opt_od_action_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    HudFilterPill(
                        label = stringResource(DesignR.string.opt_od_action_direct),
                        selected = action == "direct",
                        onClick = { onSelectAction("direct") },
                        accentColor = extColors.accentCyan,
                        modifier = Modifier.weight(1f)
                    )
                    HudFilterPill(
                        label = stringResource(DesignR.string.opt_od_action_pause),
                        selected = action == "pause",
                        onClick = { onSelectAction("pause") },
                        accentColor = extColors.accentViolet,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = extColors.cardSurface),
            border = cmfaCardBorder(),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(DesignR.string.opt_od_list_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )

                val detectInt = remember { MutableInteractionSource() }
                FilledTonalButton(
                    onClick = onDetectWifi,
                    interactionSource = detectInt,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvFocusHighlight(12)
                        .pressScale(detectInt, 0.96f)
                ) {
                    Icon(
                        Icons.Rounded.WifiFind,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = detectedSsid?.let {
                            stringResource(DesignR.string.opt_od_add_detected, it)
                        } ?: stringResource(DesignR.string.opt_od_add_current),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TvOutlinedTextField(
                        value = inputSsid,
                        onValueChange = onInputChange,
                        label = { Text(stringResource(DesignR.string.opt_od_ssid_label)) },
                        placeholder = { Text(stringResource(DesignR.string.opt_od_ssid_hint)) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    )
                    val addInt = remember { MutableInteractionSource() }
                    Button(
                        onClick = { onAddSsid(inputSsid) },
                        enabled = inputSsid.isNotBlank(),
                        interactionSource = addInt,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                        modifier = Modifier
                            .tvFocusHighlight(12)
                            .pressScale(addInt, 0.94f)
                    ) {
                        Text(
                            text = stringResource(DesignR.string.opt_od_add_btn),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                if (ssids.isEmpty()) {
                    Text(
                        text = stringResource(DesignR.string.opt_od_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.animateContentSize()
                    ) {
                        ssids.forEach { ssid ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            Icons.Rounded.Wifi,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Text(
                                            text = ssid,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(onClick = { onRemoveSsid(ssid) }, modifier = Modifier.tvFocusHighlight(14)) {
                                        Icon(
                                            Icons.Rounded.DeleteOutline,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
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
private fun AdbActivationGuideDialog(
    commands: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent

    HudComposeDialog(onDismissRequest = onDismiss, accentColor = accent) {
        Column(verticalArrangement = Arrangement.spacedBy(11.dp), modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.Terminal, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
                Text(
                    text = stringResource(DesignR.string.opt_a11y_adb_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
            }

            Text(
                text = stringResource(DesignR.string.opt_a11y_adb_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(ext.terminalBg)
                    .border(0.9.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                    .padding(11.dp)
            ) {
                Text(
                    text = commands,
                    style = HudMonoTextStyle.copy(fontSize = 10.5.sp, lineHeight = 15.sp),
                    color = Color(0xFF38BDF8),
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.close),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                HudModalPrimaryButton(
                    text = stringResource(DesignR.string.opt_a11y_adb_copy),
                    icon = Icons.Rounded.ContentCopy,
                    accentColor = accent,
                    onClick = {
                        context.getSystemService<ClipboardManager>()?.setPrimaryClip(
                            ClipData.newPlainText("adb_accessibility", commands)
                        )
                        Toast.makeText(context, DesignR.string.opt_a11y_adb_copied, Toast.LENGTH_SHORT).show()
                        onDismiss()
                    },
                    modifier = Modifier.weight(1.3f)
                )
            }
        }
    }
}

@Composable
private fun AppPickerHudDialog(
    selectedPackages: Set<String>,
    multiSelect: Boolean,
    onTogglePackage: (String) -> Unit,
    onSelectSingle: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent

    var query by remember { mutableStateOf("") }
    var showSystem by remember { mutableStateOf(false) }
    var allApps by remember { mutableStateOf<List<InstalledAppEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    val recentFg = ForegroundAppTracker.lastTargetAppPackage

    LaunchedEffect(Unit) {
        allApps = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val selfPkg = context.packageName
            pm.getInstalledApplications(0)
                .asSequence()
                .filter { it.packageName != selfPkg }
                .map { ai ->
                    val isSys = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                        (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                    val label = runCatching { pm.getApplicationLabel(ai).toString().trim() }
                        .getOrDefault(ai.packageName)
                        .ifBlank { ai.packageName }
                    InstalledAppEntry(
                        packageName = ai.packageName,
                        label = label,
                        isSystem = isSys
                    )
                }
                .toList()
        }
        loading = false
    }

    val filtered = remember(allApps, query, showSystem, selectedPackages, recentFg) {
        val q = query.trim().lowercase(Locale.ROOT)
        allApps
            .filter { app ->
                val sysOk = showSystem || !app.isSystem || app.packageName in selectedPackages || app.packageName == recentFg
                val qOk = q.isEmpty() ||
                    app.label.lowercase(Locale.ROOT).contains(q) ||
                    app.packageName.lowercase(Locale.ROOT).contains(q)
                sysOk && qOk
            }
            .sortedWith(
                compareByDescending<InstalledAppEntry> { it.packageName == recentFg }
                    .thenByDescending { it.packageName in selectedPackages }
                    .thenBy { it.label.lowercase(Locale.ROOT) }
            )
    }

    HudComposeDialog(onDismissRequest = onDismiss, accentColor = accent) {
        Column(verticalArrangement = Arrangement.spacedBy(9.dp), modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(DesignR.string.opt_a11y_picker_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                HudFilterPill(
                    label = stringResource(DesignR.string.opt_a11y_picker_system),
                    selected = showSystem,
                    accentColor = ext.accentViolet,
                    onClick = { showSystem = !showSystem }
                )
            }

            TvOutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = { Text(stringResource(DesignR.string.opt_a11y_picker_search)) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                shape = RoundedCornerShape(11.dp),
                modifier = Modifier.fillMaxWidth()
            )

            if (loading) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                ) {
                    CircularProgressIndicator(color = accent, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
                }
            } else if (filtered.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp)
                ) {
                    Text(
                        text = stringResource(DesignR.string.opt_a11y_picker_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(270.dp)
                ) {
                    items(filtered, key = { it.packageName }) { item ->
                        val isSelected = item.packageName in selectedPackages
                        val isRecent = item.packageName == recentFg
                        val icon = ForegroundAppTracker.rememberAppIcon(item.packageName)
                        val rowShape = RoundedCornerShape(10.dp)

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(rowShape)
                                .background(
                                    if (isSelected) accent.copy(alpha = if (ext.isDark) 0.16f else 0.11f)
                                    else ext.recessedSurface.copy(alpha = 0.80f)
                                )
                                .border(
                                    0.8.dp,
                                    if (isSelected) accent.copy(alpha = 0.6f) else ext.cardBorder,
                                    rowShape
                                )
                                .tvFocusHighlight(10)
                                .bouncyClickable(pressedScale = 0.98f) {
                                    if (multiSelect) onTogglePackage(item.packageName)
                                    else onSelectSingle(item.packageName)
                                }
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                        ) {
                            if (icon != null) {
                                Image(
                                    bitmap = icon,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                )
                            } else {
                                Icon(Icons.Rounded.Apps, contentDescription = null, modifier = Modifier.size(22.dp))
                            }

                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(
                                        text = item.label,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (isRecent) {
                                        HudTechBadge(
                                            text = stringResource(DesignR.string.opt_a11y_picker_recent_badge),
                                            accent = ext.success
                                        )
                                    }
                                }
                                Text(
                                    text = item.packageName,
                                    style = HudMonoTextStyle.copy(fontSize = 9.5.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            if (multiSelect) {
                                Icon(
                                    imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                                    contentDescription = null,
                                    tint = if (isSelected) accent else MaterialTheme.colorScheme.outline,
                                    modifier = Modifier.size(18.dp)
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.ChevronRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.outline,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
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

@Composable
private fun RemoteKeyRecorderDialog(
    initialKeyCode: Int,
    initialDoubleTap: Boolean,
    onConfirm: (Int, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent

    var capturedCode by remember { mutableIntStateOf(initialKeyCode) }
    var doubleTap by remember { mutableStateOf(initialDoubleTap) }

    DisposableEffect(Unit) {
        ForegroundAppTracker.remoteKeyCaptureListener = { code ->
            if (!ForegroundAppTracker.isReservedNavigationKey(code)) {
                capturedCode = code
                true
            } else false
        }
        onDispose {
            ForegroundAppTracker.remoteKeyCaptureListener = null
        }
    }

    HudComposeDialog(onDismissRequest = onDismiss, accentColor = accent) {
        Column(
            verticalArrangement = Arrangement.spacedBy(11.dp),
            modifier = Modifier
                .fillMaxWidth()
                .onPreviewKeyEvent { keyEv ->
                    val native = keyEv.nativeKeyEvent
                    if (native.action == AndroidKeyEvent.ACTION_DOWN &&
                        !ForegroundAppTracker.isReservedNavigationKey(native.keyCode)
                    ) {
                        capturedCode = native.keyCode
                        true
                    } else false
                }
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.SettingsRemote, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
                Text(
                    text = stringResource(DesignR.string.opt_a11y_record_dialog_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            }

            Text(
                text = stringResource(DesignR.string.opt_a11y_record_dialog_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = if (ext.isDark) 0.14f else 0.09f))
                    .border(BorderStroke(1.dp, accent.copy(alpha = 0.5f)), RoundedCornerShape(12.dp))
                    .padding(vertical = 18.dp, horizontal = 12.dp)
            ) {
                Text(
                    text = if (capturedCode > 0) {
                        stringResource(
                            DesignR.string.opt_a11y_record_captured_fmt,
                            ForegroundAppTracker.formatKeyCodeName(capturedCode),
                            capturedCode
                        )
                    } else {
                        "…"
                    },
                    style = HudMonoTextStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
                    color = accent,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                HudFilterPill(
                    label = stringResource(DesignR.string.opt_a11y_custom_single),
                    selected = !doubleTap,
                    accentColor = accent,
                    onClick = { doubleTap = false },
                    modifier = Modifier.weight(1f)
                )
                HudFilterPill(
                    label = stringResource(DesignR.string.opt_a11y_custom_double),
                    selected = doubleTap,
                    accentColor = ext.accentViolet,
                    onClick = { doubleTap = true },
                    modifier = Modifier.weight(1f)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.cancel),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                HudModalPrimaryButton(
                    text = stringResource(DesignR.string.opt_save),
                    icon = Icons.Rounded.CheckCircle,
                    accentColor = accent,
                    onClick = {
                        if (capturedCode > 0) {
                            onConfirm(capturedCode, doubleTap)
                        }
                    },
                    modifier = Modifier.weight(1.3f)
                )
            }
        }
    }
}
