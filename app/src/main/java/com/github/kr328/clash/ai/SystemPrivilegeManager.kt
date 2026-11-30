package com.github.kr328.clash.ai

import android.Manifest
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import com.github.kr328.clash.CmfaAccessibilityService
import com.github.kr328.clash.util.NetworkIpUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

data class SystemPrivilegeSnapshot(
    val hasReadLogs: Boolean = false,
    val hasDump: Boolean = false,
    val hasWriteSecureSettings: Boolean = false,
    val shizukuInstalled: Boolean = false,
    val shizukuRunning: Boolean = false,
    val shizukuGranted: Boolean = false,
    val globalHttpProxy: String = "",
    val privateDnsMode: String = "",
    val privateDnsSpecifier: String = "",
    val captivePortalMode: Int = 1,
    val captivePortalHttpsUrl: String = "",
    val batteryWhitelisted: Boolean = false,
    val accessibilityEnabled: Boolean = false,
) {
    val permanentGrantedCount: Int
        get() = listOf(hasReadLogs, hasDump, hasWriteSecureSettings).count { it }

    val hasAllPermanent: Boolean
        get() = permanentGrantedCount == 3

    val canReadSystemLogs: Boolean
        get() = hasReadLogs || shizukuGranted

    val canDumpSystemServices: Boolean
        get() = hasDump || shizukuGranted

    val canModifySecureSettings: Boolean
        get() = hasWriteSecureSettings || shizukuGranted
}

object SystemPrivilegeManager {

    private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
    private const val SHIZUKU_REQ_CODE = 19208
    private const val CAPTIVE_PORTAL_CN_HTTP = "http://connect.rom.miui.com/generate_204"
    private const val CAPTIVE_PORTAL_CN_HTTPS = "https://connect.rom.miui.com/generate_204"

    fun inspect(context: Context): SystemPrivilegeSnapshot {
        val hasLogs = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_LOGS
        ) == PackageManager.PERMISSION_GRANTED
        val hasDump = ContextCompat.checkSelfPermission(
            context, Manifest.permission.DUMP
        ) == PackageManager.PERMISSION_GRANTED
        val hasWrite = ContextCompat.checkSelfPermission(
            context, Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED

        val szInstalled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && runCatching {
            context.packageManager.getPackageInfo(SHIZUKU_PKG, 0) != null
        }.getOrDefault(false)
        val szRunning = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val szGranted = szRunning && runCatching {
            !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        val cr = context.contentResolver
        val rawProxy = runCatching { Settings.Global.getString(cr, "http_proxy").orEmpty().trim() }.getOrDefault("")
        val cleanProxy = if (rawProxy == ":0" || rawProxy == "0.0.0.0:0") "" else rawProxy

        val pdnsMode = runCatching { Settings.Global.getString(cr, "private_dns_mode").orEmpty().trim() }.getOrDefault("")
        val pdnsHost = runCatching { Settings.Global.getString(cr, "private_dns_specifier").orEmpty().trim() }.getOrDefault("")
        val cpMode = runCatching { Settings.Global.getInt(cr, "captive_portal_mode", 1) }.getOrDefault(1)
        val cpHttps = runCatching { Settings.Global.getString(cr, "captive_portal_https_url").orEmpty().trim() }.getOrDefault("")

        val pm = context.getSystemService<PowerManager>()
        val whitelisted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching { pm?.isIgnoringBatteryOptimizations(context.packageName) == true }.getOrDefault(false)
        } else true

        val expectedComponent = ComponentName(context, CmfaAccessibilityService::class.java).flattenToString()
        val expectedShort = ComponentName(context, CmfaAccessibilityService::class.java).flattenToShortString()
        val enabledA11y = runCatching {
            Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        }.getOrDefault("")
        val a11yOn = enabledA11y.split(':').any {
            it.equals(expectedComponent, ignoreCase = true) || it.equals(expectedShort, ignoreCase = true)
        }

        return SystemPrivilegeSnapshot(
            hasReadLogs = hasLogs,
            hasDump = hasDump,
            hasWriteSecureSettings = hasWrite,
            shizukuInstalled = szInstalled,
            shizukuRunning = szRunning,
            shizukuGranted = szGranted,
            globalHttpProxy = cleanProxy,
            privateDnsMode = pdnsMode.ifBlank { "opportunistic" },
            privateDnsSpecifier = pdnsHost,
            captivePortalMode = cpMode,
            captivePortalHttpsUrl = cpHttps,
            batteryWhitelisted = whitelisted,
            accessibilityEnabled = a11yOn,
        )
    }

