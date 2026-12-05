@file:Suppress("BlockingMethodInNonBlockingContext")

package com.github.kr328.clash

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.NoteAdd
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.constants.Authorities
import com.github.kr328.clash.common.util.PatternFileName
import com.github.kr328.clash.common.util.TvDeviceInfo
import com.github.kr328.clash.common.util.grantPermissions
import com.github.kr328.clash.common.util.uuid
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.design.model.File as DocFile
import com.github.kr328.clash.design.util.elapsedIntervalString
import com.github.kr328.clash.design.util.toBytesString
import com.github.kr328.clash.remote.FilesClient
import com.github.kr328.clash.service.document.Paths
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.RemoteInputController
import com.github.kr328.clash.util.fileName
import com.github.kr328.clash.util.withProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File as IoFile
import java.util.*

class FilesActivity : BaseComposeActivity() {

    private lateinit var profileUuid: UUID
    private lateinit var filesClient: FilesClient

    private var profile by mutableStateOf<Profile?>(null)
    private val dirStack = mutableStateListOf<String>()
    private var files by mutableStateOf<List<DocFile>>(emptyList())
    private var providersCount by mutableIntStateOf(0)
    private var loading by mutableStateOf(true)
    private var committing by mutableStateOf(false)
    private var commitError by mutableStateOf<String?>(null)

    private var menuTargetFile by mutableStateOf<DocFile?>(null)
    private var renameTargetFile by mutableStateOf<DocFile?>(null)
    private var deleteTargetFile by mutableStateOf<DocFile?>(null)
    private var showNewFileDialog by mutableStateOf(false)
    private var showImportMethodDialog by mutableStateOf(false)
    private var pendingImportMethodTarget by mutableStateOf<DocFile?>(null)
    private var showLeaveConfirmDialog by mutableStateOf(false)

    // Pending launcher targets
    private var pendingImportTarget: DocFile? = null
    private var pendingImportParentDocId: String = ""
    private var pendingExportDocId: String? = null
    private var pendingExportDisplayName: String = ""
    private var pendingYamlEditedConfig: Boolean = false
    private var pendingRenameAfterImportUri: Uri? = null
    private var pendingRenameAfterImportDefaultName by mutableStateOf<String?>(null)

    private val snackbarHostState = SnackbarHostState()

