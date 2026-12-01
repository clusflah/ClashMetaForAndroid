package com.github.kr328.clash.ai

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import androidx.core.content.getSystemService
import com.github.kr328.clash.DiagStatus
import com.github.kr328.clash.LogcatService
import com.github.kr328.clash.ProxyDetailPayload
import com.github.kr328.clash.ProxyHttpProbePayload
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.bridge.Bridge
import com.github.kr328.clash.core.model.ConnectionInfo
import com.github.kr328.clash.core.model.LogMessage
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.core.model.RuleMatchResult
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.design.model.LogFile
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.extractQuickRuleSeedFromLog
import com.github.kr328.clash.log.LogcatReader
import com.github.kr328.clash.log.SystemLogcat
import com.github.kr328.clash.remote.StatusClient
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.util.AppUpdateManager
import com.github.kr328.clash.util.ForegroundAppTracker
import com.github.kr328.clash.util.logsDir
import com.github.kr328.clash.util.withClash
import com.github.kr328.clash.util.withProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.math.abs

object AiDiagnosticCollector {

    private const val MAX_VALID_DELAY = 65535
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun listRecentCandidates(
        context: Context,
        seedLogs: Pair<List<LogMessage>, String>? = null,
    ): List<AiTargetCandidate> = withContext(Dispatchers.IO) {
        val result = LinkedHashMap<String, AiTargetCandidate>()

        // 1. Foreground external app if tracked by Accessibility
        val fgPkg = ForegroundAppTracker.lastTargetAppPackage.trim()
        if (fgPkg.isNotBlank() && fgPkg != context.packageName) {
            val label = ForegroundAppTracker.lastTargetAppLabel.ifBlank { fgPkg }
            result[fgPkg] = AiTargetCandidate(
                domainOrPkg = fgPkg,
                subtitle = "App · $label",
                isAppPackage = true,
            )
        }

        // 2. Active connections domains & app packages
        val conns = withTimeoutOrNull(2000L) {
            runCatching {
                val raw = withClash { queryConnectionsJson() }
                json.decodeFromString(ListSerializer(ConnectionInfo.serializer()), raw)
            }.getOrNull()
        }.orEmpty()

        for (c in conns) {
            val host = c.host.ifBlank { c.sniffHost }.trim().lowercase(Locale.ROOT)
            if (host.isNotBlank() && host.contains('.')) {
                if (!result.containsKey(host)) {
                    result[host] = AiTargetCandidate(
                        domainOrPkg = host,
                        subtitle = "${c.packageKey} → ${c.outboundNode}",
                        isAppPackage = false,
                    )
                }
            }
            if (result.size >= 14) break
        }

        // 3. Recent log hosts
        if (result.size < 14) {
            val (logs, _) = resolveRecentLogs(context, seedLogs)
            for (msg in logs.asReversed()) {
                val seed = extractQuickRuleSeedFromLog(msg.message) ?: continue
                val h = seed.host.trim().lowercase(Locale.ROOT)
                if (h.isNotBlank() && !result.containsKey(h)) {
                    result[h] = AiTargetCandidate(
                        domainOrPkg = h,
                        subtitle = seed.currentOutbound.ifBlank { msg.level.name },
                        isAppPackage = false,
                    )
                }
                if (result.size >= 16) break
            }
        }

        result.values.toList()
    }

    suspend fun collect(
        context: Context,
        scenario: AiScenario,
        strictSanitize: Boolean,
        customTargetQuery: String = "",
        seedLogs: Pair<List<LogMessage>, String>? = null,
    ): AiCollectedBundle = withContext(Dispatchers.IO) {
        val sanitizer = AiSanitizer(strict = strictSanitize)
        val uiStore = UiStore(context)
        val srvStore = ServiceStore(context)
        val preChecks = mutableListOf<AiPreCheckItem>()
        val root = JSONObject()

        // 0. Device & Clock Metadata
        val nowMs = System.currentTimeMillis()
        val clockFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US)
        val formattedClock = clockFmt.format(Date(nowMs))
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val currentYear = cal.get(Calendar.YEAR)

        val physicalNet = findUnderlyingPhysicalNetwork(context)
        val netTimeSkewMin = probeNetworkClockSkewMinutes(physicalNet, nowMs)

        val clockPreCheck = when {
            currentYear < 2025 -> AiPreCheckItem(
                title = context.getString(DesignR.string.opt_ai_precheck_clock),
                status = DiagStatus.FAIL,
                summary = context.getString(DesignR.string.opt_ai_precheck_clock_fail, formattedClock),
            )
            netTimeSkewMin != null && abs(netTimeSkewMin) >= 5L -> AiPreCheckItem(
                title = context.getString(DesignR.string.opt_ai_precheck_clock),
                status = if (abs(netTimeSkewMin) >= 15L) DiagStatus.FAIL else DiagStatus.WARN,
                summary = context.getString(DesignR.string.opt_ai_precheck_clock_skew, abs(netTimeSkewMin)),
                detail = formattedClock,
            )
            else -> AiPreCheckItem(
                title = context.getString(DesignR.string.opt_ai_precheck_clock),
                status = DiagStatus.PASS,
                summary = context.getString(DesignR.string.opt_ai_precheck_clock_ok, formattedClock),
            )
        }
        preChecks.add(clockPreCheck)

        val envObj = JSONObject()
            .put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            .put("sdkInt", Build.VERSION.SDK_INT)
            .put("abi", AppUpdateManager.primaryAbi())
            .put("appRelease", AppUpdateManager.currentReleaseTag())
            .put("coreVersion", runCatching { Bridge.nativeCoreVersion() }.getOrDefault("unknown"))
            .put("localTime", formattedClock)
            .put("clockYearValid", currentYear >= 2025)
            .put("estimatedClockSkewMinutes", netTimeSkewMin ?: JSONObject.NULL)
            .put("scenario", scenario.name)

