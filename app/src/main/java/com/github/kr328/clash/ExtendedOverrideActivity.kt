package com.github.kr328.clash

import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.kr328.clash.core.model.ExtendedOverride
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.CmfaTheme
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
    private var yamlError by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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
        }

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
                    yamlError = yamlError,
                    onBack = { finish() },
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
                                Toast.makeText(this@ExtendedOverrideActivity, "YAML syntax valid!", Toast.LENGTH_SHORT).show()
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
                            )
                            runCatching {
                                withClash { patchExtendedOverride(payload) }
                                Toast.makeText(this@ExtendedOverrideActivity, "Saved & applied!", Toast.LENGTH_SHORT).show()
                                finish()
                            }.onFailure {
                                Toast.makeText(this@ExtendedOverrideActivity, "Save failed: ${it.message}", Toast.LENGTH_LONG).show()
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
                            yamlError = null
                            Toast.makeText(this@ExtendedOverrideActivity, "Extended overrides cleared", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }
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
    yamlError: String?,
    onBack: () -> Unit,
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
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                title = { Text("Preprocessing / 增强覆写", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = onReset) {
                        Icon(Icons.Rounded.RestartAlt, contentDescription = "Reset")
                    }
                    IconButton(onClick = onSave) {
                        Icon(Icons.Rounded.Check, contentDescription = "Save")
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
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Enable Global Preprocessing",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Non-destructive rule injection, DNS templates, regex node filtering & YAML merge",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Switch(checked = enabled, onCheckedChange = onEnabledChange)
                }
            }

            OutlinedTextField(
                value = userAgent,
                onValueChange = onUserAgentChange,
                label = { Text("Subscription User-Agent Override / 订阅拉取 UA") },
                placeholder = { Text("e.g. clash-verge/v2.0.0 or mihomo/1.19") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            // DNS Template Presets
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("DNS Template Preset / DNS 模板", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "" to "Keep Profile",
                        "china_doh" to "China DoH",
                        "privacy_dot" to "Privacy DoT",
                    ).forEach { (key, label) ->
                        FilterChip(
                            selected = dnsTemplate == key,
                            onClick = { onDnsTemplateChange(key) },
                            label = { Text(label) }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Prefer Binary .mrs / memconservative", style = MaterialTheme.typography.titleSmall)
                    Text("Reduces RAM spikes when loading GeoSite/rulesets", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = preferMrs, onCheckedChange = onPreferMrsChange)
            }

            HorizontalDivider()

            Text("Regex Node Filter / 正则过滤节点", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(
                value = includeRegex,
                onValueChange = onIncludeRegexChange,
                label = { Text("Include Regex (Keep matching) / 仅保留匹配节点") },
                placeholder = { Text("e.g. HK|JP|SG|US|TW") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = excludeRegex,
                onValueChange = onExcludeRegexChange,
                label = { Text("Exclude Regex (Drop matching) / 排除匹配节点") },
                placeholder = { Text("e.g. 到期|剩余|官网|过期|倍率5") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            HorizontalDivider()

            OutlinedTextField(
                value = prependRulesText,
                onValueChange = onPrependRulesChange,
                label = { Text("Prepend Rules (1 per line) / 前置自定义分流规则") },
                placeholder = { Text("DOMAIN-SUFFIX,example.com,DIRECT\nIP-CIDR,192.168.0.0/16,DIRECT,no-resolve") },
                minLines = 3,
                maxLines = 8,
                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = appendRulesText,
                onValueChange = onAppendRulesChange,
                label = { Text("Append Rules (before MATCH) / 后置分流规则") },
                placeholder = { Text("DOMAIN-KEYWORD,openai,PROXY") },
                minLines = 2,
                maxLines = 6,
                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth()
            )

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Merge YAML Fragment / 深度合并 YAML", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = onValidateMergeYaml) {
                    Icon(Icons.Rounded.CheckCircleOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Validate")
                }
            }

            OutlinedTextField(
                value = mergeYaml,
                onValueChange = onMergeYamlChange,
                placeholder = { Text("sniffer:\n  enable: true\nhosts:\n  my.lan: 192.168.1.10") },
                minLines = 5,
                maxLines = 14,
                isError = yamlError != null,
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

            Button(
                onClick = onSave,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.Save, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Save & Apply Preprocessing / 保存并生效")
            }
        }
    }
}
