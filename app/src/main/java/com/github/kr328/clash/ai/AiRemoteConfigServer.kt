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
            onSubmit = { submitted, keepExistingKey, testFirst ->
                val effectiveKey = if (keepExistingKey && submitted.apiKey.isBlank()) {
                    uiStore.aiApiKey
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
                        initialStatus = activity.getString(DesignR.string.opt_ai_qr_waiting)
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
    private val onSubmit: suspend (config: AiConfig, keepExistingKey: Boolean, testFirst: Boolean) -> JSONObject,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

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
        val path = parts[1].substringBefore('?')

        val headers = HashMap<String, String>()
        for (i in 1 until lines.size) {
            val idx = lines[i].indexOf(':')
            if (idx > 0) {
                headers[lines[i].substring(0, idx).trim().lowercase(Locale.US)] =
                    lines[i].substring(idx + 1).trim()
            }
        }

        if (method == "GET" && (path == "/" || path == "/index.html")) {
            onClientConnected()
            writeHttp(output, 200, "text/html; charset=utf-8", MOBILE_HTML.toByteArray(Charsets.UTF_8))
            return
        }

        if (method == "GET" && path == "/api/state") {
            onClientConnected()
            val cfg = queryCurrent()
            val lanHint = NetworkIpUtils.listLanIpv4Addresses().firstOrNull()
                ?.substringBeforeLast('.', "192.168.1")
                ?.let { "http://$it.100:11434/v1" }
                ?: "http://192.168.1.100:11434/v1"
            val json = JSONObject()
                .put("ok", true)
                .put("device", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                .put("baseUrl", cfg.baseUrl)
                .put("hasKey", cfg.apiKey.isNotBlank())
                .put("model", cfg.model)
                .put("routeMode", cfg.routeMode)
                .put("sanitizeStrict", cfg.sanitizeStrict)
                .put("enableTools", cfg.enableTools)
                .put("ollamaHintUrl", lanHint)
            writeHttp(output, 200, "application/json; charset=utf-8", json.toString().toByteArray(Charsets.UTF_8))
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

    private fun writeHttp(output: OutputStream, code: Int, contentType: String, body: ByteArray) {
        val statusText = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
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

    <label class="lbl">模型名称 (Model)</label>
    <input type="text" id="model" placeholder="deepseek-chat">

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
</div>
<script>
let ollamaUrl = 'http://192.168.1.100:11434/v1';
let hadSavedKey = false;
const presets = [
  {name:'DeepSeek', url:'https://api.deepseek.com/v1', model:'deepseek-chat', route:'auto'},
  {name:'Google Gemini', url:'https://generativelanguage.googleapis.com/v1beta/openai', model:'gemini-2.5-flash', route:'auto'},
  {name:'硅基流动', url:'https://api.siliconflow.cn/v1', model:'deepseek-ai/DeepSeek-V3', route:'auto'},
  {name:'通义千问', url:'https://dashscope.aliyuncs.com/compatible-mode/v1', model:'qwen-plus', route:'auto'},
  {name:'智谱 GLM', url:'https://open.bigmodel.cn/api/paas/v4', model:'glm-4-flash', route:'auto'},
  {name:'OpenAI', url:'https://api.openai.com/v1', model:'gpt-4o-mini', route:'auto'},
  {name:'局域网 Ollama', url:'__OLLAMA__', model:'qwen2.5:7b', route:'direct'}
];
const box = document.getElementById('presetBox');
presets.forEach(p => {
  const b = document.createElement('button');
  b.className = 'chip';
  b.textContent = p.name;
  b.onclick = () => {
    document.getElementById('baseUrl').value = p.url === '__OLLAMA__' ? ollamaUrl : p.url;
    document.getElementById('model').value = p.model;
    document.getElementById('routeMode').value = p.route;
  };
  box.appendChild(b);
});

fetch('/api/state').then(r=>r.json()).then(d=>{
  document.getElementById('devLine').textContent = '已连接设备：' + (d.device || 'Android TV');
  if (d.ollamaHintUrl) ollamaUrl = d.ollamaHintUrl;
  if (d.baseUrl) document.getElementById('baseUrl').value = d.baseUrl;
  if (d.model) document.getElementById('model').value = d.model;
  if (d.routeMode) document.getElementById('routeMode').value = d.routeMode;
  document.getElementById('sanitizeStrict').checked = d.sanitizeStrict !== false;
  document.getElementById('enableTools').checked = d.enableTools !== false;
  hadSavedKey = !!d.hasKey;
  if (hadSavedKey) {
    document.getElementById('keyHint').textContent = '（电视已存密钥，留空保持不变）';
  }
}).catch(()=>{});

function showMsg(text, ok) {
  const m = document.getElementById('msgBox');
  m.className = 'msg ' + (ok ? 'ok' : 'err');
  m.textContent = text;
}

function submitCfg(testFirst) {
  const b1 = document.getElementById('btnTestSave');
  const b2 = document.getElementById('btnSaveOnly');
  b1.disabled = b2.disabled = true;
  showMsg(testFirst ? '正在让电视端测试大模型接口连通性…' : '正在同步到电视…', true);
  const rawKey = document.getElementById('apiKey').value.trim();
  fetch('/api/save', {
    method: 'POST',
    headers: {'Content-Type':'application/json'},
    body: JSON.stringify({
      baseUrl: document.getElementById('baseUrl').value.trim(),
      apiKey: rawKey,
      keepExistingKey: hadSavedKey && rawKey === '',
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