        val trimmedTarget = customTargetQuery.trim()
        if (trimmedTarget.isNotBlank()) {
            envObj.put("userRequestedFocusTarget", trimmedTarget)
        }
        root.put("environment", envObj)

        // 1. Core, Profile & Network Transport State
        val statusSnap = StatusClient(context).queryRunningAndProfile()
        val running = statusSnap?.first ?: false
        val activeProfile = withTimeoutOrNull(2000L) {
            runCatching { withProfile { queryActive() } }.getOrNull()
        }
        if (activeProfile != null) {
            sanitizer.registerSecret(activeProfile.source)
            sanitizer.registerSecret(activeProfile.ageSecretKey)
        }

        val cm = context.getSystemService<ConnectivityManager>()
        val hasVpnInterface = cm?.allNetworks?.any {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        } == true
        val physicalCaps = physicalNet?.let { cm?.getNetworkCapabilities(it) }
        val physicalTransport = when {
            physicalCaps == null -> "none"
            physicalCaps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            physicalCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            physicalCaps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            else -> "other"
        }
        val activeDnsServers = cm?.activeNetwork?.let { cm.getLinkProperties(it) }
            ?.dnsServers
            ?.mapNotNull { it.hostAddress }
            .orEmpty()

        var tunnelMode: TunnelState.Mode = TunnelState.Mode.Rule
        var liveConns: List<ConnectionInfo> = emptyList()
        val groupsJson = JSONArray()
        var activeNodeProtocolJson: JSONObject? = null
        var overrideSummaryJson = JSONObject()
        var topologySummaryJson = JSONObject()
        val domainProbesJson = JSONArray()
        val focusedTargetConnectionsJson = JSONArray()

        var primaryGroupName = ""
        var primarySelectedNode = ""
        var primarySelectedDelay = 0
        var healthyCandidateCount = 0
        var totalGroupCount = 0

