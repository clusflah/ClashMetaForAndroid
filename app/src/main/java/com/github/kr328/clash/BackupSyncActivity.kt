package com.github.kr328.clash

import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.CmfaTheme
import com.github.kr328.clash.ui.theme.LocalCmfaColors
import com.github.kr328.clash.ui.theme.cmfaCardBorder
import com.github.kr328.clash.ui.theme.pressScale
import com.github.kr328.clash.ui.theme.tvFocusHighlight
import com.github.kr328.clash.ui.theme.tvTopBarDownTarget
import com.github.kr328.clash.util.BackupManager
import com.github.kr328.clash.util.WebDavClient
import com.github.kr328.clash.util.WebDavConfig
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.*

class BackupSyncActivity : BaseComposeActivity() {

    private var webDavUrl by mutableStateOf("")
    private var webDavUser by mutableStateOf("")
    private var webDavPass by mutableStateOf("")
    private var webDavDir by mutableStateOf("cmfa-backups")
    private var busy by mutableStateOf(false)
    private var statusMessage by mutableStateOf<String?>(null)
    private var remoteFiles by mutableStateOf<List<String>>(emptyList())

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri: Uri? ->
        if (uri != null) {
            launch {
                busy = true
                runCatching {
                    val count = contentResolver.openOutputStream(uri)?.use { out ->
                        BackupManager.exportBackup(this@BackupSyncActivity, out)
                    } ?: throw IllegalStateException("Cannot write output file")
                    statusMessage = getString(DesignR.string.opt_backup_exported, count)
                }.onFailure {
                    statusMessage = getString(DesignR.string.opt_backup_export_failed, it.message ?: "")
                }
                busy = false
            }
        }
    }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            launch {
                busy = true
                runCatching {
                    val msg = contentResolver.openInputStream(uri)?.use { input ->
                        BackupManager.restoreBackup(this@BackupSyncActivity, input)
                    } ?: throw IllegalStateException("Cannot read backup file")
                    statusMessage = msg
                }.onFailure {
                    statusMessage = getString(DesignR.string.opt_backup_restore_failed, it.message ?: "")
                }
                busy = false
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webDavUrl = uiStore.webDavUrl
        webDavUser = uiStore.webDavUsername
        webDavPass = uiStore.webDavPassword
        webDavDir = uiStore.webDavRemoteDir

        setContent {
            CmfaTheme {
                BackupSyncScreen(
                    webDavUrl = webDavUrl,
                    webDavUser = webDavUser,
                    webDavPass = webDavPass,
                    webDavDir = webDavDir,
                    busy = busy,
                    statusMessage = statusMessage,
                    remoteFiles = remoteFiles,
                    onBack = { finish() },
                    onExportLocal = {
                        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                        exportLauncher.launch("cmfa-backup-$stamp.zip")
                    },
                    onImportLocal = {
                        importLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                    },
                    onUrlChange = { webDavUrl = it },
                    onUserChange = { webDavUser = it },
                    onPassChange = { webDavPass = it },
                    onDirChange = { webDavDir = it },
                    onTestWebDav = {
                        saveWebDavPrefs()
                        launch {
                            busy = true
                            val cfg = currentConfig()
                            val res = WebDavClient.testConnection(cfg)
                            statusMessage = res.fold(
                                onSuccess = { code -> getString(DesignR.string.opt_webdav_ok, code) },
                                onFailure = { err -> getString(DesignR.string.opt_webdav_err, err.message ?: "") }
                            )
                            if (res.isSuccess) {
                                remoteFiles = WebDavClient.listZipBackups(cfg).getOrDefault(emptyList())
                            }
                            busy = false
                        }
                    },
                    onUploadWebDav = {
                        saveWebDavPrefs()
                        launch {
                            busy = true
                            val cfg = currentConfig()
                            runCatching {
                                val buf = ByteArrayOutputStream()
                                BackupManager.exportBackup(this@BackupSyncActivity, buf)
                                val bytes = buf.toByteArray()
                                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                                val name = "cmfa-backup-$stamp.zip"
                                WebDavClient.upload(cfg, name, bytes).getOrThrow()
                                statusMessage = getString(
                                    DesignR.string.opt_webdav_uploaded,
                                    name,
                                    (bytes.size / 1024).coerceAtLeast(1)
                                )
                                remoteFiles = WebDavClient.listZipBackups(cfg).getOrDefault(remoteFiles)
                            }.onFailure {
                                statusMessage = getString(DesignR.string.opt_webdav_upload_failed, it.message ?: "")
                            }
                            busy = false
                        }
                    },
                    onListWebDav = {
                        saveWebDavPrefs()
                        launch {
                            busy = true
                            val res = WebDavClient.listZipBackups(currentConfig())
                            res.onSuccess {
                                remoteFiles = it
                                statusMessage = getString(DesignR.string.opt_webdav_found, it.size)
                            }.onFailure {
                                statusMessage = getString(DesignR.string.opt_webdav_list_failed, it.message ?: "")
                            }
                            busy = false
                        }
                    },
                    onRestoreRemote = { fileName ->
                        saveWebDavPrefs()
                        launch {
                            busy = true
                            runCatching {
                                val bytes = WebDavClient.download(currentConfig(), fileName).getOrThrow()
                                val msg = BackupManager.restoreBackup(this@BackupSyncActivity, ByteArrayInputStream(bytes))
                                statusMessage = "$fileName · $msg"
                                Toast.makeText(this@BackupSyncActivity, msg, Toast.LENGTH_LONG).show()
                            }.onFailure {
                                statusMessage = getString(DesignR.string.opt_webdav_remote_restore_failed, it.message ?: "")
                            }
                            busy = false
                        }
                    }
                )
            }
        }
    }

    private fun saveWebDavPrefs() {
        uiStore.webDavUrl = webDavUrl.trim()
        uiStore.webDavUsername = webDavUser.trim()
        uiStore.webDavPassword = webDavPass
        uiStore.webDavRemoteDir = webDavDir.trim()
    }

    private fun currentConfig() = WebDavConfig(
        serverUrl = webDavUrl.trim(),
        username = webDavUser.trim(),
        password = webDavPass,
        remoteDir = webDavDir.trim(),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BackupSyncScreen(
    webDavUrl: String,
    webDavUser: String,
    webDavPass: String,
    webDavDir: String,
    busy: Boolean,
    statusMessage: String?,
    remoteFiles: List<String>,
    onBack: () -> Unit,
    onExportLocal: () -> Unit,
    onImportLocal: () -> Unit,
    onUrlChange: (String) -> Unit,
    onUserChange: (String) -> Unit,
    onPassChange: (String) -> Unit,
    onDirChange: (String) -> Unit,
    onTestWebDav: () -> Unit,
    onUploadWebDav: () -> Unit,
    onListWebDav: () -> Unit,
    onRestoreRemote: (String) -> Unit,
) {
    val extColors = LocalCmfaColors.current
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
                    Text(
                        text = stringResource(DesignR.string.opt_backup_sync),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .animateContentSize()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            statusMessage?.let { msg ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = msg,
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }

            if (busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            // Local ZIP Backup card
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = extColors.cardSurface),
                border = cmfaCardBorder(),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = stringResource(DesignR.string.opt_backup_local_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(DesignR.string.opt_backup_local_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val expInt = remember { MutableInteractionSource() }
                        Button(
                            onClick = onExportLocal,
                            enabled = !busy,
                            interactionSource = expInt,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(firstContentFocus)
                                .pressScale(expInt, 0.95f)
                                .tvFocusHighlight(12)
                        ) {
                            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(DesignR.string.opt_backup_export),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        val impInt = remember { MutableInteractionSource() }
                        FilledTonalButton(
                            onClick = onImportLocal,
                            enabled = !busy,
                            interactionSource = impInt,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .pressScale(impInt, 0.95f)
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(DesignR.string.opt_backup_restore),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }

            // WebDAV Cloud Sync card
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = extColors.cardSurface),
                border = cmfaCardBorder(),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(DesignR.string.opt_webdav_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    OutlinedTextField(
                        value = webDavUrl,
                        onValueChange = onUrlChange,
                        label = { Text(stringResource(DesignR.string.opt_webdav_url)) },
                        placeholder = { Text(stringResource(DesignR.string.opt_webdav_url_hint)) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = webDavUser,
                        onValueChange = onUserChange,
                        label = { Text(stringResource(DesignR.string.opt_webdav_user)) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = webDavPass,
                        onValueChange = onPassChange,
                        label = { Text(stringResource(DesignR.string.opt_webdav_pass)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = webDavDir,
                        onValueChange = onDirChange,
                        label = { Text(stringResource(DesignR.string.opt_webdav_dir)) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                    ) {
                        val testInt = remember { MutableInteractionSource() }
                        OutlinedButton(
                            onClick = onTestWebDav,
                            enabled = !busy && webDavUrl.isNotBlank(),
                            interactionSource = testInt,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 11.dp),
                            modifier = Modifier
                                .weight(1f)
                                .pressScale(testInt, 0.95f)
                        ) {
                            Text(
                                text = stringResource(DesignR.string.opt_webdav_test),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        val upInt = remember { MutableInteractionSource() }
                        Button(
                            onClick = onUploadWebDav,
                            enabled = !busy && webDavUrl.isNotBlank(),
                            interactionSource = upInt,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 11.dp),
                            modifier = Modifier
                                .weight(1f)
                                .pressScale(upInt, 0.95f)
                        ) {
                            Text(
                                text = stringResource(DesignR.string.opt_webdav_upload),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        val listInt = remember { MutableInteractionSource() }
                        FilledTonalButton(
                            onClick = onListWebDav,
                            enabled = !busy && webDavUrl.isNotBlank(),
                            interactionSource = listInt,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 11.dp),
                            modifier = Modifier
                                .weight(1f)
                                .pressScale(listInt, 0.95f)
                        ) {
                            Text(
                                text = stringResource(DesignR.string.opt_webdav_list),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    if (remoteFiles.isNotEmpty()) {
                        HorizontalDivider(color = extColors.cardBorder, modifier = Modifier.padding(vertical = 4.dp))
                        Text(
                            text = stringResource(DesignR.string.opt_webdav_remote_list),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium
                        )
                        remoteFiles.forEach { file ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = file,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { onRestoreRemote(file) }, enabled = !busy) {
                                    Text(
                                        text = stringResource(DesignR.string.opt_webdav_restore_btn),
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
