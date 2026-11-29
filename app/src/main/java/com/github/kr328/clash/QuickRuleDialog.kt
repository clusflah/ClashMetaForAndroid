package com.github.kr328.clash

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.kr328.clash.core.model.ConnectionInfo
import com.github.kr328.clash.core.model.ExtendedOverride
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.HudComposeDialog
import com.github.kr328.clash.ui.HudModalPrimaryButton
import com.github.kr328.clash.ui.HudModalSecondaryButton
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.launch
import java.util.Locale

private val REGEX_IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
private val REGEX_LOG_TARGET = Regex("-->\\s*([^\\s]+)")
private val REGEX_LOG_PROCESS = Regex("\\(([a-zA-Z0-9_.-]+\\.[a-zA-Z0-9_.-]+)\\)")
private val REGEX_LOG_MATCH = Regex("match\\s+([A-Za-z0-9_-]+(?:\\([^)]*\\))?)")
private val REGEX_LOG_USING = Regex("using\\s+(.+)$")
private val REGEX_DNS_DOMAIN = Regex("\\[DNS\\][^\\n]*?([a-zA-Z0-9-]+(?:\\.[a-zA-Z0-9-]+)+)", RegexOption.IGNORE_CASE)

private val SECOND_LEVEL_TLDS = setOf(
    "co.uk", "org.uk", "ac.uk", "gov.uk",
    "com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn",
    "com.hk", "org.hk", "edu.hk",
    "com.tw", "org.tw", "edu.tw", "net.tw",
    "co.jp", "ne.jp", "or.jp", "ac.jp", "go.jp",
    "co.kr", "or.kr", "ne.kr",
    "com.au", "net.au", "org.au",
    "com.sg", "com.my", "com.br", "com.ar", "com.mx", "co.in", "co.nz", "co.za"
)

data class QuickRuleSeed(
    val host: String = "",
    val ip: String = "",
    val process: String = "",
    val currentRule: String = "",
    val currentOutbound: String = "",
    val rawLog: String = "",
) {
    val hasAnyTarget: Boolean
        get() = host.isNotBlank() || ip.isNotBlank() || process.isNotBlank()

    companion object {
        const val EXTRA_OPEN_ADD_RULE = "extra_open_add_rule"
        const val EXTRA_HOST = "extra_quick_rule_host"
        const val EXTRA_IP = "extra_quick_rule_ip"
        const val EXTRA_PROCESS = "extra_quick_rule_process"
        const val EXTRA_CURRENT_RULE = "extra_quick_rule_current_rule"
        const val EXTRA_CURRENT_OUTBOUND = "extra_quick_rule_current_outbound"

        fun fromConnection(conn: ConnectionInfo): QuickRuleSeed {
            val rawHost = conn.host.ifBlank { conn.sniffHost }.trim().lowercase(Locale.ROOT)
            val destIp = conn.destinationIP.trim()
            val (domainHost, resolvedIp) = when {
                rawHost.isNotBlank() && !isIpAddress(rawHost) -> rawHost to destIp
                rawHost.isNotBlank() && isIpAddress(rawHost) -> "" to stripIpBrackets(rawHost)
                else -> "" to stripIpBrackets(destIp)
            }
            val pkg = conn.packageKey.takeIf {
                it.isNotBlank() && it != "System / Unknown" && !it.contains(" ")
            }.orEmpty()
            return QuickRuleSeed(
                host = domainHost,
                ip = resolvedIp,
                process = pkg,
                currentRule = conn.displayRule,
                currentOutbound = conn.chains.reversed().joinToString(" → ").ifBlank { conn.outboundNode },
            )
        }

        fun fromIntent(intent: Intent?): QuickRuleSeed? {
            if (intent == null || !intent.getBooleanExtra(EXTRA_OPEN_ADD_RULE, false)) return null
            return QuickRuleSeed(
                host = intent.getStringExtra(EXTRA_HOST).orEmpty(),
                ip = intent.getStringExtra(EXTRA_IP).orEmpty(),
                process = intent.getStringExtra(EXTRA_PROCESS).orEmpty(),
                currentRule = intent.getStringExtra(EXTRA_CURRENT_RULE).orEmpty(),
                currentOutbound = intent.getStringExtra(EXTRA_CURRENT_OUTBOUND).orEmpty(),
            )
        }
    }
}

