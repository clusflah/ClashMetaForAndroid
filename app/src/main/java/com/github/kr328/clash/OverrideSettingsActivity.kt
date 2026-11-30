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
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ConfigurationOverride
import com.github.kr328.clash.core.model.LogMessage
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.*
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.launch

class OverrideSettingsActivity : BaseComposeActivity() {

    private var configState by mutableStateOf(ConfigurationOverride())
    private var configRevision by mutableIntStateOf(0)
    private var loaded by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        launch {
            val loadedCfg = runCatching {
                withClash { queryOverride(Clash.OverrideSlot.Persist) }
            }.getOrDefault(ConfigurationOverride())
            configState = loadedCfg
            configRevision++
            loaded = true
        }

        setContent {
            CmfaTheme {
                OverrideSettingsHudScreen(
                    loaded = loaded,
                    config = configState,
                    revision = configRevision,
                    onBack = { finish() },
                    onOpenMetaFeatures = { startActivity(MetaFeatureSettingsActivity::class.intent) },
                    onOpenExtendedOverride = { startActivity(ExtendedOverrideActivity::class.intent) },
                    onMutate = { mutator ->
                        mutator(configState)
                        configRevision++
                        persistCurrentOverride(configState)
                    },
                    onResetPage = {
                        resetOverridePageFields(configState)
                        configRevision++
                        persistCurrentOverride(configState)
                    }
                )
            }
        }
    }

    private fun persistCurrentOverride(snapshot: ConfigurationOverride) {
        Global.launch {
            runCatching {
                withClash {
                    patchOverride(Clash.OverrideSlot.Persist, snapshot)
                }
            }
        }
    }

    private fun resetOverridePageFields(cfg: ConfigurationOverride) {
        cfg.httpPort = null
        cfg.socksPort = null
        cfg.redirectPort = null
        cfg.tproxyPort = null
        cfg.mixedPort = null
        cfg.authentication = null
        cfg.allowLan = null
        cfg.ipv6 = null
        cfg.bindAddress = null
        cfg.externalController = null
        cfg.externalControllerTLS = null
        cfg.externalControllerCors = ConfigurationOverride.ExternalControllerCors()
        cfg.secret = null
        cfg.mode = null
        cfg.logLevel = null
        cfg.hosts = null

        cfg.app.appendSystemDns = null
        cfg.dns.apply {
            enable = null
            preferH3 = null
            listen = null
            ipv6 = null
            useHosts = null
            enhancedMode = null
            nameServer = null
            fallback = null
            defaultServer = null
            fakeIpFilter = null
            fakeIPFilterMode = null
            nameserverPolicy = null
            fallbackFilter.apply {
                geoIp = null
                geoIpCode = null
                domain = null
                ipcidr = null
            }
        }
    }
}

private sealed class OverrideModal {
    data class Choice<T>(
        val title: String,
        val options: List<Pair<T, String>>,
        val selected: T,
        val onSelect: (T) -> Unit,
    ) : OverrideModal()

    data class NullableText(
        val title: String,
        val initial: String?,
        val placeholder: String,
        val isPort: Boolean = false,
        val onSave: (String?) -> Unit,
    ) : OverrideModal()

    data class StringList(
        val title: String,
        val initial: List<String>?,
        val hint: String = "",
        val onSave: (List<String>?) -> Unit,
    ) : OverrideModal()

    data class StringMap(
        val title: String,
        val initial: Map<String, String>?,
        val onSave: (Map<String, String>?) -> Unit,
    ) : OverrideModal()

