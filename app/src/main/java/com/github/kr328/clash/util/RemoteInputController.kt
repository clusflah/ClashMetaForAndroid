package com.github.kr328.clash.util

import android.net.Uri
import androidx.appcompat.app.AppCompatActivity
import com.github.kr328.clash.core.model.FetchStatus
import com.github.kr328.clash.design.PropertiesDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.dialog.RemoteInputDialog
import com.github.kr328.clash.design.model.File
import com.github.kr328.clash.remote.FilesClient
import com.github.kr328.clash.remote.LanRemoteInputServer
import com.github.kr328.clash.service.model.Profile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

object RemoteInputController {

    suspend fun showForProfiles(
        activity: AppCompatActivity,
        autoCloseOnFirstSuccess: Boolean = false,
        onChanged: suspend () -> Unit = {},
    ): Boolean {
        var importedAny = false
        var dialogRef: RemoteInputDialog? = null

        val server = LanRemoteInputServer(
            mode = LanRemoteInputServer.Mode.PROFILE_MANAGER,
            handler = object : LanRemoteInputServer.RequestHandler {
                override fun onClientConnected() {
                    dialogRef?.updateStatus(activity.getString(R.string.remote_input_connected))
                }

                override suspend fun queryState(): LanRemoteInputServer.ServerState {
                    val list = withProfile { queryAll() }.filter { it.imported }.map { it.toSummary() }
                    return LanRemoteInputServer.ServerState(profiles = list)
                }

                override suspend fun onImportUrl(
                    submission: LanRemoteInputServer.UrlSubmission
                ): LanRemoteInputServer.ActionResult {
                    dialogRef?.updateStatus(
                        activity.getString(R.string.remote_input_processing, submission.name)
                    )
                    var newlyCreatedUuid: UUID? = null
                    return try {
                        val intervalMillis = TimeUnit.MINUTES.toMillis(submission.intervalMinutes)
                        withProfile {
                            val uuid = if (!submission.replaceUuid.isNullOrBlank()) {
                                UUID.fromString(submission.replaceUuid)
                            } else {
                                create(Profile.Type.Url, submission.name, submission.url).also {
                                    newlyCreatedUuid = it
                                }
                            }
                            patch(uuid, submission.name, submission.url, intervalMillis, submission.ageSecretKey)
                            coroutineScope {
                                commit(uuid) { status ->
                                    dialogRef?.updateStatus(formatFetchStatus(activity, status))
                                }
                            }
                            if (submission.autoActivate) {
                                queryByUUID(uuid)?.let { saved ->
                                    if (saved.imported) setActive(saved)
                                }
                            }
                        }
                        importedAny = true
                        onChanged()
                        val msg = activity.getString(R.string.remote_input_success, submission.name)
                        dialogRef?.updateStatus(msg, highlightSuccess = true)
                        if (autoCloseOnFirstSuccess) {
                            scheduleDelayedDismiss(dialogRef)
                        }
                        LanRemoteInputServer.ActionResult(true, msg, submission.name)
                    } catch (e: Exception) {
                        if (newlyCreatedUuid != null) {
                            runCatching { withProfile { release(newlyCreatedUuid!!) } }
                            runCatching { withProfile { delete(newlyCreatedUuid!!) } }
                        }
                        val err = e.message ?: e.toString()
                        dialogRef?.updateStatus(
                            activity.getString(R.string.remote_input_failed, err),
                            highlightError = true
                        )
                        LanRemoteInputServer.ActionResult(false, err)
                    }
                }

                override suspend fun onImportFile(
                    submission: LanRemoteInputServer.FileSubmission
                ): LanRemoteInputServer.ActionResult {
                    dialogRef?.updateStatus(
                        activity.getString(R.string.remote_input_processing, submission.name)
                    )
                    var newlyCreatedUuid: UUID? = null
                    val tempFile = java.io.File(
                        activity.cacheDir,
                        "remote_upload_${System.currentTimeMillis()}.yaml"
                    )
                    return try {
                        withContext(Dispatchers.IO) {
                            tempFile.writeBytes(submission.content)
                        }
                        val filesClient = FilesClient(activity)
                        withProfile {
                            val uuid = if (!submission.replaceUuid.isNullOrBlank()) {
                                UUID.fromString(submission.replaceUuid)
                            } else {
                                create(Profile.Type.File, submission.name).also {
                                    newlyCreatedUuid = it
                                }
                            }
                            writeTempToProfileConfig(filesClient, uuid, tempFile)
                            patch(uuid, submission.name, "", 0L, submission.ageSecretKey)
                            coroutineScope {
                                commit(uuid) { status ->
                                    dialogRef?.updateStatus(formatFetchStatus(activity, status))
                                }
                            }
                            if (submission.autoActivate) {
                                queryByUUID(uuid)?.let { saved ->
                                    if (saved.imported) setActive(saved)
                                }
                            }
                        }
                        importedAny = true
                        onChanged()
                        val msg = activity.getString(R.string.remote_input_success, submission.name)
                        dialogRef?.updateStatus(msg, highlightSuccess = true)
                        if (autoCloseOnFirstSuccess) {
                            scheduleDelayedDismiss(dialogRef)
                        }
                        LanRemoteInputServer.ActionResult(true, msg, submission.name)
                    } catch (e: Exception) {
                        if (newlyCreatedUuid != null) {
                            runCatching { withProfile { release(newlyCreatedUuid!!) } }
                            runCatching { withProfile { delete(newlyCreatedUuid!!) } }
                        }
                        val err = e.message ?: e.toString()
                        dialogRef?.updateStatus(
                            activity.getString(R.string.remote_input_failed, err),
                            highlightError = true
                        )
                        LanRemoteInputServer.ActionResult(false, err)
                    } finally {
                        runCatching { tempFile.delete() }
                    }
                }

                override suspend fun onActivateProfile(uuid: String): LanRemoteInputServer.ActionResult {
                    return try {
                        val parsed = UUID.fromString(uuid)
                        var targetName = ""
                        withProfile {
                            val target = queryByUUID(parsed)
                                ?: throw IllegalArgumentException("未找到对应配置")
                            if (!target.imported) {
                                throw IllegalArgumentException("配置尚未完成保存")
                            }
                            setActive(target)
                            targetName = target.name
                        }
                        onChanged()
                        val msg = activity.getString(R.string.remote_input_success, targetName)
                        dialogRef?.updateStatus(msg, highlightSuccess = true)
                        LanRemoteInputServer.ActionResult(true, msg, targetName)
                    } catch (e: Exception) {
                        LanRemoteInputServer.ActionResult(false, e.message ?: e.toString())
                    }
                }
            }
        )

        runDialogSession(
            activity = activity,
            server = server,
            title = activity.getString(R.string.remote_input),
            subtitle = activity.getString(R.string.remote_input_dialog_desc),
            assignDialog = { dialogRef = it }
        )

        return importedAny
    }

