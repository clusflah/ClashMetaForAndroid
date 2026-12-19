package com.github.kr328.clash.ai

import android.os.Build
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.HudRemoteInputDialog
import com.github.kr328.clash.util.NetworkIpUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.Locale
import kotlin.coroutines.resume

object AiRemoteChatController {

    suspend fun showQrChatDialog(
        activity: AppCompatActivity,
        queryMessages: () -> List<AiChatMessage>,
        queryBusy: () -> Boolean,
        canUndo: () -> Boolean,
        onSendPrompt: suspend (String) -> Result<AiChatMessage>,
        onApplyMessage: suspend (String) -> Result<Unit>,
        onUndoLast: suspend () -> Result<Unit>,
    ) {
        var dialogRef: HudRemoteInputDialog? = null
        val server = AiRemoteChatServer(
            onClientConnected = {
                dialogRef?.updateStatus(activity.getString(DesignR.string.opt_ai_qr_connected))
            },
            queryMessages = queryMessages,
            queryBusy = queryBusy,
            canUndo = canUndo,
            onSendPrompt = onSendPrompt,
            onApplyMessage = onApplyMessage,
            onUndoLast = onUndoLast,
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
                    titleText = activity.getString(DesignR.string.opt_ai_chat_qr_title),
                    subtitleText = activity.getString(DesignR.string.opt_ai_chat_qr_desc),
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

private class AiRemoteChatServer(
    private val onClientConnected: () -> Unit,
    private val queryMessages: () -> List<AiChatMessage>,
    private val queryBusy: () -> Boolean,
    private val canUndo: () -> Boolean,
    private val onSendPrompt: suspend (String) -> Result<AiChatMessage>,
    private val onApplyMessage: suspend (String) -> Result<Unit>,
    private val onUndoLast: suspend () -> Result<Unit>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    val sessionToken: String = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }

    fun start(): Int {
        val candidatePorts = (19110..19119).toList() + listOf(0)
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
                        client.soTimeout = 75_000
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
            writeHttp(output, 200, "text/html; charset=utf-8", MOBILE_CHAT_HTML.toByteArray(Charsets.UTF_8))
            return
        }

        if (method == "GET" && path == "/api/chat/state") {
            onClientConnected()
            val body = serializeStateJson().toString().toByteArray(Charsets.UTF_8)
            writeHttp(output, 200, "application/json; charset=utf-8", body)
            return
        }

        if (method == "POST" && path.startsWith("/api/chat/")) {
            val len = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 65536) ?: 0
            val buf = ByteArray(len)
            var off = 0
            while (off < len) {
                val r = input.read(buf, off, len - off)
                if (r <= 0) break
                off += r
            }
            val payload = runCatching {
                if (off == 0) JSONObject() else JSONObject(String(buf, 0, off, Charsets.UTF_8))
            }.getOrDefault(JSONObject())

            val resp = when (path) {
                "/api/chat/send" -> {
                    val prompt = payload.optString("prompt", "").trim()
                    if (prompt.isEmpty()) {
                        JSONObject().put("ok", false).put("error", "Empty message")
                    } else {
                        onSendPrompt(prompt).fold(
                            onSuccess = { serializeStateJson().put("ok", true) },
                            onFailure = { e -> JSONObject().put("ok", false).put("error", e.message ?: e.toString()) }
                        )
                    }
                }
                "/api/chat/apply" -> {
                    val msgId = payload.optString("id", "").trim()
                    onApplyMessage(msgId).fold(
                        onSuccess = { serializeStateJson().put("ok", true) },
                        onFailure = { e -> JSONObject().put("ok", false).put("error", e.message ?: e.toString()) }
                    )
                }
                "/api/chat/undo" -> {
                    onUndoLast().fold(
                        onSuccess = { serializeStateJson().put("ok", true) },
                        onFailure = { e -> JSONObject().put("ok", false).put("error", e.message ?: e.toString()) }
                    )
                }
                else -> JSONObject().put("ok", false).put("error", "Unknown endpoint")
            }
            val code = if (resp.optBoolean("ok", false)) 200 else 400
            writeHttp(output, code, "application/json; charset=utf-8", resp.toString().toByteArray(Charsets.UTF_8))
            return
        }

        writeHttp(output, 404, "text/plain; charset=utf-8", "Not Found".toByteArray(Charsets.UTF_8))
    }

