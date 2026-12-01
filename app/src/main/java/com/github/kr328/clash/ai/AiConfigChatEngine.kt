package com.github.kr328.clash.ai

import android.content.Context
import com.github.kr328.clash.ClashAppWidgetProvider
import com.github.kr328.clash.TileService
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ConnectionInfo
import com.github.kr328.clash.core.model.ExtendedOverride
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.remote.StatusClient
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.util.withClash
import com.github.kr328.clash.util.withProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.UUID

data class AiSelectorChange(
    val group: String,
    val node: String,
)

data class AiOverridePatchProposal(
    val switchMode: String = "",
    val selectorChanges: List<AiSelectorChange> = emptyList(),
    val addPrependRules: List<String> = emptyList(),
    val addAppendRules: List<String> = emptyList(),
    val removeRules: List<String> = emptyList(),
    val dnsTemplate: String? = null,
    val preferMrsBinary: Boolean? = null,
    val proxyIncludeRegex: String? = null,
    val proxyExcludeRegex: String? = null,
    val mergeYamlMode: String = "keep", // "keep" | "replace" | "clear"
    val mergeYaml: String = "",
    val diffLines: List<String> = emptyList(),
    val yamlValidationPassed: Boolean = true,
    val validationWarning: String = "",
) {
    val hasAnyMutation: Boolean
        get() = switchMode.isNotBlank() ||
            selectorChanges.isNotEmpty() ||
            addPrependRules.isNotEmpty() ||
            addAppendRules.isNotEmpty() ||
            removeRules.isNotEmpty() ||
            dnsTemplate != null ||
            preferMrsBinary != null ||
            proxyIncludeRegex != null ||
            proxyExcludeRegex != null ||
            mergeYamlMode == "clear" ||
            (mergeYamlMode == "replace" && mergeYaml.isNotBlank())
}

data class AiOverrideUndoSnapshot(
    val previousExtended: ExtendedOverride,
    val previousSessionMode: TunnelState.Mode?,
    val previousSelectors: List<AiSelectorChange>,
)

data class AiChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val isUser: Boolean,
    val text: String,
    val sanitizedTextForHistory: String = text,
    val proposal: AiOverridePatchProposal? = null,
    val toolTraces: List<AiToolTraceEntry> = emptyList(),
    val applied: Boolean = false,
    val undone: Boolean = false,
)

/**
 * Privacy-isolated conversational configuration assistant.
 * - NEVER reads or uploads raw subscription `config.yaml`, server IPs, ports, UUIDs, passwords, or URLs.
 * - Operates strictly on the non-destructive `ExtendedOverride` & selector layer (survives subscription updates).
 * - Uses bidirectional placeholder mapping (`AiSanitizer.restorePlaceholders`) + Go kernel YAML validation.
 */
object AiConfigChatEngine {

    const val EXTRA_INITIAL_TAB = "extra_ai_initial_tab"
    const val TAB_CHAT = "chat"

    private const val MAX_CHAT_TOOL_ROUNDS = 3
    private const val MAX_CHAT_TOOL_CALLS = 5
    private val json = Json { ignoreUnknownKeys = true }

    private val FORBIDDEN_MERGE_YAML_TOP_KEYS = setOf(
        "proxies",
        "proxy-groups",
        "proxy-providers",
        "rules",
        "rule-providers",
    )

    private data class SafeContextBundle(
        val contextJson: String,
        val validOutboundTargets: Map<String, String>,
    )

