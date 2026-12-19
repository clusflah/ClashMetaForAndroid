package com.github.kr328.clash.util

import android.Manifest.permission.INTERNET
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.github.kr328.clash.BaseActivity
import com.github.kr328.clash.common.util.TvDeviceInfo
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.FetchStatus
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.core.util.trafficTotal
import com.github.kr328.clash.design.PropertiesDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.ui.HudRemoteInputDialog as RemoteInputDialog
import com.github.kr328.clash.design.model.File
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.remote.FilesClient
import com.github.kr328.clash.remote.LanRemoteInputServer
import com.github.kr328.clash.remote.Remote
import com.github.kr328.clash.service.model.AccessControlMode
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.service.store.ServiceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

object RemoteInputController {

    suspend fun showRemoteConsole(
        activity: AppCompatActivity,
        initialTab: String = "control",
        onStateChanged: suspend () -> Unit = {},
    ) {
        var dialogRef: RemoteInputDialog? = null

        val server = LanRemoteInputServer(
            mode = LanRemoteInputServer.Mode.REMOTE_CONSOLE,
            initialTab = initialTab,
            handler = createFullConsoleHandler(
                activity = activity,
                autoCloseOnFirstSuccess = false,
                dialogProvider = { dialogRef },
                onChanged = onStateChanged,
            )
        )

        runDialogSession(
            activity = activity,
            server = server,
            title = activity.getString(R.string.tv_remote_control),
            subtitle = activity.getString(R.string.tv_remote_control_desc),
            assignDialog = { dialogRef = it }
        )
    }

