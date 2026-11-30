package com.github.kr328.clash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.getSystemService
import com.github.kr328.clash.ai.AiLogContextHolder
import com.github.kr328.clash.common.compat.startForegroundServiceCompat
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.common.util.fileName
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.model.LogMessage
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.design.model.LogFile
import com.github.kr328.clash.log.LogcatFilter
import com.github.kr328.clash.log.LogcatReader
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.logsDir
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.*
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

class LogcatActivity : BaseComposeActivity() {
    private var conn: ServiceConnection? = null
    private var messages by mutableStateOf<List<LogMessage>>(emptyList())
    private var streaming by mutableStateOf(false)
    private var currentFile: LogFile? = null
    private var searchQuery by mutableStateOf("")
    private var selectedLevel by mutableStateOf<LogMessage.Level?>(null)
    private var autoScroll by mutableStateOf(true)
    private var quickRuleLogTarget by mutableStateOf<Pair<QuickRuleSeed, LogMessage>?>(null)

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        val file = currentFile ?: return@registerForActivityResult
        if (uri != null) {
            launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        LogcatFilter(OutputStreamWriter(contentResolver.openOutputStream(uri)), this@LogcatActivity).use { filter ->
                            filter.writeHeader(file.date)
                            messages.forEach { filter.writeMessage(it) }
                        }
                    }
                    Toast.makeText(this@LogcatActivity, DesignR.string.file_exported, Toast.LENGTH_LONG).show()
                }.onFailure {
                    Toast.makeText(
                        this@LogcatActivity,
                        getString(DesignR.string.opt_log_export_failed, it.message ?: ""),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val fileName = intent?.fileName
        if (fileName != null) {
            val file = LogFile.parseFromFileName(fileName)
            if (file == null) {
                Toast.makeText(this, DesignR.string.invalid_log_file, Toast.LENGTH_LONG).show()
                finish()
                return
            }
            currentFile = file
            streaming = false
        } else {
            streaming = true
        }

        setContent {
            CmfaTheme {
                LogcatScreen(
                    messages = messages,
                    streaming = streaming,
                    searchQuery = searchQuery,
                    selectedLevel = selectedLevel,
                    autoScroll = autoScroll,
                    onBack = { finish() },
                    onSearchChange = { searchQuery = it },
                    onSelectLevel = { selectedLevel = it },
                    onToggleAutoScroll = { autoScroll = !autoScroll },
                    onCopyMessage = { msg ->
                        val data = ClipData.newPlainText("log_message", msg.message)
                        getSystemService<ClipboardManager>()?.setPrimaryClip(data)
                        Toast.makeText(this, DesignR.string.copied, Toast.LENGTH_SHORT).show()
                    },
                    onAddRuleFromLog = { msg, seed ->
                        quickRuleLogTarget = seed to msg
                    },
                    onOpenHistoryLogs = {
                        startActivity(LogsActivity::class.intent)
                    },
                    onAiDiagnose = { targetLogs ->
                        val src = if (streaming) "live_logcat" else "archive:${currentFile?.fileName ?: "file"}"
                        AiLogContextHolder.putLogs(targetLogs.ifEmpty { messages }, src)
                        startActivity(
                            AiDiagnosticsActivity::class.intent
                                .putExtra(AiLogContextHolder.EXTRA_FROM_LOGCAT, true)
                        )
                    },
                    onStopStreaming = {
                        stopService(LogcatService::class.intent)
                        startActivity(LogsActivity::class.intent)
                        finish()
                    },
                    onExport = {
                        currentFile?.let { exportLauncher.launch(it.fileName) }
                    },
                    onDelete = {
                        currentFile?.let { f ->
                            launch {
                                withContext(Dispatchers.IO) {
                                    logsDir.resolve(f.fileName).delete()
                                }
                                finish()
                            }
                        }
                    }
                )

                quickRuleLogTarget?.let { (seed, rawMsg) ->
                    QuickRuleAddDialog(
                        seed = seed,
                        showJumpToRules = true,
                        onCopyRawLog = {
                            val data = ClipData.newPlainText("log_message", rawMsg.message)
                            getSystemService<ClipboardManager>()?.setPrimaryClip(data)
                            Toast.makeText(this@LogcatActivity, DesignR.string.copied, Toast.LENGTH_SHORT).show()
                        },
                        onDismiss = { quickRuleLogTarget = null }
                    )
                }
            }
        }

        if (streaming) {
            startStreaming()
        } else {
            loadLocalFile()
        }
    }

    private fun loadLocalFile() {
        val file = currentFile ?: return
        launch {
            try {
                messages = withContext(Dispatchers.IO) {
                    LogcatReader(this@LogcatActivity, file).use { it.readAll() }
                }
            } catch (e: Exception) {
                Log.e("Fail to read log file ${file.fileName}: ${e.message}")
                Toast.makeText(this@LogcatActivity, DesignR.string.invalid_log_file, Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    private fun startStreaming() {
        launch {
            startForegroundServiceCompat(LogcatService::class.intent)
            val logcat = bindLogcatService()
            var initial = true
            while (isActive) {
                if (isActivityStarted) {
                    val snapshot = logcat.snapshot(initial)
                    if (snapshot != null) {
                        messages = snapshot.messages
                        initial = false
                    }
                }
                delay(500)
            }
        }
    }

    override fun onDestroy() {
        conn?.let { runCatching { unbindService(it) } }
        super.onDestroy()
    }

    private suspend fun bindLogcatService(): LogcatService {
        return suspendCoroutine { ctx ->
            bindService(LogcatService::class.intent, object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    val srv = service!!.queryLocalInterface("") as LogcatService
                    conn = this
                    ctx.resume(srv)
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    conn = null
                }
            }, Context.BIND_AUTO_CREATE)
        }
    }
}

// Terminal syntax highlighting regexes
private val REGEX_PROTO_TAG = Regex("\\[(TCP|UDP|DNS|APP|TUN|ICMP|DOH|DOT)\\]", RegexOption.IGNORE_CASE)
private val REGEX_TARGET_ADDR = Regex("-->\\s*([^\\s]+)")
private val REGEX_PROCESS = Regex("\\(([a-zA-Z0-9_.-]+\\.[a-zA-Z0-9_.-]+)\\)")
private val REGEX_MATCH_RULE = Regex("match\\s+([A-Za-z0-9_-]+(?:\\([^)]*\\))?)")
private val REGEX_USING_CHAIN = Regex("using\\s+(.+)$")

private class CachedRuleSeed(val seed: QuickRuleSeed?)

private val logSyntaxHighlightCache = LruCache<String, AnnotatedString>(512)
private val logRuleSeedCache = LruCache<String, CachedRuleSeed>(512)

private fun getCachedLogSyntax(raw: String): AnnotatedString {
    logSyntaxHighlightCache.get(raw)?.let { return it }
    return highlightLogSyntax(raw).also { logSyntaxHighlightCache.put(raw, it) }
}

private fun getCachedLogRuleSeed(raw: String): QuickRuleSeed? {
    logRuleSeedCache.get(raw)?.let { return it.seed }
    val seed = extractQuickRuleSeedFromLog(raw)
    logRuleSeedCache.put(raw, CachedRuleSeed(seed))
    return seed
}

private fun highlightLogSyntax(raw: String): AnnotatedString = buildAnnotatedString {
    append(raw)
    // Protocol tag: [TCP], [UDP], [DNS], [APP] -> Cyber Cyan
    REGEX_PROTO_TAG.findAll(raw).forEach { m ->
        addStyle(
            SpanStyle(
                color = Color(0xFF00E5FF),
                background = Color(0xFF00E5FF).copy(alpha = 0.14f),
                fontWeight = FontWeight.Bold
            ),
            m.range.first,
            m.range.last + 1
        )
    }
    // App package in parentheses -> Ice Blue
    REGEX_PROCESS.findAll(raw).forEach { m ->
        val g = m.groups[1] ?: return@forEach
        addStyle(
            SpanStyle(color = Color(0xFF7DD3FC)),
            g.range.first,
            g.range.last + 1
        )
    }
    // Target host:port after --> -> Pure luminous white
    REGEX_TARGET_ADDR.find(raw)?.groups?.get(1)?.let { g ->
        addStyle(
            SpanStyle(color = Color(0xFFFFFFFF), fontWeight = FontWeight.SemiBold),
            g.range.first,
            g.range.last + 1
        )
    }
    // Matched rule: RuleSet(...), GeoSite(...), ProcessName(...), MATCH -> Electric Violet
    REGEX_MATCH_RULE.find(raw)?.groups?.get(1)?.let { g ->
        addStyle(
            SpanStyle(color = Color(0xFFA78BFA), fontWeight = FontWeight.SemiBold),
            g.range.first,
            g.range.last + 1
        )
    }
    // Outbound node chain: using Proxy[...] / DIRECT / REJECT -> Fluorescent Emerald (or Crimson for REJECT)
    REGEX_USING_CHAIN.find(raw)?.groups?.get(1)?.let { g ->
        val outboundColor = when {
            g.value.contains("REJECT", ignoreCase = true) -> Color(0xFFFB7185)
            g.value.equals("DIRECT", ignoreCase = true) -> Color(0xFF38BDF8)
            else -> Color(0xFF34D399)
        }
        addStyle(
            SpanStyle(color = outboundColor, fontWeight = FontWeight.Bold),
            g.range.first,
            g.range.last + 1
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LogcatScreen(
    messages: List<LogMessage>,
    streaming: Boolean,
    searchQuery: String,
    selectedLevel: LogMessage.Level?,
    autoScroll: Boolean,
    onBack: () -> Unit,
    onSearchChange: (String) -> Unit,
    onSelectLevel: (LogMessage.Level?) -> Unit,
    onToggleAutoScroll: () -> Unit,
    onCopyMessage: (LogMessage) -> Unit,
    onAddRuleFromLog: (LogMessage, QuickRuleSeed) -> Unit,
    onOpenHistoryLogs: () -> Unit,
    onAiDiagnose: (List<LogMessage>) -> Unit,
    onStopStreaming: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val filtered = remember(messages, searchQuery, selectedLevel) {
        val q = searchQuery.trim()
        messages.filter { msg ->
            val levelOk = selectedLevel == null || msg.level == selectedLevel
            val queryOk = q.isEmpty() || msg.message.contains(q, ignoreCase = true)
            levelOk && queryOk
        }.let { if (streaming) it.asReversed() else it }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(filtered.size, autoScroll, streaming) {
        if (streaming && autoScroll && filtered.isNotEmpty()) {
            listState.scrollToItem(0)
        }
    }

    val firstContentFocus = remember { FocusRequester() }

    HudBackground(active = streaming) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    modifier = Modifier.tvTopBarDownTarget(target = firstContentFocus),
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
                        Column {
                            Text(
                                text = stringResource(if (streaming) DesignR.string.opt_log_live else DesignR.string.opt_log_viewer),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (streaming) {
                                    LivePulseDot(color = ext.success, dotSize = 5.dp)
                                }
                                Text(
                                    text = stringResource(DesignR.string.opt_log_entries, filtered.size, messages.size),
                                    style = HudMonoTextStyle.copy(fontSize = 11.sp),
                                    color = if (streaming) ext.accentCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    actions = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .padding(end = 4.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(ext.accentCyan.copy(alpha = if (ext.isDark) 0.14f else 0.10f))
                                .border(0.8.dp, ext.accentCyan.copy(alpha = 0.42f), RoundedCornerShape(10.dp))
                                .tvFocusHighlight(10)
                                .bouncyClickable(
                                    pressedScale = 0.94f,
                                    onClick = {
                                        val ordered = if (streaming) filtered.asReversed() else filtered
                                        onAiDiagnose(ordered.ifEmpty { messages })
                                    }
                                )
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = ext.accentCyan,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = stringResource(DesignR.string.opt_ai_diag_short),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (ext.isDark) ext.accentCyan else MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        if (streaming) {
                            IconButton(onClick = onOpenHistoryLogs, modifier = Modifier.tvFocusHighlight(24)) {
                                Icon(
                                    imageVector = Icons.Rounded.History,
                                    contentDescription = stringResource(DesignR.string.opt_logs_history_title)
                                )
                            }
                            IconButton(onClick = onToggleAutoScroll, modifier = Modifier.tvFocusHighlight(24)) {
                                Icon(
                                    imageVector = if (autoScroll) Icons.Rounded.VerticalAlignTop else Icons.Rounded.Pause,
                                    contentDescription = null
                                )
                            }
                            IconButton(onClick = onStopStreaming, modifier = Modifier.tvFocusHighlight(24)) {
                                Icon(
                                    Icons.Rounded.Stop,
                                    contentDescription = stringResource(DesignR.string.opt_btn_stop)
                                )
                            }
                        } else {
                            IconButton(onClick = onExport, modifier = Modifier.tvFocusHighlight(24)) {
                                Icon(Icons.Rounded.SaveAlt, contentDescription = null)
                            }
                            IconButton(onClick = onDelete, modifier = Modifier.tvFocusHighlight(24)) {
                                Icon(Icons.Rounded.Delete, contentDescription = null)
                            }
                        }
                    }
                )
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HudSearchBar(
                        value = searchQuery,
                        onValueChange = onSearchChange,
                        placeholder = stringResource(DesignR.string.opt_log_search_hint),
                        clearDescription = stringResource(DesignR.string.opt_clear)
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        listOf(
                            Triple(null, stringResource(DesignR.string.opt_log_level_all), ext.accentCyan),
                            Triple(LogMessage.Level.Debug, stringResource(DesignR.string.opt_log_level_debug), Color(0xFF94A3B8)),
                            Triple(LogMessage.Level.Info, stringResource(DesignR.string.opt_log_level_info), ext.accentCyan),
                            Triple(LogMessage.Level.Warning, stringResource(DesignR.string.opt_log_level_warn), ext.warning),
                            Triple(LogMessage.Level.Error, stringResource(DesignR.string.opt_log_level_error), ext.danger),
                        ).forEachIndexed { idx, (level, label, accent) ->
                            HudFilterPill(
                                label = label,
                                selected = selectedLevel == level,
                                onClick = { onSelectLevel(level) },
                                accentColor = accent,
                                modifier = if (idx == 0) Modifier.focusRequester(firstContentFocus) else Modifier
                            )
                        }
                    }
                }

                // High-density dark HUD terminal viewport with top status bar & bottom fade mask
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 10.dp, end = 10.dp, bottom = 10.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(ext.terminalBg)
                        .border(cmfaCardBorder(highlighted = streaming), RoundedCornerShape(12.dp))
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF0C1322))
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(Color(0xFFFB7185).copy(alpha = 0.75f)))
                            Box(Modifier.size(6.dp).clip(CircleShape).background(Color(0xFFFBBF24).copy(alpha = 0.75f)))
                            Box(Modifier.size(6.dp).clip(CircleShape).background(Color(0xFF34D399).copy(alpha = 0.85f)))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (streaming) "LIVE STREAM // MIHOMO" else "LOG ARCHIVE // MIHOMO",
                                style = HudMonoTextStyle.copy(
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 0.8.sp
                                ),
                                color = Color(0xFF94A3B8)
                            )
                        }
                        Text(
                            text = "UTF-8 · TNUM",
                            style = HudMonoTextStyle.copy(fontSize = 9.sp, letterSpacing = 0.5.sp),
                            color = Color(0xFF475569)
                        )
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = ext.terminalDivider)

                    val keyedFiltered = remember(filtered) {
                        val counts = HashMap<Long, Int>(filtered.size)
                        val keys = arrayOfNulls<String>(filtered.size)
                        for (i in filtered.lastIndex downTo 0) {
                            val m = filtered[i]
                            val sig = (m.time.time xor (m.level.ordinal.toLong() shl 32)) * 31L + m.message.hashCode().toLong()
                            val occ = (counts[sig] ?: 0) + 1
                            counts[sig] = occ
                            keys[i] = if (occ == 1) sig.toString() else "${sig}_$occ"
                        }
                        filtered.mapIndexed { i, m -> (keys[i] ?: i.toString()) to m }
                    }

                    Box(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(top = 4.dp, bottom = 22.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(
                                items = keyedFiltered,
                                key = { it.first }
                            ) { (_, msg) ->
                                val (levelColor, shortTag) = when (msg.level) {
                                    LogMessage.Level.Error -> Color(0xFFFB7185) to "ERR"
                                    LogMessage.Level.Warning -> Color(0xFFFBBF24) to "WRN"
                                    LogMessage.Level.Info -> Color(0xFF38BDF8) to "INF"
                                    LogMessage.Level.Debug -> Color(0xFF94A3B8) to "DBG"
                                    else -> Color(0xFF94A3B8) to "LOG"
                                }
                                val highlighted = remember(msg.message) { getCachedLogSyntax(msg.message) }
                                val logRuleSeed = remember(msg.message) { getCachedLogRuleSeed(msg.message) }

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .tvFocusHighlight(6)
                                        .bouncyClickable(pressedScale = 0.99f, haptic = false) {
                                            if (logRuleSeed != null) {
                                                onAddRuleFromLog(msg, logRuleSeed)
                                            } else {
                                                onCopyMessage(msg)
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = timeFmt.format(msg.time),
                                            style = HudMonoTextStyle.copy(fontSize = 10.sp),
                                            color = Color(0xFF64748B)
                                        )
                                        Text(
                                            text = shortTag,
                                            style = HudMonoTextStyle.copy(
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold
                                            ),
                                            color = levelColor,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(3.dp))
                                                .background(levelColor.copy(alpha = 0.14f))
                                                .padding(horizontal = 4.dp, vertical = 0.5.dp)
                                        )
                                        Spacer(Modifier.weight(1f))
                                        if (logRuleSeed != null) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(ext.accentCyan.copy(alpha = 0.14f))
                                                    .border(0.6.dp, ext.accentCyan.copy(alpha = 0.38f), RoundedCornerShape(4.dp))
                                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Add,
                                                    contentDescription = null,
                                                    tint = ext.accentCyan,
                                                    modifier = Modifier.size(10.dp)
                                                )
                                                Text(
                                                    text = stringResource(DesignR.string.opt_qr_log_badge),
                                                    style = HudMonoTextStyle.copy(
                                                        fontSize = 9.sp,
                                                        fontWeight = FontWeight.SemiBold
                                                    ),
                                                    color = ext.accentCyan,
                                                )
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        text = highlighted,
                                        style = HudMonoTextStyle.copy(
                                            fontSize = 11.5.sp,
                                            lineHeight = 16.sp
                                        ),
                                        color = Color(0xFFCBD5E1)
                                    )
                                }
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = ext.terminalDivider
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(20.dp)
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(Color.Transparent, ext.terminalBg)
                                    )
                                )
                        )
                    }
                }
            }
        }
    }
}
