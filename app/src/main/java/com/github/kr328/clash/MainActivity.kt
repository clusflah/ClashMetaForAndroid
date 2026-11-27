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
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.bridge.Bridge
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.core.util.trafficDownload
import com.github.kr328.clash.core.util.trafficTotal
import com.github.kr328.clash.core.util.trafficUpload
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.design.util.TvCompat
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.CmfaTheme
import com.github.kr328.clash.ui.theme.LivePulseDot
import com.github.kr328.clash.ui.theme.LocalCmfaColors
import com.github.kr328.clash.ui.theme.bouncyClickable
import com.github.kr328.clash.ui.theme.cmfaCardBorder
import com.github.kr328.clash.ui.theme.pressScale
import com.github.kr328.clash.ui.theme.tvFocusHighlight
import com.github.kr328.clash.ui.theme.tvTopBarDownTarget
import com.github.kr328.clash.util.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DashboardState(
    val running: Boolean = false,
    val profileName: String? = null,
    val mode: TunnelState.Mode = TunnelState.Mode.Rule,
    val uploadSpeed: String = "0 B/s",
    val downloadSpeed: String = "0 B/s",
    val totalTraffic: String = "0 B",
    val activeNodeSummary: String = "",
    val hasProviders: Boolean = false,
    val pureProxyEndpoint: String? = null,
    val onDemandTrustedCount: Int = 0,
)

class MainActivity : BaseComposeActivity() {

