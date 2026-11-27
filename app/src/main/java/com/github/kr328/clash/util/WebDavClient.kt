package com.github.kr328.clash.util

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class WebDavConfig(
    val serverUrl: String,
    val username: String,
    val password: String,
    val remoteDir: String,
)

object WebDavClient {
    private fun authHeader(config: WebDavConfig): String {
        val raw = "${config.username}:${config.password}".toByteArray(Charsets.UTF_8)
        return "Basic " + Base64.encodeToString(raw, Base64.NO_WRAP)
    }

    private fun dirUrl(config: WebDavConfig): String {
        val base = config.serverUrl.trim().trimEnd('/')
        val dir = config.remoteDir.trim().trim('/')
        return if (dir.isEmpty()) "$base/" else "$base/$dir/"
    }

    suspend fun testConnection(config: WebDavConfig): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            ensureDirectory(config)
            val conn = URL(dirUrl(config)).openConnection() as HttpURLConnection
            conn.requestMethod = "PROPFIND"
            conn.setRequestProperty("Authorization", authHeader(config))
            conn.setRequestProperty("Depth", "0")
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            val code = conn.responseCode
            conn.disconnect()
            if (code in 200..299 || code == 207) {
                "Connected (HTTP $code)"
            } else {
                throw IllegalStateException("WebDAV HTTP $code")
            }
        }
    }

    private fun ensureDirectory(config: WebDavConfig) {
        if (config.remoteDir.isBlank()) return
        val conn = URL(dirUrl(config)).openConnection() as HttpURLConnection
        conn.requestMethod = "MKCOL"
        conn.setRequestProperty("Authorization", authHeader(config))
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        runCatching { conn.responseCode }
        conn.disconnect()
    }

    suspend fun upload(config: WebDavConfig, fileName: String, bytes: ByteArray): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            ensureDirectory(config)
            val target = dirUrl(config) + fileName
            val conn = URL(target).openConnection() as HttpURLConnection
            conn.requestMethod = "PUT"
            conn.doOutput = true
            conn.setRequestProperty("Authorization", authHeader(config))
            conn.setRequestProperty("Content-Type", "application/zip")
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            conn.disconnect()
            if (code !in 200..299) {
                throw IllegalStateException("Upload failed (HTTP $code)")
            }
            "Uploaded $fileName (${bytes.size / 1024} KiB)"
        }
    }

    suspend fun listZipBackups(config: WebDavConfig): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = URL(dirUrl(config)).openConnection() as HttpURLConnection
            conn.requestMethod = "PROPFIND"
            conn.setRequestProperty("Authorization", authHeader(config))
            conn.setRequestProperty("Depth", "1")
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            val code = conn.responseCode
            val body = if (code in 200..299 || code == 207) {
                conn.inputStream.bufferedReader().readText()
            } else {
                conn.disconnect()
                throw IllegalStateException("List failed (HTTP $code)")
            }
            conn.disconnect()

            val regex = Regex("<[^>]*href[^>]*>([^<]+)</[^>]*href>", RegexOption.IGNORE_CASE)
            regex.findAll(body)
                .map { it.groupValues[1].substringAfterLast('/') }
                .filter { it.endsWith(".zip", ignoreCase = true) }
                .distinct()
                .sortedDescending()
                .toList()
        }
    }

    suspend fun download(config: WebDavConfig, fileName: String): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            val target = dirUrl(config) + fileName
            val conn = URL(target).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.setRequestProperty("Authorization", authHeader(config))
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                throw IllegalStateException("Download failed (HTTP $code)")
            }
            val out = ByteArrayOutputStream()
            conn.inputStream.use { it.copyTo(out) }
            conn.disconnect()
            out.toByteArray()
        }
    }
}
