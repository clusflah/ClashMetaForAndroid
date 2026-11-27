package com.github.kr328.clash

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.CmfaTheme
import com.github.kr328.clash.ui.theme.tvFocusHighlight
import com.github.kr328.clash.util.withClash
import com.github.kr328.clash.util.withProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

enum class DiagStatus { PASS, WARN, FAIL, RUNNING }

data class DiagnosticItem(
    val title: String,
    val status: DiagStatus,
    val summary: String,
    val detail: String,
    val suggestion: String? = null,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
)

class NetworkDiagnosticsActivity : BaseComposeActivity() {

    private var items by mutableStateOf<List<DiagnosticItem>>(emptyList())
    private var runningDiag by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            CmfaTheme {
                DiagnosticsScreen(
                    items = items,
                    running = runningDiag,
                    onBack = { finish() },
                    onRunAgain = ::runDiagnostics
                )
            }
        }

        runDiagnostics()
    }

    private fun runDiagnostics() {
        if (runningDiag) return
        runningDiag = true
        items = listOf(
            DiagnosticItem("Core & Profile", DiagStatus.RUNNING, "Checking...", ""),
            DiagnosticItem("TUN Interface & Routes", DiagStatus.RUNNING, "Checking...", ""),
            DiagnosticItem("DNS Resolution & Hijack Check", DiagStatus.RUNNING, "Checking...", ""),
            DiagnosticItem("Connectivity & Exit IP", DiagStatus.RUNNING, "Checking...", ""),
        )

        launch {
            val results = mutableListOf<DiagnosticItem>()
            val srvStore = ServiceStore(this@NetworkDiagnosticsActivity)

            // 1. Core & Profile Check
            val activeProfile = runCatching { withProfile { queryActive() } }.getOrNull()
            val mode = runCatching { withClash { queryTunnelState().mode } }.getOrNull()
            val coreItem = when {
                activeProfile == null -> DiagnosticItem(
                    title = "1. Core & Profile / 核心与配置",
                    status = DiagStatus.FAIL,
                    summary = "No active profile selected",
                    detail = "Import and activate a Clash YAML profile before starting the proxy.",
                    suggestion = "Open Profiles and import or select a subscription.",
                    actionLabel = "Open Profiles",
                    onAction = { startActivity(ProfilesActivity::class.intent) }
                )
                !clashRunning -> DiagnosticItem(
                    title = "1. Core & Profile / 核心与配置",
                    status = DiagStatus.WARN,
                    summary = "Core stopped (Profile: ${activeProfile.name})",
                    detail = "Proxy service is currently stopped. Network checks below test direct system network.",
                    suggestion = "Return to dashboard and tap Start to enable proxy.",
                    actionLabel = "Back to Dashboard",
                    onAction = { finish() }
                )
                else -> DiagnosticItem(
                    title = "1. Core & Profile / 核心与配置",
                    status = DiagStatus.PASS,
                    summary = "Running (${mode?.name ?: "Rule"}) • ${activeProfile.name}",
                    detail = "VPN Mode: ${uiStore.enableVpn}, Stack: ${srvStore.tunStackMode}, Low-RAM: ${srvStore.tvLowMemoryMode}"
                )
            }
            results.add(coreItem)
            items = results.toList()

            // 2. TUN Interface & Routes Check
            val tunItem = withContext(Dispatchers.IO) {
                val cm = getSystemService<ConnectivityManager>()
                val activeNet = cm?.activeNetwork
                val caps = activeNet?.let { cm.getNetworkCapabilities(it) }
                val lp = activeNet?.let { cm.getLinkProperties(it) }
                val hasVpn = cm?.allNetworks?.any {
                    cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
                } == true
                val dnsServers = lp?.dnsServers?.joinToString(", ") { it.hostAddress ?: "" }.orEmpty()

                when {
                    clashRunning && uiStore.enableVpn && !hasVpn -> DiagnosticItem(
                        title = "2. TUN Interface / 虚拟网卡状态",
                        status = DiagStatus.FAIL,
                        summary = "VPN transport not active",
                        detail = "Clash is running in VPN mode, but Android reports no active VPN interface.",
                        suggestion = "Check VPN consent permission or switch to Pure Proxy mode on restricted ROMs.",
                        actionLabel = "Network Settings",
                        onAction = { startActivity(NetworkSettingsActivity::class.intent) }
                    )
                    !srvStore.dnsHijacking && uiStore.enableVpn -> DiagnosticItem(
                        title = "2. TUN Interface / 虚拟网卡状态",
                        status = DiagStatus.WARN,
                        summary = "DNS Hijacking is OFF",
                        detail = "CIDR4=${srvStore.tunIpv4Cidr}, MTU=${srvStore.tunMtu}, IPv6=${srvStore.allowIpv6}\nSystem DNS: $dnsServers",
                        suggestion = "Enable DNS Hijacking in Network Settings so apps using hardcoded DNS still resolve through Clash.",
                        actionLabel = "Network Settings",
                        onAction = { startActivity(NetworkSettingsActivity::class.intent) }
                    )
                    else -> DiagnosticItem(
                        title = "2. TUN Interface / 虚拟网卡状态",
                        status = DiagStatus.PASS,
                        summary = if (hasVpn) "TUN Active (MTU ${srvStore.tunMtu})" else "Direct / Pure Proxy Network",
                        detail = "CIDR4: ${srvStore.tunIpv4Cidr} | IPv6: ${if (srvStore.allowIpv6) srvStore.tunIpv6Cidr else "Disabled"}\nDNS Hijack: ${srvStore.dnsHijacking} | Active DNS: ${dnsServers.ifBlank { "Auto" }}"
                    )
                }
            }
            results.add(tunItem)
            items = results.toList()

            // 3. DNS Resolution & Hijack Check
            val dnsItem = withContext(Dispatchers.IO) {
                val startMs = System.currentTimeMillis()
                val testDomains = listOf("www.gstatic.com", "github.com", "dns.alidns.com")
                val resolvedLines = mutableListOf<String>()
                var bogusCount = 0
                var fakeIpCount = 0

                for (domain in testDomains) {
                    val addrs = runCatching { InetAddress.getAllByName(domain).mapNotNull { it.hostAddress } }
                        .getOrNull()
                    if (addrs.isNullOrEmpty()) {
                        bogusCount++
                        resolvedLines.add("$domain → FAILED")
                    } else {
                        val first = addrs.first()
                        if (first == "0.0.0.0" || first == "127.0.0.1" || first == "::1") {
                            bogusCount++
                        }
                        if (first.startsWith("198.18.") || first.startsWith("28.")) {
                            fakeIpCount++
                        }
                        resolvedLines.add("$domain → ${addrs.take(2).joinToString(", ")}")
                    }
                }
                val elapsed = System.currentTimeMillis() - startMs

                when {
                    bogusCount > 0 -> DiagnosticItem(
                        title = "3. DNS & Hijack Check / DNS 劫持检测",
                        status = DiagStatus.FAIL,
                        summary = "$bogusCount domain(s) failed or returned polluted/loopback IP (${elapsed}ms)",
                        detail = resolvedLines.joinToString("\n"),
                        suggestion = "Local ISP/router DNS may be hijacked. Enable DNS Hijacking + Fake-IP or apply China DoH DNS template in Extended Override.",
                        actionLabel = "Extended Override",
                        onAction = { startActivity(ExtendedOverrideActivity::class.intent) }
                    )
                    else -> DiagnosticItem(
                        title = "3. DNS & Hijack Check / DNS 劫持检测",
                        status = DiagStatus.PASS,
                        summary = if (fakeIpCount > 0) "Healthy (Fake-IP active, ${elapsed}ms)" else "Healthy (${elapsed}ms)",
                        detail = resolvedLines.joinToString("\n")
                    )
                }
            }
            results.add(dnsItem)
            items = results.toList()

            // 4. Connectivity & Exit IP / Geo Lookup
            val exitItem = withContext(Dispatchers.IO) {
                val t0 = System.currentTimeMillis()
                val http204 = runCatching {
                    val conn = URL("https://www.gstatic.com/generate_204").openConnection() as HttpURLConnection
                    conn.connectTimeout = 5000
                    conn.readTimeout = 5000
                    conn.instanceFollowRedirects = false
                    conn.responseCode.also { conn.disconnect() }
                }.getOrElse { -1 }
                val latency = System.currentTimeMillis() - t0

                val ipInfo = fetchExitIpInfo()

                when {
                    http204 !in 200..299 && ipInfo == null -> DiagnosticItem(
                        title = "4. Connectivity & Exit IP / 连通性与出口归属",
                        status = DiagStatus.FAIL,
                        summary = "Outbound HTTPS probe failed (HTTP $http204)",
                        detail = "Unable to reach gstatic.com or IP lookup endpoints within 5s.",
                        suggestion = "Check active proxy node delay (URL Test) or inspect live Connections to see which rule matched.",
                        actionLabel = "Open Proxies",
                        onAction = { startActivity(ProxyActivity::class.intent) }
                    )
                    http204 !in 200..299 -> DiagnosticItem(
                        title = "4. Connectivity & Exit IP / 连通性与出口归属",
                        status = DiagStatus.WARN,
                        summary = "Exit IP reachable, but Google 204 probe failed (HTTP $http204)",
                        detail = ipInfo ?: "No IP info",
                        suggestion = "Current route may be Direct or node cannot reach Google. Switch proxy node or check rules.",
                        actionLabel = "Open Connections",
                        onAction = { startActivity(ConnectionsActivity::class.intent) }
                    )
                    else -> DiagnosticItem(
                        title = "4. Connectivity & Exit IP / 连通性与出口归属",
                        status = DiagStatus.PASS,
                        summary = "Connected (204 OK in ${latency}ms)",
                        detail = ipInfo ?: "Outbound HTTPS reachable"
                    )
                }
            }
            results.add(exitItem)
            items = results.toList()
            runningDiag = false
        }
    }

    private fun fetchExitIpInfo(): String? {
        // Primary: ipwho.is JSON
        runCatching {
            val conn = URL("https://ipwho.is/").openConnection() as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.setRequestProperty("User-Agent", "ClashMetaForAndroid")
            if (conn.responseCode == 200) {
                val body = conn.inputStream.bufferedReader().readText()
                conn.disconnect()
                val obj = JSONObject(body)
                if (obj.optBoolean("success", true)) {
                    val ip = obj.optString("ip")
                    val country = obj.optString("country")
                    val city = obj.optString("city")
                    val org = obj.optJSONObject("connection")?.optString("isp")
                        ?: obj.optJSONObject("connection")?.optString("org")
                        ?: ""
                    if (ip.isNotBlank()) {
                        return "Exit IP: $ip\nRegion: $country ${city.takeIf { it.isNotBlank() }?.let { "($it)" } ?: ""}\nISP/ASN: $org"
                    }
                }
            }
        }
        // Fallback: Cloudflare trace
        return runCatching {
            val conn = URL("https://www.cloudflare.com/cdn-cgi/trace").openConnection() as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            val lines = conn.inputStream.bufferedReader().readLines()
            conn.disconnect()
            val map = lines.mapNotNull {
                val idx = it.indexOf('=')
                if (idx > 0) it.substring(0, idx) to it.substring(idx + 1) else null
            }.toMap()
            val ip = map["ip"] ?: return null
            val loc = map["loc"] ?: "?"
            val colo = map["colo"] ?: "?"
            "Exit IP: $ip\nRegion: $loc (Cloudflare Edge: $colo)"
        }.getOrNull()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiagnosticsScreen(
    items: List<DiagnosticItem>,
    running: Boolean,
    onBack: () -> Unit,
    onRunAgain: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                title = { Text("Diagnostics / 一键网络诊断", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = onRunAgain, enabled = !running) {
                        if (running) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Re-run")
                        }
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(items) { item ->
                val (icon, tint) = when (item.status) {
                    DiagStatus.PASS -> Icons.Rounded.CheckCircle to Color(0xFF2E7D32)
                    DiagStatus.WARN -> Icons.Rounded.Warning to Color(0xFFEF6C00)
                    DiagStatus.FAIL -> Icons.Rounded.Error to MaterialTheme.colorScheme.error
                    DiagStatus.RUNNING -> Icons.Rounded.HourglassTop to MaterialTheme.colorScheme.primary
                }

                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvFocusHighlight(18)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (item.status == DiagStatus.RUNNING) {
                                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(icon, contentDescription = null, tint = tint)
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text(item.summary, style = MaterialTheme.typography.bodyMedium, color = tint, fontWeight = FontWeight.Medium)
                            }
                        }
                        if (item.detail.isNotBlank()) {
                            Text(
                                text = item.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (!item.suggestion.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "Fix Suggestion / 修复建议: ${item.suggestion}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                    if (item.actionLabel != null && item.onAction != null) {
                                        FilledTonalButton(onClick = item.onAction) {
                                            Text(item.actionLabel)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