enum class QuickRuleType(val mihomoType: String, val labelRes: Int) {
    DOMAIN_SUFFIX("DOMAIN-SUFFIX", DesignR.string.opt_qr_type_suffix),
    DOMAIN("DOMAIN", DesignR.string.opt_qr_type_domain),
    DOMAIN_KEYWORD("DOMAIN-KEYWORD", DesignR.string.opt_qr_type_keyword),
    IP_CIDR("IP-CIDR", DesignR.string.opt_qr_type_ip),
    IP_CIDR6("IP-CIDR6", DesignR.string.opt_qr_type_ip6),
    PROCESS_NAME("PROCESS-NAME", DesignR.string.opt_qr_type_process),
}

fun extractQuickRuleSeedFromLog(rawMessage: String): QuickRuleSeed? {
    val msg = rawMessage.trim()
    if (msg.isBlank()) return null

    var host = ""
    var ip = ""

    val targetToken = REGEX_LOG_TARGET.find(msg)?.groupValues?.getOrNull(1).orEmpty()
    if (targetToken.isNotBlank()) {
        val cleaned = extractHostFromAddr(targetToken)
        if (cleaned.isNotBlank()) {
            if (isIpAddress(cleaned)) {
                ip = stripIpBrackets(cleaned)
            } else if (cleaned.contains(".")) {
                host = cleaned.lowercase(Locale.ROOT)
            }
        }
    }

    if (host.isBlank() && ip.isBlank()) {
        val dnsHost = REGEX_DNS_DOMAIN.find(msg)?.groupValues?.getOrNull(1).orEmpty()
        if (dnsHost.isNotBlank() && !isIpAddress(dnsHost)) {
            host = dnsHost.lowercase(Locale.ROOT)
        }
    }

    val process = REGEX_LOG_PROCESS.find(msg)?.groupValues?.getOrNull(1).orEmpty()
    if (host.isBlank() && ip.isBlank() && process.isBlank()) return null

    val currentRule = REGEX_LOG_MATCH.find(msg)?.groupValues?.getOrNull(1).orEmpty()
    val currentOutbound = REGEX_LOG_USING.find(msg)?.groupValues?.getOrNull(1).orEmpty().trim()

    return QuickRuleSeed(
        host = host,
        ip = ip,
        process = process,
        currentRule = currentRule,
        currentOutbound = currentOutbound,
        rawLog = msg,
    )
}

private fun extractHostFromAddr(addr: String): String {
    val s = addr.trim().trimEnd(',', ';', ')')
    if (s.startsWith("[")) {
        val end = s.indexOf(']')
        if (end > 1) return s.substring(1, end)
    }
    val colonCount = s.count { it == ':' }
    return when {
        colonCount == 1 -> s.substringBefore(':')
        colonCount > 1 -> s // bare IPv6
        else -> s
    }
}

private fun stripIpBrackets(raw: String): String = raw.trim().removePrefix("[").removeSuffix("]")

private fun isIpAddress(raw: String): Boolean {
    val clean = stripIpBrackets(raw)
    if (clean.isBlank()) return false
    return REGEX_IPV4.matches(clean) || clean.contains(":")
}

private fun isIpv6Address(raw: String): Boolean = stripIpBrackets(raw).contains(":")

private fun extractRootDomain(host: String): String {
    val clean = host.trim().trim('.').lowercase(Locale.ROOT)
    val parts = clean.split('.').filter { it.isNotBlank() }
    if (parts.size <= 2) return clean
    val lastTwo = "${parts[parts.size - 2]}.${parts.last()}"
    return if (lastTwo in SECOND_LEVEL_TLDS && parts.size >= 3) {
        parts.takeLast(3).joinToString(".")
    } else {
        lastTwo
    }
}

private fun extractDomainKeyword(host: String): String {
    val root = extractRootDomain(host)
    return root.substringBefore('.').ifBlank { root }
}