    suspend fun showForProfiles(
        activity: AppCompatActivity,
        autoCloseOnFirstSuccess: Boolean = false,
        onChanged: suspend () -> Unit = {},
    ): Boolean {
        var importedAny = false
        var dialogRef: RemoteInputDialog? = null

        val server = LanRemoteInputServer(
            mode = LanRemoteInputServer.Mode.PROFILE_MANAGER,
            initialTab = "url",
            handler = createFullConsoleHandler(
                activity = activity,
                autoCloseOnFirstSuccess = autoCloseOnFirstSuccess,
                dialogProvider = { dialogRef },
                onImported = { importedAny = true },
                onChanged = onChanged,
            )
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
            initialTab = "url",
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
                                ageSecretKey = submission.ageSecretKey?.takeIf { it.isNotBlank() } ?: cur.ageSecretKey,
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
            initialTab = "file",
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

    private fun createFullConsoleHandler(
        activity: AppCompatActivity,
        autoCloseOnFirstSuccess: Boolean,
        dialogProvider: () -> RemoteInputDialog?,
        onImported: () -> Unit = {},
        onChanged: suspend () -> Unit = {},
    ): LanRemoteInputServer.RequestHandler {
        return object : LanRemoteInputServer.RequestHandler {
            override fun onClientConnected() {
                dialogProvider()?.updateStatus(activity.getString(R.string.remote_input_connected))
            }

            override suspend fun queryState(): LanRemoteInputServer.ServerState {
                val uiStore = UiStore(activity)
                val srvStore = ServiceStore(activity)
                val running = Remote.broadcasts.clashRunning
                val profiles = runCatching {
                    withProfile { queryAll() }.filter { it.imported }.map { it.toSummary() }
                }.getOrDefault(emptyList())
                val activeName = profiles.firstOrNull { it.active }?.name.orEmpty()

                val persistOverride = runCatching {
                    withClash { queryOverride(Clash.OverrideSlot.Persist) }
                }.getOrNull()

                val tunnelMode = runCatching {
                    withClash { queryTunnelState().mode.name }
                }.getOrDefault("Rule")

                val trafficTotal = if (running) {
                    runCatching {
                        withClash { queryTrafficTotal().trafficTotal() }
                    }.getOrDefault("")
                } else {
                    ""
                }

                val lanIp = NetworkIpUtils.listLanIpv4Addresses().firstOrNull().orEmpty()
                val purePort = persistOverride?.mixedPort?.takeIf { it in 1..65535 }
                    ?: DEFAULT_PURE_PROXY_PORT

                return LanRemoteInputServer.ServerState(
                    profiles = profiles,
                    lanIp = lanIp,
                    running = running,
                    vpnEnabled = uiStore.enableVpn,
                    pureProxyPort = purePort,
                    allowLan = persistOverride?.allowLan ?: true,
                    tunnelMode = tunnelMode,
                    trafficTotal = trafficTotal,
                    activeProfileName = activeName,
                    externalController = persistOverride?.externalController.orEmpty(),
                    externalSecret = persistOverride?.secret.orEmpty(),
                    autoRestart = activity.isBootAutoStartEnabled(),
                    lowMemoryMode = srvStore.tvLowMemoryMode,
                    totalRamMb = TvDeviceInfo.totalMemoryMb(activity),
                    currentTag = AppUpdateManager.currentReleaseTag(),
                    githubUrl = AppUpdateManager.GITHUB_REPO_URL,
                )
            }

            override suspend fun onToggleService(
                action: String,
                forcePureProxy: Boolean
            ): LanRemoteInputServer.ActionResult {
                val running = Remote.broadcasts.clashRunning
                val shouldStop = when (action) {
                    "stop" -> true
                    "start" -> false
                    else -> running
                }
                if (shouldStop) {
                    activity.stopClashService()
                    dialogProvider()?.updateStatus("手机端已停止代理服务")
                    onChanged()
                    return LanRemoteInputServer.ActionResult(true, "已发送停止指令")
                }

                val active = runCatching { withProfile { queryActive() } }.getOrNull()
                if (active == null || !active.imported) {
                    return LanRemoteInputServer.ActionResult(false, "电视端尚未激活任何配置文件，请先在【订阅】或【文件】页导入配置")
                }

                if (forcePureProxy) {
                    val port = activity.enablePureProxyModeAndStart(DEFAULT_PURE_PROXY_PORT, allowLan = true)
                    val ip = NetworkIpUtils.listLanIpv4Addresses().firstOrNull() ?: "127.0.0.1"
                    val msg = "已切换为纯代理监听模式（$ip:$port）"
                    dialogProvider()?.updateStatus(msg, highlightSuccess = true)
                    onChanged()
                    return LanRemoteInputServer.ActionResult(true, msg)
                }

                return when (val result = activity.startClashServiceChecked()) {
                    StartClashResult.Started -> {
                        val msg = if (UiStore(activity).enableVpn) "已启动 VPN 代理服务" else "已启动纯代理监听服务"
                        dialogProvider()?.updateStatus(msg, highlightSuccess = true)
                        onChanged()
                        LanRemoteInputServer.ActionResult(true, msg)
                    }
                    is StartClashResult.NeedsVpnConsent -> {
                        if (activity is BaseActivity<*>) {
                            val granted = try {
                                val res = activity.startActivityForResult(
                                    ActivityResultContracts.StartActivityForResult(),
                                    result.intent
                                )
                                res.resultCode == AppCompatActivity.RESULT_OK
                            } catch (_: Exception) {
                                false
                            }
                            if (granted) {
                                activity.startClashServiceChecked()
                                val msg = "电视端已完成 VPN 授权并启动"
                                dialogProvider()?.updateStatus(msg, highlightSuccess = true)
                                onChanged()
                                LanRemoteInputServer.ActionResult(true, msg)
                            } else {
                                LanRemoteInputServer.ActionResult(
                                    false,
                                    "电视端未授予 VPN 权限（或系统精简了 VPN 授权弹窗），请点击【纯代理监听启动】绕过 VPN 限制"
                                )
                            }
                        } else {
                            LanRemoteInputServer.ActionResult(
                                false,
                                "需要首次 VPN 授权，请在电视首页授权或点击【纯代理监听启动】"
                            )
                        }
                    }
                    is StartClashResult.VpnUnsupported -> {
                        LanRemoteInputServer.ActionResult(
                            false,
                            "当前电视固件缺失系统 VPN 授权组件 (com.android.vpndialogs)，请直接点击【纯代理监听启动】使用混合端口 7890"
                        )
                    }
                }
            }

            override suspend fun onSetTunnelMode(mode: String): LanRemoteInputServer.ActionResult {
                val parsed = when (mode.lowercase()) {
                    "rule" -> TunnelState.Mode.Rule
                    "global" -> TunnelState.Mode.Global
                    "direct" -> TunnelState.Mode.Direct
                    else -> return LanRemoteInputServer.ActionResult(false, "不支持的模式: $mode")
                }
                return try {
                    withClash {
                        val o = queryOverride(Clash.OverrideSlot.Session)
                        o.mode = parsed
                        patchOverride(Clash.OverrideSlot.Session, o)
                    }
                    dialogProvider()?.updateStatus("手机端已切换为 ${parsed.name} 模式", highlightSuccess = true)
                    onChanged()
                    LanRemoteInputServer.ActionResult(true, "已切换为 ${parsed.name} 模式")
                } catch (e: Exception) {
                    LanRemoteInputServer.ActionResult(false, e.message ?: e.toString())
                }
            }

            override suspend fun queryProxies(): LanRemoteInputServer.ProxyGroupsPayload {
                val running = Remote.broadcasts.clashRunning
                if (!running) {
                    return LanRemoteInputServer.ProxyGroupsPayload(running = false, groups = emptyList())
                }
                val uiStore = UiStore(activity)
                return try {
                    val groups = withClash {
                        val names = queryProxyGroupNames(uiStore.proxyExcludeNotSelectable)
                        names.map { gName ->
                            val grp = queryProxyGroup(gName, uiStore.proxySort)
                            LanRemoteInputServer.ProxyGroupSummary(
                                name = gName,
                                type = grp.type,
                                now = grp.now,
                                selectable = grp.type == "Selector",
                                proxies = grp.proxies.map { p ->
                                    LanRemoteInputServer.ProxyItemSummary(
                                        name = p.name,
                                        title = p.title,
                                        subtitle = p.subtitle,
                                        type = p.type,
                                        delay = p.delay,
                                        isGroup = p.isGroup,
                                    )
                                }
                            )
                        }
                    }
                    LanRemoteInputServer.ProxyGroupsPayload(running = true, groups = groups)
                } catch (_: Exception) {
                    LanRemoteInputServer.ProxyGroupsPayload(running = running, groups = emptyList())
                }
            }

            override suspend fun onSelectProxy(group: String, name: String): LanRemoteInputServer.ActionResult {
                if (!Remote.broadcasts.clashRunning) {
                    return LanRemoteInputServer.ActionResult(false, "代理服务未运行")
                }
                return try {
                    val ok = withClash { patchSelector(group, name) }
                    if (ok) {
                        dialogProvider()?.updateStatus("手机端已切换 [$group] → $name", highlightSuccess = true)
                        onChanged()
                        LanRemoteInputServer.ActionResult(true, "已切换为 $name")
                    } else {
                        LanRemoteInputServer.ActionResult(false, "策略组 [$group] 不支持手动选择节点")
                    }
                } catch (e: Exception) {
                    LanRemoteInputServer.ActionResult(false, e.message ?: e.toString())
                }
            }

            override suspend fun onTestProxyGroup(group: String): LanRemoteInputServer.ActionResult {
                if (!Remote.broadcasts.clashRunning) {
                    return LanRemoteInputServer.ActionResult(false, "代理服务未运行")
                }
                return try {
                    dialogProvider()?.updateStatus("正在延迟测速：$group…")
                    if (group.isNotBlank()) {
                        withClash { healthCheck(group) }
                    } else {
                        val names = withClash { queryProxyGroupNames(false) }
                        coroutineScope {
                            names.map { g ->
                                async { runCatching { withClash { healthCheck(g) } } }
                            }.awaitAll()
                        }
                    }
                    dialogProvider()?.updateStatus("延迟测速完成：$group", highlightSuccess = true)
                    onChanged()
                    LanRemoteInputServer.ActionResult(true, "测速完成")
                } catch (e: Exception) {
                    LanRemoteInputServer.ActionResult(false, e.message ?: e.toString())
                }
            }

            override suspend fun onToggleExternalController(
                enable: Boolean,
                port: Int,
                secret: String
            ): LanRemoteInputServer.ActionResult {
                return try {
                    withClash {
                        val persist = queryOverride(Clash.OverrideSlot.Persist)
                        if (enable) {
                            persist.externalController = "0.0.0.0:$port"
                            persist.secret = secret.ifBlank { null }
                            persist.externalControllerCors.allowOrigins = listOf("*")
                            persist.externalControllerCors.allowPrivateNetwork = true
                        } else {
                            persist.externalController = null
                        }
                        patchOverride(Clash.OverrideSlot.Persist, persist)
                    }
                    val msg = if (enable) {
                        "已开启 External Controller (0.0.0.0:$port) 并允许 CORS，可直接打开 MetaCubeXD"
                    } else {
                        "已关闭 External Controller"
                    }
                    dialogProvider()?.updateStatus(msg, highlightSuccess = true)
                    onChanged()
                    LanRemoteInputServer.ActionResult(true, msg)
                } catch (e: Exception) {
                    LanRemoteInputServer.ActionResult(false, e.message ?: e.toString())
                }
            }

            override suspend fun onPatchTvSettings(
                patch: LanRemoteInputServer.TvSettingsPatch
            ): LanRemoteInputServer.ActionResult {
                return try {
                    val srvStore = ServiceStore(activity)
                    val uiStore = UiStore(activity)
                    var needRestart = false

                    patch.lowMemoryMode?.let { lowMem ->
                        if (srvStore.tvLowMemoryMode != lowMem) {
                            srvStore.tvLowMemoryMode = lowMem
                            needRestart = true
                        }
                    }
                    patch.autoRestart?.let { auto ->
                        activity.setBootAutoStartEnabled(auto)
                    }
                    patch.enableVpn?.let { vpn ->
                        if (uiStore.enableVpn != vpn) {
                            uiStore.enableVpn = vpn
                            if (!vpn) {
                                withClash {
                                    val persist = queryOverride(Clash.OverrideSlot.Persist)
                                    if (persist.mixedPort == null || persist.mixedPort!! <= 0) {
                                        persist.mixedPort = DEFAULT_PURE_PROXY_PORT
                                    }
                                    persist.allowLan = true
                                    if (persist.bindAddress.isNullOrBlank()) {
                                        persist.bindAddress = "*"
                                    }
                                    patchOverride(Clash.OverrideSlot.Persist, persist)
                                }
                            }
                            needRestart = true
                        }
                    }

                    if (needRestart && Remote.broadcasts.clashRunning) {
                        activity.stopClashService()
                        var waited = 0
                        while (Remote.broadcasts.clashRunning && waited < 3000) {
                            delay(200)
                            waited += 200
                        }
                        if (uiStore.enableVpn) {
                            activity.startClashServiceChecked()
                        } else {
                            activity.enablePureProxyModeAndStart()
                        }
                    }

                    dialogProvider()?.updateStatus("电视端优化设置已更新", highlightSuccess = true)
                    onChanged()
                    LanRemoteInputServer.ActionResult(true, if (needRestart) "设置已保存并重新加载配置" else "设置已保存")
                } catch (e: Exception) {
                    LanRemoteInputServer.ActionResult(false, e.message ?: e.toString())
                }
            }

            override suspend fun queryApps(): LanRemoteInputServer.AppsPayload {
                return withContext(Dispatchers.IO) {
                    val srvStore = ServiceStore(activity)
                    val uiStore = UiStore(activity)
                    val selected = srvStore.accessControlPackages
                    val pm = activity.packageManager
                    val leanbackPkgs = runCatching {
                        val tvIntent = Intent(Intent.ACTION_MAIN)
                            .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                        pm.queryIntentActivities(tvIntent, 0)
                            .mapNotNull { it.activityInfo?.packageName }
                            .toSet()
                    }.getOrDefault(emptySet())

                    val apps = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
                        .asSequence()
                        .filter { it.packageName != activity.packageName && it.applicationInfo != null }
                        .map { pkg ->
                            val ai = pkg.applicationInfo!!
                            val isSystem = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                            val isTv = pkg.packageName in leanbackPkgs
                            val hasNet = pkg.requestedPermissions?.contains(INTERNET) == true ||
                                ai.uid < android.os.Process.FIRST_APPLICATION_UID
                            val label = runCatching { ai.loadLabel(pm).toString() }
                                .getOrDefault(pkg.packageName)
                            LanRemoteInputServer.InstalledAppSummary(
                                packageName = pkg.packageName,
                                label = label,
                                isSystem = isSystem,
                                isTvApp = isTv,
                                hasInternet = hasNet,
                                selected = pkg.packageName in selected,
                            )
                        }
                        .sortedWith(
                            compareByDescending<LanRemoteInputServer.InstalledAppSummary> { it.selected }
                                .thenByDescending { it.isTvApp }
                                .thenBy { it.isSystem }
                                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.label }
                        )
                        .toList()

                    LanRemoteInputServer.AppsPayload(
                        mode = srvStore.accessControlMode.name,
                        vpnEnabled = uiStore.enableVpn,
                        apps = apps,
                    )
                }
            }

            override suspend fun onSaveApps(
                mode: String,
                packages: Set<String>
            ): LanRemoteInputServer.ActionResult {
                return try {
                    val parsedMode = AccessControlMode.values().firstOrNull {
                        it.name.equals(mode, ignoreCase = true)
                    } ?: AccessControlMode.AcceptAll

                    val changed = withContext(Dispatchers.IO) {
                        val srvStore = ServiceStore(activity)
                        val diff = srvStore.accessControlMode != parsedMode ||
                            srvStore.accessControlPackages != packages
                        srvStore.accessControlMode = parsedMode
                        srvStore.accessControlPackages = packages
                        diff
                    }

                    if (changed && Remote.broadcasts.clashRunning && UiStore(activity).enableVpn) {
                        activity.stopClashService()
                        var waited = 0
                        while (Remote.broadcasts.clashRunning && waited < 3000) {
                            delay(200)
                            waited += 200
                        }
                        activity.startClashServiceChecked()
                    }

                    val msg = "分应用代理已保存（${packages.size} 个应用）"
                    dialogProvider()?.updateStatus(msg, highlightSuccess = true)
                    onChanged()
                    LanRemoteInputServer.ActionResult(true, msg)
                } catch (e: Exception) {
                    LanRemoteInputServer.ActionResult(false, e.message ?: e.toString())
                }
            }

            override suspend fun onCheckUpdate(): LanRemoteInputServer.UpdateCheckPayload {
                return AppUpdateManager.fetchLatestRelease(activity).fold(
                    onSuccess = { info ->
                        LanRemoteInputServer.UpdateCheckPayload(
                            ok = true,
                            hasUpdate = info.hasUpdate,
                            currentTag = info.currentTag,
                            latestTag = info.tagName,
                            htmlUrl = info.htmlUrl,
                            assetName = info.matchedAsset?.name.orEmpty(),
                            downloadUrl = info.matchedAsset?.downloadUrl.orEmpty(),
                        )
                    },
                    onFailure = { err ->
                        LanRemoteInputServer.UpdateCheckPayload(
                            ok = false,
                            error = err.message ?: err.toString(),
                            currentTag = AppUpdateManager.currentReleaseTag(),
                            htmlUrl = AppUpdateManager.GITHUB_RELEASES_URL,
                        )
                    }
                )
            }

            override suspend fun onTriggerTvUpdate(): LanRemoteInputServer.ActionResult {
                withContext(Dispatchers.Main) {
                    dialogProvider()?.dismiss()
                    val scope = (activity as? CoroutineScope) ?: CoroutineScope(Dispatchers.Main)
                    AppUpdateManager.checkAndPromptUpdate(activity, scope)
                }
                return LanRemoteInputServer.ActionResult(true, "已在电视端弹出更新检测与下载窗口")
            }

            override suspend fun queryTopologyJson(): String {
                val topo = CustomTopologyHelper.queryTopology()
                val selectable = CustomTopologyHelper.querySelectableNodes()
                val nodesArr = org.json.JSONArray()
                topo.nodes.forEach { n ->
                    nodesArr.put(
                        org.json.JSONObject()
                            .put("id", n.id)
                            .put("name", n.name)
                            .put("type", n.type)
                            .put("server", n.server)
                            .put("port", n.port)
                            .put("enabled", n.enabled)
                    )
                }
                val chainsArr = org.json.JSONArray()
                topo.chains.forEach { c ->
                    chainsArr.put(
                        org.json.JSONObject()
                            .put("id", c.id)
                            .put("name", c.name)
                            .put("frontNode", c.frontNode)
                            .put("landingNode", c.landingNode)
                            .put("enabled", c.enabled)
                    )
                }
                val selArr = org.json.JSONArray()
                selectable.forEach { s ->
                    selArr.put(
                        org.json.JSONObject()
                            .put("name", s.name)
                            .put("type", s.type)
                            .put("server", s.server)
                            .put("delay", s.delay)
                            .put("isGroup", s.isGroup)
                            .put("isCustom", s.isCustom)
                    )
                }
                return org.json.JSONObject()
                    .put("ok", true)
                    .put("nodes", nodesArr)
                    .put("chains", chainsArr)
                    .put("selectable", selArr)
                    .toString()
            }

            override suspend fun onAddCustomNode(
                rawInput: String,
                customName: String,
            ): LanRemoteInputServer.ActionResult {
                return try {
                    val added = CustomTopologyHelper.importNodesFromText(activity, rawInput, customName)
                    onImported()
                    onChanged()
                    val names = added.joinToString(", ") { it.name }.take(60)
                    val msg = "已推送 ${added.size} 个单节点：$names"
                    dialogProvider()?.updateStatus(msg, highlightSuccess = true)
                    if (autoCloseOnFirstSuccess) {
                        scheduleDelayedDismiss(dialogProvider())
                    }
                    LanRemoteInputServer.ActionResult(true, msg, names)
                } catch (e: Exception) {
                    val err = e.message ?: e.toString()
                    dialogProvider()?.updateStatus("节点解析失败：$err", highlightError = true)
                    LanRemoteInputServer.ActionResult(false, err)
                }
            }

            override suspend fun onDeleteCustomNode(id: String): LanRemoteInputServer.ActionResult {
                return try {
                    CustomTopologyHelper.deleteCustomNode(id)
                    onChanged()
                    LanRemoteInputServer.ActionResult(true, "已删除该单节点")
                } catch (e: Exception) {
                    LanRemoteInputServer.ActionResult(false, e.message ?: e.toString())
                }
            }

            override suspend fun onCreateChain(
                frontNode: String,
                landingNode: String,
                customName: String,
                autoSelect: Boolean,
            ): LanRemoteInputServer.ActionResult {
                return try {
                    val created = CustomTopologyHelper.createProxyChain(
                        context = activity,
                        frontNode = frontNode,
                        landingNode = landingNode,
                        customName = customName,
                        autoSelect = autoSelect,
                    )
                    onChanged()
                    val msg = "已创建并启用链式代理：${created.name}"
                    dialogProvider()?.updateStatus(msg, highlightSuccess = true)
                    LanRemoteInputServer.ActionResult(true, msg, created.name)
                } catch (e: Exception) {
                    val err = e.message ?: e.toString()
                    dialogProvider()?.updateStatus("创建链式代理失败：$err", highlightError = true)
                    LanRemoteInputServer.ActionResult(false, err)
                }
            }

            override suspend fun onDeleteChain(id: String): LanRemoteInputServer.ActionResult {
                return try {
                    CustomTopologyHelper.deleteProxyChain(id)
                    onChanged()
                    LanRemoteInputServer.ActionResult(true, "已移除链式代理")
                } catch (e: Exception) {
                    LanRemoteInputServer.ActionResult(false, e.message ?: e.toString())
                }
            }

            override suspend fun onImportUrl(
                submission: LanRemoteInputServer.UrlSubmission
            ): LanRemoteInputServer.ActionResult {
                dialogProvider()?.updateStatus(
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
                        val effectiveAgeKey = submission.ageSecretKey?.takeIf { it.isNotBlank() }
                            ?: if (!submission.replaceUuid.isNullOrBlank()) queryByUUID(uuid)?.ageSecretKey else null
                        patch(uuid, submission.name, submission.url, intervalMillis, effectiveAgeKey)
                        coroutineScope {
                            commit(uuid) { status ->
                                dialogProvider()?.updateStatus(formatFetchStatus(activity, status))
                            }
                        }
                        if (submission.autoActivate) {
                            queryByUUID(uuid)?.let { saved ->
                                if (saved.imported) setActive(saved)
                            }
                        }
                    }
                    onImported()
                    onChanged()
                    val msg = activity.getString(R.string.remote_input_success, submission.name)
                    dialogProvider()?.updateStatus(msg, highlightSuccess = true)
                    if (autoCloseOnFirstSuccess) {
                        scheduleDelayedDismiss(dialogProvider())
                    }
                    LanRemoteInputServer.ActionResult(true, msg, submission.name)
                } catch (e: Exception) {
                    if (newlyCreatedUuid != null) {
                        runCatching { withProfile { release(newlyCreatedUuid!!) } }
                        runCatching { withProfile { delete(newlyCreatedUuid!!) } }
                    }
                    val err = e.message ?: e.toString()
                    dialogProvider()?.updateStatus(
                        activity.getString(R.string.remote_input_failed, err),
                        highlightError = true
                    )
                    LanRemoteInputServer.ActionResult(false, err)
                }
            }

            override suspend fun onImportFile(
                submission: LanRemoteInputServer.FileSubmission
            ): LanRemoteInputServer.ActionResult {
                dialogProvider()?.updateStatus(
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
                        val effectiveAgeKey = submission.ageSecretKey?.takeIf { it.isNotBlank() }
                            ?: if (!submission.replaceUuid.isNullOrBlank()) queryByUUID(uuid)?.ageSecretKey else null
                        patch(uuid, submission.name, "", 0L, effectiveAgeKey)
                        coroutineScope {
                            commit(uuid) { status ->
                                dialogProvider()?.updateStatus(formatFetchStatus(activity, status))
                            }
                        }
                        if (submission.autoActivate) {
                            queryByUUID(uuid)?.let { saved ->
                                if (saved.imported) setActive(saved)
                            }
                        }
                    }
                    onImported()
                    onChanged()
                    val msg = activity.getString(R.string.remote_input_success, submission.name)
                    dialogProvider()?.updateStatus(msg, highlightSuccess = true)
                    if (autoCloseOnFirstSuccess) {
                        scheduleDelayedDismiss(dialogProvider())
                    }
                    LanRemoteInputServer.ActionResult(true, msg, submission.name)
                } catch (e: Exception) {
                    if (newlyCreatedUuid != null) {
                        runCatching { withProfile { release(newlyCreatedUuid!!) } }
                        runCatching { withProfile { delete(newlyCreatedUuid!!) } }
                    }
                    val err = e.message ?: e.toString()
                    dialogProvider()?.updateStatus(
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
                    dialogProvider()?.updateStatus(msg, highlightSuccess = true)
                    LanRemoteInputServer.ActionResult(true, msg, targetName)
                } catch (e: Exception) {
                    LanRemoteInputServer.ActionResult(false, e.message ?: e.toString())
                }
            }
        }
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
                        initialStatus = activity.getString(R.string.remote_input_waiting),
                        authToken = server.sessionToken,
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
