package com.github.kr328.clash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.getSystemService
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.ui.HudDialogCard
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

private const val PROBE_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

private val probeJson = Json { ignoreUnknownKeys = true }

private val AI_BLOCKED_REGIONS = setOf("CN", "HK", "MO", "RU", "BY", "IR", "KP", "SY", "CU")
private val CLAUDE_BLOCKED_REGIONS = setOf("CN", "HK", "MO", "RU", "BY", "IR", "KP", "SY", "CU", "VE", "AF")
private val TIKTOK_BLOCKED_REGIONS = setOf("CN", "HK", "IN")
private val YT_BLOCKED_REGIONS = setOf("CN", "RU", "BY", "IR", "KP")
private val REGEX_NF_PATH_REGION = Regex("netflix\\.com/([a-z]{2}(?:-[a-z]{2})?)/title/", RegexOption.IGNORE_CASE)
private val REGEX_NF_COUNTRY = Regex("\"countryCode\"\\s*:\\s*\"([A-Z]{2})\"")
private val REGEX_YT_GL = Regex("\"INNERTUBE_CONTEXT_GL\"\\s*:\\s*\"([A-Z]{2})\"")
private val REGEX_DISNEY_LOCALE = Regex("disneyplus\\.com/([a-z]{2}-[a-z]{2})", RegexOption.IGNORE_CASE)
private val REGEX_TIKTOK_REGION = Regex("\"region\"\\s*:\\s*\"([A-Z]{2})\"")
private val REGEX_ASN_PREFIX = Regex("^AS\\d+\\s*", RegexOption.IGNORE_CASE)
private val REGEX_ASN_EXTRACT = Regex("(AS\\d+)", RegexOption.IGNORE_CASE)

private val ISO3_TO_ISO2: Map<String, String> by lazy {
    buildMap {
        Locale.getISOCountries().forEach { cc2 ->
            val cc3 = runCatching { Locale("", cc2).isO3Country.uppercase(Locale.ROOT) }.getOrNull()
            if (!cc3.isNullOrBlank() && cc3.length == 3) {
                put(cc3, cc2.uppercase(Locale.ROOT))
            }
        }
    }
}

private val DATACENTER_KEYWORDS = listOf(
    "cloud", "hosting", "server", "datacenter", "data center", "amazon", "aws",
    "google", "digitalocean", "vultr", "linode", "akamai connected", "oracle",
    "ovh", "hetzner", "alibaba", "aliyun", "tencent", "choopa", "leaseweb",
    "m247", "cdn77", "datacamp", "contabo", "scaleway", "racknerd", "dmit",
    "bandwagon", "it7", "zenlayer", "cloudflare", "fastly", "microsoft", "azure",
    "kamatera", "upcloud", "buyvm", "frantech", "colocrossing", "psychz", "cogent",
    "gcore", "g-core", "serverius", "nforce", "hostwinds", "hostinger", "ionos"
)

private val EDU_KEYWORDS = listOf("university", "college", "institute", "school", "academy", "education", "cern", "research")

@Serializable
data class ProxyDetailPayload(
    val found: Boolean = false,
    val name: String = "",
    val type: String = "",
    val addr: String = "",
    val udp: Boolean = false,
    val xudp: Boolean = false,
    val uot: Boolean = false,
    val tfo: Boolean = false,
    val mptcp: Boolean = false,
    val smux: Boolean = false,
    val providerName: String = "",
    val dialerProxy: String = "",
    val isGroup: Boolean = false,
    val now: String = "",
    val leafName: String = "",
    val leafType: String = "",
    val leafAddr: String = "",
    val chain: List<String> = emptyList(),
    val delay: Int = 0,
)

@Serializable
data class ProxyHttpProbePayload(
    val ok: Boolean = false,
    val statusCode: Int = 0,
    val latencyMs: Long = 0L,
    val finalUrl: String = "",
    val location: String = "",
    val body: String = "",
    val error: String = "",
    val hints: Map<String, String> = emptyMap(),
)

enum class NodeIpType { ISP, MOBILE, BUSINESS, EDUCATION, DATACENTER, UNKNOWN }

enum class UnlockStatus { TESTING, FULL, ORIGINALS, PARTIAL, BLOCKED, FAILED }

enum class UnlockMethod { UNKNOWN, NATIVE, DNS }

data class UnlockProbeItem(
    val id: String,
    val name: String,
    val status: UnlockStatus = UnlockStatus.TESTING,
    val region: String = "",
    val method: UnlockMethod = UnlockMethod.UNKNOWN,
)

private data class ExitIpContext(
    val exitIpv4: String = "",
    val exitIpv6: String = "",
    val countryCode: String = "",
    val asnNumber: String = "",
    val isStaticExitIp: Boolean = false,
    val cfWarp: Boolean = false,
)

data class NodeProbeReport(
    val proxyName: String,
    val proxyTitle: String,
    val fallbackType: String,
    val detail: ProxyDetailPayload? = null,
    val latencyMs: Long? = null, // null = testing, -1 = timeout/error, >=0 = ms
    val ipLoading: Boolean = true,
    val exitIp: String = "",
    val ipv6Supported: Boolean? = null,
    val countryCode: String = "",
    val country: String = "",
    val regionName: String = "",
    val city: String = "",
    val asn: String = "",
    val isp: String = "",
    val datacenterName: String = "",
    val ipType: NodeIpType = NodeIpType.UNKNOWN,
    val fraudScore: Int? = null, // 0..100 (lower is cleaner)
    val abuserScoreRaw: String = "",
    val isBroadcast: Boolean? = null, // false = native IP, true = broadcast IP
    val isDatacenter: Boolean = false,
    val isVpn: Boolean = false,
    val isProxy: Boolean = false,
    val isAbuser: Boolean = false,
    val isTor: Boolean = false,
    val isCrawler: Boolean = false,
    val isMobile: Boolean = false,
    val cfWarp: Boolean = false,
    val ipError: Boolean = false,
    val unlocks: List<UnlockProbeItem> = defaultUnlockItems(),
) {
    val purityScore: Int?
        get() = fraudScore?.let { (100 - it).coerceIn(0, 100) }

    val isProbingAny: Boolean
        get() = ipLoading || latencyMs == null || unlocks.any { it.status == UnlockStatus.TESTING }
}

private fun defaultUnlockItems(): List<UnlockProbeItem> = listOf(
    UnlockProbeItem("netflix", "Netflix"),
    UnlockProbeItem("disney", "Disney+"),
    UnlockProbeItem("youtube", "YouTube"),
    UnlockProbeItem("chatgpt", "ChatGPT"),
    UnlockProbeItem("gemini", "Gemini"),
    UnlockProbeItem("claude", "Claude"),
    UnlockProbeItem("tiktok", "TikTok"),
)

private suspend fun probeHttp(
    proxyName: String,
    url: String,
    timeoutMs: Int = 7000,
    followRedirects: Boolean = true,
): ProxyHttpProbePayload {
    return runCatching {
        val raw = withClash {
            probeProxyHttpJson(proxyName, url, PROBE_UA, timeoutMs, followRedirects)
        }
        withContext(Dispatchers.Default) {
            probeJson.decodeFromString(ProxyHttpProbePayload.serializer(), raw)
        }
    }.getOrElse {
        ProxyHttpProbePayload(ok = false, error = it.message ?: "probe failed")
    }
}

/**
 * Executes all node telemetry, IP purity/fraud risk, and streaming/AI unlock probes directly
 * through [proxyName] via Mihomo's per-proxy DialContext without changing active routing.
 */