    fun buildLanAdbGrantCommands(context: Context): String {
        val pkg = context.packageName
        val lanIp = NetworkIpUtils.listLanIpv4Addresses().firstOrNull() ?: "<TV_IP>"
        val shellCmd = buildSingleShellGrantLine(pkg)
        return buildString {
            appendLine("# 1. 局域网连接电视 ADB（手机甲壳虫 ADB 直接输入 $lanIp:5555）")
            appendLine("adb connect $lanIp:5555")
            appendLine()
            appendLine("# 2. 一次性永久固化三项诊断修复权限 + 后台防杀白名单（重启不掉）")
            append("adb shell \"$shellCmd\"")
        }
    }

    fun buildSingleShellGrantLine(packageName: String): String {
        return "pm grant $packageName android.permission.READ_LOGS; " +
            "pm grant $packageName android.permission.DUMP; " +
            "pm grant $packageName android.permission.WRITE_SECURE_SETTINGS; " +
            "dumpsys deviceidle whitelist +$packageName"
    }

    fun openShizukuApp(context: Context): Boolean {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PKG)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: return false
        return runCatching {
            context.startActivity(launchIntent)
            true
        }.getOrDefault(false)
    }

    fun registerBinderListeners(onChanged: () -> Unit): () -> Unit {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return {}
        val received = Shizuku.OnBinderReceivedListener { onChanged() }
        val dead = Shizuku.OnBinderDeadListener { onChanged() }
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(received)
            Shizuku.addBinderDeadListener(dead)
        }
        return {
            runCatching {
                Shizuku.removeBinderReceivedListener(received)
                Shizuku.removeBinderDeadListener(dead)
            }
        }
    }

    suspend fun requestShizukuAndGrantPermanent(context: Context): Result<SystemPrivilegeSnapshot> {
        return withContext(Dispatchers.IO) {
            runCatching {
                check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
                    "Shizuku service is not running"
                }
                check(!Shizuku.isPreV11()) {
                    "Shizuku version is too old (< v11)"
                }

                if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                    val granted = withTimeoutOrNull(45_000L) {
                        awaitShizukuPermission()
                    } ?: false
                    check(granted) { "Shizuku permission denied" }
                }

                val pkg = context.packageName
                val perms = listOf(
                    Manifest.permission.READ_LOGS,
                    Manifest.permission.DUMP,
                    Manifest.permission.WRITE_SECURE_SETTINGS,
                )
                for (perm in perms) {
                    runCatching {
                        execShizukuProcess(arrayOf("pm", "grant", pkg, perm), timeoutSec = 6L)
                    }
                }
                runCatching {
                    execShizukuProcess(arrayOf("dumpsys", "deviceidle", "whitelist", "+$pkg"), timeoutSec = 5L)
                }

                val updated = inspect(context)
                check(updated.permanentGrantedCount > 0 || updated.shizukuGranted) {
                    "Failed to apply pm grant via Shizuku"
                }
                updated
            }
        }
    }

    private suspend fun awaitShizukuPermission(): Boolean = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val listener = object : Shizuku.OnRequestPermissionResultListener {
                override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                    if (requestCode == SHIZUKU_REQ_CODE) {
                        Shizuku.removeRequestPermissionResultListener(this)
                        if (cont.isActive) {
                            cont.resume(grantResult == PackageManager.PERMISSION_GRANTED)
                        }
                    }
                }
            }
            Shizuku.addRequestPermissionResultListener(listener)
            cont.invokeOnCancellation {
                runCatching { Shizuku.removeRequestPermissionResultListener(listener) }
            }
            runCatching {
                Shizuku.requestPermission(SHIZUKU_REQ_CODE)
            }.onFailure {
                Shizuku.removeRequestPermissionResultListener(listener)
                if (cont.isActive) cont.resume(false)
            }
        }
    }

    // --- One-Click TV System Repairs (via WRITE_SECURE_SETTINGS or Shizuku fallback) ---

    suspend fun enableAccessibilityServiceDirectly(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val comp = ComponentName(context, CmfaAccessibilityService::class.java).flattenToString()
            val cr = context.contentResolver
            val current = runCatching {
                Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            }.getOrDefault("")
            val items = current.split(':').filter { it.isNotBlank() }.toMutableList()
            if (items.none { it.equals(comp, ignoreCase = true) }) {
                items.add(comp)
            }
            val joined = items.joinToString(":")

            if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED) {
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, joined)
                Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            } else if (isShizukuReady()) {
                execShizukuProcess(arrayOf("settings", "put", "secure", "enabled_accessibility_services", joined), 5L)
                execShizukuProcess(arrayOf("settings", "put", "secure", "accessibility_enabled", "1"), 5L)
            } else {
                error("Missing WRITE_SECURE_SETTINGS permission")
            }
            Unit
        }
    }

    suspend fun clearGlobalHttpProxy(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cr = context.contentResolver
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED) {
                Settings.Global.putString(cr, "http_proxy", ":0")
                Settings.Global.putString(cr, "global_http_proxy_host", "")
                Settings.Global.putString(cr, "global_http_proxy_port", "")
                Settings.Global.putString(cr, "global_http_proxy_exclusion_list", "")
            } else if (isShizukuReady()) {
                execShizukuProcess(arrayOf("settings", "put", "global", "http_proxy", ":0"), 5L)
                execShizukuProcess(arrayOf("settings", "delete", "global", "global_http_proxy_host"), 5L)
                execShizukuProcess(arrayOf("settings", "delete", "global", "global_http_proxy_port"), 5L)
            } else {
                error("Missing WRITE_SECURE_SETTINGS permission")
            }
            Unit
        }
    }

    suspend fun fixTvCaptivePortalUrls(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cr = context.contentResolver
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED) {
                Settings.Global.putInt(cr, "captive_portal_mode", 1)
                Settings.Global.putString(cr, "captive_portal_http_url", CAPTIVE_PORTAL_CN_HTTP)
                Settings.Global.putString(cr, "captive_portal_https_url", CAPTIVE_PORTAL_CN_HTTPS)
            } else if (isShizukuReady()) {
                execShizukuProcess(arrayOf("settings", "put", "global", "captive_portal_mode", "1"), 5L)
                execShizukuProcess(arrayOf("settings", "put", "global", "captive_portal_http_url", CAPTIVE_PORTAL_CN_HTTP), 5L)
                execShizukuProcess(arrayOf("settings", "put", "global", "captive_portal_https_url", CAPTIVE_PORTAL_CN_HTTPS), 5L)
            } else {
                error("Missing WRITE_SECURE_SETTINGS permission")
            }
            Unit
        }
    }

    suspend fun disablePrivateDns(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cr = context.contentResolver
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED) {
                Settings.Global.putString(cr, "private_dns_mode", "off")
            } else if (isShizukuReady()) {
                execShizukuProcess(arrayOf("settings", "put", "global", "private_dns_mode", "off"), 5L)
            } else {
                error("Missing WRITE_SECURE_SETTINGS permission")
            }
            Unit
        }
    }

    // --- Strictly Whitelisted Read-Only System Diagnostic Collectors ---

    fun collectRecentProcessExitReasons(context: Context): List<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        val am = context.getSystemService<ActivityManager>() ?: return emptyList()
        val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
        return runCatching {
            am.getHistoricalProcessExitReasons(context.packageName, 0, 5).map { info ->
                val reasonName = exitReasonToString(info.reason)
                val ts = fmt.format(Date(info.timestamp))
                val pssMb = info.pss / 1024L
                val desc = info.description?.take(80).orEmpty()
                "$ts [${info.processName}] reason=$reasonName, status=${info.status}, pss=${pssMb}MB ${if (desc.isNotBlank()) "($desc)" else ""}".trim()
            }
        }.getOrDefault(emptyList())
    }

    suspend fun dumpSystemNetworkAndRoutes(context: Context): String = withContext(Dispatchers.IO) {
        val sb = StringBuilder()

        // 1. If Shizuku is live, also grab concise `ip rule` & `ip route`
        if (isShizukuReady()) {
            runCatching {
                val rules = execShizukuProcess(arrayOf("ip", "rule", "show"), 4L)
                if (rules.isNotBlank()) {
                    sb.appendLine("=== ip rule ===")
                    rules.lineSequence().take(20).forEach { sb.appendLine(it) }
                }
                val routes = execShizukuProcess(arrayOf("ip", "route", "show", "table", "main"), 4L)
                if (routes.isNotBlank()) {
                    sb.appendLine("=== ip route (main) ===")
                    routes.lineSequence().take(25).forEach { sb.appendLine(it) }
                }
            }
        }

        // 2. `dumpsys connectivity` works permanently with DUMP permission (even without Shizuku!)
        val rawConnDump = runReadOnlyCommand(context, arrayOf("dumpsys", "connectivity"), timeoutSec = 5L)
        if (rawConnDump.isNotBlank()) {
            sb.appendLine("=== dumpsys connectivity (filtered) ===")
            val relevantKeywords = listOf(
                "Active default network",
                "NetworkAgentInfo",
                "LinkAddresses:",
                "DnsAddresses:",
                "Routes:",
                "Domains:",
                "HttpProxy:",
                "Validated",
                "CAPTIVE_PORTAL",
                "PrivateDns",
                "UnderlyingNetworks",
            )
            var count = 0
            for (line in rawConnDump.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                if (relevantKeywords.any { trimmed.contains(it, ignoreCase = true) }) {
                    sb.appendLine(trimmed.take(240))
                    count++
                    if (count >= 45) break
                }
            }
        }

        sb.toString().trim()
    }

    suspend fun readSystemAppErrorLogs(
        context: Context,
        keyword: String,
    ): List<String> = withContext(Dispatchers.IO) {
        val raw = runReadOnlyCommand(
            context = context,
            cmd = arrayOf("logcat", "-d", "-v", "time", "-t", "350", "*:W"),
            timeoutSec = 5L,
        )
        if (raw.isBlank()) return@withContext emptyList()

        val kw = keyword.trim().lowercase(Locale.ROOT)
        val lines = raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.startsWith("---------") }
            .filter { line ->
                if (kw.isEmpty()) true
                else line.lowercase(Locale.ROOT).contains(kw)
            }
            .toList()

        // If strict keyword matched nothing, fall back to common network/SSL/crash keywords
        val effective = if (lines.isNotEmpty() || kw.isEmpty()) {
            lines
        } else {
            val netErrTokens = listOf("ssl", "cert", "tls", "dns", "socket", "cronet", "okhttp", "exoplayer", "http", "exception", "fatal")
            raw.lineSequence()
                .map { it.trim() }
                .filter { l -> netErrTokens.any { l.contains(it, ignoreCase = true) } }
                .toList()
        }

        effective.takeLast(30).map { it.take(240) }
    }

    private fun isShizukuReady(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        return runCatching {
            Shizuku.pingBinder() && !Shizuku.isPreV11() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    private fun runReadOnlyCommand(
        context: Context,
        cmd: Array<String>,
        timeoutSec: Long,
    ): String {
        if (isShizukuReady()) {
            val out = runCatching { execShizukuProcess(cmd, timeoutSec) }.getOrDefault("")
            if (out.isNotBlank()) return out
        }
        return runCatching {
            val proc = ProcessBuilder(*cmd)
                .redirectErrorStream(true)
                .start()
            val text = proc.inputStream.bufferedReader().use { reader ->
                val sb = StringBuilder()
                var chars = 0
                val buf = CharArray(4096)
                while (chars < 131_072) {
                    val n = reader.read(buf)
                    if (n <= 0) break
                    sb.append(buf, 0, n)
                    chars += n
                }
                sb.toString()
            }
            proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            runCatching { proc.destroy() }
            text
        }.getOrDefault("")
    }

    private fun execShizukuProcess(cmd: Array<String>, timeoutSec: Long): String {
        val newProcMethod = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java,
        ).apply { isAccessible = true }

        val proc = newProcMethod.invoke(null, cmd, null, null) as Process
        return try {
            // Drain stderr concurrently so the remote pipe never deadlocks on verbose OEM output
            val errThread = Thread {
                runCatching { proc.errorStream.bufferedReader().use { it.readText() } }
            }.apply { isDaemon = true; start() }
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            runCatching { errThread.join(300L) }
            out
        } finally {
            runCatching { proc.destroy() }
        }
    }

    private fun exitReasonToString(reason: Int): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "UNKNOWN($reason)"
        return when (reason) {
            ApplicationExitInfo.REASON_ANR -> "ANR"
            ApplicationExitInfo.REASON_CRASH -> "JVM_CRASH"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE_CRASH"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_CPU_OR_RAM"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY_KILLER_OOM"
            ApplicationExitInfo.REASON_OTHER -> "SYSTEM_OTHER"
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
            ApplicationExitInfo.REASON_SIGNALED -> "OS_SIGNAL_KILL"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_OR_ROM_FORCE_STOP"
            ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
            else -> "CODE_$reason"
        }
    }
}
