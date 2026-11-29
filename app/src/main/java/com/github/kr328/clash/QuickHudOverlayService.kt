package com.github.kr328.clash

import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.res.Configuration
import android.os.IBinder
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.github.kr328.clash.common.compat.getColorCompat
import com.github.kr328.clash.common.compat.pendingIntentFlags
import com.github.kr328.clash.common.compat.startForegroundCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.design.util.TvCompat

/**
 * Foreground service wrapper hosting [QuickHudOverlayHost] when launched from Notification / Tile /
 * Activity (especially when Accessibility Service is not active and SYSTEM_ALERT_WINDOW is used).
 */
class QuickHudOverlayService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        createNotificationChannel()
        showForegroundNotification()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            Intents.ACTION_QUICK_HUD_OVERLAY_CLOSE -> {
                QuickHudOverlayHost.dismiss(notifyOwner = false)
                stopSelf()
                return START_NOT_STICKY
            }

            Intents.ACTION_QUICK_HUD_OVERLAY_TOGGLE_MINI -> {
                QuickHudOverlayHost.toggleMinimized()
                return START_NOT_STICKY
            }

            Intents.ACTION_QUICK_HUD_OVERLAY_REBIND_A11Y -> {
                QuickHudOverlayHost.onAccessibilityDisconnected(this)
                if (!QuickHudOverlayHost.isShowing) {
                    stopSelf()
                }
                return START_NOT_STICKY
            }

            Intents.ACTION_QUICK_HUD_OVERLAY_TOGGLE -> {
                val wantFocus = intent.getBooleanExtra(
                    Intents.EXTRA_QUICK_HUD_INTERACTIVE_FOCUS,
                    TvCompat.isTelevision(this)
                )
                if (!canDrawQuickHudOverlay(this)) {
                    fallbackToDialogActivity(intent.getStringExtra(Intents.EXTRA_QUICK_HUD_TAB))
                    stopSelf()
                    return START_NOT_STICKY
                }
                val tab = parseQuickHudTab(intent.getStringExtra(Intents.EXTRA_QUICK_HUD_TAB))
                QuickHudOverlayHost.toggleDirect(this, wantFocus, tab)
                if (!QuickHudOverlayHost.isShowing) {
                    stopSelf()
                }
                return START_NOT_STICKY
            }
        }

        if (!canDrawQuickHudOverlay(this)) {
            fallbackToDialogActivity(intent?.getStringExtra(Intents.EXTRA_QUICK_HUD_TAB))
            stopSelf()
            return START_NOT_STICKY
        }

        val wantFocus = intent?.getBooleanExtra(
            Intents.EXTRA_QUICK_HUD_INTERACTIVE_FOCUS,
            TvCompat.isTelevision(this)
        ) ?: TvCompat.isTelevision(this)

        val tab = parseQuickHudTab(intent?.getStringExtra(Intents.EXTRA_QUICK_HUD_TAB))
        val shown = QuickHudOverlayHost.show(
            context = this,
            tab = tab,
            interactiveFocus = wantFocus,
            onDismissed = { stopSelf() }
        )
        if (!shown) {
            fallbackToDialogActivity(tab.toExtraKey())
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        QuickHudOverlayHost.onConfigurationChanged()
    }

    override fun onDestroy() {
        running = false
        if (QuickHudOverlayHost.isShowing && !QuickHudOverlayHost.usingAccessibilityOverlay) {
            QuickHudOverlayHost.dismiss(notifyOwner = false)
        }
        @Suppress("DEPRECATION")
        stopForeground(true)
        super.onDestroy()
    }

    private fun fallbackToDialogActivity(tab: String?) {
        runCatching {
            val fallback = Intent(this, QuickHudActivity::class.java).apply {
                putExtra(Intents.EXTRA_QUICK_HUD_FORCE_DIALOG, true)
                if (!tab.isNullOrBlank()) {
                    putExtra(Intents.EXTRA_QUICK_HUD_TAB, tab)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(fallback)
        }
    }

    private fun createNotificationChannel() {
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(
                CHANNEL_ID,
                NotificationManagerCompat.IMPORTANCE_MIN
            ).setName(getString(DesignR.string.opt_qhud_title)).build()
        )
    }

    private fun showForegroundNotification() {
        val togglePi = PendingIntent.getService(
            this,
            401,
            Intent(this, QuickHudOverlayService::class.java).setAction(Intents.ACTION_QUICK_HUD_OVERLAY_TOGGLE_MINI),
            pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        )
        val closePi = PendingIntent.getService(
            this,
            402,
            Intent(this, QuickHudOverlayService::class.java).setAction(Intents.ACTION_QUICK_HUD_OVERLAY_CLOSE),
            pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.github.kr328.clash.service.R.drawable.ic_logo_service)
            .setColor(getColorCompat(DesignR.color.color_clash_light))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentTitle(getString(DesignR.string.opt_qhud_overlay_notif_title))
            .setContentText(getString(DesignR.string.opt_qhud_overlay_notif_desc))
            .setContentIntent(togglePi)
            .addAction(0, getString(DesignR.string.opt_qhud_overlay_toggle_mini), togglePi)
            .addAction(0, getString(DesignR.string.opt_qhud_overlay_close), closePi)
            .build()

        runCatching {
            startForegroundCompat(R.id.nf_quick_hud_overlay, notification)
        }
    }

    companion object {
        private const val CHANNEL_ID = "clash_quick_hud_overlay_channel"

        @Volatile
        var running: Boolean = false
    }
}
