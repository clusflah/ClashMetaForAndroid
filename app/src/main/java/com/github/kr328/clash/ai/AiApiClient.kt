package com.github.kr328.clash.ai

import android.content.Context
import android.net.Network
import com.github.kr328.clash.design.store.UiStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.util.Locale
import java.util.concurrent.TimeUnit

object AiApiClient {

    private const val MAX_TOOL_ROUNDS = 4
    private const val MAX_TOTAL_TOOL_CALLS = 8
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val baseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(65, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    data class TestConnectionResult(
        val latencyMs: Long,
        val usedDirectRoute: Boolean,
        val replyPreview: String,
    )

    class HttpStatusException(val code: Int, message: String) : IOException(message)

    suspend fun testConnection(
        context: Context,
        config: AiConfig,
    ): Result<TestConnectionResult> = withContext(Dispatchers.IO) {
        runCatching {
            val endpoint = config.resolveChatCompletionsUrl()
            require(endpoint.isNotBlank() && config.model.isNotBlank()) {
                "Missing Base URL or Model"
            }

            val reqBody = JSONObject().apply {
                put("model", config.model.trim())
                put("temperature", 0.1)
                put("max_tokens", 512)
                put(
                    "messages",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("content", "Reply with OK only.")
                    )
                )
            }.toString()

            val t0 = System.currentTimeMillis()
            val (rawBody, usedDirect) = executeWithFallback(
                context = context,
                config = config,
                endpoint = endpoint,
                jsonBody = reqBody,
                connectTimeoutSec = 7L,
                readTimeoutSec = 18L,
            )
            val elapsed = System.currentTimeMillis() - t0
            val content = extractFirstChoiceMessage(rawBody)
                .optString("content", "")
                .let(::stripThinkingAndFences)
                .lineSequence()
                .firstOrNull { it.isNotBlank() }
                ?.trim()
                ?.take(60)
                .orEmpty()
                .ifBlank { "OK" }

            TestConnectionResult(
                latencyMs = elapsed,
                usedDirectRoute = usedDirect,
                replyPreview = content,
            )
        }
    }

