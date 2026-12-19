package com.github.kr328.clash.ai

import com.github.kr328.clash.DiagStatus
import com.github.kr328.clash.core.model.LogMessage
import com.github.kr328.clash.design.store.UiStore
import kotlinx.serialization.Serializable
import org.json.JSONObject
import java.util.Locale

data class AiProviderSavedProfile(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val routeMode: String = AiConfig.ROUTE_AUTO,
)

data class AiConfig(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val routeMode: String = ROUTE_AUTO,
    val sanitizeStrict: Boolean = true,
    val enableTools: Boolean = true,
) {
    val isConfigured: Boolean
        get() = baseUrl.trim().isNotBlank() && model.trim().isNotBlank()

    fun resolveChatCompletionsUrl(): String {
        val raw = baseUrl.trim().trimEnd('/')
        if (raw.isEmpty()) return ""
        val withScheme = if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) {
            raw
        } else {
            "https://$raw"
        }
        val lower = withScheme.lowercase()
        // Smart handling for Google Gemini official OpenAI-compatible endpoint
        if (lower.contains("generativelanguage.googleapis.com")) {
            return when {
                lower.endsWith("/chat/completions") -> withScheme
                lower.endsWith("/v1beta/openai") || lower.endsWith("/openai") -> "$withScheme/chat/completions"
                lower.endsWith("/v1beta") -> "$withScheme/openai/chat/completions"
                else -> "$withScheme/v1beta/openai/chat/completions"
            }
        }
        return when {
            lower.endsWith("/chat/completions") -> withScheme
            lower.endsWith("/v1") ||
                lower.endsWith("/v1beta") ||
                lower.endsWith("/v3") ||
                lower.endsWith("/v4") ||
                lower.endsWith("/openai") -> "$withScheme/chat/completions"
            else -> "$withScheme/v1/chat/completions"
        }
    }

    fun resolveModelsUrl(): String {
        val chatUrl = resolveChatCompletionsUrl()
        if (chatUrl.isEmpty()) return ""
        return if (chatUrl.endsWith("/chat/completions", ignoreCase = true)) {
            chatUrl.dropLast("/chat/completions".length) + "/models"
        } else {
            "${chatUrl.trimEnd('/')}/models"
        }
    }

    companion object {
        const val ROUTE_AUTO = "auto"
        const val ROUTE_DIRECT = "direct"
        const val ROUTE_PROXY = "proxy"

        fun fromStore(uiStore: UiStore): AiConfig = AiConfig(
            baseUrl = uiStore.aiBaseUrl.trim(),
            apiKey = uiStore.aiApiKey.trim(),
            model = uiStore.aiModel.trim(),
            routeMode = uiStore.aiRouteMode.ifBlank { ROUTE_AUTO },
            sanitizeStrict = uiStore.aiSanitizeStrict,
            enableTools = uiStore.aiEnableTools,
        )

        fun saveToStore(uiStore: UiStore, config: AiConfig) {
            val cleanUrl = config.baseUrl.trim()
            val cleanKey = config.apiKey.trim()
            val cleanModel = config.model.trim()
            val cleanRoute = config.routeMode.ifBlank { ROUTE_AUTO }

            uiStore.aiBaseUrl = cleanUrl
            uiStore.aiApiKey = cleanKey
            uiStore.aiModel = cleanModel
            uiStore.aiRouteMode = cleanRoute
            uiStore.aiSanitizeStrict = config.sanitizeStrict
            uiStore.aiEnableTools = config.enableTools

            if (cleanUrl.isNotBlank()) {
                val map = loadAllProviderProfiles(uiStore)
                val slot = resolveProviderKey(cleanUrl)
                map[slot] = AiProviderSavedProfile(
                    baseUrl = cleanUrl,
                    apiKey = cleanKey,
                    model = cleanModel,
                    routeMode = cleanRoute,
                )
                saveProviderProfilesMap(uiStore, map)
            }
        }

        private fun parseNormalizedHostPort(baseUrl: String): Pair<String, Int>? {
            val raw = baseUrl.trim()
            if (raw.isEmpty()) return null
            val withScheme = if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) {
                raw
            } else {
                "https://$raw"
            }
            return runCatching {
                val uri = java.net.URI(withScheme)
                val host = uri.host?.trim()?.lowercase(Locale.ROOT)?.trim('[', ']')?.takeIf { it.isNotEmpty() }
                    ?: return null
                val defaultPort = if (uri.scheme.equals("http", true)) 80 else 443
                val port = if (uri.port > 0) uri.port else defaultPort
                host to port
            }.getOrNull()
        }

        fun sameEndpointHost(urlA: String, urlB: String): Boolean {
            val a = parseNormalizedHostPort(urlA) ?: return false
            val b = parseNormalizedHostPort(urlB) ?: return false
            return a == b
        }

        fun resolveProviderKey(baseUrl: String): String {
            val parsed = parseNormalizedHostPort(baseUrl) ?: return "custom"
            val (host, port) = parsed
            return when {
                host == "generativelanguage.googleapis.com" -> "gemini"
                host == "api.deepseek.com" -> "deepseek"
                host == "api.siliconflow.cn" -> "siliconflow"
                host == "dashscope.aliyuncs.com" -> "qwen"
                host == "open.bigmodel.cn" -> "zhipu"
                host == "api.openai.com" -> "openai"
                port == 11434 -> "ollama"
                else -> "custom:$host"
            }
        }

        fun loadAllProviderProfiles(uiStore: UiStore): MutableMap<String, AiProviderSavedProfile> {
            val result = LinkedHashMap<String, AiProviderSavedProfile>()
            runCatching {
                val root = JSONObject(uiStore.aiProviderProfilesJson.ifBlank { "{}" })
                val keys = root.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val obj = root.optJSONObject(k) ?: continue
                    val u = obj.optString("baseUrl", "").trim()
                    if (u.isBlank()) continue
                    result[k] = AiProviderSavedProfile(
                        baseUrl = u,
                        apiKey = obj.optString("apiKey", "").trim(),
                        model = obj.optString("model", "").trim(),
                        routeMode = obj.optString("routeMode", ROUTE_AUTO).ifBlank { ROUTE_AUTO },
                    )
                }
            }
            // Backfill legacy active config if not yet recorded in per-provider map
            val activeUrl = uiStore.aiBaseUrl.trim()
            if (activeUrl.isNotBlank()) {
                val activeSlot = resolveProviderKey(activeUrl)
                if (!result.containsKey(activeSlot)) {
                    result[activeSlot] = AiProviderSavedProfile(
                        baseUrl = activeUrl,
                        apiKey = uiStore.aiApiKey.trim(),
                        model = uiStore.aiModel.trim(),
                        routeMode = uiStore.aiRouteMode.ifBlank { ROUTE_AUTO },
                    )
                }
            }
            return result
        }

        fun saveProviderProfilesMap(uiStore: UiStore, map: Map<String, AiProviderSavedProfile>) {
            val root = JSONObject()
            for ((k, v) in map) {
                if (v.baseUrl.isBlank() && v.apiKey.isBlank() && v.model.isBlank()) continue
                root.put(
                    k,
                    JSONObject()
                        .put("baseUrl", v.baseUrl.trim())
                        .put("apiKey", v.apiKey.trim())
                        .put("model", v.model.trim())
                        .put("routeMode", v.routeMode.ifBlank { ROUTE_AUTO })
                )
            }
            uiStore.aiProviderProfilesJson = root.toString()
        }

        fun clearProviderFromStore(uiStore: UiStore, baseUrlToClear: String) {
            if (baseUrlToClear.isNotBlank()) {
                val map = loadAllProviderProfiles(uiStore)
                map.remove(resolveProviderKey(baseUrlToClear))
                saveProviderProfilesMap(uiStore, map)
            }
            uiStore.aiBaseUrl = ""
            uiStore.aiApiKey = ""
            uiStore.aiModel = ""
        }
    }
}