    suspend fun showForProperties(
        activity: AppCompatActivity,
        design: PropertiesDesign,
        onCommitRequested: () -> Unit,
    ) {
        var dialogRef: RemoteInputDialog? = null

        val server = LanRemoteInputServer(
            mode = LanRemoteInputServer.Mode.PROPERTIES_FILL,
            handler = object : LanRemoteInputServer.RequestHandler {
                override fun onClientConnected() {
                    dialogRef?.updateStatus(activity.getString(R.string.remote_input_connected))
                }

                override suspend fun queryState(): LanRemoteInputServer.ServerState {
                    val cur = withContext(Dispatchers.Main) { design.profile }
                    return LanRemoteInputServer.ServerState(
                        currentProfile = cur.toSummary()
                    )
                }

                override suspend fun onImportUrl(
                    submission: LanRemoteInputServer.UrlSubmission
                ): LanRemoteInputServer.ActionResult {
                    return try {
                        val intervalMillis = TimeUnit.MINUTES.toMillis(submission.intervalMinutes)
                        withContext(Dispatchers.Main) {
                            val cur = design.profile
                            design.profile = cur.copy(
                                name = submission.name.ifBlank { cur.name },
                                source = if (cur.type != Profile.Type.File) submission.url else cur.source,
                                interval = if (cur.type != Profile.Type.File) intervalMillis else cur.interval,
                                ageSecretKey = submission.ageSecretKey,
                            )
                        }
                        val msg = activity.getString(R.string.remote_input_filled, submission.name)
                        dialogRef?.updateStatus(msg, highlightSuccess = true)
                        if (submission.autoCommit) {
                            scheduleDelayedDismiss(dialogRef) {
                                onCommitRequested()
                            }
                        }
                        LanRemoteInputServer.ActionResult(true, msg, submission.name)
                    } catch (e: Exception) {
                        LanRemoteInputServer.ActionResult(false, e.message ?: e.toString())
                    }
                }

                override suspend fun onImportFile(
                    submission: LanRemoteInputServer.FileSubmission
                ): LanRemoteInputServer.ActionResult {
                    val tempFile = java.io.File(
                        activity.cacheDir,
                        "remote_prop_${System.currentTimeMillis()}.yaml"
                    )
                    return try {
                        withContext(Dispatchers.IO) {
                            tempFile.writeBytes(submission.content)
                        }
                        val cur = withContext(Dispatchers.Main) { design.profile }
                        val filesClient = FilesClient(activity)
                        writeTempToProfileConfig(filesClient, cur.uuid, tempFile)

                        withContext(Dispatchers.Main) {
                            design.profile = cur.copy(
                                name = submission.name.ifBlank { cur.name }
                            )
                        }
                        val msg = activity.getString(R.string.remote_input_filled, submission.name)
                        dialogRef?.updateStatus(msg, highlightSuccess = true)
                        if (submission.autoCommit) {
                            scheduleDelayedDismiss(dialogRef) {
                                onCommitRequested()
                            }
                        }
                        LanRemoteInputServer.ActionResult(true, msg, submission.name)
                    } catch (e: Exception) {
                        LanRemoteInputServer.ActionResult(false, e.message ?: e.toString())
                    } finally {
                        runCatching { tempFile.delete() }
                    }
                }

                override suspend fun onActivateProfile(uuid: String): LanRemoteInputServer.ActionResult {
                    return LanRemoteInputServer.ActionResult(false, "属性编辑模式下不支持切换其他配置")
                }
            }
        )

        runDialogSession(
            activity = activity,
            server = server,
            title = activity.getString(R.string.remote_input),
            subtitle = activity.getString(R.string.remote_input_dialog_desc),
            assignDialog = { dialogRef = it }
        )
    }

