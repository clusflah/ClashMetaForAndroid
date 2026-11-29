package com.github.kr328.clash

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.compat.startForegroundServiceCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.design.util.TvCompat
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.util.ForegroundAppTracker
import com.github.kr328.clash.util.OnDemandMonitor
import kotlin.math.abs

/**
 * Privacy-minimal Accessibility Service powering:
 * 1. Real-time foreground app detection (Per-App Start/Stop & Per-App Mode Switching)
 * 2. TV Remote 1-key Quick HUD summon & Phone Volume Up+Down Quick HUD chord
 * 3. Permission-free [android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY] host token
 *    for TVs / Android Go firmwares where SYSTEM_ALERT_WINDOW is hidden or disabled.
 *
 * Strictly configured with `canRetrieveWindowContent="false"`, `canRequestFilterKeyEvents="true"`,
 * `notificationTimeout="0"`, and `typeWindowStateChanged` only.
 */
class CmfaAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    // Phone Volume Up + Volume Down chord state (supports both simultaneous press & rapid rocker press)
    private var volUpPressed = false
    private var volDownPressed = false
    private var volUpDownUptimeMs = 0L
    private var volDownDownUptimeMs = 0L
    private var volChordFiredInCycle = false
    private var lastChordTriggerUptimeMs = 0L

    // TV remote double-press / long-press state
    private var lastDoubleCandidateKeyCode = 0
    private var lastDoubleCandidateUpMs = 0L
    private var consumedKeyUpCode = 0
    private var longMenuPending = false
    private var longMenuFired = false

    private val longMenuRunnable = Runnable {
        if (longMenuPending && !longMenuFired) {
            longMenuFired = true
            triggerQuickHudToggle(interactiveFocus = true)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        runCatching {
            val info = serviceInfo
            if (info != null) {
                info.flags = info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
                info.notificationTimeout = 0L
                serviceInfo = info
            }
        }
        refreshConfigCache(this)
        ForegroundAppTracker.onServiceStateChanged(this, true)
        OnDemandMonitor.start(this)
        Log.i("CmfaAccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString().orEmpty()
        val cls = event.className?.toString().orEmpty()
        if (pkg.isNotBlank()) {
            ForegroundAppTracker.onForegroundWindowChanged(this, pkg, cls)
        }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        // 1. Allow custom remote key recorder dialog in Smart Scenes settings to capture key press
        val capture = ForegroundAppTracker.remoteKeyCaptureListener
        if (capture != null && !ForegroundAppTracker.isReservedNavigationKey(event.keyCode)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (capture.invoke(event.keyCode)) {
                    consumedKeyUpCode = event.keyCode
                    return true
                }
            } else if (event.action == KeyEvent.ACTION_UP && consumedKeyUpCode == event.keyCode) {
                consumedKeyUpCode = 0
                return true
            }
        }

        // Never trigger overlays on locked screen
        if (getSystemService<KeyguardManager>()?.isKeyguardLocked == true) {
            return false
        }

        val keyCode = event.keyCode
        val action = event.action

        // Consume matching ACTION_UP for keys whose ACTION_DOWN we consumed
        if (action == KeyEvent.ACTION_UP && consumedKeyUpCode == keyCode) {
            consumedKeyUpCode = 0
            return true
        }

        // 2. Phone Volume Up + Volume Down Chord (zero-IPC in-memory check)
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (cachedPhoneVolumeChordEnabled) {
                return handleVolumeChordKey(event)
            }
            return false
        }

        // 3. TV Remote 1-Key Quick HUD Shortcut (zero-IPC in-memory check)
        if (cachedTvShortcutEnabled) {
            if (handleTvRemoteShortcut(event)) {
                return true
            }
        }

        return false
    }

    private fun handleVolumeChordKey(event: KeyEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        val isUpKey = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP

        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    val otherDownAt = if (isUpKey) volDownDownUptimeMs else volUpDownUptimeMs
                    val otherPressed = if (isUpKey) volDownPressed else volUpPressed

                    if (isUpKey) {
                        volUpPressed = true
                        volUpDownUptimeMs = now
                    } else {
                        volDownPressed = true
                        volDownDownUptimeMs = now
                    }

                    val inCooldown = (now - lastChordTriggerUptimeMs) < VOLUME_CHORD_COOLDOWN_MS
                    val simultaneous = otherPressed && abs(volUpDownUptimeMs - volDownDownUptimeMs) <= VOLUME_CHORD_SIMULTANEOUS_MS
                    val quickRockerPair = otherDownAt > 0L && (now - otherDownAt) <= VOLUME_CHORD_ROCKER_MS

                    if (!inCooldown && !volChordFiredInCycle && (simultaneous || quickRockerPair)) {
                        volChordFiredInCycle = true
                        lastChordTriggerUptimeMs = now
                        volUpDownUptimeMs = 0L
                        volDownDownUptimeMs = 0L
                        consumedKeyUpCode = event.keyCode
                        triggerQuickHudToggle(interactiveFocus = TvCompat.isTelevision(this))
                        return true
                    }
                }

                // Suppress repeat volume ticks once chord has fired in this hold cycle
                if (volChordFiredInCycle) return true
                return false
            }

            KeyEvent.ACTION_UP -> {
                val consumeUp = volChordFiredInCycle
                if (isUpKey) {
                    volUpPressed = false
                } else {
                    volDownPressed = false
                }
                if (!volUpPressed && !volDownPressed) {
                    volChordFiredInCycle = false
                }
                return consumeUp
            }
        }
        return false
    }

    private fun handleTvRemoteShortcut(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val action = event.action

        return when (cachedTvShortcutPreset) {
            "double_menu" -> {
                if (keyCode == KeyEvent.KEYCODE_MENU) {
                    handleDoubleTapShortcut(event, keyCode)
                } else false
            }

            "long_menu" -> {
                if (keyCode != KeyEvent.KEYCODE_MENU) return false
                when (action) {
                    KeyEvent.ACTION_DOWN -> {
                        if (event.repeatCount == 0) {
                            longMenuPending = true
                            longMenuFired = false
                            mainHandler.removeCallbacks(longMenuRunnable)
                            mainHandler.postDelayed(longMenuRunnable, LONG_PRESS_MENU_MS)
                        }
                        longMenuFired
                    }
                    KeyEvent.ACTION_UP -> {
                        mainHandler.removeCallbacks(longMenuRunnable)
                        val fired = longMenuFired
                        longMenuPending = false
                        longMenuFired = false
                        fired
                    }
                    else -> false
                }
            }

            "prog_red" -> handleSingleKeyShortcut(event, KeyEvent.KEYCODE_PROG_RED)
            "prog_green" -> handleSingleKeyShortcut(event, KeyEvent.KEYCODE_PROG_GREEN)
            "prog_yellow" -> handleSingleKeyShortcut(event, KeyEvent.KEYCODE_PROG_YELLOW)
            "prog_blue" -> handleSingleKeyShortcut(event, KeyEvent.KEYCODE_PROG_BLUE)
            "info" -> {
                if (keyCode == KeyEvent.KEYCODE_INFO || keyCode == KeyEvent.KEYCODE_GUIDE) {
                    handleSingleKeyShortcut(event, keyCode)
                } else false
            }

            "custom" -> {
                val target = cachedTvShortcutCustomKeyCode
                if (target <= 0 || keyCode != target || ForegroundAppTracker.isReservedNavigationKey(target)) {
                    false
                } else if (cachedTvShortcutCustomDoubleTap) {
                    handleDoubleTapShortcut(event, target)
                } else {
                    handleSingleKeyShortcut(event, target)
                }
            }

            else -> false
        }
    }

    private fun handleSingleKeyShortcut(event: KeyEvent, targetKeyCode: Int): Boolean {
        if (event.keyCode != targetKeyCode) return false
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            TvCompat.dpadSessionActive = true
            consumedKeyUpCode = targetKeyCode
            triggerQuickHudToggle(interactiveFocus = true)
            return true
        }
        return event.action == KeyEvent.ACTION_DOWN && event.repeatCount > 0
    }

    /**
     * Zero-latency double-press detector: first press passes straight through (`false`) so native
     * single-press Menu inside players (Kodi / Emby / YouTube) keeps working with 0ms delay;
     * second press within [DOUBLE_TAP_WINDOW_MS] is consumed and toggles Quick HUD.
     */
    private fun handleDoubleTapShortcut(event: KeyEvent, targetKeyCode: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0 &&
                    lastDoubleCandidateKeyCode == targetKeyCode &&
                    now - lastDoubleCandidateUpMs <= DOUBLE_TAP_WINDOW_MS
                ) {
                    lastDoubleCandidateKeyCode = 0
                    lastDoubleCandidateUpMs = 0L
                    TvCompat.dpadSessionActive = true
                    consumedKeyUpCode = targetKeyCode
                    triggerQuickHudToggle(interactiveFocus = true)
                    return true
                }
            }
            KeyEvent.ACTION_UP -> {
                lastDoubleCandidateKeyCode = targetKeyCode
                lastDoubleCandidateUpMs = now
            }
        }
        return false
    }

    private fun triggerQuickHudToggle(interactiveFocus: Boolean) {
        val intent = Intent(this, QuickHudOverlayService::class.java).apply {
            action = Intents.ACTION_QUICK_HUD_OVERLAY_TOGGLE
            putExtra(Intents.EXTRA_QUICK_HUD_INTERACTIVE_FOCUS, interactiveFocus)
        }
        val started = runCatching {
            startForegroundServiceCompat(intent)
            true
        }.getOrElse {
            runCatching {
                startService(intent)
                true
            }.getOrDefault(false)
        }

        if (!started) {
            runCatching {
                val fallback = Intent(this, QuickHudActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(fallback)
            }
        }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        cleanupInstance()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanupInstance()
        super.onDestroy()
    }

    private fun cleanupInstance() {
        mainHandler.removeCallbacks(longMenuRunnable)
        if (instance === this) {
            instance = null
        }
        ForegroundAppTracker.onServiceStateChanged(this, false)
        if (QuickHudOverlayService.running) {
            runCatching {
                startService(
                    Intent(this, QuickHudOverlayService::class.java)
                        .setAction(Intents.ACTION_QUICK_HUD_OVERLAY_REBIND_A11Y)
                )
            }
        }
    }

    companion object {
        private const val VOLUME_CHORD_SIMULTANEOUS_MS = 450L
        private const val VOLUME_CHORD_ROCKER_MS = 280L
        private const val VOLUME_CHORD_COOLDOWN_MS = 650L
        private const val DOUBLE_TAP_WINDOW_MS = 400L
        private const val LONG_PRESS_MENU_MS = 480L

        @Volatile
        private var cachedPhoneVolumeChordEnabled = true

        @Volatile
        private var cachedTvShortcutEnabled = true

        @Volatile
        private var cachedTvShortcutPreset = "double_menu"

        @Volatile
        private var cachedTvShortcutCustomKeyCode = 0

        @Volatile
        private var cachedTvShortcutCustomDoubleTap = false

        @Volatile
        var instance: CmfaAccessibilityService? = null
            private set

        val isConnected: Boolean
            get() = instance != null

        fun refreshConfigCache(context: Context) {
            runCatching {
                val store = ServiceStore(context.applicationContext)
                cachedPhoneVolumeChordEnabled = store.phoneVolumeChordEnabled
                cachedTvShortcutEnabled = store.tvShortcutEnabled
                cachedTvShortcutPreset = store.tvShortcutPreset
                cachedTvShortcutCustomKeyCode = store.tvShortcutCustomKeyCode
                cachedTvShortcutCustomDoubleTap = store.tvShortcutCustomDoubleTap
            }
        }
    }
}