suspend fun runNodeDeepProbe(
    proxy: Proxy,
    latencyTestUrl: String = ServiceStore.DEFAULT_DELAY_TEST_URL,
    onUpdate: (NodeProbeReport.() -> NodeProbeReport) -> Unit,
) = coroutineScope {
    val proxyName = proxy.name

    // 1. Instant metadata from Mihomo proxy table
    val detail = runCatching {
        val raw = withClash { queryProxyDetailJson(proxyName) }
        probeJson.decodeFromString(ProxyDetailPayload.serializer(), raw)
    }.getOrNull()
    onUpdate { copy(detail = detail) }

    // 2. Direct Latency Probe (configured test URL)
    val latencyJob = async(Dispatchers.IO) {
        val targetUrl = latencyTestUrl.trim().takeIf {
            it.startsWith("http://") || it.startsWith("https://")
        } ?: ServiceStore.DEFAULT_DELAY_TEST_URL
        val r = probeHttp(
            proxyName = proxyName,
            url = targetUrl,
            timeoutMs = 6000,
            followRedirects = false
        )
        val ms = if (r.ok && r.statusCode in 200..399) r.latencyMs.coerceAtLeast(1L) else -1L
        onUpdate { copy(latencyMs = ms) }
    }

    // 3. Exit IP + Geo + Purity + Fraud Score + IPv6 + CF WARP
    val ipJob = async(Dispatchers.IO) {
        val ippureDeferred = async {
            probeHttp(proxyName, "https://my.ippure.com/v1/info", timeoutMs = 7500)
        }
        val ipApiComDeferred = async {
            probeHttp(
                proxyName,
                "http://ip-api.com/json/?fields=status,country,countryCode,regionName,city,isp,org,as,mobile,proxy,hosting,query",
                timeoutMs = 6500
            )
        }
        val ipQueryDeferred = async {
            probeHttp(proxyName, "https://api.ipquery.io/?format=json", timeoutMs = 6500)
        }
        val cfDeferred = async {
            probeHttp(proxyName, "https://www.cloudflare.com/cdn-cgi/trace", timeoutMs = 5500)
        }
        val ipv6Deferred = async {
            probeHttp(proxyName, "https://api6.ipify.org?format=json", timeoutMs = 4500)
        }

        val cfRes = cfDeferred.await()
        val cfMap = parseKeyValueTrace(cfRes.body)
        val cfWarp = cfMap["warp"]?.equals("on", ignoreCase = true) == true ||
            cfMap["warp"]?.equals("plus", ignoreCase = true) == true

        val ipv6Res = ipv6Deferred.await()
        val parsedIpv6 = if (ipv6Res.ok && ipv6Res.statusCode == 200 && ipv6Res.body.contains(":")) {
            runCatching { JSONObject(ipv6Res.body).optCleanString("ip") }.getOrNull()
                ?.takeIf { it.contains(":") }
                .orEmpty()
        } else ""
        val ipv6Ok = parsedIpv6.isNotBlank()

        val ippureRes = ippureDeferred.await()
        val parsedIpPure = if (ippureRes.ok && ippureRes.statusCode == 200 && ippureRes.body.trim().startsWith("{")) {
            parseIpPure(ippureRes.body)
        } else null

        val ipApiComRes = ipApiComDeferred.await()
        val parsedIpApiCom = if (ipApiComRes.ok && ipApiComRes.statusCode == 200 && ipApiComRes.body.trim().startsWith("{")) {
            parseIpApiCom(ipApiComRes.body)
        } else null

        val ipQueryRes = ipQueryDeferred.await()
        val parsedIpQuery = if (ipQueryRes.ok && ipQueryRes.statusCode == 200 && ipQueryRes.body.trim().startsWith("{")) {
            parseIpQuery(ipQueryRes.body)
        } else null

        val parsedIpWho = if (parsedIpPure == null && parsedIpApiCom == null && parsedIpQuery == null) {
            val ipwhoRes = probeHttp(proxyName, "https://ipwho.is/", timeoutMs = 6500)
            if (ipwhoRes.ok && ipwhoRes.statusCode == 200 && ipwhoRes.body.trim().startsWith("{")) {
                parseIpWhoIs(ipwhoRes.body)
            } else null
        } else null

        val cfIp = cfMap["ip"].orEmpty().trim()
        val cfLoc = normalizeRegionCode(cfMap["loc"])

        val merged = mergeIpIntel(
            ipPure = parsedIpPure,
            ipApiCom = parsedIpApiCom,
            ipQuery = parsedIpQuery,
            ipWho = parsedIpWho,
            cfIp = cfIp,
            cfLoc = cfLoc,
        )

        if (merged != null) {
            val allCandidateIps = listOfNotNull(
                merged.exitIp.takeIf(String::isNotBlank),
                parsedIpPure?.exitIp?.takeIf(String::isNotBlank),
                parsedIpApiCom?.exitIp?.takeIf(String::isNotBlank),
                parsedIpQuery?.exitIp?.takeIf(String::isNotBlank),
                parsedIpWho?.exitIp?.takeIf(String::isNotBlank),
                cfIp.takeIf(String::isNotBlank),
                parsedIpv6.takeIf(String::isNotBlank),
            )
            val exitIpv4 = allCandidateIps.firstOrNull { it.contains(".") }.orEmpty()
            val exitIpv6 = parsedIpv6.ifBlank { allCandidateIps.firstOrNull { it.contains(":") }.orEmpty() }
            val distinctV4 = listOfNotNull(
                parsedIpPure?.exitIp?.takeIf { it.contains(".") },
                parsedIpApiCom?.exitIp?.takeIf { it.contains(".") },
                parsedIpQuery?.exitIp?.takeIf { it.contains(".") },
                cfIp.takeIf { it.contains(".") },
            ).distinct()
            val isStatic = when {
                distinctV4.size >= 2 -> false // Rotating per-request exit IP
                cfIp.isNotBlank() && (
                    (exitIpv4.isNotBlank() && cfIp.equals(exitIpv4, ignoreCase = true)) ||
                        (exitIpv6.isNotBlank() && sameIpv6Prefix(cfIp, exitIpv6))
                    ) -> true
                distinctV4.size == 1 && listOfNotNull(parsedIpPure, parsedIpApiCom, parsedIpQuery).size >= 2 -> true
                else -> false
            }

            onUpdate {
                copy(
                    ipLoading = false,
                    exitIp = merged.exitIp,
                    ipv6Supported = ipv6Ok,
                    countryCode = merged.countryCode,
                    country = merged.country,
                    regionName = merged.regionName,
                    city = merged.city,
                    asn = merged.asn,
                    isp = merged.isp,
                    datacenterName = merged.datacenterName,
                    ipType = merged.ipType,
                    fraudScore = merged.fraudScore,
                    abuserScoreRaw = merged.abuserScoreRaw,
                    isBroadcast = merged.isBroadcast,
                    isDatacenter = merged.isDatacenter,
                    isVpn = merged.isVpn,
                    isProxy = merged.isProxy,
                    isAbuser = merged.isAbuser,
                    isTor = merged.isTor,
                    isCrawler = merged.isCrawler,
                    isMobile = merged.isMobile,
                    cfWarp = cfWarp,
                    ipError = false,
                )
            }
            return@async ExitIpContext(
                exitIpv4 = exitIpv4,
                exitIpv6 = exitIpv6,
                countryCode = merged.countryCode,
                asnNumber = merged.asn.replace("AS", "", ignoreCase = true).trim(),
                isStaticExitIp = isStatic,
                cfWarp = cfWarp,
            )
        }

        onUpdate { copy(ipLoading = false, ipv6Supported = ipv6Ok, ipError = true) }
        ExitIpContext(exitIpv6 = parsedIpv6, cfWarp = cfWarp)
    }

    fun updateUnlock(
        id: String,
        status: UnlockStatus,
        region: String = "",
        method: UnlockMethod = UnlockMethod.UNKNOWN,
    ) {
        val cleanRegion = normalizeRegionCode(region)
        val effectiveMethod = if (status == UnlockStatus.FULL || status == UnlockStatus.ORIGINALS || status == UnlockStatus.PARTIAL) {
            method
        } else {
            UnlockMethod.UNKNOWN
        }
        onUpdate {
            copy(
                unlocks = unlocks.map { item ->
                    if (item.id == id) {
                        item.copy(status = status, region = cleanRegion, method = effectiveMethod)
                    } else item
                }
            )
        }
    }

    // 4. Streaming & AI Unlock Probes (all concurrent)
    val netflixJob = async(Dispatchers.IO) {
        val licensedDeferred = async {
            probeHttp(proxyName, "https://www.netflix.com/title/81280792", timeoutMs = 8000)
        }
        val origDeferred = async {
            probeHttp(proxyName, "https://www.netflix.com/title/80018499", timeoutMs = 8000)
        }
        val fastDeferred = async {
            probeHttp(
                proxyName,
                "https://api.fast.com/netflix/speedtest/v2?https=true&token=YXNkZmFzZGxmbnNkYWZoYXNkZmhrYWxm&urlCount=1",
                timeoutMs = 6000
            )
        }
        val lic1 = licensedDeferred.await()
        // Fallback second non-original title (Breaking Bad) if 81280792 is regionally unlicensed
        val lic2 = if (lic1.ok && lic1.statusCode != 200) {
            probeHttp(proxyName, "https://www.netflix.com/title/70143836", timeoutMs = 7000)
        } else null
        val orig = origDeferred.await()
        val fast = fastDeferred.await()
        val exitCtx = ipJob.await()

        val fastInfo = parseFastComClient(fast)
        val detectedRegion = normalizeRegionCode(
            extractNetflixRegion(lic1)
                ?: lic2?.let { extractNetflixRegion(it) }
                ?: extractNetflixRegion(orig)
        ).ifBlank { fastInfo.countryCode }
        val method = resolveUnlockMethod(
            detectedRegion = detectedRegion,
            observedIp = fastInfo.ip,
            observedAsn = fastInfo.asnNumber,
            observedWarp = false,
            ctx = exitCtx,
            extraRegionHint = fastInfo.countryCode,
        )
        val licOk = lic1.statusCode == 200 || lic2?.statusCode == 200
        when {
            !lic1.ok && !orig.ok && (lic2 == null || !lic2.ok) -> updateUnlock("netflix", UnlockStatus.FAILED)
            licOk -> updateUnlock("netflix", UnlockStatus.FULL, detectedRegion, method)
            orig.statusCode == 200 -> updateUnlock("netflix", UnlockStatus.ORIGINALS, detectedRegion, method)
            else -> updateUnlock("netflix", UnlockStatus.BLOCKED, detectedRegion)
        }
    }

    val disneyJob = async(Dispatchers.IO) {
        val gqlDeferred = async {
            probeHttp(
                proxyName,
                "https://disney.api.edge.bamgrid.com/graph/v1/device/graphql",
                timeoutMs = 8000,
                followRedirects = false
            )
        }
        val webDeferred = async {
            probeHttp(proxyName, "https://www.disneyplus.com/", timeoutMs = 8000)
        }
        val gql = gqlDeferred.await()
        val web = webDeferred.await()
        val exitCtx = ipJob.await()

        if (!gql.ok && !web.ok) {
            updateUnlock("disney", UnlockStatus.FAILED)
            return@async
        }

        val gqlSupported = gql.hints["dp_supported"] // "true" | "false" | null
        val gqlRegion = normalizeRegionCode(gql.hints["dp_region"])
        val gqlAsn = gql.hints["dp_asn"].orEmpty().trim()

        val lowerUrl = web.finalUrl.lowercase(Locale.ROOT)
        val lowerBody = web.body.lowercase(Locale.ROOT)
        val webUnavailable = web.ok && (
            web.statusCode == 403 ||
                lowerUrl.contains("/unavailable") ||
                web.hints["dp_unavailable"] == "1" ||
                lowerBody.contains("sorry, disney+ is not available") ||
                lowerBody.contains("disney+ is not available in your region")
            )
        val urlRegion = REGEX_DISNEY_LOCALE.find(web.finalUrl)
            ?.groupValues?.getOrNull(1)
            ?.substringAfter('-')
            .orEmpty()
        val webRegion = normalizeRegionCode(web.hints["dp_region"])
            .ifBlank { normalizeRegionCode(urlRegion) }

        val detectedRegion = gqlRegion.ifBlank { webRegion }
        val region = detectedRegion.ifBlank { exitCtx.countryCode }
        val method = resolveUnlockMethod(
            detectedRegion = detectedRegion,
            observedIp = "",
            observedAsn = gqlAsn,
            observedWarp = false,
            ctx = exitCtx,
        )

        when {
            gql.ok && gql.statusCode == 403 -> updateUnlock("disney", UnlockStatus.BLOCKED, region)
            gqlSupported == "false" -> updateUnlock("disney", UnlockStatus.BLOCKED, region)
            gqlSupported == "true" && !webUnavailable -> updateUnlock("disney", UnlockStatus.FULL, region, method)
            webUnavailable -> updateUnlock("disney", UnlockStatus.BLOCKED, region)
            web.ok && web.statusCode in 200..399 -> updateUnlock("disney", UnlockStatus.FULL, region, method)
            else -> updateUnlock("disney", UnlockStatus.BLOCKED, region)
        }
    }

    val youtubeJob = async(Dispatchers.IO) {
        val r = probeHttp(proxyName, "https://www.youtube.com/premium", timeoutMs = 8000)
        if (!r.ok) {
            updateUnlock("youtube", UnlockStatus.FAILED)
        } else {
            val exitCtx = ipJob.await()
            val gl = normalizeRegionCode(r.hints["yt_gl"])
                .ifBlank { normalizeRegionCode(REGEX_YT_GL.find(r.body)?.groupValues?.getOrNull(1)) }
            val unavailable = r.hints["yt_unavailable"] == "1" ||
                r.body.contains("Premium is not available in your country", ignoreCase = true) ||
                r.body.contains("YouTube Premium is not available", ignoreCase = true)
            val method = resolveUnlockMethod(
                detectedRegion = gl,
                observedIp = "",
                observedWarp = false,
                ctx = exitCtx,
            )
            if (unavailable || gl in YT_BLOCKED_REGIONS) {
                updateUnlock("youtube", UnlockStatus.BLOCKED, gl.ifBlank { exitCtx.countryCode })
            } else if (r.statusCode in 200..399) {
                val region = gl.ifBlank { exitCtx.countryCode }
                updateUnlock("youtube", UnlockStatus.FULL, region, method)
            } else {
                updateUnlock("youtube", UnlockStatus.BLOCKED, gl)
            }
        }
    }

    val chatgptJob = async(Dispatchers.IO) {
        val traceDef = async { probeHttp(proxyName, "https://chatgpt.com/cdn-cgi/trace", timeoutMs = 6500) }
        val iosDef = async { probeHttp(proxyName, "https://ios.chat.openai.com/public-api/mobile/server_status/v1", timeoutMs = 6500) }
        val apiDef = async { probeHttp(proxyName, "https://api.openai.com/v1/models", timeoutMs = 6500) }
        val webDef = async { probeHttp(proxyName, "https://chatgpt.com/", timeoutMs = 6500) }

        val trace = traceDef.await()
        val ios = iosDef.await()
        val api = apiDef.await()
        val web = webDef.await()
        val exitCtx = ipJob.await()

        val traceMap = parseKeyValueTrace(trace.body)
        val traceIp = traceMap["ip"].orEmpty().trim()
        val traceLoc = normalizeRegionCode(traceMap["loc"])
        val traceWarp = traceMap["warp"]?.equals("on", ignoreCase = true) == true ||
            traceMap["warp"]?.equals("plus", ignoreCase = true) == true

        val loc = traceLoc.ifBlank { exitCtx.countryCode }
        val method = resolveUnlockMethod(
            detectedRegion = traceLoc,
            observedIp = traceIp,
            observedWarp = traceWarp,
            ctx = exitCtx,
        )
        val geoBlocked = loc in AI_BLOCKED_REGIONS ||
            ios.body.contains("unsupported_country", ignoreCase = true) ||
            api.body.contains("unsupported_country", ignoreCase = true) ||
            web.body.contains("unsupported_country", ignoreCase = true) ||
            web.body.contains("OpenAI's services are not available in your country", ignoreCase = true)
        val iosNormal = ios.ok && ios.statusCode == 200 && ios.body.contains("normal", ignoreCase = true)
        val webCfChallenge = web.ok && web.statusCode == 403 &&
            web.hints["cf_mitigated"]?.equals("challenge", ignoreCase = true) == true

        when {
            !trace.ok && !ios.ok && !api.ok && !web.ok -> updateUnlock("chatgpt", UnlockStatus.FAILED)
            geoBlocked -> updateUnlock("chatgpt", UnlockStatus.BLOCKED, loc)
            web.ok && web.statusCode == 200 -> updateUnlock("chatgpt", UnlockStatus.FULL, loc, method)
            iosNormal && webCfChallenge -> updateUnlock("chatgpt", UnlockStatus.FULL, loc, method)
            iosNormal || (api.ok && api.statusCode == 401) -> updateUnlock("chatgpt", UnlockStatus.PARTIAL, loc, method)
            webCfChallenge -> updateUnlock("chatgpt", UnlockStatus.PARTIAL, loc, method)
            else -> updateUnlock("chatgpt", UnlockStatus.BLOCKED, loc)
        }
    }

    val geminiJob = async(Dispatchers.IO) {
        val r = probeHttp(proxyName, "https://gemini.google.com/", timeoutMs = 8000)
        if (!r.ok) {
            updateUnlock("gemini", UnlockStatus.FAILED)
        } else {
            val exitCtx = ipJob.await()
            val detectedGmCc = alpha3ToAlpha2(r.hints["gm_country3"])
            val gmCc = detectedGmCc.ifBlank { exitCtx.countryCode }
            val method = resolveUnlockMethod(
                detectedRegion = detectedGmCc,
                observedIp = "",
                observedWarp = false,
                ctx = exitCtx,
            )
            val lowerUrl = r.finalUrl.lowercase(Locale.ROOT)
            val explicitNotSupported = r.hints["gm_ok"] == "0" || r.body.contains("45631641,null,false")
            val blocked = explicitNotSupported ||
                lowerUrl.contains("/faq") ||
                r.hints["gm_unavailable"] == "1" ||
                r.body.contains("isn't currently supported in your country", ignoreCase = true) ||
                r.body.contains("not available in your country", ignoreCase = true) ||
                gmCc in AI_BLOCKED_REGIONS
            val supportedFlag = r.hints["gm_ok"] == "1" || r.body.contains("45631641,null,true")
            when {
                blocked -> updateUnlock("gemini", UnlockStatus.BLOCKED, gmCc)
                supportedFlag -> updateUnlock("gemini", UnlockStatus.FULL, gmCc, method)
                r.statusCode == 200 && detectedGmCc.isNotBlank() && detectedGmCc !in AI_BLOCKED_REGIONS ->
                    updateUnlock("gemini", UnlockStatus.FULL, gmCc, method)
                else -> updateUnlock("gemini", UnlockStatus.BLOCKED, gmCc)
            }
        }
    }

    val claudeJob = async(Dispatchers.IO) {
        val traceDef = async { probeHttp(proxyName, "https://claude.ai/cdn-cgi/trace", timeoutMs = 6500) }
        val pageDef = async { probeHttp(proxyName, "https://claude.ai/login", timeoutMs = 7500) }
        val trace = traceDef.await()
        val r = pageDef.await()
        if (!r.ok && !trace.ok) {
            updateUnlock("claude", UnlockStatus.FAILED)
        } else {
            val exitCtx = ipJob.await()
            val traceMap = parseKeyValueTrace(trace.body)
            val traceIp = traceMap["ip"].orEmpty().trim()
            val traceLoc = normalizeRegionCode(traceMap["loc"])
            val traceWarp = traceMap["warp"]?.equals("on", ignoreCase = true) == true ||
                traceMap["warp"]?.equals("plus", ignoreCase = true) == true

            val loc = traceLoc.ifBlank { exitCtx.countryCode }
            val method = resolveUnlockMethod(
                detectedRegion = traceLoc,
                observedIp = traceIp,
                observedWarp = traceWarp,
                ctx = exitCtx,
            )
            val lowerUrl = r.finalUrl.lowercase(Locale.ROOT)
            val blocked = lowerUrl.contains("/unavailable") ||
                r.body.contains("App unavailable", ignoreCase = true) ||
                r.body.contains("certain regions", ignoreCase = true) ||
                loc in CLAUDE_BLOCKED_REGIONS
            val cfChallenged = r.statusCode == 403 &&
                r.hints["cf_mitigated"]?.equals("challenge", ignoreCase = true) == true
            when {
                blocked -> updateUnlock("claude", UnlockStatus.BLOCKED, loc)
                r.ok && r.statusCode == 200 -> updateUnlock("claude", UnlockStatus.FULL, loc, method)
                cfChallenged && loc.isNotBlank() -> updateUnlock("claude", UnlockStatus.FULL, loc, method)
                r.ok && r.statusCode == 403 && loc.isNotBlank() -> updateUnlock("claude", UnlockStatus.PARTIAL, loc, method)
                trace.ok && loc.isNotBlank() -> updateUnlock("claude", UnlockStatus.FULL, loc, method)
                else -> updateUnlock("claude", UnlockStatus.BLOCKED, loc)
            }
        }
    }

    val tiktokJob = async(Dispatchers.IO) {
        var r = probeHttp(proxyName, "https://www.tiktok.com/", timeoutMs = 8000)
        var region = normalizeRegionCode(r.hints["tt_region"])
            .ifBlank { normalizeRegionCode(REGEX_TIKTOK_REGION.find(r.body)?.groupValues?.getOrNull(1)) }
        if (r.ok && r.statusCode == 200 && region.isBlank()) {
            val explore = probeHttp(proxyName, "https://www.tiktok.com/explore", timeoutMs = 7000)
            if (explore.ok) {
                r = explore
                region = normalizeRegionCode(explore.hints["tt_region"])
                    .ifBlank { normalizeRegionCode(REGEX_TIKTOK_REGION.find(explore.body)?.groupValues?.getOrNull(1)) }
            }
        }
        if (r.ok && r.statusCode == 200 && region.isBlank()) {
            val login = probeHttp(proxyName, "https://www.tiktok.com/login", timeoutMs = 6500)
            if (login.ok) {
                r = login
                region = normalizeRegionCode(login.hints["tt_region"])
                    .ifBlank { normalizeRegionCode(REGEX_TIKTOK_REGION.find(login.body)?.groupValues?.getOrNull(1)) }
            }
        }
        if (!r.ok) {
            updateUnlock("tiktok", UnlockStatus.FAILED)
        } else {
            val exitCtx = ipJob.await()
            val effectiveRegion = region.ifBlank { exitCtx.countryCode }
            val method = resolveUnlockMethod(
                detectedRegion = region,
                observedIp = "",
                observedWarp = false,
                ctx = exitCtx,
            )
            when {
                r.statusCode == 403 || effectiveRegion in TIKTOK_BLOCKED_REGIONS ->
                    updateUnlock("tiktok", UnlockStatus.BLOCKED, effectiveRegion)
                region.isNotBlank() ->
                    updateUnlock("tiktok", UnlockStatus.FULL, region, method)
                else -> updateUnlock("tiktok", UnlockStatus.BLOCKED, effectiveRegion)
            }
        }
    }

    latencyJob.await()
    ipJob.await()
    netflixJob.await()
    disneyJob.await()
    youtubeJob.await()
    chatgptJob.await()
    geminiJob.await()
    claudeJob.await()
    tiktokJob.await()
}

