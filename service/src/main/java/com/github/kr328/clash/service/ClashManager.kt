package com.github.kr328.clash.service

import android.content.Context
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.*
import com.github.kr328.clash.service.data.Selection
import com.github.kr328.clash.service.data.SelectionDao
import com.github.kr328.clash.service.remote.IClashManager
import com.github.kr328.clash.service.remote.ILogObserver
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.service.util.importedDir
import com.github.kr328.clash.service.util.sendOverrideChanged
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.ReceiveChannel

class ClashManager(private val context: Context) : IClashManager,
    CoroutineScope by CoroutineScope(SupervisorJob() + Dispatchers.IO) {
    private val store = ServiceStore(context)
    private var logReceiver: ReceiveChannel<LogMessage>? = null

    override fun queryTunnelState(): TunnelState {
        return Clash.queryTunnelState()
    }

    override fun queryTrafficNow(): Long {
        return Clash.queryTrafficNow()
    }

    override fun queryTrafficTotal(): Long {
        return Clash.queryTrafficTotal()
    }

    override fun queryConnectionsJson(): String {
        return Clash.queryConnectionsJson()
    }

    override fun closeConnection(id: String): Boolean {
        return Clash.closeConnection(id)
    }

    override fun closeAllConnections() {
        Clash.closeAllConnections()
    }

    override fun queryProxyDetailJson(name: String): String {
        return Clash.queryProxyDetailJson(name)
    }

    override suspend fun probeProxyHttpJson(
        proxyName: String,
        rawUrl: String,
        userAgent: String,
        timeoutMs: Int,
        followRedirects: Boolean,
    ): String = withContext(Dispatchers.IO) {
        Clash.probeProxyHttpJson(proxyName, rawUrl, userAgent, timeoutMs, followRedirects)
    }

    override fun queryProxyGroupNames(excludeNotSelectable: Boolean): List<String> {
        return Clash.queryGroupNames(excludeNotSelectable)
    }

    override fun queryProxyGroup(name: String, proxySort: ProxySort): ProxyGroup {
        return Clash.queryGroup(name, proxySort)
    }

    override fun queryConfiguration(): UiConfiguration {
        return Clash.queryConfiguration()
    }

    override fun queryProviders(): ProviderList {
        return ProviderList(Clash.queryProviders())
    }

    override fun queryOverride(slot: Clash.OverrideSlot): ConfigurationOverride {
        return Clash.queryOverride(slot)
    }

    override fun patchSelector(group: String, name: String): Boolean {
        return Clash.patchSelector(group, name).also { ok ->
            val current = store.activeProfile ?: return@also

            if (ok) {
                if (name.isEmpty()) {
                    SelectionDao().removeSelected(current, group)
                } else {
                    SelectionDao().setSelected(Selection(current, group, name))
                }
            }
        }
    }

    override fun patchOverride(slot: Clash.OverrideSlot, configuration: ConfigurationOverride) {
        Clash.patchOverride(slot, configuration)

        context.sendOverrideChanged()
    }

    override fun clearOverride(slot: Clash.OverrideSlot) {
        Clash.clearOverride(slot)

        context.sendOverrideChanged()
    }

    override fun queryExtendedOverride(): ExtendedOverride {
        return Clash.queryExtendedOverride()
    }

    override fun patchExtendedOverride(override: ExtendedOverride) {
        Clash.patchExtendedOverride(override)

        context.sendOverrideChanged()
    }

    override fun clearExtendedOverride() {
        Clash.clearExtendedOverride()

        context.sendOverrideChanged()
    }

    override fun validateYaml(content: String): String {
        return Clash.validateYaml(content)
    }

    private fun resolveActiveProfileDir(): String {
        val activeUuid = store.activeProfile ?: return ""
        val dir = context.importedDir.resolve(activeUuid.toString())
        return if (dir.exists()) dir.absolutePath else ""
    }

    override suspend fun queryRulesJson(filterQuery: String): String = withContext(Dispatchers.IO) {
        Clash.queryRulesJson(resolveActiveProfileDir(), filterQuery)
    }

    override fun setRuleDisabled(index: Int, disabled: Boolean): Boolean {
        return Clash.setRuleDisabled(index, disabled)
    }

    override suspend fun matchRuleJson(
        target: String,
        network: String,
        port: Int,
    ): String = withContext(Dispatchers.IO) {
        Clash.matchRuleJson(target, network, port, resolveActiveProfileDir())
    }

    override fun queryCustomTopology(): CustomTopology {
        return Clash.queryCustomTopology()
    }

    override fun patchCustomTopology(topology: CustomTopology) {
        Clash.patchCustomTopology(topology)

        context.sendOverrideChanged()
    }

    override fun clearCustomTopology() {
        Clash.clearCustomTopology()

        context.sendOverrideChanged()
    }

    override suspend fun parseCustomNodesJson(
        rawInput: String,
        customName: String,
    ): String = withContext(Dispatchers.IO) {
        Clash.parseCustomNodesJson(rawInput, customName)
    }

    override suspend fun querySelectableNodesJson(): String = withContext(Dispatchers.IO) {
        Clash.querySelectableNodesJson(resolveActiveProfileDir())
    }

    override suspend fun healthCheck(group: String) {
        return Clash.healthCheck(group).await()
    }

    override fun setDelayTestConfig(mode: String, url: String) {
        Clash.setDelayTestConfig(mode, url)
    }

    override suspend fun updateProvider(type: Provider.Type, name: String) {
        return Clash.updateProvider(type, name).await()
    }

    override fun setLogObserver(observer: ILogObserver?) {
        synchronized(this) {
            logReceiver?.apply {
                cancel()

                Clash.forceGc()
            }

            if (observer != null) {
                logReceiver = Clash.subscribeLogcat().also { c ->
                    launch {
                        try {
                            while (isActive) {
                                observer.newItem(c.receive())
                            }
                        } catch (e: CancellationException) {
                            // intended behavior
                            // ignore
                        } catch (e: Exception) {
                            Log.w("UI crashed", e)
                        } finally {
                            withContext(NonCancellable) {
                                c.cancel()

                                Clash.forceGc()
                            }
                        }
                    }
                }
            }
        }
    }
}