    private var state by mutableStateOf(DashboardState())
    private var showAboutDialog by mutableStateOf(false)
    private var aboutVersion by mutableStateOf("")
    private var showPureProxyDialogPort by mutableStateOf<Int?>(null)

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
                    onToggleClash = ::toggleClash,
                    onSwitchMode = ::switchMode,
                    onOpenProxies = { startActivity(ProxyActivity::class.intent) },
                    onOpenProfiles = { startActivity(ProfilesActivity::class.intent) },
                    onOpenConnections = { startActivity(ConnectionsActivity::class.intent) },
                    onOpenDiagnostics = { startActivity(NetworkDiagnosticsActivity::class.intent) },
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
                    onOpenAbout = {
                        launch {
                            aboutVersion = queryAppVersionName()
                            showAboutDialog = true
                        }
                    }
                )

                if (showAboutDialog) {
                    AlertDialog(
                        onDismissRequest = { showAboutDialog = false },
                        icon = { Icon(Icons.Rounded.Info, contentDescription = null) },
                        title = { Text(getString(R.string.launch_name)) },
                        text = { Text(aboutVersion) },
                        confirmButton = {
                            TextButton(onClick = {
                                showAboutDialog = false
                                AppUpdateManager.checkAndPromptUpdate(this@MainActivity, this@MainActivity)
                            }) {
                                Text(getString(DesignR.string.tv_check_update))
                            }
                        },
                        dismissButton = {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = {
                                    showAboutDialog = false
                                    LinkOpener.openUrl(
                                        this@MainActivity,
                                        AppUpdateManager.GITHUB_REPO_URL,
                                        getString(DesignR.string.tv_github_repo)
                                    )
                                }) {
                                    Text("GitHub")
                                }
                                TextButton(onClick = { showAboutDialog = false }) {
                                    Text(getString(DesignR.string.close))
                                }
                            }
                        }
                    )
                }

                showPureProxyDialogPort?.let { port ->
                    AlertDialog(
                        onDismissRequest = { showPureProxyDialogPort = null },
                        title = { Text(getString(DesignR.string.tv_vpn_unsupported_title)) },
                        text = { Text(getString(DesignR.string.tv_vpn_unsupported_message, port)) },
                        confirmButton = {
                            Button(onClick = {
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
                            }) {
                                Text(getString(DesignR.string.tv_switch_pure_proxy, port))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showPureProxyDialogPort = null }) {
                                Text(getString(DesignR.string.cancel))
                            }
                        }
                    )
                }
            }
        }

        // Live speed & total traffic ticker while running
        launch {
            while (isActive) {
                if (clashRunning) {
                    runCatching {
                        val (nowTraffic, totalTraffic) = withClash {
                            queryTrafficNow() to queryTrafficTotal()
                        }
                        state = state.copy(
                            running = true,
                            uploadSpeed = "${compactTrafficText(nowTraffic.trafficUpload())}/s",
                            downloadSpeed = "${compactTrafficText(nowTraffic.trafficDownload())}/s",
                            totalTraffic = compactTrafficText(totalTraffic.trafficTotal()),
                        )
                    }
                } else if (state.running) {
                    state = state.copy(
                        running = false,
                        uploadSpeed = "0 B/s",
                        downloadSpeed = "0 B/s",
                    )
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
        refreshDashboard()
        if (!cause.isNullOrBlank()) {
            Toast.makeText(this, cause, Toast.LENGTH_LONG).show()
        }
    }
    override fun onProfileLoaded() = refreshDashboard()
    override fun onProfileChanged() = refreshDashboard()
    override fun onServiceRecreated() = refreshDashboard()

    private fun refreshDashboard() {
        launch {
            val running = clashRunning
            val pureProxy = if (running && !uiStore.enableVpn) {
                val port = queryPureProxyPort()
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

            val tunnelMode = runCatching { withClash { queryTunnelState().mode } }
                .getOrDefault(TunnelState.Mode.Rule)
            val providers = runCatching { withClash { queryProviders() } }
                .getOrDefault(emptyList())
            val profileName = runCatching { withProfile { queryActive()?.name } }
                .getOrNull()
            val activeNode = if (running) {
                runCatching {
                    withClash {
                        val names = queryProxyGroupNames(true)
                        val first = names.firstOrNull()
                        if (first != null) {
                            val group = queryProxyGroup(first, ProxySort.Default)
                            "$first · ${group.now}"
                        } else ""
                    }
                }.getOrDefault("")
            } else ""

            state = state.copy(
                running = running,
                profileName = profileName,
                mode = tunnelMode,
                hasProviders = providers.isNotEmpty(),
                pureProxyEndpoint = pureProxy,
                activeNodeSummary = activeNode,
                onDemandTrustedCount = onDemandCount,
            )
            runCatching { ClashAppWidgetProvider.requestUpdate(this@MainActivity) }
        }
    }

    private fun toggleClash() {
        if (clashRunning) {
            stopClashService()
            refreshDashboard()
        } else {
            launch {
                val active = withProfile { queryActive() }
                if (active == null || !active.imported) {
                    Toast.makeText(this@MainActivity, DesignR.string.no_profile_selected, Toast.LENGTH_LONG).show()
                    startActivity(ProfilesActivity::class.intent)
                    return@launch
                }
                when (val startResult = startClashServiceChecked()) {
                    StartClashResult.Started -> refreshDashboard()
                    is StartClashResult.NeedsVpnConsent -> {
                        runCatching { vpnConsentLauncher.launch(startResult.intent) }
                            .onFailure { promptPureProxyFallback() }
                    }
                    is StartClashResult.VpnUnsupported -> promptPureProxyFallback()
                }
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
                state = state.copy(mode = mode)
                ClashAppWidgetProvider.requestUpdate(this@MainActivity)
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
                String.format(java.util.Locale.US, "%.0f", num)
            } else {
                String.format(java.util.Locale.US, "%.1f", num)
            }
            return "$formatted $unit"
        }
    }
    return compact
}

private data class QuickTile(
    val id: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val lightBg: Color,
    val lightFg: Color,
    val darkBg: Color,
    val darkFg: Color,
    val onClick: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainDashboardScreen(
    state: DashboardState,
    onToggleClash: () -> Unit,
    onSwitchMode: (TunnelState.Mode) -> Unit,
    onOpenProxies: () -> Unit,
    onOpenProfiles: () -> Unit,
    onOpenConnections: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenExtendedOverride: () -> Unit,
    onOpenBackupSync: () -> Unit,
    onOpenOnDemand: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenRemoteControl: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    val configuration = LocalConfiguration.current
    val isWide = configuration.screenWidthDp >= 640
    val columns = if (isWide) 3 else 2
    val isDark = LocalCmfaColors.current.isDark

    val tileProxyTitle = stringResource(DesignR.string.opt_tile_proxy)
    val tileProxySub = state.activeNodeSummary.ifBlank {
        if (state.running) stringResource(DesignR.string.opt_tile_proxy_sub_active)
        else stringResource(DesignR.string.opt_tile_proxy_sub_idle)
    }
    val tileProfilesTitle = stringResource(DesignR.string.opt_tile_profiles)
    val tileProfilesSub = state.profileName ?: stringResource(DesignR.string.opt_tile_profiles_empty)
    val tileConnTitle = stringResource(DesignR.string.opt_connections)
    val tileConnSub = stringResource(DesignR.string.opt_connections_summary)
    val tileDiagTitle = stringResource(DesignR.string.opt_diagnostics)
    val tileDiagSub = stringResource(DesignR.string.opt_diagnostics_summary)
    val tileOverrideTitle = stringResource(DesignR.string.opt_extended_override)
    val tileOverrideSub = stringResource(DesignR.string.opt_extended_override_summary)
    val tileBackupTitle = stringResource(DesignR.string.opt_backup_sync)
    val tileBackupSub = stringResource(DesignR.string.opt_backup_sync_summary)
    val tileOnDemandTitle = stringResource(DesignR.string.opt_on_demand)
    val tileOnDemandSub = if (state.onDemandTrustedCount > 0) {
        stringResource(DesignR.string.opt_on_demand_badge, state.onDemandTrustedCount)
    } else {
        stringResource(DesignR.string.opt_on_demand_summary)
    }
    val tileProvidersTitle = stringResource(DesignR.string.opt_tile_providers)
    val tileProvidersSub = stringResource(DesignR.string.opt_tile_providers_sub)
    val tileLogsTitle = stringResource(DesignR.string.opt_tile_logs)
    val tileLogsSub = stringResource(DesignR.string.opt_tile_logs_sub)
    val tileRemoteTitle = stringResource(DesignR.string.opt_tile_remote)
    val tileRemoteSub = stringResource(DesignR.string.opt_tile_remote_sub)
    val tileSettingsTitle = stringResource(DesignR.string.opt_tile_settings)
    val tileSettingsSub = stringResource(DesignR.string.opt_tile_settings_sub)

    val tiles = buildList {
        add(
            QuickTile(
                id = "proxies",
                title = tileProxyTitle,
                subtitle = tileProxySub,
                icon = Icons.Rounded.Public,
                lightBg = Color(0xFFDBEAFE), lightFg = Color(0xFF1D4ED8),
                darkBg = Color(0xFF172554), darkFg = Color(0xFF93C5FD),
                onClick = onOpenProxies
            )
        )
        add(
            QuickTile(
                id = "profiles",
                title = tileProfilesTitle,
                subtitle = tileProfilesSub,
                icon = Icons.Rounded.Description,
                lightBg = Color(0xFFE0E7FF), lightFg = Color(0xFF4338CA),
                darkBg = Color(0xFF1E1B4B), darkFg = Color(0xFFA5B4FC),
                onClick = onOpenProfiles
            )
        )
        add(
            QuickTile(
                id = "connections",
                title = tileConnTitle,
                subtitle = tileConnSub,
                icon = Icons.Rounded.SwapVert,
                lightBg = Color(0xFFCCFBF1), lightFg = Color(0xFF0F766E),
                darkBg = Color(0xFF134E4A), darkFg = Color(0xFF5EEAD4),
                onClick = onOpenConnections
            )
        )
        add(
            QuickTile(
                id = "diagnostics",
                title = tileDiagTitle,
                subtitle = tileDiagSub,
                icon = Icons.Rounded.HealthAndSafety,
                lightBg = Color(0xFFDCFCE7), lightFg = Color(0xFF15803D),
                darkBg = Color(0xFF14532D), darkFg = Color(0xFF86EFAC),
                onClick = onOpenDiagnostics
            )
        )
        add(
            QuickTile(
                id = "override",
                title = tileOverrideTitle,
                subtitle = tileOverrideSub,
                icon = Icons.Rounded.Tune,
                lightBg = Color(0xFFF3E8FF), lightFg = Color(0xFF7E22CE),
                darkBg = Color(0xFF3B0764), darkFg = Color(0xFFD8B4FE),
                onClick = onOpenExtendedOverride
            )
        )
        add(
            QuickTile(
                id = "backup",
                title = tileBackupTitle,
                subtitle = tileBackupSub,
                icon = Icons.Rounded.CloudSync,
                lightBg = Color(0xFFE0F2FE), lightFg = Color(0xFF0369A1),
                darkBg = Color(0xFF0C4A6E), darkFg = Color(0xFF7DD3FC),
                onClick = onOpenBackupSync
            )
        )
        add(
            QuickTile(
                id = "ondemand",
                title = tileOnDemandTitle,
                subtitle = tileOnDemandSub,
                icon = Icons.Rounded.Wifi,
                lightBg = Color(0xFFFEF3C7), lightFg = Color(0xFFB45309),
                darkBg = Color(0xFF451A03), darkFg = Color(0xFFFCD34D),
                onClick = onOpenOnDemand
            )
        )
        if (state.hasProviders) {
            add(
                QuickTile(
                    id = "providers",
                    title = tileProvidersTitle,
                    subtitle = tileProvidersSub,
                    icon = Icons.Rounded.Inventory2,
                    lightBg = Color(0xFFCFFAFE), lightFg = Color(0xFF0E7490),
                    darkBg = Color(0xFF164E63), darkFg = Color(0xFF67E8F9),
                    onClick = onOpenProviders
                )
            )
        }
        add(
            QuickTile(
                id = "logs",
                title = tileLogsTitle,
                subtitle = tileLogsSub,
                icon = Icons.AutoMirrored.Rounded.Article,
                lightBg = Color(0xFFFFEDD5), lightFg = Color(0xFFC2410C),
                darkBg = Color(0xFF431407), darkFg = Color(0xFFFDBA74),
                onClick = onOpenLogs
            )
        )
        add(
            QuickTile(
                id = "remote",
                title = tileRemoteTitle,
                subtitle = tileRemoteSub,
                icon = Icons.Rounded.QrCode2,
                lightBg = Color(0xFFFCE7F3), lightFg = Color(0xFFBE185D),
                darkBg = Color(0xFF500724), darkFg = Color(0xFFF9A8D4),
                onClick = onOpenRemoteControl
            )
        )
        add(
            QuickTile(
                id = "settings",
                title = tileSettingsTitle,
                subtitle = tileSettingsSub,
                icon = Icons.Rounded.Settings,
                lightBg = Color(0xFFF1F5F9), lightFg = Color(0xFF334155),
                darkBg = Color(0xFF1E293B), darkFg = Color(0xFFCBD5E1),
                onClick = onOpenSettings
            )
        )
    }

    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val heroActionFocusRequester = remember { FocusRequester() }
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        if (TvCompat.isTelevision(context)) {
            runCatching { heroActionFocusRequester.requestFocus() }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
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
                    containerColor = MaterialTheme.colorScheme.background
                ),
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.launch_name),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        state.profileName?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    IconButton(
                        onClick = onOpenRemoteControl,
                        modifier = Modifier.tvFocusHighlight(24)
                    ) {
                        Icon(
                            Icons.Rounded.QrCodeScanner,
                            contentDescription = stringResource(DesignR.string.opt_tile_remote)
                        )
                    }
                    IconButton(
                        onClick = onOpenAbout,
                        modifier = Modifier.tvFocusHighlight(24)
                    ) {
                        Icon(
                            Icons.Rounded.Info,
                            contentDescription = stringResource(DesignR.string.about)
                        )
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
                top = 6.dp,
                bottom = 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            item(span = { GridItemSpan(columns) }) {
                HeroStatusCard(
                    state = state,
                    actionFocusRequester = heroActionFocusRequester,
                    onToggleClash = onToggleClash,
                    onSwitchMode = onSwitchMode
                )
            }

            items(tiles, key = { it.id }) { tile ->
                val iconBg = if (isDark) tile.darkBg else tile.lightBg
                val iconFg = if (isDark) tile.darkFg else tile.lightFg

                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = LocalCmfaColors.current.cardSurface
                    ),
                    border = cmfaCardBorder(),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvFocusHighlight(20)
                        .clip(RoundedCornerShape(20.dp))
                        .bouncyClickable(pressedScale = 0.96f, onClick = tile.onClick)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(iconBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = tile.icon,
                                contentDescription = null,
                                tint = iconFg,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Text(
                            text = tile.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = tile.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            minLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroStatusCard(
    state: DashboardState,
    actionFocusRequester: FocusRequester,
    onToggleClash: () -> Unit,
    onSwitchMode: (TunnelState.Mode) -> Unit,
) {
    val extColors = LocalCmfaColors.current
    val containerColor by animateColorAsState(
        targetValue = if (state.running) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (extColors.isDark) 0.55f else 0.72f)
        } else {
            extColors.cardSurface
        },
        label = "heroColor"
    )
    val borderColor by animateColorAsState(
        targetValue = if (state.running) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
        } else {
            extColors.cardBorder
        },
        label = "heroBorder"
    )
    val primaryTextColor = if (state.running) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val secondaryTextColor = if (state.running) {
        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(1.dp, borderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                val badgeBg by animateColorAsState(
                    targetValue = if (state.running) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.surfaceVariant,
                    label = "badgeBg"
                )
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(badgeBg),
                    contentAlignment = Alignment.Center
                ) {
                    AnimatedContent(
                        targetState = state.running,
                        transitionSpec = {
                            (fadeIn() + scaleIn(initialScale = 0.78f))
                                .togetherWith(fadeOut() + scaleOut(targetScale = 0.78f))
                        },
                        label = "heroStatusIcon"
                    ) { isRunning ->
                        Icon(
                            imageVector = if (isRunning) Icons.Rounded.Shield else Icons.Rounded.PowerSettingsNew,
                            contentDescription = null,
                            tint = if (isRunning) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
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
                            color = primaryTextColor,
                            maxLines = 1,
                            softWrap = false
                        )
                        if (state.running) {
                            LivePulseDot(color = extColors.success, dotSize = 8.dp)
                        }
                    }
                    Text(
                        text = state.pureProxyEndpoint?.let {
                            stringResource(DesignR.string.opt_pure_proxy_fmt, it)
                        } ?: state.activeNodeSummary.ifBlank {
                            state.profileName ?: stringResource(DesignR.string.opt_tap_start)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = secondaryTextColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                val toggleInteraction = remember { MutableInteractionSource() }
                if (state.running) {
                    FilledTonalButton(
                        onClick = onToggleClash,
                        interactionSource = toggleInteraction,
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = extColors.cardSurface.copy(alpha = 0.92f),
                            contentColor = MaterialTheme.colorScheme.error
                        ),
                        modifier = Modifier
                            .focusRequester(actionFocusRequester)
                            .pressScale(toggleInteraction, 0.94f)
                            .tvFocusHighlight(14)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = stringResource(DesignR.string.opt_btn_stop),
                            maxLines = 1,
                            softWrap = false,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                } else {
                    Button(
                        onClick = onToggleClash,
                        interactionSource = toggleInteraction,
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        modifier = Modifier
                            .focusRequester(actionFocusRequester)
                            .pressScale(toggleInteraction, 0.94f)
                            .tvFocusHighlight(14)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = stringResource(DesignR.string.opt_btn_start),
                            maxLines = 1,
                            softWrap = false,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            // Real-time speed & total traffic metrics row (equal height, compact text)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MetricPill(
                    label = "↑ ${stringResource(DesignR.string.opt_metric_upload)}",
                    value = state.uploadSpeed,
                    modifier = Modifier.weight(1f)
                )
                MetricPill(
                    label = "↓ ${stringResource(DesignR.string.opt_metric_download)}",
                    value = state.downloadSpeed,
                    modifier = Modifier.weight(1f)
                )
                MetricPill(
                    label = stringResource(DesignR.string.opt_metric_total),
                    value = state.totalTraffic,
                    modifier = Modifier.weight(1f)
                )
            }

            // Equal-width 3-segment mode switcher (Rule / Global / Direct)
            val modes = listOf(
                TunnelState.Mode.Rule to stringResource(DesignR.string.opt_mode_rule),
                TunnelState.Mode.Global to stringResource(DesignR.string.opt_mode_global),
                TunnelState.Mode.Direct to stringResource(DesignR.string.opt_mode_direct),
            )
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = if (state.running) 0.55f else 0.85f),
                border = BorderStroke(0.6.dp, extColors.cardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    modes.forEach { (mode, label) ->
                        val selected = state.mode == mode
                        val segBg by animateColorAsState(
                            targetValue = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                            label = "modeSegBg"
                        )
                        val segFg = if (selected) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(segBg)
                                .tvFocusHighlight(10)
                                .bouncyClickable(pressedScale = 0.95f) { onSwitchMode(mode) }
                                .padding(vertical = 8.dp)
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = segFg,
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
private fun MetricPill(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f),
        border = BorderStroke(0.6.dp, LocalCmfaColors.current.cardBorder.copy(alpha = 0.7f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
