package com.github.kr328.clash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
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
import com.github.kr328.clash.ui.theme.CmfaTheme
import com.github.kr328.clash.ui.theme.LocalCmfaColors
import com.github.kr328.clash.ui.theme.bouncyClickable
import com.github.kr328.clash.ui.theme.cmfaCardBorder
import com.github.kr328.clash.ui.theme.pressScale
import com.github.kr328.clash.ui.theme.tvDpadEscapeField
import com.github.kr328.clash.ui.theme.tvFocusHighlight
import com.github.kr328.clash.ui.theme.tvTopBarDownTarget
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
                    LogcatReader(this@LogcatActivity, file).readAll()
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
                val snapshot = logcat.snapshot(initial)
                if (snapshot != null) {
                    messages = snapshot.messages
                    initial = false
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
    onStopStreaming: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val extColors = LocalCmfaColors.current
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

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                modifier = Modifier.tvTopBarDownTarget(target = firstContentFocus),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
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
                        Text(
                            text = stringResource(DesignR.string.opt_log_entries, filtered.size, messages.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    if (streaming) {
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
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    placeholder = {
                        Text(
                            text = stringResource(DesignR.string.opt_log_search_hint),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { onSearchChange("") }) {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = stringResource(DesignR.string.opt_clear)
                                )
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvDpadEscapeField()
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                ) {
                    listOf(
                        null to stringResource(DesignR.string.opt_log_level_all),
                        LogMessage.Level.Debug to stringResource(DesignR.string.opt_log_level_debug),
                        LogMessage.Level.Info to stringResource(DesignR.string.opt_log_level_info),
                        LogMessage.Level.Warning to stringResource(DesignR.string.opt_log_level_warn),
                        LogMessage.Level.Error to stringResource(DesignR.string.opt_log_level_error),
                    ).forEachIndexed { idx, (level, label) ->
                        val chipInt = remember { MutableInteractionSource() }
                        FilterChip(
                            selected = selectedLevel == level,
                            onClick = { onSelectLevel(level) },
                            interactionSource = chipInt,
                            modifier = Modifier
                                .then(if (idx == 0) Modifier.focusRequester(firstContentFocus) else Modifier)
                                .pressScale(chipInt, 0.94f)
                                .tvFocusHighlight(10),
                            label = { Text(label, maxLines = 1, softWrap = false) }
                        )
                    }
                }
            }

            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(filtered) { msg ->
                    val (levelColor, levelLabel) = when (msg.level) {
                        LogMessage.Level.Error -> MaterialTheme.colorScheme.error to stringResource(DesignR.string.opt_log_level_error)
                        LogMessage.Level.Warning -> extColors.warning to stringResource(DesignR.string.opt_log_level_warn)
                        LogMessage.Level.Info -> MaterialTheme.colorScheme.primary to stringResource(DesignR.string.opt_log_level_info)
                        LogMessage.Level.Debug -> MaterialTheme.colorScheme.secondary to stringResource(DesignR.string.opt_log_level_debug)
                        else -> MaterialTheme.colorScheme.onSurfaceVariant to msg.level.name
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = extColors.cardSurface,
                        border = cmfaCardBorder(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .bouncyClickable(pressedScale = 0.98f) { onCopyMessage(msg) }
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = levelColor.copy(alpha = 0.14f)
                                ) {
                                    Text(
                                        text = levelLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = levelColor,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                                Text(
                                    text = timeFmt.format(msg.time),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = msg.message,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }
        }
    }
}
