package com.github.kr328.clash.service.clash.module

import android.app.Service
import android.content.Intent
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.compat.startForegroundCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.util.ticker
import com.github.kr328.clash.service.R
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import java.util.concurrent.TimeUnit

class DynamicNotificationModule(service: Service) : Module<Unit>(service) {
    private val engine = HudNotificationEngine(service)
    private val notificationManager = NotificationManagerCompat.from(service)

    private var promotedForeground = false

    private fun pushUpdate(forceTopology: Boolean = false) {
        val notification = engine.buildNotificationIfChanged(forceTopologyRefresh = forceTopology) ?: return
        if (!promotedForeground) {
            promotedForeground = true
            service.startForegroundCompat(R.id.nf_clash_status, notification)
        } else {
            notificationManager.notify(R.id.nf_clash_status, notification)
        }
    }

    override suspend fun run() = coroutineScope {
        var shouldUpdate = service.getSystemService<PowerManager>()?.isInteractive ?: true

        val screenToggle = receiveBroadcast(false, Channel.CONFLATED) {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }

        val stateEvents = receiveBroadcast(capacity = Channel.CONFLATED) {
            addAction(Intents.ACTION_PROFILE_LOADED)
            addAction(Intents.ACTION_OVERRIDE_CHANGED)
            addAction(Intents.ACTION_HUD_REFRESH)
            addAction(Intents.ACTION_LOGCAT_STATE_CHANGED)
        }

        val ticker = ticker(TimeUnit.SECONDS.toMillis(1))

        pushUpdate(forceTopology = true)

        while (true) {
            select<Unit> {
                screenToggle.onReceive {
                    when (it.action) {
                        Intent.ACTION_SCREEN_ON -> {
                            shouldUpdate = true
                            pushUpdate(forceTopology = true)
                        }
                        Intent.ACTION_SCREEN_OFF -> {
                            shouldUpdate = false
                        }
                    }
                }
                stateEvents.onReceive {
                    pushUpdate(forceTopology = true)
                }
                if (shouldUpdate) {
                    ticker.onReceive {
                        pushUpdate(forceTopology = false)
                    }
                }
            }
        }
    }
}
