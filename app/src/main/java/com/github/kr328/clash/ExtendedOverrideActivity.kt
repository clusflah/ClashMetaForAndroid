package com.github.kr328.clash

import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.FactCheck
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.kr328.clash.ai.AiConfigChatEngine
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.model.ExtendedOverride
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.launch

class ExtendedOverrideActivity : BaseComposeActivity() {

    private var enabled by mutableStateOf(false)
    private var userAgent by mutableStateOf("")
    private var dnsTemplate by mutableStateOf("")
    private var preferMrs by mutableStateOf(false)
    private var includeRegex by mutableStateOf("")
    private var excludeRegex by mutableStateOf("")
    private var prependRulesText by mutableStateOf("")
    private var appendRulesText by mutableStateOf("")
    private var mergeYaml by mutableStateOf("")
    private var quickRules by mutableStateOf<List<String>>(emptyList())
    private var yamlError by mutableStateOf<String?>(null)
    private var showQuickRulesManager by mutableStateOf(false)
    private var quickRuleSeed by mutableStateOf<QuickRuleSeed?>(null)
    private var launchedAiChat = false

    private fun reloadExtendedFromCore() {
        launch {
            val current = runCatching { withClash { queryExtendedOverride() } }
                .getOrDefault(ExtendedOverride())
            enabled = current.enabled
            userAgent = current.subscriptionUserAgent
            dnsTemplate = current.dnsTemplate
            preferMrs = current.preferMrsBinary
            includeRegex = current.proxyIncludeRegex
            excludeRegex = current.proxyExcludeRegex
            prependRulesText = current.prependRules.joinToString("\n")
            appendRulesText = current.appendRules.joinToString("\n")
            mergeYaml = current.mergeYaml
            quickRules = current.quickRules
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        reloadExtendedFromCore()

        setContent {
            CmfaTheme {
                ExtendedOverrideScreen(
                    enabled = enabled,
                    userAgent = userAgent,
                    dnsTemplate = dnsTemplate,
                    preferMrs = preferMrs,
                    includeRegex = includeRegex,
                    excludeRegex = excludeRegex,
                    prependRulesText = prependRulesText,
                    appendRulesText = appendRulesText,
                    mergeYaml = mergeYaml,
                    quickRulesCount = quickRules.size,
                    yamlError = yamlError,
                    onBack = { finish() },
                    onOpenAiChat = {
                        launchedAiChat = true
                        startActivity(
                            AiDiagnosticsActivity::class.intent.putExtra(
                                AiConfigChatEngine.EXTRA_INITIAL_TAB,
                                AiConfigChatEngine.TAB_CHAT
                            )
                        )
                    },
                    onOpenRules = { startActivity(RulesActivity::class.intent) },
                    onOpenQuickRules = { showQuickRulesManager = true },
                    onEnabledChange = { enabled = it },
                    onUserAgentChange = { userAgent = it },
                    onDnsTemplateChange = { dnsTemplate = it },
                    onPreferMrsChange = { preferMrs = it },
                    onIncludeRegexChange = { includeRegex = it },
                    onExcludeRegexChange = { excludeRegex = it },
                    onPrependRulesChange = { prependRulesText = it },
                    onAppendRulesChange = { appendRulesText = it },
                    onMergeYamlChange = {
                        mergeYaml = it
                        yamlError = null
                    },
                    onValidateMergeYaml = {
                        launch {
                            val err = if (mergeYaml.isBlank()) "" else {
                                runCatching { withClash { validateYaml(mergeYaml) } }
                                    .getOrElse { it.message ?: "Validation error" }
                            }
                            yamlError = err.takeIf { it.isNotBlank() }
                            if (yamlError == null) {
                                Toast.makeText(
                                    this@ExtendedOverrideActivity,
                                    DesignR.string.opt_yaml_valid,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    },
                    onSave = {
                        launch {
                            if (mergeYaml.isNotBlank()) {
                                val err = runCatching { withClash { validateYaml(mergeYaml) } }.getOrDefault("")
                                if (err.isNotBlank()) {
                                    yamlError = err
                                    return@launch
                                }
                            }
                            val payload = ExtendedOverride(
                                enabled = enabled,
                                subscriptionUserAgent = userAgent.trim(),
                                prependRules = prependRulesText.lines().map { it.trim() }.filter { it.isNotEmpty() },
                                appendRules = appendRulesText.lines().map { it.trim() }.filter { it.isNotEmpty() },
                                proxyIncludeRegex = includeRegex.trim(),
                                proxyExcludeRegex = excludeRegex.trim(),
                                preferMrsBinary = preferMrs,
                                dnsTemplate = dnsTemplate,
                                mergeYaml = mergeYaml,
                                quickRules = quickRules,
                            )
                            runCatching {
                                withClash { patchExtendedOverride(payload) }
                                Toast.makeText(
                                    this@ExtendedOverrideActivity,
                                    DesignR.string.opt_ext_saved_toast,
                                    Toast.LENGTH_SHORT
                                ).show()
                                finish()
                            }.onFailure {
                                Toast.makeText(
                                    this@ExtendedOverrideActivity,
                                    getString(DesignR.string.opt_ext_save_failed, it.message ?: ""),
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    },
                    onReset = {
                        launch {
                            runCatching { withClash { clearExtendedOverride() } }
                            enabled = false
                            userAgent = ""
                            dnsTemplate = ""
                            preferMrs = false
                            includeRegex = ""
                            excludeRegex = ""
                            prependRulesText = ""
                            appendRulesText = ""
                            mergeYaml = ""
                            quickRules = emptyList()
                            yamlError = null
                            Toast.makeText(
                                this@ExtendedOverrideActivity,
                                DesignR.string.opt_ext_cleared_toast,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                )

                if (showQuickRulesManager) {
                    QuickRulesManageDialog(
                        rules = quickRules,
                        onAddNew = {
                            showQuickRulesManager = false
                            quickRuleSeed = QuickRuleSeed()
                        },
                        onDeleteRule = { line ->
                            launch {
                                val ok = QuickRuleStore.removeQuickRule(line)
                                if (ok) {
                                    quickRules = QuickRuleStore.loadQuickRules()
                                    Toast.makeText(
                                        this@ExtendedOverrideActivity,
                                        DesignR.string.opt_qr_deleted_toast,
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        },
                        onDismiss = { showQuickRulesManager = false }
                    )
                }

                quickRuleSeed?.let { seed ->
                    QuickRuleAddDialog(
                        seed = seed,
                        showJumpToRules = true,
                        onDismiss = { quickRuleSeed = null },
                        onRuleAdded = {
                            launch {
                                quickRules = QuickRuleStore.loadQuickRules()
                            }
                        }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (launchedAiChat) {
            launchedAiChat = false
            reloadExtendedFromCore()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExtendedOverrideScreen(
    enabled: Boolean,
    userAgent: String,
    dnsTemplate: String,
    preferMrs: Boolean,
    includeRegex: String,
    excludeRegex: String,
    prependRulesText: String,
    appendRulesText: String,
    mergeYaml: String,
    quickRulesCount: Int,
    yamlError: String?,
    onBack: () -> Unit,
    onOpenAiChat: () -> Unit,
    onOpenRules: () -> Unit,
    onOpenQuickRules: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onUserAgentChange: (String) -> Unit,
    onDnsTemplateChange: (String) -> Unit,
    onPreferMrsChange: (Boolean) -> Unit,
    onIncludeRegexChange: (String) -> Unit,
    onExcludeRegexChange: (String) -> Unit,
    onPrependRulesChange: (String) -> Unit,
    onAppendRulesChange: (String) -> Unit,
    onMergeYamlChange: (String) -> Unit,
    onValidateMergeYaml: () -> Unit,
    onSave: () -> Unit,
    onReset: () -> Unit,
) {
    val extColors = LocalCmfaColors.current
    val firstContentFocus = remember { FocusRequester() }

    HudBackground(active = enabled) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    modifier = Modifier.tvTopBarDownTarget(target = firstContentFocus),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent
                    ),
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
                        text = stringResource(DesignR.string.opt_extended_override),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                actions = {
                    IconButton(onClick = onOpenRules, modifier = Modifier.tvFocusHighlight(24)) {
                        Icon(
                            Icons.AutoMirrored.Rounded.FactCheck,
                            contentDescription = stringResource(DesignR.string.opt_rules_title),
                            tint = extColors.accentCyan
                        )
                    }
                    IconButton(onClick = onReset, modifier = Modifier.tvFocusHighlight(24)) {
                        Icon(
                            Icons.Rounded.RestartAlt,
                            contentDescription = stringResource(DesignR.string.opt_reset)
                        )
                    }
                    IconButton(onClick = onSave, modifier = Modifier.tvFocusHighlight(24)) {
                        Icon(
                            Icons.Rounded.Check,
                            contentDescription = stringResource(DesignR.string.opt_save)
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
            // Master switch card
            HudGlassSurface(
                cornerRadius = 14.dp,
                highlighted = enabled,
                elevated = true,
                showReticles = true,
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
                            text = stringResource(DesignR.string.opt_ext_enable_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(DesignR.string.opt_ext_enable_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = onEnabledChange,
                        modifier = Modifier
                            .focusRequester(firstContentFocus)
                            .tvFocusHighlight(16)
                    )
                }
            }

            // AI Privacy-Safe Config Chat Assistant Banner
            HudGlassSurface(
                cornerRadius = 14.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .tvFocusHighlight(14)
                    .bouncyClickable(pressedScale = 0.98f) { onOpenAiChat() }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 15.dp, vertical = 12.dp)
                ) {
                    HudIconBadge(icon = Icons.Rounded.AutoAwesome, tint = extColors.accentViolet)
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(DesignR.string.opt_ext_ai_chat_btn),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(DesignR.string.opt_ai_chat_welcome_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = extColors.accentViolet
                    )
                }
            }

            // Subscription & DNS card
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
                        text = stringResource(DesignR.string.opt_ext_basic_section),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    TvOutlinedTextField(
                        value = userAgent,
                        onValueChange = onUserAgentChange,
                        label = { Text(stringResource(DesignR.string.opt_ext_ua_label)) },
                        placeholder = { Text(stringResource(DesignR.string.opt_ext_ua_hint)) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(DesignR.string.opt_ext_dns_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                        ) {
                            listOf(
                                "" to stringResource(DesignR.string.opt_ext_dns_keep),
                                "china_doh" to stringResource(DesignR.string.opt_ext_dns_china),
                                "privacy_dot" to stringResource(DesignR.string.opt_ext_dns_privacy),
                            ).forEach { (key, label) ->
                                HudFilterPill(
                                    label = label,
                                    selected = dnsTemplate == key,
                                    onClick = { onDnsTemplateChange(key) },
                                    accentColor = extColors.accentCyan
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = extColors.cardBorder)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = stringResource(DesignR.string.opt_ext_mrs_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = stringResource(DesignR.string.opt_ext_mrs_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = preferMrs, onCheckedChange = onPreferMrsChange)
                    }
                }
            }

            // Regex node filter card
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = extColors.cardSurface),
                border = cmfaCardBorder(),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(DesignR.string.opt_ext_regex_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    TvOutlinedTextField(
                        value = includeRegex,
                        onValueChange = onIncludeRegexChange,
                        label = { Text(stringResource(DesignR.string.opt_ext_regex_include)) },
                        placeholder = { Text(stringResource(DesignR.string.opt_ext_regex_include_hint)) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    TvOutlinedTextField(
                        value = excludeRegex,
                        onValueChange = onExcludeRegexChange,
                        label = { Text(stringResource(DesignR.string.opt_ext_regex_exclude)) },
                        placeholder = { Text(stringResource(DesignR.string.opt_ext_regex_exclude_hint)) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Custom routing rules card
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = extColors.cardSurface),
                border = cmfaCardBorder(),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(DesignR.string.opt_ext_rules_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        HudFilterPill(
                            label = stringResource(DesignR.string.opt_qr_manage_title, quickRulesCount),
                            selected = quickRulesCount > 0,
                            leadingIcon = Icons.Rounded.AddModerator,
                            accentColor = extColors.accentCyan,
                            onClick = onOpenQuickRules
                        )
                    }
                    TvOutlinedTextField(
                        value = prependRulesText,
                        onValueChange = onPrependRulesChange,
                        label = { Text(stringResource(DesignR.string.opt_ext_rules_prepend)) },
                        placeholder = {
                            Text("DOMAIN-SUFFIX,example.com,DIRECT\nIP-CIDR,192.168.0.0/16,DIRECT,no-resolve")
                        },
                        minLines = 3,
                        maxLines = 8,
                        shape = RoundedCornerShape(12.dp),
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth()
                    )
                    TvOutlinedTextField(
                        value = appendRulesText,
                        onValueChange = onAppendRulesChange,
                        label = { Text(stringResource(DesignR.string.opt_ext_rules_append)) },
                        placeholder = { Text("DOMAIN-KEYWORD,openai,PROXY") },
                        minLines = 2,
                        maxLines = 6,
                        shape = RoundedCornerShape(12.dp),
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Merge YAML card
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = extColors.cardSurface),
                border = cmfaCardBorder(),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(DesignR.string.opt_ext_merge_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        val valInt = remember { MutableInteractionSource() }
                        FilledTonalButton(
                            onClick = onValidateMergeYaml,
                            interactionSource = valInt,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.pressScale(valInt, 0.94f)
                        ) {
                            Icon(
                                Icons.Rounded.CheckCircleOutline,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = stringResource(DesignR.string.opt_ext_validate),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    TvOutlinedTextField(
                        value = mergeYaml,
                        onValueChange = onMergeYamlChange,
                        placeholder = { Text("sniffer:\n  enable: true\nhosts:\n  my.lan: 192.168.1.10") },
                        minLines = 5,
                        maxLines = 14,
                        isError = yamlError != null,
                        shape = RoundedCornerShape(12.dp),
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth()
                    )

                    yamlError?.let { err ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = err,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            }

            val saveInt = remember { MutableInteractionSource() }
            Button(
                onClick = onSave,
                interactionSource = saveInt,
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(vertical = 14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .pressScale(saveInt, 0.97f)
            ) {
                Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(DesignR.string.opt_ext_save),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false
                )
            }

            Spacer(Modifier.height(12.dp))
        }
    }
    }
}
