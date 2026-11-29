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
private val REGEX_NF_PATH_REGION = Regex("netflix\\.com/([a-z]{2}(?:-[a-z]{2})?)/title/", RegexOption.IGNORE_CASE)
private val REGEX_NF_COUNTRY = Regex("\"countryCode\"\\s*:\\s*\"([A-Z]{2})\"")
private val REGEX_YT_GL = Regex("\"INNERTUBE_CONTEXT_GL\"\\s*:\\s*\"([A-Z]{2})\"")
private val REGEX_DISNEY_LOCALE = Regex("disneyplus\\.com/([a-z]{2}-[a-z]{2})", RegexOption.IGNORE_CASE)
private val REGEX_TIKTOK_REGION = Regex("\"region\"\\s*:\\s*\"([A-Z]{2})\"")
private val REGEX_FLOAT_PREFIX = Regex("^([0-9]+(?:\\.[0-9]+)?)")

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
)

enum class NodeIpType { ISP, MOBILE, BUSINESS, EDUCATION, DATACENTER, UNKNOWN }

enum class UnlockStatus { TESTING, FULL, ORIGINALS, PARTIAL, BLOCKED, FAILED }

data class UnlockProbeItem(
    val id: String,
    val name: String,
    val status: UnlockStatus = UnlockStatus.TESTING,
    val region: String = "",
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
    val city: String = "",
    val asn: String = "",
    val isp: String = "",
    val datacenterName: String = "",
    val ipType: NodeIpType = NodeIpType.UNKNOWN,
    val fraudScore: Int? = null, // 0..100 (lower is cleaner)
    val abuserScoreRaw: String = "",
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
    onUpdate: (NodeProbeReport.() -> NodeProbeReport) -> Unit,
) = coroutineScope {
    val proxyName = proxy.name

    // 1. Instant metadata from Mihomo proxy table
    val detail = runCatching {
        val raw = withClash { queryProxyDetailJson(proxyName) }
        probeJson.decodeFromString(ProxyDetailPayload.serializer(), raw)
    }.getOrNull()
    onUpdate { copy(detail = detail) }

    // 2. Direct Latency Probe (gstatic 204)
    val latencyJob = async(Dispatchers.IO) {
        val r = probeHttp(
            proxyName = proxyName,
            url = "https://www.gstatic.com/generate_204",
            timeoutMs = 6000,
            followRedirects = false
        )
        val ms = if (r.ok && r.statusCode in 200..399) r.latencyMs.coerceAtLeast(1L) else -1L
        onUpdate { copy(latencyMs = ms) }
    }

    // 3. Exit IP + Geo + Purity + Fraud Score + IPv6 + CF WARP
    val ipJob = async(Dispatchers.IO) {
        val ipapiDeferred = async { probeHttp(proxyName, "https://api.ipapi.is/", timeoutMs = 7500) }
        val cfDeferred = async { probeHttp(proxyName, "https://www.cloudflare.com/cdn-cgi/trace", timeoutMs = 5500) }
        val ipv6Deferred = async { probeHttp(proxyName, "https://api6.ipify.org?format=json", timeoutMs = 4500) }

        val cfRes = cfDeferred.await()
        val cfMap = parseKeyValueTrace(cfRes.body)
        val cfWarp = cfMap["warp"]?.equals("on", ignoreCase = true) == true ||
            cfMap["warp"]?.equals("plus", ignoreCase = true) == true

        val ipv6Res = ipv6Deferred.await()
        val ipv6Ok = ipv6Res.ok && ipv6Res.statusCode == 200 && ipv6Res.body.contains(":")

        val ipapiRes = ipapiDeferred.await()
        val parsedIpApi = if (ipapiRes.ok && ipapiRes.statusCode == 200 && ipapiRes.body.trim().startsWith("{")) {
            parseIpApiIs(ipapiRes.body)
        } else null

        if (parsedIpApi != null) {
            onUpdate {
                copy(
                    ipLoading = false,
                    exitIp = parsedIpApi.exitIp,
                    ipv6Supported = ipv6Ok,
                    countryCode = parsedIpApi.countryCode,
                    country = parsedIpApi.country,
                    city = parsedIpApi.city,
                    asn = parsedIpApi.asn,
                    isp = parsedIpApi.isp,
                    datacenterName = parsedIpApi.datacenterName,
                    ipType = parsedIpApi.ipType,
                    fraudScore = parsedIpApi.fraudScore,
                    abuserScoreRaw = parsedIpApi.abuserScoreRaw,
                    isDatacenter = parsedIpApi.isDatacenter,
                    isVpn = parsedIpApi.isVpn,
                    isProxy = parsedIpApi.isProxy,
                    isAbuser = parsedIpApi.isAbuser,
                    isTor = parsedIpApi.isTor,
                    isCrawler = parsedIpApi.isCrawler,
                    isMobile = parsedIpApi.isMobile,
                    cfWarp = cfWarp,
                    ipError = false,
                )
            }
            return@async parsedIpApi.countryCode
        }

        // Fallback 1: ipwho.is
        val ipwhoRes = probeHttp(proxyName, "https://ipwho.is/", timeoutMs = 6500)
        val parsedIpWho = if (ipwhoRes.ok && ipwhoRes.statusCode == 200 && ipwhoRes.body.trim().startsWith("{")) {
            parseIpWhoIs(ipwhoRes.body)
        } else null

        if (parsedIpWho != null) {
            onUpdate {
                copy(
                    ipLoading = false,
                    exitIp = parsedIpWho.exitIp,
                    ipv6Supported = ipv6Ok,
                    countryCode = parsedIpWho.countryCode,
                    country = parsedIpWho.country,
                    city = parsedIpWho.city,
                    asn = parsedIpWho.asn,
                    isp = parsedIpWho.isp,
                    ipType = parsedIpWho.ipType,
                    fraudScore = parsedIpWho.fraudScore,
                    isDatacenter = parsedIpWho.isDatacenter,
                    cfWarp = cfWarp,
                    ipError = false,
                )
            }
            return@async parsedIpWho.countryCode
        }

        // Fallback 2: Cloudflare trace
        val cfIp = cfMap["ip"].orEmpty()
        val cfLoc = cfMap["loc"].orEmpty()
        if (cfIp.isNotBlank()) {
            onUpdate {
                copy(
                    ipLoading = false,
                    exitIp = cfIp,
                    ipv6Supported = ipv6Ok,
                    countryCode = cfLoc,
                    country = cfLoc,
                    cfWarp = cfWarp,
                    ipError = false,
                )
            }
            return@async cfLoc
        }

        onUpdate { copy(ipLoading = false, ipv6Supported = ipv6Ok, ipError = true) }
        ""
    }

    fun updateUnlock(id: String, status: UnlockStatus, region: String = "") {
        onUpdate {
            copy(
                unlocks = unlocks.map { item ->
                    if (item.id == id) item.copy(status = status, region = region) else item
                }
            )
        }
    }

    // 4. Streaming & AI Unlock Probes (all concurrent)
    val netflixJob = async(Dispatchers.IO) {
        val licensedDeferred = async {
            probeHttp(proxyName, "https://www.netflix.com/title/81280792", timeoutMs = 7500)
        }
        val origDeferred = async {
            probeHttp(proxyName, "https://www.netflix.com/title/80018499", timeoutMs = 7500)
        }
        val lic = licensedDeferred.await()
        val orig = origDeferred.await()
        val region = extractNetflixRegion(lic) ?: extractNetflixRegion(orig) ?: ""
        when {
            !lic.ok && !orig.ok -> updateUnlock("netflix", UnlockStatus.FAILED)
            lic.statusCode == 200 -> updateUnlock("netflix", UnlockStatus.FULL, region)
            orig.statusCode == 200 -> updateUnlock("netflix", UnlockStatus.ORIGINALS, region)
            else -> updateUnlock("netflix", UnlockStatus.BLOCKED)
        }
    }

    val disneyJob = async(Dispatchers.IO) {
        val r = probeHttp(proxyName, "https://www.disneyplus.com/", timeoutMs = 7500)
        if (!r.ok) {
            updateUnlock("disney", UnlockStatus.FAILED)
        } else {
            val lowerUrl = r.finalUrl.lowercase(Locale.ROOT)
            val lowerBody = r.body.lowercase(Locale.ROOT)
            val blocked = r.statusCode == 403 ||
                lowerUrl.contains("/unavailable") ||
                lowerBody.contains("not available in your region") ||
                lowerBody.contains("sorry, disney+ is not available")
            if (blocked) {
                updateUnlock("disney", UnlockStatus.BLOCKED)
            } else if (r.statusCode in 200..399) {
                val locMatch = REGEX_DISNEY_LOCALE.find(r.finalUrl)?.groupValues?.getOrNull(1)
                val region = locMatch?.substringAfter('-')?.uppercase(Locale.ROOT).orEmpty()
                updateUnlock("disney", UnlockStatus.FULL, region)
            } else {
                updateUnlock("disney", UnlockStatus.BLOCKED)
            }
        }
    }

    val youtubeJob = async(Dispatchers.IO) {
        val r = probeHttp(proxyName, "https://www.youtube.com/premium", timeoutMs = 7500)
        if (!r.ok) {
            updateUnlock("youtube", UnlockStatus.FAILED)
        } else if (r.body.contains("Premium is not available in your country", ignoreCase = true) ||
            r.body.contains("YouTube Premium is not available", ignoreCase = true)
        ) {
            updateUnlock("youtube", UnlockStatus.BLOCKED)
        } else if (r.statusCode in 200..399) {
            val gl = REGEX_YT_GL.find(r.body)?.groupValues?.getOrNull(1).orEmpty()
            if (gl == "CN" || gl == "RU") {
                updateUnlock("youtube", UnlockStatus.BLOCKED, gl)
            } else {
                updateUnlock("youtube", UnlockStatus.FULL, gl)
            }
        } else {
            updateUnlock("youtube", UnlockStatus.BLOCKED)
        }
    }

    val chatgptJob = async(Dispatchers.IO) {
        val traceDef = async { probeHttp(proxyName, "https://chatgpt.com/cdn-cgi/trace", timeoutMs = 6500) }
        val apiDef = async { probeHttp(proxyName, "https://api.openai.com/v1/models", timeoutMs = 6500) }
        val webDef = async { probeHttp(proxyName, "https://chatgpt.com/", timeoutMs = 6500) }

        val trace = traceDef.await()
        val api = apiDef.await()
        val web = webDef.await()
        val loc = parseKeyValueTrace(trace.body)["loc"].orEmpty().uppercase(Locale.ROOT)
        val geoBlocked = loc in AI_BLOCKED_REGIONS ||
            api.body.contains("unsupported_country", ignoreCase = true) ||
            web.body.contains("unsupported_country", ignoreCase = true) ||
            web.body.contains("OpenAI's services are not available in your country", ignoreCase = true)

        when {
            !trace.ok && !api.ok && !web.ok -> updateUnlock("chatgpt", UnlockStatus.FAILED)
            geoBlocked -> updateUnlock("chatgpt", UnlockStatus.BLOCKED, loc)
            web.ok && web.statusCode == 200 -> updateUnlock("chatgpt", UnlockStatus.FULL, loc)
            api.ok && api.statusCode == 401 -> updateUnlock("chatgpt", UnlockStatus.PARTIAL, loc)
            web.ok && web.statusCode == 403 -> updateUnlock("chatgpt", UnlockStatus.PARTIAL, loc)
            else -> updateUnlock("chatgpt", UnlockStatus.BLOCKED, loc)
        }
    }

    val geminiJob = async(Dispatchers.IO) {
        val r = probeHttp(proxyName, "https://gemini.google.com/", timeoutMs = 7500)
        val exitCc = ipJob.await().uppercase(Locale.ROOT)
        if (!r.ok) {
            updateUnlock("gemini", UnlockStatus.FAILED)
        } else {
            val lowerUrl = r.finalUrl.lowercase(Locale.ROOT)
            val blocked = lowerUrl.contains("/faq") ||
                r.body.contains("isn't currently supported in your country", ignoreCase = true) ||
                r.body.contains("not available in your country", ignoreCase = true) ||
                exitCc in AI_BLOCKED_REGIONS
            when {
                blocked -> updateUnlock("gemini", UnlockStatus.BLOCKED, exitCc)
                r.body.contains("45631641,null,true") || r.statusCode == 200 ->
                    updateUnlock("gemini", UnlockStatus.FULL, exitCc)
                else -> updateUnlock("gemini", UnlockStatus.BLOCKED, exitCc)
            }
        }
    }

    val claudeJob = async(Dispatchers.IO) {
        val r = probeHttp(proxyName, "https://claude.ai/login", timeoutMs = 7500)
        val exitCc = ipJob.await().uppercase(Locale.ROOT)
        if (!r.ok) {
            updateUnlock("claude", UnlockStatus.FAILED)
        } else {
            val lowerUrl = r.finalUrl.lowercase(Locale.ROOT)
            val blocked = lowerUrl.contains("/unavailable") ||
                r.body.contains("App unavailable", ignoreCase = true) ||
                r.body.contains("certain regions", ignoreCase = true) ||
                exitCc in AI_BLOCKED_REGIONS
            when {
                blocked -> updateUnlock("claude", UnlockStatus.BLOCKED, exitCc)
                r.statusCode == 200 || r.statusCode == 403 ->
                    updateUnlock("claude", UnlockStatus.FULL, exitCc)
                else -> updateUnlock("claude", UnlockStatus.BLOCKED, exitCc)
            }
        }
    }

    val tiktokJob = async(Dispatchers.IO) {
        val r = probeHttp(proxyName, "https://www.tiktok.com/", timeoutMs = 7500)
        if (!r.ok) {
            updateUnlock("tiktok", UnlockStatus.FAILED)
        } else {
            val region = REGEX_TIKTOK_REGION.find(r.body)?.groupValues?.getOrNull(1).orEmpty()
            when {
                r.statusCode == 403 || region == "CN" || region == "HK" ->
                    updateUnlock("tiktok", UnlockStatus.BLOCKED, region)
                region.isNotBlank() || r.statusCode == 200 ->
                    updateUnlock("tiktok", UnlockStatus.FULL, region)
                else -> updateUnlock("tiktok", UnlockStatus.BLOCKED)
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
    val countryCode: String,
    val country: String,
    val city: String,
    val asn: String,
    val isp: String,
    val datacenterName: String = "",
    val ipType: NodeIpType = NodeIpType.UNKNOWN,
    val fraudScore: Int? = null,
    val abuserScoreRaw: String = "",
    val isDatacenter: Boolean = false,
    val isVpn: Boolean = false,
    val isProxy: Boolean = false,
    val isAbuser: Boolean = false,
    val isTor: Boolean = false,
    val isCrawler: Boolean = false,
    val isMobile: Boolean = false,
)

private fun parseIpApiIs(body: String): ParsedIpIntel? = runCatching {
    val obj = JSONObject(body)
    val ip = obj.optString("ip")
    if (ip.isBlank()) return null

    val loc = obj.optJSONObject("location")
    val asnObj = obj.optJSONObject("asn")
    val companyObj = obj.optJSONObject("company")
    val dcObj = obj.optJSONObject("datacenter")

    val isDc = obj.optBoolean("is_datacenter", false)
    val isVpn = obj.optBoolean("is_vpn", false)
    val isProxy = obj.optBoolean("is_proxy", false)
    val isAbuser = obj.optBoolean("is_abuser", false)
    val isTor = obj.optBoolean("is_tor", false)
    val isCrawler = obj.optBoolean("is_crawler", false)
    val isMobile = obj.optBoolean("is_mobile", false)

    val companyType = companyObj?.optString("type").orEmpty().lowercase(Locale.ROOT)
    val asnType = asnObj?.optString("type").orEmpty().lowercase(Locale.ROOT)
    val effectiveType = companyType.ifBlank { asnType }

    val ipType = when {
        isMobile -> NodeIpType.MOBILE
        isDc || effectiveType == "hosting" -> NodeIpType.DATACENTER
        effectiveType == "isp" -> NodeIpType.ISP
        effectiveType == "business" -> NodeIpType.BUSINESS
        effectiveType == "education" || effectiveType == "government" -> NodeIpType.EDUCATION
        else -> NodeIpType.UNKNOWN
    }

    val abuserStr = companyObj?.optString("abuser_score").orEmpty()
        .ifBlank { asnObj?.optString("abuser_score").orEmpty() }
    val abuserFloat = REGEX_FLOAT_PREFIX.find(abuserStr)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 0.0

    var risk = when {
        abuserFloat <= 0.0005 -> 2
        abuserFloat <= 0.002 -> 6
        abuserFloat <= 0.005 -> 12
        abuserFloat <= 0.01 -> 18
        abuserFloat <= 0.03 -> 28
        abuserFloat <= 0.08 -> 38
        else -> 48
    }
    if (isDc) risk += 20
    if (isVpn) risk += 18
    if (isProxy) risk += 20
    if (isAbuser) risk += 24
    if (isTor) risk += 30
    if (isCrawler) risk += 10
    if (ipType == NodeIpType.ISP || ipType == NodeIpType.MOBILE) {
        risk = (risk - 2).coerceAtLeast(0)
    }

    val asnNum = asnObj?.optInt("asn", 0) ?: 0
    val asnStr = if (asnNum > 0) "AS$asnNum" else ""
    val ispName = companyObj?.optString("name").orEmpty()
        .ifBlank { asnObj?.optString("org").orEmpty() }

    ParsedIpIntel(
        exitIp = ip,
        countryCode = loc?.optString("country_code").orEmpty().uppercase(Locale.ROOT),
        country = loc?.optString("country").orEmpty(),
        city = loc?.optString("city").orEmpty(),
        asn = asnStr,
        isp = ispName,
        datacenterName = dcObj?.optString("datacenter").orEmpty(),
        ipType = ipType,
        fraudScore = risk.coerceIn(0, 100),
        abuserScoreRaw = abuserStr,
        isDatacenter = isDc,
        isVpn = isVpn,
        isProxy = isProxy,
        isAbuser = isAbuser,
        isTor = isTor,
        isCrawler = isCrawler,
        isMobile = isMobile,
    )
}.getOrNull()

private fun parseIpWhoIs(body: String): ParsedIpIntel? = runCatching {
    val obj = JSONObject(body)
    if (!obj.optBoolean("success", true)) return null
    val ip = obj.optString("ip")
    if (ip.isBlank()) return null

    val conn = obj.optJSONObject("connection")
    val asnNum = conn?.optInt("asn", 0) ?: 0
    val isp = conn?.optString("isp").orEmpty().ifBlank { conn?.optString("org").orEmpty() }
    val lowerIsp = isp.lowercase(Locale.ROOT)
    val looksDc = listOf("cloud", "hosting", "server", "datacenter", "amazon", "google", "digitalocean", "vultr", "linode", "oracle", "ovh", "hetzner", "alibaba", "tencent")
        .any { lowerIsp.contains(it) }

    ParsedIpIntel(
        exitIp = ip,
        countryCode = obj.optString("country_code").uppercase(Locale.ROOT),
        country = obj.optString("country"),
        city = obj.optString("city"),
        asn = if (asnNum > 0) "AS$asnNum" else "",
        isp = isp,
        ipType = if (looksDc) NodeIpType.DATACENTER else NodeIpType.UNKNOWN,
        fraudScore = if (looksDc) 32 else 15,
        isDatacenter = looksDc,
    )
}.getOrNull()

private fun parseKeyValueTrace(body: String): Map<String, String> {
    if (body.isBlank()) return emptyMap()
    return body.lineSequence().mapNotNull { line ->
        val idx = line.indexOf('=')
        if (idx > 0) line.substring(0, idx).trim() to line.substring(idx + 1).trim() else null
    }.toMap()
}

private fun extractNetflixRegion(res: ProxyHttpProbePayload): String? {
    if (!res.ok) return null
    val pathMatch = REGEX_NF_PATH_REGION.find(res.finalUrl)?.groupValues?.getOrNull(1)
    if (!pathMatch.isNullOrBlank()) {
        return pathMatch.substringAfterLast('-').uppercase(Locale.ROOT)
    }
    val bodyMatch = REGEX_NF_COUNTRY.find(res.body)?.groupValues?.getOrNull(1)
    if (!bodyMatch.isNullOrBlank()) return bodyMatch.uppercase(Locale.ROOT)
    return if (res.statusCode == 200) "US" else null
}

private fun countryCodeToFlagEmoji(cc: String): String {
    val clean = cc.trim().uppercase(Locale.ROOT)
    if (clean.length != 2 || !clean[0].isLetter() || !clean[1].isLetter()) return "🌐"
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
        val loc = listOf(report.country, report.city).filter { it.isNotBlank() }.joinToString(" · ")
        appendLine("Exit IP: ${report.exitIp} (${loc.ifBlank { report.countryCode }})")
        val org = listOf(report.asn, report.isp).filter { it.isNotBlank() }.joinToString(" ")
        if (org.isNotBlank()) appendLine("ASN/ISP: $org")
    }
    report.fraudScore?.let { risk ->
        appendLine("Purity: ${100 - risk}/100 | Fraud Index: $risk/100 (${report.ipType.name})")
    }
    append("Unlocks: ")
    append(
        report.unlocks.joinToString(" | ") { u ->
            val st = when (u.status) {
                UnlockStatus.FULL -> "✓" + if (u.region.isNotBlank()) "(${u.region})" else ""
                UnlockStatus.ORIGINALS -> "Orig"
                UnlockStatus.PARTIAL -> "API"
                UnlockStatus.BLOCKED -> "✕"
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
        runNodeDeepProbe(proxy) { reducer ->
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

                        val locText = listOf(report.country, report.city)
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                            .ifBlank { report.countryCode }
                        if (locText.isNotBlank()) {
                            InspectorKeyValueRow(
                                label = stringResource(DesignR.string.opt_ni_location),
                                value = locText,
                                mono = false,
                            )
                        }
                        val asnIsp = listOf(report.asn, report.isp).filter { it.isNotBlank() }.joinToString(" · ")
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
                    risk <= 60 -> DesignR.string.opt_ni_risk_medium to ext.warning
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
                    val flags = buildList {
                        if (report.isDatacenter) add(stringResource(DesignR.string.opt_ni_flag_dc) to ext.warning)
                        if (report.isVpn) add(stringResource(DesignR.string.opt_ni_flag_vpn) to ext.warning)
                        if (report.isProxy) add(stringResource(DesignR.string.opt_ni_flag_proxy) to ext.danger)
                        if (report.isAbuser) add(stringResource(DesignR.string.opt_ni_flag_abuser) to ext.danger)
                        if (report.isTor) add(stringResource(DesignR.string.opt_ni_flag_tor) to ext.danger)
                        if (report.isCrawler) add(stringResource(DesignR.string.opt_ni_flag_crawler) to ext.warning)
                        if (report.cfWarp) add(stringResource(DesignR.string.opt_ni_flag_warp) to ext.accentViolet)
                        if (isEmpty()) add(stringResource(DesignR.string.opt_ni_flag_clean) to ext.success)
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        flags.take(4).forEach { (text, color) ->
                            HudTechBadge(text = text, accent = color)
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
    val (statusText, statusColor) = when (item.status) {
        UnlockStatus.TESTING -> stringResource(DesignR.string.opt_ni_unlock_testing) to MaterialTheme.colorScheme.onSurfaceVariant
        UnlockStatus.FULL -> {
            val base = stringResource(DesignR.string.opt_ni_unlock_full)
            (if (item.region.isNotBlank()) "$base ${item.region}" else base) to ext.success
        }
        UnlockStatus.ORIGINALS -> stringResource(DesignR.string.opt_ni_unlock_originals) to ext.warning
        UnlockStatus.PARTIAL -> stringResource(DesignR.string.opt_ni_unlock_partial) to accent
        UnlockStatus.BLOCKED -> stringResource(DesignR.string.opt_ni_unlock_blocked) to ext.danger
        UnlockStatus.FAILED -> stringResource(DesignR.string.opt_ni_unlock_failed) to MaterialTheme.colorScheme.outline
    }

    val shape = RoundedCornerShape(9.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = modifier
            .clip(shape)
            .background(ext.cardSurface)
            .border(
                BorderStroke(
                    0.8.dp,
                    if (item.status == UnlockStatus.FULL) ext.success.copy(alpha = 0.45f)
                    else ext.cardBorder
                ),
                shape
            )
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Text(
            text = item.name,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        if (item.status == UnlockStatus.TESTING) {
            CircularProgressIndicator(
                modifier = Modifier.size(11.dp),
                strokeWidth = 1.6.dp,
                color = accent,
            )
        } else {
            Text(
                text = statusText,
                style = HudMonoTextStyle.copy(fontSize = 9.5.sp, fontWeight = FontWeight.Bold),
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
