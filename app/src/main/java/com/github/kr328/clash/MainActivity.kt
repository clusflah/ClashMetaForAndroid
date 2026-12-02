package com.github.kr328.clash

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AltRoute
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.util.TvDeviceInfo
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.bridge.Bridge
import com.github.kr328.clash.core.model.ConnectionInfo
import com.github.kr328.clash.core.model.CustomTopology
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.core.model.RulesSnapshot
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.core.util.trafficDownload
import com.github.kr328.clash.core.util.trafficTotal
import com.github.kr328.clash.core.util.trafficUpload
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.design.util.TvCompat
import com.github.kr328.clash.remote.Remote
import com.github.kr328.clash.remote.StatusClient
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.service.util.importedDir
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.HudComposeDialog
import com.github.kr328.clash.ui.HudModalPrimaryButton
import com.github.kr328.clash.ui.HudModalSecondaryButton
import com.github.kr328.clash.ui.TvWirelessAdbGrantDialog
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.Locale

private const val SPARKLINE_WINDOW = 24
private const val MAX_VALID_DELAY = 65535

data class DashboardState(
    val running: Boolean = false,
    val profileName: String? = null,
    val mode: TunnelState.Mode = TunnelState.Mode.Rule,
    val uploadSpeed: String = "0 B/s",
    val downloadSpeed: String = "0 B/s",
    val totalTraffic: String = "0 B",
    val uploadHistory: List<Float> = List(SPARKLINE_WINDOW) { 0f },
    val downloadHistory: List<Float> = List(SPARKLINE_WINDOW) { 0f },
    val activeNodeSummary: String = "",
    val activeNodeDelay: Int = 0,
    val activeConnectionsCount: Int = 0,
    val totalUpBytes: Long = 0L,
    val totalDownBytes: Long = 0L,
    val hasProviders: Boolean = false,
    val pureProxyEndpoint: String? = null,
    val onDemandTrustedCount: Int = 0,
    val rulesTotalCount: Int = 0,
    val rulesTotalHits: Long = 0L,
    val customNodesCount: Int = 0,
    val customChainsCount: Int = 0,
)

class MainActivity : BaseComposeActivity() {

    companion object {
        @Volatile
        private var cachedDashboardState: DashboardState? = null
    }

    private val connJson = Json { ignoreUnknownKeys = true }
    private var state by mutableStateOf(cachedDashboardState ?: DashboardState(running = Remote.broadcasts.clashRunning))
    private var showAboutDialog by mutableStateOf(false)
    private var showTvWirelessAdbDialog by mutableStateOf(false)
    private var aboutVersion by mutableStateOf("")
    private var showPureProxyDialogPort by mutableStateOf<Int?>(null)
    private var availableUpdate by mutableStateOf<AppUpdateManager.ReleaseInfo?>(null)
    private var updateBannerDismissed by mutableStateOf(false)

    private fun updateDashboardState(next: DashboardState) {
        state = next
        cachedDashboardState = next
    }

