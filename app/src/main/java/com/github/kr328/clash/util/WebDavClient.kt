package com.github.kr328.clash.util

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

data class WebDavConfig(
    val serverUrl: String,
    val username: String,
    val password: String,
    val remoteDir: String,
)

object WebDavClient {
    private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()
    private val ZIP_MEDIA_TYPE = "application/zip".toMediaType()

    private const val PROPFIND_XML =
        """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:displayname/><d:resourcetype/></d:prop></d:propfind>"""

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private fun authHeader(config: WebDavConfig): String =
        Credentials.basic(config.username, config.password, Charsets.UTF_8)

    /**
     * Parses a user-entered WebDAV URL safely, encoding spaces and non-ASCII path segments
     * (e.g. "https://host:5006/Resilio Sync/cmfa-pro") while avoiding double-encoding "%20".
     */
    private fun parseBaseUrl(rawUrl: String): HttpUrl {
        val trimmed = rawUrl.trim().trimEnd('/')
        val withScheme = if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            trimmed
        } else {
            "https://$trimmed"
        }

        // Fast path if already a valid RFC 3986 URL
        withScheme.toHttpUrlOrNull()?.let { return it }

        // Encode raw spaces / Unicode segments cleanly
        val schemeSep = withScheme.indexOf("://")
        require(schemeSep > 0) { "Invalid server URL" }
        val scheme = withScheme.substring(0, schemeSep).lowercase()
        val rest = withScheme.substring(schemeSep + 3)
        val slashIdx = rest.indexOf('/')
        val authority = if (slashIdx >= 0) rest.substring(0, slashIdx) else rest
        val rawPath = if (slashIdx >= 0) rest.substring(slashIdx) else ""

        val hostPort = authority.split(':')
        val host = hostPort[0]
        val port = hostPort.getOrNull(1)?.toIntOrNull()

        val builder = HttpUrl.Builder()
            .scheme(scheme)
            .host(host)
        if (port != null) {
            builder.port(port)
        }
        rawPath.split('/')
            .filter { it.isNotEmpty() }
            .forEach { seg ->
                val decoded = runCatching { URLDecoder.decode(seg, "UTF-8") }.getOrDefault(seg)
                builder.addPathSegment(decoded)
            }
        return builder.build()
    }

    private fun dirHttpUrl(config: WebDavConfig, extraSegments: List<String> = emptyList()): HttpUrl {
        val base = parseBaseUrl(config.serverUrl)
        val builder = base.newBuilder()
        config.remoteDir.trim().trim('/')
            .split('/')
            .filter { it.isNotEmpty() }
            .forEach { seg ->
                val decoded = runCatching { URLDecoder.decode(seg, "UTF-8") }.getOrDefault(seg)
                builder.addPathSegment(decoded)
            }
        extraSegments.forEach { seg -> builder.addPathSegment(seg) }
        // Trailing slash for collection URLs when no file name is appended
        if (extraSegments.isEmpty()) {
            builder.addPathSegment("")
        }
        return builder.build()
    }

    private fun ensureDirectories(config: WebDavConfig) {
        val dirParts = config.remoteDir.trim().trim('/')
            .split('/')
            .filter { it.isNotEmpty() }
        if (dirParts.isEmpty()) return

        val base = parseBaseUrl(config.serverUrl)
        val auth = authHeader(config)
        val accumulated = mutableListOf<String>()
        for (part in dirParts) {
            accumulated.add(runCatching { URLDecoder.decode(part, "UTF-8") }.getOrDefault(part))
            val url = base.newBuilder().apply {
                accumulated.forEach { addPathSegment(it) }
                addPathSegment("")
            }.build()

            val req = Request.Builder()
                .url(url)
                .method("MKCOL", null)
                .header("Authorization", auth)
                .build()
            runCatching {
                client.newCall(req).execute().use { /* 201 Created, 405 Already Exists, etc. */ }
            }
        }
    }

    suspend fun testConnection(config: WebDavConfig): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            ensureDirectories(config)
            val req = Request.Builder()
                .url(dirHttpUrl(config))
                .method("PROPFIND", PROPFIND_XML.toRequestBody(XML_MEDIA_TYPE))
                .header("Authorization", authHeader(config))
                .header("Depth", "0")
                .build()

            client.newCall(req).execute().use { resp ->
                val code = resp.code
                if (code in 200..299 || code == 207) {
                    code
                } else {
                    throw IllegalStateException("HTTP $code ${resp.message}".trim())
                }
            }
        }
    }

    suspend fun upload(config: WebDavConfig, fileName: String, bytes: ByteArray): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            ensureDirectories(config)
            val targetUrl = dirHttpUrl(config, listOf(fileName))
            val req = Request.Builder()
                .url(targetUrl)
                .put(bytes.toRequestBody(ZIP_MEDIA_TYPE))
                .header("Authorization", authHeader(config))
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("HTTP ${resp.code} ${resp.message}".trim())
                }
                fileName
            }
        }
    }

    suspend fun listZipBackups(config: WebDavConfig): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            ensureDirectories(config)
            val req = Request.Builder()
                .url(dirHttpUrl(config))
                .method("PROPFIND", PROPFIND_XML.toRequestBody(XML_MEDIA_TYPE))
                .header("Authorization", authHeader(config))
                .header("Depth", "1")
                .build()

            val body = client.newCall(req).execute().use { resp ->
                val code = resp.code
                if (code in 200..299 || code == 207) {
                    resp.body?.string().orEmpty()
                } else {
                    throw IllegalStateException("HTTP $code ${resp.message}".trim())
                }
            }

            val regex = Regex("<[^>]*href[^>]*>([^<]+)</[^>]*href>", RegexOption.IGNORE_CASE)
            regex.findAll(body)
                .map { match ->
                    val rawHref = match.groupValues[1].trim().trimEnd('/')
                    val path = runCatching { URI(rawHref).rawPath ?: rawHref }.getOrDefault(rawHref)
                    val lastSeg = path.substringAfterLast('/')
                    runCatching { URLDecoder.decode(lastSeg, "UTF-8") }.getOrDefault(lastSeg)
                }
                .filter { it.endsWith(".zip", ignoreCase = true) }
                .distinct()
                .sortedDescending()
                .toList()
        }
    }

    suspend fun download(config: WebDavConfig, fileName: String): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            val targetUrl = dirHttpUrl(config, listOf(fileName))
            val req = Request.Builder()
                .url(targetUrl)
                .get()
                .header("Authorization", authHeader(config))
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("HTTP ${resp.code} ${resp.message}".trim())
                }
                resp.body?.bytes() ?: throw IllegalStateException("Empty response body")
            }
        }
    }
}
