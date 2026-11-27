package com.github.kr328.clash

import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.CmfaTheme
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
                    statusMessage = "Exported backup with $count profile(s)!"
                }.onFailure {
                    statusMessage = "Export failed: ${it.message}"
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
                    statusMessage = "Restore failed: ${it.message}"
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
                                onSuccess = { "WebDAV OK: $it" },
                                onFailure = { "WebDAV Error: ${it.message}" }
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
                                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                                val name = "cmfa-backup-$stamp.zip"
                                val res = WebDavClient.upload(cfg, name, buf.toByteArray()).getOrThrow()
                                statusMessage = res
                                remoteFiles = WebDavClient.listZipBackups(cfg).getOrDefault(remoteFiles)
                            }.onFailure {
                                statusMessage = "Upload failed: ${it.message}"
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
                                statusMessage = "Found ${it.size} remote backup(s)"
                            }.onFailure {
                                statusMessage = "List failed: ${it.message}"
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
                                statusMessage = "$fileName: $msg"
                                Toast.makeText(this@BackupSyncActivity, msg, Toast.LENGTH_LONG).show()
                            }.onFailure {
                                statusMessage = "Remote restore failed: ${it.message}"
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
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                title = { Text("Backup & WebDAV / 备份同步", fontWeight = FontWeight.Bold) }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            statusMessage?.let { msg ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(msg, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }

            if (busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Local Bundle Backup / 本地一键打包", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = "Includes profiles, YAML configs, persistent & extended overrides, per-app proxy lists, favorites, and preferences.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = onExportLocal,
                            enabled = !busy,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.UploadFile, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Export ZIP")
                        }
                        FilledTonalButton(
                            onClick = onImportLocal,
                            enabled = !busy,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Restore ZIP")
                        }
                    }
                }
            }

            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("WebDAV Cloud Sync / WebDAV 多端同步", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(
                        value = webDavUrl,
                        onValueChange = onUrlChange,
                        label = { Text("Server URL (e.g. https://dav.jianguoyun.com/dav)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = webDavUser,
                        onValueChange = onUserChange,
                        label = { Text("Username") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = webDavPass,
                        onValueChange = onPassChange,
                        label = { Text("Password / App Token") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = webDavDir,
                        onValueChange = onDirChange,
                        label = { Text("Remote Folder") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = onTestWebDav,
                            enabled = !busy && webDavUrl.isNotBlank(),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Test")
                        }
                        Button(
                            onClick = onUploadWebDav,
                            enabled = !busy && webDavUrl.isNotBlank(),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Upload")
                        }
                        FilledTonalButton(
                            onClick = onListWebDav,
                            enabled = !busy && webDavUrl.isNotBlank(),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("List")
                        }
                    }

                    if (remoteFiles.isNotEmpty()) {
                        HorizontalDivider()
                        Text("Remote Backups / 云端备份列表", style = MaterialTheme.typography.labelLarge)
                        remoteFiles.forEach { file ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(file, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                TextButton(onClick = { onRestoreRemote(file) }, enabled = !busy) {
                                    Text("Restore")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