    private val vpnConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            when (startClashServiceChecked()) {
                StartClashResult.Started -> refreshDashboard()
                else -> promptPureProxyFallback()
            }
        } else {
            promptPureProxyFallback()
        }
    }

    private val notificationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Synchronously seed running & profile state before first Compose frame so reopening
        // MainActivity from background never flashes "已停止 / 尚未选择配置" for 1-2 seconds.
        runCatching {
            StatusClient(this).queryRunningAndProfile()?.let { (isRunningNow, profName) ->
                Remote.broadcasts.clashRunning = isRunningNow
                updateDashboardState(
                    state.copy(
                        running = isRunningNow,
                        profileName = profName ?: state.profileName,
                        uploadSpeed = if (isRunningNow) state.uploadSpeed else "0 B/s",
                        downloadSpeed = if (isRunningNow) state.downloadSpeed else "0 B/s",
                    )
                )
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                if (ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
        runCatching { setupShortcuts() }

        setContent {
            CmfaTheme {
                MainDashboardScreen(
                    state = state,
                    availableUpdate = availableUpdate?.takeIf { it.hasUpdate && !updateBannerDismissed },
                    hasUpdateBadge = availableUpdate?.hasUpdate == true,
                    onClickUpdateBanner = { info ->
                        AppUpdateManager.promptReleaseDialog(this@MainActivity, this@MainActivity, info)
                    },
                    onDismissUpdateBanner = { updateBannerDismissed = true },
                    onToggleClash = ::toggleClash,
                    onSwitchMode = ::switchMode,
                    onOpenProxies = { startActivity(ProxyActivity::class.intent) },
                    onOpenProfiles = { startActivity(ProfilesActivity::class.intent) },
                    onOpenRules = { startActivity(RulesActivity::class.intent) },
                    onOpenWorkshop = { startActivity(NodeWorkshopActivity::class.intent) },
                    onOpenConnections = { startActivity(ConnectionsActivity::class.intent) },
                    onOpenDiagnostics = { startActivity(NetworkDiagnosticsActivity::class.intent) },
                    onOpenAiDiagnostics = { startActivity(AiDiagnosticsActivity::class.intent) },
                    onOpenProviders = { startActivity(ProvidersActivity::class.intent) },
                    onOpenLogs = {
                        if (LogcatService.running) {
                            startActivity(LogcatActivity::class.intent)
                        } else {
                            startActivity(LogsActivity::class.intent)
                        }
                    },
                    onOpenExtendedOverride = { startActivity(ExtendedOverrideActivity::class.intent) },
                    onOpenBackupSync = { startActivity(BackupSyncActivity::class.intent) },
                    onOpenOnDemand = { startActivity(OnDemandSettingsActivity::class.intent) },
                    onOpenSettings = { startActivity(SettingsActivity::class.intent) },
                    onOpenRemoteControl = {
                        launch {
                            RemoteInputController.showRemoteConsole(
                                activity = this@MainActivity,
                                initialTab = "control",
                                onStateChanged = { refreshDashboard() }
                            )
                        }
                    },
                    onOpenTvWirelessAdb = { showTvWirelessAdbDialog = true },
                    onOpenAbout = {
                        launch {
                            aboutVersion = queryAppVersionName()
                            showAboutDialog = true
                        }
                    }
                )

                if (showTvWirelessAdbDialog) {
                    TvWirelessAdbGrantDialog(
                        uiStore = uiStore,
                        onDismiss = { showTvWirelessAdbDialog = false }
                    )
                }

                if (showAboutDialog) {
                    val extColors = LocalCmfaColors.current
                    val accent = if (extColors.isDark) extColors.accentCyan else extColors.techAccent
                    HudComposeDialog(
                        onDismissRequest = { showAboutDialog = false },
                        accentColor = accent,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                HudIconBadge(icon = Icons.Rounded.Info, tint = accent)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = getString(R.string.launch_name),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                HudTechBadge(text = AppUpdateManager.primaryAbi().uppercase(), accent = accent)
                            }

                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = extColors.recessedSurface.copy(alpha = if (extColors.isDark) 0.95f else 0.78f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(0.8.dp, extColors.cardBorder, RoundedCornerShape(10.dp))
                            ) {
                                Text(
                                    text = "$aboutVersion\n${getString(DesignR.string.opt_about_abi, AppUpdateManager.primaryAbi())}",
                                    style = HudMonoTextStyle.copy(fontSize = 11.5.sp, lineHeight = 17.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }

                            // Direct clickable GitHub repository link
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(extColors.recessedSurface.copy(alpha = if (extColors.isDark) 0.95f else 0.78f))
                                    .border(0.8.dp, extColors.cardBorder, RoundedCornerShape(10.dp))
                                    .tvFocusHighlight(10)
                                    .bouncyClickable(pressedScale = 0.97f) {
                                        showAboutDialog = false
                                        LinkOpener.openUrl(
                                            this@MainActivity,
                                            AppUpdateManager.GITHUB_REPO_URL,
                                            getString(DesignR.string.tv_github_repo)
                                        )
                                    }
                                    .padding(horizontal = 10.dp, vertical = 9.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Code,
                                    contentDescription = null,
                                    tint = extColors.accentCyan,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = getString(DesignR.string.tv_github_repo),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = AppUpdateManager.GITHUB_REPO_URL,
                                        style = HudMonoTextStyle.copy(fontSize = 10.sp),
                                        color = extColors.accentCyan,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(
                                    Icons.AutoMirrored.Rounded.OpenInNew,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.outline,
                                    modifier = Modifier.size(15.dp)
                                )
                            }

                            // Direct clickable GitHub Releases link
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(extColors.recessedSurface.copy(alpha = if (extColors.isDark) 0.95f else 0.78f))
                                    .border(0.8.dp, extColors.cardBorder, RoundedCornerShape(10.dp))
                                    .tvFocusHighlight(10)
                                    .bouncyClickable(pressedScale = 0.97f) {
                                        showAboutDialog = false
                                        LinkOpener.openUrl(
                                            this@MainActivity,
                                            AppUpdateManager.GITHUB_RELEASES_URL,
                                            getString(DesignR.string.opt_github_releases_title)
                                        )
                                    }
                                    .padding(horizontal = 10.dp, vertical = 9.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.NewReleases,
                                    contentDescription = null,
                                    tint = extColors.accentViolet,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = getString(DesignR.string.opt_github_releases_title),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = AppUpdateManager.GITHUB_RELEASES_URL,
                                        style = HudMonoTextStyle.copy(fontSize = 10.sp),
                                        color = extColors.accentViolet,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(
                                    Icons.AutoMirrored.Rounded.OpenInNew,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.outline,
                                    modifier = Modifier.size(15.dp)
                                )
                            }

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                HudModalSecondaryButton(
                                    text = getString(DesignR.string.close),
                                    onClick = { showAboutDialog = false }
                                )
                                HudModalPrimaryButton(
                                    text = getString(DesignR.string.tv_check_update),
                                    icon = Icons.Rounded.SystemUpdate,
                                    onClick = {
                                        showAboutDialog = false
                                        AppUpdateManager.checkAndPromptUpdate(this@MainActivity, this@MainActivity)
                                    }
                                )
                            }
                        }
                    }
                }

                showPureProxyDialogPort?.let { port ->
                    val extColors = LocalCmfaColors.current
                    HudComposeDialog(
                        onDismissRequest = { showPureProxyDialogPort = null },
                        accentColor = extColors.warning,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                HudIconBadge(icon = Icons.Rounded.WarningAmber, tint = extColors.warning)
                                Text(
                                    text = getString(DesignR.string.tv_vpn_unsupported_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = getString(DesignR.string.tv_vpn_unsupported_message, port),
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 19.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                HudModalSecondaryButton(
                                    text = getString(DesignR.string.cancel),
                                    onClick = { showPureProxyDialogPort = null }
                                )
                                HudModalPrimaryButton(
                                    text = getString(DesignR.string.tv_switch_pure_proxy, port),
                                    onClick = {
                                        showPureProxyDialogPort = null
                                        launch {
                                            val effectivePort = enablePureProxyModeAndStart(
                                                mixedPort = port.takeIf { it in 1..65535 } ?: DEFAULT_PURE_PROXY_PORT,
                                                allowLan = true
                                            )
                                            val ip = withContext(Dispatchers.IO) {
                                                NetworkIpUtils.listLanIpv4Addresses().firstOrNull() ?: "127.0.0.1"
                                            }
                                            refreshDashboard()
                                            Toast.makeText(
                                                this@MainActivity,
                                                getString(DesignR.string.tv_pure_proxy_started_toast, ip, effectivePort),
                                                Toast.LENGTH_LONG
                                            ).show()
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Silent non-blocking update check once on startup
        launch {
            delay(1800)
            AppUpdateManager.fetchLatestRelease(this@MainActivity).onSuccess { info ->
                if (info.hasUpdate) {
                    availableUpdate = info
                }
            }
        }

        // Live telemetry ticker: real-time speed, sparkline history & active connections count
        launch {
            var tickCount = 0
            while (isActive) {
                if (!isActivityStarted) {
                    delay(1000)
                    continue
                }
                val verifiedRunning = if (tickCount % 2 == 0 || clashRunning != state.running) {
                    val snap = withContext(Dispatchers.IO) {
                        StatusClient(this@MainActivity).queryRunningAndProfile()
                    }
                    if (snap != null) {
                        Remote.broadcasts.clashRunning = snap.first
                        snap.first
                    } else {
                        clashRunning || state.running
                    }
                } else {
                    clashRunning
                }

                if (verifiedRunning) {
                    runCatching {
                        val (nowTraffic, totalTraffic) = withClash {
                            queryTrafficNow() to queryTrafficTotal()
                        }
                        val upBytesSec = unpackTrafficHalf(nowTraffic ushr 32).toFloat()
                        val downBytesSec = unpackTrafficHalf(nowTraffic and 0xFFFFFFFFL).toFloat()
                        val totUp = unpackTrafficHalf(totalTraffic ushr 32)
                        val totDown = unpackTrafficHalf(totalTraffic and 0xFFFFFFFFL)

                        val nextUpHist = (state.uploadHistory.drop(1) + upBytesSec)
                        val nextDownHist = (state.downloadHistory.drop(1) + downBytesSec)

                        var connCount = state.activeConnectionsCount
                        if (tickCount % 3 == 0) {
                            connCount = runCatching {
                                val raw = withClash { queryConnectionsJson() }
                                withContext(Dispatchers.Default) {
                                    connJson.decodeFromString(ListSerializer(ConnectionInfo.serializer()), raw).size
                                }
                            }.getOrDefault(connCount)
                        }
                        var currentDelay = state.activeNodeDelay
                        if (tickCount % 5 == 0) {
                            currentDelay = runCatching {
                                withClash {
                                    val first = queryProxyGroupNames(true).firstOrNull()
                                    if (first != null) resolveLeafDelay(first) else 0
                                }
                            }.getOrDefault(currentDelay)
                        }

                        updateDashboardState(
                            state.copy(
                                running = true,
                                uploadSpeed = "${compactTrafficText(nowTraffic.trafficUpload())}/s",
                                downloadSpeed = "${compactTrafficText(nowTraffic.trafficDownload())}/s",
                                totalTraffic = compactTrafficText(totalTraffic.trafficTotal()),
                                uploadHistory = nextUpHist,
                                downloadHistory = nextDownHist,
                                activeConnectionsCount = connCount,
                                activeNodeDelay = currentDelay,
                                totalUpBytes = totUp,
                                totalDownBytes = totDown,
                            )
                        )
                    }
                    tickCount++
                } else if (state.running || state.activeConnectionsCount != 0) {
                    updateDashboardState(
                        state.copy(
                            running = false,
                            uploadSpeed = "0 B/s",
                            downloadSpeed = "0 B/s",
                            uploadHistory = List(SPARKLINE_WINDOW) { 0f },
                            downloadHistory = List(SPARKLINE_WINDOW) { 0f },
                            activeConnectionsCount = 0,
                            activeNodeDelay = 0,
                        )
                    )
                    tickCount++
                } else {
                    tickCount++
                }
                delay(1000)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        refreshDashboard()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            launch {
                RemoteInputController.showRemoteConsole(
                    activity = this@MainActivity,
                    initialTab = "control",
                    onStateChanged = { refreshDashboard() }
                )
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onStarted() = refreshDashboard()
    override fun onStopped(cause: String?) {
        updateDashboardState(
            state.copy(
                running = false,
                uploadSpeed = "0 B/s",
                downloadSpeed = "0 B/s",
                activeConnectionsCount = 0,
                activeNodeDelay = 0,
            )
        )
        refreshDashboard()
        if (!cause.isNullOrBlank()) {
            Toast.makeText(this, cause, Toast.LENGTH_LONG).show()
        }
    }
    override fun onProfileLoaded() = refreshDashboard()
    override fun onProfileChanged() = refreshDashboard()
    override fun onServiceRecreated() = refreshDashboard()

    private var togglingClash = false

    private fun refreshDashboard() {
        launch {
            Remote.ensureBound()
            val statusSnap = withContext(Dispatchers.IO) {
                StatusClient(this@MainActivity).queryRunningAndProfile()
            }
            val running = if (statusSnap != null) {
                Remote.broadcasts.clashRunning = statusSnap.first
                statusSnap.first
            } else {
                clashRunning
            }
            val statusProfileName = statusSnap?.second

            // Stage 1: Commit running state & active profile name immediately (~3-5ms) so UI
            // never waits on RemoteService binding or heavy JSON queries to show Running state.
            if (state.running != running || (statusProfileName != null && state.profileName != statusProfileName)) {
                updateDashboardState(
                    state.copy(
                        running = running,
                        profileName = statusProfileName ?: state.profileName,
                        uploadSpeed = if (running) state.uploadSpeed else "0 B/s",
                        downloadSpeed = if (running) state.downloadSpeed else "0 B/s",
                    )
                )
            }

            val pureProxy = if (running && !uiStore.enableVpn) {
                val port = withTimeoutOrNull(1500L) { queryPureProxyPort() } ?: DEFAULT_PURE_PROXY_PORT
                val ip = withContext(Dispatchers.IO) {
                    NetworkIpUtils.listLanIpv4Addresses().firstOrNull() ?: "127.0.0.1"
                }
                "$ip:$port"
            } else null

            val onDemandCount = withContext(Dispatchers.IO) {
                runCatching {
                    val srvStore = ServiceStore(this@MainActivity)
                    if (srvStore.onDemandEnabled) srvStore.onDemandTrustedSsids.size else 0
                }.getOrDefault(0)
            }

            val profileName = statusProfileName ?: withTimeoutOrNull(2000L) {
                runCatching { withProfile { queryActive()?.name } }.getOrNull()
            } ?: state.profileName

            var tunnelMode = state.mode
            var hasProviders = state.hasProviders
            var activeNode = if (running) state.activeNodeSummary else ""
            var activeDelay = if (running) state.activeNodeDelay else 0
            var nowTrafficSample: Long? = null
            var totalTrafficSample: Long? = null
            var rawConnsJson: String? = null
            var rawRulesSummaryJson: String? = null
            var topo: CustomTopology? = null

            withTimeoutOrNull(2500L) {
                runCatching {
                    withClash {
                        runCatching { tunnelMode = queryTunnelState().mode }
                        runCatching { hasProviders = queryProviders().isNotEmpty() }
                        runCatching { topo = queryCustomTopology() }
                        if (running) {
                            runCatching {
                                nowTrafficSample = queryTrafficNow()
                                totalTrafficSample = queryTrafficTotal()
                            }
                            runCatching {
                                val names = queryProxyGroupNames(true)
                                val first = names.firstOrNull()
                                if (first != null) {
                                    val group = queryProxyGroup(first, ProxySort.Default)
                                    activeNode = "$first · ${group.now}"
                                    activeDelay = resolveLeafDelay(first)
                                }
                            }
                            runCatching { rawConnsJson = queryConnectionsJson() }
                            runCatching { rawRulesSummaryJson = queryRulesJson("__SUMMARY_ONLY__") }
                        }
                    }
                }
            }

            val (connCount, rulesSnap) = if (running) {
                withContext(Dispatchers.Default) {
                    val cCount = rawConnsJson?.let { raw ->
                        runCatching {
                            connJson.decodeFromString(ListSerializer(ConnectionInfo.serializer()), raw).size
                        }.getOrNull()
                    } ?: state.activeConnectionsCount
                    val rSnap = rawRulesSummaryJson?.let { raw ->
                        runCatching {
                            connJson.decodeFromString(RulesSnapshot.serializer(), raw)
                        }.getOrNull()
                    }
                    cCount to rSnap
                }
            } else {
                0 to null
            }

            val nextUpSpeed = if (running && nowTrafficSample != null) {
                "${compactTrafficText(nowTrafficSample!!.trafficUpload())}/s"
            } else if (running) {
                state.uploadSpeed
            } else {
                "0 B/s"
            }
            val nextDownSpeed = if (running && nowTrafficSample != null) {
                "${compactTrafficText(nowTrafficSample!!.trafficDownload())}/s"
            } else if (running) {
                state.downloadSpeed
            } else {
                "0 B/s"
            }
            val nextTotalTraffic = if (running && totalTrafficSample != null) {
                compactTrafficText(totalTrafficSample!!.trafficTotal())
            } else {
                state.totalTraffic
            }
            val nextTotUp = if (running && totalTrafficSample != null) {
                unpackTrafficHalf(totalTrafficSample!! ushr 32)
            } else {
                state.totalUpBytes
            }
            val nextTotDown = if (running && totalTrafficSample != null) {
                unpackTrafficHalf(totalTrafficSample!! and 0xFFFFFFFFL)
            } else {
                state.totalDownBytes
            }

            updateDashboardState(
                state.copy(
                    running = running,
                    profileName = profileName,
                    mode = tunnelMode,
                    uploadSpeed = nextUpSpeed,
                    downloadSpeed = nextDownSpeed,
                    totalTraffic = nextTotalTraffic,
                    totalUpBytes = nextTotUp,
                    totalDownBytes = nextTotDown,
                    hasProviders = hasProviders,
                    pureProxyEndpoint = pureProxy,
                    activeNodeSummary = activeNode,
                    activeNodeDelay = activeDelay,
                    activeConnectionsCount = connCount,
                    onDemandTrustedCount = onDemandCount,
                    rulesTotalCount = rulesSnap?.totalCount ?: if (running) state.rulesTotalCount else 0,
                    rulesTotalHits = rulesSnap?.totalHits ?: if (running) state.rulesTotalHits else 0L,
                    customNodesCount = topo?.nodes?.size ?: state.customNodesCount,
                    customChainsCount = topo?.chains?.size ?: state.customChainsCount,
                )
            )
            runCatching {
                ClashAppWidgetProvider.requestUpdate(this@MainActivity)
                TileService.requestUpdate(this@MainActivity)
            }
        }
    }

    private fun toggleClash() {
        if (togglingClash) return
        togglingClash = true
        launch {
            try {
                Remote.ensureBound()
                val liveSnap = withContext(Dispatchers.IO) {
                    StatusClient(this@MainActivity).queryRunningAndProfile()
                }
                val currentlyRunning = liveSnap?.first ?: (clashRunning || state.running)
                if (currentlyRunning) {
                    stopClashService()
                    Remote.broadcasts.clashRunning = false
                    updateDashboardState(
                        state.copy(
                            running = false,
                            uploadSpeed = "0 B/s",
                            downloadSpeed = "0 B/s",
                            activeConnectionsCount = 0,
                        )
                    )
                    refreshDashboard()
                    return@launch
                }

                val active = withTimeoutOrNull(2000L) {
                    runCatching { withProfile { queryActive() } }.getOrNull()
                }
                val hasImportedProfile = if (active != null) {
                    active.imported
                } else {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val uuid = ServiceStore(this@MainActivity).activeProfile
                            uuid != null && importedDir.resolve(uuid.toString()).exists()
                        }.getOrDefault(false)
                    }
                }
                if (!hasImportedProfile) {
                    Toast.makeText(this@MainActivity, DesignR.string.no_profile_selected, Toast.LENGTH_LONG).show()
                    startActivity(ProfilesActivity::class.intent)
                    return@launch
                }
                when (val startResult = startClashServiceChecked()) {
                    StartClashResult.Started -> {
                        Remote.broadcasts.clashRunning = true
                        updateDashboardState(state.copy(running = true))
                        refreshDashboard()
                    }
                    is StartClashResult.NeedsVpnConsent -> {
                        runCatching { vpnConsentLauncher.launch(startResult.intent) }
                            .onFailure { promptPureProxyFallback() }
                    }
                    is StartClashResult.VpnUnsupported -> promptPureProxyFallback()
                }
            } finally {
                togglingClash = false
            }
        }
    }

    private fun switchMode(mode: TunnelState.Mode) {
        launch {
            runCatching {
                withClash {
                    val o = queryOverride(Clash.OverrideSlot.Session)
                    o.mode = mode
                    patchOverride(Clash.OverrideSlot.Session, o)
                }
                updateDashboardState(state.copy(mode = mode))
                ClashAppWidgetProvider.requestUpdate(this@MainActivity)
                TileService.requestUpdate(this@MainActivity)
            }
        }
    }

    private fun promptPureProxyFallback() {
        launch {
            showPureProxyDialogPort = queryPureProxyPort()
        }
    }

    private suspend fun queryAppVersionName(): String = withContext(Dispatchers.IO) {
        val pkgVer = packageManager.getPackageInfo(packageName, 0).versionName ?: BuildConfig.VERSION_NAME
        val tvTag = AppUpdateManager.currentReleaseTag()
        "$pkgVer ($tvTag)\n" + Bridge.nativeCoreVersion().replace("_", "-")
    }

    private fun setupShortcuts() {
        if (uiStore.hideAppIcon) return
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
            Intent.FLAG_ACTIVITY_NO_ANIMATION

        val toggle = ShortcutInfoCompat.Builder(this, "toggle_clash")
            .setShortLabel(getString(DesignR.string.shortcut_toggle_short))
            .setLongLabel(getString(DesignR.string.shortcut_toggle_long))
            .setIcon(IconCompat.createWithResource(this, R.drawable.ic_toggle_all))
            .setIntent(
                Intent(Intents.ACTION_TOGGLE_CLASH)
                    .setClassName(this, ExternalControlActivity::class.java.name)
                    .addFlags(flags)
            )
            .setRank(0)
            .build()

        val start = ShortcutInfoCompat.Builder(this, "start_clash")
            .setShortLabel(getString(DesignR.string.shortcut_start_short))
            .setLongLabel(getString(DesignR.string.shortcut_start_long))
            .setIcon(IconCompat.createWithResource(this, R.drawable.ic_toggle_on))
            .setIntent(
                Intent(Intents.ACTION_START_CLASH)
                    .setClassName(this, ExternalControlActivity::class.java.name)
                    .addFlags(flags)
            )
            .setRank(1)
            .build()

        val stop = ShortcutInfoCompat.Builder(this, "stop_clash")
            .setShortLabel(getString(DesignR.string.shortcut_stop_short))
            .setLongLabel(getString(DesignR.string.shortcut_stop_long))
            .setIcon(IconCompat.createWithResource(this, R.drawable.ic_toggle_off))
            .setIntent(
                Intent(Intents.ACTION_STOP_CLASH)
                    .setClassName(this, ExternalControlActivity::class.java.name)
                    .addFlags(flags)
            )
            .setRank(2)
            .build()

        ShortcutManagerCompat.setDynamicShortcuts(this, listOf(toggle, start, stop))
    }
}

private fun com.github.kr328.clash.service.remote.IClashManager.resolveLeafDelay(rootGroupName: String): Int {
    var currName = rootGroupName
    repeat(4) {
        val g = runCatching { queryProxyGroup(currName, ProxySort.Default) }.getOrNull() ?: return 0
        val target = g.proxies.firstOrNull { it.name == g.now } ?: return 0
        val d = target.delay
        if (!target.isGroup) {
            return if (d in 1 until MAX_VALID_DELAY) d else 0
        }
        if (d in 1 until MAX_VALID_DELAY && target.name == currName) {
            return d
        }
        currName = target.name
    }
    return 0
}

private fun unpackTrafficHalf(value: Long): Long {
    val type = (value ushr 30) and 0x3L
    val data = value and 0x3FFFFFFFL
    return when (type) {
        0L -> data
        1L -> data * 1024L
        2L -> data * 1024L * 1024L
        3L -> data * 1024L * 1024L * 1024L
        else -> 0L
    }
}

private fun compactTrafficText(raw: String): String {
    val compact = raw
        .replace(" Bytes", " B")
        .replace(" KiB", " KB")
        .replace(" MiB", " MB")
        .replace(" GiB", " GB")
    val parts = compact.split(" ")
    if (parts.size == 2) {
        val num = parts[0].toDoubleOrNull()
        val unit = parts[1]
        if (num != null && unit != "B") {
            val formatted = if (num >= 100.0) {
                String.format(Locale.US, "%.0f", num)
            } else {
                String.format(Locale.US, "%.1f", num)
            }
            return "$formatted $unit"
        }
    }
    return compact
}

private data class SecondaryToolTile(
    val id: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainDashboardScreen(
    state: DashboardState,
    availableUpdate: AppUpdateManager.ReleaseInfo?,
    hasUpdateBadge: Boolean,
    onClickUpdateBanner: (AppUpdateManager.ReleaseInfo) -> Unit,
    onDismissUpdateBanner: () -> Unit,
    onToggleClash: () -> Unit,
    onSwitchMode: (TunnelState.Mode) -> Unit,
    onOpenProxies: () -> Unit,
    onOpenProfiles: () -> Unit,
    onOpenRules: () -> Unit,
    onOpenWorkshop: () -> Unit,
    onOpenConnections: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenAiDiagnostics: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenExtendedOverride: () -> Unit,
    onOpenBackupSync: () -> Unit,
    onOpenOnDemand: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenRemoteControl: () -> Unit,
    onOpenTvWirelessAdb: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    val configuration = LocalConfiguration.current
    val isWide = configuration.screenWidthDp >= 640
    val columns = if (isWide) 3 else 2
    val ext = LocalCmfaColors.current

    val profilesTitle = stringResource(DesignR.string.opt_tile_profiles)
    val profilesSubtitle = state.profileName ?: stringResource(DesignR.string.opt_tile_profiles_empty)
    val rulesTitle = stringResource(DesignR.string.opt_rules_title)
    val rulesSubtitle = if (state.running && state.rulesTotalCount > 0) {
        stringResource(
            DesignR.string.opt_rules_summary_live,
            state.rulesTotalCount,
            state.rulesTotalHits
        )
    } else {
        stringResource(DesignR.string.opt_rules_summary)
    }
    val workshopTitle = stringResource(DesignR.string.opt_workshop_title)
    val workshopSubtitle = if (state.customNodesCount > 0 || state.customChainsCount > 0) {
        stringResource(
            DesignR.string.opt_workshop_summary_counts,
            state.customNodesCount,
            state.customChainsCount
        )
    } else {
        stringResource(DesignR.string.opt_workshop_summary)
    }
    val providersTitle = stringResource(DesignR.string.opt_tile_providers)
    val providersSubtitle = stringResource(DesignR.string.opt_tile_providers_sub)
    val overrideTitle = stringResource(DesignR.string.opt_extended_override)
    val overrideSubtitle = stringResource(DesignR.string.opt_extended_override_summary)
    val diagnosticsTitle = stringResource(DesignR.string.opt_diagnostics)
    val diagnosticsSubtitle = stringResource(DesignR.string.opt_diagnostics_summary)
    val aiDiagTitle = stringResource(DesignR.string.opt_ai_diag_title)
    val aiDiagSubtitle = stringResource(DesignR.string.opt_ai_diag_summary)
    val logsTitle = stringResource(DesignR.string.opt_tile_logs)
    val logsSubtitle = stringResource(DesignR.string.opt_tile_logs_sub)
    val onDemandTitle = stringResource(DesignR.string.opt_on_demand)
    val onDemandSubtitle = if (state.onDemandTrustedCount > 0) {
        stringResource(DesignR.string.opt_on_demand_badge, state.onDemandTrustedCount)
    } else {
        stringResource(DesignR.string.opt_on_demand_summary)
    }
    val backupTitle = stringResource(DesignR.string.opt_backup_sync)
    val backupSubtitle = stringResource(DesignR.string.opt_backup_sync_summary)
    val remoteTitle = stringResource(DesignR.string.opt_tile_remote)
    val remoteSubtitle = stringResource(DesignR.string.opt_tile_remote_sub)
    val tvAdbTitle = stringResource(DesignR.string.opt_tile_tv_adb_grant)
    val tvAdbSubtitle = stringResource(DesignR.string.opt_tile_tv_adb_grant_sub)
    val settingsTitle = stringResource(DesignR.string.opt_tile_settings)
    val settingsSubtitle = stringResource(DesignR.string.opt_tile_settings_sub)

    val context = LocalContext.current
    val isTvHardware = remember(context) { TvDeviceInfo.isTelevisionHardware(context) }

    val secondaryTiles = remember(
        profilesSubtitle,
        rulesSubtitle,
        workshopSubtitle,
        state.hasProviders,
        onDemandSubtitle,
        isTvHardware,
    ) {
        buildList {
            add(
                SecondaryToolTile(
                    id = "profiles",
                    title = profilesTitle,
                    subtitle = profilesSubtitle,
                    icon = Icons.Rounded.Description,
                    onClick = onOpenProfiles
                )
            )
            add(
                SecondaryToolTile(
                    id = "rules",
                    title = rulesTitle,
                    subtitle = rulesSubtitle,
                    icon = Icons.AutoMirrored.Rounded.AltRoute,
                    onClick = onOpenRules
                )
            )
            add(
                SecondaryToolTile(
                    id = "workshop",
                    title = workshopTitle,
                    subtitle = workshopSubtitle,
                    icon = Icons.Rounded.Hub,
                    onClick = onOpenWorkshop
                )
            )
            if (state.hasProviders) {
                add(
                    SecondaryToolTile(
                        id = "providers",
                        title = providersTitle,
                        subtitle = providersSubtitle,
                        icon = Icons.Rounded.Inventory2,
                        onClick = onOpenProviders
                    )
                )
            }
            add(
                SecondaryToolTile(
                    id = "override",
                    title = overrideTitle,
                    subtitle = overrideSubtitle,
                    icon = Icons.Rounded.Tune,
                    onClick = onOpenExtendedOverride
                )
            )
            add(
                SecondaryToolTile(
                    id = "diagnostics",
                    title = diagnosticsTitle,
                    subtitle = diagnosticsSubtitle,
                    icon = Icons.Rounded.HealthAndSafety,
                    onClick = onOpenDiagnostics
                )
            )
            add(
                SecondaryToolTile(
                    id = "ai_diagnostics",
                    title = aiDiagTitle,
                    subtitle = aiDiagSubtitle,
                    icon = Icons.Rounded.AutoAwesome,
                    onClick = onOpenAiDiagnostics
                )
            )
            add(
                SecondaryToolTile(
                    id = "logs",
                    title = logsTitle,
                    subtitle = logsSubtitle,
                    icon = Icons.AutoMirrored.Rounded.Article,
                    onClick = onOpenLogs
                )
            )
            add(
                SecondaryToolTile(
                    id = "ondemand",
                    title = onDemandTitle,
                    subtitle = onDemandSubtitle,
                    icon = Icons.Rounded.Wifi,
                    onClick = onOpenOnDemand
                )
            )
            add(
                SecondaryToolTile(
                    id = "backup",
                    title = backupTitle,
                    subtitle = backupSubtitle,
                    icon = Icons.Rounded.CloudSync,
                    onClick = onOpenBackupSync
                )
            )
            if (isTvHardware) {
                add(
                    SecondaryToolTile(
                        id = "remote",
                        title = remoteTitle,
                        subtitle = remoteSubtitle,
                        icon = Icons.Rounded.QrCode2,
                        onClick = onOpenRemoteControl
                    )
                )
            } else {
                add(
                    SecondaryToolTile(
                        id = "tv_adb_grant",
                        title = tvAdbTitle,
                        subtitle = tvAdbSubtitle,
                        icon = Icons.Rounded.CastConnected,
                        onClick = onOpenTvWirelessAdb
                    )
                )
            }
            add(
                SecondaryToolTile(
                    id = "settings",
                    title = settingsTitle,
                    subtitle = settingsSubtitle,
                    icon = Icons.Rounded.Settings,
                    onClick = onOpenSettings
                )
            )
        }
    }

    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val heroActionFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        if (TvCompat.isTelevision(context)) {
            runCatching { heroActionFocusRequester.requestFocus() }
        }
    }

    HudBackground(active = state.running) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    modifier = Modifier.tvTopBarDownTarget(
                        target = heroActionFocusRequester,
                        onMoveDown = {
                            if (gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 0) {
                                scope.launch {
                                    gridState.scrollToItem(0)
                                    delay(32)
                                    runCatching { heroActionFocusRequester.requestFocus() }
                                }
                                true
                            } else {
                                runCatching { heroActionFocusRequester.requestFocus(); true }.getOrDefault(false)
                            }
                        }
                    ),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent
                    ),
                    title = {
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = stringResource(R.string.launch_name),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.3.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            state.profileName?.let {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .bouncyClickable(pressedScale = 0.96f, onClick = onOpenProfiles)
                                        .padding(end = 4.dp)
                                ) {
                                    Text(
                                        text = it,
                                        style = HudMonoTextStyle.copy(
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            letterSpacing = 0.4.sp
                                        ),
                                        color = if (state.running) ext.accentCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.ChevronRight,
                                        contentDescription = null,
                                        tint = if (state.running) ext.accentCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                            }
                        }
                    },
                    actions = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .padding(end = 2.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(ext.accentCyan.copy(alpha = if (ext.isDark) 0.14f else 0.10f))
                                .border(0.8.dp, ext.accentCyan.copy(alpha = 0.42f), RoundedCornerShape(10.dp))
                                .tvFocusHighlight(10)
                                .bouncyClickable(pressedScale = 0.94f, onClick = onOpenAiDiagnostics)
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = ext.accentCyan,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = stringResource(DesignR.string.opt_ai_diag_short),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (ext.isDark) ext.accentCyan else MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        if (isTvHardware) {
                            IconButton(
                                onClick = onOpenRemoteControl,
                                modifier = Modifier.tvFocusHighlight(24)
                            ) {
                                Icon(
                                    Icons.Rounded.QrCodeScanner,
                                    contentDescription = stringResource(DesignR.string.opt_tile_remote),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        IconButton(
                            onClick = onOpenAbout,
                            modifier = Modifier.tvFocusHighlight(24)
                        ) {
                            Box {
                                Icon(
                                    Icons.Rounded.Info,
                                    contentDescription = stringResource(DesignR.string.about),
                                    tint = if (hasUpdateBadge) ext.accentCyan else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (hasUpdateBadge) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .align(Alignment.TopEnd)
                                            .clip(CircleShape)
                                            .background(ext.accentCyan)
                                    )
                                }
                            }
                        }
                    }
                )
            }
        ) { padding ->
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(columns),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 4.dp,
                    bottom = 24.dp
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                // 1. Core Energy Engine HUD Card
                item(span = { GridItemSpan(columns) }) {
                    HeroEnergyHudCard(
                        state = state,
                        actionFocusRequester = heroActionFocusRequester,
                        onToggleClash = onToggleClash,
                        onSwitchMode = onSwitchMode
                    )
                }

                // 1.5 Silent In-App Update Available HUD Banner
                if (availableUpdate != null) {
                    item(span = { GridItemSpan(columns) }) {
                        HudGlassSurface(
                            cornerRadius = 14.dp,
                            highlighted = true,
                            elevated = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .tvFocusHighlight(14)
                                .clip(RoundedCornerShape(14.dp))
                                .bouncyClickable(pressedScale = 0.98f) {
                                    onClickUpdateBanner(availableUpdate)
                                }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                            ) {
                                HudIconBadge(
                                    icon = Icons.Rounded.SystemUpdateAlt,
                                    tint = ext.accentCyan
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = stringResource(DesignR.string.opt_update_banner_title, availableUpdate.tagName),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val sizeLabel = availableUpdate.matchedAsset?.let { asset ->
                                        val mb = String.format(Locale.US, "%.1f MB", asset.sizeBytes / (1024.0 * 1024.0))
                                        "${AppUpdateManager.primaryAbi()} · $mb"
                                    } ?: availableUpdate.tagName
                                    Text(
                                        text = sizeLabel,
                                        style = HudMonoTextStyle.copy(fontSize = 10.5.sp),
                                        color = ext.accentCyan,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                HudTechBadge(
                                    text = stringResource(DesignR.string.opt_update_banner_btn),
                                    accent = ext.accentCyan
                                )
                                IconButton(
                                    onClick = onDismissUpdateBanner,
                                    modifier = Modifier.size(26.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // 2. Primary Cockpit Telemetry Row: Proxies & Live Connections (prominent live metrics)
                item(span = { GridItemSpan(columns) }) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        FeaturedProxyHudCard(
                            state = state,
                            onClick = onOpenProxies,
                            modifier = Modifier.weight(1f)
                        )
                        FeaturedConnectionsHudCard(
                            state = state,
                            onClick = onOpenConnections,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // 3. Compact Secondary Cockpit Tools (Unified Monochrome Cold-Light Icons)
                items(secondaryTiles, key = { it.id }) { tile ->
                    HudGlassSurface(
                        cornerRadius = 12.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .tvFocusHighlight(12)
                            .clip(RoundedCornerShape(12.dp))
                            .bouncyClickable(pressedScale = 0.96f, onClick = tile.onClick)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(ext.recessedSurface)
                                    .border(0.8.dp, ext.cardBorder, RoundedCornerShape(9.dp))
                            ) {
                                Icon(
                                    imageVector = tile.icon,
                                    contentDescription = null,
                                    tint = if (ext.isDark) ext.accentCyan.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = tile.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = tile.subtitle,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 10.5.sp,
                                        letterSpacing = 0.sp
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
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

@Composable
private fun FeaturedProxyHudCard(
    state: DashboardState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = LocalCmfaColors.current
    val validDelay = state.running && state.activeNodeDelay in 1 until MAX_VALID_DELAY
    val delayColor = when {
        !validDelay -> if (state.running) ext.accentCyan else MaterialTheme.colorScheme.outline
        state.activeNodeDelay < 500 -> ext.success
        state.activeNodeDelay <= 800 -> ext.warning
        else -> ext.danger
    }
    val healthFraction = when {
        !state.running -> 0f
        !validDelay -> 0.55f
        state.activeNodeDelay < 300 -> 1f
        state.activeNodeDelay < 500 -> 0.82f
        state.activeNodeDelay <= 800 -> 0.55f
        else -> 0.30f
    }

    HudGlassSurface(
        cornerRadius = 14.dp,
        elevated = true,
        highlighted = state.running,
        modifier = modifier
            .tvFocusHighlight(14)
            .clip(RoundedCornerShape(14.dp))
            .bouncyClickable(pressedScale = 0.96f, onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(ext.accentCyan.copy(alpha = if (ext.isDark) 0.14f else 0.10f))
                        .border(0.8.dp, ext.accentCyan.copy(alpha = 0.35f), RoundedCornerShape(9.dp))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Public,
                        contentDescription = null,
                        tint = ext.accentCyan,
                        modifier = Modifier.size(18.dp)
                    )
                }

                // Live latency indicator pill
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(delayColor)
                    )
                    Text(
                        text = when {
                            validDelay -> "${state.activeNodeDelay} ms"
                            state.running -> stringResource(DesignR.string.opt_status_running)
                            else -> "—"
                        },
                        style = HudMonoTextStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                        color = delayColor,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(DesignR.string.opt_tile_proxy),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = state.activeNodeSummary.ifBlank {
                        if (state.running) stringResource(DesignR.string.opt_tile_proxy_sub_active)
                        else stringResource(DesignR.string.opt_tile_proxy_sub_idle)
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                // Symmetrical 3dp link-health bar mirroring the Connections card
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(ext.recessedSurface)
                ) {
                    if (healthFraction > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(healthFraction)
                                .background(delayColor)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FeaturedConnectionsHudCard(
    state: DashboardState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = LocalCmfaColors.current
    val totalBytes = (state.totalUpBytes + state.totalDownBytes).coerceAtLeast(1L)
    val upRatio = (state.totalUpBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)

    HudGlassSurface(
        cornerRadius = 14.dp,
        elevated = true,
        highlighted = state.running && state.activeConnectionsCount > 0,
        modifier = modifier
            .tvFocusHighlight(14)
            .clip(RoundedCornerShape(14.dp))
            .bouncyClickable(pressedScale = 0.96f, onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(ext.accentViolet.copy(alpha = if (ext.isDark) 0.16f else 0.10f))
                        .border(0.8.dp, ext.accentViolet.copy(alpha = 0.35f), RoundedCornerShape(9.dp))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SwapVert,
                        contentDescription = null,
                        tint = ext.accentViolet,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    if (state.running) {
                        LivePulseDot(
                            color = ext.accentCyan,
                            dotSize = 5.dp,
                            active = state.activeConnectionsCount > 0,
                        )
                    }
                    Text(
                        text = "${state.activeConnectionsCount}",
                        style = HudMonoTextStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold),
                        color = if (state.running) ext.accentCyan else MaterialTheme.colorScheme.outline,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(DesignR.string.opt_connections),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(DesignR.string.opt_connections_summary),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                // Mini dual-color upload/download proportion telemetry bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(ext.recessedSurface)
                ) {
                    if (state.running && (state.totalUpBytes + state.totalDownBytes) > 0L) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .weight(upRatio.coerceAtLeast(0.05f))
                                .background(ext.accentCyan)
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .weight((1f - upRatio).coerceAtLeast(0.05f))
                                .background(ext.accentViolet)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroEnergyHudCard(
    state: DashboardState,
    actionFocusRequester: FocusRequester,
    onToggleClash: () -> Unit,
    onSwitchMode: (TunnelState.Mode) -> Unit,
) {
    val ext = LocalCmfaColors.current
    val powerGlowProgress by animateFloatAsState(
        targetValue = if (state.running) 1f else 0f,
        animationSpec = tween(durationMillis = 550, easing = FastOutSlowInEasing),
        label = "powerExpansionGlow"
    )

    HudGlassSurface(
        cornerRadius = 16.dp,
        highlighted = state.running,
        elevated = true,
        showReticles = true,
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
    ) {
        // Animated activation glow radiating from the power button
        if (powerGlowProgress > 0.01f) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val origin = Offset(size.width * 0.85f, size.height * 0.22f)
                val maxR = size.maxDimension * 1.15f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            ext.accentCyan.copy(alpha = (if (ext.isDark) 0.16f else 0.10f) * powerGlowProgress),
                            ext.accentViolet.copy(alpha = (if (ext.isDark) 0.08f else 0.04f) * powerGlowProgress),
                            Color.Transparent
                        ),
                        center = origin,
                        radius = (maxR * powerGlowProgress).coerceAtLeast(1f)
                    ),
                    radius = maxR * powerGlowProgress,
                    center = origin
                )
            }
        }

        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Top Status Row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudEnergyOrb(
                    running = state.running,
                    icon = if (state.running) Icons.Rounded.Shield else Icons.Rounded.PowerSettingsNew
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = if (state.running) {
                                stringResource(DesignR.string.opt_status_running)
                            } else {
                                stringResource(DesignR.string.opt_status_stopped)
                            },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            softWrap = false
                        )
                        if (state.running) {
                            LivePulseDot(color = ext.success, dotSize = 7.dp)
                        }
                    }
                    Text(
                        text = state.pureProxyEndpoint?.let {
                            stringResource(DesignR.string.opt_pure_proxy_fmt, it)
                        } ?: state.activeNodeSummary.ifBlank {
                            state.profileName ?: stringResource(DesignR.string.opt_tap_start)
                        },
                        style = HudMonoTextStyle.copy(fontSize = 11.5.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Translucent glow power capsule button (no harsh white-block contrast)
                val powerTint by animateColorAsState(
                    targetValue = if (state.running) ext.danger else ext.accentCyan,
                    label = "powerCapsuleTint"
                )
                val powerBg by animateColorAsState(
                    targetValue = if (state.running) {
                        ext.danger.copy(alpha = if (ext.isDark) 0.14f else 0.10f)
                    } else {
                        ext.accentCyan.copy(alpha = if (ext.isDark) 0.16f else 0.12f)
                    },
                    label = "powerCapsuleBg"
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .focusRequester(actionFocusRequester)
                        .clip(RoundedCornerShape(12.dp))
                        .background(powerBg)
                        .border(1.dp, powerTint.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                        .tvFocusHighlight(12)
                        .bouncyClickable(pressedScale = 0.93f, onClick = onToggleClash)
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Icon(
                        imageVector = if (state.running) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = powerTint,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(if (state.running) DesignR.string.opt_btn_stop else DesignR.string.opt_btn_start),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = powerTint,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            // Live Sparkline Telemetry Cells
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SparklineMetricCell(
                    label = "↑ ${stringResource(DesignR.string.opt_metric_upload)}",
                    value = state.uploadSpeed,
                    samples = state.uploadHistory,
                    accentColor = ext.accentCyan,
                    modifier = Modifier.weight(1f)
                )
                SparklineMetricCell(
                    label = "↓ ${stringResource(DesignR.string.opt_metric_download)}",
                    value = state.downloadSpeed,
                    samples = state.downloadHistory,
                    accentColor = ext.accentViolet,
                    modifier = Modifier.weight(1f)
                )
                SparklineMetricCell(
                    label = stringResource(DesignR.string.opt_metric_total),
                    value = state.totalTraffic,
                    samples = emptyList(),
                    accentColor = ext.success,
                    modifier = Modifier.weight(1f)
                )
            }

            // Segmented Mode Controller with Glowing Bottom Accent Indicator
            val modes = listOf(
                TunnelState.Mode.Rule to stringResource(DesignR.string.opt_mode_rule),
                TunnelState.Mode.Global to stringResource(DesignR.string.opt_mode_global),
                TunnelState.Mode.Direct to stringResource(DesignR.string.opt_mode_direct),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ext.recessedSurface)
                    .border(0.8.dp, ext.cardBorder, RoundedCornerShape(12.dp))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                modes.forEach { (mode, label) ->
                    val selected = state.mode == mode
                    val segBg by animateColorAsState(
                        targetValue = if (selected) {
                            ext.cardSurfaceElevated
                        } else Color.Transparent,
                        label = "modeSegBg"
                    )
                    val segFg by animateColorAsState(
                        targetValue = if (selected) {
                            if (ext.isDark) ext.accentCyan else MaterialTheme.colorScheme.primary
                        } else MaterialTheme.colorScheme.onSurfaceVariant,
                        label = "modeSegFg"
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(segBg)
                            .then(
                                if (selected) Modifier.border(
                                    0.8.dp,
                                    ext.accentCyan.copy(alpha = 0.35f),
                                    RoundedCornerShape(9.dp)
                                ) else Modifier
                            )
                            .tvFocusHighlight(9)
                            .bouncyClickable(pressedScale = 0.95f) { onSwitchMode(mode) }
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp, bottom = 6.dp)
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = segFg,
                                maxLines = 1,
                                softWrap = false
                            )
                            Spacer(Modifier.height(4.dp))
                            Box(
                                modifier = Modifier
                                    .width(if (selected) 24.dp else 0.dp)
                                    .height(2.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.horizontalGradient(listOf(ext.accentCyan, ext.accentViolet))
                                    )
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SparklineMetricCell(
    label: String,
    value: String,
    samples: List<Float>,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val ext = LocalCmfaColors.current
    Box(
        modifier = modifier
            .height(62.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(ext.recessedSurface)
            .border(0.8.dp, ext.cardBorder, RoundedCornerShape(12.dp))
    ) {
        if (samples.isNotEmpty()) {
            HudSparkline(
                samples = samples,
                lineColor = accentColor,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .align(Alignment.BottomCenter)
            )
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 9.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                ).merge(HudMonoTextStyle),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