    suspend fun sendChatMessage(
        context: Context,
        config: AiConfig,
        history: List<AiChatMessage>,
        userRawMessage: String,
        sanitizer: AiSanitizer,
        onToolProgress: (String?) -> Unit = {},
    ): Result<Pair<String, AiChatMessage>> = withContext(Dispatchers.IO) {
        runCatching {
            val endpoint = config.resolveChatCompletionsUrl()
            require(endpoint.isNotBlank() && config.model.isNotBlank()) {
                "Missing Base URL or Model"
            }

            // 1. Collect strictly non-sensitive group names + current ExtendedOverride schema
            val safeCtx = collectSafeOverrideContext(context, sanitizer)
            val sanitizedUserText = sanitizer.sanitizeText(userRawMessage.trim())

            val langInstruction = AiApiClient.resolveOutputLanguageInstruction(context)
            val sysPrompt = buildChatSystemPrompt(
                langInstruction = langInstruction,
                toolsAvailable = config.enableTools,
                safeContextJson = safeCtx.contextJson,
            )

            val messages = JSONArray()
            messages.put(JSONObject().put("role", "system").put("content", sysPrompt))

            // Include recent conversation turns (sanitized!)
            history.takeLast(8).forEach { msg ->
                messages.put(
                    JSONObject()
                        .put("role", if (msg.isUser) "user" else "assistant")
                        .put("content", msg.sanitizedTextForHistory)
                )
            }
            messages.put(JSONObject().put("role", "user").put("content", sanitizedUserText))

            val toolsSchema = if (config.enableTools) buildReadOnlyConfigToolsSchema() else null
            var toolsSupported = config.enableTools
            var totalCalls = 0
            val traces = mutableListOf<AiToolTraceEntry>()

            for (round in 0..MAX_CHAT_TOOL_ROUNDS) {
                val allowTools = toolsSupported &&
                    toolsSchema != null &&
                    round < MAX_CHAT_TOOL_ROUNDS &&
                    totalCalls < MAX_CHAT_TOOL_CALLS

                val reqJson = JSONObject().apply {
                    put("model", config.model.trim())
                    put("temperature", 0.2)
                    put("max_tokens", 4096)
                    put("messages", messages)
                    if (allowTools) {
                        put("tools", toolsSchema)
                        put("tool_choice", "auto")
                    }
                }

                val (rawResp, _) = try {
                    AiApiClient.executeWithFallback(
                        context = context,
                        config = config,
                        endpoint = endpoint,
                        jsonBody = reqJson.toString(),
                        connectTimeoutSec = 15L,
                        readTimeoutSec = 65L,
                    )
                } catch (e: AiApiClient.HttpStatusException) {
                    if (allowTools && round == 0 && e.code in setOf(400, 404, 422, 501)) {
                        toolsSupported = false
                        val fallbackJson = JSONObject().apply {
                            put("model", config.model.trim())
                            put("temperature", 0.2)
                            put("max_tokens", 4096)
                            put("messages", messages)
                        }
                        AiApiClient.executeWithFallback(
                            context = context,
                            config = config,
                            endpoint = endpoint,
                            jsonBody = fallbackJson.toString(),
                            connectTimeoutSec = 15L,
                            readTimeoutSec = 65L,
                        )
                    } else {
                        throw e
                    }
                }

                val msgObj = AiApiClient.extractFirstChoiceMessage(rawResp)
                val toolCalls = msgObj.optJSONArray("tool_calls")

                if (!allowTools || toolCalls == null || toolCalls.length() == 0) {
                    onToolProgress(null)
                    val rawContent = msgObj.optString("content", "")
                    val assistantMsg = parseAndValidateAssistantReply(
                        rawContent = rawContent,
                        sanitizer = sanitizer,
                        validOutboundTargets = safeCtx.validOutboundTargets,
                        toolTraces = traces.toList(),
                    )
                    return@runCatching sanitizedUserText to assistantMsg
                }

                val strippedAssistant = msgObj.optString("content", "")
                    .replace(AiApiClient.REGEX_THINK_BLOCK, "")
                    .trim()
                messages.put(
                    JSONObject()
                        .put("role", "assistant")
                        .put("content", strippedAssistant)
                        .put("tool_calls", toolCalls)
                )

                val count = toolCalls.length().coerceAtMost(MAX_CHAT_TOOL_CALLS - totalCalls)
                for (i in 0 until count) {
                    val callObj = toolCalls.optJSONObject(i) ?: continue
                    val callId = callObj.optString("id", "chat_call_${round}_$i")
                    val fnObj = callObj.optJSONObject("function") ?: continue
                    val fnName = fnObj.optString("name", "").trim()
                    val fnArgs = fnObj.optString("arguments", "{}")

                    onToolProgress(AiDiagnosticTools.formatCallDisplay(fnName, fnArgs))
                    val execOut = AiDiagnosticTools.execute(
                        context = context,
                        name = fnName,
                        rawArgs = fnArgs,
                        sanitizer = sanitizer,
                    )
                    traces.add(execOut.trace)
                    totalCalls++

                    messages.put(
                        JSONObject()
                            .put("role", "tool")
                            .put("tool_call_id", callId)
                            .put("content", execOut.contentJson)
                    )
                }

                if (round + 1 >= MAX_CHAT_TOOL_ROUNDS || totalCalls >= MAX_CHAT_TOOL_CALLS) {
                    messages.put(
                        JSONObject()
                            .put("role", "user")
                            .put("content", "Output the final configuration assistant JSON response now.")
                    )
                }
            }

            onToolProgress(null)
            throw IOException("Exceeded maximum chat tool rounds")
        }
    }