private data class ParsedIpIntel(
    val exitIp: String,
    val countryCode: String = "",
    val country: String = "",
    val regionName: String = "",
    val city: String = "",
    val asn: String = "",
    val isp: String = "",
    val datacenterName: String = "",
    val ipType: NodeIpType = NodeIpType.UNKNOWN,
    val fraudScore: Int? = null,
    val abuserScoreRaw: String = "",
    val isResidential: Boolean? = null,
    val isBroadcast: Boolean? = null,
    val isDatacenter: Boolean = false,
    val isVpn: Boolean = false,
    val isProxy: Boolean = false,
    val isAbuser: Boolean = false,
    val isTor: Boolean = false,
    val isCrawler: Boolean = false,
    val isMobile: Boolean = false,
)

private fun JSONObject.optCleanString(key: String): String =
    if (!has(key) || isNull(key)) "" else optString(key, "").trim()

private fun parseIpPure(body: String): ParsedIpIntel? = runCatching {
    val obj = JSONObject(body)
    val ip = obj.optCleanString("ip")
    if (ip.isBlank()) return null

    val asnNum = obj.optInt("asn", 0)
    val asnStr = if (asnNum > 0) "AS$asnNum" else ""
    val org = obj.optCleanString("asOrganization")
    val hasFraud = obj.has("fraudScore") && !obj.isNull("fraudScore")
    val fraud = if (hasFraud) obj.optInt("fraudScore", -1).takeIf { it in 0..100 } else null
    val hasRes = obj.has("isResidential") && !obj.isNull("isResidential")
    val isRes = if (hasRes) obj.optBoolean("isResidential") else null
    val hasBroadcast = obj.has("isBroadcast") && !obj.isNull("isBroadcast")
    val isBroadcast = if (hasBroadcast) obj.optBoolean("isBroadcast") else null

    ParsedIpIntel(
        exitIp = ip,
        countryCode = normalizeRegionCode(obj.optCleanString("countryCode")),
        country = obj.optCleanString("country"),
        regionName = obj.optCleanString("region"),
        city = obj.optCleanString("city"),
        asn = asnStr,
        isp = org,
        fraudScore = fraud,
        isResidential = isRes,
        isBroadcast = isBroadcast,
        isDatacenter = isRes == false,
    )
}.getOrNull()

