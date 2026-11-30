@file:Suppress("BlockingMethodInNonBlockingContext")

package com.github.kr328.clash

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import com.github.kr328.clash.common.util.TvDeviceInfo
import com.github.kr328.clash.common.util.grantPermissions
import com.github.kr328.clash.common.util.ticker
import com.github.kr328.clash.common.util.uuid
import com.github.kr328.clash.design.FilesDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.model.File
import com.github.kr328.clash.design.util.TvCompat
import com.github.kr328.clash.design.util.TvFocusController
import com.github.kr328.clash.design.util.showExceptionToast
import com.github.kr328.clash.remote.FilesClient
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.util.RemoteInputController
import com.github.kr328.clash.util.fileName
import com.github.kr328.clash.util.withProfile
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.*
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

class FilesActivity : BaseActivity<FilesDesign>() {
    override suspend fun main() {
        val uuid = intent.uuid ?: return finish()
        val profile = withProfile { queryByUUID(uuid) } ?: return finish()
        val root = uuid.toString()

        val design = FilesDesign(this)
        val client = FilesClient(this)
        val stack = Stack<String>()

        design.configurationEditable = profile.type != Profile.Type.Url
        design.fetch(client, stack, root)

        setContentDesign(design)

        val ticker = ticker(TimeUnit.MINUTES.toMillis(1))

        while (isActive) {
            select<Unit> {
                events.onReceive {
                    when (it) {
                        Event.ActivityStart, Event.ActivityStop -> {
                            design.fetch(client, stack, root)
                        }
                        else -> Unit
                    }
                }
                design.requests.onReceive {
                    try {
                        when (it) {
                            FilesDesign.Request.PopStack -> {
                                if (stack.empty()) {
                                    finish()
                                } else {
                                    stack.pop()
                                }
                            }
                            is FilesDesign.Request.OpenDirectory -> {
                                stack.push(it.file.id)
                            }
                            is FilesDesign.Request.OpenFile -> {
                                val docUri = client.buildDocumentUri(it.file.id)
                                val lower = it.file.name.lowercase(Locale.US)
                                if (lower.endsWith(".yaml") || lower.endsWith(".yml") || lower.endsWith(".txt") || lower.endsWith(".conf")) {
                                    val isConfigReadOnly = it.file.id.endsWith("config.yaml") && !design.configurationEditable
                                    startActivityForResult(
                                        ActivityResultContracts.StartActivityForResult(),
                                        YamlEditorActivity.createIntent(
                                            context = this@FilesActivity,
                                            uri = docUri,
                                            title = it.file.name,
                                            readOnly = isConfigReadOnly
                                        )
                                    )
                                } else {
                                    startActivityForResult(
                                        ActivityResultContracts.StartActivityForResult(),
                                        Intent(Intent.ACTION_VIEW).setDataAndType(
                                            docUri,
                                            "text/plain"
                                        ).grantPermissions()
                                    )
                                }
                            }
                            is FilesDesign.Request.DeleteFile -> {
                                client.deleteDocument(it.file.id)
                            }
                            is FilesDesign.Request.RenameFile -> {
                                val newName = design.requestFileName(it.file.name)

                                client.renameDocument(it.file.id, newName)
                            }
                            is FilesDesign.Request.ImportFile -> {
                                val parentDocId = stack.lastOrNull() ?: root
                                handleFileImport(design, client, parentDocId, it.file)
                            }
                            is FilesDesign.Request.ExportFile -> {
                                val uri: Uri? = startActivityForResult(
                                    ActivityResultContracts.CreateDocument("text/plain"),
                                    it.file.name
                                )

                                if (uri != null) {
                                    client.copyDocument(uri, it.file.id)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        design.showExceptionToast(e)
                    }

                    design.fetch(client, stack, root)
                }
                if (activityStarted) {
                    ticker.onReceive {
                        design.updateElapsed()
                    }
                }
            }
        }
    }

    private suspend fun handleFileImport(
        design: FilesDesign,
        client: FilesClient,
        parentDocId: String,
        targetFile: File?,
    ) {
        val hasLocalPicker = packageManager.queryIntentActivities(
            Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
            0
        ).isNotEmpty()

        if (!hasLocalPicker) {
            RemoteInputController.showForDocumentUpload(this, client, parentDocId, targetFile)
            return
        }

        if (TvDeviceInfo.isTelevisionHardware(this)) {
            val usePhone = chooseImportMethodOnTv() ?: return
            if (usePhone) {
                RemoteInputController.showForDocumentUpload(this, client, parentDocId, targetFile)
                return
            }
        }

        try {
            val uri: Uri? = startActivityForResult(
                ActivityResultContracts.GetContent(),
                "*/*"
            )
            if (uri != null) {
                if (targetFile == null) {
                    val name = design.requestFileName(uri.fileName ?: "File")
                    client.importDocument(parentDocId, uri, name)
                } else {
                    client.copyDocument(targetFile.id, uri)
                }
            }
        } catch (_: ActivityNotFoundException) {
            RemoteInputController.showForDocumentUpload(this, client, parentDocId, targetFile)
        }
    }

    private suspend fun chooseImportMethodOnTv(): Boolean? = withContext(Dispatchers.Main) {
        val items = arrayOf(
            getString(R.string.tv_import_via_phone),
            getString(R.string.tv_import_via_local_picker)
        )
        suspendCancellableCoroutine { cont ->
            val dialog = MaterialAlertDialogBuilder(this@FilesActivity)
                .setTitle(R.string.tv_choose_import_method)
                .setItems(items) { d, which ->
                    if (cont.isActive) cont.resume(which == 0)
                    d.dismiss()
                }
                .setOnCancelListener {
                    if (cont.isActive) cont.resume(null)
                }
                .show()
            TvFocusController.enhanceShownDialog(dialog)
            cont.invokeOnCancellation { dialog.dismiss() }
        }
    }

    override fun onBackPressed() {
        design?.requests?.trySend(FilesDesign.Request.PopStack)
    }

    private suspend fun FilesDesign.fetch(client: FilesClient, stack: Stack<String>, root: String) {
        val documentId = stack.lastOrNull() ?: root
        val files = if (stack.empty()) {
            val list = client.list(documentId)
            val config = list.firstOrNull { it.id.endsWith("config.yaml") }

            if (config == null || config.size > 0) list else listOf(config)
        } else {
            client.list(documentId)
        }

        swapFiles(files, stack.empty())
    }
}
