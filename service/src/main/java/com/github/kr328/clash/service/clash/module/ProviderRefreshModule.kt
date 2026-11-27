package com.github.kr328.clash.service.clash.module

import android.app.Service
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.Provider
import com.github.kr328.clash.service.store.ServiceStore
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/**
 * Periodically refreshes HTTP external rule-providers and proxy-providers while the Clash
 * service is running so rulesets stay fresh even when the device spends long periods asleep.
 */
class ProviderRefreshModule(service: Service) : Module<Unit>(service) {
    private val store = ServiceStore(service)

    override suspend fun run() {
        // Wait for initial profile load
        delay(TimeUnit.MINUTES.toMillis(2))

        while (true) {
            val hours = store.backgroundProviderUpdateHours
            if (hours <= 0) {
                delay(TimeUnit.HOURS.toMillis(1))
                continue
            }

            val intervalMs = TimeUnit.HOURS.toMillis(hours.toLong())
            val now = System.currentTimeMillis()

            runCatching {
                val providers = Clash.queryProviders()
                    .filter { it.vehicleType == Provider.VehicleType.HTTP }
                for (p in providers) {
                    if (p.updatedAt <= 0L || (now - p.updatedAt) >= intervalMs) {
                        Log.i("Background refreshing provider ${p.type}/${p.name}")
                        runCatching {
                            Clash.updateProvider(p.type, p.name).await()
                        }.onFailure { err ->
                            Log.w("Background provider refresh failed for ${p.name}: ${err.message}")
                        }
                    }
                }
            }

            // Re-check every 30 minutes
            delay(TimeUnit.MINUTES.toMillis(30))
        }
    }
}