    suspend fun showForDocumentUpload(
        activity: AppCompatActivity,
        filesClient: FilesClient,
        parentDocumentId: String,
        targetFile: File?,
    ): Boolean {
        var uploaded = false
        var dialogRef: RemoteInputDialog? = null

        val server = LanRemoteInputServer(
            mode = LanRemoteInputServer.Mode.DOCUMENT_UPLOAD,
            handler = object : LanRemoteInputServer.RequestHandler {
                override fun onClientConnected() {
                    dialogRef?.updateStatus(activity.getString(R.string.remote_input_connected))
                }

                override suspend fun queryState(): LanRemoteInputServer.ServerState {
                    return LanRemoteInputServer.ServerState(
                        targetHint = targetFile?.name ?: "config.yaml"
                    )
                }

                override suspend fun onImportUrl(
                    submission: LanRemoteInputServer.UrlSubmission
                ): LanRemoteInputServer.ActionResult {
                    return LanRemoteInputServer.ActionResult(false, "当前为文件目录上传模式，请上传配置文件")
                }

                override suspend fun onImportFile(
                    submission: LanRemoteInputServer.FileSubmission
                ): LanRemoteInputServer.ActionResult {
                    val tempFile = java.io.File(
                        activity.cacheDir,
                        "remote_doc_${System.currentTimeMillis()}.tmp"
                    )
                    return try {
                        withContext(Dispatchers.IO) {
                            tempFile.writeBytes(submission.content)
                        }
                        val sourceUri = Uri.fromFile(tempFile)
                        if (targetFile != null) {
                            filesClient.copyDocument(targetFile.id, sourceUri)
                        } else {
                            filesClient.importDocument(parentDocumentId, sourceUri, submission.fileName)
                        }
                        uploaded = true
                        val displayName = targetFile?.name ?: submission.fileName
                        val msg = activity.getString(R.string.remote_input_success, displayName)
                        dialogRef?.updateStatus(msg, highlightSuccess = true)
                        scheduleDelayedDismiss(dialogRef)
                        LanRemoteInputServer.ActionResult(true, msg, displayName)
                    } catch (e: Exception) {
                        val err = e.message ?: e.toString()
                        dialogRef?.updateStatus(
                            activity.getString(R.string.remote_input_failed, err),
                            highlightError = true
                        )
                        LanRemoteInputServer.ActionResult(false, err)
                    } finally {
                        runCatching { tempFile.delete() }
                    }
                }

                override suspend fun onActivateProfile(uuid: String): LanRemoteInputServer.ActionResult {
                    return LanRemoteInputServer.ActionResult(false, "当前为文件目录上传模式")
                }
            }
        )

        runDialogSession(
            activity = activity,
            server = server,
            title = activity.getString(R.string.remote_input_doc_upload_title),
            subtitle = activity.getString(R.string.remote_input_doc_upload_desc),
            assignDialog = { dialogRef = it }
        )

        return uploaded
    }