data class AiProviderPreset(
    val id: String,
    val label: String,
    val baseUrl: String,
    val defaultModel: String,
    val recommendedRoute: String = AiConfig.ROUTE_AUTO,
)

val AI_PROVIDER_PRESETS: List<AiProviderPreset> = listOf(
    AiProviderPreset(
        id = "deepseek",
        label = "DeepSeek",
        baseUrl = "https://api.deepseek.com/v1",
        defaultModel = "deepseek-chat",
        recommendedRoute = AiConfig.ROUTE_AUTO,
    ),
    AiProviderPreset(
        id = "gemini",
        label = "Google Gemini",
        baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
        defaultModel = "gemini-2.5-flash",
        recommendedRoute = AiConfig.ROUTE_AUTO,
    ),
    AiProviderPreset(
        id = "siliconflow",
        label = "硅基流动",
        baseUrl = "https://api.siliconflow.cn/v1",
        defaultModel = "deepseek-ai/DeepSeek-V3",
        recommendedRoute = AiConfig.ROUTE_AUTO,
    ),
    AiProviderPreset(
        id = "qwen",
        label = "通义千问",
        baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        defaultModel = "qwen-plus",
        recommendedRoute = AiConfig.ROUTE_AUTO,
    ),
    AiProviderPreset(
        id = "zhipu",
        label = "智谱 GLM",
        baseUrl = "https://open.bigmodel.cn/api/paas/v4",
        defaultModel = "glm-4-flash",
        recommendedRoute = AiConfig.ROUTE_AUTO,
    ),
    AiProviderPreset(
        id = "openai",
        label = "OpenAI",
        baseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini",
        recommendedRoute = AiConfig.ROUTE_AUTO,
    ),
    AiProviderPreset(
        id = "ollama",
        label = "局域网 Ollama",
        baseUrl = "http://192.168.1.100:11434/v1",
        defaultModel = "qwen2.5:7b",
        recommendedRoute = AiConfig.ROUTE_DIRECT,
    ),
)

