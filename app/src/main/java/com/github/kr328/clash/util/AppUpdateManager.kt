package com.github.kr328.clash.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Security
import androidx.core.content.FileProvider
import com.github.kr328.clash.BuildConfig
import com.github.kr328.clash.design.R
import com.github.kr328.clash.ui.HudDialogs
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
        "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases?per_page=25"
    private const val API_COMPARE_FMT =
        "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/compare/%s...%s"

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
            val allReleases = fetchPublishedReleases()
            val json = allReleases.firstOrNull() ?: fetchReleaseJson()
            val tagName = json.optString("tag_name", "").trim()
            if (tagName.isEmpty()) {
                throw IllegalStateException("GitHub Release 返回为空")
            }
            val title = json.optString("name", tagName).ifBlank { tagName }
            val rawBody = json.optString("body", "").trim()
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

            val aggregatedBody = buildCumulativeChangelog(
                allReleases = allReleases,
                currentTag = currentTag,
                latestTag = tagName,
                fallbackLatestBody = rawBody,
                hasUpdate = hasUpdate,
            )

            val releaseInfo = ReleaseInfo(
                tagName = tagName,
                title = title,
                body = aggregatedBody,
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
                HudDialogs.showCheckingUpdateDialog(
                    context = activity,
                    title = activity.getString(R.string.tv_check_update),
                    message = activity.getString(R.string.tv_update_checking),
                )
            }

            val result = fetchLatestRelease(activity)

            withContext(Dispatchers.Main) {
                runCatching { checkingDialog.dismiss() }
            }

            result.onFailure { err ->
                withContext(Dispatchers.Main) {
                    HudDialogs.showInfoActionDialog(
                        context = activity,
                        title = activity.getString(R.string.tv_update_check_failed),
                        message = activity.getString(
                            R.string.tv_update_check_failed_msg,
                            err.message ?: err.toString()
                        ),
                        icon = Icons.Rounded.ErrorOutline,
                        isError = true,
                        positiveLabel = activity.getString(R.string.tv_open_github_releases),
                        onPositive = {
                            LinkOpener.openUrl(
                                activity,
                                GITHUB_RELEASES_URL,
                                activity.getString(R.string.github_releases)
                            )
                        },
                    )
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
        val assetSummary = info.matchedAsset?.let {
            val mb = String.format(Locale.US, "%.1f MB", it.sizeBytes / (1024.0 * 1024.0))
            "${it.name} ($mb)"
        }
        val notes = info.body.takeIf { it.isNotBlank() }?.let {
            if (it.length > 2800) it.take(2800) + "\n…" else it
        }
        val asset = info.matchedAsset
        val positiveLabel = asset?.let {
            activity.getString(
                if (info.hasUpdate) R.string.tv_update_download_now else R.string.tv_update_redownload
            )
        }

        HudDialogs.showReleaseInfoDialog(
            context = activity,
            title = if (info.hasUpdate)
                activity.getString(R.string.tv_update_available_title, info.tagName)
            else
                activity.getString(R.string.tv_update_latest_title),
            hasUpdate = info.hasUpdate,
            currentTag = info.currentTag,
            latestTag = info.tagName,
            assetSummary = assetSummary,
            releaseNotes = notes,
            positiveLabel = positiveLabel,
            onPositive = asset?.let {
                { downloadAndInstallApk(activity, scope, it, info.htmlUrl) }
            },
            onOpenReleases = {
                LinkOpener.openUrl(
                    activity,
                    info.htmlUrl,
                    activity.getString(R.string.github_releases)
                )
            }
        )
    }

    private fun downloadAndInstallApk(
        activity: AppCompatActivity,
        scope: CoroutineScope,
        asset: ReleaseAsset,
        releaseHtmlUrl: String,
    ) {
        var downloadJob: Job? = null
        val progressCtrl = HudDialogs.showDownloadProgressDialog(
            context = activity,
            title = activity.getString(R.string.tv_update_downloading_title),
            initialStatus = activity.getString(R.string.tv_update_downloading_init, asset.name),
            onCancel = { downloadJob?.cancel() },
        )

        downloadJob = scope.launch {
            val outDir = File(activity.cacheDir, "updates").apply { mkdirs() }
            // Clean previous update apks
            outDir.listFiles()?.forEach { runCatching { it.delete() } }
            val targetApk = File(outDir, sanitizeApkFileName(asset.name))

            val downloadResult = withContext(Dispatchers.IO) {
                runCatching {
                    downloadFile(asset.downloadUrl, targetApk, asset.sizeBytes) { downloaded, total ->
                        val frac = if (total > 0) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
                        val statusText = if (frac != null) {
                            val pct = (frac * 100f).toInt().coerceIn(0, 100)
                            val dlMb = String.format(Locale.US, "%.1f", downloaded / (1024.0 * 1024.0))
                            val totMb = String.format(Locale.US, "%.1f", total / (1024.0 * 1024.0))
                            "${asset.name}\n$dlMb MB / $totMb MB ($pct%)"
                        } else {
                            val dlMb = String.format(Locale.US, "%.1f", downloaded / (1024.0 * 1024.0))
                            "${asset.name}\n$dlMb MB"
                        }
                        progressCtrl.update(statusText, frac)
                    }
                    targetApk
                }
            }

            withContext(Dispatchers.Main) {
                progressCtrl.dismiss()
            }

            downloadResult.onFailure { err ->
                if (err is CancellationException) return@onFailure
                runCatching { targetApk.delete() }
                withContext(Dispatchers.Main) {
                    HudDialogs.showInfoActionDialog(
                        context = activity,
                        title = activity.getString(R.string.tv_update_download_failed),
                        message = err.message ?: err.toString(),
                        icon = Icons.Rounded.ErrorOutline,
                        isError = true,
                        positiveLabel = activity.getString(R.string.tv_open_github_releases),
                        onPositive = {
                            LinkOpener.openUrl(
                                activity,
                                releaseHtmlUrl,
                                activity.getString(R.string.github_releases)
                            )
                        },
                    )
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
            HudDialogs.showInfoActionDialog(
                context = activity,
                title = activity.getString(R.string.tv_update_permission_title),
                message = activity.getString(R.string.tv_update_permission_msg),
                icon = Icons.Rounded.Security,
                positiveLabel = activity.getString(R.string.tv_open_install_permission),
                onPositive = {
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
                },
                neutralLabel = activity.getString(R.string.tv_update_try_install),
                onNeutral = {
                    launchInstallerIntent(activity, apkFile, releaseHtmlUrl)
                },
                negativeLabel = activity.getString(R.string.cancel),
            )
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
            HudDialogs.showInfoActionDialog(
                context = activity,
                title = activity.getString(R.string.tv_update_install_failed),
                message = e.message ?: e.toString(),
                icon = Icons.Rounded.ErrorOutline,
                isError = true,
                positiveLabel = activity.getString(R.string.tv_open_github_releases),
                onPositive = {
                    LinkOpener.openUrl(
                        activity,
                        releaseHtmlUrl,
                        activity.getString(R.string.github_releases)
                    )
                },
            )
        }
    }

    private fun fetchPublishedReleases(): List<JSONObject> {
        val listText = runCatching { httpGetText(API_LIST_RELEASES) }.getOrNull() ?: return emptyList()
        val arr = runCatching { JSONArray(listText) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<JSONObject>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (!obj.optBoolean("draft", false) && obj.optString("tag_name", "").isNotBlank()) {
                out.add(obj)
            }
        }
        return out
    }

    private fun buildCumulativeChangelog(
        allReleases: List<JSONObject>,
        currentTag: String,
        latestTag: String,
        fallbackLatestBody: String,
        hasUpdate: Boolean,
    ): String {
        val relevant = if (hasUpdate) {
            allReleases
                .filter { rel ->
                    val t = rel.optString("tag_name", "").trim()
                    t.isNotBlank() &&
                        compareVersionTags(t, currentTag) > 0 &&
                        compareVersionTags(t, latestTag) <= 0
                }
                .sortedWith { a, b ->
                    compareVersionTags(
                        b.optString("tag_name", ""),
                        a.optString("tag_name", "")
                    )
                }
        } else {
            allReleases.take(1)
        }

        // Check if GitHub Releases carry meaningful authored notes (not just bare Full Changelog URL)
        val sections = mutableListOf<String>()
        var anyMissingNotes = false
        for (rel in relevant) {
            val tag = rel.optString("tag_name", "").trim()
            val cleaned = stripBoilerplateChangelogLines(rel.optString("body", ""))
            if (cleaned.isNotBlank()) {
                sections.add("▸ $tag\n$cleaned")
            } else {
                anyMissingNotes = true
            }
        }

        // If all relevant releases have rich notes, return the combined multi-version summary directly
        if (sections.isNotEmpty() && !anyMissingNotes) {
            return sections.joinToString("\n\n")
        }

        // Otherwise query GitHub Compare API for exact commits between currentTag (or previous release) and latestTag
        val compareBase = if (hasUpdate && currentTag.isNotBlank() && !currentTag.equals("local", ignoreCase = true)) {
            currentTag
        } else {
            allReleases.getOrNull(1)?.optString("tag_name", "")?.trim().orEmpty()
        }

        val commitBullets = if (compareBase.isNotBlank() && compareBase != latestTag) {
            fetchCompareCommitSummary(compareBase, latestTag)
        } else {
            emptyList()
        }

        if (commitBullets.isNotEmpty()) {
            val header = if (hasUpdate && relevant.size > 1) {
                "▸ $currentTag → $latestTag (${relevant.size} 个版本 / ${commitBullets.size} 项更新)"
            } else {
                "▸ $latestTag"
            }
            return buildString {
                appendLine(header)
                commitBullets.forEach { line ->
                    appendLine("• $line")
                }
            }.trim()
        }

        if (sections.isNotEmpty()) {
            return sections.joinToString("\n\n")
        }

        return stripBoilerplateChangelogLines(fallbackLatestBody)
            .ifBlank { fallbackLatestBody }
    }

    private fun stripBoilerplateChangelogLines(raw: String): String {
        return raw.lines()
            .map { it.trim() }
            .filter { line ->
                line.isNotBlank() &&
                    !line.startsWith("**Full Changelog**", ignoreCase = true) &&
                    !line.startsWith("Full Changelog:", ignoreCase = true) &&
                    !line.equals("## What's Changed", ignoreCase = true)
            }
            .joinToString("\n")
    }

    private fun fetchCompareCommitSummary(baseTag: String, headTag: String): List<String> {
        return runCatching {
            val url = String.format(Locale.US, API_COMPARE_FMT, Uri.encode(baseTag), Uri.encode(headTag))
            val text = httpGetText(url)
            val root = JSONObject(text)
            val commits = root.optJSONArray("commits") ?: return@runCatching emptyList()
            val out = mutableListOf<String>()
            for (i in commits.length() - 1 downTo 0) {
                val item = commits.optJSONObject(i) ?: continue
                val commitObj = item.optJSONObject("commit") ?: continue
                val firstLine = commitObj.optString("message", "")
                    .lineSequence()
                    .firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (firstLine.isBlank()) continue
                if (firstLine.startsWith("Merge ", ignoreCase = true)) continue
                if (firstLine.startsWith("Bump version", ignoreCase = true)) continue
                out.add(firstLine)
                if (out.size >= 30) break
            }
            out
        }.getOrDefault(emptyList())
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
}
