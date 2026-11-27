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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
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
import com.github.kr328.clash.ui.theme.tvFocusHighlight
import com.github.kr328.clash.util.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.*

data class DashboardState(
    val running: Boolean = false,
    val profileName: String? = null,
    val mode: TunnelState.Mode = TunnelState.Mode.Rule,
    val uploadSpeed: String = "0 B/s",
    val downloadSpeed: String = "0 B/s",
    val totalTraffic: String = "0 Bytes",
    val activeNodeSummary: String = "",
    val hasProviders: Boolean = false,
    val pureProxyEndpoint: String? = null,
    val onDemandActiveHint: String? = null,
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
                        title = { Text("Clash Meta for Android") },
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
                            uploadSpeed = "${nowTraffic.trafficUpload()}/s",
                            downloadSpeed = "${nowTraffic.trafficDownload()}/s",
                            totalTraffic = totalTraffic.trafficTotal(),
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

            val onDemandHint = withContext(Dispatchers.IO) {
                runCatching {
                    val srvStore = ServiceStore(this@MainActivity)
                    if (srvStore.onDemandEnabled && srvStore.onDemandTrustedSsids.isNotEmpty()) {
                        "On-Demand: ${srvStore.onDemandTrustedSsids.size} trusted Wi-Fi"
                    } else null
                }.getOrNull()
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
                            "$first → ${group.now}"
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
                onDemandActiveHint = onDemandHint,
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

private data class QuickTile(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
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

    val tiles = remember(state) {
        buildList {
            add(
                QuickTile(
                    title = "Proxy / 节点",
                    subtitle = state.activeNodeSummary.ifBlank {
                        if (state.running) "Tap to select nodes" else "Start core first"
                    },
                    icon = Icons.Rounded.Public,
                    onClick = onOpenProxies
                )
            )
            add(
                QuickTile(
                    title = "Profiles / 配置",
                    subtitle = state.profileName ?: "No active profile",
                    icon = Icons.Rounded.Description,
                    onClick = onOpenProfiles
                )
            )
            add(
                QuickTile(
                    title = "Connections / 连接",
                    subtitle = "Live traffic by app & rule",
                    icon = Icons.Rounded.SwapVert,
                    onClick = onOpenConnections
                )
            )
            add(
                QuickTile(
                    title = "Diagnostics / 诊断",
                    subtitle = "DNS hijack, Exit IP & TUN",
                    icon = Icons.Rounded.HealthAndSafety,
                    onClick = onOpenDiagnostics
                )
            )
            add(
                QuickTile(
                    title = "Preprocessing / 覆写",
                    subtitle = "Rules, DNS, Regex & Merge",
                    icon = Icons.Rounded.Tune,
                    onClick = onOpenExtendedOverride
                )
            )
            add(
                QuickTile(
                    title = "Backup & WebDAV",
                    subtitle = "Export, restore & sync",
                    icon = Icons.Rounded.CloudSync,
                    onClick = onOpenBackupSync
                )
            )
            add(
                QuickTile(
                    title = "On-Demand / 按需",
                    subtitle = state.onDemandActiveHint ?: "Trusted Wi-Fi automation",
                    icon = Icons.Rounded.Wifi,
                    onClick = onOpenOnDemand
                )
            )
            if (state.hasProviders) {
                add(
                    QuickTile(
                        title = "Providers / 资源",
                        subtitle = "Rule & proxy providers",
                        icon = Icons.Rounded.Inventory2,
                        onClick = onOpenProviders
                    )
                )
            }
            add(
                QuickTile(
                    title = "Logs / 日志",
                    subtitle = "Realtime filterable logcat",
                    icon = Icons.Rounded.Article,
                    onClick = onOpenLogs
                )
            )
            add(
                QuickTile(
                    title = "Phone Remote / 扫码",
                    subtitle = "LAN web console & push",
                    icon = Icons.Rounded.QrCode2,
                    onClick = onOpenRemoteControl
                )
            )
            add(
                QuickTile(
                    title = "Settings / 设置",
                    subtitle = "VPN, Memory, Font & Lang",
                    icon = Icons.Rounded.Settings,
                    onClick = onOpenSettings
                )
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Clash Meta",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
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
                    IconButton(onClick = onOpenRemoteControl) {
                        Icon(Icons.Rounded.QrCodeScanner, contentDescription = "Remote Console")
                    }
                    IconButton(onClick = onOpenAbout) {
                        Icon(Icons.Rounded.Info, contentDescription = "About")
                    }
                }
            )
        }
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            // Hero Status Card
            item(span = { GridItemSpan(columns) }) {
                HeroStatusCard(
                    state = state,
                    onToggleClash = onToggleClash,
                    onSwitchMode = onSwitchMode
                )
            }

            // Dashboard Feature Cards
            items(tiles, key = { it.title }) { tile ->
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvFocusHighlight(18)
                        .clip(RoundedCornerShape(18.dp))
                        .clickable(onClick = tile.onClick)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = tile.icon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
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
    onToggleClash: () -> Unit,
    onSwitchMode: (TunnelState.Mode) -> Unit,
) {
    val containerColor by animateColorAsState(
        targetValue = if (state.running) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        label = "heroColor"
    )
    val contentColor = if (state.running) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        modifier = Modifier
            .fillMaxWidth()
            .tvFocusHighlight(24)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(
                                if (state.running) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (state.running) Icons.Rounded.Shield else Icons.Rounded.PowerSettingsNew,
                            contentDescription = null,
                            tint = if (state.running) MaterialTheme.colorScheme.onPrimary else contentColor
                        )
                    }
                    Column {
                        Text(
                            text = if (state.running) "Running / 运行中" else "Stopped / 已停止",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = contentColor
                        )
                        Text(
                            text = state.pureProxyEndpoint?.let { "Pure Proxy: $it" }
                                ?: state.activeNodeSummary.ifBlank { state.profileName ?: "Tap Start to connect" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = contentColor.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                FilledTonalButton(
                    onClick = onToggleClash,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.tvFocusHighlight(14)
                ) {
                    Icon(
                        imageVector = if (state.running) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                        contentDescription = null
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (state.running) "Stop" else "Start")
                }
            }

            // Real-time speed & total traffic metrics row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                MetricPill(
                    label = "↑ Upload",
                    value = state.uploadSpeed,
                    modifier = Modifier.weight(1f)
                )
                MetricPill(
                    label = "↓ Download",
                    value = state.downloadSpeed,
                    modifier = Modifier.weight(1f)
                )
                MetricPill(
                    label = "Total",
                    value = state.totalTraffic,
                    modifier = Modifier.weight(1f)
                )
            }

            // Quick Mode Selector
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf(
                    TunnelState.Mode.Rule to "Rule / 规则",
                    TunnelState.Mode.Global to "Global / 全局",
                    TunnelState.Mode.Direct to "Direct / 直连",
                ).forEach { (mode, label) ->
                    FilterChip(
                        selected = state.mode == mode,
                        onClick = { onSwitchMode(mode) },
                        label = { Text(label) },
                        modifier = Modifier.tvFocusHighlight(10)
                    )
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
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
