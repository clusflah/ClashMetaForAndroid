package com.github.kr328.clash.ai

import android.content.Context
import com.github.kr328.clash.ProxyDetailPayload
import com.github.kr328.clash.ProxyHttpProbePayload
import com.github.kr328.clash.core.model.ConnectionInfo
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.core.model.RuleMatchResult
import com.github.kr328.clash.core.model.RulesSnapshot
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.util.Locale

/**
 * Strictly read-only, SSRF-safe, privacy-sanitized diagnostic probe tools
 * that the LLM can invoke autonomously during multi-turn troubleshooting.
 */
object AiDiagnosticTools {

    private val json = Json { ignoreUnknownKeys = true }

    private const val PROBE_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    data class ToolExecutionOutput(
        val contentJson: String,
        val trace: AiToolTraceEntry,
    )

    fun buildOpenAiToolsSchema(context: Context): JSONArray = JSONArray().apply {
        val priv = SystemPrivilegeManager.inspect(context)
        put(
            toolDef(
                name = "match_domain_rule",
                description = "Test which Clash rule and outbound proxy chain a domain or IP matches, plus local DNS resolution.",
                properties = JSONObject()
                    .put("domain", propString("Domain name or public IP to test, e.g. api.netflix.com"))
                    .put("network", propString("TCP or UDP, defaults to TCP"))
                    .put("port", JSONObject().put("type", "integer").put("description", "Target port, defaults to 443")),
                required = listOf("domain"),
            )
        )
        put(
            toolDef(
                name = "probe_proxy_http",
                description = "Perform a live non-intrusive HTTP connectivity test through a specific Clash proxy group or node.",
                properties = JSONObject()
                    .put("proxy_name", propString("Exact proxy group or leaf node name from proxyGroups"))
                    .put("url", propString("Public http/https URL to test, e.g. https://www.gstatic.com/generate_204 or https://www.netflix.com")),
                required = listOf("proxy_name"),
            )
        )
        put(
            toolDef(
                name = "inspect_proxy_group",
                description = "Inspect a specific Clash proxy group, its selected node, leaf protocol metadata, and node latency list.",
                properties = JSONObject()
                    .put("group_name", propString("Exact proxy group name")),
                required = listOf("group_name"),
            )
        )
        put(
            toolDef(
                name = "list_active_connections",
                description = "Query currently active Clash tunnel connections with aggregated topTargets, topApps, and loop/storm anomaly summary, optionally filtered by domain, IP, protocol, app package, or rule keyword.",
                properties = JSONObject()
                    .put("keyword", propString("Optional filter keyword (domain, IP, TCP/UDP, app package name, or outbound)")),
                required = emptyList(),
            )
        )
        put(
            toolDef(
                name = "search_kernel_rules",
                description = "Search loaded Clash routing rules by domain/keyword/type and inspect hit counts or disabled status.",
                properties = JSONObject()
                    .put("keyword", propString("Search keyword, e.g. netflix, google, REJECT, DIRECT, GEOSITE")),
                required = listOf("keyword"),
            )
        )
        put(
            toolDef(
                name = "inspect_process_exit_and_sys_settings",
                description = "Inspect Android TV OS network settings (residual Global HTTP proxy, Private DNS, Captive Portal URLs, Doze battery whitelist) and historical process exit/OOM kill reasons.",
                properties = JSONObject(),
                required = emptyList(),
            )
        )
        if (priv.canDumpSystemServices) {
            put(
                toolDef(
                    name = "inspect_system_network_dump",
                    description = "Read underlying Android ConnectivityService dump (active default network validation, captive portal state, DNS/routes, VPN underlying networks) and policy routing table via DUMP/Shizuku privilege.",
                    properties = JSONObject(),
                    required = emptyList(),
                )
            )
        }
        if (priv.canReadSystemLogs) {
            put(
                toolDef(
                    name = "read_system_app_error_logs",
                    description = "Read recent Android system-wide warning/error logcat lines across external TV apps (e.g. SSL/TLS pinning failure, Cronet/ExoPlayer/OkHttp network errors, DNS failures) filtered by keyword.",
                    properties = JSONObject()
                        .put("keyword", propString("Optional package name, domain, or error keyword such as ssl, cronet, exoplayer, netflix")),
                    required = emptyList(),
                )
            )
        }
    }

