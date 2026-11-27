package com.github.kr328.clash

import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.github.kr328.clash.common.compat.getColorCompat
import com.github.kr328.clash.common.compat.pendingIntentFlags
import com.github.kr328.clash.common.compat.startForegroundCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.model.LogMessage
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.log.LogcatCache
import com.github.kr328.clash.log.LogcatWriter
import com.github.kr328.clash.service.RemoteService
import com.github.kr328.clash.service.remote.ILogObserver
import com.github.kr328.clash.service.remote.IRemoteService
import com.github.kr328.clash.service.remote.unwrap
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.service.util.sendBroadcastSelf
import com.github.kr328.clash.util.logsDir
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.IOException

class LogcatService : Service(), CoroutineScope by CoroutineScope(Dispatchers.Default), IInterface {
    @Volatile
    private var cache = LogcatCache()

    private val connection = object : ServiceConnection {
        override fun onServiceDisconnected(name: ComponentName?) {
            stopSelf()
        }

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            startObserver(service ?: return stopSelf())
        }
    }

    override fun onCreate() {
        super.onCreate()

        running = true
        runCatching { ServiceStore(this).logcatRunning = true }
        sendBroadcastSelf(
            Intent(Intents.ACTION_LOGCAT_STATE_CHANGED).putExtra(Intents.EXTRA_LOGCAT_RUNNING, true)
        )

        createNotificationChannel()

        showNotification()

        bindService(RemoteService::class.intent, connection, Context.BIND_AUTO_CREATE)
    }

    override fun onDestroy() {
        cancel()

        runCatching { unbindService(connection) }

        @Suppress("DEPRECATION")
        stopForeground(true)

        running = false
        runCatching { ServiceStore(this).logcatRunning = false }
        sendBroadcastSelf(
            Intent(Intents.ACTION_LOGCAT_STATE_CHANGED).putExtra(Intents.EXTRA_LOGCAT_RUNNING, false)
        )

        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder {
        return this.asBinder()
    }

    override fun asBinder(): IBinder {
        return object : Binder() {
            override fun queryLocalInterface(descriptor: String): IInterface {
                return this@LogcatService
            }
        }
    }

    suspend fun snapshot(full: Boolean): LogcatCache.Snapshot? {
        return cache.snapshot(full)
    }

    fun clearCache() {
        cache = LogcatCache()
    }

    private fun startObserver(binder: IBinder) {
        if (!binder.isBinderAlive)
            return stopSelf()

        launch(Dispatchers.IO) {
            val service = binder.unwrap(IRemoteService::class).clash()
            val channel = Channel<LogMessage>(CACHE_CAPACITY)

            try {
                logsDir.mkdirs()

                LogcatWriter(this@LogcatService).use {
                    val observer = object : ILogObserver {
                        override fun newItem(log: LogMessage) {
                            channel.trySend(log)
                        }
                    }

                    service.setLogObserver(observer)

                    while (isActive) {
                        val msg = channel.receive()

                        it.appendMessage(msg)

                        cache.append(msg)
                    }
                }
            } catch (e: IOException) {
                Log.e("Write log file: $e", e)
            } finally {
                withContext(NonCancellable) {
                    if (binder.isBinderAlive) {
                        service.setLogObserver(null)
                    }

                    stopSelf()
                }
            }
        }
    }

    private fun createNotificationChannel() {
        NotificationManagerCompat.from(this)
            .createNotificationChannel(
                NotificationChannelCompat.Builder(
                    CHANNEL_ID,
                    NotificationManagerCompat.IMPORTANCE_LOW
                ).setName(getString(DesignR.string.clash_logcat)).build()
            )
    }

    private fun showNotification() {
        val openFullPi = PendingIntent.getActivity(
            this,
            R.id.nf_logcat_status,
            LogcatActivity::class.intent
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        )

        val openQuickPodPi = PendingIntent.getActivity(
            this,
            301,
            QuickHudActivity::class.intent
                .putExtra(Intents.EXTRA_QUICK_HUD_TAB, "logs")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        )

        val stopRecPi = PendingIntent.getBroadcast(
            this,
            302,
            Intent(this, HudLogcatReceiver::class.java).setAction(Intents.ACTION_HUD_STOP_LOGCAT),
            pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        )

        val openArchivesPi = PendingIntent.getActivity(
            this,
            303,
            LogsActivity::class.intent
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        )

        val notification = NotificationCompat
            .Builder(this, CHANNEL_ID)
            .setSmallIcon(com.github.kr328.clash.service.R.drawable.ic_logo_service)
            .setColor(getColorCompat(DesignR.color.color_clash_light))
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentTitle(getString(DesignR.string.clash_logcat))
            .setContentText(getString(DesignR.string.opt_qhud_sc_log_sub_on))
            .setContentIntent(openFullPi)
            .addAction(0, getString(DesignR.string.opt_log_notif_terminal), openQuickPodPi)
            .addAction(0, getString(DesignR.string.opt_log_notif_stop), stopRecPi)
            .addAction(0, getString(DesignR.string.opt_log_notif_archive), openArchivesPi)
            .build()

        startForegroundCompat(R.id.nf_logcat_status, notification)
    }

    companion object {
        private const val CHANNEL_ID = "clash_logcat_channel"
        private const val CACHE_CAPACITY = 128

        @Volatile
        var running: Boolean = false
    }
}
