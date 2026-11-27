package com.github.kr328.clash.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.github.kr328.clash.BuildConfig
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.TvFocusController
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

object AppUpdateManager {
    const val GITHUB_OWNER = "clusflah"
    const val GITHUB_REPO = "ClashMetaForAndroid"
    const val GITHUB_REPO_URL = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO"
    const val GITHUB_RELEASES_URL = "$GITHUB_REPO_URL/releases"

    private const val API_LATEST_RELEASE =
        "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
    private const val API_LIST_RELEASES =
        "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases?per_page=10"

    data class ReleaseAsset(
        val name: String,
        val downloadUrl: String,
        val sizeBytes: Long,
    )

    data class ReleaseInfo(
        val tagName: String,
        val title: String,
        val body: String,
        val htmlUrl: String,
        val publishedAt: String,
        val matchedAsset: ReleaseAsset?,
        val hasUpdate: Boolean,
        val currentTag: String,
    )

    @Volatile
    var cachedRelease: ReleaseInfo? = null
        private set

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun currentReleaseTag(): String = BuildConfig.TV_RELEASE_TAG

    fun primaryAbi(): String = Build.SUPPORTED_ABIS.firstOrNull() ?: "universal"

    fun promptReleaseDialog(
        activity: AppCompatActivity,
        scope: CoroutineScope,
        info: ReleaseInfo,
    ) {
        showReleaseDialog(activity, scope, info)
    }

    suspend fun fetchLatestRelease(context: Context): Result<ReleaseInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val json = fetchReleaseJson()
            val tagName = json.optString("tag_name", "").trim()
            if (tagName.isEmpty()) {
                throw IllegalStateException("GitHub Release 返回为空")
            }
            val title = json.optString("name", tagName).ifBlank { tagName }
            val body = json.optString("body", "").trim()
            val htmlUrl = json.optString("html_url", GITHUB_RELEASES_URL).ifBlank { GITHUB_RELEASES_URL }
            val publishedAt = json.optString("published_at", "")

