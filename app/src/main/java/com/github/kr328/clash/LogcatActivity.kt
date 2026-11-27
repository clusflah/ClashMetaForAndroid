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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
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
                    Toast.makeText(this@LogcatActivity, it.message ?: "Export failed", Toast.LENGTH_LONG).show()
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

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text(if (streaming) "Live Logs / 实时日志" else "Log Viewer / 日志查看", fontWeight = FontWeight.Bold)
                        Text(
                            text = "${filtered.size} / ${messages.size} entries",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    if (streaming) {
                        IconButton(onClick = onToggleAutoScroll) {
                            Icon(
                                imageVector = if (autoScroll) Icons.Rounded.VerticalAlignTop else Icons.Rounded.Pause,
                                contentDescription = "Toggle auto scroll"
                            )
                        }
                        IconButton(onClick = onStopStreaming) {
                            Icon(Icons.Rounded.Stop, contentDescription = "Stop")
                        }
                    } else {
                        IconButton(onClick = onExport) {
                            Icon(Icons.Rounded.SaveAlt, contentDescription = "Export")
                        }
                        IconButton(onClick = onDelete) {
                            Icon(Icons.Rounded.Delete, contentDescription = "Delete")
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
                    placeholder = { Text("Filter by domain, package name, IP, or keyword...") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { onSearchChange("") }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        null to "All",
                        LogMessage.Level.Debug to "Debug",
                        LogMessage.Level.Info to "Info",
                        LogMessage.Level.Warning to "Warn",
                        LogMessage.Level.Error to "Error",
                    ).forEach { (level, label) ->
                        FilterChip(
                            selected = selectedLevel == level,
                            onClick = { onSelectLevel(level) },
                            label = { Text(label) }
                        )
                    }
                }
            }

            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(filtered) { msg ->
                    val levelColor = when (msg.level) {
                        LogMessage.Level.Error -> MaterialTheme.colorScheme.error
                        LogMessage.Level.Warning -> Color(0xFFEF6C00)
                        LogMessage.Level.Info -> MaterialTheme.colorScheme.primary
                        LogMessage.Level.Debug -> MaterialTheme.colorScheme.secondary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onCopyMessage(msg) }
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = msg.level.name.uppercase(Locale.US),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = levelColor
                                )
                                Text(
                                    text = timeFmt.format(msg.time),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.height(2.dp))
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