    private fun serializeStateJson(): JSONObject {
        val arr = JSONArray()
        queryMessages().forEach { m ->
            val obj = JSONObject()
                .put("id", m.id)
                .put("isUser", m.isUser)
                .put("text", m.text)
                .put("applied", m.applied)
                .put("undone", m.undone)
            if (m.proposal != null && m.proposal.hasAnyMutation) {
                obj.put("hasProposal", true)
                    .put("yamlOk", m.proposal.yamlValidationPassed)
                    .put("diffLines", JSONArray(m.proposal.diffLines))
            } else {
                obj.put("hasProposal", false)
            }
            arr.put(obj)
        }
        return JSONObject()
            .put("device", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            .put("busy", queryBusy())
            .put("canUndo", canUndo())
            .put("messages", arr)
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
        val header = "HTTP/1.1 $code $statusText\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        output.write(header.toByteArray(Charsets.UTF_8))
        output.write(body)
        output.flush()
    }

    companion object {
        private const val MOBILE_CHAT_HTML = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<title>CMFA-TV · AI 安全配置助手</title>
<style>
:root{--bg:#080b12;--card:#121927;--rec:#0a0f1a;--txt:#eff4fb;--sub:#94a3b8;--bd:#223049;--cy:#00e5ff;--vi:#7c3aed;--ok:#10b981;--err:#f43f5e}
@media(prefers-color-scheme:light){:root{--bg:#eef2f7;--card:#ffffff;--rec:#f8fafc;--txt:#0f172a;--sub:#64748b;--bd:#cbd5e1;--cy:#0284c7;--vi:#6366f1;--ok:#059669;--err:#e11d48}}
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
body{margin:0;padding:12px 12px 96px;font-family:-apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif;background:var(--bg);color:var(--txt)}
.wrap{max-width:540px;margin:0 auto}
.hdr{background:var(--card);border:1px solid var(--bd);border-radius:14px;padding:12px 14px;margin-bottom:10px;display:flex;justify-content:space-between;align-items:center}
.chips{display:flex;flex-wrap:wrap;gap:6px;margin-bottom:10px}
.chip{padding:6px 10px;border-radius:9px;border:1px solid var(--bd);background:var(--card);color:var(--txt);font-size:12px;cursor:pointer}
.msg{border-radius:14px;padding:12px 14px;margin-bottom:10px;font-size:13.5px;line-height:1.55;word-break:break-word;user-select:text;-webkit-user-select:text}
.msg.u{background:rgba(0,229,255,.14);border:1px solid var(--cy);margin-left:28px}
.msg.a{background:var(--card);border:1px solid var(--bd);margin-right:16px}
.diff{margin-top:9px;padding:9px 10px;border-radius:10px;background:var(--rec);border:1px solid var(--bd);font-family:monospace;font-size:11.5px;white-space:pre-wrap;user-select:text;-webkit-user-select:text}
.btn{padding:9px 13px;border-radius:10px;border:1px solid var(--bd);font-size:13px;font-weight:700;cursor:pointer}
.btn-pri{background:var(--cy);color:#031720;border-color:var(--cy)}
@media(prefers-color-scheme:light){.btn-pri{color:#fff}}
.btn-sec{background:var(--rec);color:var(--txt)}
.bar{position:fixed;left:0;right:0;bottom:0;background:var(--card);border-top:1px solid var(--bd);padding:10px 12px}
.bar-in{max-width:540px;margin:0 auto;display:flex;gap:8px;align-items:flex-end}
textarea{flex:1;padding:10px 12px;border-radius:11px;border:1px solid var(--bd);background:var(--rec);color:var(--txt);font-size:14px;line-height:1.45;font-family:inherit;outline:none;resize:none;min-height:42px;max-height:160px;overflow-y:auto}
textarea.exp{min-height:160px;max-height:48vh}
</style>
</head>
<body>
<div class="wrap">
  <div class="hdr">
    <div>
      <div style="font-weight:700;font-size:15px">AI 对话改配置（零泄漏覆写）</div>
      <div id="devSub" style="font-size:11.5px;color:var(--sub)">正在同步电视对话…</div>
    </div>
    <button class="btn btn-sec" id="undoBtn" style="display:none;padding:6px 10px;font-size:12px" onclick="doUndo()">↺ 撤销回退</button>
  </div>
  <div class="chips">
    <button class="chip" onclick="quickSend('禁用 QUIC 修复油管卡顿')">禁用 QUIC</button>
    <button class="chip" onclick="quickSend('开启 TLS 和 HTTP 域名嗅探')">开启域名嗅探</button>
    <button class="chip" onclick="quickSend('启用国内 DoH 防污染 DNS')">国内 DoH</button>
    <button class="chip" onclick="quickSend('过滤掉倍率、剩余流量、到期提示类节点')">过滤提示节点</button>
  </div>
  <div id="chatBox"></div>
</div>
<div class="bar">
  <div class="bar-in">
    <textarea id="inp" rows="1" placeholder="输入或语音说出你想改的配置…" oninput="autoResize()" onkeydown="if(event.key==='Enter'&&!event.shiftKey&&!inpExpanded){event.preventDefault();sendMsg();}"></textarea>
    <button class="btn btn-sec" id="expBtn" style="padding:10px 10px" title="展开/收起" onclick="toggleExp()">⤢</button>
    <button class="btn btn-pri" id="sendBtn" onclick="sendMsg()">发送</button>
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
let lastHtml = '';
let inpExpanded = false;
function autoResize(){
  const inp = document.getElementById('inp');
  if (!inp || inpExpanded) return;
  inp.style.height = 'auto';
  inp.style.height = Math.min(inp.scrollHeight, 160) + 'px';
}
function toggleExp(){
  const inp = document.getElementById('inp');
  const btn = document.getElementById('expBtn');
  inpExpanded = !inpExpanded;
  inp.classList.toggle('exp', inpExpanded);
  btn.textContent = inpExpanded ? '⤡' : '⤢';
  if (inpExpanded) { inp.style.height = ''; } else { autoResize(); }
  inp.focus();
}
function esc(s){return (s||'').replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;');}
function render(d){
  document.getElementById('devSub').textContent = (d.busy ? 'AI 正在思考生成中… · ' : '已连接：') + (d.device || 'TV');
  document.getElementById('undoBtn').style.display = d.canUndo ? 'inline-block' : 'none';
  document.getElementById('sendBtn').disabled = !!d.busy;
  const box = document.getElementById('chatBox');
  const msgs = d.messages || [];
  let html;
  if (!msgs.length) {
    html = '<div class="msg a" style="color:var(--sub)">只传递策略组名与扩展覆写摘要，绝不读取节点密码、UUID 或服务器真实 IP。请在下方输入你的配置需求。</div>';
  } else {
    html = msgs.map(m => {
      let extra = '';
      if (m.hasProposal && m.diffLines && m.diffLines.length) {
        extra += '<div class="diff">' + esc(m.diffLines.join('\n')) + '</div>';
        extra += '<div style="margin-top:8px">';
        if (m.applied && !m.undone) {
          extra += '<span style="color:var(--ok);font-size:12px;font-weight:700">✓ 已应用生效</span>';
        } else {
          extra += '<button class="btn btn-pri" style="padding:7px 12px;font-size:12.5px" onclick="doApply(\''+m.id+'\')">✓ 确认应用修改</button>';
        }
        extra += '</div>';
      }
      return '<div class="msg '+(m.isUser?'u':'a')+'"><div>'+esc(m.text).replace(/\n/g,'<br>')+'</div>'+extra+'</div>';
    }).join('');
  }
  if (html !== lastHtml) {
    lastHtml = html;
    box.innerHTML = html;
  }
}
function poll(){fetch('/api/chat/state').then(r=>r.json()).then(render).catch(()=>{});}
setInterval(poll, 2500); poll();
function quickSend(t){document.getElementById('inp').value=t;sendMsg();}
function sendMsg(){
  const inp = document.getElementById('inp');
  const v = inp.value.trim();
  if(!v) return;
  inp.value = '';
  if (inpExpanded) toggleExp(); else autoResize();
  document.getElementById('sendBtn').disabled = true;
  document.getElementById('devSub').textContent = 'AI 正在生成安全覆写方案…';
  fetch('/api/chat/send',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({prompt:v})})
    .then(r=>r.json()).then(d=>{if(d.error)alert(d.error);else render(d);}).catch(e=>alert(e));
}
function doApply(id){
  fetch('/api/chat/apply',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({id:id})})
    .then(r=>r.json()).then(d=>{if(d.error)alert(d.error);else render(d);});
}
function doUndo(){
  fetch('/api/chat/undo',{method:'POST',headers:{'Content-Type':'application/json'},body:'{}'})
    .then(r=>r.json()).then(d=>{if(d.error)alert(d.error);else render(d);});
}
</script>
</body>
</html>"""
    }
}
