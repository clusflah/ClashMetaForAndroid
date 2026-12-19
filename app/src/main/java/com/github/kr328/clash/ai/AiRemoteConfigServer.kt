package com.github.kr328.clash.ai

import android.os.Build
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.ui.HudRemoteInputDialog
import com.github.kr328.clash.util.NetworkIpUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.Locale
import kotlin.coroutines.resume

object AiRemoteConfigController {

    suspend fun showQrConfigDialog(
        activity: AppCompatActivity,
        onSaved: (AiConfig) -> Unit = {},
    ) {
        val uiStore = UiStore(activity)
        var dialogRef: HudRemoteInputDialog? = null

        val server = AiRemoteConfigServer(
            onClientConnected = {
                dialogRef?.updateStatus(activity.getString(DesignR.string.opt_ai_qr_connected))
            },
            queryCurrent = { AiConfig.fromStore(uiStore) },
            querySavedProviders = { AiConfig.loadAllProviderProfiles(uiStore) },
            adbGrantShellCmd = SystemPrivilegeManager.buildLanAdbGrantCommands(activity),
            adbSingleLineCmd = SystemPrivilegeManager.buildSingleShellGrantLine(activity.packageName),
            hasPermanentPriv = SystemPrivilegeManager.inspect(activity).hasAllPermanent,
            onFetchModels = { draft, keepExistingKey ->
                val slot = AiConfig.resolveProviderKey(draft.baseUrl)
                val savedProfile = AiConfig.loadAllProviderProfiles(uiStore)[slot]
                val canReuseKey = keepExistingKey &&
                    draft.apiKey.isBlank() &&
                    savedProfile != null &&
                    AiConfig.sameEndpointHost(draft.baseUrl, savedProfile.baseUrl)
                val effKey = if (canReuseKey) savedProfile!!.apiKey else draft.apiKey
                val finalCfg = draft.copy(apiKey = effKey.trim())
                AiApiClient.fetchModels(activity, finalCfg).fold(
                    onSuccess = { list ->
                        JSONObject().put("ok", true).put("models", JSONArray(list))
                    },
                    onFailure = { err ->
                        JSONObject().put("ok", false).put("error", err.message ?: err.toString())
                    }
                )
            },
            onSubmit = { submitted, keepExistingKey, testFirst ->
                val targetSlot = AiConfig.resolveProviderKey(submitted.baseUrl)
                val savedForSlot = AiConfig.loadAllProviderProfiles(uiStore)[targetSlot]
                val canReuseKey = keepExistingKey &&
                    submitted.apiKey.isBlank() &&
                    savedForSlot != null &&
                    AiConfig.sameEndpointHost(submitted.baseUrl, savedForSlot.baseUrl)
                val effectiveKey = if (canReuseKey) {
                    savedForSlot!!.apiKey
                } else {
                    submitted.apiKey
                }
                val finalCfg = submitted.copy(apiKey = effectiveKey.trim())
                if (!finalCfg.isConfigured) {
                    return@AiRemoteConfigServer JSONObject()
                        .put("ok", false)
                        .put("error", activity.getString(DesignR.string.opt_ai_error_missing_cfg))
                }

                var testSummary = ""
                if (testFirst) {
                    dialogRef?.updateStatus(activity.getString(DesignR.string.opt_ai_test_running))
                    val testRes = AiApiClient.testConnection(activity, finalCfg)
                    if (testRes.isFailure) {
                        val errMsg = testRes.exceptionOrNull()?.message ?: "Connection error"
                        dialogRef?.updateStatus(
                            activity.getString(DesignR.string.opt_ai_test_fail, errMsg),
                            highlightError = true
                        )
                        return@AiRemoteConfigServer JSONObject()
                            .put("ok", false)
                            .put("error", errMsg)
                    }
                    val okInfo = testRes.getOrThrow()
                    val routeLabel = activity.getString(
                        if (okInfo.usedDirectRoute) DesignR.string.opt_ai_route_used_direct
                        else DesignR.string.opt_ai_route_used_proxy
                    )
                    testSummary = "${okInfo.latencyMs}ms · $routeLabel · ${okInfo.replyPreview}"
                }

                withContext(Dispatchers.Main) {
                    AiConfig.saveToStore(uiStore, finalCfg)
                    onSaved(finalCfg)
                }

                val savedMsg = activity.getString(DesignR.string.opt_ai_qr_saved, finalCfg.model)
                dialogRef?.updateStatus(
                    if (testSummary.isNotBlank()) "$savedMsg ($testSummary)" else savedMsg,
                    highlightSuccess = true
                )
                CoroutineScope(Dispatchers.Main).launch {
                    delay(750L)
                    dialogRef?.dismiss()
                }

                JSONObject()
                    .put("ok", true)
                    .put("message", if (testSummary.isNotBlank()) "$savedMsg · $testSummary" else savedMsg)
            }
        )

        val port = try {
            server.start()
        } catch (e: Exception) {
            Toast.makeText(
                activity,
                activity.getString(DesignR.string.remote_input_server_error, e.message ?: e.toString()),
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val ips = NetworkIpUtils.listLanIpv4Addresses()
        try {
            suspendCancellableCoroutine<Unit> { cont ->
                val dialog = HudRemoteInputDialog(
                    context = activity,
                    titleText = activity.getString(DesignR.string.opt_ai_qr_dialog_title),
                    subtitleText = activity.getString(DesignR.string.opt_ai_qr_dialog_desc),
                    onRefreshIpRequested = { NetworkIpUtils.listLanIpv4Addresses() },
                    onDismissed = {
                        server.stop()
                        if (cont.isActive) cont.resume(Unit)
                    }
                )
                dialogRef = dialog
                cont.invokeOnCancellation {
                    server.stop()
                    dialog.dismiss()
                }
                CoroutineScope(Dispatchers.Main).launch {
                    dialog.show(
                        port = port,
                        ips = ips,
                        initialStatus = activity.getString(DesignR.string.opt_ai_qr_waiting),
                        authToken = server.sessionToken,
                    )
                }
            }
        } finally {
            server.stop()
        }
    }
}

private class AiRemoteConfigServer(
    private val onClientConnected: () -> Unit,
    private val queryCurrent: () -> AiConfig,
    private val querySavedProviders: () -> Map<String, AiProviderSavedProfile>,
    private val adbGrantShellCmd: String,
    private val adbSingleLineCmd: String,
    private val hasPermanentPriv: Boolean,
    private val onFetchModels: suspend (config: AiConfig, keepExistingKey: Boolean) -> JSONObject,
    private val onSubmit: suspend (config: AiConfig, keepExistingKey: Boolean, testFirst: Boolean) -> JSONObject,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    val sessionToken: String = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }

    fun start(): Int {
        val candidatePorts = (19100..19109).toList() + listOf(0)
        var lastErr: Exception? = null
        for (port in candidatePorts) {
            val ss = ServerSocket()
            try {
                ss.reuseAddress = true
                ss.bind(InetSocketAddress("0.0.0.0", port))
                serverSocket = ss
                break
            } catch (e: Exception) {
                runCatching { ss.close() }
                lastErr = e
            }
        }
        val ss = serverSocket ?: throw (lastErr ?: IllegalStateException("Cannot bind LAN port"))

        acceptJob = scope.launch {
            while (isActive && !ss.isClosed) {
                val socket = try {
                    ss.accept()
                } catch (_: Exception) {
                    break
                }
                launch {
                    socket.use { client ->
                        client.soTimeout = 65_000
                        runCatching {
                            handleClient(
                                BufferedInputStream(client.getInputStream()),
                                client.getOutputStream()
                            )
                        }
                    }
                }
            }
        }
        return ss.localPort
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptJob?.cancel()
        scope.cancel()
    }

    private suspend fun handleClient(input: BufferedInputStream, output: OutputStream) {
        val headerBytes = readHeaders(input) ?: return
        val lines = String(headerBytes, Charsets.UTF_8).split("\r\n")
        if (lines.isEmpty()) return
        val parts = lines[0].split(' ')
        if (parts.size < 2) return
        val method = parts[0].uppercase(Locale.US)
        val fullPath = parts[1]
        val path = fullPath.substringBefore('?')

        val headers = HashMap<String, String>()
        for (i in 1 until lines.size) {
            val idx = lines[i].indexOf(':')
            if (idx > 0) {
                headers[lines[i].substring(0, idx).trim().lowercase(Locale.US)] =
                    lines[i].substring(idx + 1).trim()
            }
        }

        if (method == "GET" && path == "/favicon.ico") {
            writeHttp(output, 204, "text/plain; charset=utf-8", ByteArray(0))
            return
        }

        if (!isAuthorized(fullPath, headers)) {
            writeHttp(output, 403, "application/json; charset=utf-8", """{"ok":false,"error":"Unauthorized"}""".toByteArray(Charsets.UTF_8))
            return
        }

        if (method == "GET" && (path == "/" || path == "/index.html")) {
            onClientConnected()
            writeHttp(output, 200, "text/html; charset=utf-8", MOBILE_HTML.toByteArray(Charsets.UTF_8))
            return
        }

        if (method == "GET" && path == "/api/state") {
            onClientConnected()
            val cfg = queryCurrent()
            val savedMap = querySavedProviders()
            val providersJson = JSONObject()
            for ((slot, p) in savedMap) {
                providersJson.put(
                    slot,
                    JSONObject()
                        .put("baseUrl", p.baseUrl)
                        .put("model", p.model)
                        .put("routeMode", p.routeMode)
                        .put("hasKey", p.apiKey.isNotBlank())
                )
            }
            val lanHint = NetworkIpUtils.listLanIpv4Addresses().firstOrNull()
                ?.substringBeforeLast('.', "192.168.1")
                ?.let { "http://$it.100:11434/v1" }
                ?: "http://192.168.1.100:11434/v1"
            val json = JSONObject()
                .put("ok", true)
                .put("device", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                .put("baseUrl", cfg.baseUrl)
                .put("activeSlot", AiConfig.resolveProviderKey(cfg.baseUrl))
                .put("hasKey", cfg.apiKey.isNotBlank())
                .put("model", cfg.model)
                .put("routeMode", cfg.routeMode)
                .put("sanitizeStrict", cfg.sanitizeStrict)
                .put("enableTools", cfg.enableTools)
                .put("ollamaHintUrl", lanHint)
                .put("savedProviders", providersJson)
                .put("hasPermanentPriv", hasPermanentPriv)
                .put("adbSingleLineCmd", adbSingleLineCmd)
                .put("adbGrantShellCmd", adbGrantShellCmd)
            writeHttp(output, 200, "application/json; charset=utf-8", json.toString().toByteArray(Charsets.UTF_8))
            return
        }

        if (method == "POST" && path == "/api/models") {
            val len = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 65536) ?: 0
            val bodyBuf = ByteArray(len)
            var offset = 0
            while (offset < len) {
                val r = input.read(bodyBuf, offset, len - offset)
                if (r <= 0) break
                offset += r
            }
            val payload = runCatching {
                JSONObject(String(bodyBuf, 0, offset, Charsets.UTF_8))
            }.getOrElse {
                val err = JSONObject().put("ok", false).put("error", "Invalid JSON")
                writeHttp(output, 400, "application/json; charset=utf-8", err.toString().toByteArray(Charsets.UTF_8))
                return
            }
            val cfg = AiConfig(
                baseUrl = payload.optString("baseUrl", "").trim(),
                apiKey = payload.optString("apiKey", "").trim(),
                model = "",
                routeMode = payload.optString("routeMode", AiConfig.ROUTE_AUTO).trim(),
            )
            val keepExistingKey = payload.optBoolean("keepExistingKey", true)
            val res = onFetchModels(cfg, keepExistingKey)
            val code = if (res.optBoolean("ok", false)) 200 else 400
            writeHttp(output, code, "application/json; charset=utf-8", res.toString().toByteArray(Charsets.UTF_8))
            return
        }

        if (method == "POST" && path == "/api/save") {
            val len = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 65536) ?: 0
            val bodyBuf = ByteArray(len)
            var offset = 0
            while (offset < len) {
                val r = input.read(bodyBuf, offset, len - offset)
                if (r <= 0) break
                offset += r
            }
            val payload = runCatching {
                JSONObject(String(bodyBuf, 0, offset, Charsets.UTF_8))
            }.getOrElse {
                val err = JSONObject().put("ok", false).put("error", "Invalid JSON")
                writeHttp(output, 400, "application/json; charset=utf-8", err.toString().toByteArray(Charsets.UTF_8))
                return
            }

            val cfg = AiConfig(
                baseUrl = payload.optString("baseUrl", "").trim(),
                apiKey = payload.optString("apiKey", "").trim(),
                model = payload.optString("model", "").trim(),
                routeMode = payload.optString("routeMode", AiConfig.ROUTE_AUTO).trim(),
                sanitizeStrict = payload.optBoolean("sanitizeStrict", true),
                enableTools = payload.optBoolean("enableTools", true),
            )
            val keepExistingKey = payload.optBoolean("keepExistingKey", true)
            val testFirst = payload.optBoolean("testFirst", true)
            val result = onSubmit(cfg, keepExistingKey, testFirst)
            val code = if (result.optBoolean("ok", false)) 200 else 400
            writeHttp(output, code, "application/json; charset=utf-8", result.toString().toByteArray(Charsets.UTF_8))
            return
        }

        writeHttp(output, 404, "text/plain; charset=utf-8", "Not Found".toByteArray(Charsets.UTF_8))
    }

