package com.github.kr328.clash.remote

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import com.github.kr328.clash.ClashAppWidgetProvider
import com.github.kr328.clash.TileService
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.compat.registerReceiverCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.log.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.*

class Broadcasts(private val context: Application) {
    interface Observer {
        fun onServiceRecreated()
        fun onStarted()
        fun onStopped(cause: String?)
        fun onProfileChanged()
        fun onProfileUpdateCompleted(uuid: UUID?)
        fun onProfileUpdateFailed(uuid: UUID?, reason: String?)
        fun onProfileLoaded()
    }

    @Volatile
    var clashRunning: Boolean = false

    private var registered = false
    private val receivers = mutableListOf<Observer>()
    private val broadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.`package` != context?.packageName)
                return

            when (intent?.action) {
                Intents.ACTION_SERVICE_RECREATED -> {
                    clashRunning = false

                    receivers.toList().forEach {
                        it.onServiceRecreated()
                    }
                    ClashAppWidgetProvider.requestUpdate(this@Broadcasts.context)
                    TileService.requestUpdate(this@Broadcasts.context)
                }
                Intents.ACTION_CLASH_STARTED -> {
                    clashRunning = true

                    receivers.toList().forEach {
                        it.onStarted()
                    }
                    ClashAppWidgetProvider.requestUpdate(this@Broadcasts.context)
                    TileService.requestUpdate(this@Broadcasts.context)
                }
                Intents.ACTION_CLASH_STOPPED -> {
                    clashRunning = false

                    receivers.toList().forEach {
                        it.onStopped(intent.getStringExtra(Intents.EXTRA_STOP_REASON))
                    }
                    ClashAppWidgetProvider.requestUpdate(this@Broadcasts.context)
                    TileService.requestUpdate(this@Broadcasts.context)
                }
                Intents.ACTION_PROFILE_CHANGED ->
                    receivers.toList().forEach {
                        it.onProfileChanged()
                    }
                Intents.ACTION_PROFILE_UPDATE_COMPLETED ->
                    receivers.toList().forEach {
                        it.onProfileUpdateCompleted(
                            UUID.fromString(intent.getStringExtra(Intents.EXTRA_UUID)))
                    }
                Intents.ACTION_PROFILE_UPDATE_FAILED ->
                    receivers.toList().forEach {
                        it.onProfileUpdateFailed(
                            UUID.fromString(intent.getStringExtra(Intents.EXTRA_UUID)),
                            intent.getStringExtra(Intents.EXTRA_FAIL_REASON))
                    }
                Intents.ACTION_PROFILE_LOADED -> {
                    clashRunning = true

                    receivers.toList().forEach {
                        it.onProfileLoaded()
                    }
                    ClashAppWidgetProvider.requestUpdate(this@Broadcasts.context)
                    TileService.requestUpdate(this@Broadcasts.context)
                }
            }
        }
    }

    fun addObserver(observer: Observer) {
        if (!receivers.contains(observer)) {
            receivers.add(observer)
        }
    }

    fun removeObserver(observer: Observer) {
        receivers.remove(observer)
    }

    fun register() {
        if (registered) {
            refreshRunningState()
            return
        }

        try {
            context.registerReceiverCompat(broadcastReceiver, IntentFilter().apply {
                addAction(Intents.ACTION_SERVICE_RECREATED)
                addAction(Intents.ACTION_CLASH_STARTED)
                addAction(Intents.ACTION_CLASH_STOPPED)
                addAction(Intents.ACTION_PROFILE_CHANGED)
                addAction(Intents.ACTION_PROFILE_UPDATE_COMPLETED)
                addAction(Intents.ACTION_PROFILE_UPDATE_FAILED)
                addAction(Intents.ACTION_PROFILE_LOADED)
            })

            registered = true
            refreshRunningState()
        } catch (e: Exception) {
            Log.w("Register global receiver: $e", e)
        }
    }

    fun refreshRunningState() {
        val syncSnap = StatusClient(context).queryRunningAndProfile()
        if (syncSnap != null) {
            clashRunning = syncSnap.first
        } else {
            Global.launch(Dispatchers.IO) {
                StatusClient(context).queryRunningAndProfile()?.let { snap ->
                    clashRunning = snap.first
                }
            }
        }
    }

    fun unregister() {
        if (!registered)
            return

        try {
            context.unregisterReceiver(broadcastReceiver)

            clashRunning = false
            registered = false
        } catch (e: Exception) {
            Log.w("Unregister global receiver: $e", e)
        }
    }
}