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
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.design.util.TvCompat
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.util.ForegroundAppTracker
import com.github.kr328.clash.util.OnDemandMonitor
import kotlin.math.abs

/**
 * Privacy-minimal Accessibility Service powering:
 * 1. Real-time foreground app detection (Per-App Start/Stop & Per-App Mode Switching)
 * 2. TV Remote 1-key Quick HUD summon & Phone Volume Key Quick HUD trigger
 * 3. Direct, zero-FGS [android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY] hosting
 *    via [QuickHudOverlayHost] (never blocked by OEM background-service or overlay restrictions).
 */
class CmfaAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    // Phone Volume Key state (NEVER uses consumedKeyUpCode so pressed flags can NEVER get stuck!)
    private var volUpPressed = false
    private var volDownPressed = false
    private var volUpDownUptimeMs = 0L
    private var volDownDownUptimeMs = 0L
    private var volChordFiredInCycle = false
    private var lastChordTriggerUptimeMs = 0L

    // Phone Vol- double-tap / Vol+ long-press state
    private var lastVolDownUpUptimeMs = 0L
    private var volUpLongPending = false
    private var volUpLongFired = false
    private val volUpLongRunnable = Runnable {
        if (volUpLongPending && !volUpLongFired) {
            volUpLongFired = true
            lastChordTriggerUptimeMs = SystemClock.uptimeMillis()
            triggerQuickHudToggle(interactiveFocus = TvCompat.isTelevision(this))
        }
    }

    // TV remote double-press / long-press state
    private var lastDoubleCandidateKeyCode = 0
    private var lastDoubleCandidateUpMs = 0L
    private var consumedNonVolKeyUpCode = 0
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
        val keyCode = event.keyCode
        val action = event.action

        if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            ForegroundAppTracker.onObservedHardwareKey(keyCode)
        }

        // 1. Allow custom remote key recorder dialog in Smart Scenes settings to capture key press
        val capture = ForegroundAppTracker.remoteKeyCaptureListener
        if (capture != null && !ForegroundAppTracker.isReservedNavigationKey(keyCode)) {
            if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (capture.invoke(keyCode)) {
                    consumedNonVolKeyUpCode = keyCode
                    return true
                }
            } else if (action == KeyEvent.ACTION_UP && consumedNonVolKeyUpCode == keyCode) {
                consumedNonVolKeyUpCode = 0
                return true
            }
        }

        // Never trigger overlays on locked screen
        if (getSystemService<KeyguardManager>()?.isKeyguardLocked == true) {
            return false
        }

        // 2. Phone Volume Key Trigger (handled BEFORE consumedNonVolKeyUpCode so ACTION_UP always resets state!)
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (cachedPhoneVolumeChordEnabled) {
                return handleVolumeKeyTrigger(event)
            }
            return false
        }

        // Consume matching ACTION_UP for non-volume keys whose ACTION_DOWN we consumed
        if (action == KeyEvent.ACTION_UP && consumedNonVolKeyUpCode == keyCode) {
            consumedNonVolKeyUpCode = 0
            return true
        }

        // 3. TV Remote 1-Key Quick HUD Shortcut
        if (cachedTvShortcutEnabled) {
            if (handleTvRemoteShortcut(event)) {
                return true
            }
        }

        return false
    }

    private fun handleVolumeKeyTrigger(event: KeyEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        val isUpKey = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP

        // Auto-recover from any stale pressed flags if the OS ever dropped an ACTION_UP
        if (volUpPressed && (now - volUpDownUptimeMs) > 2500L) volUpPressed = false
        if (volDownPressed && (now - volDownDownUptimeMs) > 2500L) volDownPressed = false
        if (!volUpPressed && !volDownPressed) volChordFiredInCycle = false

        when (cachedPhoneVolumeTriggerMode) {
            "vol_down_double" -> {
                if (isUpKey) return false
                when (event.action) {
                    KeyEvent.ACTION_DOWN -> {
                        if (event.repeatCount == 0 &&
                            (now - lastChordTriggerUptimeMs) >= VOLUME_CHORD_COOLDOWN_MS &&
                            (now - lastVolDownUpUptimeMs) <= DOUBLE_TAP_WINDOW_MS
                        ) {
                            lastVolDownUpUptimeMs = 0L
                            lastChordTriggerUptimeMs = now
                            volChordFiredInCycle = true
                            triggerQuickHudToggle(interactiveFocus = TvCompat.isTelevision(this))
                            return true
                        }
                        return volChordFiredInCycle
                    }
                    KeyEvent.ACTION_UP -> {
                        if (volChordFiredInCycle) {
                            volChordFiredInCycle = false
                            return true
                        }
                        lastVolDownUpUptimeMs = now
                        return false
                    }
                }
                return false
            }

            "vol_up_long" -> {
                if (!isUpKey) return false
                when (event.action) {
                    KeyEvent.ACTION_DOWN -> {
                        if (event.repeatCount == 0) {
                            volUpLongPending = true
                            volUpLongFired = false
                            mainHandler.removeCallbacks(volUpLongRunnable)
                            mainHandler.postDelayed(volUpLongRunnable, LONG_PRESS_VOL_MS)
                        }
                        return volUpLongFired
                    }
                    KeyEvent.ACTION_UP -> {
                        mainHandler.removeCallbacks(volUpLongRunnable)
                        val fired = volUpLongFired
                        volUpLongPending = false
                        volUpLongFired = false
                        return fired
                    }
                }
                return false
            }

            else -> {
                // Default "vol_chord": supports BOTH simultaneous Vol+ & Vol- press (<= 500ms)
                // AND rapid single-rocker Vol+ -> Vol- / Vol- -> Vol+ pair (<= 350ms).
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
                                triggerQuickHudToggle(interactiveFocus = TvCompat.isTelevision(this))
                                return true
                            }
                        }

                        return volChordFiredInCycle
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
        }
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
            consumedNonVolKeyUpCode = targetKeyCode
            triggerQuickHudToggle(interactiveFocus = true)
            return true
        }
        return event.action == KeyEvent.ACTION_DOWN && event.repeatCount > 0
    }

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
                    consumedNonVolKeyUpCode = targetKeyCode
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
        // Directly attach/toggle the Accessibility Overlay in-process on main thread!
        // Never needs startForegroundService(), bypassing HyperOS/ColorOS/OriginOS/Android 14+ FGS blocks.
        mainHandler.post {
            val handled = QuickHudOverlayHost.toggleDirect(
                context = this,
                interactiveFocus = interactiveFocus
            )
            if (!handled) {
                runCatching {
                    val fallback = Intent(this, QuickHudActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    startActivity(fallback)
                }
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
        mainHandler.removeCallbacks(volUpLongRunnable)
        if (instance === this) {
            instance = null
        }
        ForegroundAppTracker.onServiceStateChanged(this, false)
        QuickHudOverlayHost.onAccessibilityDisconnected(this)
    }

    companion object {
        private const val VOLUME_CHORD_SIMULTANEOUS_MS = 500L
        private const val VOLUME_CHORD_ROCKER_MS = 350L
        private const val VOLUME_CHORD_COOLDOWN_MS = 650L
        private const val DOUBLE_TAP_WINDOW_MS = 420L
        private const val LONG_PRESS_MENU_MS = 480L
        private const val LONG_PRESS_VOL_MS = 520L

        @Volatile
        private var cachedPhoneVolumeChordEnabled = true

        @Volatile
        private var cachedPhoneVolumeTriggerMode = "vol_chord"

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
                cachedPhoneVolumeTriggerMode = store.phoneVolumeTriggerMode
                cachedTvShortcutEnabled = store.tvShortcutEnabled
                cachedTvShortcutPreset = store.tvShortcutPreset
                cachedTvShortcutCustomKeyCode = store.tvShortcutCustomKeyCode
                cachedTvShortcutCustomDoubleTap = store.tvShortcutCustomDoubleTap
            }
        }
    }
}
