package com.github.kr328.clash

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.kr328.clash.ai.AiConfig
import com.github.kr328.clash.common.util.TvDeviceInfo
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.TvWirelessAdbGrantDialog
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.AppUpdateManager
import com.github.kr328.clash.util.LinkOpener

class SettingsActivity : BaseComposeActivity() {

    private var cachedRelease by mutableStateOf(AppUpdateManager.cachedRelease)
    private var aiConfig by mutableStateOf(AiConfig("", "", ""))
    private var showTvWirelessAdbDialog by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        aiConfig = AiConfig.fromStore(uiStore)

        setContent {
            CmfaTheme {
                SettingsHubHudScreen(
                    currentVersionTag = AppUpdateManager.currentReleaseTag(),
                    cachedRelease = cachedRelease,
                    aiConfig = aiConfig,
                    onBack = { finish() },
                    onStartProfiles = { startActivity(ProfilesActivity::class.intent) },
                    onStartApp = { startActivity(AppSettingsActivity::class.intent) },
                    onStartNetwork = { startActivity(NetworkSettingsActivity::class.intent) },
                    onStartOverride = { startActivity(OverrideSettingsActivity::class.intent) },
                    onStartMetaFeature = { startActivity(MetaFeatureSettingsActivity::class.intent) },
                    onStartExtendedOverride = { startActivity(ExtendedOverrideActivity::class.intent) },
                    onStartOnDemand = { startActivity(OnDemandSettingsActivity::class.intent) },
                    onStartAiSettings = { startActivity(AiSettingsActivity::class.intent) },
                    onStartBackupSync = { startActivity(BackupSyncActivity::class.intent) },
                    onOpenTvWirelessAdb = { showTvWirelessAdbDialog = true },
                    onCheckUpdate = {
                        AppUpdateManager.checkAndPromptUpdate(this@SettingsActivity, this@SettingsActivity)
                    },
                    onOpenGithubRepo = {
                        LinkOpener.openUrl(
                            this@SettingsActivity,
                            AppUpdateManager.GITHUB_REPO_URL,
                            getString(DesignR.string.tv_github_repo)
                        )
                    },
                    onOpenGithubReleases = {
                        LinkOpener.openUrl(
                            this@SettingsActivity,
                            AppUpdateManager.GITHUB_RELEASES_URL,
                            getString(DesignR.string.opt_github_releases_title)
                        )
                    }
                )

                if (showTvWirelessAdbDialog) {
                    TvWirelessAdbGrantDialog(
                        uiStore = uiStore,
                        onDismiss = { showTvWirelessAdbDialog = false }
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        cachedRelease = AppUpdateManager.cachedRelease
        aiConfig = AiConfig.fromStore(uiStore)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsHubHudScreen(
    currentVersionTag: String,
    cachedRelease: AppUpdateManager.ReleaseInfo?,
    aiConfig: AiConfig,
    onBack: () -> Unit,
    onStartProfiles: () -> Unit,
    onStartApp: () -> Unit,
    onStartNetwork: () -> Unit,
    onStartOverride: () -> Unit,
    onStartMetaFeature: () -> Unit,
    onStartExtendedOverride: () -> Unit,
    onStartOnDemand: () -> Unit,
    onStartAiSettings: () -> Unit,
    onStartBackupSync: () -> Unit,
    onOpenTvWirelessAdb: () -> Unit,
    onCheckUpdate: () -> Unit,
    onOpenGithubRepo: () -> Unit,
    onOpenGithubReleases: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val firstFocus = remember { FocusRequester() }
    val hasNewVersion = cachedRelease?.hasUpdate == true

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
                            text = stringResource(DesignR.string.opt_tile_settings),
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
                HudPreferenceGroup(title = stringResource(DesignR.string.opt_settings_hub_core)) {
                    HudPreferenceRow(
                        icon = Icons.Rounded.Description,
                        title = stringResource(DesignR.string.opt_tile_profiles),
                        subtitle = stringResource(DesignR.string.opt_settings_profiles_sub),
                        showDivider = true,
                        onClick = onStartProfiles,
                        modifier = Modifier.focusRequester(firstFocus)
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.AppSettingsAlt,
                        title = stringResource(DesignR.string.app),
                        subtitle = stringResource(DesignR.string.opt_settings_app_sub),
                        showDivider = true,
                        onClick = onStartApp
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.Lan,
                        title = stringResource(DesignR.string.network),
                        subtitle = stringResource(DesignR.string.opt_settings_net_sub),
                        showDivider = true,
                        onClick = onStartNetwork
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.BuildCircle,
                        title = stringResource(DesignR.string.override),
                        subtitle = stringResource(DesignR.string.opt_settings_override_sub),
                        showDivider = true,
                        onClick = onStartOverride
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.AutoAwesome,
                        title = stringResource(DesignR.string.meta_features),
                        subtitle = stringResource(DesignR.string.opt_settings_meta_sub),
                        showDivider = false,
                        onClick = onStartMetaFeature
                    )
                }

                HudPreferenceGroup(title = stringResource(DesignR.string.opt_settings_hub_automation)) {
                    HudPreferenceRow(
                        icon = Icons.Rounded.Tune,
                        title = stringResource(DesignR.string.opt_extended_override),
                        subtitle = stringResource(DesignR.string.opt_extended_override_summary),
                        showDivider = true,
                        onClick = onStartExtendedOverride
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.AutoAwesomeMotion,
                        title = stringResource(DesignR.string.opt_on_demand),
                        subtitle = stringResource(DesignR.string.opt_on_demand_summary),
                        showDivider = true,
                        onClick = onStartOnDemand
                    )
                    val aiHostShort = aiConfig.baseUrl
                        .substringAfter("://")
                        .substringBefore('/')
                        .ifBlank { "API" }
                    val isTv = TvDeviceInfo.isTelevisionHardware(LocalContext.current)
                    HudPreferenceRow(
                        icon = Icons.Rounded.AutoAwesome,
                        title = stringResource(DesignR.string.opt_ai_settings_title),
                        subtitle = if (aiConfig.isConfigured) {
                            stringResource(DesignR.string.opt_ai_settings_sub_configured, aiConfig.model, aiHostShort)
                        } else {
                            stringResource(
                                if (isTv) DesignR.string.opt_ai_settings_sub_unconfigured
                                else DesignR.string.opt_ai_settings_sub_unconfigured_phone
                            )
                        },
                        showDivider = true,
                        onClick = onStartAiSettings,
                        trailing = if (aiConfig.isConfigured) {
                            { HudTechBadge(text = "AI", accent = ext.accentCyan) }
                        } else null
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.CloudSync,
                        title = stringResource(DesignR.string.opt_backup_sync),
                        subtitle = stringResource(DesignR.string.opt_backup_sync_summary),
                        showDivider = !isTv,
                        onClick = onStartBackupSync
                    )
                    if (!isTv) {
                        HudPreferenceRow(
                            icon = Icons.Rounded.CastConnected,
                            title = stringResource(DesignR.string.opt_tile_tv_adb_grant),
                            subtitle = stringResource(DesignR.string.opt_tile_tv_adb_grant_sub),
                            showDivider = false,
                            onClick = onOpenTvWirelessAdb,
                            trailing = { HudTechBadge(text = "ADB", accent = ext.accentCyan) }
                        )
                    }
                }

                HudPreferenceGroup(title = stringResource(DesignR.string.opt_settings_hub_about)) {
                    val activeUpdate = cachedRelease?.takeIf { it.hasUpdate }
                    HudPreferenceRow(
                        icon = Icons.Rounded.SystemUpdateAlt,
                        title = stringResource(DesignR.string.tv_check_update),
                        subtitle = if (activeUpdate != null) {
                            stringResource(DesignR.string.opt_update_found_ver, activeUpdate.tagName, currentVersionTag)
                        } else {
                            stringResource(DesignR.string.opt_update_current_ver, currentVersionTag)
                        },
                        showDivider = true,
                        onClick = onCheckUpdate,
                        trailing = if (hasNewVersion) {
                            { HudTechBadge(text = "NEW", accent = ext.accentCyan) }
                        } else null
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.Code,
                        title = stringResource(DesignR.string.tv_github_repo),
                        subtitle = stringResource(DesignR.string.tv_github_repo_url),
                        showDivider = true,
                        onClick = onOpenGithubRepo,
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
                        onClick = onOpenGithubReleases,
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
    }
}
