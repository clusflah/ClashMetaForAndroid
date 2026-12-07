package com.github.kr328.clash.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.TimeUnit

object GeoFiles {
    val allDatabaseExtensions = setOf(".metadb", ".db", ".dat", ".mmdb")

    private val geoBaseNames = setOf("geoip", "geosite", "country", "asn")

    // Canonical filenames matching Mihomo core (constant/path.go) and bundled APK assets.
    // On Android's case-sensitive filesystem, having two files that differ only by case
    // (e.g. GeoIP.dat + geoip.dat) wastes storage and causes Mihomo's os.ReadDir() (ASCII order)
    // to keep loading the uppercase file even when the lowercase file is newer.
    private val canonicalNames = mapOf(
        "geoip.dat" to "GeoIP.dat",
        "geoip.metadb" to "geoip.metadb",
        "geoip.db" to "geoip.db",
        "geosite.dat" to "geosite.dat",
        "country.mmdb" to "Country.mmdb",
        "asn.mmdb" to "ASN.mmdb",
    )

    private const val MIN_VALID_DB_BYTES = 64L * 1024L

    // MaxMind DB specification metadata marker: 0xAB 0xCD 0xEF "MaxMind.com"
    private val MMDB_METADATA_MARKER = byteArrayOf(
        0xAB.toByte(), 0xCD.toByte(), 0xEF.toByte(),
        'M'.code.toByte(), 'a'.code.toByte(), 'x'.code.toByte(),
        'M'.code.toByte(), 'i'.code.toByte(), 'n'.code.toByte(),
        'd'.code.toByte(), '.'.code.toByte(), 'c'.code.toByte(),
        'o'.code.toByte(), 'm'.code.toByte(),
    )

    enum class GeoDownloadPreset(
        val fileName: String,
        val formatTag: String?,
        val description: String,
        val isMmdbFormat: Boolean,
        val defaultUrls: List<Pair<String, String>>, // (sourceLabel, url)
    ) {
        GeoIpMetadb(
            fileName = "geoip.metadb",
            formatTag = "MMDB",
            description = "默认 MMDB 模式，体积较小 (约 8.5 MB)",
            isMmdbFormat = true,
            defaultUrls = listOf(
                "GitHub 官方源" to "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geoip.metadb",
                "jsDelivr 镜像" to "https://testingcf.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geoip.metadb",
                "jsDelivr 备用" to "https://cdn.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geoip.metadb",
            ),
        ),
        GeoIpDat(
            fileName = "GeoIP.dat",
            formatTag = "Geodata",
            description = "Geodata 模式使用 (约 17 MB)",
            isMmdbFormat = false,
            defaultUrls = listOf(
                "GitHub 官方源" to "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geoip.dat",
                "jsDelivr 镜像" to "https://testingcf.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geoip.dat",
                "jsDelivr 备用" to "https://cdn.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geoip.dat",
            ),
        ),
        GeoSiteDat(
            fileName = "geosite.dat",
            formatTag = "Geodata",
            description = "域名分流规则数据库 (约 4.4 MB)",
            isMmdbFormat = false,
            defaultUrls = listOf(
                "GitHub 官方源" to "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geosite.dat",
                "jsDelivr 镜像" to "https://testingcf.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geosite.dat",
                "jsDelivr 备用" to "https://cdn.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geosite.dat",
            ),
        ),
        CountryMmdb(
            fileName = "Country.mmdb",
            formatTag = "MMDB",
            description = "MaxMind 国家/地区 MMDB 数据库 (约 7.7 MB)",
            isMmdbFormat = true,
            defaultUrls = listOf(
                "GitHub 官方源" to "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/country.mmdb",
                "jsDelivr 镜像" to "https://testingcf.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/country.mmdb",
                "jsDelivr 备用" to "https://cdn.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/country.mmdb",
            ),
        ),
        AsnMmdb(
            fileName = "ASN.mmdb",
            formatTag = "MMDB",
            description = "GeoLite2 IP 自治系统号 (ASN) 数据库 (约 9.1 MB)",
            isMmdbFormat = true,
            defaultUrls = listOf(
                "GitHub 官方源" to "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/GeoLite2-ASN.mmdb",
                "jsDelivr 镜像" to "https://testingcf.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/GeoLite2-ASN.mmdb",
                "jsDelivr 备用" to "https://cdn.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/GeoLite2-ASN.mmdb",
            ),
        ),
    }