    private val yamlEditorLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val editedConfig = pendingYamlEditedConfig
        pendingYamlEditedConfig = false
        launch {
            refreshAll()
            if (result.resultCode == RESULT_OK && editedConfig && profile?.type != Profile.Type.Url) {
                commitDraft(autoTriggered = true)
            }
        }
    }

    private val openExternalLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        launch { refreshAll() }
    }

    private val getContentLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val target = pendingImportTarget
        val parentDocId = pendingImportParentDocId.ifBlank { currentParentDocId() }
        if (target != null) {
            launch {
                runCatching {
                    filesClient.copyDocument(target.id, uri)
                }.onSuccess {
                    commitError = null
                    refreshAll()
                    showMessage(getString(DesignR.string.opt_files_pending_banner_title))
                }.onFailure { e ->
                    showMessage(e.message ?: e.toString())
                }
            }
        } else {
            pendingRenameAfterImportUri = uri
            pendingRenameAfterImportDefaultName = uri.fileName ?: "provider.yaml"
        }
    }

    private val createDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { targetUri ->
        val sourceDocId = pendingExportDocId ?: return@registerForActivityResult
        val displayName = pendingExportDisplayName
        pendingExportDocId = null
        if (targetUri == null) return@registerForActivityResult
        launch {
            runCatching {
                filesClient.copyDocument(targetUri, sourceDocId)
            }.onSuccess {
                showMessage(getString(DesignR.string.opt_files_exported_ok, displayName))
            }.onFailure { e ->
                showMessage(getString(DesignR.string.opt_files_export_failed, e.message ?: ""))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val uuid = intent?.uuid
        if (uuid == null) {
            finish()
            return
        }
        profileUuid = uuid
        filesClient = FilesClient(this)

        setContent {
            CmfaTheme {
                val curProfile = profile
                val inRoot = dirStack.isEmpty()
                val editable = curProfile?.type != Profile.Type.Url
                val hasPending = curProfile != null && (curProfile.pending || !curProfile.imported)

                BackHandler {
                    handleBackNavigation()
                }

                FilesHudScreen(
                    profile = curProfile,
                    inRoot = inRoot,
                    currentBreadcrumb = currentBreadcrumbLabel(),
                    currentPhysicalPath = computePhysicalPath(null),
                    configPhysicalPath = computePhysicalPath("${profileUuid}/${Paths.CONFIGURATION_ID}"),
                    files = files,
                    providersCount = providersCount,
                    loading = loading,
                    committing = committing,
                    commitError = commitError,
                    editable = editable,
                    hasPending = hasPending,
                    snackbarHostState = snackbarHostState,
                    onBack = ::handleBackNavigation,
                    onCommit = { launch { commitDraft(autoTriggered = false) } },
                    onDiscard = { launch { discardDraft() } },
                    onCopyCurrentPath = {
                        val path = if (inRoot) {
                            computePhysicalPath("${profileUuid}/${Paths.CONFIGURATION_ID}")
                        } else {
                            computePhysicalPath(null)
                        }
                        copyTextToClipboard(path)
                    },
                    onQuickSaveConfigToDownloads = {
                        val cfgDoc = files.firstOrNull { it.id.endsWith(Paths.CONFIGURATION_ID) }
                        val docId = cfgDoc?.id ?: "${profileUuid}/${Paths.CONFIGURATION_ID}"
                        val fileName = buildDownloadFileName(Paths.CONFIGURATION_ID)
                        launch { saveDocumentToDownloads(docId, fileName) }
                    },
                    onQuickShareConfig = {
                        val docId = "${profileUuid}/${Paths.CONFIGURATION_ID}"
                        val fileName = buildDownloadFileName(Paths.CONFIGURATION_ID)
                        launch { shareDocument(docId, fileName) }
                    },
                    onBrowseInSystemFiles = ::openInSystemFiles,
                    onQrUpload = {
                        val parent = if (inRoot) "${profileUuid}/${Paths.PROVIDERS_ID}" else currentParentDocId()
                        launch {
                            val uploaded = RemoteInputController.showForDocumentUpload(
                                activity = this@FilesActivity,
                                filesClient = filesClient,
                                parentDocumentId = parent,
                                targetFile = null,
                            )
                            if (uploaded) {
                                commitError = null
                                refreshAll()
                            }
                        }
                    },
                    onImportIntoCurrent = {
                        val parent = if (inRoot) "${profileUuid}/${Paths.PROVIDERS_ID}" else currentParentDocId()
                        triggerFileImport(parentDocId = parent, targetFile = null)
                    },
                    onNewFile = { showNewFileDialog = true },
                    onOpenEntry = ::openEntry,
                    onOpenEntryMenu = { menuTargetFile = it },
                )

                // File action dialog
                menuTargetFile?.let { target ->
                    val isConfig = target.id.endsWith(Paths.CONFIGURATION_ID)
                    val canEditThis = !target.isDirectory && (!isConfig || editable)
                    val canRenameDelete = !inRoot && !target.isDirectory
                    FileActionHudDialog(
                        file = target,
                        displayPath = computePhysicalPath(target.id),
                        isConfig = isConfig,
                        canReplace = canEditThis,
                        canRenameDelete = canRenameDelete,
                        editable = editable,
                        onDismiss = { menuTargetFile = null },
                        onOpen = {
                            menuTargetFile = null
                            openEntry(target)
                        },
                        onSaveToDownloads = {
                            menuTargetFile = null
                            val exportName = if (isConfig) {
                                buildDownloadFileName(Paths.CONFIGURATION_ID)
                            } else {
                                target.name
                            }
                            launch { saveDocumentToDownloads(target.id, exportName) }
                        },
                        onSaveAs = {
                            menuTargetFile = null
                            val exportName = if (isConfig) {
                                buildDownloadFileName(Paths.CONFIGURATION_ID)
                            } else {
                                target.name
                            }
                            launchSaveAs(target.id, exportName)
                        },
                        onShare = {
                            menuTargetFile = null
                            val shareName = if (isConfig) {
                                buildDownloadFileName(Paths.CONFIGURATION_ID)
                            } else {
                                target.name
                            }
                            launch { shareDocument(target.id, shareName) }
                        },
                        onCopyPath = {
                            menuTargetFile = null
                            copyTextToClipboard(computePhysicalPath(target.id))
                        },
                        onReplace = {
                            menuTargetFile = null
                            triggerFileImport(parentDocId = currentParentDocId(), targetFile = target)
                        },
                        onRename = {
                            menuTargetFile = null
                            renameTargetFile = target
                        },
                        onDelete = {
                            menuTargetFile = null
                            deleteTargetFile = target
                        },
                    )
                }

                // New file dialog (inside providers/ or redirects to providers/)
                if (showNewFileDialog) {
                    FileNameInputHudDialog(
                        title = stringResource(DesignR.string.opt_files_new_file_title),
                        initialName = "custom-rules.yaml",
                        hint = stringResource(DesignR.string.opt_files_new_file_hint),
                        confirmLabel = stringResource(DesignR.string.ok),
                        onDismiss = { showNewFileDialog = false },
                        onConfirm = { newName ->
                            showNewFileDialog = false
                            val parent = if (inRoot) "${profileUuid}/${Paths.PROVIDERS_ID}" else currentParentDocId()
                            launch { createAndEditNewFile(parent, newName) }
                        }
                    )
                }

                // Rename dialog
                renameTargetFile?.let { target ->
                    FileNameInputHudDialog(
                        title = stringResource(DesignR.string.opt_files_rename_title),
                        initialName = target.name,
                        hint = stringResource(DesignR.string.file_name),
                        confirmLabel = stringResource(DesignR.string.ok),
                        onDismiss = { renameTargetFile = null },
                        onConfirm = { newName ->
                            renameTargetFile = null
                            launch {
                                runCatching {
                                    filesClient.renameDocument(target.id, newName)
                                }.onSuccess {
                                    commitError = null
                                    refreshAll()
                                }.onFailure { e ->
                                    showMessage(e.message ?: e.toString())
                                }
                            }
                        }
                    )
                }

                // Name after local import
                pendingRenameAfterImportDefaultName?.let { defaultName ->
                    FileNameInputHudDialog(
                        title = stringResource(DesignR.string.file_name),
                        initialName = defaultName,
                        hint = stringResource(DesignR.string.file_name),
                        confirmLabel = stringResource(DesignR.string.import_),
                        onDismiss = {
                            pendingRenameAfterImportUri = null
                            pendingRenameAfterImportDefaultName = null
                        },
                        onConfirm = { chosenName ->
                            val uri = pendingRenameAfterImportUri
                            val parent = pendingImportParentDocId.ifBlank { currentParentDocId() }
                            pendingRenameAfterImportUri = null
                            pendingRenameAfterImportDefaultName = null
                            if (uri != null) {
                                launch {
                                    runCatching {
                                        filesClient.importDocument(parent, uri, chosenName)
                                    }.onSuccess {
                                        commitError = null
                                        refreshAll()
                                    }.onFailure { e ->
                                        showMessage(e.message ?: e.toString())
                                    }
                                }
                            }
                        }
                    )
                }

                // Delete confirmation
                deleteTargetFile?.let { target ->
                    AlertDialog(
                        onDismissRequest = { deleteTargetFile = null },
                        title = { Text(stringResource(DesignR.string.opt_files_delete_title), fontWeight = FontWeight.Bold) },
                        text = { Text(stringResource(DesignR.string.opt_files_delete_desc, target.name)) },
                        confirmButton = {
                            Button(
                                onClick = {
                                    deleteTargetFile = null
                                    launch {
                                        runCatching {
                                            filesClient.deleteDocument(target.id)
                                        }.onSuccess {
                                            commitError = null
                                            refreshAll()
                                        }.onFailure { e ->
                                            showMessage(e.message ?: e.toString())
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                            ) {
                                Text(stringResource(DesignR.string.delete))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { deleteTargetFile = null }) {
                                Text(stringResource(DesignR.string.cancel))
                            }
                        }
                    )
                }

                // TV import method chooser
                if (showImportMethodDialog) {
                    val target = pendingImportMethodTarget
                    val parent = pendingImportParentDocId.ifBlank { currentParentDocId() }
                    AlertDialog(
                        onDismissRequest = { showImportMethodDialog = false },
                        title = { Text(stringResource(DesignR.string.tv_choose_import_method), fontWeight = FontWeight.Bold) },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        showImportMethodDialog = false
                                        launch {
                                            val uploaded = RemoteInputController.showForDocumentUpload(
                                                activity = this@FilesActivity,
                                                filesClient = filesClient,
                                                parentDocumentId = parent,
                                                targetFile = target,
                                            )
                                            if (uploaded) {
                                                commitError = null
                                                refreshAll()
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(stringResource(DesignR.string.tv_import_via_phone))
                                }
                                OutlinedButton(
                                    onClick = {
                                        showImportMethodDialog = false
                                        launchLocalPicker(parent, target)
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(stringResource(DesignR.string.tv_import_via_local_picker))
                                }
                            }
                        },
                        confirmButton = {},
                        dismissButton = {
                            TextButton(onClick = { showImportMethodDialog = false }) {
                                Text(stringResource(DesignR.string.cancel))
                            }
                        }
                    )
                }

                // Unsaved changes leave confirmation
                if (showLeaveConfirmDialog) {
                    AlertDialog(
                        onDismissRequest = { showLeaveConfirmDialog = false },
                        title = { Text(stringResource(DesignR.string.opt_files_leave_title), fontWeight = FontWeight.Bold) },
                        text = { Text(stringResource(DesignR.string.opt_files_leave_desc)) },
                        confirmButton = {
                            Button(
                                onClick = {
                                    showLeaveConfirmDialog = false
                                    launch {
                                        val ok = commitDraft(autoTriggered = false)
                                        if (ok) finish()
                                    }
                                }
                            ) {
                                Text(stringResource(DesignR.string.opt_files_leave_save))
                            }
                        },
                        dismissButton = {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = {
                                    showLeaveConfirmDialog = false
                                    finish()
                                }) {
                                    Text(stringResource(DesignR.string.opt_files_leave_draft))
                                }
                                TextButton(onClick = { showLeaveConfirmDialog = false }) {
                                    Text(stringResource(DesignR.string.cancel))
                                }
                            }
                        }
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        launch { refreshAll() }
    }

    override fun onProfileChanged() {
        launch { refreshAll() }
    }

    override fun onProfileLoaded() {
        launch { refreshAll() }
    }

    private fun currentParentDocId(): String {
        return dirStack.lastOrNull() ?: profileUuid.toString()
    }

    private fun currentBreadcrumbLabel(): String {
        if (dirStack.isEmpty()) return getString(DesignR.string.opt_files_root_sub)
        val last = dirStack.last()
        val rel = last.removePrefix("$profileUuid/").trimStart('/')
        return if (rel == Paths.PROVIDERS_ID) {
            getString(DesignR.string.opt_files_providers_sub)
        } else {
            rel
        }
    }

    private fun computePhysicalPath(docId: String?): String {
        val cur = profile
        val baseFolder = if (cur != null && (cur.pending || !cur.imported)) "pending" else "imported"
        val rootDir = IoFile(filesDir, "$baseFolder/$profileUuid")
        val targetDoc = docId ?: currentParentDocId()
        val rel = targetDoc.removePrefix(profileUuid.toString()).trimStart('/')
        return if (rel.isEmpty()) {
            rootDir.absolutePath
        } else {
            IoFile(rootDir, rel).absolutePath
        }
    }

    private fun buildDownloadFileName(rawName: String): String {
        val base = (profile?.name ?: "profile")
            .replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
            .trim('_')
            .ifBlank { "profile" }
        return if (rawName == Paths.CONFIGURATION_ID) {
            "${base}-config.yaml"
        } else {
            rawName
        }
    }

    private fun handleBackNavigation() {
        if (dirStack.isNotEmpty()) {
            dirStack.removeAt(dirStack.lastIndex)
            launch { refreshAll() }
            return
        }
        val cur = profile
        if (cur != null && cur.pending && !committing) {
            showLeaveConfirmDialog = true
        } else {
            finish()
        }
    }

    private suspend fun refreshAll() {
        val loadedProfile = runCatching {
            withProfile { queryByUUID(profileUuid) }
        }.getOrNull()
        if (loadedProfile == null) {
            finish()
            return
        }
        profile = loadedProfile

        val docId = currentParentDocId()
        val list = runCatching {
            val raw = filesClient.list(docId)
            if (dirStack.isEmpty()) {
                val cfg = raw.firstOrNull { it.id.endsWith(Paths.CONFIGURATION_ID) }
                if (cfg == null || cfg.size > 0L) raw else listOf(cfg)
            } else {
                raw
            }
        }.getOrDefault(emptyList())

        val provCount = if (dirStack.isEmpty()) {
            runCatching {
                filesClient.list("$profileUuid/${Paths.PROVIDERS_ID}").size
            }.getOrDefault(0)
        } else {
            list.size
        }

        files = list
        providersCount = provCount
        loading = false
    }

    private fun openEntry(entry: DocFile) {
        if (entry.isDirectory) {
            dirStack.add(entry.id)
            launch { refreshAll() }
            return
        }
        val docUri = filesClient.buildDocumentUri(entry.id)
        val lower = entry.name.lowercase(Locale.US)
        val isConfig = entry.id.endsWith(Paths.CONFIGURATION_ID)
        val isEditableProfile = profile?.type != Profile.Type.Url
        if (isConfig || lower.endsWith(".yaml") || lower.endsWith(".yml") || lower.endsWith(".txt") || lower.endsWith(".conf") || lower.endsWith(".list") || lower.endsWith(".json")) {
            val readOnly = isConfig && !isEditableProfile
            pendingYamlEditedConfig = isConfig
            val title = if (isConfig) {
                "${profile?.name.orEmpty().ifBlank { "config" }} · config.yaml"
            } else {
                entry.name
            }
            yamlEditorLauncher.launch(
                YamlEditorActivity.createIntent(
                    context = this,
                    uri = docUri,
                    title = title,
                    readOnly = readOnly,
                    skipSavedToast = isConfig && !readOnly,
                )
            )
        } else {
            runCatching {
                openExternalLauncher.launch(
                    Intent(Intent.ACTION_VIEW)
                        .setDataAndType(docUri, "text/plain")
                        .grantPermissions()
                )
            }.onFailure {
                launch { shareDocument(entry.id, entry.name) }
            }
        }
    }

    private suspend fun commitDraft(autoTriggered: Boolean): Boolean {
        if (committing) return false
        committing = true
        commitError = null
        return try {
            withProfile { commit(profileUuid) }
            refreshAll()
            Toast.makeText(this, DesignR.string.opt_files_commit_ok, Toast.LENGTH_SHORT).show()
            true
        } catch (e: Exception) {
            val msg = e.message ?: e.toString()
            commitError = msg
            refreshAll()
            if (autoTriggered) {
                Toast.makeText(
                    this,
                    getString(DesignR.string.opt_profiles_yaml_commit_failed, msg),
                    Toast.LENGTH_LONG
                ).show()
            } else {
                showMessage(getString(DesignR.string.opt_files_commit_failed, msg))
            }
            false
        } finally {
            committing = false
        }
    }

    private suspend fun discardDraft() {
        val cur = profile ?: return
        if (!cur.imported) return
        runCatching {
            withProfile { release(profileUuid) }
        }.onSuccess {
            commitError = null
            refreshAll()
            showMessage(getString(DesignR.string.opt_files_discard_ok))
        }.onFailure { e ->
            showMessage(e.message ?: e.toString())
        }
    }

    private suspend fun createAndEditNewFile(parentDocId: String, fileName: String) {
        val tempFile = IoFile(cacheDir, "new_doc_${System.currentTimeMillis()}.tmp")
        try {
            withContext(Dispatchers.IO) {
                tempFile.writeText("# $fileName\n")
            }
            filesClient.importDocument(parentDocId, Uri.fromFile(tempFile), fileName)
            commitError = null
            refreshAll()
            val createdId = "$parentDocId/$fileName"
            val docUri = filesClient.buildDocumentUri(createdId)
            pendingYamlEditedConfig = false
            yamlEditorLauncher.launch(
                YamlEditorActivity.createIntent(
                    context = this,
                    uri = docUri,
                    title = fileName,
                    readOnly = false,
                )
            )
        } catch (e: Exception) {
            showMessage(e.message ?: e.toString())
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    private fun triggerFileImport(parentDocId: String, targetFile: DocFile?) {
        pendingImportParentDocId = parentDocId
        pendingImportTarget = targetFile

        val hasLocalPicker = packageManager.queryIntentActivities(
            Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
            0
        ).isNotEmpty()

        if (!hasLocalPicker) {
            launch {
                val uploaded = RemoteInputController.showForDocumentUpload(
                    activity = this@FilesActivity,
                    filesClient = filesClient,
                    parentDocumentId = parentDocId,
                    targetFile = targetFile,
                )
                if (uploaded) {
                    commitError = null
                    refreshAll()
                }
            }
            return
        }

        if (TvDeviceInfo.isTelevisionHardware(this)) {
            pendingImportMethodTarget = targetFile
            showImportMethodDialog = true
            return
        }

        launchLocalPicker(parentDocId, targetFile)
    }

    private fun launchLocalPicker(parentDocId: String, targetFile: DocFile?) {
        pendingImportParentDocId = parentDocId
        pendingImportTarget = targetFile
        try {
            getContentLauncher.launch("*/*")
        } catch (_: ActivityNotFoundException) {
            launch {
                val uploaded = RemoteInputController.showForDocumentUpload(
                    activity = this@FilesActivity,
                    filesClient = filesClient,
                    parentDocumentId = parentDocId,
                    targetFile = targetFile,
                )
                if (uploaded) {
                    commitError = null
                    refreshAll()
                }
            }
        }
    }

    private fun launchSaveAs(docId: String, suggestedName: String) {
        pendingExportDocId = docId
        pendingExportDisplayName = suggestedName
        try {
            createDocumentLauncher.launch(suggestedName)
        } catch (e: Exception) {
            pendingExportDocId = null
            showMessage(getString(DesignR.string.opt_files_export_failed, e.message ?: ""))
        }
    }

    private suspend fun saveDocumentToDownloads(docId: String, fileName: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val savedName = runCatching {
                withContext(Dispatchers.IO) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                        put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/CMFA")
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val destUri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: throw IllegalStateException("Cannot create Downloads entry")
                    try {
                        filesClient.copyDocument(destUri, docId)
                        val done = ContentValues().apply {
                            put(MediaStore.Downloads.IS_PENDING, 0)
                        }
                        contentResolver.update(destUri, done, null, null)
                    } catch (e: Exception) {
                        runCatching { contentResolver.delete(destUri, null, null) }
                        throw e
                    }
                    fileName
                }
            }
            if (savedName.isSuccess) {
                showMessage(getString(DesignR.string.opt_files_saved_downloads_ok, savedName.getOrThrow()))
                return
            }
        }
        // Fallback to SAF CreateDocument on Android 9 and below or if MediaStore fails
        launchSaveAs(docId, fileName)
    }

    private suspend fun shareDocument(docId: String, fileName: String) {
        val result = runCatching {
            withContext(Dispatchers.IO) {
                val shareDir = IoFile(cacheDir, "shared").apply { mkdirs() }
                // Clean stale cached shares
                shareDir.listFiles()?.forEach { old ->
                    if (System.currentTimeMillis() - old.lastModified() > 30 * 60 * 1000L) {
                        runCatching { old.delete() }
                    }
                }
                val safeName = fileName.replace(Regex("[\\\\/:*?\"<>|]+"), "_").ifBlank { "config.yaml" }
                val targetFile = IoFile(shareDir, safeName)
                val sourceUri = filesClient.buildDocumentUri(docId)
                contentResolver.openInputStream(sourceUri)?.use { input ->
                    targetFile.outputStream().use { output -> input.copyTo(output) }
                } ?: throw IllegalStateException("Cannot read file")
                FileProvider.getUriForFile(
                    this@FilesActivity,
                    "${packageName}.update.fileprovider",
                    targetFile
                )
            }
        }
        result.onSuccess { shareUri ->
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, shareUri)
                putExtra(Intent.EXTRA_TITLE, fileName)
                clipData = ClipData.newRawUri(fileName, shareUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching {
                startActivity(Intent.createChooser(intent, getString(DesignR.string.opt_files_share_chooser)))
            }.onFailure { e ->
                showMessage(e.message ?: e.toString())
            }
        }.onFailure { e ->
            showMessage(getString(DesignR.string.opt_files_export_failed, e.message ?: ""))
        }
    }

    private fun openInSystemFiles() {
        val rootUri = DocumentsContract.buildRootUri(Authorities.FILES_PROVIDER, "0")
        val candidates = listOf(
            Intent(Intent.ACTION_VIEW).setDataAndType(rootUri, DocumentsContract.Root.MIME_TYPE_ITEM),
            Intent(Intent.ACTION_VIEW).setData(rootUri),
        )
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (runCatching { startActivity(intent) }.isSuccess) {
                return
            }
        }
        showMessage(getString(DesignR.string.opt_files_sys_browse_unsupported))
    }

    private fun copyTextToClipboard(text: String) {
        val cm = getSystemService<ClipboardManager>()
        cm?.setPrimaryClip(ClipData.newPlainText("path", text))
        Toast.makeText(this, getString(DesignR.string.opt_files_path_copied, text), Toast.LENGTH_SHORT).show()
    }

    private fun showMessage(msg: String) {
        launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilesHudScreen(
    profile: Profile?,
    inRoot: Boolean,
    currentBreadcrumb: String,
    currentPhysicalPath: String,
    configPhysicalPath: String,
    files: List<DocFile>,
    providersCount: Int,
    loading: Boolean,
    committing: Boolean,
    commitError: String?,
    editable: Boolean,
    hasPending: Boolean,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onCommit: () -> Unit,
    onDiscard: () -> Unit,
    onCopyCurrentPath: () -> Unit,
    onQuickSaveConfigToDownloads: () -> Unit,
    onQuickShareConfig: () -> Unit,
    onBrowseInSystemFiles: () -> Unit,
    onQrUpload: () -> Unit,
    onImportIntoCurrent: () -> Unit,
    onNewFile: () -> Unit,
    onOpenEntry: (DocFile) -> Unit,
    onOpenEntryMenu: (DocFile) -> Unit,
) {
    val ext = LocalCmfaColors.current
    val context = LocalContext.current
    val nowMs = remember(files) { System.currentTimeMillis() }

    HudBackground(active = false) {
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                TopAppBar(
                    modifier = Modifier.tvTopBarDownTarget(),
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
                        Column {
                            Text(
                                text = profile?.name?.ifBlank { stringResource(DesignR.string.files) }
                                    ?: stringResource(DesignR.string.files),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = currentBreadcrumb,
                                style = MaterialTheme.typography.labelSmall,
                                color = ext.accentCyan,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    actions = {
                        if (hasPending) {
                            HudFilterPill(
                                label = if (committing) {
                                    stringResource(DesignR.string.opt_files_btn_committing)
                                } else {
                                    stringResource(DesignR.string.opt_files_btn_save_commit)
                                },
                                selected = true,
                                onClick = { if (!committing) onCommit() },
                                leadingIcon = Icons.Rounded.Save,
                                accentColor = ext.accentCyan,
                                modifier = Modifier.padding(end = 6.dp)
                            )
                        }
                        IconButton(onClick = onQrUpload, modifier = Modifier.tvFocusHighlight(24)) {
                            Icon(
                                Icons.Rounded.QrCode2,
                                contentDescription = stringResource(DesignR.string.opt_files_btn_qr_upload)
                            )
                        }
                        IconButton(onClick = onImportIntoCurrent, modifier = Modifier.tvFocusHighlight(24)) {
                            Icon(
                                Icons.Rounded.UploadFile,
                                contentDescription = stringResource(DesignR.string.opt_files_btn_import_provider)
                            )
                        }
                        if (!inRoot) {
                            IconButton(onClick = onNewFile, modifier = Modifier.tvFocusHighlight(24)) {
                                Icon(
                                    Icons.AutoMirrored.Rounded.NoteAdd,
                                    contentDescription = stringResource(DesignR.string.opt_files_btn_new_file)
                                )
                            }
                        }
                    }
                )
            }
        ) { padding ->
            if (loading) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = ext.accentCyan)
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                ) {
                    // Pending draft commit banner
                    if (hasPending) {
                        item(key = "pending_banner") {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = ext.warning.copy(alpha = if (ext.isDark) 0.14f else 0.12f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, ext.warning.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                            ) {
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(14.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.EditNote,
                                            contentDescription = null,
                                            tint = ext.warning,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Text(
                                            text = stringResource(DesignR.string.opt_files_pending_banner_title),
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    Text(
                                        text = stringResource(DesignR.string.opt_files_pending_banner_desc),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Button(
                                            onClick = onCommit,
                                            enabled = !committing,
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .tvFocusHighlight(10)
                                        ) {
                                            Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = if (committing) {
                                                    stringResource(DesignR.string.opt_files_btn_committing)
                                                } else {
                                                    stringResource(DesignR.string.opt_files_btn_save_commit)
                                                },
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                        if (profile?.imported == true) {
                                            OutlinedButton(
                                                onClick = onDiscard,
                                                enabled = !committing,
                                                shape = RoundedCornerShape(10.dp),
                                                modifier = Modifier.tvFocusHighlight(10)
                                            ) {
                                                Text(
                                                    text = stringResource(DesignR.string.opt_files_btn_discard),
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

                    // Commit validation error banner
                    commitError?.let { err ->
                        item(key = "commit_error") {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(DesignR.string.opt_files_commit_failed, err),
                                    style = HudMonoTextStyle.copy(fontSize = 12.sp),
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                    }

                    // Storage location & quick export/locate card
                    item(key = "location_card") {
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = ext.cardSurface),
                            border = cmfaCardBorder(highlighted = false),
                            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(14.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.FolderSpecial,
                                            contentDescription = null,
                                            tint = ext.accentCyan,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            text = stringResource(DesignR.string.opt_files_location_title),
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    val (badgeText, badgeColor) = when {
                                        hasPending -> stringResource(DesignR.string.opt_files_badge_pending) to ext.warning
                                        !editable -> stringResource(DesignR.string.opt_files_badge_readonly) to ext.accentViolet
                                        else -> stringResource(DesignR.string.opt_files_badge_active) to ext.success
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(badgeColor.copy(alpha = 0.14f))
                                            .border(0.8.dp, badgeColor.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        Text(
                                            text = badgeText,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = badgeColor
                                        )
                                    }
                                }

                                val displayPath = if (inRoot) configPhysicalPath else currentPhysicalPath
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = ext.recessedSurface,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .border(0.7.dp, ext.cardBorder, RoundedCornerShape(10.dp))
                                        .tvFocusHighlight(10)
                                        .bouncyClickable(pressedScale = 0.98f, onClick = onCopyCurrentPath)
                                ) {
                                    Text(
                                        text = displayPath,
                                        style = HudMonoTextStyle.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                    )
                                }

                                Text(
                                    text = stringResource(DesignR.string.opt_files_location_hint_private),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                profile?.source?.takeIf { it.isNotBlank() }?.let { src ->
                                    Text(
                                        text = stringResource(DesignR.string.opt_files_source_label, src),
                                        style = HudMonoTextStyle.copy(fontSize = 11.sp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                ) {
                                    HudFilterPill(
                                        label = stringResource(DesignR.string.opt_files_btn_save_downloads),
                                        selected = true,
                                        leadingIcon = Icons.Rounded.Download,
                                        accentColor = ext.accentCyan,
                                        onClick = onQuickSaveConfigToDownloads
                                    )
                                    HudFilterPill(
                                        label = stringResource(DesignR.string.opt_files_btn_copy_path),
                                        selected = false,
                                        leadingIcon = Icons.Rounded.ContentCopy,
                                        onClick = onCopyCurrentPath
                                    )
                                    HudFilterPill(
                                        label = stringResource(DesignR.string.opt_files_btn_share),
                                        selected = false,
                                        leadingIcon = Icons.Rounded.Share,
                                        onClick = onQuickShareConfig
                                    )
                                    HudFilterPill(
                                        label = stringResource(DesignR.string.opt_files_btn_sys_browse),
                                        selected = false,
                                        leadingIcon = Icons.AutoMirrored.Rounded.DriveFileMove,
                                        onClick = onBrowseInSystemFiles
                                    )
                                }
                            }
                        }
                    }

                    // File entries
                    if (files.isEmpty()) {
                        item(key = "empty_dir") {
                            Card(
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = ext.cardSurface),
                                border = cmfaCardBorder(),
                                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 28.dp, horizontal = 20.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.FolderOpen,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(34.dp)
                                    )
                                    Text(
                                        text = stringResource(DesignR.string.opt_files_empty_dir),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = stringResource(DesignR.string.opt_files_empty_dir_desc),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        HudFilterPill(
                                            label = stringResource(DesignR.string.opt_files_btn_import_provider),
                                            selected = true,
                                            leadingIcon = Icons.Rounded.UploadFile,
                                            accentColor = ext.accentCyan,
                                            onClick = onImportIntoCurrent
                                        )
                                        HudFilterPill(
                                            label = stringResource(DesignR.string.opt_files_btn_new_file),
                                            selected = false,
                                            leadingIcon = Icons.AutoMirrored.Rounded.NoteAdd,
                                            onClick = onNewFile
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        items(files, key = { it.id }) { entry ->
                            val isConfig = entry.id.endsWith(Paths.CONFIGURATION_ID)
                            val isProviders = entry.isDirectory && entry.id.endsWith(Paths.PROVIDERS_ID)
                            val subtitle = when {
                                isProviders -> stringResource(DesignR.string.opt_files_providers_count_fmt, providersCount)
                                isConfig -> "${stringResource(DesignR.string.opt_files_config_desc)} · ${entry.size.toBytesString()}"
                                entry.isDirectory -> stringResource(DesignR.string.opt_files_providers_desc)
                                else -> entry.size.toBytesString()
                            }
                            val timeText = if (entry.lastModified > 0L) {
                                (nowMs - entry.lastModified).coerceAtLeast(0L).elapsedIntervalString(context)
                            } else ""

                            FileEntryHudCard(
                                title = if (isConfig) "config.yaml" else if (isProviders) "providers/" else entry.name,
                                subtitle = subtitle,
                                timeText = timeText,
                                isDirectory = entry.isDirectory,
                                isConfig = isConfig,
                                onClick = { onOpenEntry(entry) },
                                onMore = if (entry.isDirectory) null else {
                                    { onOpenEntryMenu(entry) }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FileEntryHudCard(
    title: String,
    subtitle: String,
    timeText: String,
    isDirectory: Boolean,
    isConfig: Boolean,
    onClick: () -> Unit,
    onMore: (() -> Unit)?,
) {
    val ext = LocalCmfaColors.current
    val iconColor = when {
        isConfig -> ext.accentCyan
        isDirectory -> ext.warning
        else -> ext.accentViolet
    }
    val icon: ImageVector = when {
        isDirectory -> Icons.Rounded.Folder
        isConfig -> Icons.Rounded.Description
        else -> Icons.AutoMirrored.Rounded.InsertDriveFile
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = ext.cardSurface),
        border = cmfaCardBorder(highlighted = isConfig),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier
            .fillMaxWidth()
            .tvFocusHighlight(16)
            .bouncyClickable(pressedScale = 0.985f, onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(iconColor.copy(alpha = 0.14f))
                    .border(0.8.dp, iconColor.copy(alpha = 0.35f), RoundedCornerShape(11.dp))
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconColor,
                    modifier = Modifier.size(22.dp)
                )
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (timeText.isNotEmpty()) {
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }

            if (onMore != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(ext.recessedSurface)
                        .border(0.7.dp, ext.cardBorder, RoundedCornerShape(9.dp))
                        .tvFocusHighlight(9)
                        .bouncyClickable(pressedScale = 0.92f, onClick = onMore)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = stringResource(DesignR.string.opt_profiles_btn_more),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            } else {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun FileActionHudDialog(
    file: DocFile,
    displayPath: String,
    isConfig: Boolean,
    canReplace: Boolean,
    canRenameDelete: Boolean,
    editable: Boolean,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onSaveToDownloads: () -> Unit,
    onSaveAs: () -> Unit,
    onShare: () -> Unit,
    onCopyPath: () -> Unit,
    onReplace: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (isConfig) "config.yaml" else file.name,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = displayPath,
                    style = HudMonoTextStyle.copy(fontSize = 10.5.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FileDialogActionRow(
                    icon = if (isConfig && !editable) Icons.Rounded.Visibility else Icons.Rounded.Edit,
                    label = if (isConfig && !editable) {
                        stringResource(DesignR.string.opt_files_btn_view)
                    } else {
                        stringResource(DesignR.string.opt_files_btn_edit)
                    },
                    tint = ext.accentCyan,
                    onClick = onOpen
                )
                if (file.size > 0L) {
                    FileDialogActionRow(
                        icon = Icons.Rounded.Download,
                        label = stringResource(DesignR.string.opt_files_btn_save_downloads),
                        tint = ext.success,
                        onClick = onSaveToDownloads
                    )
                    FileDialogActionRow(
                        icon = Icons.Rounded.SaveAs,
                        label = stringResource(DesignR.string.opt_files_btn_save_as),
                        onClick = onSaveAs
                    )
                    FileDialogActionRow(
                        icon = Icons.Rounded.Share,
                        label = stringResource(DesignR.string.opt_files_btn_share),
                        onClick = onShare
                    )
                }
                FileDialogActionRow(
                    icon = Icons.Rounded.ContentCopy,
                    label = stringResource(DesignR.string.opt_files_btn_copy_path),
                    onClick = onCopyPath
                )
                if (canReplace) {
                    FileDialogActionRow(
                        icon = Icons.Rounded.UploadFile,
                        label = stringResource(DesignR.string.opt_files_btn_replace),
                        onClick = onReplace
                    )
                }
                if (canRenameDelete) {
                    FileDialogActionRow(
                        icon = Icons.Rounded.DriveFileRenameOutline,
                        label = stringResource(DesignR.string.rename),
                        onClick = onRename
                    )
                    FileDialogActionRow(
                        icon = Icons.Rounded.DeleteOutline,
                        label = stringResource(DesignR.string.delete),
                        tint = MaterialTheme.colorScheme.error,
                        onClick = onDelete
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(DesignR.string.cancel))
            }
        }
    )
}

@Composable
private fun FileDialogActionRow(
    icon: ImageVector,
    label: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(ext.recessedSurface)
            .border(0.6.dp, ext.cardBorder, RoundedCornerShape(10.dp))
            .tvFocusHighlight(10)
            .bouncyClickable(pressedScale = 0.97f, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = tint
        )
    }
}

@Composable
private fun FileNameInputHudDialog(
    title: String,
    initialName: String,
    hint: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    val valid = name.isNotBlank() && PatternFileName.matches(name.trim())

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            TvOutlinedTextField(
                value = name,
                onValueChange = { name = it },
                placeholder = { Text(hint) },
                singleLine = true,
                isError = name.isNotBlank() && !valid,
                supportingText = if (name.isNotBlank() && !valid) {
                    { Text(stringResource(DesignR.string.invalid_file_name)) }
                } else null,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = { if (valid) onConfirm(name.trim()) },
                enabled = valid
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(DesignR.string.cancel))
            }
        }
    )
}