private fun parseIpApiCom(body: String): ParsedIpIntel? = runCatching {
    val obj = JSONObject(body)
    if (!obj.optCleanString("status").equals("success", ignoreCase = true)) return null
    val ip = obj.optCleanString("query")
    if (ip.isBlank()) return null

    val asField = obj.optCleanString("as")
    val asnStr = REGEX_ASN_EXTRACT.find(asField)?.groupValues?.getOrNull(1)?.uppercase(Locale.ROOT).orEmpty()
    val isp = obj.optCleanString("isp")
        .ifBlank { obj.optCleanString("org") }
        .ifBlank { asField.replace(REGEX_ASN_PREFIX, "").trim() }

    val isMobile = obj.optBoolean("mobile", false)
    val isProxy = obj.optBoolean("proxy", false)
    val isHosting = obj.optBoolean("hosting", false)

    ParsedIpIntel(
        exitIp = ip,
        countryCode = normalizeRegionCode(obj.optCleanString("countryCode")),
        country = obj.optCleanString("country"),
        regionName = obj.optCleanString("regionName"),
        city = obj.optCleanString("city"),
        asn = asnStr,
        isp = isp,
        isDatacenter = isHosting,
        isProxy = isProxy,
        isMobile = isMobile,
        isResidential = if (!isHosting && !isProxy) true else null,
    )
}.getOrNull()

private fun parseIpQuery(body: String): ParsedIpIntel? = runCatching {
    val obj = JSONObject(body)
    val ip = obj.optCleanString("ip")
    if (ip.isBlank()) return null

    val ispObj = obj.optJSONObject("isp")
    val locObj = obj.optJSONObject("location")
    val riskObj = obj.optJSONObject("risk")

    val asnRaw = ispObj?.optCleanString("asn").orEmpty()
    val asnStr = when {
        asnRaw.startsWith("AS", ignoreCase = true) -> asnRaw.uppercase(Locale.ROOT)
        asnRaw.toIntOrNull() != null -> "AS$asnRaw"
        else -> ""
    }
    val ispName = ispObj?.optCleanString("isp").orEmpty()
        .ifBlank { ispObj?.optCleanString("org").orEmpty() }

    val riskScore = riskObj?.takeIf { it.has("risk_score") && !it.isNull("risk_score") }
        ?.optInt("risk_score", -1)
        ?.takeIf { it in 0..100 }

    ParsedIpIntel(
        exitIp = ip,
        countryCode = normalizeRegionCode(locObj?.optCleanString("country_code")),
        country = locObj?.optCleanString("country").orEmpty(),
        regionName = locObj?.optCleanString("state").orEmpty(),
        city = locObj?.optCleanString("city").orEmpty(),
        asn = asnStr,
        isp = ispName,
        fraudScore = riskScore,
        isMobile = riskObj?.optBoolean("is_mobile", false) == true,
        isVpn = riskObj?.optBoolean("is_vpn", false) == true,
        isTor = riskObj?.optBoolean("is_tor", false) == true,
        isProxy = riskObj?.optBoolean("is_proxy", false) == true,
        isDatacenter = riskObj?.optBoolean("is_datacenter", false) == true,
    )
}.getOrNull()

private fun parseIpWhoIs(body: String): ParsedIpIntel? = runCatching {
    val obj = JSONObject(body)
    if (!obj.optBoolean("success", true)) return null
    val ip = obj.optCleanString("ip")
    if (ip.isBlank()) return null

    val conn = obj.optJSONObject("connection")
    val asnNum = conn?.optInt("asn", 0) ?: 0
    val isp = conn?.optCleanString("isp").orEmpty().ifBlank { conn?.optCleanString("org").orEmpty() }
    val looksDc = looksLikeDatacenterIsp(isp)

    ParsedIpIntel(
        exitIp = ip,
        countryCode = normalizeRegionCode(obj.optCleanString("country_code")),
        country = obj.optCleanString("country"),
        regionName = obj.optCleanString("region"),
        city = obj.optCleanString("city"),
        asn = if (asnNum > 0) "AS$asnNum" else "",
        isp = isp,
        isDatacenter = looksDc,
    )
}.getOrNull()

