package com.github.kr328.clash

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.*

class SettingsActivity : BaseComposeActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            CmfaTheme {
                SettingsHubHudScreen(
                    onBack = { finish() },
                    onStartApp = { startActivity(AppSettingsActivity::class.intent) },
                    onStartNetwork = { startActivity(NetworkSettingsActivity::class.intent) },
                    onStartOverride = { startActivity(OverrideSettingsActivity::class.intent) },
                    onStartMetaFeature = { startActivity(MetaFeatureSettingsActivity::class.intent) },
                    onStartExtendedOverride = { startActivity(ExtendedOverrideActivity::class.intent) },
                    onStartOnDemand = { startActivity(OnDemandSettingsActivity::class.intent) },
                    onStartBackupSync = { startActivity(BackupSyncActivity::class.intent) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsHubHudScreen(
    onBack: () -> Unit,
    onStartApp: () -> Unit,
    onStartNetwork: () -> Unit,
    onStartOverride: () -> Unit,
    onStartMetaFeature: () -> Unit,
    onStartExtendedOverride: () -> Unit,
    onStartOnDemand: () -> Unit,
    onStartBackupSync: () -> Unit,
) {
    val firstFocus = remember { FocusRequester() }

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
                        icon = Icons.Rounded.AppSettingsAlt,
                        title = stringResource(DesignR.string.app),
                        subtitle = stringResource(DesignR.string.opt_settings_app_sub),
                        showDivider = true,
                        onClick = onStartApp,
                        modifier = Modifier.focusRequester(firstFocus)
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
                        icon = Icons.Rounded.Wifi,
                        title = stringResource(DesignR.string.opt_on_demand),
                        subtitle = stringResource(DesignR.string.opt_on_demand_summary),
                        showDivider = true,
                        onClick = onStartOnDemand
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.CloudSync,
                        title = stringResource(DesignR.string.opt_backup_sync),
                        subtitle = stringResource(DesignR.string.opt_backup_sync_summary),
                        showDivider = false,
                        onClick = onStartBackupSync
                    )
                }

                Spacer(Modifier.height(12.dp))
            }
        }
    }
}