            val assets = mutableListOf<ReleaseAsset>()
            val arr = json.optJSONArray("assets") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name", "")
                val url = obj.optString("browser_download_url", "")
                val size = obj.optLong("size", 0L)
                if (name.endsWith(".apk", ignoreCase = true) && url.isNotBlank()) {
                    assets.add(ReleaseAsset(name, url, size))
                }
            }

            val matched = selectBestApkAsset(context, assets)
            val currentTag = currentReleaseTag()
            val hasUpdate = compareVersionTags(tagName, currentTag) > 0

            val releaseInfo = ReleaseInfo(
                tagName = tagName,
                title = title,
                body = body,
                htmlUrl = htmlUrl,
                publishedAt = publishedAt,
                matchedAsset = matched,
                hasUpdate = hasUpdate,
                currentTag = currentTag,
            )
            cachedRelease = releaseInfo
            releaseInfo
        }
    }

    fun checkAndPromptUpdate(activity: AppCompatActivity, scope: CoroutineScope) {
        scope.launch {
            val checkingDialog = withContext(Dispatchers.Main) {
                val d = MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.tv_check_update)
                    .setMessage(R.string.tv_update_checking)
                    .setCancelable(true)
                    .show()
                TvFocusController.enhanceShownDialog(d)
                d
            }

            val result = fetchLatestRelease(activity)

            withContext(Dispatchers.Main) {
                runCatching { checkingDialog.dismiss() }
            }

            result.onFailure { err ->
                withContext(Dispatchers.Main) {
                    val d = MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.tv_update_check_failed)
                        .setMessage(
                            activity.getString(
                                R.string.tv_update_check_failed_msg,
                                err.message ?: err.toString()
                            )
                        )
                        .setPositiveButton(R.string.tv_open_github_releases) { _, _ ->
                            LinkOpener.openUrl(
                                activity,
                                GITHUB_RELEASES_URL,
                                activity.getString(R.string.github_releases)
                            )
                        }
                        .setNegativeButton(R.string.close, null)
                        .show()
                    TvFocusController.enhanceShownDialog(d)
                }
            }.onSuccess { info ->
                withContext(Dispatchers.Main) {
                    showReleaseDialog(activity, scope, info)
                }
            }
        }
    }

    private fun showReleaseDialog(
        activity: AppCompatActivity,
        scope: CoroutineScope,
        info: ReleaseInfo,
    ) {
        val assetText = info.matchedAsset?.let {
            val mb = String.format(Locale.US, "%.1f MB", it.sizeBytes / (1024.0 * 1024.0))
            "\nAPK: ${it.name} ($mb)"
        } ?: ""

        val notes = info.body.takeIf { it.isNotBlank() }?.let {
            val trimmed = if (it.length > 900) it.take(900) + "\n…" else it
            "\n\n$trimmed"
        } ?: ""

        val msg = if (info.hasUpdate) {
            activity.getString(
                R.string.tv_update_available_msg,
                info.currentTag,
                info.tagName
            ) + assetText + notes
        } else {
            activity.getString(
                R.string.tv_update_latest_msg,
                info.currentTag,
                info.tagName
            ) + assetText + notes
        }

        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle(
                if (info.hasUpdate)
                    activity.getString(R.string.tv_update_available_title, info.tagName)
                else
                    activity.getString(R.string.tv_update_latest_title)
            )
            .setMessage(msg)
            .setNeutralButton(R.string.tv_open_github_releases) { _, _ ->
                LinkOpener.openUrl(
                    activity,
                    info.htmlUrl,
                    activity.getString(R.string.github_releases)
                )
            }
            .setNegativeButton(R.string.close, null)

        val asset = info.matchedAsset
        if (asset != null) {
            val positiveLabel = if (info.hasUpdate) {
                R.string.tv_update_download_now
            } else {
                R.string.tv_update_redownload
            }
            builder.setPositiveButton(positiveLabel) { _, _ ->
                downloadAndInstallApk(activity, scope, asset, info.htmlUrl)
            }
        }

        val dialog = builder.show()
        TvFocusController.enhanceShownDialog(dialog)
    }

    private fun downloadAndInstallApk(
        activity: AppCompatActivity,
        scope: CoroutineScope,
        asset: ReleaseAsset,
        releaseHtmlUrl: String,
    ) {
        val pad = dpInt(activity, 20f)
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dpInt(activity, 14f), pad, dpInt(activity, 8f))
        }
        val statusView = TextView(activity).apply {
            text = activity.getString(R.string.tv_update_downloading_init, asset.name)
            textSize = 14f
        }
        val progressBar = ProgressBar(
            activity,
            null,
            android.R.attr.progressBarStyleHorizontal
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dpInt(activity, 12f)
            }
            max = 100
            isIndeterminate = true
        }
        container.addView(statusView)
        container.addView(progressBar)

        var downloadJob: Job? = null
        val dialog: AlertDialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.tv_update_downloading_title)
            .setView(container)
            .setCancelable(false)
            .setNegativeButton(R.string.cancel) { _, _ ->
                downloadJob?.cancel()
            }
            .show()
        TvFocusController.enhanceShownDialog(dialog)

        downloadJob = scope.launch {
            val outDir = File(activity.cacheDir, "updates").apply { mkdirs() }
            // Clean previous update apks
            outDir.listFiles()?.forEach { runCatching { it.delete() } }
            val targetApk = File(outDir, sanitizeApkFileName(asset.name))

            val downloadResult = withContext(Dispatchers.IO) {
                runCatching {
                    downloadFile(asset.downloadUrl, targetApk, asset.sizeBytes) { downloaded, total ->
                        val pct = if (total > 0) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else -1
                        statusView.post {
                            if (pct >= 0) {
                                progressBar.isIndeterminate = false
                                progressBar.progress = pct
                                val dlMb = String.format(Locale.US, "%.1f", downloaded / (1024.0 * 1024.0))
                                val totMb = String.format(Locale.US, "%.1f", total / (1024.0 * 1024.0))
                                statusView.text = "${asset.name}\n$dlMb MB / $totMb MB ($pct%)"
                            } else {
                                val dlMb = String.format(Locale.US, "%.1f", downloaded / (1024.0 * 1024.0))
                                statusView.text = "${asset.name}\n$dlMb MB"
                            }
                        }
                    }
                    targetApk
                }
            }

            withContext(Dispatchers.Main) {
                runCatching { dialog.dismiss() }
            }

            downloadResult.onFailure { err ->
                if (err is CancellationException) return@onFailure
                runCatching { targetApk.delete() }
                withContext(Dispatchers.Main) {
                    val errDialog = MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.tv_update_download_failed)
                        .setMessage(err.message ?: err.toString())
                        .setPositiveButton(R.string.tv_open_github_releases) { _, _ ->
                            LinkOpener.openUrl(
                                activity,
                                releaseHtmlUrl,
                                activity.getString(R.string.github_releases)
                            )
                        }
                        .setNegativeButton(R.string.close, null)
                        .show()
                    TvFocusController.enhanceShownDialog(errDialog)
                }
            }.onSuccess { apkFile ->
                withContext(Dispatchers.Main) {
                    triggerApkInstall(activity, apkFile, releaseHtmlUrl)
                }
            }
        }
    }

    private fun triggerApkInstall(activity: AppCompatActivity, apkFile: File, releaseHtmlUrl: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            val d = MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.tv_update_permission_title)
                .setMessage(R.string.tv_update_permission_msg)
                .setPositiveButton(R.string.tv_open_install_permission) { _, _ ->
                    val permIntent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching {
                        activity.startActivity(permIntent)
                    }.onFailure {
                        Toast.makeText(
                            activity,
                            R.string.tv_update_permission_fallback,
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                .setNeutralButton(R.string.tv_update_try_install) { _, _ ->
                    launchInstallerIntent(activity, apkFile, releaseHtmlUrl)
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            TvFocusController.enhanceShownDialog(d)
            return
        }

        launchInstallerIntent(activity, apkFile, releaseHtmlUrl)
    }

    private fun launchInstallerIntent(
        activity: AppCompatActivity,
        apkFile: File,
        releaseHtmlUrl: String
    ) {
        try {
            val uri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.update.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
        } catch (e: Exception) {
            val d = MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.tv_update_install_failed)
                .setMessage(e.message ?: e.toString())
                .setPositiveButton(R.string.tv_open_github_releases) { _, _ ->
                    LinkOpener.openUrl(
                        activity,
                        releaseHtmlUrl,
                        activity.getString(R.string.github_releases)
                    )
                }
                .setNegativeButton(R.string.close, null)
                .show()
            TvFocusController.enhanceShownDialog(d)
        }
    }

    private fun fetchReleaseJson(): JSONObject {
        val latest = runCatching { httpGetText(API_LATEST_RELEASE) }.getOrNull()
        if (!latest.isNullOrBlank()) {
            return JSONObject(latest)
        }
        val listText = httpGetText(API_LIST_RELEASES)
        val arr = JSONArray(listText)
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (!obj.optBoolean("draft", false)) {
                return obj
            }
        }
        throw IllegalStateException("未找到可用的 GitHub Release")
    }

    private fun httpGetText(urlStr: String): String {
        val req = Request.Builder()
            .url(urlStr)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "CMFA-Pro/${BuildConfig.VERSION_NAME}")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code}")
            }
            return resp.body?.string().orEmpty()
        }
    }

    private suspend fun downloadFile(
        urlStr: String,
        target: File,
        expectedSize: Long,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ) {
        val req = Request.Builder()
            .url(urlStr)
            .header("Accept", "application/octet-stream")
            .header("User-Agent", "CMFA-Pro/${BuildConfig.VERSION_NAME}")
            .build()
        val call = httpClient.newCall(req)
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("下载失败: HTTP ${resp.code}")
                }
                val body = resp.body ?: throw IllegalStateException("下载响应体为空")
                val total = body.contentLength().takeIf { it > 0L } ?: expectedSize
                BufferedInputStream(body.byteStream(), 32 * 1024).use { input ->
                    FileOutputStream(target).use { output ->
                        val buf = ByteArray(32 * 1024)
                        var downloaded = 0L
                        var lastReport = 0L
                        while (true) {
                            if (!kotlinx.coroutines.currentCoroutineContext().isActive) {
                                call.cancel()
                                throw CancellationException("Download cancelled")
                            }
                            val read = input.read(buf)
                            if (read == -1) break
                            output.write(buf, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastReport >= 150L || downloaded == total) {
                                lastReport = now
                                onProgress(downloaded, total)
                            }
                        }
                        output.flush()
                    }
                }
            }
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        }
    }

    private fun selectBestApkAsset(
        context: Context,
        assets: List<ReleaseAsset>,
    ): ReleaseAsset? {
        if (assets.isEmpty()) return null
        val isAlpha = context.packageName.endsWith(".alpha", ignoreCase = true)
        val flavorKeyword = if (isAlpha) "alpha" else "meta"
        val flavorAssets = assets.filter { it.name.contains(flavorKeyword, ignoreCase = true) }
            .ifEmpty { assets }

        for (abi in Build.SUPPORTED_ABIS) {
            val match = flavorAssets.firstOrNull { it.name.contains(abi, ignoreCase = true) }
            if (match != null) return match
        }
        return flavorAssets.firstOrNull { it.name.contains("universal", ignoreCase = true) }
            ?: flavorAssets.firstOrNull()
    }

    /**
     * Compares release tags like "v2.11.37-tv2" vs "v2.11.37-tv1" or "v2.12.0".
     * Returns > 0 if [remote] is newer than [local].
     */
    internal fun compareVersionTags(remote: String, local: String): Int {
        val r = parseTag(remote)
        val l = parseTag(local)
        val maxBase = maxOf(r.base.size, l.base.size)
        for (i in 0 until maxBase) {
            val rv = r.base.getOrElse(i) { 0 }
            val lv = l.base.getOrElse(i) { 0 }
            if (rv != lv) return rv.compareTo(lv)
        }
        return r.tvRev.compareTo(l.tvRev)
    }

    private data class ParsedVersion(val base: List<Int>, val tvRev: Int)

    private fun parseTag(tag: String): ParsedVersion {
        val cleaned = tag.trim().removePrefix("v").removePrefix("V")
        val regex = Regex("""^(\d+(?:\.\d+)*)(?:[^0-9]*tv(\d+))?""", RegexOption.IGNORE_CASE)
        val match = regex.find(cleaned)
        if (match == null) {
            return ParsedVersion(listOf(0), 0)
        }
        val baseParts = match.groupValues[1].split('.').mapNotNull { it.toIntOrNull() }
        val tvRev = match.groupValues[2].toIntOrNull() ?: 0
        return ParsedVersion(baseParts, tvRev)
    }

    private fun sanitizeApkFileName(name: String): String {
        val cleaned = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return if (cleaned.endsWith(".apk", ignoreCase = true)) cleaned else "$cleaned.apk"
    }

    private fun dpInt(context: Context, dp: Float): Int {
        return (TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp,
            context.resources.displayMetrics
        ) + 0.5f).toInt()
    }
}