private fun looksLikeDatacenterIsp(isp: String): Boolean {
    val lower = isp.lowercase(Locale.ROOT)
    return lower.isNotBlank() && DATACENTER_KEYWORDS.any { lower.contains(it) }
}

private fun looksLikeEduIsp(isp: String): Boolean {
    val lower = isp.lowercase(Locale.ROOT)
    return lower.isNotBlank() && EDU_KEYWORDS.any { lower.contains(it) }
}

private fun mergeIpIntel(
    ipPure: ParsedIpIntel?,
    ipApiCom: ParsedIpIntel?,
    ipQuery: ParsedIpIntel?,
    ipWho: ParsedIpIntel?,
    cfIp: String,
    cfLoc: String,
): ParsedIpIntel? {
    val ordered = listOfNotNull(ipPure, ipApiCom, ipQuery, ipWho)
    val exitIp = ordered.firstNotNullOfOrNull { it.exitIp.takeIf(String::isNotBlank) } ?: cfIp
    if (exitIp.isBlank()) return null

    val countryCode = ordered.firstNotNullOfOrNull { it.countryCode.takeIf(String::isNotBlank) } ?: cfLoc
    val country = ordered.firstNotNullOfOrNull { it.country.takeIf(String::isNotBlank) }.orEmpty()
    val regionName = ordered.firstNotNullOfOrNull { it.regionName.takeIf(String::isNotBlank) }.orEmpty()
    val city = ordered.firstNotNullOfOrNull { it.city.takeIf(String::isNotBlank) }.orEmpty()
    val asn = ordered.firstNotNullOfOrNull { it.asn.takeIf(String::isNotBlank) }.orEmpty()
    val isp = ordered.firstNotNullOfOrNull { it.isp.takeIf(String::isNotBlank) }.orEmpty()

    val isMobile = (ipApiCom?.isMobile == true) || (ipQuery?.isMobile == true)
    val isVpn = ipQuery?.isVpn == true
    val isProxy = (ipApiCom?.isProxy == true) || (ipQuery?.isProxy == true)
    val isTor = ipQuery?.isTor == true
    val isBroadcast = ipPure?.isBroadcast

    val isDatacenter = when {
        isMobile -> false
        ipPure?.isResidential != null -> !ipPure.isResidential
        ipApiCom?.isDatacenter == true || ipQuery?.isDatacenter == true || ipWho?.isDatacenter == true -> true
        else -> looksLikeDatacenterIsp(isp)
    }

    val ipType = when {
        isMobile -> NodeIpType.MOBILE
        looksLikeEduIsp(isp) -> NodeIpType.EDUCATION
        isDatacenter -> NodeIpType.DATACENTER
        ipPure?.isResidential == true -> NodeIpType.ISP
        ipApiCom != null && !ipApiCom.isDatacenter -> NodeIpType.ISP
        ipQuery != null && !ipQuery.isDatacenter -> NodeIpType.ISP
        else -> NodeIpType.UNKNOWN
    }

    val fraudScore: Int? = when {
        ipPure?.fraudScore != null -> ipPure.fraudScore.coerceIn(0, 100)
        ordered.isNotEmpty() -> {
            var estimated = when (ipType) {
                NodeIpType.MOBILE -> 6
                NodeIpType.ISP -> 10
                NodeIpType.EDUCATION -> 12
                NodeIpType.BUSINESS -> 18
                NodeIpType.DATACENTER -> 36
                NodeIpType.UNKNOWN -> 22
            }
            if (isProxy) estimated += 24
            if (isVpn) estimated += 22
            if (isTor) estimated += 40
            val iqScore = ipQuery?.fraudScore?.takeIf { it > 0 }
            val combined = if (iqScore != null) maxOf(iqScore, estimated) else estimated
            combined.coerceIn(0, 100)
        }
        else -> null
    }

    return ParsedIpIntel(
        exitIp = exitIp,
        countryCode = countryCode,
        country = country,
        regionName = regionName,
        city = city,
        asn = asn,
        isp = isp,
        ipType = ipType,
        fraudScore = fraudScore,
        isBroadcast = isBroadcast,
        isDatacenter = isDatacenter,
        isVpn = isVpn,
        isProxy = isProxy,
        isTor = isTor,
        isMobile = isMobile,
    )
}

private data class FastComClientInfo(
    val ip: String = "",
    val countryCode: String = "",
    val asnNumber: String = "",
)

private fun parseFastComClient(res: ProxyHttpProbePayload): FastComClientInfo {
    if (!res.ok || res.statusCode != 200 || !res.body.trim().startsWith("{")) return FastComClientInfo()
    return runCatching {
        val obj = JSONObject(res.body)
        val client = obj.optJSONObject("client") ?: return FastComClientInfo()
        val ip = client.optCleanString("ip")
        val asn = client.optCleanString("asn").replace("AS", "", ignoreCase = true).trim()
        val locObj = client.optJSONObject("location")
        val cc = normalizeRegionCode(locObj?.optCleanString("country"))
        FastComClientInfo(ip = ip, countryCode = cc, asnNumber = asn)
    }.getOrDefault(FastComClientInfo())
}

private fun sameIpv6Prefix(ipA: String, ipB: String): Boolean {
    val a = ipA.trim().lowercase(Locale.ROOT)
    val b = ipB.trim().lowercase(Locale.ROOT)
    if (a.isBlank() || b.isBlank() || !a.contains(":") || !b.contains(":")) return false
    if (a == b) return true
    val segA = a.split(":").take(4)
    val segB = b.split(":").take(4)
    return segA.size == 4 && segB.size == 4 && segA == segB
}

private fun isDifferentFromExitIp(candidateIp: String, ctx: ExitIpContext): Boolean {
    val ip = candidateIp.trim()
    if (!ctx.isStaticExitIp || ip.isBlank()) return false
    return when {
        ip.contains(":") -> ctx.exitIpv6.isNotBlank() && !sameIpv6Prefix(ip, ctx.exitIpv6)
        ip.contains(".") -> ctx.exitIpv4.isNotBlank() && !ip.equals(ctx.exitIpv4, ignoreCase = true)
        else -> false
    }
}

private fun isSameAsExitIp(candidateIp: String, ctx: ExitIpContext): Boolean {
    val ip = candidateIp.trim()
    if (ip.isBlank()) return false
    return when {
        ip.contains(":") -> ctx.exitIpv6.isNotBlank() && sameIpv6Prefix(ip, ctx.exitIpv6)
        ip.contains(".") -> ctx.exitIpv4.isNotBlank() && ip.equals(ctx.exitIpv4, ignoreCase = true)
        else -> false
    }
}

private fun resolveUnlockMethod(
    detectedRegion: String,
    observedIp: String,
    observedWarp: Boolean,
    ctx: ExitIpContext,
    observedAsn: String = "",
    extraRegionHint: String = "",
): UnlockMethod {
    val exitCc = normalizeRegionCode(ctx.countryCode)
    val svcCc = normalizeRegionCode(detectedRegion)
    val extraCc = normalizeRegionCode(extraRegionHint)
    val cleanObsAsn = observedAsn.replace("AS", "", ignoreCase = true).trim()

    // 1. Service routed through Cloudflare WARP while general exit is not WARP
    if (observedWarp && !ctx.cfWarp) return UnlockMethod.DNS

    // 2. Service sees a different exit IP or ASN on static exit nodes -> SmartDNS / SNI Proxy / outbound routing
    if (isDifferentFromExitIp(observedIp, ctx)) return UnlockMethod.DNS
    if (ctx.isStaticExitIp && ctx.asnNumber.isNotBlank() && cleanObsAsn.isNotBlank() && cleanObsAsn != ctx.asnNumber) {
        return UnlockMethod.DNS
    }

    // 3. Service region differs from node exit country -> cross-region DNS / routing unlock
    if (exitCc.isNotBlank() && svcCc.isNotBlank() && svcCc != exitCc) return UnlockMethod.DNS
    if (exitCc.isNotBlank() && extraCc.isNotBlank() && extraCc != exitCc) return UnlockMethod.DNS

    // 4. Positive confirmation of native unlock: matching observed IP, ASN, or directly-detected region
    if (isSameAsExitIp(observedIp, ctx)) return UnlockMethod.NATIVE
    if (ctx.asnNumber.isNotBlank() && cleanObsAsn.isNotBlank() && cleanObsAsn == ctx.asnNumber) return UnlockMethod.NATIVE
    if (exitCc.isNotBlank() && svcCc.isNotBlank() && svcCc == exitCc) return UnlockMethod.NATIVE

    return UnlockMethod.UNKNOWN
}

private fun parseKeyValueTrace(body: String): Map<String, String> {
    if (body.isBlank()) return emptyMap()
    return body.lineSequence().mapNotNull { line ->
        val idx = line.indexOf('=')
        if (idx > 0) line.substring(0, idx).trim() to line.substring(idx + 1).trim() else null
    }.toMap()
}