    private fun scheduleDelayedDismiss(
        dialog: RemoteInputDialog?,
        afterDismiss: (() -> Unit)? = null,
    ) {
        CoroutineScope(Dispatchers.Main).launch {
            delay(500L)
            dialog?.dismiss()
            afterDismiss?.invoke()
        }
    }

    private suspend fun writeTempToProfileConfig(
        filesClient: FilesClient,
        uuid: UUID,
        tempFile: java.io.File,
    ) {
        val rootDocId = uuid.toString()
        val existing = filesClient.list(rootDocId)
            .firstOrNull { it.id.endsWith("config.yaml") }
        val tempUri = Uri.fromFile(tempFile)
        if (existing != null) {
            filesClient.copyDocument(existing.id, tempUri)
        } else {
            filesClient.importDocument(rootDocId, tempUri, "config.yaml")
        }
    }

    private suspend fun runDialogSession(
        activity: AppCompatActivity,
        server: LanRemoteInputServer,
        title: CharSequence,
        subtitle: CharSequence,
        assignDialog: (RemoteInputDialog) -> Unit,
    ) {
        val port = try {
            server.start()
        } catch (e: Exception) {
            android.widget.Toast.makeText(
                activity,
                activity.getString(R.string.remote_input_server_error, e.message ?: e.toString()),
                android.widget.Toast.LENGTH_LONG
            ).show()
            return
        }
        val ips = NetworkIpUtils.listLanIpv4Addresses()

        try {
            suspendCancellableCoroutine<Unit> { cont ->
                val dialog = RemoteInputDialog(
                    context = activity,
                    titleText = title,
                    subtitleText = subtitle,
                    onRefreshIpRequested = { NetworkIpUtils.listLanIpv4Addresses() },
                    onDismissed = {
                        server.stop()
                        if (cont.isActive) cont.resume(Unit)
                    }
                )
                assignDialog(dialog)
                cont.invokeOnCancellation {
                    server.stop()
                    dialog.dismiss()
                }
                CoroutineScope(Dispatchers.Main).launch {
                    dialog.show(
                        port = port,
                        ips = ips,
                        initialStatus = activity.getString(R.string.remote_input_waiting)
                    )
                }
            }
        } finally {
            server.stop()
        }
    }

    private fun Profile.toSummary(): LanRemoteInputServer.ProfileSummary {
        return LanRemoteInputServer.ProfileSummary(
            uuid = uuid.toString(),
            name = name,
            type = type.name,
            source = source,
            active = active,
            intervalMinutes = TimeUnit.MILLISECONDS.toMinutes(interval),
            ageSecretKey = ageSecretKey,
        )
    }

    private fun formatFetchStatus(activity: AppCompatActivity, status: FetchStatus): String {
        return when (status.action) {
            FetchStatus.Action.FetchConfiguration ->
                activity.getString(R.string.format_fetching_configuration, status.args.firstOrNull() ?: "")
            FetchStatus.Action.FetchProviders ->
                activity.getString(R.string.format_fetching_provider, status.args.firstOrNull() ?: "")
            FetchStatus.Action.Verifying ->
                activity.getString(R.string.verifying)
            FetchStatus.Action.SubscriptionInfo ->
                activity.getString(R.string.verifying)
        }
    }
}
