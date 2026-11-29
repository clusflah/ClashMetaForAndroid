package com.github.kr328.clash.core.model

import kotlinx.serialization.Serializable

@Serializable
data class RuleItem(
    val index: Int = 0,
    val type: String = "",
    val payload: String = "",
    val proxy: String = "",
    val resolvedProxy: String = "",
    val size: Int = -1,
    val disabled: Boolean = false,
    val hitCount: Long = 0L,
    val hitAtMs: Long = 0L,
    val missCount: Long = 0L,
    val providerBehavior: String = "",
)

@Serializable
data class RulesSnapshot(
    val live: Boolean = false,
    val mode: String = "Rule",
    val totalCount: Int = 0,
    val hitRulesCount: Int = 0,
    val totalHits: Long = 0L,
    val ruleProvidersCount: Int = 0,
    val rules: List<RuleItem> = emptyList(),
    val error: String = "",
)

@Serializable
data class RuleMatchHit(
    val index: Int = 0,
    val type: String = "",
    val payload: String = "",
    val proxy: String = "",
    val resolvedProxy: String = "",
)

@Serializable
data class RuleMatchResult(
    val ok: Boolean = false,
    val live: Boolean = false,
    val mode: String = "Rule",
    val normalizedHost: String = "",
    val normalizedIp: String = "",
    val resolvedIp: String = "",
    val network: String = "TCP",
    val port: Int = 443,
    val matched: Boolean = false,
    val matchedIndex: Int = -1,
    val ruleType: String = "",
    val payload: String = "",
    val proxy: String = "",
    val effectiveProxy: String = "",
    val chain: List<String> = emptyList(),
    val allMatchedIndices: List<Int> = emptyList(),
    val matchedRules: List<RuleMatchHit> = emptyList(),
    val error: String = "",
)
