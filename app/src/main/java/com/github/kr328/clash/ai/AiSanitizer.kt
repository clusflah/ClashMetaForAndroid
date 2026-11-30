package com.github.kr328.clash.ai

import java.util.Locale

/**
 * Stateful, session-scoped privacy sanitizer that strips credentials, subscription URLs,
 * UUIDs, and real proxy server IPs/domains before sending diagnostics to an external LLM API.
 */
class AiSanitizer(private val strict: Boolean = true) {

    private val serverPlaceholders = LinkedHashMap<String, String>()
    private val genericIpPlaceholders = LinkedHashMap<String, String>()
    private val secretUrlPlaceholders = LinkedHashMap<String, String>()
    private val indexedSecretPlaceholders = LinkedHashMap<String, String>()
    private val reverseLookup = LinkedHashMap<String, String>()
    private val literalSecrets = LinkedHashSet<String>()

    private fun bindPlaceholder(rawValue: String, placeholder: String): String {
        reverseLookup[placeholder] = rawValue
        return placeholder
    }

    /**
     * Restores any session-local placeholders (such as `<ip_1>`, `<proxy_server_1>`, `<secret_url_1>`)
     * in AI-generated configuration patches back to their real local values in memory before saving.
     */
    fun restorePlaceholders(text: String): String {
        if (text.isBlank() || reverseLookup.isEmpty()) return text
        var out = text
        reverseLookup.entries
            .sortedByDescending { it.key.length }
            .forEach { (placeholder, realValue) ->
                out = out.replace(placeholder, realValue, ignoreCase = true)
            }
        return out
    }

