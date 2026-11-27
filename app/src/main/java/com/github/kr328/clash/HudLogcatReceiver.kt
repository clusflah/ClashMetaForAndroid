package com.github.kr328.clash

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.github.kr328.clash.common.compat.startForegroundServiceCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.remote.StatusClient
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.service.util.sendBroadcastSelf

/**
 * Handles in-shade Notification HUD actions for starting/stopping persistent LogcatService
 * without forcing the user out of their foreground app.
 */
class HudLogcatReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intents.ACTION_HUD_STOP_LOGCAT -> {
                stopCapture(context)
            }
            Intents.ACTION_HUD_TOGGLE_LOGCAT -> {
                if (LogcatService.running) {
                    stopCapture(context)
                } else {
                    startCapture(context)
                }
            }
        }
    }

    private fun startCapture(context: Context) {
        val clashRunning = runCatching { StatusClient(context).currentProfile() != null }.getOrDefault(false)
        if (!clashRunning) return

        val started = runCatching {
            context.startForegroundServiceCompat(LogcatService::class.intent)
            true
        }.getOrDefault(false)

        if (started) {
            ServiceStore(context).logcatRunning = true
            context.sendBroadcastSelf(
                Intent(Intents.ACTION_LOGCAT_STATE_CHANGED).putExtra(Intents.EXTRA_LOGCAT_RUNNING, true)
            )
            Toast.makeText(context, DesignR.string.opt_qhud_log_started_toast, Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopCapture(context: Context) {
        runCatching { context.stopService(LogcatService::class.intent) }
        ServiceStore(context).logcatRunning = false
        context.sendBroadcastSelf(
            Intent(Intents.ACTION_LOGCAT_STATE_CHANGED).putExtra(Intents.EXTRA_LOGCAT_RUNNING, false)
        )
        Toast.makeText(context, DesignR.string.opt_qhud_log_stopped_toast, Toast.LENGTH_SHORT).show()
    }
}