    fun formatCallDisplay(name: String, rawArgs: String): String {
        val obj = runCatching { JSONObject(rawArgs) }.getOrNull() ?: return name
        val keyArg = obj.optString("domain")
            .ifBlank { obj.optString("proxy_name") }
            .ifBlank { obj.optString("group_name") }
            .ifBlank { obj.optString("keyword") }
        return if (keyArg.isNotBlank()) "$name($keyArg)" else name
    }

    suspend fun execute(
        context: Context,
        name: String,
        rawArgs: String,
        sanitizer: AiSanitizer,
    ): ToolExecutionOutput = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val args = runCatching {
            if (rawArgs.isBlank()) JSONObject() else JSONObject(rawArgs)
        }.getOrDefault(JSONObject())

        val (resultObj, argsSummary, resultSummary) = when (name) {
            "match_domain_rule" -> execMatchDomainRule(args, sanitizer)
            "probe_proxy_http" -> execProbeProxyHttp(args, sanitizer)
            "inspect_proxy_group" -> execInspectProxyGroup(args, sanitizer)
            "list_active_connections" -> execListActiveConnections(context, args, sanitizer)
            "search_kernel_rules" -> execSearchKernelRules(args, sanitizer)
            "inspect_process_exit_and_sys_settings" -> execInspectProcessExitAndSysSettings(context, sanitizer)
            "inspect_system_network_dump" -> execInspectSystemNetworkDump(context, sanitizer)
            "read_system_app_error_logs" -> execReadSystemAppErrorLogs(context, args, sanitizer)
            else -> Triple(
                JSONObject().put("ok", false).put("error", "Unknown tool: $name"),
                rawArgs.take(60),
                "unsupported tool",
            )
        }