    private fun readHeaders(input: BufferedInputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        var matched = 0
        val seq = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        while (out.size() < 16_384) {
            val b = input.read()
            if (b == -1) return null
            out.write(b)
            if (b.toByte() == seq[matched]) {
                matched++
                if (matched == 4) return out.toByteArray()
            } else {
                matched = if (b.toByte() == seq[0]) 1 else 0
            }
        }
        return null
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
        val query = fullPath.substringAfter('?', "")
        var queryToken = ""
        if (query.isNotEmpty()) {
            for (pair in query.split('&')) {
                val eq = pair.indexOf('=')
                if (eq > 0 && pair.substring(0, eq) == "token") {
                    queryToken = android.net.Uri.decode(pair.substring(eq + 1)).trim()
                    break
                }
            }
        }
        val candidate = headers["x-session-token"]?.trim().orEmpty().ifEmpty { queryToken }
        if (candidate.isEmpty()) return false
        return java.security.MessageDigest.isEqual(
            candidate.toByteArray(Charsets.UTF_8),
            sessionToken.toByteArray(Charsets.UTF_8)
        )
    }

    private fun writeHttp(output: OutputStream, code: Int, contentType: String, body: ByteArray) {
        val statusText = when (code) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            403 -> "Forbidden"
            else -> "Not Found"
        }
        val header = buildString {
            append("HTTP/1.1 $code $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.UTF_8))
        output.write(body)
        output.flush()
    }

    companion object {
        private const val MOBILE_HTML = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<title>CMFA-TV · AI 诊断接口配置</title>
<style>
:root{--bg:#080b12;--card:#121927;--rec:#0a0f1a;--txt:#eff4fb;--sub:#94a3b8;--bd:#223049;--cy:#00e5ff;--ok:#10b981;--err:#f43f5e}
@media(prefers-color-scheme:light){:root{--bg:#eef2f7;--card:#ffffff;--rec:#f8fafc;--txt:#0f172a;--sub:#64748b;--bd:#cbd5e1;--cy:#0284c7;--ok:#059669;--err:#e11d48}}
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
body{margin:0;padding:16px 14px 40px;font-family:-apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif;background:var(--bg);color:var(--txt)}
.wrap{max-width:520px;margin:0 auto}
.card{background:var(--card);border:1px solid var(--bd);border-radius:16px;padding:16px;margin-bottom:12px}
h1{font-size:18px;margin:0 0 4px}
.sub{font-size:12.5px;color:var(--sub);margin:0}
.lbl{display:block;font-size:12.5px;font-weight:600;margin:12px 0 6px;color:var(--sub)}
input[type=text],input[type=password],select{width:100%;padding:11px 12px;border-radius:11px;border:1px solid var(--bd);background:var(--rec);color:var(--txt);font-size:14px;outline:none}
input:focus,select:focus{border-color:var(--cy)}
.chips{display:flex;flex-wrap:wrap;gap:7px;margin-top:8px}
.chip{padding:7px 11px;border-radius:9px;border:1px solid var(--bd);background:var(--rec);color:var(--txt);font-size:12.5px;font-weight:600;cursor:pointer}
.chip:active{opacity:.75}
.row{display:flex;gap:8px;margin-top:14px}
.btn{flex:1;padding:12px 10px;border-radius:12px;border:1px solid var(--bd);font-size:14px;font-weight:700;cursor:pointer}
.btn-pri{background:var(--cy);color:#031720;border-color:var(--cy)}
@media(prefers-color-scheme:light){.btn-pri{color:#fff}}
.btn-sec{background:var(--rec);color:var(--txt)}
.btn:disabled{opacity:.5}
.msg{margin-top:12px;padding:11px 12px;border-radius:11px;font-size:13px;display:none;word-break:break-word}
.msg.ok{display:block;background:rgba(16,185,129,.15);border:1px solid var(--ok);color:var(--ok)}
.msg.err{display:block;background:rgba(244,63,94,.15);border:1px solid var(--err);color:var(--err)}
.chk{display:flex;align-items:center;gap:8px;margin-top:12px;font-size:13px}
</style>
</head>
<body>
<div class="wrap">
  <div class="card">
    <h1>AI 智能诊断接口配置</h1>
    <p class="sub" id="devLine">正在连接电视端…</p>
  </div>
  <div class="card">
    <div class="lbl" style="margin-top:0">一键填入服务商预设</div>
    <div class="chips" id="presetBox"></div>

    <label class="lbl">接口地址 (Base URL)</label>
    <input type="text" id="baseUrl" placeholder="https://api.deepseek.com/v1">

    <label class="lbl">API Key <span id="keyHint"></span></label>
    <input type="password" id="apiKey" placeholder="sk-... (局域网 Ollama 可留空)">

    <div style="display:flex;align-items:center;justify-content:space-between;margin:12px 0 6px">
      <label class="lbl" style="margin:0">模型名称 (Model)</label>
      <button type="button" class="chip" id="btnFetchModels" style="padding:4px 10px;font-size:12px;border-color:var(--cy);color:var(--cy)" onclick="fetchModelsOnline()">↻ 在线获取模型</button>
    </div>
    <input type="text" id="model" placeholder="deepseek-chat">
    <select id="modelSelect" style="display:none;margin-top:7px" onchange="if(this.value){document.getElementById('model').value=this.value}"></select>

    <label class="lbl">请求网络通道策略</label>
    <select id="routeMode">
      <option value="auto">智能防断网回退（推荐：国内/内网模型绕过故障代理）</option>
      <option value="direct">强制绕过 VPN 物理直连</option>
      <option value="proxy">跟随当前代理 / 系统路由</option>
    </select>

    <label class="chk">
      <input type="checkbox" id="enableTools" checked>
      <span>自主多轮探针排障（允许模型按需查询规则与节点连通性）</span>
    </label>

    <label class="chk">
      <input type="checkbox" id="sanitizeStrict" checked>
      <span>严格隐私脱敏（自动抹除订阅、密码/UUID 与节点真实 IP）</span>
    </label>

    <div class="row">
      <button class="btn btn-pri" id="btnTestSave" onclick="submitCfg(true)">测试连通并同步</button>
      <button class="btn btn-sec" id="btnSaveOnly" onclick="submitCfg(false)">直接保存</button>
    </div>
    <div id="msgBox" class="msg"></div>
  </div>
  <div class="card" id="adbCard" style="display:none">
    <div class="lbl" style="margin-top:0;color:var(--cy)" id="adbTitle">系统级深度排障权限（局域网 ADB 永久固化）</div>
    <p class="sub" style="line-height:1.5;margin-bottom:8px">手机安装同款 CMFA 后，在首页点击「TV 无线 ADB 授权」即可免命令一键完成；或用「甲壳虫 ADB 助手」/ 电脑执行一次下方 Shell 命令（断电重启不失效）：</p>
    <pre id="adbPre" style="margin:0;padding:10px;border-radius:10px;background:var(--rec);border:1px solid var(--bd);font-size:11.5px;white-space:pre-wrap;word-break:break-all;color:var(--txt)"></pre>
    <div class="row" style="margin-top:10px">
      <button class="btn btn-sec" onclick="copyCmd(true)">复制甲壳虫单行 Shell</button>
      <button class="btn btn-sec" onclick="copyCmd(false)">复制电脑完整 ADB</button>
    </div>
  </div>
</div>
<script>
const __SESSION_TOKEN = new URLSearchParams(location.search).get('token') || '';
const __ORIG_FETCH = window.fetch.bind(window);
window.fetch = function(input, init) {
  const opts = Object.assign({}, init);
  const hdrs = new Headers(opts.headers || {});
  if (__SESSION_TOKEN) hdrs.set('X-Session-Token', __SESSION_TOKEN);
  opts.headers = hdrs;
  return __ORIG_FETCH(input, opts);
};
let ollamaUrl = 'http://192.168.1.100:11434/v1';
let savedProviders = {};
let adbSingle = '';
let adbFull = '';
const presets = [
  {id:'deepseek', name:'DeepSeek', url:'https://api.deepseek.com/v1', model:'deepseek-chat', route:'auto'},
  {id:'gemini', name:'Google Gemini', url:'https://generativelanguage.googleapis.com/v1beta/openai', model:'gemini-2.5-flash', route:'auto'},
  {id:'siliconflow', name:'硅基流动', url:'https://api.siliconflow.cn/v1', model:'deepseek-ai/DeepSeek-V3', route:'auto'},
  {id:'qwen', name:'通义千问', url:'https://dashscope.aliyuncs.com/compatible-mode/v1', model:'qwen-plus', route:'auto'},
  {id:'zhipu', name:'智谱 GLM', url:'https://open.bigmodel.cn/api/paas/v4', model:'glm-4-flash', route:'auto'},
  {id:'openai', name:'OpenAI', url:'https://api.openai.com/v1', model:'gpt-4o-mini', route:'auto'},
  {id:'ollama', name:'局域网 Ollama', url:'__OLLAMA__', model:'qwen2.5:7b', route:'direct'}
];
function slotOfUrl(u) {
  const s = (u || '').toLowerCase();
  if (s.includes('generativelanguage.googleapis.com')) return 'gemini';
  if (s.includes('api.deepseek.com')) return 'deepseek';
  if (s.includes('api.siliconflow.cn')) return 'siliconflow';
  if (s.includes('dashscope.aliyuncs.com')) return 'qwen';
  if (s.includes('open.bigmodel.cn')) return 'zhipu';
  if (s.includes('api.openai.com')) return 'openai';
  if (s.includes(':11434')) return 'ollama';
  return 'custom';
}
function refreshKeyHint() {
  const slot = slotOfUrl(document.getElementById('baseUrl').value);
  const sp = savedProviders[slot];
  document.getElementById('keyHint').textContent = (sp && sp.hasKey)
    ? '（该厂商已存独立密钥，留空保持不变）'
    : '';
}
const box = document.getElementById('presetBox');
presets.forEach(p => {
  const b = document.createElement('button');
  b.className = 'chip';
  b.textContent = p.name;
  b.onclick = () => {
    const sp = savedProviders[p.id];
    document.getElementById('baseUrl').value = (sp && sp.baseUrl) ? sp.baseUrl : (p.url === '__OLLAMA__' ? ollamaUrl : p.url);
    document.getElementById('model').value = (sp && sp.model) ? sp.model : p.model;
    document.getElementById('routeMode').value = (sp && sp.routeMode) ? sp.routeMode : p.route;
    document.getElementById('apiKey').value = '';
    refreshKeyHint();
  };
  box.appendChild(b);
});
document.getElementById('baseUrl').addEventListener('input', refreshKeyHint);

fetch('/api/state').then(r=>r.json()).then(d=>{
  document.getElementById('devLine').textContent = '已连接设备：' + (d.device || 'Android TV');
  if (d.ollamaHintUrl) ollamaUrl = d.ollamaHintUrl;
  if (d.savedProviders) savedProviders = d.savedProviders;
  if (d.baseUrl) document.getElementById('baseUrl').value = d.baseUrl;
  if (d.model) document.getElementById('model').value = d.model;
  if (d.routeMode) document.getElementById('routeMode').value = d.routeMode;
  document.getElementById('sanitizeStrict').checked = d.sanitizeStrict !== false;
  document.getElementById('enableTools').checked = d.enableTools !== false;
  refreshKeyHint();
  if (d.adbSingleLineCmd) {
    adbSingle = d.adbSingleLineCmd;
    adbFull = d.adbGrantShellCmd || d.adbSingleLineCmd;
    document.getElementById('adbCard').style.display = 'block';
    document.getElementById('adbPre').textContent = adbSingle;
    if (d.hasPermanentPriv) {
      document.getElementById('adbTitle').textContent = '✓ 系统级深度排障权限已永久激活';
    }
  }
}).catch(()=>{});

function copyCmd(single) {
  const txt = single ? adbSingle : adbFull;
  if (navigator.clipboard && navigator.clipboard.writeText) {
    navigator.clipboard.writeText(txt).then(()=>alert('已复制命令！'));
  } else {
    const ta = document.createElement('textarea');
    ta.value = txt; document.body.appendChild(ta); ta.select();
    document.execCommand('copy'); document.body.removeChild(ta);
    alert('已复制命令！');
  }
}

function showMsg(text, ok) {
  const m = document.getElementById('msgBox');
  m.className = 'msg ' + (ok ? 'ok' : 'err');
  m.textContent = text;
}

function fetchModelsOnline() {
  const btn = document.getElementById('btnFetchModels');
  const urlVal = document.getElementById('baseUrl').value.trim();
  if (!urlVal) { showMsg('请先填写或选择接口地址 (Base URL)', false); return; }
  const rawKey = document.getElementById('apiKey').value.trim();
  const sp = savedProviders[slotOfUrl(urlVal)];
  btn.disabled = true;
  btn.textContent = '获取中…';
  fetch('/api/models', {
    method: 'POST',
    headers: {'Content-Type':'application/json'},
    body: JSON.stringify({
      baseUrl: urlVal,
      apiKey: rawKey,
      keepExistingKey: !!(sp && sp.hasKey && rawKey === ''),
      routeMode: document.getElementById('routeMode').value
    })
  }).then(r=>r.json()).then(d=>{
    btn.disabled = false;
    btn.textContent = '↻ 在线获取模型';
    if (!d.ok) { showMsg('获取模型失败：' + (d.error || '未知错误'), false); return; }
    const arr = d.models || [];
    if (!arr.length) { showMsg('接口未返回模型列表，请手动输入', false); return; }
    const sel = document.getElementById('modelSelect');
    sel.innerHTML = '';
    const ph = document.createElement('option');
    ph.value = '';
    ph.textContent = '▼ 点击从已获取的 ' + arr.length + ' 个模型中选择…';
    sel.appendChild(ph);
    const cur = document.getElementById('model').value.trim();
    arr.forEach(m => {
      const opt = document.createElement('option');
      opt.value = m;
      opt.textContent = m;
      if (m === cur) opt.selected = true;
      sel.appendChild(opt);
    });
    sel.style.display = 'block';
    if (!cur && arr[0]) document.getElementById('model').value = arr[0];
    showMsg('已成功获取 ' + arr.length + ' 个可用模型，可在下拉框中点选', true);
  }).catch(e=>{
    btn.disabled = false;
    btn.textContent = '↻ 在线获取模型';
    showMsg('网络异常：' + e, false);
  });
}

function submitCfg(testFirst) {
  const b1 = document.getElementById('btnTestSave');
  const b2 = document.getElementById('btnSaveOnly');
  b1.disabled = b2.disabled = true;
  showMsg(testFirst ? '正在让电视端测试大模型接口连通性…' : '正在同步到电视…', true);
  const urlVal = document.getElementById('baseUrl').value.trim();
  const rawKey = document.getElementById('apiKey').value.trim();
  const sp = savedProviders[slotOfUrl(urlVal)];
  fetch('/api/save', {
    method: 'POST',
    headers: {'Content-Type':'application/json'},
    body: JSON.stringify({
      baseUrl: urlVal,
      apiKey: rawKey,
      keepExistingKey: !!(sp && sp.hasKey && rawKey === ''),
      model: document.getElementById('model').value.trim(),
      routeMode: document.getElementById('routeMode').value,
      sanitizeStrict: document.getElementById('sanitizeStrict').checked,
      enableTools: document.getElementById('enableTools').checked,
      testFirst: testFirst
    })
  }).then(r=>r.json()).then(d=>{
    b1.disabled = b2.disabled = false;
    if (d.ok) showMsg(d.message || '已同步至电视！', true);
    else showMsg(d.error || '保存失败', false);
  }).catch(e=>{
    b1.disabled = b2.disabled = false;
    showMsg('网络请求异常：' + e, false);
  });
}
</script>
</body>
</html>"""
    }
}
