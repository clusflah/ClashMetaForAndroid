package com.github.kr328.clash

import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AltRoute
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Rule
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
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.service.TunService
import com.github.kr328.clash.service.model.AccessControlMode
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.*

class NetworkSettingsActivity : BaseComposeActivity() {

    private lateinit var srvStore: ServiceStore
    private var runningState by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        srvStore = ServiceStore(this)
        runningState = clashRunning

        setContent {
            CmfaTheme {
                NetworkSettingsHudScreen(
                    running = runningState,
                    srvStore = srvStore,
                    initialEnableVpn = uiStore.enableVpn,
                    onBack = { finish() },
                    onChangeEnableVpn = { uiStore.enableVpn = it },
                    onOpenAccessControlList = {
                        startActivity(AccessControlActivity::class.intent)
                    },
                    onOpenSmartScenes = {
                        startActivity(OnDemandSettingsActivity::class.intent)
                    },
                    onOpenOverrideSettings = {
                        startActivity(OverrideSettingsActivity::class.intent)
                    },
                    onOpenDiagnostics = {
                        startActivity(NetworkDiagnosticsActivity::class.intent)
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
}

private data class TextInputDialogSpec(
    val title: String,
    val initialValue: String,
    val onConfirm: (String) -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NetworkSettingsHudScreen(
    running: Boolean,
    srvStore: ServiceStore,
    initialEnableVpn: Boolean,
    onBack: () -> Unit,
    onChangeEnableVpn: (Boolean) -> Unit,
    onOpenAccessControlList: () -> Unit,
    onOpenSmartScenes: () -> Unit,
    onOpenOverrideSettings: () -> Unit,
    onOpenDiagnostics: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val firstFocus = remember { FocusRequester() }

    var enableVpn by remember { mutableStateOf(initialEnableVpn) }
    var bypassPrivate by remember { mutableStateOf(srvStore.bypassPrivateNetwork) }
    var dnsHijacking by remember { mutableStateOf(srvStore.dnsHijacking) }
    var allowBypass by remember { mutableStateOf(srvStore.allowBypass) }
    var allowIpv6 by remember { mutableStateOf(srvStore.allowIpv6) }
    var systemProxy by remember { mutableStateOf(srvStore.systemProxy) }
    var tunStack by remember { mutableStateOf(srvStore.tunStackMode) }
    var ipv4Cidr by remember { mutableStateOf(srvStore.tunIpv4Cidr) }
    var ipv6Cidr by remember { mutableStateOf(srvStore.tunIpv6Cidr) }
    var tunMtu by remember { mutableIntStateOf(srvStore.tunMtu) }
    var aclMode by remember { mutableStateOf(srvStore.accessControlMode) }

    var showStackDialog by remember { mutableStateOf(false) }
    var showAclDialog by remember { mutableStateOf(false) }
    var editTextDialog by remember { mutableStateOf<TextInputDialogSpec?>(null) }

    val vpnOptsEnabled = !running && enableVpn

    val stackOptions = listOf(
        "system" to stringResource(DesignR.string.tun_stack_system),
        "gvisor" to stringResource(DesignR.string.tun_stack_gvisor),
        "mixed" to stringResource(DesignR.string.tun_stack_mixed),
        "mips" to stringResource(DesignR.string.tun_stack_mips),
    )
    val aclOptions = listOf(
        AccessControlMode.AcceptAll to stringResource(DesignR.string.allow_all_apps),
        AccessControlMode.AcceptSelected to stringResource(DesignR.string.allow_selected_apps),
        AccessControlMode.DenySelected to stringResource(DesignR.string.deny_selected_apps),
    )

    val cidr4Title = stringResource(DesignR.string.opt_tun_ipv4_cidr)
    val cidr6Title = stringResource(DesignR.string.opt_tun_ipv6_cidr)
    val mtuTitle = stringResource(DesignR.string.opt_tun_mtu)

    HudBackground(active = enableVpn) {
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
                            text = stringResource(DesignR.string.network),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    actions = {
                        IconButton(onClick = onOpenDiagnostics, modifier = Modifier.tvFocusHighlight(24)) {
                            Icon(
                                Icons.Rounded.NetworkCheck,
                                contentDescription = stringResource(DesignR.string.opt_diagnostics),
                                tint = ext.accentCyan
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
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (running) {
                    HudGlassSurface(cornerRadius = 12.dp, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(DesignR.string.options_unavailable),
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.warning,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                // Master VPN Routing Card
                HudGlassSurface(
                    cornerRadius = 14.dp,
                    highlighted = enableVpn,
                    elevated = true,
                    showReticles = true,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    HudPreferenceRow(
                        icon = Icons.Rounded.VpnLock,
                        title = stringResource(DesignR.string.route_system_traffic),
                        subtitle = stringResource(DesignR.string.routing_via_vpn_service),
                        enabled = !running,
                        onClick = {
                            val next = !enableVpn
                            enableVpn = next
                            onChangeEnableVpn(next)
                        },
                        trailing = {
                            HudSwitch(
                                checked = enableVpn,
                                enabled = !running,
                                onCheckedChange = {
                                    enableVpn = it
                                    onChangeEnableVpn(it)
                                }
                            )
                        },
                        modifier = Modifier.focusRequester(firstFocus)
                    )
                }

                // VPN Service Options Group
                HudPreferenceGroup(title = stringResource(DesignR.string.vpn_service_options)) {
                    HudPreferenceRow(
                        icon = Icons.Rounded.Router,
                        title = stringResource(DesignR.string.bypass_private_network),
                        subtitle = stringResource(DesignR.string.bypass_private_network_summary),
                        enabled = vpnOptsEnabled,
                        showDivider = true,
                        onClick = {
                            val next = !bypassPrivate
                            bypassPrivate = next
                            srvStore.bypassPrivateNetwork = next
                        },
                        trailing = {
                            HudSwitch(
                                checked = bypassPrivate,
                                enabled = vpnOptsEnabled,
                                onCheckedChange = {
                                    bypassPrivate = it
                                    srvStore.bypassPrivateNetwork = it
                                }
                            )
                        }
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.Dns,
                        title = stringResource(DesignR.string.dns_hijacking),
                        subtitle = stringResource(DesignR.string.dns_hijacking_summary),
                        enabled = vpnOptsEnabled,
                        showDivider = true,
                        onClick = {
                            val next = !dnsHijacking
                            dnsHijacking = next
                            srvStore.dnsHijacking = next
                        },
                        trailing = {
                            HudSwitch(
                                checked = dnsHijacking,
                                enabled = vpnOptsEnabled,
                                onCheckedChange = {
                                    dnsHijacking = it
                                    srvStore.dnsHijacking = it
                                }
                            )
                        }
                    )
                    HudPreferenceRow(
                        icon = Icons.AutoMirrored.Rounded.AltRoute,
                        title = stringResource(DesignR.string.allow_bypass),
                        subtitle = stringResource(DesignR.string.allow_bypass_summary),
                        enabled = vpnOptsEnabled,
                        showDivider = true,
                        onClick = {
                            val next = !allowBypass
                            allowBypass = next
                            srvStore.allowBypass = next
                        },
                        trailing = {
                            HudSwitch(
                                checked = allowBypass,
                                enabled = vpnOptsEnabled,
                                onCheckedChange = {
                                    allowBypass = it
                                    srvStore.allowBypass = it
                                }
                            )
                        }
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.Language,
                        title = stringResource(DesignR.string.allow_ipv6),
                        subtitle = stringResource(DesignR.string.allow_ipv6_summary),
                        enabled = vpnOptsEnabled,
                        showDivider = true,
                        onClick = {
                            val next = !allowIpv6
                            allowIpv6 = next
                            srvStore.allowIpv6 = next
                        },
                        trailing = {
                            HudSwitch(
                                checked = allowIpv6,
                                enabled = vpnOptsEnabled,
                                onCheckedChange = {
                                    allowIpv6 = it
                                    srvStore.allowIpv6 = it
                                }
                            )
                        }
                    )
                    if (Build.VERSION.SDK_INT >= 29) {
                        HudPreferenceRow(
                            icon = Icons.Rounded.Http,
                            title = stringResource(DesignR.string.system_proxy),
                            subtitle = stringResource(DesignR.string.system_proxy_summary),
                            enabled = vpnOptsEnabled,
                            showDivider = true,
                            onClick = {
                                val next = !systemProxy
                                systemProxy = next
                                srvStore.systemProxy = next
                            },
                            trailing = {
                                HudSwitch(
                                    checked = systemProxy,
                                    enabled = vpnOptsEnabled,
                                    onCheckedChange = {
                                        systemProxy = it
                                        srvStore.systemProxy = it
                                    }
                                )
                            }
                        )
                    }
                    HudPreferenceRow(
                        icon = Icons.Rounded.Layers,
                        title = stringResource(DesignR.string.tun_stack_mode),
                        subtitle = stackOptions.firstOrNull { it.first == tunStack }?.second ?: tunStack,
                        enabled = vpnOptsEnabled,
                        showDivider = true,
                        onClick = { showStackDialog = true }
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.SettingsEthernet,
                        title = cidr4Title,
                        subtitle = ipv4Cidr,
                        enabled = vpnOptsEnabled,
                        showDivider = true,
                        onClick = {
                            editTextDialog = TextInputDialogSpec(cidr4Title, ipv4Cidr) { text ->
                                val v = text.trim()
                                val valid = if (v.isNotEmpty() && TunService.parseValidCidr(v, isV6 = false) != null) {
                                    v
                                } else {
                                    "172.19.0.1/30"
                                }
                                ipv4Cidr = valid
                                srvStore.tunIpv4Cidr = valid
                            }
                        }
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.SettingsEthernet,
                        title = cidr6Title,
                        subtitle = ipv6Cidr,
                        enabled = vpnOptsEnabled,
                        showDivider = true,
                        onClick = {
                            editTextDialog = TextInputDialogSpec(cidr6Title, ipv6Cidr) { text ->
                                val v = text.trim()
                                val valid = if (v.isNotEmpty() && TunService.parseValidCidr(v, isV6 = true) != null) {
                                    v
                                } else {
                                    "fdfe:dcba:9876::1/126"
                                }
                                ipv6Cidr = valid
                                srvStore.tunIpv6Cidr = valid
                            }
                        }
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.Straighten,
                        title = mtuTitle,
                        subtitle = "$tunMtu",
                        enabled = vpnOptsEnabled,
                        showDivider = true,
                        onClick = {
                            editTextDialog = TextInputDialogSpec(mtuTitle, tunMtu.toString()) { text ->
                                val valid = text.trim().toIntOrNull()?.coerceIn(1280, 9000) ?: 9000
                                tunMtu = valid
                                srvStore.tunMtu = valid
                            }
                        }
                    )
                    HudPreferenceRow(
                        icon = Icons.AutoMirrored.Rounded.Rule,
                        title = stringResource(DesignR.string.access_control_mode),
                        subtitle = aclOptions.firstOrNull { it.first == aclMode }?.second,
                        enabled = vpnOptsEnabled,
                        showDivider = true,
                        onClick = { showAclDialog = true }
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.Apps,
                        title = stringResource(DesignR.string.access_control_packages),
                        subtitle = stringResource(DesignR.string.access_control_packages_summary),
                        showDivider = false,
                        onClick = onOpenAccessControlList
                    )
                }

                // Cross-Screen Routing & Diagnostics Group
                HudPreferenceGroup(title = stringResource(DesignR.string.opt_net_related_section)) {
                    HudPreferenceRow(
                        icon = Icons.Rounded.AutoAwesomeMotion,
                        title = stringResource(DesignR.string.opt_on_demand),
                        subtitle = stringResource(DesignR.string.opt_on_demand_summary),
                        showDivider = true,
                        onClick = onOpenSmartScenes
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.Tune,
                        title = stringResource(DesignR.string.override),
                        subtitle = stringResource(DesignR.string.opt_settings_override_sub),
                        showDivider = true,
                        onClick = onOpenOverrideSettings
                    )
                    HudPreferenceRow(
                        icon = Icons.Rounded.NetworkCheck,
                        title = stringResource(DesignR.string.opt_diagnostics),
                        subtitle = stringResource(DesignR.string.opt_diagnostics_summary),
                        showDivider = false,
                        onClick = onOpenDiagnostics
                    )
                }

                Spacer(Modifier.height(16.dp))
            }
        }

        if (showStackDialog) {
            AlertDialog(
                onDismissRequest = { showStackDialog = false },
                title = { Text(stringResource(DesignR.string.tun_stack_mode), fontWeight = FontWeight.SemiBold) },
                text = {
                    Column {
                        stackOptions.forEach { (key, label) ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        tunStack = key
                                        srvStore.tunStackMode = key
                                        showStackDialog = false
                                    }
                                    .padding(vertical = 8.dp, horizontal = 6.dp)
                            ) {
                                RadioButton(
                                    selected = tunStack == key,
                                    onClick = {
                                        tunStack = key
                                        srvStore.tunStackMode = key
                                        showStackDialog = false
                                    }
                                )
                                Text(label, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showStackDialog = false }) {
                        Text(stringResource(DesignR.string.cancel))
                    }
                }
            )
        }

        if (showAclDialog) {
            AlertDialog(
                onDismissRequest = { showAclDialog = false },
                title = { Text(stringResource(DesignR.string.access_control_mode), fontWeight = FontWeight.SemiBold) },
                text = {
                    Column {
                        aclOptions.forEach { (mode, label) ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        aclMode = mode
                                        srvStore.accessControlMode = mode
                                        showAclDialog = false
                                    }
                                    .padding(vertical = 8.dp, horizontal = 6.dp)
                            ) {
                                RadioButton(
                                    selected = aclMode == mode,
                                    onClick = {
                                        aclMode = mode
                                        srvStore.accessControlMode = mode
                                        showAclDialog = false
                                    }
                                )
                                Text(label, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showAclDialog = false }) {
                        Text(stringResource(DesignR.string.cancel))
                    }
                }
            )
        }

        editTextDialog?.let { spec ->
            var inputText by remember(spec) { mutableStateOf(spec.initialValue) }
            AlertDialog(
                onDismissRequest = { editTextDialog = null },
                title = { Text(spec.title, fontWeight = FontWeight.SemiBold) },
                text = {
                    TvOutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        singleLine = true,
                        textStyle = HudMonoTextStyle.copy(fontSize = 14.sp),
                        modifier = Modifier.fillMaxWidth()
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        spec.onConfirm(inputText)
                        editTextDialog = null
                    }) {
                        Text(stringResource(DesignR.string.ok))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { editTextDialog = null }) {
                        Text(stringResource(DesignR.string.cancel))
                    }
                }
            )
        }
    }
}