        val elapsed = System.currentTimeMillis() - t0
        ToolExecutionOutput(
            contentJson = resultObj.toString(),
            trace = AiToolTraceEntry(
                toolName = name,
                argsSummary = argsSummary,
                resultSummary = resultSummary,
                durationMs = elapsed,
            )
        )
    }

    private suspend fun execMatchDomainRule(
        args: JSONObject,
        sanitizer: AiSanitizer,
    ): Triple<JSONObject, String, String> {
        val domain = args.optString("domain", "").trim().removePrefix("https://").removePrefix("http://").substringBefore('/')
        val network = args.optString("network", "TCP").trim().ifBlank { "TCP" }
        val port = args.optInt("port", 443).coerceIn(1, 65535)
        if (domain.isBlank()) {
            return Triple(JSONObject().put("ok", false).put("error", "Empty domain"), "", "error: empty domain")
        }

        val dnsIps = runCatching {
            InetAddress.getAllByName(domain).take(3).mapNotNull { it.hostAddress }
        }.getOrDefault(emptyList())

        val matchRes = withTimeoutOrNull(3500L) {
            runCatching {
                val raw = withClash { matchRuleJson(domain, network, port) }
                json.decodeFromString(RuleMatchResult.serializer(), raw)
            }.getOrNull()
        }

        val out = JSONObject()
            .put("domain", sanitizer.sanitizeText(domain))
            .put("network", network)
            .put("port", port)
            .put("dnsResolved", JSONArray(dnsIps.map { sanitizer.sanitizeText(it) }))

        val summary = if (matchRes != null && matchRes.ok) {
            val cleanChain = matchRes.chain.map { sanitizer.sanitizeText(it) }
            out.put("ok", true)
                .put("mode", matchRes.mode)
                .put("matched", matchRes.matched)
                .put("ruleType", matchRes.ruleType)
                .put("payload", sanitizer.sanitizeText(matchRes.payload))
                .put("proxy", sanitizer.sanitizeText(matchRes.proxy))
                .put("effectiveProxy", sanitizer.sanitizeText(matchRes.effectiveProxy))
                .put("chain", JSONArray(cleanChain))
            "${matchRes.ruleType}(${sanitizer.sanitizeText(matchRes.payload)}) → ${cleanChain.joinToString(" → ").ifBlank { matchRes.proxy }}"
        } else {
            val err = matchRes?.error?.ifBlank { "Clash core not running or match timeout" } ?: "match timeout"
            out.put("ok", false).put("error", sanitizer.sanitizeText(err))
            "failed: ${sanitizer.sanitizeText(err)}"
        }

        return Triple(out, "$domain:$port/$network", summary)
    }

    private suspend fun execProbeProxyHttp(
        args: JSONObject,
        sanitizer: AiSanitizer,
    ): Triple<JSONObject, String, String> {
        val proxyName = args.optString("proxy_name", "").trim()
        val rawUrl = args.optString("url", "https://www.gstatic.com/generate_204").trim()
            .ifBlank { "https://www.gstatic.com/generate_204" }

        if (proxyName.isBlank()) {
            return Triple(JSONObject().put("ok", false).put("error", "Empty proxy_name"), "", "error: empty proxy_name")
        }

        val parsedUrl = rawUrl.toHttpUrlOrNull()
        if (parsedUrl == null || isBlockedProbeHost(parsedUrl.host)) {
            return Triple(
                JSONObject().put("ok", false).put("error", "Only public http/https URLs are permitted for probes"),
                "$proxyName -> $rawUrl",
                "blocked non-public URL",
            )
        }

        val payload = withTimeoutOrNull(4500L) {
            runCatching {
                val raw = withClash { probeProxyHttpJson(proxyName, rawUrl, PROBE_UA, 3800, false) }
                json.decodeFromString(ProxyHttpProbePayload.serializer(), raw)
            }.getOrNull()
        }

        val out = JSONObject()
            .put("proxyName", sanitizer.sanitizeText(proxyName))
            .put("url", parsedUrl.host)

        val summary = if (payload != null) {
            out.put("ok", payload.ok)
                .put("statusCode", payload.statusCode)
                .put("latencyMs", payload.latencyMs)
            if (payload.location.isNotBlank()) {
                out.put("redirectLocation", sanitizer.sanitizeText(payload.location).take(120))
            }
            if (payload.error.isNotBlank()) {
                out.put("error", sanitizer.sanitizeText(payload.error).take(200))
            }
            if (payload.ok || payload.statusCode > 0) {
                "HTTP ${payload.statusCode} (${payload.latencyMs}ms)"
            } else {
                "FAIL: ${sanitizer.sanitizeText(payload.error).take(80)}"
            }
        } else {
            out.put("ok", false).put("error", "Probe timed out or core stopped")
            "timeout"
        }

        return Triple(out, "${sanitizer.sanitizeText(proxyName)}, ${parsedUrl.host}", summary)
    }

    private suspend fun execInspectProxyGroup(
        args: JSONObject,
        sanitizer: AiSanitizer,
    ): Triple<JSONObject, String, String> {
        val groupName = args.optString("group_name", "").trim()
        if (groupName.isBlank()) {
            return Triple(JSONObject().put("ok", false).put("error", "Empty group_name"), "", "error")
        }

        val res = withTimeoutOrNull(3000L) {
            runCatching {
                withClash {
                    val grp = queryProxyGroup(groupName, ProxySort.Default)
                    val detailRaw = queryProxyDetailJson(groupName)
                    val detail = runCatching {
                        json.decodeFromString(ProxyDetailPayload.serializer(), detailRaw)
                    }.getOrNull()
                    grp to detail
                }
            }.getOrNull()
        } ?: return Triple(
            JSONObject().put("ok", false).put("error", "Group not found or core stopped"),
            groupName,
            "not found",
        )

        val (grp, detail) = res
        detail?.addr?.substringBeforeLast(':')?.let { sanitizer.registerServerAddress(it) }
        detail?.leafAddr?.substringBeforeLast(':')?.let { sanitizer.registerServerAddress(it) }

        val sortedNodes = grp.proxies.sortedWith(
            compareByDescending<com.github.kr328.clash.core.model.Proxy> { it.name == grp.now }
                .thenBy { if (it.delay in 1..65534) it.delay else Int.MAX_VALUE }
        ).take(25)

        val nodesArr = JSONArray()
        sortedNodes.forEach { p ->
            nodesArr.put(
                JSONObject()
                    .put("name", sanitizer.sanitizeText(p.name))
                    .put("type", p.type)
                    .put("delayMs", p.delay)
                    .put("isGroup", p.isGroup)
            )
        }

        val out = JSONObject()
            .put("ok", true)
            .put("group", groupName)
            .put("type", grp.type)
            .put("selected", sanitizer.sanitizeText(grp.now))
            .put("nodes", nodesArr)

        if (detail != null && detail.found) {
            out.put("leafName", sanitizer.sanitizeText(detail.leafName))
                .put("leafType", detail.leafType)
                .put("udp", detail.udp)
                .put("dialerProxy", sanitizer.sanitizeText(detail.dialerProxy))
                .put("chain", JSONArray(detail.chain.map { sanitizer.sanitizeText(it) }))
        }

        val healthyCount = grp.proxies.count { !it.isGroup && it.delay in 1..65534 }
        return Triple(
            out,
            groupName,
            "now=${sanitizer.sanitizeText(grp.now)}, healthy=$healthyCount/${grp.proxies.size}",
        )
    }

    private suspend fun execListActiveConnections(
        context: Context,
        args: JSONObject,
        sanitizer: AiSanitizer,
    ): Triple<JSONObject, String, String> {
        val kw = args.optString("keyword", "").trim().lowercase(Locale.ROOT)
        val srvStore = ServiceStore(context)
        val conns = withTimeoutOrNull(3000L) {
            runCatching {
                val raw = withClash { queryConnectionsJson() }
                json.decodeFromString(ListSerializer(ConnectionInfo.serializer()), raw)
            }.getOrNull()
        }.orEmpty()

        val filtered = if (kw.isBlank()) {
            conns
        } else {
            conns.filter { c ->
                c.host.contains(kw, true) ||
                    c.sniffHost.contains(kw, true) ||
                    c.destinationIP.contains(kw, true) ||
                    c.sourceIP.contains(kw, true) ||
                    c.displayTarget.contains(kw, true) ||
                    c.network.contains(kw, true) ||
                    c.process.contains(kw, true) ||
                    c.packageKey.contains(kw, true) ||
                    c.rule.contains(kw, true) ||
                    c.rulePayload.contains(kw, true) ||
                    c.chains.any { it.contains(kw, true) }
            }
        }

        val telemetry = AiDiagnosticCollector.analyzeActiveConnections(
            liveConns = filtered,
            sanitizer = sanitizer,
            tunIpv4Cidr = srvStore.tunIpv4Cidr,
            tunIpv6Cidr = srvStore.tunIpv6Cidr,
            maxTopTargets = 10,
            maxTopApps = 8,
        )

        val arr = JSONArray()
        filtered.take(20).forEach { c ->
            arr.put(
                JSONObject()
                    .put("app", c.packageKey)
                    .put("target", sanitizer.sanitizeText(c.displayTarget))
                    .put("network", c.network)
                    .put("rule", sanitizer.sanitizeText(c.displayRule))
                    .put("chain", JSONArray(c.chains.reversed().map { sanitizer.sanitizeText(it) }))
                    .put("uploadBytes", c.upload)
                    .put("downloadBytes", c.download)
            )
        }

        val out = JSONObject()
            .put("ok", true)
            .put("totalFetched", conns.size)
            .put("snapshotCappedAt500", conns.size >= 500)
            .put("totalMatched", filtered.size)
            .put("summary", telemetry.jsonObject)
            .put("sampleConnections", arr)

        val topLoop = telemetry.suspiciousLoops.firstOrNull()
        val summaryStr = if (topLoop != null) {
            "${filtered.size} conns (loop: ${topLoop.network} ${topLoop.sanitizedTarget} x${topLoop.count})"
        } else {
            "${filtered.size}${if (conns.size >= 500) "+" else ""} active connections"
        }

        return Triple(out, kw.ifBlank { "all" }, summaryStr)
    }

    private suspend fun execSearchKernelRules(
        args: JSONObject,
        sanitizer: AiSanitizer,
    ): Triple<JSONObject, String, String> {
        val kw = args.optString("keyword", "").trim()
        if (kw.isBlank()) {
            return Triple(JSONObject().put("ok", false).put("error", "Empty keyword"), "", "empty keyword")
        }

        val snap = withTimeoutOrNull(3500L) {
            runCatching {
                val raw = withClash { queryRulesJson(kw) }
                json.decodeFromString(RulesSnapshot.serializer(), raw)
            }.getOrNull()
        }

        if (snap == null) {
            return Triple(JSONObject().put("ok", false).put("error", "Failed to query rules"), kw, "failed")
        }

        val arr = JSONArray()
        snap.rules.take(20).forEach { r ->
            arr.put(
                JSONObject()
                    .put("index", r.index)
                    .put("type", r.type)
                    .put("payload", sanitizer.sanitizeText(r.payload))
                    .put("proxy", sanitizer.sanitizeText(r.proxy))
                    .put("resolvedProxy", sanitizer.sanitizeText(r.resolvedProxy))
                    .put("hits", r.hitCount)
                    .put("disabled", r.disabled)
            )
        }

        val out = JSONObject()
            .put("ok", true)
            .put("totalRulesInProfile", snap.totalCount)
            .put("matchedRulesCount", snap.rules.size)
            .put("rules", arr)

        return Triple(out, kw, "${snap.rules.size} rules matched")
    }

    private fun execInspectProcessExitAndSysSettings(
        context: Context,
        sanitizer: AiSanitizer,
    ): Triple<JSONObject, String, String> {
        val snap = SystemPrivilegeManager.inspect(context)
        val exits = SystemPrivilegeManager.collectRecentProcessExitReasons(context)
        val out = JSONObject()
            .put("ok", true)
            .put("hasReadLogs", snap.hasReadLogs)
            .put("hasDump", snap.hasDump)
            .put("hasWriteSecureSettings", snap.hasWriteSecureSettings)
            .put("shizukuGranted", snap.shizukuGranted)
            .put("globalHttpProxy", sanitizer.sanitizeText(snap.globalHttpProxy))
            .put("privateDnsMode", snap.privateDnsMode)
            .put("privateDnsSpecifier", sanitizer.sanitizeText(snap.privateDnsSpecifier))
            .put("captivePortalMode", snap.captivePortalMode)
            .put("captivePortalHttpsUrl", sanitizer.sanitizeText(snap.captivePortalHttpsUrl))
            .put("batteryWhitelisted", snap.batteryWhitelisted)
            .put("accessibilityEnabled", snap.accessibilityEnabled)
            .put("recentProcessExitReasons", JSONArray(exits.map { sanitizer.sanitizeText(it) }))
        val summary = "proxy=${snap.globalHttpProxy.ifBlank { "none" }}, pdns=${snap.privateDnsMode}, exits=${exits.size}"
        return Triple(out, "os", summary)
    }

    private suspend fun execInspectSystemNetworkDump(
        context: Context,
        sanitizer: AiSanitizer,
    ): Triple<JSONObject, String, String> {
        val snap = SystemPrivilegeManager.inspect(context)
        if (!snap.canDumpSystemServices) {
            return Triple(
                JSONObject().put("ok", false).put("error", "DUMP or Shizuku permission not granted"),
                "dump",
                "permission not granted",
            )
        }
        val rawDump = SystemPrivilegeManager.dumpSystemNetworkAndRoutes(context)
        val sanitizedDump = sanitizer.sanitizeText(rawDump)
        val lineCount = if (sanitizedDump.isBlank()) 0 else sanitizedDump.lines().size
        val out = JSONObject()
            .put("ok", sanitizedDump.isNotBlank())
            .put("dump", sanitizedDump)
        return Triple(out, "connectivity+routes", "$lineCount lines")
    }

    private suspend fun execReadSystemAppErrorLogs(
        context: Context,
        args: JSONObject,
        sanitizer: AiSanitizer,
    ): Triple<JSONObject, String, String> {
        val kw = args.optString("keyword", "").trim()
        val snap = SystemPrivilegeManager.inspect(context)
        if (!snap.canReadSystemLogs) {
            return Triple(
                JSONObject().put("ok", false).put("error", "READ_LOGS or Shizuku permission not granted"),
                kw,
                "permission not granted",
            )
        }
        val lines = SystemPrivilegeManager.readSystemAppErrorLogs(context, kw)
            .map { sanitizer.sanitizeText(it) }
        val out = JSONObject()
            .put("ok", true)
            .put("keyword", sanitizer.sanitizeText(kw))
            .put("matchedCount", lines.size)
            .put("lines", JSONArray(lines))
        return Triple(out, kw.ifBlank { "*:W" }, "${lines.size} logcat lines")
    }

    private fun isBlockedProbeHost(host: String): Boolean {
        val h = host.lowercase(Locale.ROOT).trim('[', ']')
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h == "0.0.0.0" || h == "::1") {
            return true
        }
        val parts = h.split('.')
        if (parts.size == 4) {
            val a = parts[0].toIntOrNull() ?: return false
            val b = parts[1].toIntOrNull() ?: return false
            if (a == 127 || a == 10 || a == 0 || (a == 192 && b == 168) || (a == 172 && b in 16..31) || (a == 169 && b == 254)) {
                return true
            }
        }
        return false
    }

    private fun propString(desc: String): JSONObject =
        JSONObject().put("type", "string").put("description", desc)

    private fun toolDef(
        name: String,
        description: String,
        properties: JSONObject,
        required: List<String>,
    ): JSONObject = JSONObject()
        .put("type", "function")
        .put(
            "function",
            JSONObject()
                .put("name", name)
                .put("description", description)
                .put(
                    "parameters",
                    JSONObject()
                        .put("type", "object")
                        .put("properties", properties)
                        .put("required", JSONArray(required))
                )
        )
}