private fun normalizeRegionCode(raw: String?): String {
    val clean = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
    return if (clean.length == 2 && clean[0] in 'A'..'Z' && clean[1] in 'A'..'Z') clean else ""
}

private fun alpha3ToAlpha2(code3: String?): String {
    val clean = code3?.trim()?.uppercase(Locale.ROOT).orEmpty()
    if (clean.length != 3) return ""
    return ISO3_TO_ISO2[clean].orEmpty()
}

private fun extractNetflixRegion(res: ProxyHttpProbePayload): String? {
    if (!res.ok) return null
    val hintCc = normalizeRegionCode(res.hints["nf_country"])
    if (hintCc.isNotBlank()) return hintCc

    // Netflix path format is /<country>-<lang>/title/... or /<country>/title/...
    // e.g. /ar-en/title/81280792 -> AR (country), NOT EN (language)
    val pathMatch = REGEX_NF_PATH_REGION.find(res.finalUrl)?.groupValues?.getOrNull(1)
    if (!pathMatch.isNullOrBlank()) {
        val cc = normalizeRegionCode(pathMatch.substringBefore('-'))
        if (cc.isNotBlank() && cc != "EN") return cc
    }

    val bodyMatch = normalizeRegionCode(REGEX_NF_COUNTRY.find(res.body)?.groupValues?.getOrNull(1))
    if (bodyMatch.isNotBlank()) return bodyMatch

    return if (res.statusCode == 200 && res.finalUrl.contains("netflix.com/title/", ignoreCase = true)) {
        "US"
    } else null
}

private fun formatLocationDisplay(
    countryCode: String,
    country: String,
    regionName: String,
    city: String,
): String {
    val cc = normalizeRegionCode(countryCode)
    val localizedCountry = if (cc.isNotBlank()) {
        runCatching { Locale("", cc).getDisplayCountry(Locale.getDefault()) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() && !it.equals(cc, ignoreCase = true) }
            .orEmpty()
    } else ""

    val primaryCountry = localizedCountry.ifBlank { country.trim() }
    val subArea = city.trim().ifBlank { regionName.trim() }
    val parts = buildList {
        if (primaryCountry.isNotBlank()) add(primaryCountry)
        if (subArea.isNotBlank() &&
            !subArea.equals(primaryCountry, ignoreCase = true) &&
            !subArea.equals(country.trim(), ignoreCase = true)
        ) {
            add(subArea)
        }
    }
    val base = parts.joinToString(" · ")
    return when {
        base.isNotBlank() && cc.isNotBlank() -> "$base ($cc)"
        base.isNotBlank() -> base
        cc.isNotBlank() -> cc
        else -> ""
    }
}

private fun formatAsnIsp(asn: String, isp: String): String {
    val cleanAsn = asn.trim()
    val cleanIsp = isp.trim().let { raw ->
        if (cleanAsn.isNotBlank() && raw.startsWith(cleanAsn, ignoreCase = true)) {
            raw.removePrefix(cleanAsn).trim().trimStart('-', '·', ' ')
        } else raw
    }
    return listOf(cleanAsn, cleanIsp).filter { it.isNotBlank() }.joinToString(" · ")
}

private fun countryCodeToFlagEmoji(cc: String): String {
    val clean = normalizeRegionCode(cc)
    if (clean.isBlank()) return "🌐"
    val first = Character.codePointAt(clean, 0) - 0x41 + 0x1F1E6
    val second = Character.codePointAt(clean, 1) - 0x41 + 0x1F1E6
    return String(Character.toChars(first)) + String(Character.toChars(second))
}

private fun buildReportCopyText(context: Context, report: NodeProbeReport): String = buildString {
    val d = report.detail
    val protocol = d?.leafType?.ifBlank { d.type }?.ifBlank { report.fallbackType } ?: report.fallbackType
    appendLine("【${report.proxyTitle}】")
    appendLine("Protocol: $protocol" + (d?.addr?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""))
    report.latencyMs?.let { ms ->
        appendLine("Latency: ${if (ms >= 0) "${ms}ms" else "Timeout"}")
    }
    if (report.exitIp.isNotBlank()) {
        val loc = formatLocationDisplay(report.countryCode, report.country, report.regionName, report.city)
        appendLine("Exit IP: ${report.exitIp}" + if (loc.isNotBlank()) " ($loc)" else "")
        val org = formatAsnIsp(report.asn, report.isp)
        if (org.isNotBlank()) appendLine("ASN/ISP: $org")
    }
    report.fraudScore?.let { risk ->
        val ipAttr = when (report.isBroadcast) {
            false -> "Native"
            true -> "Broadcast"
            null -> ""
        }
        val meta = listOf(report.ipType.name, ipAttr).filter { it.isNotBlank() }.joinToString(", ")
        appendLine("Purity: ${100 - risk}/100 | Fraud Index: $risk/100 ($meta)")
    }
    append("Unlocks: ")
    append(
        report.unlocks.joinToString(" | ") { u ->
            val reg = if (u.region.isNotBlank()) "(${u.region})" else ""
            val via = when (u.method) {
                UnlockMethod.NATIVE -> "Native"
                UnlockMethod.DNS -> "DNS"
                UnlockMethod.UNKNOWN -> ""
            }
            val st = when (u.status) {
                UnlockStatus.FULL -> "✓$via$reg"
                UnlockStatus.ORIGINALS -> if (via.isNotBlank()) "Orig/$via$reg" else "Orig$reg"
                UnlockStatus.PARTIAL -> if (via.isNotBlank()) "API/$via$reg" else "API$reg"
                UnlockStatus.BLOCKED -> "✕$reg"
                UnlockStatus.FAILED -> "?"
                UnlockStatus.TESTING -> "…"
            }
            "${u.name}:$st"
        }
    )
}

/**
 * Full-screen HUD Dialog wrapper used in [ProxyActivity] and modal [QuickHudActivity].
 */
@Composable
fun NodeInspectorDialog(
    proxy: Proxy,
    canSelect: Boolean,
    isAlreadySelected: Boolean,
    onSelectNode: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val cfg = LocalConfiguration.current
    val maxWidth = if (cfg.screenWidthDp >= 600) 520.dp else 420.dp
    val maxHeight = (cfg.screenHeightDp * 0.84f).dp.coerceIn(400.dp, 680.dp)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 18.dp)
                .widthIn(max = maxWidth)
                .heightIn(max = maxHeight)
        ) {
            HudDialogCard(
                cornerRadius = 22.dp,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
            ) {
                NodeInspectorBody(
                    proxy = proxy,
                    compact = false,
                    canSelect = canSelect && !isAlreadySelected,
                    onSelectNode = onSelectNode,
                    onClose = onDismiss,
                )
            }
        }
    }
}

/**
 * Compact inline inspector used inside [QuickHudOverlayService] floating window (no secondary Dialog
 * window token required).
 */
