package com.github.kr328.clash.service.clash.module

import android.app.Service
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.common.util.TvDeviceInfo
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ConfigurationOverride
import com.github.kr328.clash.service.StatusProvider
import com.github.kr328.clash.service.data.ImportedDao
import com.github.kr328.clash.service.data.SelectionDao
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.service.util.importedDir
import com.github.kr328.clash.service.util.sendProfileLoaded
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import java.util.*

class ConfigurationModule(service: Service) : Module<ConfigurationModule.LoadException>(service) {
    data class LoadException(val message: String)

    private val store = ServiceStore(service)
    private val reload = Channel<Unit>(Channel.CONFLATED)

    override suspend fun run() = coroutineScope {
        val broadcasts = receiveBroadcast(capacity = Channel.CONFLATED) {
            addAction(Intents.ACTION_PROFILE_CHANGED)
            addAction(Intents.ACTION_OVERRIDE_CHANGED)
        }

        var loaded: UUID? = null
        var warmupJob: Job? = null

        reload.trySend(Unit)

        while (true) {
            val changed: UUID? = select {
                broadcasts.onReceive {
                    if (it.action == Intents.ACTION_PROFILE_CHANGED)
                        UUID.fromString(it.getStringExtra(Intents.EXTRA_UUID))
                    else
                        null
                }
                reload.onReceive {
                    null
                }
            }

            try {
                val current = store.activeProfile
                    ?: throw NullPointerException("No profile selected")

                if (current == loaded && changed != null && changed != loaded)
                    continue

                loaded = current

                val active = ImportedDao().queryByUUID(current)
                    ?: throw NullPointerException("No profile selected")

                Clash.setAgeSecretKey(active.ageSecretKey?.takeIf { it.isNotBlank() })

                applyRuntimeMemoryAndSessionPreset()

                Clash.load(service.importedDir.resolve(active.uuid.toString())).await()

                restoreSavedSelections(active.uuid)

                StatusProvider.currentProfile = active.name

                service.sendProfileLoaded(current)

                // Warm up initial proxy latencies automatically in background after TUN/DNS settles
                // so URLTest/Fallback groups and UI never sit untested until manual click.
                warmupJob?.cancel()
                warmupJob = launch(Dispatchers.IO) {
                    delay(1200)
                    runCatching { Clash.healthCheckAll() }
                }

                Log.d("Profile ${active.name} loaded")
            } catch (e: Exception) {
                warmupJob?.cancel()
                return@coroutineScope enqueueEvent(LoadException(e.message ?: "Unknown"))
            }
        }
    }

    /**
     * Restore saved proxy selections reliably even when profiles contain rule-providers or
     * proxy-providers that finish hydrating asynchronously. Never destructively remove saved
     * selections for groups that still exist in the loaded profile.
     */
    private suspend fun restoreSavedSelections(profileUuid: UUID) {
        val saved = SelectionDao().querySelections(profileUuid)
        if (saved.isEmpty()) return

        val failedFirstPass = saved.filterNot { Clash.patchSelector(it.proxy, it.selected) }
        if (failedFirstPass.isEmpty()) return

        // Brief retry window for provider-backed groups to settle
        delay(1200)

        val existingGroups = runCatching { Clash.queryGroupNames(false).toSet() }
            .getOrDefault(emptySet())

        val staleGroups = failedFirstPass
            .filterNot { Clash.patchSelector(it.proxy, it.selected) }
            .map { it.proxy }
            .filter { existingGroups.isNotEmpty() && it !in existingGroups }

        if (staleGroups.isNotEmpty()) {
            SelectionDao().removeSelections(profileUuid, staleGroups)
        }
    }

    private fun applyRuntimeMemoryAndSessionPreset() {
        val explicitMb = store.goMemoryLimitMb
        val limitBytes = when {
            explicitMb > 0 -> explicitMb.toLong() * 1024L * 1024L
            explicitMb == 0 -> 0L
            else -> TvDeviceInfo.recommendedGoMemoryLimitBytes(service, store.tvLowMemoryMode)
        }
        val gcPercent = store.goGcPercent.coerceIn(10, 200)
        Clash.setMemoryLimit(limitBytes, gcPercent)
        Clash.setDelayTestConfig(store.delayTestMode, store.delayTestUrl)

        val session = Clash.queryOverride(Clash.OverrideSlot.Session)
        if (store.tvLowMemoryMode) {
            session.geodataLoader = "memconservative"
            session.findProcessMode = ConfigurationOverride.FindProcessMode.Off
        } else if (store.preferMrsBinary) {
            session.geodataMode = true
            session.geodataLoader = "memconservative"
            session.findProcessMode = null
        } else {
            session.geodataLoader = null
            session.findProcessMode = null
        }
        session.unifiedDelay = when (store.delayTestMode) {
            ServiceStore.DELAY_TEST_MODE_UNIFIED -> true
            ServiceStore.DELAY_TEST_MODE_HTTP -> false
            else -> null
        }
        if (store.allowIpv6) {
            session.ipv6 = true
            session.dns.ipv6 = true
        }
        Clash.patchOverride(Clash.OverrideSlot.Session, session)
    }
}