    object ConfirmReset : OverrideModal()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OverrideSettingsHudScreen(
    loaded: Boolean,
    config: ConfigurationOverride,
    revision: Int,
    onBack: () -> Unit,
    onOpenMetaFeatures: () -> Unit,
    onOpenExtendedOverride: () -> Unit,
    onMutate: ((ConfigurationOverride) -> Unit) -> Unit,
    onResetPage: () -> Unit,
) {
    // Subscribe to in-place nested mutations of ConfigurationOverride
    @Suppress("UNUSED_EXPRESSION")
    revision

    val ext = LocalCmfaColors.current
    val firstFocus = remember { FocusRequester() }
    var activeModal by remember { mutableStateOf<OverrideModal?>(null) }

    val dontModifyLabel = stringResource(DesignR.string.dont_modify)
    val enabledLabel = stringResource(DesignR.string.enabled)
    val disabledLabel = stringResource(DesignR.string.disabled)
    val triBoolOptions = listOf<Pair<Boolean?, String>>(
        null to dontModifyLabel,
        true to enabledLabel,
        false to disabledLabel,
    )

    val modeOptions = listOf<Pair<TunnelState.Mode?, String>>(
        null to dontModifyLabel,
        TunnelState.Mode.Direct to stringResource(DesignR.string.direct_mode),
        TunnelState.Mode.Global to stringResource(DesignR.string.global_mode),
        TunnelState.Mode.Rule to stringResource(DesignR.string.rule_mode),
    )

    val logLevelOptions = listOf<Pair<LogMessage.Level?, String>>(
        null to dontModifyLabel,
        LogMessage.Level.Info to stringResource(DesignR.string.info),
        LogMessage.Level.Warning to stringResource(DesignR.string.warning),
        LogMessage.Level.Error to stringResource(DesignR.string.error),
        LogMessage.Level.Debug to stringResource(DesignR.string.debug),
        LogMessage.Level.Silent to stringResource(DesignR.string.silent),
    )

    val dnsStrategyOptions = listOf<Pair<Boolean?, String>>(
        null to dontModifyLabel,
        true to stringResource(DesignR.string.force_enable),
        false to stringResource(DesignR.string.use_built_in),
    )

    val enhancedModeOptions = listOf<Pair<ConfigurationOverride.DnsEnhancedMode?, String>>(
        null to dontModifyLabel,
        ConfigurationOverride.DnsEnhancedMode.None to disabledLabel,
        ConfigurationOverride.DnsEnhancedMode.FakeIp to stringResource(DesignR.string.fakeip),
        ConfigurationOverride.DnsEnhancedMode.Mapping to stringResource(DesignR.string.mapping),
    )

    val filterModeOptions = listOf<Pair<ConfigurationOverride.FilterMode?, String>>(
        null to dontModifyLabel,
        ConfigurationOverride.FilterMode.BlackList to stringResource(DesignR.string.blacklist),
        ConfigurationOverride.FilterMode.WhiteList to stringResource(DesignR.string.whitelist),
        ConfigurationOverride.FilterMode.Rule to stringResource(DesignR.string.rule),
    )

    val dnsSubEnabled = config.dns.enable != false

    fun openPortEditor(title: String, current: Int?, applyPort: ConfigurationOverride.(Int?) -> Unit) {
        val initialStr = when {
            current == null -> null
            current > 0 -> current.toString()
            else -> ""
        }
        activeModal = OverrideModal.NullableText(
            title = title,
            initial = initialStr,
            placeholder = dontModifyLabel,
            isPort = true,
            onSave = { raw ->
                val parsed = if (raw == null) null else (raw.toIntOrNull() ?: 0)
                onMutate { it.applyPort(parsed) }
            }
        )
    }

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
                            text = stringResource(DesignR.string.override),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    actions = {
                        IconButton(
                            onClick = onOpenMetaFeatures,
                            modifier = Modifier
                                .size(38.dp)
                                .tvFocusHighlight(19)
                        ) {
                            Icon(
                                Icons.Rounded.AutoAwesome,
                                contentDescription = stringResource(DesignR.string.meta_features),
                                tint = ext.accentViolet,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(
                            onClick = onOpenExtendedOverride,
                            modifier = Modifier
                                .size(38.dp)
                                .tvFocusHighlight(19)
                        ) {
                            Icon(
                                Icons.Rounded.Tune,
                                contentDescription = stringResource(DesignR.string.opt_extended_override),
                                tint = ext.accentCyan,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(
                            onClick = { activeModal = OverrideModal.ConfirmReset },
                            modifier = Modifier
                                .size(38.dp)
                                .tvFocusHighlight(19)
                        ) {
                            Icon(
                                Icons.Rounded.RestartAlt,
                                contentDescription = stringResource(DesignR.string.reset_override_settings),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                )
            }
        ) { padding ->
            if (!loaded) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                ) {
                    CircularProgressIndicator(color = ext.accentCyan)
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // 1. General Overrides Group
                    val httpTitle = stringResource(DesignR.string.http_port)
                    val socksTitle = stringResource(DesignR.string.socks_port)
                    val redirectTitle = stringResource(DesignR.string.redirect_port)
                    val tproxyTitle = stringResource(DesignR.string.tproxy_port)
                    val mixedTitle = stringResource(DesignR.string.mixed_port)
                    val authTitle = stringResource(DesignR.string.authentication)
                    val allowLanTitle = stringResource(DesignR.string.allow_lan)
                    val ipv6Title = stringResource(DesignR.string.ipv6)
                    val bindAddrTitle = stringResource(DesignR.string.bind_address)
                    val extCtrlTitle = stringResource(DesignR.string.external_controller)
                    val extCtrlTlsTitle = stringResource(DesignR.string.external_controller_tls)
                    val allowOriginsTitle = stringResource(DesignR.string.allow_origins)
                    val allowPrivNetTitle = stringResource(DesignR.string.allow_private_network)
                    val secretTitle = stringResource(DesignR.string.secret)
                    val modeTitle = stringResource(DesignR.string.mode)
                    val logLevelTitle = stringResource(DesignR.string.log_level)
                    val hostsTitle = stringResource(DesignR.string.hosts)

                    HudPreferenceGroup(title = stringResource(DesignR.string.general)) {
                        HudPreferenceRow(
                            icon = Icons.Rounded.Http,
                            title = httpTitle,
                            subtitle = formatPortSummary(config.httpPort),
                            showDivider = true,
                            onClick = { openPortEditor(httpTitle, config.httpPort) { httpPort = it } },
                            modifier = Modifier.focusRequester(firstFocus)
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.SwapHoriz,
                            title = socksTitle,
                            subtitle = formatPortSummary(config.socksPort),
                            showDivider = true,
                            onClick = { openPortEditor(socksTitle, config.socksPort) { socksPort = it } }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.TurnRight,
                            title = redirectTitle,
                            subtitle = formatPortSummary(config.redirectPort),
                            showDivider = true,
                            onClick = { openPortEditor(redirectTitle, config.redirectPort) { redirectPort = it } }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.CallSplit,
                            title = tproxyTitle,
                            subtitle = formatPortSummary(config.tproxyPort),
                            showDivider = true,
                            onClick = { openPortEditor(tproxyTitle, config.tproxyPort) { tproxyPort = it } }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Hub,
                            title = mixedTitle,
                            subtitle = formatPortSummary(config.mixedPort),
                            showDivider = true,
                            onClick = { openPortEditor(mixedTitle, config.mixedPort) { mixedPort = it } }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Key,
                            title = authTitle,
                            subtitle = formatStringListSummary(config.authentication),
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.StringList(
                                    title = authTitle,
                                    initial = config.authentication,
                                    hint = "user:pass",
                                    onSave = { list -> onMutate { it.authentication = list } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Lan,
                            title = allowLanTitle,
                            subtitle = formatTriStateBoolSummary(config.allowLan),
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.Choice(
                                    title = allowLanTitle,
                                    options = triBoolOptions,
                                    selected = config.allowLan,
                                    onSelect = { v -> onMutate { it.allowLan = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Language,
                            title = ipv6Title,
                            subtitle = formatTriStateBoolSummary(config.ipv6),
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.Choice(
                                    title = ipv6Title,
                                    options = triBoolOptions,
                                    selected = config.ipv6,
                                    onSelect = { v -> onMutate { it.ipv6 = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.SettingsEthernet,
                            title = bindAddrTitle,
                            subtitle = formatNullableStringSummary(config.bindAddress, DesignR.string.default_),
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.NullableText(
                                    title = bindAddrTitle,
                                    initial = config.bindAddress,
                                    placeholder = "*",
                                    onSave = { v -> onMutate { it.bindAddress = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Api,
                            title = extCtrlTitle,
                            subtitle = formatNullableStringSummary(config.externalController, DesignR.string.default_),
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.NullableText(
                                    title = extCtrlTitle,
                                    initial = config.externalController,
                                    placeholder = "127.0.0.1:9090",
                                    onSave = { v -> onMutate { it.externalController = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Lock,
                            title = extCtrlTlsTitle,
                            subtitle = formatNullableStringSummary(config.externalControllerTLS, DesignR.string.default_),
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.NullableText(
                                    title = extCtrlTlsTitle,
                                    initial = config.externalControllerTLS,
                                    placeholder = "127.0.0.1:9443",
                                    onSave = { v -> onMutate { it.externalControllerTLS = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Public,
                            title = allowOriginsTitle,
                            subtitle = formatStringListSummary(config.externalControllerCors.allowOrigins),
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.StringList(
                                    title = allowOriginsTitle,
                                    initial = config.externalControllerCors.allowOrigins,
                                    hint = "*",
                                    onSave = { list -> onMutate { it.externalControllerCors.allowOrigins = list } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Security,
                            title = allowPrivNetTitle,
                            subtitle = formatTriStateBoolSummary(config.externalControllerCors.allowPrivateNetwork),
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.Choice(
                                    title = allowPrivNetTitle,
                                    options = triBoolOptions,
                                    selected = config.externalControllerCors.allowPrivateNetwork,
                                    onSelect = { v -> onMutate { it.externalControllerCors.allowPrivateNetwork = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Password,
                            title = secretTitle,
                            subtitle = formatNullableStringSummary(config.secret, DesignR.string.default_),
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.NullableText(
                                    title = secretTitle,
                                    initial = config.secret,
                                    placeholder = dontModifyLabel,
                                    onSave = { v -> onMutate { it.secret = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Tune,
                            title = modeTitle,
                            subtitle = modeOptions.firstOrNull { it.first == config.mode }?.second ?: dontModifyLabel,
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.Choice(
                                    title = modeTitle,
                                    options = modeOptions,
                                    selected = config.mode,
                                    onSelect = { v -> onMutate { it.mode = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.ReceiptLong,
                            title = logLevelTitle,
                            subtitle = logLevelOptions.firstOrNull { it.first == config.logLevel }?.second ?: dontModifyLabel,
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.Choice(
                                    title = logLevelTitle,
                                    options = logLevelOptions,
                                    selected = config.logLevel,
                                    onSelect = { v -> onMutate { it.logLevel = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Dns,
                            title = hostsTitle,
                            subtitle = formatStringMapSummary(config.hosts),
                            showDivider = false,
                            onClick = {
                                activeModal = OverrideModal.StringMap(
                                    title = hostsTitle,
                                    initial = config.hosts,
                                    onSave = { map -> onMutate { it.hosts = map } }
                                )
                            }
                        )
                    }

                    // 2. DNS Overrides Group
                    val strategyTitle = stringResource(DesignR.string.strategy)
                    val preferH3Title = stringResource(DesignR.string.prefer_h3)
                    val listenTitle = stringResource(DesignR.string.listen)
                    val appendSysDnsTitle = stringResource(DesignR.string.append_system_dns)
                    val useHostsTitle = stringResource(DesignR.string.use_hosts)
                    val enhancedModeTitle = stringResource(DesignR.string.enhanced_mode)
                    val nameServerTitle = stringResource(DesignR.string.name_server)
                    val fallbackTitle = stringResource(DesignR.string.fallback)
                    val defaultNsTitle = stringResource(DesignR.string.default_name_server)
                    val fakeIpFilterTitle = stringResource(DesignR.string.fakeip_filter)
                    val fakeIpModeTitle = stringResource(DesignR.string.fakeip_filter_mode)
                    val geoIpFallbackTitle = stringResource(DesignR.string.geoip_fallback)
                    val geoIpCodeTitle = stringResource(DesignR.string.geoip_fallback_code)
                    val domainFallbackTitle = stringResource(DesignR.string.domain_fallback)
                    val ipcidrFallbackTitle = stringResource(DesignR.string.ipcidr_fallback)
                    val nsPolicyTitle = stringResource(DesignR.string.name_server_policy)

                    HudPreferenceGroup(title = stringResource(DesignR.string.dns)) {
                        HudPreferenceRow(
                            icon = Icons.Rounded.Dns,
                            title = strategyTitle,
                            subtitle = dnsStrategyOptions.firstOrNull { it.first == config.dns.enable }?.second ?: dontModifyLabel,
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.Choice(
                                    title = strategyTitle,
                                    options = dnsStrategyOptions,
                                    selected = config.dns.enable,
                                    onSelect = { v -> onMutate { it.dns.enable = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Bolt,
                            title = preferH3Title,
                            subtitle = formatTriStateBoolSummary(config.dns.preferH3),
                            enabled = dnsSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.Choice(
                                    title = preferH3Title,
                                    options = triBoolOptions,
                                    selected = config.dns.preferH3,
                                    onSelect = { v -> onMutate { it.dns.preferH3 = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Hearing,
                            title = listenTitle,
                            subtitle = formatNullableStringSummary(config.dns.listen, DesignR.string.disabled),
                            enabled = dnsSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.NullableText(
                                    title = listenTitle,
                                    initial = config.dns.listen,
                                    placeholder = "0.0.0.0:1053",
                                    onSave = { v -> onMutate { it.dns.listen = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.SettingsSystemDaydream,
                            title = appendSysDnsTitle,
                            subtitle = formatTriStateBoolSummary(config.app.appendSystemDns),
                            enabled = dnsSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.Choice(
                                    title = appendSysDnsTitle,
                                    options = triBoolOptions,
                                    selected = config.app.appendSystemDns,
                                    onSelect = { v -> onMutate { it.app.appendSystemDns = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Language,
                            title = ipv6Title,
                            subtitle = formatTriStateBoolSummary(config.dns.ipv6),
                            enabled = dnsSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.Choice(
                                    title = ipv6Title,
                                    options = triBoolOptions,
                                    selected = config.dns.ipv6,
                                    onSelect = { v -> onMutate { it.dns.ipv6 = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.FactCheck,
                            title = useHostsTitle,
                            subtitle = formatTriStateBoolSummary(config.dns.useHosts),
                            enabled = dnsSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.Choice(
                                    title = useHostsTitle,
                                    options = triBoolOptions,
                                    selected = config.dns.useHosts,
                                    onSelect = { v -> onMutate { it.dns.useHosts = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.AutoFixHigh,
                            title = enhancedModeTitle,
                            subtitle = enhancedModeOptions.firstOrNull { it.first == config.dns.enhancedMode }?.second ?: dontModifyLabel,
                            enabled = dnsSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.Choice(
                                    title = enhancedModeTitle,
                                    options = enhancedModeOptions,
                                    selected = config.dns.enhancedMode,
                                    onSelect = { v -> onMutate { it.dns.enhancedMode = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Storage,
                            title = nameServerTitle,
                            subtitle = formatStringListSummary(config.dns.nameServer),
                            enabled = dnsSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.StringList(
                                    title = nameServerTitle,
                                    initial = config.dns.nameServer,
                                    hint = "https://dns.alidns.com/dns-query",
                                    onSave = { list -> onMutate { it.dns.nameServer = list } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Restore,
                            title = fallbackTitle,
                            subtitle = formatStringListSummary(config.dns.fallback),
                            enabled = dnsSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.StringList(
                                    title = fallbackTitle,
                                    initial = config.dns.fallback,
                                    hint = "tls://1.1.1.1:853",
                                    onSave = { list -> onMutate { it.dns.fallback = list } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Router,
                            title = defaultNsTitle,
                            subtitle = formatStringListSummary(config.dns.defaultServer),
                            enabled = dnsSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.StringList(
                                    title = defaultNsTitle,
                                    initial = config.dns.defaultServer,
                                    hint = "223.5.5.5",
                                    onSave = { list -> onMutate { it.dns.defaultServer = list } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.FilterAlt,
                            title = fakeIpFilterTitle,
                            subtitle = formatStringListSummary(config.dns.fakeIpFilter),
                            enabled = dnsSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.StringList(
                                    title = fakeIpFilterTitle,
                                    initial = config.dns.fakeIpFilter,
                                    hint = "*.lan",
                                    onSave = { list -> onMutate { it.dns.fakeIpFilter = list } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.RuleFolder,
                            title = fakeIpModeTitle,
                            subtitle = filterModeOptions.firstOrNull { it.first == config.dns.fakeIPFilterMode }?.second ?: dontModifyLabel,
                            enabled = dnsSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.Choice(
                                    title = fakeIpModeTitle,
                                    options = filterModeOptions,
                                    selected = config.dns.fakeIPFilterMode,
                                    onSelect = { v -> onMutate { it.dns.fakeIPFilterMode = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.TravelExplore,
                            title = geoIpFallbackTitle,
                            subtitle = formatTriStateBoolSummary(config.dns.fallbackFilter.geoIp),
                            enabled = dnsSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.Choice(
                                    title = geoIpFallbackTitle,
                                    options = triBoolOptions,
                                    selected = config.dns.fallbackFilter.geoIp,
                                    onSelect = { v -> onMutate { it.dns.fallbackFilter.geoIp = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Flag,
                            title = geoIpCodeTitle,
                            subtitle = formatNullableStringSummary(config.dns.fallbackFilter.geoIpCode, DesignR.string.raw_cn),
                            enabled = dnsSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.NullableText(
                                    title = geoIpCodeTitle,
                                    initial = config.dns.fallbackFilter.geoIpCode,
                                    placeholder = "CN",
                                    onSave = { v -> onMutate { it.dns.fallbackFilter.geoIpCode = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Domain,
                            title = domainFallbackTitle,
                            subtitle = formatStringListSummary(config.dns.fallbackFilter.domain),
                            enabled = dnsSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.StringList(
                                    title = domainFallbackTitle,
                                    initial = config.dns.fallbackFilter.domain,
                                    hint = "+.google.com",
                                    onSave = { list -> onMutate { it.dns.fallbackFilter.domain = list } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.AccountTree,
                            title = ipcidrFallbackTitle,
                            subtitle = formatStringListSummary(config.dns.fallbackFilter.ipcidr),
                            enabled = dnsSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = OverrideModal.StringList(
                                    title = ipcidrFallbackTitle,
                                    initial = config.dns.fallbackFilter.ipcidr,
                                    hint = "240.0.0.0/4",
                                    onSave = { list -> onMutate { it.dns.fallbackFilter.ipcidr = list } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Policy,
                            title = nsPolicyTitle,
                            subtitle = formatStringMapSummary(config.dns.nameserverPolicy),
                            enabled = dnsSubEnabled,
                            showDivider = false,
                            onClick = {
                                activeModal = OverrideModal.StringMap(
                                    title = nsPolicyTitle,
                                    initial = config.dns.nameserverPolicy,
                                    onSave = { map -> onMutate { it.dns.nameserverPolicy = map } }
                                )
                            }
                        )
                    }

                    Spacer(Modifier.height(16.dp))
                }
            }
        }

        when (val modal = activeModal) {
            is OverrideModal.Choice<*> -> {
                @Suppress("UNCHECKED_CAST")
                val typed = modal as OverrideModal.Choice<Any?>
                HudOverrideChoiceDialog(
                    title = typed.title,
                    options = typed.options,
                    selected = typed.selected,
                    onSelect = typed.onSelect,
                    onDismiss = { activeModal = null }
                )
            }
            is OverrideModal.NullableText -> {
                HudOverrideNullableTextDialog(
                    title = modal.title,
                    initialValue = modal.initial,
                    placeholder = modal.placeholder,
                    isPort = modal.isPort,
                    onConfirm = modal.onSave,
                    onDismiss = { activeModal = null }
                )
            }
            is OverrideModal.StringList -> {
                HudOverrideStringListDialog(
                    title = modal.title,
                    initialList = modal.initial,
                    itemHint = modal.hint,
                    onConfirm = modal.onSave,
                    onDismiss = { activeModal = null }
                )
            }
            is OverrideModal.StringMap -> {
                HudOverrideStringMapDialog(
                    title = modal.title,
                    initialMap = modal.initial,
                    onConfirm = modal.onSave,
                    onDismiss = { activeModal = null }
                )
            }
            OverrideModal.ConfirmReset -> {
                HudOverrideResetConfirmDialog(
                    onConfirm = onResetPage,
                    onDismiss = { activeModal = null }
                )
            }
            null -> Unit
        }
    }
}