        if (running) {
            withTimeoutOrNull(4500L) {
                runCatching {
                    withClash {
                        runCatching { tunnelMode = queryTunnelState().mode }

                        // Register custom topology server hosts for sanitization + summarize chains
                        runCatching {
                            val topo = queryCustomTopology()
                            topo.nodes.forEach { n ->
                                sanitizer.registerServerAddress(n.server)
                                sanitizer.registerSecret(n.sourceUri)
                            }
                            val chainsArr = JSONArray()
                            topo.chains.forEach { ch ->
                                chainsArr.put(
                                    JSONObject()
                                        .put("name", sanitizer.sanitizeText(ch.name))
                                        .put("frontNode", sanitizer.sanitizeText(ch.frontNode))
                                        .put("landingNode", sanitizer.sanitizeText(ch.landingNode))
                                        .put("enabled", ch.enabled)
                                        .put("targetGroup", ch.targetGroup)
                                )
                            }
                            topologySummaryJson = JSONObject()
                                .put("customNodesCount", topo.nodes.size)
                                .put("chains", chainsArr)
                        }

                        // Summarize proxy groups & candidate delays
                        runCatching {
                            val names = queryProxyGroupNames(false).take(8)
                            totalGroupCount = names.size
                            names.forEachIndexed { idx, gName ->
                                val group = queryProxyGroup(gName, ProxySort.Default)
                                val validProxies = group.proxies.filter { !it.isGroup && it.delay in 1 until MAX_VALID_DELAY }
                                val timedOutCount = group.proxies.count { !it.isGroup && it.delay >= MAX_VALID_DELAY }
                                val untestedCount = group.proxies.count { !it.isGroup && it.delay <= 0 }
                                val fastestCandidates = validProxies
                                    .sortedBy { it.delay }
                                    .take(3)
                                    .map { "${sanitizer.sanitizeText(it.name)} (${it.delay}ms, ${it.type})" }

                                val currentProxy = group.proxies.firstOrNull { it.name == group.now }
                                val leafDelay = resolveGroupLeafDelay(gName)

                                if (idx == 0) {
                                    primaryGroupName = gName
                                    primarySelectedNode = group.now
                                    primarySelectedDelay = leafDelay
                                    healthyCandidateCount = validProxies.size
                                }

                                groupsJson.put(
                                    JSONObject()
                                        .put("group", gName)
                                        .put("type", group.type)
                                        .put("selected", sanitizer.sanitizeText(group.now))
                                        .put("selectedType", currentProxy?.type ?: "")
                                        .put("selectedLeafDelayMs", leafDelay)
                                        .put("totalLeaves", group.proxies.count { !it.isGroup })
                                        .put("healthyLeavesCount", validProxies.size)
                                        .put("timeoutLeavesCount", timedOutCount)
                                        .put("untestedLeavesCount", untestedCount)
                                        .put("fastestAlternatives", JSONArray(fastestCandidates))
                                )
                            }
                        }

                        // Inspect active leaf node protocol details via ProxyDetailPayload (strip real server addr!)
                        runCatching {
                            if (primaryGroupName.isNotBlank()) {
                                val rawDetail = queryProxyDetailJson(primaryGroupName)
                                if (rawDetail.isNotBlank()) {
                                    val detail = json.decodeFromString(ProxyDetailPayload.serializer(), rawDetail)
                                    if (detail.found) {
                                        detail.addr.substringBeforeLast(':').takeIf { it.isNotBlank() }?.let {
                                            sanitizer.registerServerAddress(it)
                                        }
                                        detail.leafAddr.substringBeforeLast(':').takeIf { it.isNotBlank() }?.let {
                                            sanitizer.registerServerAddress(it)
                                        }
                                        val leafPort = detail.leafAddr.substringAfterLast(':', "").toIntOrNull()
                                            ?: detail.addr.substringAfterLast(':', "").toIntOrNull()
                                            ?: 0
                                        activeNodeProtocolJson = JSONObject()
                                            .put("leafName", sanitizer.sanitizeText(detail.leafName.ifBlank { detail.name }))
                                            .put("type", detail.leafType.ifBlank { detail.type })
                                            .put("port", leafPort)
                                            .put("udp", detail.udp)
                                            .put("xudp", detail.xudp)
                                            .put("uot", detail.uot)
                                            .put("smux", detail.smux)
                                            .put("dialerProxy", sanitizer.sanitizeText(detail.dialerProxy))
                                            .put("chain", JSONArray(detail.chain.map { sanitizer.sanitizeText(it) }))
                                    }
                                }
                            }
                        }

                        // Active connections
                        runCatching {
                            val connsRaw = queryConnectionsJson()
                            liveConns = json.decodeFromString(ListSerializer(ConnectionInfo.serializer()), connsRaw)
                        }

                        // Overrides summary
                        runCatching {
                            val ext = queryExtendedOverride()
                            val sessionOv = queryOverride(Clash.OverrideSlot.Session)
                            overrideSummaryJson = JSONObject()
                                .put("extendedEnabled", ext.enabled)
                                .put("dnsTemplate", ext.dnsTemplate.ifBlank { "none" })
                                .put("preferMrsBinary", ext.preferMrsBinary)
                                .put("prependRulesCount", ext.prependRules.size)
                                .put("appendRulesCount", ext.appendRules.size)
                                .put("quickRules", JSONArray(ext.quickRules.take(20).map { sanitizer.sanitizeText(it) }))
                                .put("hasMergeYaml", ext.mergeYaml.isNotBlank())
                                .put("sessionModeOverride", sessionOv.mode?.name ?: "none")
                        }
                    }
                }
            }

            // Build probe domain list from scenario OR customTargetQuery
            val domainsToProbe = LinkedHashSet<String>()
            domainsToProbe.addAll(scenario.probeDomains)

            if (trimmedTarget.isNotBlank()) {
                val cleanTarget = trimmedTarget
                    .removePrefix("https://")
                    .removePrefix("http://")
                    .substringBefore('/')
                    .substringBefore(':')
                    .trim()

                // Check if target matches any active app connections
                val matchingConns = liveConns.filter { c ->
                    c.packageKey.equals(cleanTarget, ignoreCase = true) ||
                        c.process.contains(cleanTarget, ignoreCase = true) ||
                        c.host.contains(cleanTarget, ignoreCase = true) ||
                        c.sniffHost.contains(cleanTarget, ignoreCase = true)
                }
                matchingConns.take(12).forEach { c ->
                    focusedTargetConnectionsJson.put(
                        JSONObject()
                            .put("app", c.packageKey)
                            .put("target", sanitizer.sanitizeText(c.displayTarget))
                            .put("network", c.network)
                            .put("rule", sanitizer.sanitizeText(c.displayRule))
                            .put("chain", JSONArray(c.chains.reversed().map { sanitizer.sanitizeText(it) }))
                            .put("upBytes", c.upload)
                            .put("downBytes", c.download)
                    )
                    val connHost = c.host.ifBlank { c.sniffHost }.trim()
                    if (connHost.isNotBlank() && domainsToProbe.size < 4) {
                        domainsToProbe.add(connHost)
                    }
                }

                // If user entered a domain directly (not just a package name with active hosts)
                if (cleanTarget.contains('.') && matchingConns.none { it.packageKey.equals(cleanTarget, ignoreCase = true) }) {
                    domainsToProbe.add(cleanTarget)
                }
            }

            for (domain in domainsToProbe.take(4)) {
                val probeObj = JSONObject().put("domain", domain)
                val dnsIps = runCatching {
                    InetAddress.getAllByName(domain).take(2).mapNotNull { it.hostAddress }
                }.getOrDefault(emptyList())
                probeObj.put("dnsResolved", JSONArray(dnsIps.map { sanitizer.sanitizeText(it) }))

                withTimeoutOrNull(4200L) {
                    runCatching {
                        withClash {
                            val matchRaw = matchRuleJson(domain, "TCP", 443)
                            if (matchRaw.isNotBlank()) {
                                val m = json.decodeFromString(RuleMatchResult.serializer(), matchRaw)
                                if (m.ok) {
                                    val effectiveOut = m.effectiveProxy.ifBlank { m.proxy }
                                    probeObj.put("matchedRule", "${m.ruleType}(${sanitizer.sanitizeText(m.payload)})")
                                    probeObj.put("routedOutbound", sanitizer.sanitizeText(effectiveOut))
                                    probeObj.put("chain", JSONArray(m.chain.map { sanitizer.sanitizeText(it) }))

                                    val probeProxy = m.proxy.ifBlank { primaryGroupName }
                                    if (probeProxy.isNotBlank() && !probeProxy.equals("REJECT", true)) {
                                        val httpRaw = probeProxyHttpJson(
                                            proxyName = probeProxy,
                                            rawUrl = "https://$domain",
                                            userAgent = "Mozilla/5.0",
                                            timeoutMs = 3400,
                                            followRedirects = false,
                                        )
                                        if (httpRaw.isNotBlank()) {
                                            val hp = json.decodeFromString(ProxyHttpProbePayload.serializer(), httpRaw)
                                            probeObj.put("httpOk", hp.ok)
                                            probeObj.put("httpStatus", hp.statusCode)
                                            probeObj.put("httpLatencyMs", hp.latencyMs)
                                            if (hp.error.isNotBlank()) {
                                                probeObj.put("httpError", sanitizer.sanitizeText(hp.error))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                domainProbesJson.put(probeObj)
            }
        }

        // Core pre-check item
        val profileLabel = statusSnap?.second ?: activeProfile?.name ?: "none"
        val coreStatus = when {
            activeProfile == null && statusSnap?.second == null -> DiagStatus.FAIL
            !running -> DiagStatus.WARN
            uiStore.enableVpn && !hasVpnInterface -> DiagStatus.FAIL
            physicalTransport == "none" -> DiagStatus.FAIL
            else -> DiagStatus.PASS
        }
        val coreSummary = when {
            activeProfile == null && statusSnap?.second == null -> context.getString(DesignR.string.opt_diag_no_profile_sum)
            !running -> context.getString(DesignR.string.opt_diag_stopped_sum, profileLabel)
            uiStore.enableVpn && !hasVpnInterface -> context.getString(DesignR.string.opt_diag_vpn_missing_sum)
            else -> "${tunnelMode.name} · TUN=${uiStore.enableVpn} · Physical=$physicalTransport"
        }
        val connTelemetry = if (running) {
            analyzeActiveConnections(
                liveConns = liveConns,
                sanitizer = sanitizer,
                tunIpv4Cidr = srvStore.tunIpv4Cidr,
                tunIpv6Cidr = srvStore.tunIpv6Cidr,
            )
        } else null
        val activeConnsLabel = if (connTelemetry?.cappedAt500 == true) "${liveConns.size}+" else liveConns.size.toString()

        preChecks.add(
            AiPreCheckItem(
                title = context.getString(DesignR.string.opt_ai_precheck_core),
                status = coreStatus,
                summary = coreSummary,
                detail = "DNS Hijack=${srvStore.dnsHijacking}, IPv6=${srvStore.allowIpv6}, LowMem=${srvStore.tvLowMemoryMode}, ActiveConns=$activeConnsLabel",
            )
        )

        // Node health pre-check item
        if (running && totalGroupCount > 0) {
            val nodeDead = primarySelectedDelay >= MAX_VALID_DELAY
            val nodeStatus = when {
                nodeDead && healthyCandidateCount == 0 -> DiagStatus.FAIL
                nodeDead -> DiagStatus.WARN
                else -> DiagStatus.PASS
            }
            val delayStr = when {
                primarySelectedDelay in 1 until MAX_VALID_DELAY -> "${primarySelectedDelay}ms"
                primarySelectedDelay >= MAX_VALID_DELAY -> "TIMEOUT"
                else -> "untested"
            }
            preChecks.add(
                AiPreCheckItem(
                    title = context.getString(DesignR.string.opt_ai_precheck_nodes),
                    status = nodeStatus,
                    summary = "$primaryGroupName → ${sanitizer.sanitizeText(primarySelectedNode)} ($delayStr)",
                    detail = "Groups=$totalGroupCount, HealthyLeavesInPrimary=$healthyCandidateCount",
                )
            )
        }

        // Connection load & routing loop pre-check item
        if (running && connTelemetry != null) {
            val topLoop = connTelemetry.suspiciousLoops.firstOrNull()
            val connStatus = when {
                connTelemetry.cappedAt500 ||
                    connTelemetry.totalFetched >= 300 ||
                    connTelemetry.suspiciousLoops.any { it.isTunOrLoopback || it.count >= 50 } -> DiagStatus.FAIL
                connTelemetry.totalFetched >= 150 || connTelemetry.suspiciousLoops.isNotEmpty() -> DiagStatus.WARN
                else -> DiagStatus.PASS
            }
            val connSummary = when {
                topLoop != null -> context.getString(
                    DesignR.string.opt_ai_precheck_conns_loop,
                    activeConnsLabel,
                    topLoop.network,
                    topLoop.sanitizedTarget,
                    topLoop.count,
                )
                connStatus != DiagStatus.PASS -> context.getString(
                    DesignR.string.opt_ai_precheck_conns_high,
                    activeConnsLabel,
                )
                else -> context.getString(
                    DesignR.string.opt_ai_precheck_conns_ok,
                    connTelemetry.totalFetched,
                )
            }
            val connDetail = when {
                topLoop != null -> buildString {
                    append("Rule=${topLoop.sanitizedRule} → ${topLoop.sanitizedOutbound}")
                    append(", App=${topLoop.topApp}")
                    append(", ZeroDown=${topLoop.zeroDownloadCount}/${topLoop.count}")
                    append(", Up=${formatShortBytes(topLoop.totalUploadBytes)}")
                    if (topLoop.isTunOrLoopback) append(" [TUN/Loopback]")
                }
                connTelemetry.topTargets.isNotEmpty() -> {
                    val t = connTelemetry.topTargets.first()
                    "Top=${t.network} ${t.sanitizedTarget} (×${t.count}), UDP=${connTelemetry.udpCount}, TCP=${connTelemetry.tcpCount}"
                }
                else -> ""
            }
            preChecks.add(
                AiPreCheckItem(
                    title = context.getString(DesignR.string.opt_ai_precheck_conns),
                    status = connStatus,
                    summary = connSummary,
                    detail = connDetail,
                )
            )
        }

        root.put(
            "serviceAndNetwork",
            JSONObject()
                .put("clashRunning", running)
                .put("profileLoaded", activeProfile != null || statusSnap?.second != null)
                .put("profileType", activeProfile?.type?.name ?: "unknown")
                .put("tunnelMode", tunnelMode.name)
                .put("vpnModeEnabled", uiStore.enableVpn)
                .put("vpnInterfaceActive", hasVpnInterface)
                .put("physicalTransport", physicalTransport)
                .put("dnsHijacking", srvStore.dnsHijacking)
                .put("bypassPrivateNetwork", srvStore.bypassPrivateNetwork)
                .put("allowIpv6", srvStore.allowIpv6)
                .put("tunStack", srvStore.tunStackMode)
                .put("tunIpv4Cidr", srvStore.tunIpv4Cidr)
                .put("tunIpv6Cidr", srvStore.tunIpv6Cidr)
                .put("tunMtu", srvStore.tunMtu)
                .put("tvLowMemoryMode", srvStore.tvLowMemoryMode)
                .put("delayTestMode", srvStore.delayTestMode)
                .put("delayTestUrl", sanitizer.sanitizeText(srvStore.delayTestUrl))
                .put("accessControlMode", srvStore.accessControlMode.name)
                .put("accessControlAppsCount", srvStore.accessControlPackages.size)
                .put("activeDnsServers", JSONArray(activeDnsServers.map { sanitizer.sanitizeText(it) }))
                .put("activeConnectionsCount", liveConns.size)
                .put("connectionsSnapshotCappedAt500", connTelemetry?.cappedAt500 ?: false)
        )
        if (connTelemetry != null) {
            root.put("connectionTelemetry", connTelemetry.jsonObject)
        }
        root.put("proxyGroups", groupsJson)
        if (activeNodeProtocolJson != null) {
            root.put("activeLeafProtocol", activeNodeProtocolJson)
        }
        root.put("overrides", overrideSummaryJson)
        root.put("customTopology", topologySummaryJson)
        if (domainProbesJson.length() > 0) {
            root.put("scenarioDomainProbes", domainProbesJson)
        }
        if (focusedTargetConnectionsJson.length() > 0) {
            root.put("focusedTargetActiveConnections", focusedTargetConnectionsJson)
        }

        // 1b. Android TV System Privileges, OS Settings & Historical Exit Reasons
        val privSnap = SystemPrivilegeManager.inspect(context)
        val recentExitReasons = SystemPrivilegeManager.collectRecentProcessExitReasons(context)
        root.put(
            "systemPrivilegesAndEnvironment",
            JSONObject()
                .put("hasReadLogs", privSnap.hasReadLogs)
                .put("hasDump", privSnap.hasDump)
                .put("hasWriteSecureSettings", privSnap.hasWriteSecureSettings)
                .put("shizukuRunning", privSnap.shizukuRunning)
                .put("shizukuGranted", privSnap.shizukuGranted)
                .put("globalHttpProxy", sanitizer.sanitizeText(privSnap.globalHttpProxy))
                .put("privateDnsMode", privSnap.privateDnsMode)
                .put("privateDnsSpecifier", sanitizer.sanitizeText(privSnap.privateDnsSpecifier))
                .put("captivePortalMode", privSnap.captivePortalMode)
                .put("captivePortalHttpsUrl", sanitizer.sanitizeText(privSnap.captivePortalHttpsUrl))
                .put("batteryOptimizationWhitelisted", privSnap.batteryWhitelisted)
                .put("accessibilityServiceEnabled", privSnap.accessibilityEnabled)
                .put("recentProcessExitReasons", JSONArray(recentExitReasons.map { sanitizer.sanitizeText(it) }))
        )

        val stuckGlobalProxy = privSnap.globalHttpProxy.isNotBlank() && !running
        val strictPrivateDnsConflict = running && uiStore.enableVpn &&
            privSnap.privateDnsMode.equals("hostname", ignoreCase = true)
        val recentCriticalKill = recentExitReasons.firstOrNull()?.let {
            it.contains("LOW_MEMORY_KILLER_OOM") ||
                it.contains("EXCESSIVE_CPU_OR_RAM") ||
                it.contains("NATIVE_CRASH")
        } == true

        val privModeLabel = when {
            privSnap.hasAllPermanent -> "ADB-Perm(3/3)"
            privSnap.shizukuGranted -> "Shizuku-Live"
            privSnap.permanentGrantedCount > 0 -> "ADB-Perm(${privSnap.permanentGrantedCount}/3)"
            else -> "Sandbox"
        }
        val sysEnvStatus = when {
            stuckGlobalProxy -> DiagStatus.FAIL
            strictPrivateDnsConflict || recentCriticalKill -> DiagStatus.WARN
            else -> DiagStatus.PASS
        }
        val sysEnvSummary = when {
            stuckGlobalProxy -> "Residual HTTP Proxy: ${sanitizer.sanitizeText(privSnap.globalHttpProxy)}"
            strictPrivateDnsConflict -> "Private DNS (${privSnap.privateDnsMode}) conflicts with TUN/Fake-IP"
            recentCriticalKill -> "Recent OS Kill: ${sanitizer.sanitizeText(recentExitReasons.first()).take(90)}"
            else -> "Mode=$privModeLabel · DozeWhitelist=${privSnap.batteryWhitelisted} · GlobalProxy=${privSnap.globalHttpProxy.ifBlank { "none" }}"
        }
        val sysEnvDetail = buildString {
            append("PrivateDNS=${privSnap.privateDnsMode}, A11y=${privSnap.accessibilityEnabled}")
            recentExitReasons.firstOrNull()?.let {
                append(" · LastExit=${sanitizer.sanitizeText(it)}")
            }
        }
        preChecks.add(
            AiPreCheckItem(
                title = context.getString(DesignR.string.opt_ai_precheck_sys_env),
                status = sysEnvStatus,
                summary = sysEnvSummary,
                detail = sysEnvDetail,
            )
        )

        // 2. Collect, Deduplicate & Sanitize Logs
        val (rawLogs, logSource) = resolveRecentLogs(context, seedLogs)
        val errorCount = rawLogs.count { it.level == LogMessage.Level.Error }
        val warnCount = rawLogs.count { it.level == LogMessage.Level.Warning }

        data class AggEntry(
            val level: String,
            var count: Int,
            var latestTime: String,
            val sample: String,
        )

        val timeShortFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
        val aggregatedIssues = LinkedHashMap<String, AggEntry>()
        for (msg in rawLogs) {
            if (msg.level != LogMessage.Level.Error && msg.level != LogMessage.Level.Warning) continue
            val sanitizedMsg = sanitizer.sanitizeText(msg.message)
            val key = "${msg.level.name}|${sanitizer.normalizeLogTemplate(sanitizedMsg)}"
            val ts = timeShortFmt.format(msg.time)
            val existing = aggregatedIssues[key]
            if (existing != null) {
                existing.count++
                existing.latestTime = ts
            } else {
                aggregatedIssues[key] = AggEntry(
                    level = msg.level.name,
                    count = 1,
                    latestTime = ts,
                    sample = sanitizedMsg.take(260),
                )
            }
        }

        val topIssuesArr = JSONArray()
        aggregatedIssues.values
            .sortedWith(compareByDescending<AggEntry> { it.level == "Error" }.thenByDescending { it.count })
            .take(22)
            .forEach { item ->
                topIssuesArr.put(
                    JSONObject()
                        .put("level", item.level)
                        .put("count", item.count)
                        .put("latestTime", item.latestTime)
                        .put("message", item.sample)
                )
            }

        val recentTailArr = JSONArray()
        val matchingLogs = if (trimmedTarget.isNotBlank()) {
            rawLogs.filter { it.message.contains(trimmedTarget, ignoreCase = true) }
        } else emptyList()
        val timelineSource = if (matchingLogs.isNotEmpty()) {
            (matchingLogs.takeLast(20) + rawLogs.filter { it.level != LogMessage.Level.Debug }.takeLast(15)).distinct()
        } else {
            rawLogs.filter { it.level != LogMessage.Level.Debug }.takeLast(if (scenario == AiScenario.LOGS_ONLY) 40 else 24)
        }
        timelineSource.forEach { msg ->
            recentTailArr.put(
                JSONObject()
                    .put("time", timeShortFmt.format(msg.time))
                    .put("level", msg.level.name)
                    .put("message", sanitizer.sanitizeText(msg.message).take(240))
            )
        }

        val crashTail = runCatching {
            SystemLogcat.dumpCrash()
                .lineSequence()
                .filter { it.isNotBlank() }
                .toList()
                .takeLast(18)
                .map { sanitizer.sanitizeText(it).take(220) }
        }.getOrDefault(emptyList())

        val sysAppWarnTail = if (privSnap.canReadSystemLogs) {
            runCatching {
                SystemPrivilegeManager.readSystemAppErrorLogs(context, trimmedTarget)
                    .takeLast(16)
                    .map { sanitizer.sanitizeText(it).take(220) }
            }.getOrDefault(emptyList())
        } else emptyList()

        root.put(
            "logs",
            JSONObject()
                .put("source", logSource)
                .put("totalCaptured", rawLogs.size)
                .put("errorCount", errorCount)
                .put("warningCount", warnCount)
                .put("deduplicatedErrorsAndWarnings", topIssuesArr)
                .put("recentTimeline", recentTailArr)
                .put("systemLogcatTail", JSONArray(crashTail))
                .apply {
                    if (sysAppWarnTail.isNotEmpty()) {
                        put("systemWideAppErrors", JSONArray(sysAppWarnTail))
                    }
                }
        )

        preChecks.add(
            AiPreCheckItem(
                title = context.getString(DesignR.string.opt_ai_precheck_logs),
                status = if (errorCount > 0) DiagStatus.WARN else DiagStatus.PASS,
                summary = "Source=$logSource · Total=${rawLogs.size} · Error=$errorCount · Warn=$warnCount",
                detail = aggregatedIssues.values.firstOrNull()?.let { "[${it.level} x${it.count}] ${it.sample}" }.orEmpty(),
            )
        )

        AiCollectedBundle(
            preChecks = preChecks,
            sanitizedPayloadJson = root.toString(2),
            sanitizer = sanitizer,
            errorLogCount = errorCount,
            warnLogCount = warnCount,
            totalLogCount = rawLogs.size,
        )
    }

    fun findUnderlyingPhysicalNetwork(context: Context): Network? {
        val cm = context.getSystemService<ConnectivityManager>() ?: return null
        val candidates = cm.allNetworks.mapNotNull { net ->
            val caps = runCatching { cm.getNetworkCapabilities(net) }.getOrNull() ?: return@mapNotNull null
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return@mapNotNull null
            val rank = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 1
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 2
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> 3
                else -> 4
            }
            rank to net
        }
        return candidates.minByOrNull { it.first }?.second
    }

    private fun probeNetworkClockSkewMinutes(physicalNet: Network?, localNowMs: Long): Long? {
        val probeUrls = listOf(
            "http://connectivitycheck.platform.hicloud.com/generate_204",
            "http://www.baidu.com",
        )
        for (rawUrl in probeUrls) {
            val serverTimeMs = runCatching {
                val url = URL(rawUrl)
                val conn = (physicalNet?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
                conn.requestMethod = "HEAD"
                conn.connectTimeout = 2200
                conn.readTimeout = 2200
                conn.instanceFollowRedirects = false
                val dateMs = conn.date
                conn.disconnect()
                dateMs.takeIf { it > 0L }
            }.getOrNull()
            if (serverTimeMs != null) {
                return (localNowMs - serverTimeMs) / 60_000L
            }
        }
        return null
    }

    private suspend fun resolveRecentLogs(
        context: Context,
        seedLogs: Pair<List<LogMessage>, String>?,
    ): Pair<List<LogMessage>, String> {
        if (seedLogs != null && seedLogs.first.isNotEmpty()) {
            return seedLogs
        }

        if (LogcatService.running) {
            val liveMsgs = withTimeoutOrNull(1500L) {
                readSnapshotFromRunningLogcatService(context)
            }
            if (!liveMsgs.isNullOrEmpty()) {
                return liveMsgs to "live_stream"
            }
        }

        val latestFile = runCatching {
            context.logsDir.listFiles()
                ?.mapNotNull { LogFile.parseFromFileName(it.name) }
                ?.maxByOrNull { it.date }
        }.getOrNull()

        if (latestFile != null) {
            val archived = runCatching {
                LogcatReader(context, latestFile).use { it.readAll().takeLast(160) }
            }.getOrNull()
            if (!archived.isNullOrEmpty()) {
                return archived to "archive:${latestFile.fileName}"
            }
        }

        return emptyList<LogMessage>() to "none_recorded"
    }

    private suspend fun readSnapshotFromRunningLogcatService(context: Context): List<LogMessage>? {
        var boundConn: ServiceConnection? = null
        return try {
            val srv = suspendCoroutine<LogcatService?> { cont ->
                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                        boundConn = this
                        val local = service?.queryLocalInterface("") as? LogcatService
                        cont.resume(local)
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        boundConn = null
                    }
                }
                val ok = runCatching {
                    context.bindService(LogcatService::class.intent, conn, 0)
                }.getOrDefault(false)
                if (!ok) {
                    cont.resume(null)
                }
            }
            srv?.snapshot(true)?.messages
        } finally {
            boundConn?.let { runCatching { context.unbindService(it) } }
        }
    }

    private fun com.github.kr328.clash.service.remote.IClashManager.resolveGroupLeafDelay(
        groupName: String,
    ): Int {
        if (groupName.isBlank()) return 0
        val visited = HashSet<String>()
        var curr = groupName
        for (depth in 0 until 8) {
            if (!visited.add(curr)) break
            val group = runCatching { queryProxyGroup(curr, ProxySort.Default) }.getOrNull() ?: break
            val target = group.proxies.firstOrNull { it.name == group.now } ?: break
            if (!target.isGroup) {
                return target.delay
            }
            curr = target.name
        }
        return 0
    }

    internal data class ConnectionTargetAggregate(
        val sanitizedTarget: String,
        val network: String,
        val sanitizedRule: String,
        val sanitizedOutbound: String,
        val count: Int,
        val zeroDownloadCount: Int,
        val totalUploadBytes: Long,
        val totalDownloadBytes: Long,
        val topApp: String,
        val isTunOrLoopback: Boolean,
        val anomalyReason: String = "",
    )

    internal data class ConnectionTelemetrySummary(
        val totalFetched: Int,
        val cappedAt500: Boolean,
        val tcpCount: Int,
        val udpCount: Int,
        val zeroDownloadTotalCount: Int,
        val topTargets: List<ConnectionTargetAggregate>,
        val suspiciousLoops: List<ConnectionTargetAggregate>,
        val jsonObject: JSONObject,
    )

    internal fun analyzeActiveConnections(
        liveConns: List<ConnectionInfo>,
        sanitizer: AiSanitizer,
        tunIpv4Cidr: String = "172.19.0.1/30",
        tunIpv6Cidr: String = "fdfe:dcba:9876::1/126",
        maxTopTargets: Int = 8,
        maxTopApps: Int = 6,
    ): ConnectionTelemetrySummary {
        val total = liveConns.size
        val cappedAt500 = total >= 500
        var tcpCount = 0
        var udpCount = 0
        var zeroDownTotal = 0

        data class TargetKey(
            val network: String,
            val target: String,
            val rule: String,
            val outbound: String,
        )

        class TargetAcc(val dstIp: String) {
            var count = 0
            var zeroDown = 0
            var upload = 0L
            var download = 0L
            val appCounts = LinkedHashMap<String, Int>()
        }

        class AppAcc {
            var count = 0
            var zeroDown = 0
            var upload = 0L
            var download = 0L
        }

        val targetMap = LinkedHashMap<TargetKey, TargetAcc>()
        val appMap = LinkedHashMap<String, AppAcc>()

        for (c in liveConns) {
            val net = c.network.uppercase(Locale.ROOT).ifBlank { "UNKNOWN" }
            if (net.contains("TCP")) tcpCount++ else if (net.contains("UDP")) udpCount++
            val isZeroDown = c.download <= 0L
            if (isZeroDown) zeroDownTotal++

            val targetKey = TargetKey(
                network = net,
                target = c.displayTarget.ifBlank { c.destinationIP }.trim(),
                rule = c.displayRule,
                outbound = c.outboundNode,
            )
            val tAcc = targetMap.getOrPut(targetKey) { TargetAcc(c.destinationIP.trim()) }
            tAcc.count++
            if (isZeroDown) tAcc.zeroDown++
            tAcc.upload += c.upload
            tAcc.download += c.download
            val appName = c.packageKey
            tAcc.appCounts[appName] = (tAcc.appCounts[appName] ?: 0) + 1

            val aAcc = appMap.getOrPut(appName) { AppAcc() }
            aAcc.count++
            if (isZeroDown) aAcc.zeroDown++
            aAcc.upload += c.upload
            aAcc.download += c.download
        }

        val allTargets = targetMap.entries
            .map { (k, acc) ->
                val rawIp = acc.dstIp.ifBlank { k.target.substringBeforeLast(':') }
                val isTunOrLoop = isTunOrLoopbackIp(rawIp, tunIpv4Cidr, tunIpv6Cidr)
                val zeroPct = if (acc.count > 0) (acc.zeroDown * 100) / acc.count else 0
                val reason = when {
                    isTunOrLoop && acc.count >= 3 -> "TUN_SUBNET_OR_LOOPBACK_ROUTING_LOOP"
                    acc.count >= 12 && zeroPct >= 85 && acc.upload > 0L -> "ONE_WAY_ZERO_DOWNLOAD_STORM"
                    acc.count >= 25 -> "HIGH_DUPLICATE_TARGET_SPIKE"
                    else -> ""
                }
                ConnectionTargetAggregate(
                    sanitizedTarget = sanitizer.sanitizeText(k.target),
                    network = k.network,
                    sanitizedRule = sanitizer.sanitizeText(k.rule),
                    sanitizedOutbound = sanitizer.sanitizeText(k.outbound),
                    count = acc.count,
                    zeroDownloadCount = acc.zeroDown,
                    totalUploadBytes = acc.upload,
                    totalDownloadBytes = acc.download,
                    topApp = acc.appCounts.maxByOrNull { it.value }?.key ?: "System / Unknown",
                    isTunOrLoopback = isTunOrLoop,
                    anomalyReason = reason,
                )
            }
            .sortedWith(
                compareByDescending<ConnectionTargetAggregate> { it.anomalyReason.isNotEmpty() }
                    .thenByDescending { it.isTunOrLoopback }
                    .thenByDescending { it.count }
                    .thenByDescending { it.totalUploadBytes }
            )

        val topTargets = allTargets.take(maxTopTargets)
        val suspiciousLoops = allTargets.filter { it.anomalyReason.isNotEmpty() }.take(6)

        fun aggregateToJson(item: ConnectionTargetAggregate): JSONObject = JSONObject()
            .put("target", item.sanitizedTarget)
            .put("network", item.network)
            .put("rule", item.sanitizedRule)
            .put("outbound", item.sanitizedOutbound)
            .put("count", item.count)
            .put("zeroDownloadCount", item.zeroDownloadCount)
            .put("totalUploadBytes", item.totalUploadBytes)
            .put("totalDownloadBytes", item.totalDownloadBytes)
            .put("topApp", item.topApp)
            .put("targetsTunOrLoopback", item.isTunOrLoopback)
            .apply {
                if (item.anomalyReason.isNotBlank()) {
                    put("anomalyReason", item.anomalyReason)
                }
            }

        val topTargetsArr = JSONArray().apply { topTargets.forEach { put(aggregateToJson(it)) } }
        val loopsArr = JSONArray().apply { suspiciousLoops.forEach { put(aggregateToJson(it)) } }

        val topAppsArr = JSONArray()
        appMap.entries
            .sortedByDescending { it.value.count }
            .take(maxTopApps)
            .forEach { (app, acc) ->
                topAppsArr.put(
                    JSONObject()
                        .put("app", app)
                        .put("count", acc.count)
                        .put("zeroDownloadCount", acc.zeroDown)
                        .put("totalUploadBytes", acc.upload)
                        .put("totalDownloadBytes", acc.download)
                )
            }

        val obj = JSONObject()
            .put("activeConnectionsCount", total)
            .put("snapshotCappedAt500", cappedAt500)
            .put("tcpCount", tcpCount)
            .put("udpCount", udpCount)
            .put("zeroDownloadTotalCount", zeroDownTotal)
            .put("topTargets", topTargetsArr)
            .put("topApps", topAppsArr)
            .put("suspiciousLoops", loopsArr)

        return ConnectionTelemetrySummary(
            totalFetched = total,
            cappedAt500 = cappedAt500,
            tcpCount = tcpCount,
            udpCount = udpCount,
            zeroDownloadTotalCount = zeroDownTotal,
            topTargets = topTargets,
            suspiciousLoops = suspiciousLoops,
            jsonObject = obj,
        )
    }

    private fun isTunOrLoopbackIp(rawIp: String, tunIpv4Cidr: String, tunIpv6Cidr: String): Boolean {
        val cleaned = rawIp.trim().trim('[', ']')
        if (!isNumericIpLiteral(cleaned)) return false
        if (cleaned.startsWith("127.") || cleaned == "::1") {
            return true
        }
        val v4Cidr = tunIpv4Cidr.ifBlank { "172.19.0.1/30" }
        val v6Cidr = tunIpv6Cidr.ifBlank { "fdfe:dcba:9876::1/126" }
        return isIpInCidr(cleaned, v4Cidr) || isIpInCidr(cleaned, v6Cidr)
    }

    private fun isNumericIpLiteral(s: String): Boolean {
        if (s.isEmpty()) return false
        if (s.contains(':')) {
            return s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
        }
        return s.all { it in '0'..'9' || it == '.' } && s.count { it == '.' } == 3
    }

    private fun isIpInCidr(ipStr: String, cidrStr: String): Boolean {
        val parts = cidrStr.trim().split('/')
        if (parts.size != 2) return false
        val prefixLen = parts[1].toIntOrNull() ?: return false
        val ipBytes = runCatching { InetAddress.getByName(ipStr).address }.getOrNull() ?: return false
        val netBytes = runCatching { InetAddress.getByName(parts[0]).address }.getOrNull() ?: return false
        if (ipBytes.size != netBytes.size) return false
        val maxBits = ipBytes.size * 8
        if (prefixLen !in 0..maxBits) return false
        val fullBytes = prefixLen / 8
        val remBits = prefixLen % 8
        for (i in 0 until fullBytes) {
            if (ipBytes[i] != netBytes[i]) return false
        }
        if (remBits > 0) {
            val mask = (0xFF shl (8 - remBits)) and 0xFF
            if ((ipBytes[fullBytes].toInt() and mask) != (netBytes[fullBytes].toInt() and mask)) {
                return false
            }
        }
        return true
    }

    private fun formatShortBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1fMB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1fKB", bytes / 1024.0)
        else -> "${bytes}B"
    }
}
