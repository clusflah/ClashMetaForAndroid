package com.github.kr328.clash

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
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
import androidx.compose.ui.unit.sp
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.withClash
import com.github.kr328.clash.util.withProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
                    onRunAgain = ::runDiagnostics,
                    onOpenAiDiag = { startActivity(AiDiagnosticsActivity::class.intent) }
                )
            }
        }

        runDiagnostics()
    }

    private fun localizedModeName(mode: TunnelState.Mode?): String = when (mode) {
        TunnelState.Mode.Global -> getString(DesignR.string.opt_mode_global)
        TunnelState.Mode.Direct -> getString(DesignR.string.opt_mode_direct)
        else -> getString(DesignR.string.opt_mode_rule)
    }

    private fun localizedBool(value: Boolean): String =
        getString(if (value) DesignR.string.opt_yes else DesignR.string.opt_no)

    private fun runDiagnostics() {
        if (runningDiag) return
        runningDiag = true

        val checking = getString(DesignR.string.opt_diag_checking)
        val titleCore = getString(DesignR.string.opt_diag_core)
        val titleTun = getString(DesignR.string.opt_diag_tun)
        val titleDns = getString(DesignR.string.opt_diag_dns)
        val titleExit = getString(DesignR.string.opt_diag_exit)

        items = listOf(
            DiagnosticItem(titleCore, DiagStatus.RUNNING, checking, ""),
            DiagnosticItem(titleTun, DiagStatus.RUNNING, checking, ""),
            DiagnosticItem(titleDns, DiagStatus.RUNNING, checking, ""),
            DiagnosticItem(titleExit, DiagStatus.RUNNING, checking, ""),
        )

        launch {
            val results = mutableListOf<DiagnosticItem>()
            val srvStore = ServiceStore(this@NetworkDiagnosticsActivity)

            // 1. Core & Profile Check
            val activeProfile = runCatching { withProfile { queryActive() } }.getOrNull()
            val mode = runCatching { withClash { queryTunnelState().mode } }.getOrNull()
            val coreItem = when {
                activeProfile == null -> DiagnosticItem(
                    title = titleCore,
                    status = DiagStatus.FAIL,
                    summary = getString(DesignR.string.opt_diag_no_profile_sum),
                    detail = getString(DesignR.string.opt_diag_no_profile_detail),
                    suggestion = getString(DesignR.string.opt_diag_no_profile_fix),
                    actionLabel = getString(DesignR.string.opt_diag_btn_profiles),
                    onAction = { startActivity(ProfilesActivity::class.intent) }
                )
                !clashRunning -> DiagnosticItem(
                    title = titleCore,
                    status = DiagStatus.WARN,
                    summary = getString(DesignR.string.opt_diag_stopped_sum, activeProfile.name),
                    detail = getString(DesignR.string.opt_diag_stopped_detail),
                    suggestion = getString(DesignR.string.opt_diag_stopped_fix),
                    actionLabel = getString(DesignR.string.opt_diag_btn_dashboard),
                    onAction = { finish() }
                )
                else -> DiagnosticItem(
                    title = titleCore,
                    status = DiagStatus.PASS,
                    summary = getString(DesignR.string.opt_diag_running_sum, localizedModeName(mode), activeProfile.name),
                    detail = getString(
                        DesignR.string.opt_diag_running_detail,
                        localizedBool(uiStore.enableVpn),
                        srvStore.tunStackMode,
                        localizedBool(srvStore.tvLowMemoryMode)
                    )
                )
            }
            results.add(coreItem)
            items = results + items.drop(results.size)

            // 2. TUN Interface & Routes Check
            val tunItem = withContext(Dispatchers.IO) {
                val cm = getSystemService<ConnectivityManager>()
                val activeNet = cm?.activeNetwork
                val lp = activeNet?.let { cm.getLinkProperties(it) }
                val hasVpn = cm?.allNetworks?.any {
                    cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
                } == true
                val dnsServers = lp?.dnsServers?.joinToString(", ") { it.hostAddress ?: "" }.orEmpty()
                val ipv6Display = if (srvStore.allowIpv6) srvStore.tunIpv6Cidr else getString(DesignR.string.opt_disabled)

                when {
                    clashRunning && uiStore.enableVpn && !hasVpn -> DiagnosticItem(
                        title = titleTun,
                        status = DiagStatus.FAIL,
                        summary = getString(DesignR.string.opt_diag_vpn_missing_sum),
                        detail = getString(DesignR.string.opt_diag_vpn_missing_detail),
                        suggestion = getString(DesignR.string.opt_diag_vpn_missing_fix),
                        actionLabel = getString(DesignR.string.opt_diag_btn_network),
                        onAction = { startActivity(NetworkSettingsActivity::class.intent) }
                    )
                    !srvStore.dnsHijacking && uiStore.enableVpn -> DiagnosticItem(
                        title = titleTun,
                        status = DiagStatus.WARN,
                        summary = getString(DesignR.string.opt_diag_dns_hijack_off_sum),
                        detail = getString(
                            DesignR.string.opt_diag_dns_hijack_off_detail,
                            srvStore.tunIpv4Cidr,
                            srvStore.tunMtu,
                            ipv6Display,
                            dnsServers.ifBlank { getString(DesignR.string.opt_auto) }
                        ),
                        suggestion = getString(DesignR.string.opt_diag_dns_hijack_off_fix),
                        actionLabel = getString(DesignR.string.opt_diag_btn_network),
                        onAction = { startActivity(NetworkSettingsActivity::class.intent) }
                    )
                    else -> DiagnosticItem(
                        title = titleTun,
                        status = DiagStatus.PASS,
                        summary = if (hasVpn) {
                            getString(DesignR.string.opt_diag_tun_ok_sum, srvStore.tunMtu)
                        } else {
                            getString(DesignR.string.opt_diag_tun_direct_sum)
                        },
                        detail = getString(
                            DesignR.string.opt_diag_tun_detail,
                            srvStore.tunIpv4Cidr,
                            ipv6Display,
                            localizedBool(srvStore.dnsHijacking),
                            dnsServers.ifBlank { getString(DesignR.string.opt_auto) }
                        )
                    )
                }
            }
            results.add(tunItem)
            items = results + items.drop(results.size)

            // 3. DNS Resolution & Hijack Check
            val dnsItem = withContext(Dispatchers.IO) {
                val startMs = System.currentTimeMillis()
                val testDomains = listOf("www.gstatic.com", "github.com", "dns.alidns.com")
                val resolvedLines = mutableListOf<String>()
                var bogusCount = 0
                var fakeIpCount = 0
                val failedTag = getString(DesignR.string.opt_diag_dns_failed_tag)

                for (domain in testDomains) {
                    val addrs = runCatching { InetAddress.getAllByName(domain).mapNotNull { it.hostAddress } }
                        .getOrNull()
                    if (addrs.isNullOrEmpty()) {
                        bogusCount++
                        resolvedLines.add("$domain → $failedTag")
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
                        title = titleDns,
                        status = DiagStatus.FAIL,
                        summary = getString(DesignR.string.opt_diag_dns_fail_sum, bogusCount, elapsed),
                        detail = resolvedLines.joinToString("\n"),
                        suggestion = getString(DesignR.string.opt_diag_dns_fail_fix),
                        actionLabel = getString(DesignR.string.opt_diag_btn_override),
                        onAction = { startActivity(ExtendedOverrideActivity::class.intent) }
                    )
                    else -> DiagnosticItem(
                        title = titleDns,
                        status = DiagStatus.PASS,
                        summary = if (fakeIpCount > 0) {
                            getString(DesignR.string.opt_diag_dns_fakeip_sum, elapsed)
                        } else {
                            getString(DesignR.string.opt_diag_dns_ok_sum, elapsed)
                        },
                        detail = resolvedLines.joinToString("\n")
                    )
                }
            }
            results.add(dnsItem)
            items = results + items.drop(results.size)

            // 4. Connectivity & Exit IP / Geo Lookup
            val exitItem = withContext(Dispatchers.IO) {
                val testUrl = ServiceStore(this@NetworkDiagnosticsActivity).delayTestUrl
                    .trim()
                    .takeIf { it.startsWith("http://") || it.startsWith("https://") }
                    ?: ServiceStore.DEFAULT_DELAY_TEST_URL
                val t0 = System.currentTimeMillis()
                val http204 = runCatching {
                    val conn = URL(testUrl).openConnection() as HttpURLConnection
                    conn.connectTimeout = 5000
                    conn.readTimeout = 5000
                    conn.instanceFollowRedirects = false
                    conn.responseCode.also { conn.disconnect() }
                }.getOrElse { -1 }
                val latency = System.currentTimeMillis() - t0

                val ipInfo = fetchExitIpInfo()

                when {
                    http204 !in 200..299 && ipInfo == null -> DiagnosticItem(
                        title = titleExit,
                        status = DiagStatus.FAIL,
                        summary = getString(DesignR.string.opt_diag_exit_fail_sum, http204),
                        detail = getString(DesignR.string.opt_diag_exit_fail_detail),
                        suggestion = getString(DesignR.string.opt_diag_exit_fail_fix),
                        actionLabel = getString(DesignR.string.opt_diag_btn_proxies),
                        onAction = { startActivity(ProxyActivity::class.intent) }
                    )
                    http204 !in 200..299 -> DiagnosticItem(
                        title = titleExit,
                        status = DiagStatus.WARN,
                        summary = getString(DesignR.string.opt_diag_exit_warn_sum, http204),
                        detail = ipInfo ?: "",
                        suggestion = getString(DesignR.string.opt_diag_exit_warn_fix),
                        actionLabel = getString(DesignR.string.opt_diag_btn_connections),
                        onAction = { startActivity(ConnectionsActivity::class.intent) }
                    )
                    else -> DiagnosticItem(
                        title = titleExit,
                        status = DiagStatus.PASS,
                        summary = getString(DesignR.string.opt_diag_exit_ok_sum, latency),
                        detail = ipInfo ?: getString(DesignR.string.opt_diag_exit_ok_fallback)
                    )
                }
            }
            results.add(exitItem)
            items = results.toList()
            runningDiag = false
        }
    }

    private fun fetchExitIpInfo(): String? {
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
                        val region = buildString {
                            append(country)
                            if (city.isNotBlank()) append(" ($city)")
                        }
                        return getString(DesignR.string.opt_diag_exit_ip_fmt, ip, region, org.ifBlank { "—" })
                    }
                }
            }
        }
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
            getString(DesignR.string.opt_diag_exit_cf_fmt, ip, loc, colo)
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
    onOpenAiDiag: () -> Unit,
) {
    val extColors = LocalCmfaColors.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val firstItemFocus = remember { FocusRequester() }

    HudBackground(active = true) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    modifier = Modifier.tvTopBarDownTarget(
                        target = firstItemFocus,
                        onMoveDown = {
                            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
                                scope.launch {
                                    listState.scrollToItem(0)
                                    delay(32)
                                    runCatching { firstItemFocus.requestFocus() }
                                }
                                true
                            } else {
                                runCatching { firstItemFocus.requestFocus(); true }.getOrDefault(false)
                            }
                        }
                    ),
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
                            text = stringResource(DesignR.string.opt_diagnostics),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    actions = {
                        IconButton(
                            onClick = onOpenAiDiag,
                            modifier = Modifier.tvFocusHighlight(24)
                        ) {
                            Icon(
                                Icons.Rounded.AutoAwesome,
                                contentDescription = stringResource(DesignR.string.opt_ai_diag_title),
                                tint = extColors.accentCyan
                            )
                        }
                        IconButton(
                            onClick = onRunAgain,
                            enabled = !running,
                            modifier = Modifier.tvFocusHighlight(24)
                        ) {
                            if (running) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = extColors.accentCyan
                                )
                            } else {
                                Icon(
                                    Icons.Rounded.Refresh,
                                    contentDescription = stringResource(DesignR.string.opt_diag_rerun),
                                    tint = extColors.accentCyan
                                )
                            }
                        }
                    }
                )
            }
        ) { padding ->
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 8.dp,
                    bottom = 24.dp
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                itemsIndexed(items, key = { _, item -> item.title }) { index, item ->
                    val (icon, tint, badgeText) = when (item.status) {
                        DiagStatus.PASS -> Triple(
                            Icons.Rounded.CheckCircle,
                            extColors.success,
                            stringResource(DesignR.string.opt_diag_pass)
                        )
                        DiagStatus.WARN -> Triple(
                            Icons.Rounded.Warning,
                            extColors.warning,
                            stringResource(DesignR.string.opt_diag_warn)
                        )
                        DiagStatus.FAIL -> Triple(
                            Icons.Rounded.Error,
                            extColors.danger,
                            stringResource(DesignR.string.opt_diag_fail)
                        )
                        DiagStatus.RUNNING -> Triple(
                            Icons.Rounded.HourglassTop,
                            extColors.accentCyan,
                            stringResource(DesignR.string.opt_diag_checking)
                        )
                    }

                    HudGlassSurface(
                        cornerRadius = 14.dp,
                        highlighted = item.status == DiagStatus.PASS,
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
                            .then(if (index == 0) Modifier.focusRequester(firstItemFocus) else Modifier)
                            .tvFocusHighlight(14)
                            .focusable()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (item.status == DiagStatus.RUNNING) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.dp,
                                        color = extColors.accentCyan
                                    )
                                } else {
                                    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                                }
                                Text(
                                    text = item.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                HudTechBadge(text = badgeText, accent = tint)
                            }

                            Text(
                                text = item.summary,
                                style = HudMonoTextStyle.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
                                color = tint
                            )

                            if (item.detail.isNotBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = extColors.recessedSurface,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = item.detail,
                                        style = HudMonoTextStyle.copy(fontSize = 11.5.sp, lineHeight = 17.sp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(10.dp)
                                    )
                                }
                            }

                            if (!item.suggestion.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = extColors.accentViolet.copy(alpha = if (extColors.isDark) 0.14f else 0.08f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = stringResource(DesignR.string.opt_diag_suggestion, item.suggestion),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        if (item.actionLabel != null && item.onAction != null) {
                                            val actInt = remember { MutableInteractionSource() }
                                            FilledTonalButton(
                                                onClick = item.onAction,
                                                interactionSource = actInt,
                                                shape = RoundedCornerShape(10.dp),
                                                modifier = Modifier.pressScale(actInt, 0.94f)
                                            ) {
                                                Text(item.actionLabel, maxLines = 1, softWrap = false)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "ai_diag_banner") {
                    HudGlassSurface(
                        cornerRadius = 14.dp,
                        highlighted = true,
                        elevated = true,
                        showReticles = true,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        HudPreferenceRow(
                            icon = Icons.Rounded.AutoAwesome,
                            title = stringResource(DesignR.string.opt_ai_diag_entry_banner_title),
                            subtitle = stringResource(DesignR.string.opt_ai_diag_entry_banner_sub),
                            showDivider = false,
                            onClick = onOpenAiDiag,
                            trailing = {
                                HudTechBadge(
                                    text = stringResource(DesignR.string.opt_ai_diag_short),
                                    accent = extColors.accentCyan
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}