@Composable
fun NodeInspectorInlinePane(
    proxy: Proxy,
    contentHeightDp: Dp,
    canSelect: Boolean,
    isAlreadySelected: Boolean,
    onSelectNode: (() -> Unit)?,
    onBack: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(contentHeightDp)
    ) {
        NodeInspectorBody(
            proxy = proxy,
            compact = true,
            canSelect = canSelect && !isAlreadySelected,
            onSelectNode = onSelectNode,
            onClose = onBack,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NodeInspectorBody(
    proxy: Proxy,
    compact: Boolean,
    canSelect: Boolean,
    onSelectNode: (() -> Unit)?,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent
    val scope = rememberCoroutineScope()

    var probeGeneration by remember(proxy.name) { mutableIntStateOf(0) }
    var report by remember(proxy.name, probeGeneration) {
        mutableStateOf(
            NodeProbeReport(
                proxyName = proxy.name,
                proxyTitle = proxy.title.ifBlank { proxy.name },
                fallbackType = proxy.type.ifBlank { proxy.subtitle },
            )
        )
    }

    LaunchedEffect(proxy.name, probeGeneration) {
        val configuredUrl = runCatching { ServiceStore(context).delayTestUrl }
            .getOrDefault(ServiceStore.DEFAULT_DELAY_TEST_URL)
        runNodeDeepProbe(proxy, configuredUrl) { reducer ->
            report = report.reducer()
        }
    }

    val d = report.detail
    val effectiveProto = d?.leafType?.ifBlank { d.type }?.ifBlank { report.fallbackType } ?: report.fallbackType
    val effectiveAddr = d?.leafAddr?.ifBlank { d.addr }.orEmpty()

    Column(
        verticalArrangement = Arrangement.spacedBy(if (compact) 7.dp else 10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        // Header Row
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (compact) {
                InspectorMiniIconBtn(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    onClick = onClose
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = report.proxyTitle,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = if (compact) 12.5.sp else 14.5.sp
                    ),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    HudTechBadge(text = effectiveProto.ifBlank { "PROXY" }, accent = accent)
                    when (val ms = report.latencyMs) {
                        null -> Text(
                            text = stringResource(DesignR.string.opt_ni_unlock_testing),
                            style = HudMonoTextStyle.copy(fontSize = 10.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        -1L -> Text(
                            text = stringResource(DesignR.string.opt_proxy_timeout),
                            style = HudMonoTextStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                            color = ext.danger,
                        )
                        else -> {
                            val lc = when {
                                ms < 350 -> ext.success
                                ms <= 750 -> ext.warning
                                else -> ext.danger
                            }
                            Text(
                                text = "${ms} ms",
                                style = HudMonoTextStyle.copy(fontSize = 10.5.sp, fontWeight = FontWeight.Bold),
                                color = lc,
                            )
                        }
                    }
                }
            }

            // Re-test button
            InspectorMiniIconBtn(
                icon = Icons.Rounded.Refresh,
                tint = accent,
                enabled = !report.isProbingAny,
                loading = report.isProbingAny,
                onClick = { probeGeneration++ }
            )

            // Copy report button
            InspectorMiniIconBtn(
                icon = Icons.Rounded.ContentCopy,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                onClick = {
                    val text = buildReportCopyText(context, report)
                    context.getSystemService<ClipboardManager>()
                        ?.setPrimaryClip(ClipData.newPlainText("node_probe", text))
                    Toast.makeText(context, DesignR.string.opt_ni_copied_toast, Toast.LENGTH_SHORT).show()
                }
            )

            if (!compact) {
                InspectorMiniIconBtn(
                    icon = Icons.Rounded.Close,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    onClick = onClose
                )
            }
        }

        // Scrollable Inspection Cards
        Column(
            verticalArrangement = Arrangement.spacedBy(if (compact) 7.dp else 9.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = compact)
                .verticalScroll(rememberScrollState())
        ) {
            // Section 1: Protocol & Transport Capabilities
            InspectorSectionCard(
                title = stringResource(DesignR.string.opt_ni_sec_protocol),
                icon = Icons.Rounded.Hub,
                accent = accent,
            ) {
                if (effectiveAddr.isNotBlank()) {
                    InspectorKeyValueRow(
                        label = stringResource(DesignR.string.opt_ni_server),
                        value = effectiveAddr,
                        mono = true,
                    )
                }
                if (d != null && d.chain.size > 1) {
                    InspectorKeyValueRow(
                        label = stringResource(DesignR.string.opt_ni_chain),
                        value = d.chain.joinToString(" → "),
                        mono = false,
                    )
                }
                if (!d?.providerName.isNullOrBlank()) {
                    InspectorKeyValueRow(
                        label = stringResource(DesignR.string.opt_ni_provider),
                        value = d?.providerName.orEmpty(),
                        mono = false,
                    )
                }
                if (!d?.dialerProxy.isNullOrBlank()) {
                    InspectorKeyValueRow(
                        label = stringResource(DesignR.string.opt_ni_relay),
                        value = d?.dialerProxy.orEmpty(),
                        mono = false,
                    )
                }

                // Capability Badges
                val caps = buildList {
                    add("UDP" to (d?.udp == true))
                    if (d?.xudp == true) add("XUDP" to true)
                    if (d?.uot == true) add("UoT" to true)
                    if (d?.tfo == true) add("TFO" to true)
                    if (d?.mptcp == true) add("MPTCP" to true)
                    if (d?.smux == true) add("SMUX" to true)
                    if (report.ipv6Supported != null) {
                        add(
                            stringResource(
                                if (report.ipv6Supported == true) DesignR.string.opt_ni_ipv6_yes
                                else DesignR.string.opt_ni_ipv6_no
                            ) to (report.ipv6Supported == true)
                        )
                    }
                }
                if (caps.isNotEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp)
                    ) {
                        caps.take(5).forEach { (label, active) ->
                            HudTechBadge(
                                text = label,
                                accent = if (active) ext.success else MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                }
            }

            // Section 2: Exit IP & Geo / ASN
            InspectorSectionCard(
                title = stringResource(DesignR.string.opt_ni_sec_exit),
                icon = Icons.Rounded.Public,
                accent = accent,
            ) {
                when {
                    report.ipLoading -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(vertical = 4.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 1.8.dp,
                                color = accent
                            )
                            Text(
                                text = stringResource(DesignR.string.opt_ni_probing),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    report.ipError || report.exitIp.isBlank() -> {
                        Text(
                            text = stringResource(DesignR.string.opt_ni_probe_failed),
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.danger,
                        )
                    }
                    else -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(ext.cardSurface)
                                .border(0.7.dp, ext.cardBorder, RoundedCornerShape(8.dp))
                                .bouncyClickable(pressedScale = 0.98f) {
                                    context.getSystemService<ClipboardManager>()?.setPrimaryClip(
                                        ClipData.newPlainText("exit_ip", report.exitIp)
                                    )
                                    Toast.makeText(
                                        context,
                                        context.getString(DesignR.string.opt_ni_ip_copied_toast, report.exitIp),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                                .padding(horizontal = 9.dp, vertical = 6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = countryCodeToFlagEmoji(report.countryCode),
                                    fontSize = 15.sp,
                                )
                                Text(
                                    text = report.exitIp,
                                    style = HudMonoTextStyle.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Bold),
                                    color = accent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(13.dp)
                            )
                        }

                        val locText = formatLocationDisplay(
                            countryCode = report.countryCode,
                            country = report.country,
                            regionName = report.regionName,
                            city = report.city,
                        )
                        if (locText.isNotBlank()) {
                            InspectorKeyValueRow(
                                label = stringResource(DesignR.string.opt_ni_location),
                                value = locText,
                                mono = false,
                            )
                        }
                        val asnIsp = formatAsnIsp(report.asn, report.isp)
                        if (asnIsp.isNotBlank()) {
                            InspectorKeyValueRow(
                                label = stringResource(DesignR.string.opt_ni_asn),
                                value = asnIsp,
                                mono = false,
                            )
                        }
                    }
                }
            }

            // Section 3: IP Purity & Fraud Risk Index
            if (!report.ipLoading && report.fraudScore != null) {
                val risk = report.fraudScore!!
                val purity = report.purityScore ?: (100 - risk)
                val (riskLabelRes, riskColor) = when {
                    risk <= 15 -> DesignR.string.opt_ni_risk_very_low to ext.success
                    risk <= 35 -> DesignR.string.opt_ni_risk_low to accent
                    risk <= 65 -> DesignR.string.opt_ni_risk_medium to ext.warning
                    else -> DesignR.string.opt_ni_risk_high to ext.danger
                }
                val ipTypeLabelRes = when (report.ipType) {
                    NodeIpType.ISP -> DesignR.string.opt_ni_type_isp
                    NodeIpType.MOBILE -> DesignR.string.opt_ni_type_mobile
                    NodeIpType.BUSINESS -> DesignR.string.opt_ni_type_business
                    NodeIpType.EDUCATION -> DesignR.string.opt_ni_type_edu
                    NodeIpType.DATACENTER -> DesignR.string.opt_ni_type_dc
                    NodeIpType.UNKNOWN -> DesignR.string.opt_ni_type_unknown
                }
                val ipTypeColor = when (report.ipType) {
                    NodeIpType.ISP, NodeIpType.MOBILE -> ext.success
                    NodeIpType.BUSINESS, NodeIpType.EDUCATION -> accent
                    NodeIpType.DATACENTER -> ext.warning
                    NodeIpType.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
                }

                InspectorSectionCard(
                    title = stringResource(DesignR.string.opt_ni_sec_purity),
                    icon = Icons.Rounded.VerifiedUser,
                    accent = riskColor,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        // Purity meter
                        Column(
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(9.dp))
                                .background(ext.cardSurface)
                                .border(0.7.dp, ext.cardBorder, RoundedCornerShape(9.dp))
                                .padding(horizontal = 9.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = stringResource(DesignR.string.opt_ni_purity_score),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "$purity",
                                    style = HudMonoTextStyle.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold),
                                    color = riskColor,
                                )
                                Text(
                                    text = "/100",
                                    style = HudMonoTextStyle.copy(fontSize = 10.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 2.dp)
                                )
                            }
                            Text(
                                text = stringResource(ipTypeLabelRes),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                                color = ipTypeColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        // Fraud Risk meter
                        Column(
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(9.dp))
                                .background(ext.cardSurface)
                                .border(0.7.dp, ext.cardBorder, RoundedCornerShape(9.dp))
                                .padding(horizontal = 9.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = stringResource(DesignR.string.opt_ni_fraud_score),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "$risk",
                                    style = HudMonoTextStyle.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold),
                                    color = riskColor,
                                )
                                Text(
                                    text = "/100",
                                    style = HudMonoTextStyle.copy(fontSize = 10.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 2.dp)
                                )
                            }
                            Text(
                                text = stringResource(riskLabelRes),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                                color = riskColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    // Clean Purity Progress Bar
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(CircleShape)
                            .background(ext.cardSurface)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction = (purity / 100f).coerceIn(0.04f, 1f))
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .background(Brush.horizontalGradient(listOf(riskColor, accent)))
                        )
                    }

                    // Risk / Cleanliness Tag Chips
                    val riskFlags = buildList {
                        if (report.isDatacenter) add(stringResource(DesignR.string.opt_ni_flag_dc) to ext.warning)
                        if (report.isVpn) add(stringResource(DesignR.string.opt_ni_flag_vpn) to ext.warning)
                        if (report.isProxy) add(stringResource(DesignR.string.opt_ni_flag_proxy) to ext.danger)
                        if (report.isAbuser) add(stringResource(DesignR.string.opt_ni_flag_abuser) to ext.danger)
                        if (report.isTor) add(stringResource(DesignR.string.opt_ni_flag_tor) to ext.danger)
                        if (report.isCrawler) add(stringResource(DesignR.string.opt_ni_flag_crawler) to ext.warning)
                        if (report.cfWarp) add(stringResource(DesignR.string.opt_ni_flag_warp) to ext.accentViolet)
                    }
                    val flags = buildList {
                        when (report.isBroadcast) {
                            false -> add(stringResource(DesignR.string.opt_ni_flag_native) to ext.success)
                            true -> add(stringResource(DesignR.string.opt_ni_flag_broadcast) to ext.warning)
                            null -> Unit
                        }
                        addAll(riskFlags)
                        if (riskFlags.isEmpty() && report.isBroadcast != true && risk <= 15) {
                            add(stringResource(DesignR.string.opt_ni_flag_clean) to ext.success)
                        }
                    }
                    if (flags.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            flags.forEach { (text, color) ->
                                HudTechBadge(text = text, accent = color)
                            }
                        }
                    }
                }
            }

            // Section 4: Streaming & AI Unlocks (2-column grid)
            InspectorSectionCard(
                title = stringResource(DesignR.string.opt_ni_sec_unlocks),
                icon = Icons.Rounded.MovieFilter,
                accent = ext.accentViolet,
            ) {
                val rows = report.unlocks.chunked(2)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    rows.forEach { pair ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            pair.forEach { item ->
                                UnlockBadgeTile(
                                    item = item,
                                    accent = accent,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (pair.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        // Chain Proxy Quick Assignment Row (Set as Front / Set as Landing)
        val navCtx = LocalContext.current
        if (navCtx !is NodeWorkshopActivity) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(ext.recessedSurface)
                        .border(0.8.dp, ext.accentCyan.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                        .tvFocusHighlight(10)
                        .bouncyClickable(pressedScale = 0.96f) {
                            onClose()
                            navCtx.startActivity(
                                android.content.Intent(navCtx, NodeWorkshopActivity::class.java)
                                    .putExtra(NodeWorkshopActivity.EXTRA_INITIAL_TAB, "chain")
                                    .putExtra(NodeWorkshopActivity.EXTRA_PREFILL_FRONT, report.proxyName)
                            )
                        }
                        .padding(vertical = 8.dp, horizontal = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FlightTakeoff,
                        contentDescription = null,
                        tint = ext.accentCyan,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = stringResource(DesignR.string.opt_ni_set_front),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = ext.accentCyan,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (report.detail?.isGroup != true) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(ext.recessedSurface)
                            .border(0.8.dp, ext.accentViolet.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                            .tvFocusHighlight(10)
                            .bouncyClickable(pressedScale = 0.96f) {
                                onClose()
                                navCtx.startActivity(
                                    android.content.Intent(navCtx, NodeWorkshopActivity::class.java)
                                        .putExtra(NodeWorkshopActivity.EXTRA_INITIAL_TAB, "chain")
                                        .putExtra(NodeWorkshopActivity.EXTRA_PREFILL_LANDING, report.proxyName)
                                )
                            }
                            .padding(vertical = 8.dp, horizontal = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FlightLand,
                            contentDescription = null,
                            tint = ext.accentViolet,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = stringResource(DesignR.string.opt_ni_set_landing),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = ext.accentViolet,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Bottom Action Bar (Switch to this node)
        if (canSelect && onSelectNode != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(11.dp))
                    .background(accent.copy(alpha = if (ext.isDark) 0.20f else 0.14f))
                    .border(1.dp, accent.copy(alpha = 0.60f), RoundedCornerShape(11.dp))
                    .tvFocusHighlight(11)
                    .bouncyClickable(pressedScale = 0.97f) {
                        onSelectNode()
                        onClose()
                    }
                    .padding(vertical = if (compact) 7.dp else 10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(DesignR.string.opt_ni_btn_select),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                )
            }
        }
    }
}

@Composable
private fun InspectorSectionCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accent: Color,
    content: @Composable ColumnScope.() -> Unit,
) {
    val ext = LocalCmfaColors.current
    val shape = RoundedCornerShape(12.dp)
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(ext.recessedSurface.copy(alpha = if (ext.isDark) 0.92f else 0.78f))
            .border(0.8.dp, ext.cardBorder, shape)
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        content()
    }
}

@Composable
private fun InspectorKeyValueRow(
    label: String,
    value: String,
    mono: Boolean,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 10.dp)
        )
        Text(
            text = value,
            style = if (mono) {
                HudMonoTextStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            } else {
                MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            },
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun UnlockBadgeTile(
    item: UnlockProbeItem,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val ext = LocalCmfaColors.current
    val methodTag = when (item.method) {
        UnlockMethod.NATIVE -> stringResource(DesignR.string.opt_ni_unlock_tag_native)
        UnlockMethod.DNS -> stringResource(DesignR.string.opt_ni_unlock_tag_dns)
        UnlockMethod.UNKNOWN -> ""
    }
    val statusText = when (item.status) {
        UnlockStatus.TESTING -> stringResource(DesignR.string.opt_ni_unlock_testing)
        UnlockStatus.FULL -> when (item.method) {
            UnlockMethod.NATIVE -> stringResource(DesignR.string.opt_ni_unlock_native)
            UnlockMethod.DNS -> stringResource(DesignR.string.opt_ni_unlock_dns)
            UnlockMethod.UNKNOWN -> stringResource(DesignR.string.opt_ni_unlock_full)
        }
        UnlockStatus.ORIGINALS -> {
            val base = stringResource(DesignR.string.opt_ni_unlock_originals)
            if (methodTag.isNotBlank()) "$base · $methodTag" else base
        }
        UnlockStatus.PARTIAL -> {
            val base = stringResource(DesignR.string.opt_ni_unlock_partial)
            if (methodTag.isNotBlank()) "$base · $methodTag" else base
        }
        UnlockStatus.BLOCKED -> stringResource(DesignR.string.opt_ni_unlock_blocked)
        UnlockStatus.FAILED -> stringResource(DesignR.string.opt_ni_unlock_failed)
    }
    val statusColor = when (item.status) {
        UnlockStatus.TESTING -> MaterialTheme.colorScheme.onSurfaceVariant
        UnlockStatus.FULL -> if (item.method == UnlockMethod.DNS) accent else ext.success
        UnlockStatus.ORIGINALS -> ext.warning
        UnlockStatus.PARTIAL -> if (item.method == UnlockMethod.NATIVE) ext.success else accent
        UnlockStatus.BLOCKED -> ext.danger
        UnlockStatus.FAILED -> MaterialTheme.colorScheme.outline
    }
    val statusIcon = when (item.status) {
        UnlockStatus.TESTING -> null
        UnlockStatus.FULL -> if (item.method == UnlockMethod.DNS) Icons.Rounded.Dns else Icons.Rounded.CheckCircle
        UnlockStatus.ORIGINALS -> Icons.Rounded.Adjust
        UnlockStatus.PARTIAL -> if (item.method == UnlockMethod.DNS) Icons.Rounded.Dns else Icons.Rounded.Adjust
        UnlockStatus.BLOCKED -> Icons.Rounded.Cancel
        UnlockStatus.FAILED -> Icons.Rounded.Schedule
    }
    val borderColor = when (item.status) {
        UnlockStatus.FULL -> statusColor.copy(alpha = 0.48f)
        UnlockStatus.ORIGINALS -> ext.warning.copy(alpha = 0.45f)
        UnlockStatus.PARTIAL -> statusColor.copy(alpha = 0.45f)
        UnlockStatus.BLOCKED -> ext.danger.copy(alpha = 0.35f)
        UnlockStatus.TESTING, UnlockStatus.FAILED -> ext.cardBorder
    }

    val regionCode = normalizeRegionCode(item.region)
    val shape = RoundedCornerShape(9.dp)
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .clip(shape)
            .background(ext.cardSurface)
            .border(BorderStroke(0.8.dp, borderColor), shape)
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (item.status == UnlockStatus.TESTING) {
                CircularProgressIndicator(
                    modifier = Modifier.size(11.dp),
                    strokeWidth = 1.6.dp,
                    color = accent,
                )
            } else if (regionCode.isNotBlank()) {
                val pillShape = RoundedCornerShape(5.dp)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier
                        .clip(pillShape)
                        .background(statusColor.copy(alpha = if (ext.isDark) 0.16f else 0.11f))
                        .border(0.6.dp, statusColor.copy(alpha = 0.32f), pillShape)
                        .padding(horizontal = 4.5.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = countryCodeToFlagEmoji(regionCode),
                        fontSize = 9.5.sp,
                    )
                    Text(
                        text = regionCode,
                        style = HudMonoTextStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                        color = statusColor,
                        maxLines = 1,
                    )
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.5.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (statusIcon != null) {
                Icon(
                    imageVector = statusIcon,
                    contentDescription = null,
                    tint = statusColor,
                    modifier = Modifier.size(11.dp)
                )
            }
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 9.8.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = statusColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun InspectorMiniIconBtn(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    enabled: Boolean = true,
    loading: Boolean = false,
    onClick: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val shape = RoundedCornerShape(8.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(28.dp)
            .clip(shape)
            .background(ext.recessedSurface)
            .border(0.8.dp, ext.cardBorder, shape)
            .tvFocusHighlight(8)
            .bouncyClickable(enabled = enabled, pressedScale = 0.92f, onClick = onClick)
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(13.dp),
                strokeWidth = 1.8.dp,
                color = tint
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}
