package com.github.kr328.clash.remote

import android.net.Uri
import android.os.Build
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.Locale

class LanRemoteInputServer(
    private val mode: Mode,
    private val initialTab: String = "url",
    private val handler: RequestHandler,
) {
    enum class Mode(val wireName: String) {
        REMOTE_CONSOLE("console"),
        PROFILE_MANAGER("profile"),
        PROPERTIES_FILL("properties"),
        DOCUMENT_UPLOAD("document"),
    }

    data class ProfileSummary(
        val uuid: String,
        val name: String,
        val type: String,
        val source: String,
        val active: Boolean,
        val intervalMinutes: Long,
        val ageSecretKey: String?,
    )

    data class ProxyItemSummary(
        val name: String,
        val title: String,
        val subtitle: String,
        val type: String,
        val delay: Int,
        val isGroup: Boolean,
    )

    data class ProxyGroupSummary(
        val name: String,
        val type: String,
        val now: String,
        val selectable: Boolean,
        val proxies: List<ProxyItemSummary>,
    )

    data class ProxyGroupsPayload(
        val running: Boolean,
        val groups: List<ProxyGroupSummary>,
    )

    data class InstalledAppSummary(
        val packageName: String,
        val label: String,
        val isSystem: Boolean,
        val isTvApp: Boolean,
        val hasInternet: Boolean,
        val selected: Boolean,
    )

    data class AppsPayload(
        val mode: String,
        val vpnEnabled: Boolean,
        val apps: List<InstalledAppSummary>,
    )

    data class UrlSubmission(
        val name: String,
        val url: String,
        val intervalMinutes: Long,
        val ageSecretKey: String?,
        val autoActivate: Boolean,
        val autoCommit: Boolean,
        val replaceUuid: String?,
    )

    data class FileSubmission(
        val name: String,
        val fileName: String,
        val content: ByteArray,
        val ageSecretKey: String?,
        val autoActivate: Boolean,
        val autoCommit: Boolean,
        val replaceUuid: String?,
    )

    data class TvSettingsPatch(
        val lowMemoryMode: Boolean? = null,
        val autoRestart: Boolean? = null,
        val enableVpn: Boolean? = null,
    )

    data class UpdateCheckPayload(
        val ok: Boolean,
        val error: String = "",
        val hasUpdate: Boolean = false,
        val currentTag: String = "",
        val latestTag: String = "",
        val htmlUrl: String = "",
        val assetName: String = "",
        val downloadUrl: String = "",
    )

    interface RequestHandler {
        fun onClientConnected()
        suspend fun queryState(): ServerState
        suspend fun onImportUrl(submission: UrlSubmission): ActionResult
        suspend fun onImportFile(submission: FileSubmission): ActionResult
        suspend fun onActivateProfile(uuid: String): ActionResult

        suspend fun onToggleService(action: String, forcePureProxy: Boolean): ActionResult =
            ActionResult(false, "当前模式不支持启停服务")

        suspend fun onSetTunnelMode(mode: String): ActionResult =
            ActionResult(false, "当前模式不支持切换代理模式")

        suspend fun queryProxies(): ProxyGroupsPayload =
            ProxyGroupsPayload(running = false, groups = emptyList())

        suspend fun onSelectProxy(group: String, name: String): ActionResult =
            ActionResult(false, "当前模式不支持切换节点")

        suspend fun onTestProxyGroup(group: String): ActionResult =
            ActionResult(false, "当前模式不支持节点测速")

        suspend fun onToggleExternalController(enable: Boolean, port: Int, secret: String): ActionResult =
            ActionResult(false, "当前模式不支持外部控制开关")

        suspend fun onPatchTvSettings(patch: TvSettingsPatch): ActionResult =
            ActionResult(false, "当前模式不支持修改电视设置")

        suspend fun queryApps(): AppsPayload =
            AppsPayload(mode = "AcceptAll", vpnEnabled = true, apps = emptyList())

        suspend fun onSaveApps(mode: String, packages: Set<String>): ActionResult =
            ActionResult(false, "当前模式不支持保存分应用代理")

        suspend fun onCheckUpdate(): UpdateCheckPayload =
            UpdateCheckPayload(ok = false, error = "当前模式不支持检查更新")

        suspend fun onTriggerTvUpdate(): ActionResult =
            ActionResult(false, "当前模式不支持触发电视更新")

        suspend fun queryTopologyJson(): String =
            """{"ok":true,"nodes":[],"chains":[],"selectable":[]}"""

        suspend fun onAddCustomNode(rawInput: String, customName: String): ActionResult =
            ActionResult(false, "当前模式不支持添加单节点")

        suspend fun onDeleteCustomNode(id: String): ActionResult =
            ActionResult(false, "当前模式不支持删除单节点")

        suspend fun onCreateChain(
            frontNode: String,
            landingNode: String,
            customName: String,
            autoSelect: Boolean,
        ): ActionResult = ActionResult(false, "当前模式不支持创建链式代理")

        suspend fun onDeleteChain(id: String): ActionResult =
            ActionResult(false, "当前模式不支持删除链式代理")
    }

    data class ServerState(
        val deviceName: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
        val targetHint: String = "",
        val currentProfile: ProfileSummary? = null,
        val profiles: List<ProfileSummary> = emptyList(),
        val lanIp: String = "",
        val running: Boolean = false,
        val vpnEnabled: Boolean = true,
        val pureProxyPort: Int = 7890,
        val allowLan: Boolean = true,
        val tunnelMode: String = "Rule",
        val trafficTotal: String = "",
        val activeProfileName: String = "",
        val externalController: String = "",
        val externalSecret: String = "",
        val autoRestart: Boolean = false,
        val lowMemoryMode: Boolean = false,
        val totalRamMb: Long = 0L,
        val currentTag: String = "",
        val githubUrl: String = "",
    )

    data class ActionResult(
        val ok: Boolean,
        val message: String,
        val profileName: String = "",
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    val sessionToken: String = generateSessionToken()

    var boundPort: Int = -1
        private set

    fun start(): Int {
        if (serverSocket != null && boundPort > 0) return boundPort

        val candidatePorts = (19090..19099).toList() + listOf(0)
        var lastError: Exception? = null

        for (port in candidatePorts) {
            val ss = ServerSocket()
            try {
                ss.reuseAddress = true
                ss.bind(InetSocketAddress("0.0.0.0", port))
                serverSocket = ss
                boundPort = ss.localPort
                break
            } catch (e: Exception) {
                runCatching { ss.close() }
                lastError = e
            }
        }

        val ss = serverSocket ?: throw (lastError ?: IllegalStateException("Failed to bind local socket"))

        acceptJob = scope.launch {
            while (isActive && !ss.isClosed) {
                val client = try {
                    ss.accept()
                } catch (_: Exception) {
                    break
                }
                launch {
                    client.use { socket ->
                        socket.soTimeout = 60_000
                        runCatching {
                            handleClient(
                                BufferedInputStream(socket.getInputStream()),
                                socket.getOutputStream()
                            )
                        }
                    }
                }
            }
        }

        return boundPort
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        boundPort = -1
        acceptJob?.cancel()
        scope.cancel()
    }

    private suspend fun handleClient(input: BufferedInputStream, output: OutputStream) {
        val headerBytes = readHeaderBytes(input) ?: return
        val headerText = String(headerBytes, Charsets.UTF_8)
        val lines = headerText.split("\r\n")
        if (lines.isEmpty()) return

        val requestLineParts = lines[0].split(' ')
        if (requestLineParts.size < 2) return
        val method = requestLineParts[0].uppercase(Locale.US)
        val fullPath = requestLineParts[1]
        val path = fullPath.substringBefore('?')

        val headers = HashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val idx = line.indexOf(':')
            if (idx > 0) {
                val k = line.substring(0, idx).trim().lowercase(Locale.US)
                val v = line.substring(idx + 1).trim()
                headers[k] = v
            }
        }

        if (method == "OPTIONS") {
            writeResponse(output, 403, "text/plain; charset=utf-8", "Forbidden".toByteArray(Charsets.UTF_8))
            return
        }

        if (method == "GET" && path == "/favicon.ico") {
            writeResponse(output, 204, "text/plain; charset=utf-8", ByteArray(0))
            return
        }

        if (!isAuthorized(fullPath, headers)) {
            writeJson(output, 403, JSONObject().put("ok", false).put("error", "Unauthorized: missing or invalid session token"))
            return
        }

        if (method == "GET") {
            when (path) {
                "/", "/index.html" -> {
                    handler.onClientConnected()
                    val htmlBytes = LanRemoteConsoleHtml.HTML.toByteArray(Charsets.UTF_8)
                    writeResponse(output, 200, "text/html; charset=utf-8", htmlBytes)
                    return
                }

                "/api/info" -> {
                    handler.onClientConnected()
                    val state = handler.queryState()
                    val root = JSONObject().apply {
                        put("ok", true)
                        put("mode", mode.wireName)
                        put("initialTab", initialTab)
                        put("device", state.deviceName)
                        put("targetHint", state.targetHint)
                        put("lanIp", state.lanIp)
                        put("running", state.running)
                        put("vpnEnabled", state.vpnEnabled)
                        put("pureProxyPort", state.pureProxyPort)
                        put("allowLan", state.allowLan)
                        put("tunnelMode", state.tunnelMode)
                        put("trafficTotal", state.trafficTotal)
                        put("activeProfileName", state.activeProfileName)
                        put("externalController", state.externalController)
                        put("externalSecret", state.externalSecret)
                        put("autoRestart", state.autoRestart)
                        put("lowMemoryMode", state.lowMemoryMode)
                        put("totalRamMb", state.totalRamMb)
                        put("currentTag", state.currentTag)
                        put("githubUrl", state.githubUrl)
                        if (state.currentProfile != null) {
                            put("currentProfile", state.currentProfile.toJson())
                        }
                        val arr = JSONArray()
                        state.profiles.forEach { arr.put(it.toJson()) }
                        put("profiles", arr)
                    }
                    writeJson(output, 200, root)
                    return
                }

                "/api/proxies" -> {
                    val payload = handler.queryProxies()
                    val groupsArr = JSONArray()
                    payload.groups.forEach { g ->
                        val pArr = JSONArray()
                        g.proxies.forEach { p ->
                            pArr.put(
                                JSONObject()
                                    .put("name", p.name)
                                    .put("title", p.title)
                                    .put("subtitle", p.subtitle)
                                    .put("type", p.type)
                                    .put("delay", p.delay)
                                    .put("isGroup", p.isGroup)
                            )
                        }
                        groupsArr.put(
                            JSONObject()
                                .put("name", g.name)
                                .put("type", g.type)
                                .put("now", g.now)
                                .put("selectable", g.selectable)
                                .put("proxies", pArr)
                        )
                    }
                    writeJson(
                        output,
                        200,
                        JSONObject()
                            .put("ok", true)
                            .put("running", payload.running)
                            .put("groups", groupsArr)
                    )
                    return
                }

                "/api/apps" -> {
                    val payload = handler.queryApps()
                    val appsArr = JSONArray()
                    payload.apps.forEach { a ->
                        appsArr.put(
                            JSONObject()
                                .put("packageName", a.packageName)
                                .put("label", a.label)
                                .put("isSystem", a.isSystem)
                                .put("isTvApp", a.isTvApp)
                                .put("hasInternet", a.hasInternet)
                                .put("selected", a.selected)
                        )
                    }
                    writeJson(
                        output,
                        200,
                        JSONObject()
                            .put("ok", true)
                            .put("mode", payload.mode)
                            .put("vpnEnabled", payload.vpnEnabled)
                            .put("apps", appsArr)
                    )
                    return
                }

                "/api/topology" -> {
                    val raw = handler.queryTopologyJson()
                    writeResponse(output, 200, "application/json; charset=utf-8", raw.toByteArray(Charsets.UTF_8))
                    return
                }
            }
        }

        if (method == "POST") {
            val bodyBytes = try {
                readRequestBody(input, headers)
            } catch (e: Exception) {
                writeJson(output, 400, JSONObject().put("ok", false).put("error", e.message ?: "Bad request body"))
                return
            }

            val json = try {
                val raw = String(bodyBytes, Charsets.UTF_8).trim()
                if (raw.isEmpty()) JSONObject() else JSONObject(raw)
            } catch (e: Exception) {
                writeJson(output, 400, JSONObject().put("ok", false).put("error", "JSON 解析失败: ${e.message}"))
                return
            }

            when (path) {
                "/api/service/toggle" -> {
                    val action = json.optString("action", "toggle").trim().lowercase(Locale.US)
                    val pureProxy = json.optBoolean("pureProxy", false)
                    writeActionResult(output, handler.onToggleService(action, pureProxy))
                }

                "/api/mode" -> {
                    val targetMode = json.optString("mode", "").trim()
                    if (targetMode.isEmpty()) {
                        writeJson(output, 400, JSONObject().put("ok", false).put("error", "缺少代理模式参数"))
                        return
                    }
                    writeActionResult(output, handler.onSetTunnelMode(targetMode))
                }

                "/api/proxies/select" -> {
                    val group = json.optString("group", "").trim()
                    val name = json.optString("name", "").trim()
                    if (group.isEmpty() || name.isEmpty()) {
                        writeJson(output, 400, JSONObject().put("ok", false).put("error", "缺少策略组或节点名称"))
                        return
                    }
                    writeActionResult(output, handler.onSelectProxy(group, name))
                }

                "/api/proxies/test" -> {
                    val group = json.optString("group", "").trim()
                    writeActionResult(output, handler.onTestProxyGroup(group))
                }

                "/api/external-controller" -> {
                    val enable = json.optBoolean("enable", true)
                    val port = json.optInt("port", 9090).coerceIn(1024, 65535)
                    val secret = json.optString("secret", "").trim()
                    writeActionResult(output, handler.onToggleExternalController(enable, port, secret))
                }

                "/api/tv-settings" -> {
                    val patch = TvSettingsPatch(
                        lowMemoryMode = if (json.has("lowMemoryMode")) json.optBoolean("lowMemoryMode") else null,
                        autoRestart = if (json.has("autoRestart")) json.optBoolean("autoRestart") else null,
                        enableVpn = if (json.has("enableVpn")) json.optBoolean("enableVpn") else null,
                    )
                    writeActionResult(output, handler.onPatchTvSettings(patch))
                }

                "/api/apps" -> {
                    val acMode = json.optString("mode", "AcceptAll").trim()
                    val pkgs = mutableSetOf<String>()
                    val arr = json.optJSONArray("packages")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val pkg = arr.optString(i, "").trim()
                            if (pkg.isNotEmpty()) pkgs.add(pkg)
                        }
                    }
                    writeActionResult(output, handler.onSaveApps(acMode, pkgs))
                }

                "/api/check-update" -> {
                    val payload = handler.onCheckUpdate()
                    writeJson(
                        output,
                        if (payload.ok) 200 else 400,
                        JSONObject()
                            .put("ok", payload.ok)
                            .put("error", payload.error)
                            .put("hasUpdate", payload.hasUpdate)
                            .put("currentTag", payload.currentTag)
                            .put("latestTag", payload.latestTag)
                            .put("htmlUrl", payload.htmlUrl)
                            .put("assetName", payload.assetName)
                            .put("downloadUrl", payload.downloadUrl)
                    )
                }

                "/api/trigger-tv-update" -> {
                    writeActionResult(output, handler.onTriggerTvUpdate())
                }

                "/api/custom-nodes/add" -> {
                    val rawInput = json.optString("rawInput", "").trim()
                    val customName = json.optString("customName", "").trim()
                    if (rawInput.isEmpty()) {
                        writeJson(output, 400, JSONObject().put("ok", false).put("error", "请先粘贴节点分享链接或配置"))
                        return
                    }
                    writeActionResult(output, handler.onAddCustomNode(rawInput, customName))
                }

                "/api/custom-nodes/delete" -> {
                    val id = json.optString("id", "").trim()
                    writeActionResult(output, handler.onDeleteCustomNode(id))
                }

                "/api/chains/create" -> {
                    val front = json.optString("frontNode", "").trim()
                    val landing = json.optString("landingNode", "").trim()
                    val name = json.optString("customName", "").trim()
                    val autoSelect = json.optBoolean("autoSelect", true)
                    writeActionResult(output, handler.onCreateChain(front, landing, name, autoSelect))
                }

                "/api/chains/delete" -> {
                    val id = json.optString("id", "").trim()
                    writeActionResult(output, handler.onDeleteChain(id))
                }

                "/api/import-url" -> {
                    val rawInputUrl = json.optString("url", "").trim()
                    val (resolvedUrl, extractedName) = unwrapClashUri(rawInputUrl)
                    if (!resolvedUrl.startsWith("http://", ignoreCase = true) &&
                        !resolvedUrl.startsWith("https://", ignoreCase = true)
                    ) {
                        writeJson(
                            output,
                            400,
                            JSONObject().put("ok", false).put("error", "请输入有效的 http:// 或 https:// 订阅链接")
                        )
                        return
                    }
                    val inputName = json.optString("name", "").trim()
                    val finalName = when {
                        inputName.isNotEmpty() -> inputName
                        !extractedName.isNullOrBlank() -> extractedName
                        else -> inferNameFromUrl(resolvedUrl)
                    }
                    val intervalMin = json.optLong("intervalMinutes", 0L).let {
                        if (it in 1..14) 15L else it.coerceAtLeast(0L)
                    }
                    val ageKey = json.optString("ageSecretKey", "").trim().ifEmpty { null }
                    val autoActivate = json.optBoolean("autoActivate", true)
                    val autoCommit = json.optBoolean("autoCommit", true)
                    val replaceUuid = json.optString("replaceUuid", "").trim().ifEmpty { null }

                    val result = handler.onImportUrl(
                        UrlSubmission(
                            name = finalName,
                            url = resolvedUrl,
                            intervalMinutes = intervalMin,
                            ageSecretKey = ageKey,
                            autoActivate = autoActivate,
                            autoCommit = autoCommit,
                            replaceUuid = replaceUuid,
                        )
                    )
                    writeActionResult(output, result)
                }

                "/api/import-file" -> {
                    val base64 = json.optString("contentBase64", "").trim()
                    if (base64.isEmpty()) {
                        writeJson(output, 400, JSONObject().put("ok", false).put("error", "未检测到配置文件内容"))
                        return
                    }
                    val decoded = try {
                        Base64.decode(base64, Base64.DEFAULT)
                    } catch (_: Exception) {
                        writeJson(output, 400, JSONObject().put("ok", false).put("error", "文件 Base64 解码失败"))
                        return
                    }
                    if (decoded.isEmpty()) {
                        writeJson(output, 400, JSONObject().put("ok", false).put("error", "上传的配置文件为空"))
                        return
                    }
                    val rawFileName = json.optString("fileName", "config.yaml").trim()
                        .ifEmpty { "config.yaml" }
                    val cleanFileName = sanitizeFileName(rawFileName)
                    val inputName = json.optString("name", "").trim()
                    val finalName = inputName.ifEmpty {
                        cleanFileName.substringBeforeLast('.').ifBlank { "TV Profile" }
                    }
                    val ageKey = json.optString("ageSecretKey", "").trim().ifEmpty { null }
                    val autoActivate = json.optBoolean("autoActivate", true)
                    val autoCommit = json.optBoolean("autoCommit", true)
                    val replaceUuid = json.optString("replaceUuid", "").trim().ifEmpty { null }

                    val result = handler.onImportFile(
                        FileSubmission(
                            name = finalName,
                            fileName = cleanFileName,
                            content = decoded,
                            ageSecretKey = ageKey,
                            autoActivate = autoActivate,
                            autoCommit = autoCommit,
                            replaceUuid = replaceUuid,
                        )
                    )
                    writeActionResult(output, result)
                }

                "/api/activate" -> {
                    val uuid = json.optString("uuid", "").trim()
                    if (uuid.isEmpty()) {
                        writeJson(output, 400, JSONObject().put("ok", false).put("error", "缺少配置 UUID"))
                        return
                    }
                    writeActionResult(output, handler.onActivateProfile(uuid))
                }

                else -> {
                    writeJson(output, 404, JSONObject().put("ok", false).put("error", "Not found"))
                }
            }
            return
        }

        writeJson(output, 404, JSONObject().put("ok", false).put("error", "Not found"))
    }

    private fun writeActionResult(output: OutputStream, result: ActionResult) {
        writeJson(
            output,
            if (result.ok) 200 else 400,
            JSONObject()
                .put("ok", result.ok)
                .put("message", result.message)
                .put("error", if (result.ok) "" else result.message)
                .put("profileName", result.profileName)
        )
    }

    private fun ProfileSummary.toJson(): JSONObject {
        return JSONObject().apply {
            put("uuid", uuid)
            put("name", name)
            put("type", type)
            put("source", source)
            put("active", active)
            put("intervalMinutes", intervalMinutes)
            put("hasAgeSecretKey", !ageSecretKey.isNullOrBlank())
            put("ageSecretKey", "")
        }
    }

    private fun unwrapClashUri(raw: String): Pair<String, String?> {
        val lower = raw.lowercase(Locale.US)
        if (lower.startsWith("clash://") || lower.startsWith("clashmeta://")) {
            return try {
                val uri = Uri.parse(raw)
                val innerUrl = uri.getQueryParameter("url")?.trim().orEmpty()
                val innerName = uri.getQueryParameter("name")?.trim()
                if (innerUrl.isNotEmpty()) innerUrl to innerName else raw to null
            } catch (_: Exception) {
                raw to null
            }
        }
        return raw to null
    }

    private fun inferNameFromUrl(url: String): String {
        return try {
            val uri = Uri.parse(url)
            val fragment = uri.fragment?.trim()
            if (!fragment.isNullOrEmpty()) return fragment
            val host = uri.host?.removePrefix("www.").orEmpty()
            if (host.isNotEmpty()) host else "TV Subscription"
        } catch (_: Exception) {
            "TV Subscription"
        }
    }

    private fun sanitizeFileName(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
        return cleaned.ifEmpty { "config.yaml" }
    }

    private fun readHeaderBytes(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream(512)
        var state = 0
        while (out.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) return if (out.size() == 0) null else out.toByteArray()
            out.write(b)
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) 4 else if (b == '\r'.code) 1 else 0
                else -> 0
            }
            if (state == 4) {
                val arr = out.toByteArray()
                return arr.copyOf(arr.size - 4)
            }
        }
        throw IllegalArgumentException("HTTP header too large")
    }

    private fun readRequestBody(input: InputStream, headers: Map<String, String>): ByteArray {
        val transferEncoding = headers["transfer-encoding"]?.lowercase(Locale.US).orEmpty()
        if (transferEncoding.contains("chunked")) {
            return readChunkedBody(input)
        }
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength <= 0) return ByteArray(0)
        if (contentLength > MAX_BODY_BYTES) {
            throw IllegalArgumentException("上传文件超过 32MB 限制")
        }
        val buffer = ByteArray(contentLength)
        var offset = 0
        while (offset < contentLength) {
            val read = input.read(buffer, offset, contentLength - offset)
            if (read == -1) throw EOFException("连接中断，未完整接收数据")
            offset += read
        }
        return buffer
    }

    private fun readChunkedBody(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val line = readAsciiLine(input)
            val chunkSize = line.substringBefore(';').trim().toIntOrNull(16)
                ?: throw IllegalArgumentException("Invalid chunk header")
            if (chunkSize == 0) {
                readAsciiLine(input)
                break
            }
            if (out.size() + chunkSize > MAX_BODY_BYTES) {
                throw IllegalArgumentException("上传文件超过 32MB 限制")
            }
            val buf = ByteArray(chunkSize)
            var readTotal = 0
            while (readTotal < chunkSize) {
                val r = input.read(buf, readTotal, chunkSize - readTotal)
                if (r == -1) throw EOFException("Unexpected EOF in chunk")
                readTotal += r
            }
            out.write(buf)
            readAsciiLine(input)
        }
        return out.toByteArray()
    }

    private fun readAsciiLine(input: InputStream): String {
        val sb = StringBuilder()
        while (sb.length < 256) {
            val b = input.read()
            if (b == -1) break
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun writeJson(output: OutputStream, status: Int, json: JSONObject) {
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        writeResponse(output, status, "application/json; charset=utf-8", bytes)
    }

    private fun writeResponse(output: OutputStream, status: Int, contentType: String, body: ByteArray) {
        val reason = when (status) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            else -> "Server Error"
        }
        val header = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Cache-Control: no-store, no-cache, must-revalidate\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(header.toByteArray(Charsets.UTF_8))
        if (body.isNotEmpty()) {
            output.write(body)
        }
        output.flush()
    }

    private fun isAuthorized(fullPath: String, headers: Map<String, String>): Boolean {
        val origin = headers["origin"]?.trim()
        if (!origin.isNullOrEmpty()) {
            val host = headers["host"]?.trim()?.lowercase(Locale.US)
            val originHost = runCatching {
                val u = java.net.URI(origin)
                val h = u.host?.lowercase(Locale.US) ?: ""
                if (u.port > 0) "$h:${u.port}" else h
            }.getOrDefault("")
            if (host.isNullOrEmpty() || originHost != host) return false
        }
        val queryToken = extractQueryToken(fullPath)
        val headerToken = headers["x-session-token"]?.trim().orEmpty()
        val candidate = headerToken.ifEmpty { queryToken }
        if (candidate.isEmpty()) return false
        return java.security.MessageDigest.isEqual(
            candidate.toByteArray(Charsets.UTF_8),
            sessionToken.toByteArray(Charsets.UTF_8)
        )
    }

    private fun extractQueryToken(fullPath: String): String {
        val query = fullPath.substringAfter('?', "")
        if (query.isEmpty()) return ""
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0 && pair.substring(0, eq) == "token") {
                return Uri.decode(pair.substring(eq + 1)).trim()
            }
        }
        return ""
    }

    companion object {
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 32 * 1024 * 1024

        private fun generateSessionToken(): String {
            val bytes = ByteArray(16)
            java.security.SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