private fun formatDefaultPayload(type: QuickRuleType, seed: QuickRuleSeed): String = when (type) {
    QuickRuleType.DOMAIN_SUFFIX -> if (seed.host.isNotBlank()) extractRootDomain(seed.host) else ""
    QuickRuleType.DOMAIN -> seed.host
    QuickRuleType.DOMAIN_KEYWORD -> if (seed.host.isNotBlank()) extractDomainKeyword(seed.host) else ""
    QuickRuleType.IP_CIDR -> {
        val ip = stripIpBrackets(seed.ip)
        when {
            ip.isBlank() || ip.contains(":") -> ""
            ip.contains("/") -> ip
            else -> "$ip/32"
        }
    }
    QuickRuleType.IP_CIDR6 -> {
        val ip = stripIpBrackets(seed.ip)
        when {
            ip.isBlank() || !ip.contains(":") -> ""
            ip.contains("/") -> ip
            else -> "$ip/128"
        }
    }
    QuickRuleType.PROCESS_NAME -> seed.process
}

private fun defaultRuleTypeForSeed(seed: QuickRuleSeed): QuickRuleType = when {
    seed.host.isNotBlank() -> QuickRuleType.DOMAIN_SUFFIX
    seed.ip.isNotBlank() -> if (isIpv6Address(seed.ip)) QuickRuleType.IP_CIDR6 else QuickRuleType.IP_CIDR
    seed.process.isNotBlank() -> QuickRuleType.PROCESS_NAME
    else -> QuickRuleType.DOMAIN_SUFFIX
}

object QuickRuleStore {
    suspend fun loadQuickRules(): List<String> {
        return runCatching {
            withClash { queryExtendedOverride() }.quickRules
        }.getOrDefault(emptyList())
    }

    suspend fun loadAvailableTargets(): List<String> {
        val groups = runCatching {
            withClash { queryProxyGroupNames(false) }
        }.getOrDefault(emptyList())
        return buildList {
            add("DIRECT")
            add("REJECT")
            groups.forEach { g ->
                val clean = g.trim()
                if (clean.isNotBlank() && clean !in this && !clean.equals("GLOBAL", ignoreCase = true)) {
                    add(clean)
                }
            }
        }
    }

    suspend fun addQuickRule(ruleLine: String): Boolean {
        val clean = ruleLine.trim()
        if (clean.isBlank()) return false
        return runCatching {
            val current = withClash { queryExtendedOverride() }
            val updatedList = buildList {
                add(clean)
                current.quickRules.forEach { existing ->
                    if (!existing.trim().equals(clean, ignoreCase = true)) {
                        add(existing.trim())
                    }
                }
            }
            val updated = current.copy(quickRules = updatedList)
            withClash { patchExtendedOverride(updated) }
            true
        }.getOrDefault(false)
    }

    suspend fun removeQuickRule(ruleLine: String): Boolean {
        val target = ruleLine.trim()
        return runCatching {
            val current = withClash { queryExtendedOverride() }
            val updatedList = current.quickRules.filterNot { it.trim().equals(target, ignoreCase = true) }
            val updated = current.copy(quickRules = updatedList)
            withClash { patchExtendedOverride(updated) }
            true
        }.getOrDefault(false)
    }

    fun openRulesActivity(context: Context, seed: QuickRuleSeed? = null) {
        val intent = Intent(context, RulesActivity::class.java)
        if (seed != null) {
            intent.putExtra(QuickRuleSeed.EXTRA_OPEN_ADD_RULE, true)
            intent.putExtra(QuickRuleSeed.EXTRA_HOST, seed.host)
            intent.putExtra(QuickRuleSeed.EXTRA_IP, seed.ip)
            intent.putExtra(QuickRuleSeed.EXTRA_PROCESS, seed.process)
            intent.putExtra(QuickRuleSeed.EXTRA_CURRENT_RULE, seed.currentRule)
            intent.putExtra(QuickRuleSeed.EXTRA_CURRENT_OUTBOUND, seed.currentOutbound)
        }
        context.startActivity(intent)
    }
}

