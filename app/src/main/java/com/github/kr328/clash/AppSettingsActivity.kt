package com.github.kr328.clash

import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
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
import com.github.kr328.clash.common.util.TvDeviceInfo
import com.github.kr328.clash.common.util.componentName
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.design.model.DarkMode
import com.github.kr328.clash.design.store.UiStore.Companion.mainActivityAlias
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.DelayTestModeHudDialog
import com.github.kr328.clash.ui.DelayTestUrlHudDialog
import com.github.kr328.clash.ui.delayTestModeLabel
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.AppUpdateManager
import com.github.kr328.clash.util.ApplicationObserver
import com.github.kr328.clash.util.LinkOpener
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.launch

private data class ChoiceDialogSpec<T>(
    val title: String,
    val options: List<Pair<T, String>>,
    val selected: T,
    val onSelect: (T) -> Unit,
)

class AppSettingsActivity : BaseComposeActivity() {

    private lateinit var srvStore: ServiceStore
    private var runningState by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        srvStore = ServiceStore(this)
        runningState = clashRunning

        setContent {
            CmfaTheme {
                AppSettingsHudScreen(
                    running = runningState,
                    initialAutoRestart = readAutoRestart(),
                    initialDarkMode = uiStore.darkMode,
                    initialFontScale = uiStore.fontScalePreset,
                    initialLanguage = uiStore.appLanguage,
                    initialHideIcon = uiStore.hideAppIcon,
                    initialHideRecents = uiStore.hideFromRecents,
                    initialDynamicNotif = srvStore.dynamicNotification,
                    initialLowMemory = srvStore.tvLowMemoryMode,
                    initialGoMemLimit = srvStore.goMemoryLimitMb,
                    initialGoGc = srvStore.goGcPercent,
                    initialPreferMrs = srvStore.preferMrsBinary,
                    initialProviderHours = srvStore.backgroundProviderUpdateHours,
                    initialDelayTestMode = srvStore.delayTestMode,
                    initialDelayTestUrl = srvStore.delayTestUrl,
                    onBack = { finish() },
                    onChangeAutoRestart = ::writeAutoRestart,
                    onChangeDarkMode = { mode ->
                        uiStore.darkMode = mode
                        recreateAllActivities()
                    },
                    onChangeFontScale = { preset ->
                        uiStore.fontScalePreset = preset
                        recreateAllActivities()
                    },
                    onChangeLanguage = { lang ->
                        uiStore.appLanguage = lang
                        recreateAllActivities()
                    },
                    onChangeHideIcon = { hide ->
                        uiStore.hideAppIcon = hide
                        onHideIconChange(hide)
                    },
                    onChangeHideRecents = { hide ->
                        uiStore.hideFromRecents = hide
                        recreateAllActivities()
                    },
                    onChangeDynamicNotif = { srvStore.dynamicNotification = it },
                    onChangeLowMemory = { srvStore.tvLowMemoryMode = it },
                    onChangeGoMemLimit = { srvStore.goMemoryLimitMb = it },
                    onChangeGoGc = { srvStore.goGcPercent = it },
                    onChangePreferMrs = { srvStore.preferMrsBinary = it },
                    onChangeProviderHours = { srvStore.backgroundProviderUpdateHours = it },
                    onChangeDelayTestMode = { mode ->
                        srvStore.delayTestMode = mode
                        applyDelayTestConfigLive(mode, srvStore.delayTestUrl)
                    },
                    onChangeDelayTestUrl = { url ->
                        srvStore.delayTestUrl = url
                        applyDelayTestConfigLive(srvStore.delayTestMode, url)
                    },
                    onCheckUpdate = {
                        AppUpdateManager.checkAndPromptUpdate(this@AppSettingsActivity, this@AppSettingsActivity)
                    },
                    onOpenGithub = {
                        LinkOpener.openUrl(
                            this@AppSettingsActivity,
                            AppUpdateManager.GITHUB_REPO_URL,
                            getString(DesignR.string.tv_github_repo)
                        )
                    },
                    onOpenReleases = {
                        LinkOpener.openUrl(
                            this@AppSettingsActivity,
                            AppUpdateManager.GITHUB_RELEASES_URL,
                            getString(DesignR.string.opt_github_releases_title)
                        )
                    }
                )
            }
        }
    }

    override fun onStarted() {
        runningState = true
    }

    override fun onStopped(cause: String?) {
        runningState = false
    }

    override fun onServiceRecreated() {
        runningState = clashRunning
    }

    private fun applyDelayTestConfigLive(mode: String, url: String) {
        launch {
            runCatching {
                withClash { setDelayTestConfig(mode, url) }
            }
            Toast.makeText(
                this@AppSettingsActivity,
                DesignR.string.opt_delay_applied_toast,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun recreateAllActivities() {
        ApplicationObserver.createdActivities.forEach { act ->
            act.recreate()
        }
    }

    private fun readAutoRestart(): Boolean {
        val status = packageManager.getComponentEnabledSetting(RestartReceiver::class.componentName)
        return status == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }

    private fun writeAutoRestart(value: Boolean) {
        val status = if (value) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        packageManager.setComponentEnabledSetting(
            RestartReceiver::class.componentName,
            status,
            PackageManager.DONT_KILL_APP,
        )
        srvStore.startOnBoot = value
    }

    private fun onHideIconChange(hide: Boolean) {
        val newState = if (hide) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        packageManager.setComponentEnabledSetting(
            mainActivityAlias,
            newState,
            PackageManager.DONT_KILL_APP
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppSettingsHudScreen(
    running: Boolean,
    initialAutoRestart: Boolean,
    initialDarkMode: DarkMode,
    initialFontScale: String,
    initialLanguage: String,
    initialHideIcon: Boolean,
    initialHideRecents: Boolean,
    initialDynamicNotif: Boolean,
    initialLowMemory: Boolean,
    initialGoMemLimit: Int,
    initialGoGc: Int,
    initialPreferMrs: Boolean,
    initialProviderHours: Int,
    initialDelayTestMode: String,
    initialDelayTestUrl: String,
    onBack: () -> Unit,
    onChangeAutoRestart: (Boolean) -> Unit,
    onChangeDarkMode: (DarkMode) -> Unit,
    onChangeFontScale: (String) -> Unit,
    onChangeLanguage: (String) -> Unit,
    onChangeHideIcon: (Boolean) -> Unit,
    onChangeHideRecents: (Boolean) -> Unit,
    onChangeDynamicNotif: (Boolean) -> Unit,
    onChangeLowMemory: (Boolean) -> Unit,
    onChangeGoMemLimit: (Int) -> Unit,
    onChangeGoGc: (Int) -> Unit,
    onChangePreferMrs: (Boolean) -> Unit,
    onChangeProviderHours: (Int) -> Unit,
    onChangeDelayTestMode: (String) -> Unit,
    onChangeDelayTestUrl: (String) -> Unit,
    onCheckUpdate: () -> Unit,
    onOpenGithub: () -> Unit,
    onOpenReleases: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val firstFocus = remember { FocusRequester() }

    var autoRestart by remember { mutableStateOf(initialAutoRestart) }
    var darkMode by remember { mutableStateOf(initialDarkMode) }
    var fontScale by remember { mutableStateOf(initialFontScale) }
    var appLang by remember { mutableStateOf(initialLanguage) }
    var hideIcon by remember { mutableStateOf(initialHideIcon) }
    var hideRecents by remember { mutableStateOf(initialHideRecents) }
    var dynamicNotif by remember { mutableStateOf(initialDynamicNotif) }
    var lowMemory by remember { mutableStateOf(initialLowMemory) }
    var goMemLimit by remember { mutableIntStateOf(initialGoMemLimit) }
    var goGc by remember { mutableIntStateOf(initialGoGc) }
    var preferMrs by remember { mutableStateOf(initialPreferMrs) }
    var providerHours by remember { mutableIntStateOf(initialProviderHours) }
    var delayTestMode by remember { mutableStateOf(initialDelayTestMode) }
    var delayTestUrl by remember { mutableStateOf(initialDelayTestUrl) }

    var activeDialog by remember { mutableStateOf<ChoiceDialogSpec<Any>?>(null) }
    var showDelayModeDialog by remember { mutableStateOf(false) }
    var showDelayUrlDialog by remember { mutableStateOf(false) }

    val darkOptions = listOf(
        DarkMode.Auto to stringResource(DesignR.string.follow_system_android_10),
        DarkMode.ForceLight to stringResource(DesignR.string.always_light),
        DarkMode.ForceDark to stringResource(DesignR.string.always_dark),
    )
    val fontOptions = listOf(
        "small" to stringResource(DesignR.string.opt_font_small),
        "default" to stringResource(DesignR.string.opt_font_default),
        "large" to stringResource(DesignR.string.opt_font_large),
        "xlarge" to stringResource(DesignR.string.opt_font_xlarge),
    )
    val langOptions = listOf(
        "system" to stringResource(DesignR.string.opt_lang_system),
        "zh-CN" to stringResource(DesignR.string.opt_lang_zh_cn),
        "zh-TW" to stringResource(DesignR.string.opt_lang_zh_tw),
        "en" to stringResource(DesignR.string.opt_lang_en),
    )
    val goMemOptions = listOf(
        -1 to stringResource(DesignR.string.opt_go_mem_auto),
        48 to stringResource(DesignR.string.opt_go_mem_48),
        64 to stringResource(DesignR.string.opt_go_mem_64),
        96 to stringResource(DesignR.string.opt_go_mem_96),
        128 to stringResource(DesignR.string.opt_go_mem_128),
        256 to stringResource(DesignR.string.opt_go_mem_256),
        0 to stringResource(DesignR.string.opt_go_mem_unlimited),
    )
    val goGcOptions = listOf(
        30 to stringResource(DesignR.string.opt_go_gc_30),
        50 to stringResource(DesignR.string.opt_go_gc_50),
        75 to stringResource(DesignR.string.opt_go_gc_75),
        100 to stringResource(DesignR.string.opt_go_gc_100),
    )
    val providerUpdateOptions = listOf(
        0 to stringResource(DesignR.string.opt_provider_auto_off),
        6 to stringResource(DesignR.string.opt_provider_auto_6h),
        12 to stringResource(DesignR.string.opt_provider_auto_12h),
        24 to stringResource(DesignR.string.opt_provider_auto_24h),
        72 to stringResource(DesignR.string.opt_provider_auto_72h),
    )

    val darkTitle = stringResource(DesignR.string.dark_mode)
    val fontTitle = stringResource(DesignR.string.opt_font_scale)
    val langTitle = stringResource(DesignR.string.opt_language)
    val goMemTitle = stringResource(DesignR.string.opt_go_mem_limit)
    val goGcTitle = stringResource(DesignR.string.opt_go_gc_percent)
    val provAutoTitle = stringResource(DesignR.string.opt_provider_auto_update)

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
                            text = stringResource(DesignR.string.app),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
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
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // 1. Behavior Group
                HudPreferenceGroup(title = stringResource(DesignR.string.behavior)) {
                    HudPreferenceRow(
                        icon = Icons.Rounded.RestartAlt,
                        title = stringResource(DesignR.string.auto_restart),
                        subtitle = stringResource(DesignR.string.allow_clash_auto_restart),
                        onClick = {
                            val next = !autoRestart
                            autoRestart = next
                            onChangeAutoRestart(next)
                        },
                        trailing = {
                            HudSwitch(
                                checked = autoRestart,
                                onCheckedChange = {
                                    autoRestart = it
                                    onChangeAutoRestart(it)
                                }
                            )
                        },
                        modifier = Modifier.focusRequester(firstFocus)
                    )
                }

                val isTv = TvDeviceInfo.isTelevisionHardware(LocalContext.current)

                // 2. Interface Group
                HudPreferenceGroup(title = stringResource(DesignR.string.interface_)) {
                    HudPreferenceRow(
                        icon = Icons.Rounded.DarkMode,
                        title = darkTitle,
                        subtitle = darkOptions.firstOrNull { it.first == darkMode }?.second,
                        showDivider = true,
                        onClick = {
                            @Suppress("UNCHECKED_CAST")
                            activeDialog = ChoiceDialogSpec(
                                title = darkTitle,
                                options = darkOptions,
                                selected = darkMode,
                                onSelect = {
                                    darkMode = it
                                    onChangeDarkMode(it)
                                }
                            ) as ChoiceDialogSpec<Any>
                        }
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.FormatSize,
                        title = fontTitle,
                        subtitle = fontOptions.firstOrNull { it.first == fontScale }?.second,
                        showDivider = true,
                        onClick = {
                            @Suppress("UNCHECKED_CAST")
                            activeDialog = ChoiceDialogSpec(
                                title = fontTitle,
                                options = fontOptions,
                                selected = fontScale,
                                onSelect = {
                                    fontScale = it
                                    onChangeFontScale(it)
                                }
                            ) as ChoiceDialogSpec<Any>
                        }
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.Translate,
                        title = langTitle,
                        subtitle = langOptions.firstOrNull { it.first == appLang }?.second,
                        showDivider = !isTv,
                        onClick = {
                            @Suppress("UNCHECKED_CAST")
                            activeDialog = ChoiceDialogSpec(
                                title = langTitle,
                                options = langOptions,
                                selected = appLang,
                                onSelect = {
                                    appLang = it
                                    onChangeLanguage(it)
                                }
                            ) as ChoiceDialogSpec<Any>
                        }
                    )
                    if (!isTv) {
                        HudPreferenceRow(
                            icon = Icons.Rounded.VisibilityOff,
                            title = stringResource(DesignR.string.hide_app_icon_title),
                            subtitle = stringResource(DesignR.string.hide_app_icon_desc),
                            showDivider = true,
                            onClick = {
                                val next = !hideIcon
                                hideIcon = next
                                onChangeHideIcon(next)
                            },
                            trailing = {
                                HudSwitch(
                                    checked = hideIcon,
                                    onCheckedChange = {
                                        hideIcon = it
                                        onChangeHideIcon(it)
                                    }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Layers,
                            title = stringResource(DesignR.string.hide_from_recents_title),
                            subtitle = stringResource(DesignR.string.hide_from_recents_desc),
                            showDivider = false,
                            onClick = {
                                val next = !hideRecents
                                hideRecents = next
                                onChangeHideRecents(next)
                            },
                            trailing = {
                                HudSwitch(
                                    checked = hideRecents,
                                    onCheckedChange = {
                                        hideRecents = it
                                        onChangeHideRecents(it)
                                    }
                                )
                            }
                        )
                    }
                }

                // 2.5 Latency Test Settings Group (hot-applies immediately even while running)
                HudPreferenceGroup(title = stringResource(DesignR.string.opt_delay_section_title)) {
                    HudPreferenceRow(
                        icon = Icons.Rounded.Speed,
                        title = stringResource(DesignR.string.opt_delay_mode_title),
                        subtitle = delayTestModeLabel(delayTestMode),
                        showDivider = true,
                        onClick = { showDelayModeDialog = true }
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.Link,
                        title = stringResource(DesignR.string.opt_delay_url_title),
                        subtitle = delayTestUrl,
                        showDivider = false,
                        onClick = { showDelayUrlDialog = true }
                    )
                }

                // 3. Runtime Memory & Power Tuning Group
                HudPreferenceGroup(title = stringResource(DesignR.string.opt_runtime_tuning)) {
                    if (running) {
                        Text(
                            text = stringResource(DesignR.string.options_unavailable),
                            style = MaterialTheme.typography.labelSmall,
                            color = ext.warning,
                            modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp)
                        )
                    }
                    if (!isTv) {
                        HudPreferenceRow(
                            icon = Icons.Rounded.NotificationsActive,
                            title = stringResource(DesignR.string.show_traffic),
                            subtitle = stringResource(DesignR.string.show_traffic_summary),
                            enabled = !running,
                            showDivider = true,
                            onClick = {
                                val next = !dynamicNotif
                                dynamicNotif = next
                                onChangeDynamicNotif(next)
                            },
                            trailing = {
                                HudSwitch(
                                    checked = dynamicNotif,
                                    enabled = !running,
                                    onCheckedChange = {
                                        dynamicNotif = it
                                        onChangeDynamicNotif(it)
                                    }
                                )
                            }
                        )
                    }
                    if (isTv) {
                        HudPreferenceRow(
                            icon = Icons.Rounded.Bolt,
                            title = stringResource(DesignR.string.tv_low_memory_mode),
                            subtitle = stringResource(DesignR.string.tv_low_memory_mode_summary),
                            enabled = !running,
                            showDivider = true,
                            onClick = {
                                val next = !lowMemory
                                lowMemory = next
                                onChangeLowMemory(next)
                            },
                            trailing = {
                                HudSwitch(
                                    checked = lowMemory,
                                    enabled = !running,
                                    onCheckedChange = {
                                        lowMemory = it
                                        onChangeLowMemory(it)
                                    }
                                )
                            }
                        )
                    }
                    HudPreferenceRow(
                        icon = Icons.Rounded.Memory,
                        title = goMemTitle,
                        subtitle = goMemOptions.firstOrNull { it.first == goMemLimit }?.second,
                        enabled = !running,
                        showDivider = true,
                        onClick = {
                            @Suppress("UNCHECKED_CAST")
                            activeDialog = ChoiceDialogSpec(
                                title = goMemTitle,
                                options = goMemOptions,
                                selected = goMemLimit,
                                onSelect = {
                                    goMemLimit = it
                                    onChangeGoMemLimit(it)
                                }
                            ) as ChoiceDialogSpec<Any>
                        }
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.Recycling,
                        title = goGcTitle,
                        subtitle = goGcOptions.firstOrNull { it.first == goGc }?.second,
                        enabled = !running,
                        showDivider = true,
                        onClick = {
                            @Suppress("UNCHECKED_CAST")
                            activeDialog = ChoiceDialogSpec(
                                title = goGcTitle,
                                options = goGcOptions,
                                selected = goGc,
                                onSelect = {
                                    goGc = it
                                    onChangeGoGc(it)
                                }
                            ) as ChoiceDialogSpec<Any>
                        }
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.Inventory2,
                        title = stringResource(DesignR.string.opt_prefer_mrs),
                        subtitle = stringResource(DesignR.string.opt_prefer_mrs_summary),
                        enabled = !running,
                        showDivider = true,
                        onClick = {
                            val next = !preferMrs
                            preferMrs = next
                            onChangePreferMrs(next)
                        },
                        trailing = {
                            HudSwitch(
                                checked = preferMrs,
                                enabled = !running,
                                onCheckedChange = {
                                    preferMrs = it
                                    onChangePreferMrs(it)
                                }
                            )
                        }
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.Schedule,
                        title = provAutoTitle,
                        subtitle = providerUpdateOptions.firstOrNull { it.first == providerHours }?.second,
                        showDivider = false,
                        onClick = {
                            @Suppress("UNCHECKED_CAST")
                            activeDialog = ChoiceDialogSpec(
                                title = provAutoTitle,
                                options = providerUpdateOptions,
                                selected = providerHours,
                                onSelect = {
                                    providerHours = it
                                    onChangeProviderHours(it)
                                }
                            ) as ChoiceDialogSpec<Any>
                        }
                    )
                }

                // 4. About Group
                HudPreferenceGroup(title = stringResource(DesignR.string.about)) {
                    HudPreferenceRow(
                        icon = Icons.Rounded.SystemUpdateAlt,
                        title = stringResource(DesignR.string.tv_check_update),
                        subtitle = stringResource(
                            DesignR.string.opt_update_current_ver,
                            AppUpdateManager.currentReleaseTag()
                        ),
                        showDivider = true,
                        onClick = onCheckUpdate
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.Code,
                        title = stringResource(DesignR.string.tv_github_repo),
                        subtitle = stringResource(DesignR.string.tv_github_repo_url),
                        showDivider = true,
                        onClick = onOpenGithub,
                        trailing = {
                            Icon(
                                Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.NewReleases,
                        title = stringResource(DesignR.string.opt_github_releases_title),
                        subtitle = stringResource(DesignR.string.opt_github_releases_url),
                        showDivider = false,
                        onClick = onOpenReleases,
                        trailing = {
                            Icon(
                                Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    )
                }

                Spacer(Modifier.height(16.dp))
            }
        }

        activeDialog?.let { spec ->
            AlertDialog(
                onDismissRequest = { activeDialog = null },
                title = { Text(spec.title, fontWeight = FontWeight.SemiBold) },
                text = {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        spec.options.forEach { (value, label) ->
                            val isSelected = value == spec.selected
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        activeDialog = null
                                        spec.onSelect(value)
                                    }
                                    .padding(vertical = 8.dp, horizontal = 6.dp)
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = {
                                        activeDialog = null
                                        spec.onSelect(value)
                                    }
                                )
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { activeDialog = null }) {
                        Text(stringResource(DesignR.string.cancel))
                    }
                }
            )
        }

        if (showDelayModeDialog) {
            DelayTestModeHudDialog(
                selectedMode = delayTestMode,
                onSelect = { nextMode ->
                    delayTestMode = nextMode
                    showDelayModeDialog = false
                    onChangeDelayTestMode(nextMode)
                },
                onDismiss = { showDelayModeDialog = false }
            )
        }

        if (showDelayUrlDialog) {
            DelayTestUrlHudDialog(
                initialUrl = delayTestUrl,
                onConfirm = { nextUrl ->
                    delayTestUrl = nextUrl
                    showDelayUrlDialog = false
                    onChangeDelayTestUrl(nextUrl)
                },
                onDismiss = { showDelayUrlDialog = false }
            )
        }
    }
}
