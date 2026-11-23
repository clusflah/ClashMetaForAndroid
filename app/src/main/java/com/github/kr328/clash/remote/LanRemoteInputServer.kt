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
    private val handler: RequestHandler,
) {
    enum class Mode(val wireName: String) {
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

    interface RequestHandler {
        fun onClientConnected()
        suspend fun queryState(): ServerState
        suspend fun onImportUrl(submission: UrlSubmission): ActionResult
        suspend fun onImportFile(submission: FileSubmission): ActionResult
        suspend fun onActivateProfile(uuid: String): ActionResult
    }

    data class ServerState(
        val deviceName: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
        val targetHint: String = "",
        val currentProfile: ProfileSummary? = null,
        val profiles: List<ProfileSummary> = emptyList(),
    )

    data class ActionResult(
        val ok: Boolean,
        val message: String,
        val profileName: String = "",
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    var boundPort: Int = -1
        private set

    fun start(): Int {
        if (serverSocket != null && boundPort > 0) return boundPort

        val candidatePorts = (19090..19099).toList() + listOf(0)
        var lastError: Exception? = null

        for (port in candidatePorts) {
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress("0.0.0.0", port))
                serverSocket = ss
                boundPort = ss.localPort
                break
            } catch (e: Exception) {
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
                        socket.soTimeout = 30_000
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
            writeResponse(output, 204, "text/plain; charset=utf-8", ByteArray(0))
            return
        }

        if (method == "GET" && (path == "/" || path == "/index.html")) {
            handler.onClientConnected()
            val htmlBytes = MOBILE_WEB_APP_HTML.toByteArray(Charsets.UTF_8)
            writeResponse(output, 200, "text/html; charset=utf-8", htmlBytes)
            return
        }

        if (method == "GET" && path == "/api/info") {
            handler.onClientConnected()
            val state = handler.queryState()
            val root = JSONObject().apply {
                put("ok", true)
                put("mode", mode.wireName)
                put("device", state.deviceName)
                put("targetHint", state.targetHint)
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

        if (method == "POST") {
            val bodyBytes = try {
                readRequestBody(input, headers)
            } catch (e: Exception) {
                writeJson(output, 400, JSONObject().put("ok", false).put("error", e.message ?: "Bad request body"))
                return
            }

            val json = try {
                JSONObject(String(bodyBytes, Charsets.UTF_8))
            } catch (e: Exception) {
                writeJson(output, 400, JSONObject().put("ok", false).put("error", "JSON 解析失败: ${e.message}"))
                return
            }

            when (path) {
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

                "/api/import-file" -> {
                    val base64 = json.optString("contentBase64", "").trim()
                    if (base64.isEmpty()) {
                        writeJson(output, 400, JSONObject().put("ok", false).put("error", "未检测到配置文件内容"))
                        return
                    }
                    val decoded = try {
                        Base64.decode(base64, Base64.DEFAULT)
                    } catch (e: Exception) {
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

                "/api/activate" -> {
                    val uuid = json.optString("uuid", "").trim()
                    if (uuid.isEmpty()) {
                        writeJson(output, 400, JSONObject().put("ok", false).put("error", "缺少配置 UUID"))
                        return
                    }
                    val result = handler.onActivateProfile(uuid)
                    writeJson(
                        output,
                        if (result.ok) 200 else 400,
                        JSONObject()
                            .put("ok", result.ok)
                            .put("message", result.message)
                            .put("error", if (result.ok) "" else result.message)
                    )
                }

                else -> {
                    writeJson(output, 404, JSONObject().put("ok", false).put("error", "Not found"))
                }
            }
            return
        }

        writeJson(output, 404, JSONObject().put("ok", false).put("error", "Not found"))
    }

    private fun ProfileSummary.toJson(): JSONObject {
        return JSONObject().apply {
            put("uuid", uuid)
            put("name", name)
            put("type", type)
            put("source", source)
            put("active", active)
            put("intervalMinutes", intervalMinutes)
            put("ageSecretKey", ageSecretKey ?: "")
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

    companion object {
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 32 * 1024 * 1024

        private const val MOBILE_WEB_APP_HTML = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<title>Clash Meta TV 手机端配置输入</title>
<style>
:root {
  --bg: #f4f6fb;
  --card: #ffffff;
  --text: #0f172a;
  --muted: #64748b;
  --border: #e2e8f0;
  --primary: #0284c7;
  --primary-hover: #0369a1;
  --success-bg: #dcfce7;
  --success-text: #166534;
  --err-bg: #fee2e2;
  --err-text: #991b1b;
  --input-bg: #f8fafc;
}
@media (prefers-color-scheme: dark) {
  :root {
    --bg: #0b1120;
    --card: #162032;
    --text: #f1f5f9;
    --muted: #94a3b8;
    --border: #26354d;
    --primary: #38bdf8;
    --primary-hover: #0ea5e9;
    --success-bg: #064e3b;
    --success-text: #a7f3d0;
    --err-bg: #7f1d1d;
    --err-text: #fecaca;
    --input-bg: #0f172a;
  }
}
* { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
body {
  margin: 0;
  padding: 16px 14px 40px;
  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "PingFang SC", "Microsoft YaHei", sans-serif;
  background: var(--bg);
  color: var(--text);
  line-height: 1.5;
}
.wrap { max-width: 540px; margin: 0 auto; }
.header {
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 16px;
  padding: 16px 18px;
  margin-bottom: 14px;
}
.header h1 { margin: 0; font-size: 19px; font-weight: 700; }
.badge-line { margin-top: 6px; font-size: 13px; color: var(--muted); display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.dot { width: 8px; height: 8px; border-radius: 50%; background: #22c55e; display: inline-block; }
.tabs {
  display: flex;
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 12px;
  padding: 4px;
  margin-bottom: 14px;
  gap: 4px;
}
.tab {
  flex: 1;
  border: none;
  background: transparent;
  color: var(--muted);
  font-size: 14px;
  font-weight: 600;
  padding: 10px 6px;
  border-radius: 9px;
  cursor: pointer;
}
.tab.active {
  background: var(--primary);
  color: #fff;
}
@media (prefers-color-scheme: dark) {
  .tab.active { color: #082f49; }
}
.card {
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 16px;
  padding: 18px;
  margin-bottom: 14px;
}
.field { margin-bottom: 14px; }
.field label { display: block; font-size: 13px; font-weight: 600; margin-bottom: 6px; }
.field input[type="text"],
.field input[type="url"],
.field input[type="number"],
.field select,
.field textarea {
  width: 100%;
  padding: 11px 12px;
  border-radius: 10px;
  border: 1px solid var(--border);
  background: var(--input-bg);
  color: var(--text);
  font-size: 15px;
  outline: none;
}
.field textarea { min-height: 130px; font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 13px; resize: vertical; }
.field input:focus, .field select:focus, .field textarea:focus { border-color: var(--primary); }
.hint { font-size: 12px; color: var(--muted); margin-top: 5px; }
.file-drop {
  border: 2px dashed var(--border);
  border-radius: 12px;
  padding: 20px 14px;
  text-align: center;
  background: var(--input-bg);
  cursor: pointer;
}
.file-drop strong { display: block; font-size: 15px; margin-bottom: 4px; color: var(--primary); }
.sub-mode { display: flex; gap: 8px; margin-bottom: 12px; }
.chip {
  padding: 6px 12px;
  border-radius: 999px;
  border: 1px solid var(--border);
  background: var(--input-bg);
  color: var(--muted);
  font-size: 13px;
  cursor: pointer;
}
.chip.active { border-color: var(--primary); color: var(--primary); font-weight: 600; }
.check-row { display: flex; align-items: center; gap: 8px; margin: 12px 0; font-size: 14px; cursor: pointer; }
.check-row input { width: 18px; height: 18px; }
.btn {
  width: 100%;
  border: none;
  border-radius: 12px;
  padding: 13px 16px;
  font-size: 16px;
  font-weight: 700;
  background: var(--primary);
  color: #fff;
  cursor: pointer;
}
@media (prefers-color-scheme: dark) {
  .btn { color: #082f49; }
}
.btn:disabled { opacity: 0.55; cursor: not-allowed; }
.alert {
  border-radius: 12px;
  padding: 12px 14px;
  margin-bottom: 14px;
  font-size: 14px;
  display: none;
  word-break: break-word;
}
.alert.ok { display: block; background: var(--success-bg); color: var(--success-text); }
.alert.err { display: block; background: var(--err-bg); color: var(--err-text); }
.prof-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 0;
  border-bottom: 1px solid var(--border);
  gap: 10px;
}
.prof-item:last-child { border-bottom: none; padding-bottom: 0; }
.prof-meta { min-width: 0; flex: 1; }
.prof-name { font-weight: 600; font-size: 15px; display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.tag { font-size: 11px; padding: 2px 7px; border-radius: 6px; border: 1px solid var(--border); color: var(--muted); }
.tag.act { background: var(--primary); color: #fff; border-color: var(--primary); }
@media (prefers-color-scheme: dark) { .tag.act { color: #082f49; } }
.prof-src { font-size: 12px; color: var(--muted); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; margin-top: 2px; }
.mini-btn {
  padding: 7px 12px;
  border-radius: 8px;
  border: 1px solid var(--border);
  background: var(--input-bg);
  color: var(--text);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}
.hidden { display: none !important; }
</style>
</head>
<body>
<div class="wrap">
  <div class="header">
    <h1 id="pageTitle">Clash Meta TV 手机端输入</h1>
    <div class="badge-line">
      <span class="dot"></span>
      <span id="deviceLabel">已连接电视端</span>
    </div>
  </div>

  <div id="statusBanner" class="alert"></div>

  <div id="tabsBar" class="tabs">
    <button type="button" class="tab active" data-tab="url" onclick="switchTab('url')">订阅地址</button>
    <button type="button" class="tab" data-tab="file" onclick="switchTab('file')">配置文件</button>
    <button type="button" class="tab" data-tab="list" id="tabListBtn" onclick="switchTab('list')">已有配置</button>
  </div>

  <!-- 订阅地址面板 -->
  <div id="panelUrl" class="card">
    <div class="field" id="urlReplaceWrap">
      <label for="urlReplaceSelect">导入方式</label>
      <select id="urlReplaceSelect" onchange="onUrlReplaceChange()">
        <option value="">➕ 新建订阅配置</option>
      </select>
    </div>

    <div class="field">
      <label for="urlInput">订阅地址（支持 http/https 或 clash:// 一键导入链接）</label>
      <textarea id="urlInput" rows="3" placeholder="长按此处粘贴 https://... 订阅链接" oninput="onUrlInputChanged()"></textarea>
      <div class="hint">支持直接粘贴机场订阅 URL 或 clash://install-config?url=... 链接，自动提取地址与名称。</div>
    </div>

    <div class="field">
      <label for="urlName">配置名称（可选，留空自动识别）</label>
      <input type="text" id="urlName" placeholder="例如：主力机场订阅">
    </div>

    <div class="field">
      <label for="urlInterval">自动更新间隔（分钟，0 为不自动更新）</label>
      <select id="urlIntervalPreset" onchange="applyIntervalPreset()">
        <option value="1440">每 24 小时（1440 分钟）</option>
        <option value="720">每 12 小时（720 分钟）</option>
        <option value="360">每 6 小时（360 分钟）</option>
        <option value="60">每 1 小时（60 分钟）</option>
        <option value="0">关闭自动更新</option>
        <option value="custom">自定义分钟数…</option>
      </select>
      <input type="number" id="urlIntervalCustom" class="hidden" style="margin-top:8px" min="15" placeholder="至少 15 分钟">
    </div>

    <div class="field">
      <label for="urlAgeKey">Age 解密密钥（可选，无加密请留空）</label>
      <input type="text" id="urlAgeKey" placeholder="AGE-SECRET-KEY-1...">
    </div>

    <label class="check-row" id="urlAutoActivateRow">
      <input type="checkbox" id="urlAutoActivate" checked>
      <span>导入验证成功后立即在电视端设为激活配置</span>
    </label>

    <label class="check-row hidden" id="urlAutoCommitRow">
      <input type="checkbox" id="urlAutoCommit" checked>
      <span>填入后立即在电视端保存并拉取验证</span>
    </label>

    <button type="button" class="btn" id="btnSubmitUrl" onclick="submitUrl()">推送订阅到电视</button>
  </div>

  <!-- 配置文件面板 -->
  <div id="panelFile" class="card hidden">
    <div class="sub-mode">
      <button type="button" class="chip active" id="chipUpload" onclick="setFileSubMode('upload')">选择本地文件</button>
      <button type="button" class="chip" id="chipPaste" onclick="setFileSubMode('paste')">粘贴 YAML 文本</button>
    </div>

    <div class="field" id="fileReplaceWrap">
      <label for="fileReplaceSelect">导入目标</label>
      <select id="fileReplaceSelect" onchange="onFileReplaceChange()">
        <option value="">➕ 新建本地文件配置</option>
      </select>
    </div>

    <div id="uploadBoxWrap" class="field">
      <input type="file" id="fileInput" class="hidden" accept=".yaml,.yml,.txt,.conf,.json,*/*" onchange="onFileChosen()">
      <div class="file-drop" onclick="document.getElementById('fileInput').click()">
        <strong id="chosenFileTitle">点击选择手机上的 YAML 配置文件</strong>
        <span class="hint" id="chosenFileMeta">支持 .yaml / .yml / 规则提供者文件（最大 32MB）</span>
      </div>
    </div>

    <div id="pasteBoxWrap" class="field hidden">
      <label for="yamlTextarea">直接粘贴 Clash Meta YAML 配置全文</label>
      <textarea id="yamlTextarea" rows="8" placeholder="mixed-port: 7890&#10;proxies:&#10;  - ..."></textarea>
    </div>

    <div class="field" id="fileNameWrap">
      <label for="fileProfileName">配置显示名称（可选）</label>
      <input type="text" id="fileProfileName" placeholder="留空默认使用文件名">
    </div>

    <div class="field hidden" id="docFileNameWrap">
      <label for="docTargetName">保存文件名</label>
      <input type="text" id="docTargetName" placeholder="config.yaml">
    </div>

    <label class="check-row" id="fileAutoActivateRow">
      <input type="checkbox" id="fileAutoActivate" checked>
      <span>上传验证成功后立即在电视端设为激活配置</span>
    </label>

    <label class="check-row hidden" id="fileAutoCommitRow">
      <input type="checkbox" id="fileAutoCommit" checked>
      <span>上传后立即在电视端保存并验证</span>
    </label>

    <button type="button" class="btn" id="btnSubmitFile" onclick="submitFile()">上传配置文件到电视</button>
  </div>

  <!-- 已有配置列表面板 -->
  <div id="panelList" class="card hidden">
    <div id="profilesContainer">正在加载电视端已有配置…</div>
  </div>
</div>

<script>
let serverMode = 'profile';
let fileSubMode = 'upload';
let cachedProfiles = [];

function showBanner(msg, isOk) {
  const el = document.getElementById('statusBanner');
  el.className = 'alert ' + (isOk ? 'ok' : 'err');
  el.textContent = msg;
  window.scrollTo({ top: 0, behavior: 'smooth' });
}

function clearBanner() {
  const el = document.getElementById('statusBanner');
  el.className = 'alert';
  el.textContent = '';
}

function switchTab(tab) {
  clearBanner();
  document.querySelectorAll('.tab').forEach(b => {
    b.classList.toggle('active', b.dataset.tab === tab);
  });
  document.getElementById('panelUrl').classList.toggle('hidden', tab !== 'url');
  document.getElementById('panelFile').classList.toggle('hidden', tab !== 'file');
  document.getElementById('panelList').classList.toggle('hidden', tab !== 'list');
}

function setFileSubMode(m) {
  fileSubMode = m;
  document.getElementById('chipUpload').classList.toggle('active', m === 'upload');
  document.getElementById('chipPaste').classList.toggle('active', m === 'paste');
  document.getElementById('uploadBoxWrap').classList.toggle('hidden', m !== 'upload');
  document.getElementById('pasteBoxWrap').classList.toggle('hidden', m !== 'paste');
}

function applyIntervalPreset() {
  const sel = document.getElementById('urlIntervalPreset').value;
  document.getElementById('urlIntervalCustom').classList.toggle('hidden', sel !== 'custom');
}

function getIntervalMinutes() {
  const sel = document.getElementById('urlIntervalPreset').value;
  if (sel === 'custom') {
    const v = parseInt(document.getElementById('urlIntervalCustom').value || '0', 10);
    return isNaN(v) ? 0 : v;
  }
  return parseInt(sel, 10) || 0;
}

function setIntervalUI(mins) {
  const presets = ['0', '60', '360', '720', '1440'];
  const s = String(mins || 0);
  if (presets.includes(s)) {
    document.getElementById('urlIntervalPreset').value = s;
    document.getElementById('urlIntervalCustom').classList.add('hidden');
  } else {
    document.getElementById('urlIntervalPreset').value = 'custom';
    document.getElementById('urlIntervalCustom').value = s;
    document.getElementById('urlIntervalCustom').classList.remove('hidden');
  }
}

function onUrlInputChanged() {
  const raw = document.getElementById('urlInput').value.trim();
  if (/^clash(meta)?:\/\//i.test(raw)) {
    try {
      const qIndex = raw.indexOf('?');
      if (qIndex > 0) {
        const params = new URLSearchParams(raw.substring(qIndex + 1));
        const innerUrl = params.get('url');
        const innerName = params.get('name');
        if (innerUrl) document.getElementById('urlInput').value = innerUrl;
        if (innerName && !document.getElementById('urlName').value.trim()) {
          document.getElementById('urlName').value = innerName;
        }
      }
    } catch (_) {}
  }
}

function onUrlReplaceChange() {
  const uuid = document.getElementById('urlReplaceSelect').value;
  const found = cachedProfiles.find(p => p.uuid === uuid);
  if (found) {
    document.getElementById('urlName').value = found.name || '';
    document.getElementById('urlInput').value = found.source || '';
    setIntervalUI(found.intervalMinutes || 0);
    document.getElementById('urlAgeKey').value = found.ageSecretKey || '';
  }
}

function onFileReplaceChange() {
  const uuid = document.getElementById('fileReplaceSelect').value;
  const found = cachedProfiles.find(p => p.uuid === uuid);
  if (found && !document.getElementById('fileProfileName').value.trim()) {
    document.getElementById('fileProfileName').value = found.name || '';
  }
}

function onFileChosen() {
  const input = document.getElementById('fileInput');
  const file = input.files && input.files[0];
  if (!file) return;
  document.getElementById('chosenFileTitle').textContent = '已选择：' + file.name;
  document.getElementById('chosenFileMeta').textContent = (file.size / 1024).toFixed(1) + ' KB · 点击可重新选择';
  if (!document.getElementById('fileProfileName').value.trim()) {
    const base = file.name.replace(/\.[^.]+$/, '');
    document.getElementById('fileProfileName').value = base;
  }
  if (!document.getElementById('docTargetName').value.trim()) {
    document.getElementById('docTargetName').value = file.name;
  }
}

function blobToBase64(blob) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => {
      const res = String(reader.result || '');
      const comma = res.indexOf(',');
      resolve(comma >= 0 ? res.substring(comma + 1) : res);
    };
    reader.onerror = () => reject(new Error('读取文件失败'));
    reader.readAsDataURL(blob);
  });
}

async function submitUrl() {
  clearBanner();
  const url = document.getElementById('urlInput').value.trim();
  if (!url) {
    showBanner('请先粘贴或输入订阅地址', false);
    return;
  }
  const btn = document.getElementById('btnSubmitUrl');
  const origText = btn.textContent;
  btn.disabled = true;
  btn.textContent = '电视端正在拉取并验证配置，请稍候…';
  try {
    const payload = {
      name: document.getElementById('urlName').value.trim(),
      url: url,
      intervalMinutes: getIntervalMinutes(),
      ageSecretKey: document.getElementById('urlAgeKey').value.trim(),
      autoActivate: document.getElementById('urlAutoActivate').checked,
      autoCommit: document.getElementById('urlAutoCommit').checked,
      replaceUuid: document.getElementById('urlReplaceSelect').value
    };
    const resp = await fetch('/api/import-url', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });
    const data = await resp.json();
    if (!resp.ok || !data.ok) {
      showBanner((data.error || '导入失败') + '（提示：若电视尚未联网翻墙导致拉取订阅超时，可先在手机下载订阅文件后切换到顶部【配置文件】标签直接上传）', false);
    } else {
      showBanner('✅ ' + (data.message || '订阅已推送到电视！'), true);
      await loadInfo();
    }
  } catch (e) {
    showBanner('网络请求失败：' + e.message, false);
  } finally {
    btn.disabled = false;
    btn.textContent = origText;
  }
}

async function submitFile() {
  clearBanner();
  let blob = null;
  let fileName = 'config.yaml';

  if (fileSubMode === 'upload') {
    const input = document.getElementById('fileInput');
    const file = input.files && input.files[0];
    if (!file) {
      showBanner('请先点击选择要上传的配置文件', false);
      return;
    }
    blob = file;
    fileName = file.name || 'config.yaml';
  } else {
    const text = document.getElementById('yamlTextarea').value;
    if (!text.trim()) {
      showBanner('请先粘贴 YAML 配置内容', false);
      return;
    }
    blob = new Blob([text], { type: 'text/yaml;charset=utf-8' });
    fileName = 'config.yaml';
  }

  if (serverMode === 'document') {
    const customDoc = document.getElementById('docTargetName').value.trim();
    if (customDoc) fileName = customDoc;
  }

  const btn = document.getElementById('btnSubmitFile');
  const origText = btn.textContent;
  btn.disabled = true;
  btn.textContent = '正在上传并在电视端验证配置…';
  try {
    const base64 = await blobToBase64(blob);
    const payload = {
      name: document.getElementById('fileProfileName').value.trim(),
      fileName: fileName,
      contentBase64: base64,
      ageSecretKey: '',
      autoActivate: document.getElementById('fileAutoActivate').checked,
      autoCommit: document.getElementById('fileAutoCommit').checked,
      replaceUuid: document.getElementById('fileReplaceSelect').value
    };
    const resp = await fetch('/api/import-file', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });
    const data = await resp.json();
    if (!resp.ok || !data.ok) {
      showBanner(data.error || '文件导入失败', false);
    } else {
      showBanner('✅ ' + (data.message || '配置文件已导入电视！'), true);
      await loadInfo();
    }
  } catch (e) {
    showBanner('上传失败：' + e.message, false);
  } finally {
    btn.disabled = false;
    btn.textContent = origText;
  }
}

async function activateProfile(uuid) {
  clearBanner();
  try {
    const resp = await fetch('/api/activate', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ uuid })
    });
    const data = await resp.json();
    if (!resp.ok || !data.ok) {
      showBanner(data.error || '切换失败', false);
    } else {
      showBanner('✅ ' + (data.message || '已切换激活配置'), true);
      await loadInfo();
    }
  } catch (e) {
    showBanner('请求失败：' + e.message, false);
  }
}

function renderProfiles(list) {
  const box = document.getElementById('profilesContainer');
  if (!list || list.length === 0) {
    box.innerHTML = '<div class="hint" style="text-align:center;padding:16px 0">电视端暂无已保存的配置，请在【订阅地址】或【配置文件】标签页添加。</div>';
    return;
  }
  box.innerHTML = '';
  list.forEach(p => {
    const row = document.createElement('div');
    row.className = 'prof-item';
    const meta = document.createElement('div');
    meta.className = 'prof-meta';
    const nameLine = document.createElement('div');
    nameLine.className = 'prof-name';
    nameLine.textContent = p.name;

    const tTag = document.createElement('span');
    tTag.className = 'tag';
    tTag.textContent = p.type;
    nameLine.appendChild(tTag);

    if (p.active) {
      const aTag = document.createElement('span');
      aTag.className = 'tag act';
      aTag.textContent = '当前使用';
      nameLine.appendChild(aTag);
    }
    meta.appendChild(nameLine);

    if (p.source) {
      const src = document.createElement('div');
      src.className = 'prof-src';
      src.textContent = p.source;
      meta.appendChild(src);
    }
    row.appendChild(meta);

    if (!p.active) {
      const btn = document.createElement('button');
      btn.className = 'mini-btn';
      btn.textContent = '启用';
      btn.onclick = () => activateProfile(p.uuid);
      row.appendChild(btn);
    }
    box.appendChild(row);
  });
}

async function loadInfo() {
  try {
    const resp = await fetch('/api/info');
    const info = await resp.json();
    if (!info.ok) return;
    serverMode = info.mode || 'profile';
    document.getElementById('deviceLabel').textContent = '已连接：' + (info.device || 'Android TV');
    cachedProfiles = info.profiles || [];

    const urlSel = document.getElementById('urlReplaceSelect');
    urlSel.innerHTML = '<option value="">➕ 新建订阅配置</option>';
    cachedProfiles.filter(p => p.type === 'Url').forEach(p => {
      const opt = document.createElement('option');
      opt.value = p.uuid;
      opt.textContent = '🔄 覆盖更新：' + p.name;
      urlSel.appendChild(opt);
    });

    const fileSel = document.getElementById('fileReplaceSelect');
    fileSel.innerHTML = '<option value="">➕ 新建本地文件配置</option>';
    cachedProfiles.filter(p => p.type === 'File').forEach(p => {
      const opt = document.createElement('option');
      opt.value = p.uuid;
      opt.textContent = '🔄 覆盖更新：' + p.name;
      fileSel.appendChild(opt);
    });

    renderProfiles(cachedProfiles);

    if (serverMode === 'document') {
      document.getElementById('tabsBar').classList.add('hidden');
      switchTab('file');
      document.getElementById('fileReplaceWrap').classList.add('hidden');
      document.getElementById('fileNameWrap').classList.add('hidden');
      document.getElementById('fileAutoActivateRow').classList.add('hidden');
      document.getElementById('docFileNameWrap').classList.remove('hidden');
      if (info.targetHint) {
        document.getElementById('docTargetName').value = info.targetHint;
      }
      document.getElementById('pageTitle').textContent = '上传文件到电视配置目录';
    } else if (serverMode === 'properties' && info.currentProfile) {
      const cur = info.currentProfile;
      document.getElementById('tabListBtn').classList.add('hidden');
      document.getElementById('urlReplaceWrap').classList.add('hidden');
      document.getElementById('fileReplaceWrap').classList.add('hidden');
      document.getElementById('urlAutoActivateRow').classList.add('hidden');
      document.getElementById('fileAutoActivateRow').classList.add('hidden');
      document.getElementById('urlAutoCommitRow').classList.remove('hidden');
      document.getElementById('fileAutoCommitRow').classList.remove('hidden');
      document.getElementById('urlName').value = cur.name || '';
      document.getElementById('fileProfileName').value = cur.name || '';
      document.getElementById('urlInput').value = cur.source || '';
      setIntervalUI(cur.intervalMinutes || 0);
      document.getElementById('urlAgeKey').value = cur.ageSecretKey || '';
      if (cur.type === 'File') {
        switchTab('file');
      } else {
        switchTab('url');
      }
    }
  } catch (_) {}
}

loadInfo();
</script>
</body>
</html>"""
    }
}