    suspend fun applyProposal(
        context: Context,
        proposal: AiOverridePatchProposal,
    ): Result<AiOverrideUndoSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val status = StatusClient(context).queryRunningAndProfile()
            val running = status?.first ?: false

            var prevExt = ExtendedOverride()
            var prevMode: TunnelState.Mode? = null
            val prevSelectors = mutableListOf<AiSelectorChange>()

            withClash {
                prevExt = queryExtendedOverride()
                prevMode = runCatching { queryOverride(Clash.OverrideSlot.Session).mode }.getOrNull()
                if (running) {
                    for (sc in proposal.selectorChanges) {
                        runCatching {
                            val g = queryProxyGroup(sc.group, ProxySort.Default)
                            if (g.now.isNotBlank()) {
                                prevSelectors.add(AiSelectorChange(sc.group, g.now))
                            }
                        }
                    }
                }
            }

            val removeSet = proposal.removeRules.map { it.trim() }.filter { it.isNotEmpty() }.toSet()

            val nextPrepend = LinkedHashSet<String>().apply {
                proposal.addPrependRules.map { it.trim() }.filter { it.isNotEmpty() }.forEach { add(it) }
                prevExt.prependRules.filter { it.trim() !in removeSet }.forEach { add(it) }
            }.toList()

            val nextAppend = LinkedHashSet<String>().apply {
                prevExt.appendRules.filter { it.trim() !in removeSet }.forEach { add(it) }
                proposal.addAppendRules.map { it.trim() }.filter { it.isNotEmpty() }.forEach { add(it) }
            }.toList()

            val nextQuick = prevExt.quickRules.filter { it.trim() !in removeSet }

            val nextMergeYaml = when (proposal.mergeYamlMode.lowercase(Locale.ROOT)) {
                "clear" -> ""
                "replace" -> proposal.mergeYaml.trim()
                else -> prevExt.mergeYaml
            }

            if (nextMergeYaml.isNotBlank()) {
                val err = runCatching { withClash { validateYaml(nextMergeYaml) } }.getOrDefault("")
                if (err.isNotBlank()) {
                    throw IllegalArgumentException("YAML validation failed: $err")
                }
            }

            val nextDnsTemplate = proposal.dnsTemplate ?: prevExt.dnsTemplate
            val nextPreferMrs = proposal.preferMrsBinary ?: prevExt.preferMrsBinary
            val nextIncludeRegex = proposal.proxyIncludeRegex ?: prevExt.proxyIncludeRegex
            val nextExcludeRegex = proposal.proxyExcludeRegex ?: prevExt.proxyExcludeRegex

            val hasExtendedContent = nextPrepend.isNotEmpty() ||
                nextAppend.isNotEmpty() ||
                nextDnsTemplate.isNotBlank() ||
                nextPreferMrs ||
                nextIncludeRegex.isNotBlank() ||
                nextExcludeRegex.isNotBlank() ||
                nextMergeYaml.isNotBlank()

            val updatedExt = prevExt.copy(
                enabled = prevExt.enabled || hasExtendedContent,
                prependRules = nextPrepend,
                appendRules = nextAppend,
                quickRules = nextQuick,
                dnsTemplate = nextDnsTemplate,
                preferMrsBinary = nextPreferMrs,
                proxyIncludeRegex = nextIncludeRegex,
                proxyExcludeRegex = nextExcludeRegex,
                mergeYaml = nextMergeYaml,
            )

            withClash {
                patchExtendedOverride(updatedExt)

                if (proposal.switchMode.isNotBlank()) {
                    val targetMode = when (proposal.switchMode.lowercase(Locale.ROOT)) {
                        "global" -> TunnelState.Mode.Global
                        "direct" -> TunnelState.Mode.Direct
                        else -> TunnelState.Mode.Rule
                    }
                    val ov = queryOverride(Clash.OverrideSlot.Session)
                    ov.mode = targetMode
                    patchOverride(Clash.OverrideSlot.Session, ov)
                }

                if (running) {
                    for (sc in proposal.selectorChanges) {
                        runCatching { patchSelector(sc.group, sc.node) }
                    }
                }
            }

            ClashAppWidgetProvider.requestUpdate(context)
            TileService.requestUpdate(context)

