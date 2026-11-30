package com.github.kr328.clash

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.common.util.setFileName
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.design.model.LogFile
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.logsDir
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*

class LogsActivity : BaseComposeActivity() {

    private var logFiles by mutableStateOf<List<LogFile>>(emptyList())
    private var showDeleteConfirm by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            CmfaTheme {
                LogsHubHudScreen(
                    files = logFiles,
                    onBack = { finish() },
                    onStartLiveStream = {
                        startActivity(LogcatActivity::class.intent)
                        finish()
                    },
                    onOpenAiDiag = {
                        startActivity(AiDiagnosticsActivity::class.intent)
                    },
                    onOpenFile = { file ->
                        startActivity(LogcatActivity::class.intent.setFileName(file.fileName))
                    },
                    onRequestDeleteAll = { showDeleteConfirm = true }
                )

                if (showDeleteConfirm) {
                    AlertDialog(
                        onDismissRequest = { showDeleteConfirm = false },
                        title = { Text(stringResource(DesignR.string.delete_all_logs)) },
                        text = { Text(stringResource(DesignR.string.delete_all_logs_warn)) },
                        confirmButton = {
                            TextButton(onClick = {
                                showDeleteConfirm = false
                                launch {
                                    withContext(Dispatchers.IO) {
                                        logsDir.deleteRecursively()
                                    }
                                    refreshFiles()
                                }
                            }) {
                                Text(stringResource(DesignR.string.ok))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showDeleteConfirm = false }) {
                                Text(stringResource(DesignR.string.cancel))
                            }
                        }
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        refreshFiles()
    }

    private fun refreshFiles() {
        launch {
            logFiles = withContext(Dispatchers.IO) {
                val list = cacheDir.resolve("logs").listFiles()?.toList() ?: emptyList()
                list.mapNotNull { LogFile.parseFromFileName(it.name) }
                    .sortedByDescending { it.date }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LogsHubHudScreen(
    files: List<LogFile>,
    onBack: () -> Unit,
    onStartLiveStream: () -> Unit,
    onOpenAiDiag: () -> Unit,
    onOpenFile: (LogFile) -> Unit,
    onRequestDeleteAll: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val firstFocus = remember { FocusRequester() }
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US) }

    HudBackground(active = false) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    modifier = Modifier.tvTopBarDownTarget(target = firstFocus),
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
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
                            text = stringResource(DesignR.string.logs),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    actions = {
                        if (files.isNotEmpty()) {
                            IconButton(
                                onClick = onRequestDeleteAll,
                                modifier = Modifier.tvFocusHighlight(24)
                            ) {
                                Icon(
                                    Icons.Rounded.DeleteSweep,
                                    contentDescription = stringResource(DesignR.string.delete_all_logs)
                                )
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
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Start Live Stream Hero Action Card
                HudGlassSurface(
                    cornerRadius = 14.dp,
                    highlighted = true,
                    elevated = true,
                    showReticles = true,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    HudPreferenceRow(
                        icon = Icons.Rounded.Terminal,
                        title = stringResource(DesignR.string.opt_logs_start_stream),
                        subtitle = stringResource(DesignR.string.opt_logs_start_stream_sub),
                        onClick = onStartLiveStream,
                        trailing = {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = ext.accentCyan
                            )
                        },
                        modifier = Modifier.focusRequester(firstFocus)
                    )
                }

                // AI Smart Diagnostics Card
                HudGlassSurface(
                    cornerRadius = 14.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    HudPreferenceRow(
                        icon = Icons.Rounded.AutoAwesome,
                        title = stringResource(DesignR.string.opt_ai_diag_title),
                        subtitle = stringResource(DesignR.string.opt_ai_diag_summary),
                        showDivider = false,
                        onClick = onOpenAiDiag,
                        trailing = {
                            HudTechBadge(text = "AI", accent = ext.accentCyan)
                        }
                    )
                }

                // Recorded History Log Files
                HudPreferenceGroup(title = stringResource(DesignR.string.opt_logs_history_title)) {
                    if (files.isEmpty()) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp)
                        ) {
                            Text(
                                text = stringResource(DesignR.string.opt_logs_history_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        files.forEachIndexed { idx, file ->
                            HudPreferenceRow(
                                icon = Icons.Rounded.Description,
                                title = file.fileName,
                                subtitle = dateFmt.format(file.date),
                                showDivider = idx < files.lastIndex,
                                onClick = { onOpenFile(file) }
                            )
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
            }
        }
    }
}