    suspend fun fetchModels(
        context: Context,
        config: AiConfig,
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val modelsUrl = config.resolveModelsUrl()
            require(modelsUrl.isNotBlank()) { "Missing Base URL" }
            val isGemini = modelsUrl.contains("generativelanguage.googleapis.com", ignoreCase = true)
            val isOllama = modelsUrl.contains(":11434")

            val parsed = runCatching {
                val (raw, _) = executeGetWithFallback(
                    context = context,
                    config = config,
                    endpoint = modelsUrl,
                    connectTimeoutSec = 7L,
                    readTimeoutSec = 15L,
                )
                parseModelListJson(raw, stripModelsPrefix = isGemini)
            }.getOrElse { primaryErr ->
                // Native provider fallbacks for Gemini (/v1beta/models?key=...) & Ollama (/api/tags)
                when {
                    isGemini && config.apiKey.isNotBlank() -> {
                        val nativeUrl = "https://generativelanguage.googleapis.com/v1beta/models?key=${config.apiKey.trim()}"
                        val (raw, _) = executeGetWithFallback(
                            context = context,
                            config = config.copy(apiKey = ""),
                            endpoint = nativeUrl,
                            connectTimeoutSec = 7L,
                            readTimeoutSec = 15L,
                        )
                        parseModelListJson(raw, stripModelsPrefix = true)
                    }
                    isOllama -> {
                        val baseOrigin = modelsUrl.substringBefore("/v1/models").trimEnd('/')
                        val (raw, _) = executeGetWithFallback(
                            context = context,
                            config = config,
                            endpoint = "$baseOrigin/api/tags",
                            connectTimeoutSec = 5L,
                            readTimeoutSec = 10L,
                        )
                        parseModelListJson(raw, stripModelsPrefix = false)
                    }
                    else -> throw primaryErr
                }
            }

            parsed
        }
    }

    private fun parseModelListJson(rawBody: String, stripModelsPrefix: Boolean): List<String> {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return emptyList()

        val rawIds = LinkedHashSet<String>()
        if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i)
                val id = item?.optString("id", "")?.ifBlank { item.optString("name", "") }
                    ?: arr.optString(i, "")
                if (id.isNotBlank()) rawIds.add(id.trim())
            }
        } else {
            val root = JSONObject(trimmed)
            val dataArr = root.optJSONArray("data") ?: root.optJSONArray("models")
            if (dataArr != null) {
                for (i in 0 until dataArr.length()) {
                    val item = dataArr.optJSONObject(i) ?: continue
                    // For native Gemini models list, skip entries that don't support generateContent
                    val methods = item.optJSONArray("supportedGenerationMethods")
                    if (methods != null) {
                        var supportsGenerate = false
                        for (m in 0 until methods.length()) {
                            if (methods.optString(m) == "generateContent") {
                                supportsGenerate = true
                                break
                            }
                        }
                        if (!supportsGenerate) continue
                    }
                    val id = item.optString("id", "").ifBlank { item.optString("name", "") }.trim()
                    if (id.isNotBlank()) rawIds.add(id)
                }
            }
        }

        val normalized = rawIds.map { id ->
            if (stripModelsPrefix && id.startsWith("models/")) id.removePrefix("models/") else id
        }.distinct()

        val nonChatKeywords = listOf(
            "embedding", "rerank", "bge-", "whisper", "tts", "dall-e",
            "imagen", "veo", "moderation", "aqa", "asr", "omni-moderation"
        )
        return normalized.sortedWith(
            compareBy<String> { m ->
                val low = m.lowercase(Locale.ROOT)
                if (nonChatKeywords.any { low.contains(it) }) 1 else 0
            }.thenBy { it.lowercase(Locale.ROOT) }
        )
    }

    suspend fun analyzeSnapshot(
        context: Context,
        config: AiConfig,
        bundle: AiCollectedBundle,
        onToolProgress: (String?) -> Unit = {},
    ): Result<AiDiagnosisReport> = withContext(Dispatchers.IO) {
        runCatching {
            val endpoint = config.resolveChatCompletionsUrl()
            require(endpoint.isNotBlank() && config.model.isNotBlank()) {
                "Missing Base URL or Model"
            }

            val privSnap = SystemPrivilegeManager.inspect(context)
            val langInstruction = resolveOutputLanguageInstruction(context)
            val systemPrompt = buildSystemPrompt(
                langInstruction = langInstruction,
                toolsAvailable = config.enableTools,
                privSnap = privSnap,
            )
            val userPrompt = "Diagnostic Snapshot JSON:\n${bundle.sanitizedPayloadJson}"

            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", systemPrompt))
                .put(JSONObject().put("role", "user").put("content", userPrompt))

            val toolsSchema = if (config.enableTools) AiDiagnosticTools.buildOpenAiToolsSchema(context) else null
            val traces = mutableListOf<AiToolTraceEntry>()
            var totalToolCalls = 0
            var toolsSupported = config.enableTools
            var lastUsedDirect = false
            val overallStartMs = System.currentTimeMillis()

            for (round in 0..MAX_TOOL_ROUNDS) {
                val allowToolsThisRound = toolsSupported &&
                    toolsSchema != null &&
                    round < MAX_TOOL_ROUNDS &&
                    totalToolCalls < MAX_TOTAL_TOOL_CALLS

                val reqJson = JSONObject().apply {
                    put("model", config.model.trim())
                    put("temperature", 0.2)
                    put("max_tokens", 4096)
                    put("messages", messages)
                    if (allowToolsThisRound) {
                        put("tools", toolsSchema)
                        put("tool_choice", "auto")
                    }
                }

                val (rawResp, usedDirect) = try {
                    executeWithFallback(
                        context = context,
                        config = config,
                        endpoint = endpoint,
                        jsonBody = reqJson.toString(),
                        connectTimeoutSec = 15L,
                        readTimeoutSec = 65L,
                    )
                } catch (e: HttpStatusException) {
                    // Gracefully degrade to single-shot mode if the endpoint/model rejects `tools`
                    if (allowToolsThisRound && round == 0 && e.code in setOf(400, 404, 422, 501)) {
                        toolsSupported = false
                        val fallbackJson = JSONObject().apply {
                            put("model", config.model.trim())
                            put("temperature", 0.2)
                            put("max_tokens", 4096)
                            put("messages", messages)
                        }
                        executeWithFallback(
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
                lastUsedDirect = usedDirect

                val msgObj = extractFirstChoiceMessage(rawResp)
                val toolCalls = msgObj.optJSONArray("tool_calls")

                if (!allowToolsThisRound || toolCalls == null || toolCalls.length() == 0) {
                    onToolProgress(null)
                    val content = msgObj.optString("content", "")
                    val totalElapsed = System.currentTimeMillis() - overallStartMs
                    return@runCatching parseDiagnosisReport(
                        rawText = content,
                        toolTraces = traces.toList(),
                        usedDirectRoute = lastUsedDirect,
                        latencyMs = totalElapsed,
                    )
                }

                // Append assistant message with tool_calls (use "" instead of null for Gemini OpenAI-compat)
                val assistantHistoryMsg = JSONObject().apply {
                    put("role", "assistant")
                    val rawContent = msgObj.optString("content", "")
                    val stripped = rawContent.replace(REGEX_THINK_BLOCK, "").trim()
                    put("content", stripped)
                    put("tool_calls", toolCalls)
                }
                messages.put(assistantHistoryMsg)

                val callsCount = toolCalls.length().coerceAtMost(MAX_TOTAL_TOOL_CALLS - totalToolCalls)
                for (i in 0 until callsCount) {
                    val callObj = toolCalls.optJSONObject(i) ?: continue
                    val callId = callObj.optString("id", "call_${round}_$i")
                    val fnObj = callObj.optJSONObject("function") ?: continue
                    val fnName = fnObj.optString("name", "").trim()
                    val fnArgs = fnObj.optString("arguments", "{}")

                    onToolProgress(AiDiagnosticTools.formatCallDisplay(fnName, fnArgs))
                    val execOut = AiDiagnosticTools.execute(
                        context = context,
                        name = fnName,
                        rawArgs = fnArgs,
                        sanitizer = bundle.sanitizer,
                    )
                    traces.add(execOut.trace)
                    totalToolCalls++

                    messages.put(
                        JSONObject()
                            .put("role", "tool")
                            .put("tool_call_id", callId)
                            .put("content", execOut.contentJson)
                    )
                }

                if (round + 1 >= MAX_TOOL_ROUNDS || totalToolCalls >= MAX_TOTAL_TOOL_CALLS) {
                    messages.put(
                        JSONObject()
                            .put("role", "user")
                            .put("content", "Enough probes collected. Output the final diagnosis JSON object now.")
                    )
                }
            }

            onToolProgress(null)
            throw IOException("Exceeded maximum diagnostic rounds without final report")
        }
    }

    internal fun executeWithFallback(
        context: Context,
        config: AiConfig,
        endpoint: String,
        jsonBody: String,
        connectTimeoutSec: Long,
        readTimeoutSec: Long,
    ): Pair<String, Boolean> {
        val httpUrl = endpoint.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid URL: $endpoint")
        val physicalNet = AiDiagnosticCollector.findUnderlyingPhysicalNetwork(context)

        val routeOrder: List<Boolean> = when (config.routeMode) {
            AiConfig.ROUTE_DIRECT -> listOf(true)
            AiConfig.ROUTE_PROXY -> listOf(false)
            else -> {
                val preferDirect = shouldPreferDirectRoute(httpUrl.host)
                if (physicalNet != null) {
                    if (preferDirect) listOf(true, false) else listOf(false, true)
                } else {
                    listOf(false)
                }
            }
        }

        var lastError: Throwable? = null
        for (useDirect in routeOrder) {
            try {
                val client = buildRouteClient(
                    useDirect = useDirect,
                    physicalNetwork = physicalNet,
                    connectTimeoutSec = connectTimeoutSec,
                    readTimeoutSec = readTimeoutSec,
                )
                val reqBuilder = Request.Builder()
                    .url(httpUrl)
                    .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Accept", "application/json")
                if (config.apiKey.isNotBlank()) {
                    reqBuilder.header("Authorization", "Bearer ${config.apiKey.trim()}")
                }
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val errDetail = extractErrorDetail(bodyStr).ifBlank { resp.message }
                        throw HttpStatusException(resp.code, "HTTP ${resp.code}: $errDetail")
                    }
                    return bodyStr to (useDirect && physicalNet != null)
                }
            } catch (e: HttpStatusException) {
                if (e.code !in listOf(502, 503, 504)) {
                    throw e
                }
                lastError = e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw (lastError ?: IOException("Request failed"))
    }

    private fun executeGetWithFallback(
        context: Context,
        config: AiConfig,
        endpoint: String,
        connectTimeoutSec: Long,
        readTimeoutSec: Long,
    ): Pair<String, Boolean> {
        val httpUrl = endpoint.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid URL: $endpoint")
        val physicalNet = AiDiagnosticCollector.findUnderlyingPhysicalNetwork(context)

        val routeOrder: List<Boolean> = when (config.routeMode) {
            AiConfig.ROUTE_DIRECT -> listOf(true)
            AiConfig.ROUTE_PROXY -> listOf(false)
            else -> {
                val preferDirect = shouldPreferDirectRoute(httpUrl.host)
                if (physicalNet != null) {
                    if (preferDirect) listOf(true, false) else listOf(false, true)
                } else {
                    listOf(false)
                }
            }
        }

        var lastError: Throwable? = null
        for (useDirect in routeOrder) {
            try {
                val client = buildRouteClient(
                    useDirect = useDirect,
                    physicalNetwork = physicalNet,
                    connectTimeoutSec = connectTimeoutSec,
                    readTimeoutSec = readTimeoutSec,
                )
                val reqBuilder = Request.Builder()
                    .url(httpUrl)
                    .get()
                    .header("Accept", "application/json")
                if (config.apiKey.isNotBlank()) {
                    reqBuilder.header("Authorization", "Bearer ${config.apiKey.trim()}")
                }
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val errDetail = extractErrorDetail(bodyStr).ifBlank { resp.message }
                        throw HttpStatusException(resp.code, "HTTP ${resp.code}: $errDetail")
                    }
                    return bodyStr to (useDirect && physicalNet != null)
                }
            } catch (e: HttpStatusException) {
                if (e.code !in listOf(502, 503, 504)) {
                    throw e
                }
                lastError = e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw (lastError ?: IOException("Request failed"))
    }

    private fun buildRouteClient(
        useDirect: Boolean,
        physicalNetwork: Network?,
        connectTimeoutSec: Long,
        readTimeoutSec: Long,
    ): OkHttpClient {
        val builder = baseClient.newBuilder()
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)

        if (useDirect && physicalNetwork != null) {
            builder
                .proxy(Proxy.NO_PROXY)
                .socketFactory(physicalNetwork.socketFactory)
                .dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        return physicalNetwork.getAllByName(hostname).toList()
                    }
                })
        }
        return builder.build()
    }

    private fun shouldPreferDirectRoute(host: String): Boolean {
        val h = host.lowercase(Locale.ROOT).trim('[', ']')
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan")) return true
        if (isPrivateOrLoopbackIpv4(h)) return true
        if (h.endsWith(".cn")) return true
        return DOMESTIC_LLM_HOST_KEYWORDS.any { h == it || h.endsWith(".$it") }
    }

    private fun isPrivateOrLoopbackIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        return a == 127 || a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31)
    }

    private fun extractErrorDetail(rawBody: String): String {
        if (rawBody.isBlank()) return ""
        return runCatching {
            val obj = JSONObject(rawBody)
            when {
                obj.has("error") -> {
                    val err = obj.get("error")
                    if (err is JSONObject) err.optString("message", err.toString()) else err.toString()
                }
                obj.has("message") -> obj.optString("message")
                else -> rawBody.take(180)
            }
        }.getOrDefault(rawBody.take(180))
    }

    internal fun extractFirstChoiceMessage(rawResponse: String): JSONObject {
        val root = JSONObject(rawResponse)
        val choices = root.optJSONArray("choices")
        if (choices != null && choices.length() > 0) {
            val first = choices.getJSONObject(0)
            first.optJSONObject("message")?.let { return it }
            val text = first.optString("text", "")
            if (text.isNotBlank()) return JSONObject().put("content", text)
        }
        throw IOException("Empty choices in LLM response")
    }

    internal fun stripThinkingAndFences(raw: String): String {
        var cleaned = raw.replace(REGEX_THINK_BLOCK, "").trim()
        if (cleaned.startsWith("```")) {
            cleaned = cleaned
                .removePrefix("```json")
                .removePrefix("```JSON")
                .removePrefix("```")
                .trim()
            if (cleaned.endsWith("```")) {
                cleaned = cleaned.removeSuffix("```").trim()
            }
        }
        return cleaned
    }

    private fun parseDiagnosisReport(
        rawText: String,
        toolTraces: List<AiToolTraceEntry>,
        usedDirectRoute: Boolean,
        latencyMs: Long,
    ): AiDiagnosisReport {
        val cleaned = stripThinkingAndFences(rawText)
        val jsonStart = cleaned.indexOf('{')
        val jsonEnd = cleaned.lastIndexOf('}')
        if (jsonStart < 0 || jsonEnd <= jsonStart) {
            return AiDiagnosisReport(
                severity = "WARNING",
                headline = cleaned.lineSequence().firstOrNull { it.isNotBlank() }?.take(80) ?: "AI Analysis",
                rootCause = cleaned.take(800),
                confidence = 70,
                toolTraces = toolTraces,
                usedDirectRoute = usedDirectRoute,
                latencyMs = latencyMs,
            )
        }

        val jsonCandidate = cleaned.substring(jsonStart, jsonEnd + 1)
        val obj = runCatching { JSONObject(jsonCandidate) }.getOrElse {
            return AiDiagnosisReport(
                severity = "WARNING",
                headline = "AI Analysis",
                rootCause = cleaned.take(800),
                confidence = 70,
                toolTraces = toolTraces,
                usedDirectRoute = usedDirectRoute,
                latencyMs = latencyMs,
            )
        }

        val sev = obj.optString("severity", "WARNING").uppercase(Locale.US).let {
            if (it in setOf("HEALTHY", "WARNING", "CRITICAL")) it else "WARNING"
        }
        val headline = obj.optString("headline", "").trim().ifBlank { "AI Diagnosis" }
        val rootCause = obj.optString("root_cause", obj.optString("rootCause", "")).trim()
        val confidence = obj.optInt("confidence", 80).coerceIn(1, 100)

        val evidence = mutableListOf<String>()
        val evArr = obj.optJSONArray("evidence")
        if (evArr != null) {
            for (i in 0 until evArr.length().coerceAtMost(6)) {
                val item = evArr.optString(i, "").trim()
                if (item.isNotBlank()) evidence.add(item)
            }
        }

        val suggestions = mutableListOf<AiSuggestion>()
        val sugArr = obj.optJSONArray("suggestions")
        if (sugArr != null) {
            for (i in 0 until sugArr.length().coerceAtMost(5)) {
                val sObj = sugArr.optJSONObject(i) ?: continue
                val title = sObj.optString("title", "").trim()
                if (title.isBlank()) continue
                suggestions.add(
                    AiSuggestion(
                        title = title,
                        reason = sObj.optString("reason", "").trim(),
                        actionType = sObj.optString("action_type", sObj.optString("actionType", "none")).trim(),
                        group = sObj.optString("group", "").trim(),
                        node = sObj.optString("node", "").trim(),
                        mode = sObj.optString("mode", "").trim(),
                        domain = sObj.optString("domain", "").trim(),
                        targetOutbound = sObj.optString("target_outbound", sObj.optString("targetOutbound", "")).trim(),
                    )
                )
            }
        }

        return AiDiagnosisReport(
            severity = sev,
            headline = headline,
            rootCause = rootCause.ifBlank { headline },
            confidence = confidence,
            evidence = evidence,
            suggestions = suggestions,
            toolTraces = toolTraces,
            usedDirectRoute = usedDirectRoute,
            latencyMs = latencyMs,
        )
    }

    internal fun resolveOutputLanguageInstruction(context: Context): String {
        val pref = UiStore(context).appLanguage
        val tag = if (pref == "system" || pref.isBlank()) {
            Locale.getDefault().toLanguageTag()
        } else {
            pref
        }
        return when {
            tag.contains("TW", ignoreCase = true) || tag.contains("HK", ignoreCase = true) || tag.contains("Hant", ignoreCase = true) ->
                "Use Traditional Chinese (繁體中文) for all natural-language fields."
            tag.startsWith("zh", ignoreCase = true) ->
                "Use Simplified Chinese (简体中文) for all natural-language fields."
            else ->
                "Use concise English for all natural-language fields."
        }
    }

    private fun buildSystemPrompt(
        langInstruction: String,
        toolsAvailable: Boolean,
        privSnap: SystemPrivilegeSnapshot,
    ): String {
        val sysToolNames = buildList {
            add("`inspect_process_exit_and_sys_settings`")
            if (privSnap.canDumpSystemServices) add("`inspect_system_network_dump`")
            if (privSnap.canReadSystemLogs) add("`read_system_app_error_logs`")
        }.joinToString(", ")

        val toolsHint = if (toolsAvailable) {
            """
Read-only probe tools are available! When `clashRunning=true` and you spot suspicious domains in logs/userRequestedFocusTarget, uncertain rule matches, external TV app failures, or want to verify whether a candidate node in `fastestAlternatives` actually passes HTTP traffic before recommending `switch_node`, call `match_domain_rule`, `probe_proxy_http`, `inspect_proxy_group`, `list_active_connections`, `search_kernel_rules`, or OS probes ($sysToolNames) (keep tool calls concise, 1-3 calls only when genuinely helpful; skip tools if root cause is already obvious from the snapshot).
""".trimIndent()
        } else ""

        return """
You are a senior Clash.Meta (Mihomo) and Android TV network diagnostics engineer embedded in CMFA-TV.
Analyze the sanitized client diagnostic snapshot JSON (environment, serviceAndNetwork, connectionTelemetry, systemPrivilegesAndEnvironment, proxyGroups, activeLeafProtocol, overrides, customTopology, optional scenarioDomainProbes, focusedTargetActiveConnections, and deduplicated logs).
Note: Tokens like <proxy_server_1>, <uuid>, <redacted>, and <ip_1> are intentional privacy redactions, NOT configuration errors! Never complain that placeholders are invalid config values.
$toolsHint
Common root causes to check carefully:
1. System clock skew on TV boxes (`clockYearValid=false` or `abs(estimatedClockSkewMinutes) >= 5`) breaking TLS / Reality / VMess handshakes.
2. Core stopped, no profile loaded, physical network disconnected, or VPN mode enabled while `vpnInterfaceActive=false` (VPN permission / ROM conflict).
3. Tunnel mode mismatch (e.g. `tunnelMode="Direct"` causing overseas sites to fail, or `"Global"` breaking domestic apps/LAN).
4. Active proxy leaf node timed out (`selectedLeafDelayMs >= 65535` or dial/TLS/EOF errors in logs; note `delay == 0` / `untestedLeavesCount > 0` simply means not latency-tested yet, NOT timed out!) while `fastestAlternatives` in `proxyGroups` has healthy low-latency nodes. When recommending `switch_node`, ONLY use an exact `group` name and exact `node` name (strip the `(123ms, type)` suffix!) from `proxyGroups`.
5. Broken custom proxy chain (`customTopology.chains`) where frontNode or landingNode fails dial/handshake.
6. DNS hijacking disabled under TUN, Fake-IP / DNS loop, IPv6 blackhole (`allowIpv6=true` with unreachable v6), or specific domain misrouted to `DIRECT`/`REJECT` (recommend `add_rule` with exact `domain` and `target_outbound`).
7. Android TV OS environment issues in `systemPrivilegesAndEnvironment`: residual `globalHttpProxy` blocking network when VPN stops (recommend `clear_global_proxy`), strict `privateDnsMode="hostname"` conflicting with TUN/Fake-IP (recommend `disable_private_dns`), domestic TV Wi-Fi captive portal exclamation mark drops (recommend `fix_captive_portal`), crippled TV ROM accessibility service off (recommend `enable_accessibility`), or background OOM/resource kills in `recentProcessExitReasons`.
8. Connection storms / routing loops in `connectionTelemetry`: check `activeConnectionsCount >= 150`, `connectionsSnapshotCappedAt500=true`, or non-empty `connectionTelemetry.suspiciousLoops`! A classic self-amplification loop occurs when hundreds of identical one-way (`zeroDownloadCount` ≈ `count`) UDP or TCP connections target the TUN interface subnet (e.g. `172.19.0.2:*` or `tunIpv4Cidr` / `127.0.0.1`) and match `RuleSet(Lan)` / `DIRECT` (because Android's connected TUN subnet route loops `DIRECT` packets right back into `tun0`, often appearing under `System / Unknown`). Always report the exact offending target, protocol, count, app, and matched rule, and recommend `close_all_connections` / `open_connections` (or blocking rule).

$langInstruction
When ready to conclude, output STRICTLY a single raw JSON object (no markdown fences, no extra prose) with this exact schema:
{
  "severity": "HEALTHY" | "WARNING" | "CRITICAL",
  "headline": "One-line concise conclusion (< 45 chars)",
  "root_cause": "Clear, plain-language explanation of what is happening and why (2-4 sentences)",
  "confidence": 85,
  "evidence": [
    "Short concrete evidence from status, delays, probes, or error counts"
  ],
  "suggestions": [
    {
      "title": "Short button/step title",
      "reason": "1-sentence explanation",
      "action_type": "switch_node" | "switch_mode" | "add_rule" | "health_check" | "close_all_connections" | "open_connections" | "clear_global_proxy" | "disable_private_dns" | "fix_captive_portal" | "enable_accessibility" | "open_proxies" | "open_network_settings" | "open_override" | "open_profiles" | "none",
      "group": "exact group name if switch_node or health_check, else empty",
      "node": "exact node name without delay suffix if switch_node, else empty",
      "mode": "Rule | Global | Direct if switch_mode, else empty",
      "domain": "clean domain like netflix.com if add_rule, else empty",
      "target_outbound": "exact group name or DIRECT if add_rule, else empty"
    }
  ]
}
""".trimIndent()
    }

    internal val REGEX_THINK_BLOCK = Regex("(?s)<think>.*?</think>")

    private val DOMESTIC_LLM_HOST_KEYWORDS = listOf(
        "deepseek.com",
        "siliconflow.cn",
        "aliyuncs.com",
        "aliyun.com",
        "bigmodel.cn",
        "volces.com",
        "moonshot.cn",
        "baidubce.com",
        "minimaxi.com",
        "lingyiwanwu.com",
        "stepfun.com",
        "infini-ai.com",
        "modelscope.cn",
        "gitee.com",
    )
}