            AiOverrideUndoSnapshot(
                previousExtended = prevExt,
                previousSessionMode = prevMode,
                previousSelectors = prevSelectors,
            )
        }
    }

    suspend fun undoSnapshot(
        context: Context,
        snapshot: AiOverrideUndoSnapshot,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val running = StatusClient(context).queryRunningAndProfile()?.first ?: false
            withClash {
                patchExtendedOverride(snapshot.previousExtended)
                val ov = queryOverride(Clash.OverrideSlot.Session)
                ov.mode = snapshot.previousSessionMode
                patchOverride(Clash.OverrideSlot.Session, ov)
                if (running) {
                    for (sc in snapshot.previousSelectors) {
                        runCatching { patchSelector(sc.group, sc.node) }
                    }
                }
            }
            ClashAppWidgetProvider.requestUpdate(context)
            TileService.requestUpdate(context)
        }
    }

    private suspend fun collectSafeOverrideContext(
        context: Context,
        sanitizer: AiSanitizer,
    ): SafeContextBundle {
        val uiStore = UiStore(context)
        val srvStore = ServiceStore(context)
        val status = StatusClient(context).queryRunningAndProfile()
        val running = status?.first ?: false

        // Register active profile subscription URL/key into sanitizer so it can never leak
        withTimeoutOrNull(1500L) {
            runCatching { withProfile { queryActive() } }.getOrNull()
        }?.let { prof ->
            sanitizer.registerSecret(prof.source)
            sanitizer.registerSecret(prof.ageSecretKey)
        }

        val validTargets = LinkedHashMap<String, String>().apply {
            listOf("DIRECT", "REJECT", "REJECT-DROP", "PASS").forEach { put(it.lowercase(Locale.ROOT), it) }
        }
        val groupsArr = JSONArray()
        var currentMode = TunnelState.Mode.Rule
        var ext = ExtendedOverride()
        var liveConns: List<ConnectionInfo> = emptyList()

        withTimeoutOrNull(3500L) {
            runCatching {
                withClash {
                    ext = queryExtendedOverride()
                    runCatching {
                        val topo = queryCustomTopology()
                        topo.nodes.forEach { n ->
                            sanitizer.registerServerAddress(n.server)
                            sanitizer.registerSecret(n.sourceUri)
                        }
                    }
                    if (running) {
                        runCatching { currentMode = queryTunnelState().mode }
                        runCatching {
                            val rawConns = queryConnectionsJson()
                            liveConns = json.decodeFromString(ListSerializer(ConnectionInfo.serializer()), rawConns)
                        }
                        runCatching {
                            val names = queryProxyGroupNames(false).take(12)
                            for (gName in names) {
                                validTargets[gName.lowercase(Locale.ROOT)] = gName
                                val grp = queryProxyGroup(gName, ProxySort.Default)
                                val sampleNodes = grp.proxies.take(12).map { p ->
                                    validTargets.putIfAbsent(p.name.lowercase(Locale.ROOT), p.name)
                                    sanitizer.sanitizeText(p.name)
                                }
                                groupsArr.put(
                                    JSONObject()
                                        .put("name", gName)
                                        .put("type", grp.type)
                                        .put("selected", sanitizer.sanitizeText(grp.now))
                                        .put("candidates", JSONArray(sampleNodes))
                                )
                            }
                        }
                    }
                }
            }
        }

        val connTelemetry = if (running) {
            AiDiagnosticCollector.analyzeActiveConnections(
                liveConns = liveConns,
                sanitizer = sanitizer,
                tunIpv4Cidr = srvStore.tunIpv4Cidr,
                tunIpv6Cidr = srvStore.tunIpv6Cidr,
                maxTopTargets = 6,
                maxTopApps = 5,
            )
        } else null

        val extObj = JSONObject()
            .put("enabled", ext.enabled)
            .put("dnsTemplate", ext.dnsTemplate.ifBlank { "none" })
            .put("preferMrsBinary", ext.preferMrsBinary)
            .put("proxyIncludeRegex", sanitizer.sanitizeText(ext.proxyIncludeRegex))
            .put("proxyExcludeRegex", sanitizer.sanitizeText(ext.proxyExcludeRegex))
            .put("prependRules", JSONArray(ext.prependRules.take(30).map { sanitizer.sanitizeText(it) }))
            .put("appendRules", JSONArray(ext.appendRules.take(20).map { sanitizer.sanitizeText(it) }))
            .put("quickRules", JSONArray(ext.quickRules.take(20).map { sanitizer.sanitizeText(it) }))
            .put("mergeYaml", sanitizer.sanitizeText(ext.mergeYaml.take(1800)))

        val root = JSONObject()
            .put(
                "tunnelState",
                JSONObject()
                    .put("clashRunning", running)
                    .put("currentMode", currentMode.name)
                    .put("vpnEnabled", uiStore.enableVpn)
                    .put("tunIpv4Cidr", srvStore.tunIpv4Cidr)
                    .put("tunIpv6Cidr", srvStore.tunIpv6Cidr)
                    .put("activeConnectionsCount", liveConns.size)
                    .put("connectionsSnapshotCappedAt500", connTelemetry?.cappedAt500 ?: false)
            )
            .apply {
                if (connTelemetry != null) {
                    put("connectionTelemetry", connTelemetry.jsonObject)
                }
            }
            .put(
                "availableOutbounds",
                JSONObject()
                    .put("builtin", JSONArray(listOf("DIRECT", "REJECT", "REJECT-DROP")))
                    .put("proxyGroups", groupsArr)
            )
            .put("currentExtendedOverride", extObj)

        return SafeContextBundle(
            contextJson = root.toString(2),
            validOutboundTargets = validTargets,
        )
    }

    private suspend fun parseAndValidateAssistantReply(
        rawContent: String,
        sanitizer: AiSanitizer,
        validOutboundTargets: Map<String, String>,
        toolTraces: List<AiToolTraceEntry>,
    ): AiChatMessage {
        val cleaned = AiApiClient.stripThinkingAndFences(rawContent)
        val jsonStart = cleaned.indexOf('{')
        val jsonEnd = cleaned.lastIndexOf('}')

        if (jsonStart < 0 || jsonEnd <= jsonStart) {
            val plain = sanitizer.restorePlaceholders(cleaned)
            return AiChatMessage(
                isUser = false,
                text = plain,
                sanitizedTextForHistory = cleaned.take(900),
                toolTraces = toolTraces,
            )
        }

        val obj = runCatching { JSONObject(cleaned.substring(jsonStart, jsonEnd + 1)) }.getOrElse {
            val plain = sanitizer.restorePlaceholders(cleaned)
            return AiChatMessage(
                isUser = false,
                text = plain,
                sanitizedTextForHistory = cleaned.take(900),
                toolTraces = toolTraces,
            )
        }

        val replySanitized = obj.optString("reply", "").trim().ifBlank { cleaned }
        val replyRestored = sanitizer.restorePlaceholders(replySanitized)
        val hasChanges = obj.optBoolean("has_changes", obj.has("patch"))
        val patchObj = obj.optJSONObject("patch")

        if (!hasChanges || patchObj == null) {
            return AiChatMessage(
                isUser = false,
                text = replyRestored,
                sanitizedTextForHistory = replySanitized.take(900),
                toolTraces = toolTraces,
            )
        }

        val switchMode = patchObj.optString("switch_mode", "").trim().let { m ->
            when (m.lowercase(Locale.ROOT)) {
                "rule" -> "Rule"
                "global" -> "Global"
                "direct" -> "Direct"
                else -> ""
            }
        }

        val selectorChanges = mutableListOf<AiSelectorChange>()
        patchObj.optJSONArray("selector_changes")?.let { arr ->
            for (i in 0 until arr.length().coerceAtMost(6)) {
                val item = arr.optJSONObject(i) ?: continue
                val g = sanitizer.restorePlaceholders(item.optString("group", "").trim())
                val n = sanitizer.restorePlaceholders(item.optString("node", "").trim())
                if (g.isNotBlank() && n.isNotBlank()) {
                    selectorChanges.add(AiSelectorChange(g, n))
                }
            }
        }

        fun parseRuleArray(key: String): List<String> {
            val out = mutableListOf<String>()
            val arr = patchObj.optJSONArray(key) ?: return out
            for (i in 0 until arr.length().coerceAtMost(25)) {
                val rawRule = arr.optString(i, "").trim()
                if (rawRule.isBlank()) continue
                val restored = sanitizer.restorePlaceholders(rawRule)
                val normalized = normalizeRuleOutbound(restored, validOutboundTargets)
                if (normalized != null) out.add(normalized)
            }
            return out
        }

        val addPrepend = parseRuleArray("add_prepend_rules")
        val addAppend = parseRuleArray("add_append_rules")
        val removeRules = mutableListOf<String>().apply {
            val arr = patchObj.optJSONArray("remove_rules")
            if (arr != null) {
                for (i in 0 until arr.length().coerceAtMost(25)) {
                    val r = sanitizer.restorePlaceholders(arr.optString(i, "").trim())
                    if (r.isNotBlank()) add(r)
                }
            }
        }

        val dnsTemplate = if (patchObj.has("dns_template") && !patchObj.isNull("dns_template")) {
            val dt = patchObj.optString("dns_template", "").trim().lowercase(Locale.ROOT)
            when (dt) {
                "china_doh", "privacy_dot" -> dt
                "none", "keep_default", "clear" -> ""
                else -> null
            }
        } else null

        val preferMrs = if (patchObj.has("prefer_mrs_binary") && !patchObj.isNull("prefer_mrs_binary")) {
            patchObj.optBoolean("prefer_mrs_binary")
        } else null

        val incRegex = if (patchObj.has("proxy_include_regex") && !patchObj.isNull("proxy_include_regex")) {
            val re = sanitizer.restorePlaceholders(patchObj.optString("proxy_include_regex", "").trim())
            if (re.isEmpty() || runCatching { Regex(re) }.isSuccess) re else null
        } else null

        val excRegex = if (patchObj.has("proxy_exclude_regex") && !patchObj.isNull("proxy_exclude_regex")) {
            val re = sanitizer.restorePlaceholders(patchObj.optString("proxy_exclude_regex", "").trim())
            if (re.isEmpty() || runCatching { Regex(re) }.isSuccess) re else null
        } else null

        val mergeMode = patchObj.optString("merge_yaml_mode", "keep").trim().lowercase(Locale.ROOT).let {
            if (it in setOf("keep", "replace", "clear")) it else "keep"
        }
        val rawMergeYaml = if (mergeMode == "replace") {
            sanitizer.restorePlaceholders(patchObj.optString("merge_yaml", "").trim())
        } else ""

        val cleanedMergeYaml = stripForbiddenYamlSections(rawMergeYaml)
        var yamlValid = true
        var yamlWarn = ""
        if (mergeMode == "replace" && cleanedMergeYaml.isNotBlank()) {
            val err = runCatching { withClash { validateYaml(cleanedMergeYaml) } }.getOrDefault("")
            if (err.isNotBlank()) {
                yamlValid = false
                yamlWarn = err
            }
        }

        val diffs = buildList {
            if (switchMode.isNotBlank()) add("~ 模式切换: $switchMode")
            selectorChanges.forEach { add("~ 节点切换: ${it.group} → ${it.node}") }
            addPrepend.forEach { add("+ 前置规则: $it") }
            addAppend.forEach { add("+ 追加规则: $it") }
            removeRules.forEach { add("- 移除规则: $it") }
            dnsTemplate?.let { add("~ DNS 模板: ${it.ifBlank { "跟随原配置" }}") }
            preferMrs?.let { add("~ MRS 精简内存规则集: $it") }
            incRegex?.let { add("~ 节点保留正则: ${it.ifBlank { "(清空)" }}") }
            excRegex?.let { add("~ 节点排除正则: ${it.ifBlank { "(清空)" }}") }
            if (mergeMode == "clear") {
                add("- 清空自定义 YAML 覆写片段")
            } else if (mergeMode == "replace" && cleanedMergeYaml.isNotBlank()) {
                add("~ 更新 YAML 覆写片段:\n$cleanedMergeYaml")
            }
        }

        val proposal = AiOverridePatchProposal(
            switchMode = switchMode,
            selectorChanges = selectorChanges,
            addPrependRules = addPrepend,
            addAppendRules = addAppend,
            removeRules = removeRules,
            dnsTemplate = dnsTemplate,
            preferMrsBinary = preferMrs,
            proxyIncludeRegex = incRegex,
            proxyExcludeRegex = excRegex,
            mergeYamlMode = mergeMode,
            mergeYaml = cleanedMergeYaml,
            diffLines = diffs,
            yamlValidationPassed = yamlValid,
            validationWarning = yamlWarn,
        )

        return AiChatMessage(
            isUser = false,
            text = replyRestored,
            sanitizedTextForHistory = replySanitized.take(900),
            proposal = proposal.takeIf { it.hasAnyMutation },
            toolTraces = toolTraces,
        )
    }

    private fun normalizeRuleOutbound(
        ruleLine: String,
        validTargets: Map<String, String>,
    ): String? {
        val parts = ruleLine.split(',').map { it.trim() }.toMutableList()
        if (parts.size < 2) return null

        // Locate outbound index (accounting for trailing `no-resolve` / `src`)
        var targetIdx = parts.lastIndex
        while (targetIdx >= 2 && parts[targetIdx].lowercase(Locale.ROOT) in setOf("no-resolve", "src")) {
            targetIdx--
        }
        val rawOut = parts[targetIdx]
        if (validTargets.isNotEmpty()) {
            val matched = validTargets[rawOut.lowercase(Locale.ROOT)]
            if (matched != null) {
                parts[targetIdx] = matched
            } else if (rawOut.equals("PROXY", ignoreCase = true)) {
                // Map generic "PROXY" to the primary selector group if subscription calls it something else
                val firstGroup = validTargets.values.firstOrNull {
                    it !in setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS")
                }
                if (firstGroup != null) {
                    parts[targetIdx] = firstGroup
                }
            }
        }
        return parts.joinToString(",")
    }

    /**
     * Prevents hallucinated `rules:` / `proxies:` / `proxy-groups:` arrays in `mergeYaml`
     * from wiping out the user's subscription arrays during Go map merging.
     */
    private fun stripForbiddenYamlSections(yamlText: String): String {
        if (yamlText.isBlank()) return ""
        val out = StringBuilder()
        var skippingBlock = false
        for (line in yamlText.lines()) {
            if (line.isNotBlank() && !line.startsWith(" ") && !line.startsWith("\t") && !line.trimStart().startsWith("#")) {
                val topKey = line.substringBefore(':').trim().lowercase(Locale.ROOT)
                skippingBlock = topKey in FORBIDDEN_MERGE_YAML_TOP_KEYS
            }
            if (!skippingBlock) {
                out.appendLine(line)
            }
        }
        return out.toString().trim()
    }

    private fun buildReadOnlyConfigToolsSchema(): JSONArray = JSONArray().apply {
        val base = AiDiagnosticTools.let {
            // Only include Clash routing/group inspection tools relevant to config authoring
            JSONArray().apply {
                put(
                    JSONObject().put("type", "function").put(
                        "function",
                        JSONObject()
                            .put("name", "match_domain_rule")
                            .put("description", "Check which Clash rule and outbound a domain currently matches.")
                            .put(
                                "parameters",
                                JSONObject()
                                    .put("type", "object")
                                    .put("properties", JSONObject().put("domain", JSONObject().put("type", "string")))
                                    .put("required", JSONArray(listOf("domain")))
                            )
                    )
                )
                put(
                    JSONObject().put("type", "function").put(
                        "function",
                        JSONObject()
                            .put("name", "search_kernel_rules")
                            .put("description", "Search existing subscription routing rules by keyword.")
                            .put(
                                "parameters",
                                JSONObject()
                                    .put("type", "object")
                                    .put("properties", JSONObject().put("keyword", JSONObject().put("type", "string")))
                                    .put("required", JSONArray(listOf("keyword")))
                            )
                    )
                )
                put(
                    JSONObject().put("type", "function").put(
                        "function",
                        JSONObject()
                            .put("name", "inspect_proxy_group")
                            .put("description", "Inspect exact node names and latencies inside a proxy group.")
                            .put(
                                "parameters",
                                JSONObject()
                                    .put("type", "object")
                                    .put("properties", JSONObject().put("group_name", JSONObject().put("type", "string")))
                                    .put("required", JSONArray(listOf("group_name")))
                            )
                    )
                )
                put(
                    JSONObject().put("type", "function").put(
                        "function",
                        JSONObject()
                            .put("name", "list_active_connections")
                            .put("description", "Query live Clash tunnel connections with aggregated topTargets, topApps, and loop/storm anomaly summary, optionally filtered by keyword (domain, IP, TCP/UDP, app, or rule).")
                            .put(
                                "parameters",
                                JSONObject()
                                    .put("type", "object")
                                    .put("properties", JSONObject().put("keyword", JSONObject().put("type", "string")))
                                    .put("required", JSONArray())
                            )
                    )
                )
                put(
                    JSONObject().put("type", "function").put(
                        "function",
                        JSONObject()
                            .put("name", "inspect_process_exit_and_sys_settings")
                            .put("description", "Inspect OS network settings (global HTTP proxy, Private DNS, captive portal, Doze whitelist) and recent process exit reasons.")
                            .put(
                                "parameters",
                                JSONObject()
                                    .put("type", "object")
                                    .put("properties", JSONObject())
                                    .put("required", JSONArray())
                            )
                    )
                )
            }
        }
        for (i in 0 until base.length()) put(base.get(i))
    }

    private fun buildChatSystemPrompt(
        langInstruction: String,
        toolsAvailable: Boolean,
        safeContextJson: String,
    ): String {
        val toolNote = if (toolsAvailable) {
            "You may optionally call `match_domain_rule`, `search_kernel_rules`, `inspect_proxy_group`, `list_active_connections`, or `inspect_process_exit_and_sys_settings` (at most 1-3 calls) when troubleshooting live connection spikes, routing loops, or verifying existing rules/groups before answering or proposing changes."
        } else ""

        return """
You are the privacy-safe Clash.Meta (Mihomo) Configuration & Troubleshooting Assistant inside CMFA-TV.
You help users BOTH diagnose live routing/connection anomalies (such as connection spikes, 500+ connection storms, TUN subnet `172.19.0.x` or loopback routing loops where one-way UDP/TCP hits `DIRECT` / `RuleSet(Lan)`, misrouted domains, DNS/QUIC issues) AND customize routing rules, node selection, DNS, domain sniffing, QUIC blocking, node regex filtering, and Mihomo settings via the non-destructive ExtendedOverride layer (which survives subscription updates and never touches raw proxy credentials).

LIVE TELEMETRY & TROUBLESHOOTING NOTES:
- Always inspect `tunnelState.activeConnectionsCount`, `tunnelState.connectionsSnapshotCappedAt500`, and `connectionTelemetry` (`topTargets`, `topApps`, `suspiciousLoops`) when the user asks about connection spikes, high traffic, battery drain, or unknown issues.
- If `connectionTelemetry.suspiciousLoops` contains repeated zero-download connections (especially targeting the TUN subnet `tunIpv4Cidr` like `172.19.0.2:*` or `127.0.0.1` via `DIRECT`/`RuleSet(Lan)`), clearly report the exact target, protocol, count, app, and matched rule, explain that it is a routing loop / storm, and when appropriate propose a high-priority `add_prepend_rules` blocking rule (e.g. `IP-CIDR,172.19.0.0/30,REJECT-DROP,no-resolve`).

IMPORTANT PRIVACY & PLACEHOLDER RULES:
- Tokens such as `<ip_1>`, `<proxy_server_1>`, or `<secret_url_1>` in user messages or currentExtendedOverride are bidirectional privacy placeholders. If the user asks to route `<ip_1>`, use `<ip_1>` verbatim in your generated rule (e.g. `IP-CIDR,<ip_1>/32,DIRECT,no-resolve`) — the client automatically restores the real IP locally before applying!
- ONLY use exact outbound names that exist in `availableOutbounds.builtin` (`DIRECT`, `REJECT`, `REJECT-DROP`) or `availableOutbounds.proxyGroups` (`name` or `candidates`).
- NEVER put `rules:`, `proxies:`, `proxy-groups:`, or `proxy-providers:` inside `merge_yaml`! Routing rules MUST go in `add_prepend_rules` (high priority, evaluated first — e.g., `DOMAIN-SUFFIX,netflix.com,Proxy`, `AND,((NETWORK,UDP),(DST-PORT,443)),REJECT`, `IP-CIDR,192.168.1.10/32,DIRECT,no-resolve`) or `add_append_rules`.
- Use `merge_yaml` (`merge_yaml_mode: "replace"`) ONLY for Mihomo map/scalar settings such as `sniffer:`, `dns:`, `hosts:`, `tun:`, `ntp:`, `tcp-concurrent:`, `unified-delay:`, `global-client-fingerprint:`. When updating `merge_yaml` and `currentExtendedOverride.mergeYaml` already has settings the user didn't ask to remove, preserve and merge them into `merge_yaml`.
$toolNote

Current Safe Override & Group Context JSON:
$safeContextJson

$langInstruction
Output STRICTLY a single raw JSON object (no markdown fences) with this exact schema:
{
  "reply": "Clear, friendly explanation of what you configured or answered",
  "has_changes": true,
  "patch": {
    "switch_mode": "",
    "selector_changes": [
      { "group": "exact group name", "node": "exact node name" }
    ],
    "add_prepend_rules": [
      "DOMAIN-SUFFIX,example.com,Proxy"
    ],
    "add_append_rules": [],
    "remove_rules": [],
    "dns_template": null,
    "prefer_mrs_binary": null,
    "proxy_include_regex": null,
    "proxy_exclude_regex": null,
    "merge_yaml_mode": "keep",
    "merge_yaml": ""
  }
}
(Set `"has_changes": false` and omit `"patch"` if the user is only asking a question without requesting configuration changes. Keep `dns_template` (`"china_doh"` | `"privacy_dot"` | `"none"`), `prefer_mrs_binary` (boolean), `proxy_include_regex`, `proxy_exclude_regex` as `null` unless changing them. Set `merge_yaml_mode` to `"keep"`, `"replace"`, or `"clear"`.)
""".trimIndent()
    }
}