enum class AiScenario(val probeDomains: List<String>) {
    FULL(emptyList()),
    LOGS_ONLY(emptyList()),
    GLOBAL_WEB(listOf("www.google.com", "github.com", "cp.cloudflare.com")),
    MEDIA(listOf("www.netflix.com", "www.youtube.com", "googlevideo.com")),
    DOMESTIC_CN(listOf("www.bilibili.com", "www.baidu.com", "connectivitycheck.platform.hicloud.com")),
    CUSTOM_TARGET(emptyList()),
}

data class AiTargetCandidate(
    val domainOrPkg: String,
    val subtitle: String,
    val isAppPackage: Boolean = false,
)

data class AiPreCheckItem(
    val title: String,
    val status: DiagStatus,
    val summary: String,
    val detail: String = "",
)

data class AiCollectedBundle(
    val preChecks: List<AiPreCheckItem>,
    val sanitizedPayloadJson: String,
    val sanitizer: AiSanitizer,
    val errorLogCount: Int,
    val warnLogCount: Int,
    val totalLogCount: Int,
)

@Serializable
data class AiToolTraceEntry(
    val toolName: String,
    val argsSummary: String,
    val resultSummary: String,
    val durationMs: Long,
)

@Serializable
data class AiSuggestion(
    val title: String = "",
    val reason: String = "",
    // Supported: "switch_node", "switch_mode", "add_rule", "health_check",
    // "open_proxies", "open_network_settings", "open_override", "open_profiles", "none"
    val actionType: String = "none",
    val group: String = "",
    val node: String = "",
    val mode: String = "",
    val domain: String = "",
    val targetOutbound: String = "",
)

@Serializable
data class AiDiagnosisReport(
    val severity: String = "WARNING", // HEALTHY | WARNING | CRITICAL
    val headline: String = "",
    val rootCause: String = "",
    val confidence: Int = 80,
    val evidence: List<String> = emptyList(),
    val suggestions: List<AiSuggestion> = emptyList(),
    val toolTraces: List<AiToolTraceEntry> = emptyList(),
    val usedDirectRoute: Boolean = false,
    val latencyMs: Long = 0L,
)

/**
 * Lightweight in-memory handoff for passing live/historical [LogMessage] buffers
 * from `LogcatActivity` / `QuickHudActivity` to `AiDiagnosticsActivity` without Binder IPC size limits.
 */
object AiLogContextHolder {
    const val EXTRA_FROM_LOGCAT = "extra_ai_from_logcat"
    const val EXTRA_TARGET_QUERY = "extra_ai_target_query"

    @Volatile
    private var snapshotMessages: List<LogMessage>? = null

    @Volatile
    private var snapshotSourceLabel: String? = null

    fun putLogs(messages: List<LogMessage>, sourceLabel: String) {
        snapshotMessages = messages.takeLast(200)
        snapshotSourceLabel = sourceLabel
    }

    fun consumeLogs(): Pair<List<LogMessage>, String>? {
        val msgs = snapshotMessages ?: return null
        val src = snapshotSourceLabel ?: "Logcat"
        snapshotMessages = null
        snapshotSourceLabel = null
        return msgs to src
    }
}