@Composable
fun QuickRuleAddDialog(
    seed: QuickRuleSeed,
    showJumpToRules: Boolean = true,
    onCopyRawLog: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    onRuleAdded: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent
    val scope = rememberCoroutineScope()

    val availableTypes = remember(seed) {
        buildList {
            add(QuickRuleType.DOMAIN_SUFFIX)
            add(QuickRuleType.DOMAIN)
            add(QuickRuleType.DOMAIN_KEYWORD)
            if (seed.ip.isNotBlank() && isIpv6Address(seed.ip)) {
                add(QuickRuleType.IP_CIDR6)
                add(QuickRuleType.IP_CIDR)
            } else {
                add(QuickRuleType.IP_CIDR)
                if (seed.ip.isBlank()) add(QuickRuleType.IP_CIDR6)
            }
            add(QuickRuleType.PROCESS_NAME)
        }
    }

    var selectedType by remember(seed) { mutableStateOf(defaultRuleTypeForSeed(seed)) }
    var payload by remember(seed) { mutableStateOf(formatDefaultPayload(selectedType, seed)) }
    var noResolve by remember(seed) { mutableStateOf(true) }
    var targets by remember { mutableStateOf(listOf("DIRECT", "REJECT")) }
    var selectedTarget by remember { mutableStateOf("DIRECT") }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val loaded = QuickRuleStore.loadAvailableTargets()
        targets = loaded
        // Smart default target: if currently DIRECT, default to first proxy group; else DIRECT
        val firstProxyGroup = loaded.firstOrNull { it != "DIRECT" && it != "REJECT" }
        val currentlyDirect = seed.currentOutbound.contains("DIRECT", ignoreCase = true)
        selectedTarget = when {
            currentlyDirect && firstProxyGroup != null -> firstProxyGroup
            else -> "DIRECT"
        }
    }

    val isIpRule = selectedType == QuickRuleType.IP_CIDR || selectedType == QuickRuleType.IP_CIDR6
    val cleanedPayload = payload.trim()
    val effectivePayload = when {
        cleanedPayload.isBlank() -> ""
        selectedType == QuickRuleType.IP_CIDR && !cleanedPayload.contains("/") && REGEX_IPV4.matches(cleanedPayload) -> "$cleanedPayload/32"
        selectedType == QuickRuleType.IP_CIDR6 && !cleanedPayload.contains("/") && cleanedPayload.contains(":") -> "$cleanedPayload/128"
        else -> cleanedPayload
    }
    val previewRule = buildString {
        if (effectivePayload.isNotBlank() && selectedTarget.isNotBlank()) {
            append(selectedType.mihomoType)
            append(',')
            append(effectivePayload)
            append(',')
            append(selectedTarget)
            if (isIpRule && noResolve) {
                append(",no-resolve")
            }
        }
    }

    HudComposeDialog(onDismissRequest = onDismiss, accentColor = accent) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            // Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AddModerator,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = stringResource(DesignR.string.opt_qr_dialog_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(30.dp).tvFocusHighlight(15)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // Source context summary (current rule / outbound)
            if (seed.currentRule.isNotBlank() || seed.currentOutbound.isNotBlank()) {
                val shape = RoundedCornerShape(10.dp)
                Column(
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(ext.recessedSurface.copy(alpha = 0.85f))
                        .border(0.7.dp, ext.cardBorder, shape)
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    if (seed.currentRule.isNotBlank()) {
                        Text(
                            text = "${stringResource(DesignR.string.opt_qr_current_match)}: ${seed.currentRule}",
                            style = HudMonoTextStyle.copy(fontSize = 10.5.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (seed.currentOutbound.isNotBlank()) {
                        Text(
                            text = "${stringResource(DesignR.string.opt_qr_current_outbound)}: ${seed.currentOutbound}",
                            style = HudMonoTextStyle.copy(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold),
                            color = ext.accentViolet,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Rule Type selector
            Text(
                text = stringResource(DesignR.string.opt_qr_rule_type),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
            ) {
                availableTypes.forEach { type ->
                    HudFilterPill(
                        label = stringResource(type.labelRes),
                        selected = selectedType == type,
                        onClick = {
                            selectedType = type
                            val suggested = formatDefaultPayload(type, seed)
                            if (suggested.isNotBlank()) {
                                payload = suggested
                            }
                        },
                        accentColor = accent,
                    )
                }
            }

            // Payload input
            OutlinedTextField(
                value = payload,
                onValueChange = { payload = it },
                singleLine = true,
                label = { Text(stringResource(DesignR.string.opt_qr_payload_label)) },
                placeholder = { Text(selectedType.mihomoType) },
                textStyle = HudMonoTextStyle.copy(fontSize = 12.5.sp),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            )

            // no-resolve option for IP-CIDR
            if (isIpRule) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(DesignR.string.opt_qr_no_resolve),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Switch(
                        checked = noResolve,
                        onCheckedChange = { noResolve = it },
                    )
                }
            }

            // Target Policy selector
            Text(
                text = stringResource(DesignR.string.opt_qr_target_policy),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
            ) {
                targets.forEach { target ->
                    val pillColor = when (target) {
                        "DIRECT" -> ext.success
                        "REJECT" -> ext.danger
                        else -> ext.accentViolet
                    }
                    HudFilterPill(
                        label = target,
                        selected = selectedTarget == target,
                        onClick = { selectedTarget = target },
                        accentColor = pillColor,
                    )
                }
            }

            // Live Rule Preview
            if (previewRule.isNotBlank()) {
                val previewShape = RoundedCornerShape(9.dp)
                Column(
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(previewShape)
                        .background(accent.copy(alpha = if (ext.isDark) 0.12f else 0.08f))
                        .border(BorderStroke(0.8.dp, accent.copy(alpha = 0.40f)), previewShape)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = stringResource(DesignR.string.opt_qr_preview_label),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = accent,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = previewRule,
                        style = HudMonoTextStyle.copy(fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Optional secondary row: Copy log / Jump to Rules screen
            if (onCopyRawLog != null || showJumpToRules) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (onCopyRawLog != null) {
                        HudModalSecondaryButton(
                            text = stringResource(DesignR.string.opt_qr_copy_log),
                            icon = Icons.Rounded.ContentCopy,
                            onClick = {
                                onCopyRawLog()
                                onDismiss()
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (showJumpToRules) {
                        HudModalSecondaryButton(
                            text = stringResource(DesignR.string.opt_qr_open_in_rules),
                            icon = Icons.AutoMirrored.Rounded.OpenInNew,
                            tint = accent,
                            onClick = {
                                onDismiss()
                                QuickRuleStore.openRulesActivity(context, seed)
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Primary Confirm / Cancel Row
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.cancel),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                HudModalPrimaryButton(
                    text = if (saving) {
                        stringResource(DesignR.string.opt_qr_saving)
                    } else {
                        stringResource(DesignR.string.opt_qr_btn_add_apply)
                    },
                    icon = Icons.Rounded.CheckCircle,
                    accentColor = accent,
                    onClick = {
                        if (saving || previewRule.isBlank()) return@HudModalPrimaryButton
                        saving = true
                        scope.launch {
                            val ok = QuickRuleStore.addQuickRule(previewRule)
                            saving = false
                            if (ok) {
                                Toast.makeText(
                                    context,
                                    context.getString(DesignR.string.opt_qr_added_toast, previewRule),
                                    Toast.LENGTH_SHORT
                                ).show()
                                onRuleAdded(previewRule)
                                onDismiss()
                            } else {
                                Toast.makeText(
                                    context,
                                    DesignR.string.opt_qr_add_failed,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    },
                    modifier = Modifier.weight(1.4f)
                )
            }
        }
    }
}

@Composable
fun QuickRulesManageDialog(
    rules: List<String>,
    onAddNew: () -> Unit,
    onDeleteRule: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent

    HudComposeDialog(onDismissRequest = onDismiss, accentColor = accent) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(19.dp)
                    )
                    Text(
                        text = stringResource(DesignR.string.opt_qr_manage_title, rules.size),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(30.dp).tvFocusHighlight(15)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Text(
                text = stringResource(DesignR.string.opt_qr_manage_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (rules.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(ext.recessedSurface.copy(alpha = 0.7f))
                        .border(0.7.dp, ext.cardBorder, RoundedCornerShape(10.dp))
                        .padding(vertical = 22.dp, horizontal = 12.dp)
                ) {
                    Text(
                        text = stringResource(DesignR.string.opt_qr_manage_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    rules.forEach { ruleLine ->
                        val shape = RoundedCornerShape(9.dp)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(shape)
                                .background(ext.cardSurface)
                                .border(0.7.dp, ext.cardBorder, shape)
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = ruleLine,
                                style = HudMonoTextStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { onDeleteRule(ruleLine) },
                                modifier = Modifier.size(26.dp).tvFocusHighlight(13)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = stringResource(DesignR.string.delete),
                                    tint = ext.danger,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.close),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                HudModalPrimaryButton(
                    text = stringResource(DesignR.string.opt_qr_btn_new_rule),
                    icon = Icons.Rounded.Add,
                    accentColor = accent,
                    onClick = onAddNew,
                    modifier = Modifier.weight(1.3f)
                )
            }
        }
    }
}