    data class DownloadProgress(
        val preset: GeoDownloadPreset,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val sourceLabel: String,
    )

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun canonicalNameFor(fileName: String): String {
        return canonicalNames[fileName.lowercase(Locale.ROOT)] ?: fileName
    }

    /**
     * Returns a short format tag for GeoIP database files to distinguish Geodata mode vs MMDB mode.
     */
    fun geoIpFormatTag(fileName: String): String? {
        return when (fileName.lowercase(Locale.ROOT)) {
            "geoip.dat" -> "Geodata"
            "geoip.metadb", "geoip.db" -> "MMDB"
            else -> null
        }
    }

    /**
     * Downloads [preset] into [dir] with automatic fallback across custom URL, official GitHub release,
     * and jsDelivr mirrors. Validates the downloaded database before atomically replacing any existing file
     * and cleaning up case-variant duplicates.
     */
    suspend fun downloadToDir(
        dir: File,
        preset: GeoDownloadPreset,
        customUrl: String? = null,
        onProgress: (DownloadProgress) -> Unit = {},
    ): Result<File> = withContext(Dispatchers.IO) {
        dir.mkdirs()

        val candidates = buildList {
            val cleanedCustom = customUrl?.trim().orEmpty()
            if (cleanedCustom.startsWith("http://", ignoreCase = true) ||
                cleanedCustom.startsWith("https://", ignoreCase = true)
            ) {
                add("自定义链接" to cleanedCustom)
            }
            preset.defaultUrls.forEach { entry ->
                if (none { it.second == entry.second }) {
                    add(entry)
                }
            }
        }

        val tempFile = File(dir, "${preset.fileName}.dl.tmp")
        var lastError: Throwable? = null

        for ((sourceLabel, url) in candidates) {
            currentCoroutineContext().ensureActive()
            var activeCall: Call? = null
            try {
                if (tempFile.exists()) tempFile.delete()
                onProgress(
                    DownloadProgress(
                        preset = preset,
                        downloadedBytes = 0L,
                        totalBytes = -1L,
                        sourceLabel = sourceLabel,
                    )
                )

                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "ClashMetaForAndroid")
                    .build()
                val call = httpClient.newCall(request)
                activeCall = call

                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("HTTP ${response.code}")
                    }
                    val contentType = response.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                    if (contentType.startsWith("text/html")) {
                        throw IllegalStateException("返回内容为网页而非数据库文件")
                    }
                    val body = response.body ?: throw IllegalStateException("响应体为空")
                    val totalBytes = body.contentLength()

                    BufferedInputStream(body.byteStream(), 16 * 1024).use { ins ->
                        FileOutputStream(tempFile).use { outs ->
                            val buffer = ByteArray(16 * 1024)
                            var downloaded = 0L
                            var lastEmitTime = 0L

                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = ins.read(buffer)
                                if (read < 0) break
                                outs.write(buffer, 0, read)
                                downloaded += read

                                val now = System.currentTimeMillis()
                                if (now - lastEmitTime >= 100L) {
                                    lastEmitTime = now
                                    onProgress(
                                        DownloadProgress(
                                            preset = preset,
                                            downloadedBytes = downloaded,
                                            totalBytes = totalBytes,
                                            sourceLabel = sourceLabel,
                                        )
                                    )
                                }
                            }
                            outs.flush()
                            onProgress(
                                DownloadProgress(
                                    preset = preset,
                                    downloadedBytes = downloaded,
                                    totalBytes = if (totalBytes > 0) totalBytes else downloaded,
                                    sourceLabel = sourceLabel,
                                )
                            )
                        }
                    }
                }

                validateDownloadedFile(tempFile, preset)

                removeCaseVariants(dir, preset.fileName)
                val targetFile = File(dir, preset.fileName)
                if (targetFile.exists()) {
                    targetFile.delete()
                }
                if (!tempFile.renameTo(targetFile)) {
                    tempFile.copyTo(targetFile, overwrite = true)
                    tempFile.delete()
                }
                return@withContext Result.success(targetFile)
            } catch (ce: CancellationException) {
                runCatching { activeCall?.cancel() }
                runCatching { tempFile.delete() }
                throw ce
            } catch (t: Throwable) {
                runCatching { activeCall?.cancel() }
                runCatching { tempFile.delete() }
                lastError = IllegalStateException("$sourceLabel: ${t.message ?: t.javaClass.simpleName}", t)
            }
        }

        Result.failure(lastError ?: IllegalStateException("所有下载源均失败"))
    }

    private fun validateDownloadedFile(file: File, preset: GeoDownloadPreset) {
        if (!file.isFile || file.length() < MIN_VALID_DB_BYTES) {
            throw IllegalStateException("文件体积异常 (${file.length()} B)")
        }

        // Reject HTML or JSON error payloads accidentally saved as database
        val head = ByteArray(32)
        val headLen = file.inputStream().use { it.read(head) }.coerceAtLeast(0)
        val headStr = String(head, 0, headLen, Charsets.UTF_8).trimStart().lowercase(Locale.ROOT)
        if (headStr.startsWith("<!doctype") || headStr.startsWith("<html") || headStr.startsWith("{\"error")) {
            throw IllegalStateException("下载内容不是有效的 Geo 数据库")
        }

        if (preset.isMmdbFormat && !containsMmdbMetadataMarker(file)) {
            throw IllegalStateException("MMDB 数据库校验失败")
        }
    }

    private fun containsMmdbMetadataMarker(file: File): Boolean {
        val tailLen = minOf(file.length(), 131_072L).toInt()
        if (tailLen < MMDB_METADATA_MARKER.size) return false
        val tail = ByteArray(tailLen)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(file.length() - tailLen)
            raf.readFully(tail)
        }
        val limit = tail.size - MMDB_METADATA_MARKER.size
        outer@ for (i in limit downTo 0) {
            for (j in MMDB_METADATA_MARKER.indices) {
                if (tail[i + j] != MMDB_METADATA_MARKER[j]) continue@outer
            }
            return true
        }
        return false
    }

    /**
     * Merges any Geo database files in [dir] that share the same lowercase filename
     * (e.g. `GeoIP.dat` and `geoip.dat`), keeping the newest non-empty file and normalizing
     * its name to the canonical casing.
     */
    fun deduplicateCaseVariants(dir: File) {
        val entries = dir.listFiles()?.filter { it.isFile } ?: return
        val geoFiles = entries.filter { file ->
            val dotIdx = file.name.lastIndexOf('.')
            if (dotIdx <= 0) return@filter false
            val base = file.name.substring(0, dotIdx).lowercase(Locale.ROOT)
            val ext = file.name.substring(dotIdx).lowercase(Locale.ROOT)
            base in geoBaseNames && ext in allDatabaseExtensions
        }

        val grouped = geoFiles.groupBy { it.name.lowercase(Locale.ROOT) }
        for ((lowerName, group) in grouped) {
            val canonical = canonicalNames[lowerName] ?: continue
            val nonEmpty = group.filter { it.length() > 0L }

            for (emptyFile in group) {
                if (emptyFile.length() == 0L) {
                    runCatching { emptyFile.delete() }
                }
            }

            if (nonEmpty.isEmpty()) continue

            val winner = nonEmpty.maxWith(
                compareBy<File> { it.lastModified() }
                    .thenBy { it.name == canonical }
                    .thenBy { it.length() }
            )

            for (other in nonEmpty) {
                if (other != winner) {
                    runCatching { other.delete() }
                }
            }

            if (winner.name != canonical) {
                val target = File(dir, canonical)
                if (!target.exists()) {
                    runCatching { winner.renameTo(target) }
                }
            }
        }
    }

    /**
     * Removes any file in [dir] matching [canonicalName] case-insensitively except [canonicalName] itself.
     */
    fun removeCaseVariants(dir: File, canonicalName: String) {
        val entries = dir.listFiles()?.filter { it.isFile } ?: return
        for (file in entries) {
            if (file.name.equals(canonicalName, ignoreCase = true) && file.name != canonicalName) {
                runCatching { file.delete() }
            }
        }
    }
}