    fun registerServerAddress(rawHostOrIp: String?) {
        val cleaned = rawHostOrIp
            ?.trim()
            ?.trim('[', ']')
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.length >= 4 && !isWellKnownSafeIpOrDomain(it) }
            ?: return
        if (!serverPlaceholders.containsKey(cleaned)) {
            val ph = "<proxy_server_${serverPlaceholders.size + 1}>"
            serverPlaceholders[cleaned] = ph
            bindPlaceholder(cleaned, ph)
        }
    }

    fun registerSecret(rawSecret: String?) {
        val cleaned = rawSecret?.trim() ?: return
        if (cleaned.length >= 6 && !cleaned.equals("true", true) && !cleaned.equals("false", true)) {
            literalSecrets.add(cleaned)
            if (!indexedSecretPlaceholders.containsKey(cleaned)) {
                val ph = "<secret_${indexedSecretPlaceholders.size + 1}>"
                indexedSecretPlaceholders[cleaned] = ph
                bindPlaceholder(cleaned, ph)
            }
        }
    }

    fun sanitizeText(input: String): String {
        if (input.isBlank()) return input
        var out = input

        // 1. Replace exact registered secrets first (longest first to avoid partial residue)
        literalSecrets
            .sortedByDescending { it.length }
            .forEach { secret ->
                val ph = indexedSecretPlaceholders[secret] ?: "<redacted>"
                out = out.replace(secret, ph, ignoreCase = false)
            }

        // 2. Replace registered proxy server addresses (case-insensitive)
        serverPlaceholders.entries
            .sortedByDescending { it.key.length }
            .forEach { (addr, placeholder) ->
                out = out.replace(addr, placeholder, ignoreCase = true)
            }

        // 3. Redact URLs with query strings or paths (preserve well-known public DoH/probe URLs)
        out = REGEX_URL.replace(out) { m ->
            val full = m.value
            val lower = full.lowercase(Locale.ROOT)
            if (SAFE_PROBE_URL_KEYWORDS.any { lower.contains(it) } && !lower.contains("token=") && !lower.contains("key=")) {
                full
            } else {
                val ph = secretUrlPlaceholders.getOrPut(full) {
                    bindPlaceholder(full, "<secret_url_${secretUrlPlaceholders.size + 1}>")
                }
                ph
            }
        }

        // 4. Redact UUIDs
        out = REGEX_UUID.replace(out, "<uuid>")

        // 5. Redact sensitive key=value or key: value fields
        out = REGEX_KV_SECRET.replace(out) { m ->
            "${m.groupValues[1]}=<redacted>"
        }

        // 6. Redact outbound dial target host/IP in kernel dial errors: e.g. "dial tcp 1.2.3.4:443"
        out = REGEX_DIAL_ADDR.replace(out) { m ->
            val proto = m.groupValues[1]
            val rawHost = m.groupValues[2].trim('[', ']').lowercase(Locale.ROOT)
            val port = m.groupValues[3]
            val ph = if (rawHost.startsWith("<proxy_server_")) {
                rawHost
            } else {
                registerServerAddress(rawHost)
                serverPlaceholders[rawHost] ?: "<proxy_server>"
            }
            "dial $proto $ph:$port"
        }

        // 7. In strict mode, anonymize remaining public/private custom IPv4 addresses & collapse deep private subdomains
        if (strict) {
            out = REGEX_IPV4.replace(out) { m ->
                val ip = m.value
                when {
                    isWellKnownSafeIp(ip) -> ip
                    serverPlaceholders.containsKey(ip) -> serverPlaceholders[ip]!!
                    else -> genericIpPlaceholders.getOrPut(ip) {
                        bindPlaceholder(ip, "<ip_${genericIpPlaceholders.size + 1}>")
                    }
                }
            }
            out = REGEX_DOMAIN_IN_ARROW.replace(out) { m ->
                val target = m.groupValues[1]
                val host = target.substringBefore(':')
                val portSuffix = if (target.contains(':')) ":" + target.substringAfterLast(':') else ""
                "--> ${maskDomainIfPrivate(host)}$portSuffix"
            }
        }

        return out
    }

    fun normalizeLogTemplate(sanitizedMessage: String): String {
        return sanitizedMessage
            .replace(REGEX_PORT_SUFFIX, ":*")
            .replace(REGEX_LATENCY_MS, "*ms")
            .replace(REGEX_HEX_ID, "#*")
            .take(180)
    }

    private fun maskDomainIfPrivate(host: String): String {
        val lower = host.lowercase(Locale.ROOT).trimEnd('.')
        if (lower.startsWith("<") || !lower.contains('.')) return host
        if (PUBLIC_DIAGNOSTIC_DOMAINS.any { lower == it || lower.endsWith(".$it") }) {
            return lower
        }
        val labels = lower.split('.')
        return if (labels.size >= 3) {
            "*.${labels.takeLast(2).joinToString(".")}"
        } else {
            lower
        }
    }

    private fun isWellKnownSafeIpOrDomain(value: String): Boolean {
        val v = value.lowercase(Locale.ROOT)
        return isWellKnownSafeIp(v) || PUBLIC_DIAGNOSTIC_DOMAINS.any { v == it || v.endsWith(".$it") }
    }

    private fun isWellKnownSafeIp(ip: String): Boolean {
        if (ip in WELL_KNOWN_PUBLIC_DNS) return true
        if (ip == "0.0.0.0" || ip == "127.0.0.1" || ip.startsWith("198.18.") || ip.startsWith("198.19.") || ip.startsWith("172.19.")) {
            return true
        }
        val parts = ip.split('.')
        if (parts.size != 4) return false
        val p0 = parts[0].toIntOrNull() ?: return false
        val p1 = parts[1].toIntOrNull() ?: return false
        if (p0 !in 0..255 || parts.any { (it.toIntOrNull() ?: -1) !in 0..255 }) return true
        // Keep RFC1918 indicator generic only if needed; local LAN gateway is useful for DNS hijack diagnosis
        if (p0 == 192 && p1 == 168 && parts[3] == "1") return true
        return false
    }

    companion object {
        private val REGEX_URL = Regex("https?://[^\\s\"'<>]+", RegexOption.IGNORE_CASE)
        private val REGEX_UUID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        private val REGEX_KV_SECRET = Regex(
            "(?i)\\b(password|passwd|secret|token|auth|uuid|private[-_]?key|short[-_]?id|public[-_]?key|sni)\\s*[:=]\\s*([^\\s,;\"'}\\]\\)]+)"
        )
        private val REGEX_DIAL_ADDR = Regex(
            "(?i)\\bdial\\s+(tcp\\d*|udp\\d*|quic)\\s+(\\[[^\\]]+\\]|[^\\s:]+):(\\d+)"
        )
        private val REGEX_IPV4 = Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b")
        private val REGEX_DOMAIN_IN_ARROW = Regex("-->\\s*([a-zA-Z0-9.-]+(?::\\d+)?)")
        private val REGEX_PORT_SUFFIX = Regex(":\\d{2,5}\\b")
        private val REGEX_LATENCY_MS = Regex("\\b\\d+\\s*ms\\b", RegexOption.IGNORE_CASE)
        private val REGEX_HEX_ID = Regex("\\b[0-9a-fA-F]{8,}\\b")

        private val WELL_KNOWN_PUBLIC_DNS = setOf(
            "1.1.1.1", "1.0.0.1",
            "8.8.8.8", "8.8.4.4",
            "9.9.9.9", "208.67.222.222",
            "223.5.5.5", "223.6.6.6",
            "119.29.29.29", "114.114.114.114",
            "180.76.76.76", "1.12.12.12",
        )

        private val SAFE_PROBE_URL_KEYWORDS = listOf(
            "gstatic.com/generate_204",
            "cp.cloudflare.com",
            "captive.apple.com",
            "msftconnecttest.com",
            "hicloud.com/generate_204",
            "dns.alidns.com/dns-query",
            "doh.pub/dns-query",
            "cloudflare-dns.com/dns-query",
            "dns.google/dns-query",
        )

        private val PUBLIC_DIAGNOSTIC_DOMAINS = setOf(
            "google.com", "googleapis.com", "gstatic.com", "youtube.com", "googlevideo.com", "ytimg.com",
            "netflix.com", "nflxvideo.net", "nflxso.net", "nflximg.net",
            "disneyplus.com", "spotify.com", "tiktokv.com", "tiktokcdn.com",
            "github.com", "githubusercontent.com", "cloudflare.com", "one.one.one.one",
            "telegram.org", "t.me", "openai.com", "chatgpt.com", "anthropic.com",
            "apple.com", "icloud.com", "microsoft.com", "bing.com",
            "bilibili.com", "bilivideo.com", "hdslb.com", "baidu.com", "qq.com", "aliyun.com", "alidns.com", "doh.pub",
        )
    }
}
