package com.github.kr328.clash.service.remote

import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.*
import com.github.kr328.kaidl.BinderInterface

@BinderInterface
interface IClashManager {
    fun queryTunnelState(): TunnelState
    fun queryTrafficNow(): Long
    fun queryTrafficTotal(): Long
    fun queryConnectionsJson(): String
    fun closeConnection(id: String): Boolean
    fun closeAllConnections()
    fun queryProxyDetailJson(name: String): String
    suspend fun probeProxyHttpJson(
        proxyName: String,
        rawUrl: String,
        userAgent: String,
        timeoutMs: Int,
        followRedirects: Boolean,
    ): String
    fun queryProxyGroupNames(excludeNotSelectable: Boolean): List<String>
    fun queryProxyGroup(name: String, proxySort: ProxySort): ProxyGroup
    fun queryConfiguration(): UiConfiguration
    fun queryProviders(): ProviderList

    fun patchSelector(group: String, name: String): Boolean

    suspend fun healthCheck(group: String)
    fun setDelayTestConfig(mode: String, url: String)
    suspend fun updateProvider(type: Provider.Type, name: String)

    fun queryOverride(slot: Clash.OverrideSlot): ConfigurationOverride
    fun patchOverride(slot: Clash.OverrideSlot, configuration: ConfigurationOverride)
    fun clearOverride(slot: Clash.OverrideSlot)

    fun queryExtendedOverride(): ExtendedOverride
    fun patchExtendedOverride(override: ExtendedOverride)
    fun clearExtendedOverride()
    fun validateYaml(content: String): String

    suspend fun queryRulesJson(filterQuery: String): String
    fun setRuleDisabled(index: Int, disabled: Boolean): Boolean
    suspend fun matchRuleJson(target: String, network: String, port: Int): String

    fun queryCustomTopology(): CustomTopology
    fun patchCustomTopology(topology: CustomTopology)
    fun clearCustomTopology()
    suspend fun parseCustomNodesJson(rawInput: String, customName: String): String
    suspend fun querySelectableNodesJson(): String

    fun setLogObserver(observer: ILogObserver?)
}
