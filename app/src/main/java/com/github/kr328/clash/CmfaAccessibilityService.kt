package com.github.kr328.clash

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.design.util.TvCompat
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.util.ForegroundAppTracker
import com.github.kr328.clash.util.OnDemandMonitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Privacy-minimal Accessibility Service powering:
 * 1. Real-time foreground app detection (Per-App Start/Stop & Per-App Mode Switching)
 * 2. TV Remote 1-key Quick HUD summon & Phone Volume Key Quick HUD trigger (zero volume side-effect)
 * 3. Direct, zero-FGS [android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY] hosting
 *    via [QuickHudOverlayHost].
 */
class CmfaAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    // Phone Volume Chord state
    private var volUpPressed = false
    private var volDownPressed = false
    private var volUpDownUptimeMs = 0L
    private var volDownDownUptimeMs = 0L
    private var volChordFiredInCycle = false
    private var lastChordTriggerUptimeMs = 0L

    // Phone Vol- double-tap state (zero volume drop on double-tap; preserves single tap & continuous hold)
    private var volDownSingleTapPending = false
    private var volDownDoubleFired = false
    private var volDownHolding = false
    private var volDownHoldStartedLowering = false
    private val volDownSingleTapRunnable = Runnable {
        if (volDownSingleTapPending) {
            volDownSingleTapPending = false
            adjustVolumeStep(AudioManager.ADJUST_LOWER)
        }
    }
    private val volDownHoldRepeatRunnable = object : Runnable {
        override fun run() {
            if (volDownHolding) {
                volDownHoldStartedLowering = true
                adjustVolumeStep(AudioManager.ADJUST_LOWER)
                mainHandler.postDelayed(this, VOLUME_HOLD_REPEAT_MS)
            }
        }
    }

    // Phone Vol+ long-press state (zero volume raise on long-press; short tap raises 1 notch via AudioManager)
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
                info.flags = info.flags or
                    AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS or
                    AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                info.notificationTimeout = 0L
                serviceInfo = info
            }
        }
        val appCtx = applicationContext
        Global.launch(Dispatchers.IO) {
            refreshConfigCache(appCtx)
        }
        ForegroundAppTracker.onServiceStateChanged(this, true)
        OnDemandMonitor.start(this)
        Log.i("CmfaAccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()?.trim().orEmpty()
        if (pkg.isEmpty()) return
        val cls = event.className?.toString()?.trim().orEmpty()

        // Ignore transient Toast / PopupWindow state events
        if (cls.startsWith("android.widget.Toast") ||
            cls.startsWith("android.widget.PopupWindow")
        ) {
            return
        }

        // Ignore AOD / lockscreen transitions while screen is off or locked
        if (getSystemService<PowerManager>()?.isInteractive == false) return
        if (getSystemService<KeyguardManager>()?.isKeyguardLocked == true) return

        if (!isGenuineForegroundApplicationEvent(event, pkg, cls)) return

        ForegroundAppTracker.onForegroundWindowChanged(this, pkg, cls)
    }

    private fun isGenuineForegroundApplicationEvent(
        event: AccessibilityEvent,
        pkg: String,
        cls: String,
    ): Boolean {
        val winList = runCatching { windows }.getOrNull()
        val winId = event.windowId
        if (!winList.isNullOrEmpty() && winId >= 0) {
            val targetWin = winList.firstOrNull { it.id == winId }
            if (targetWin != null) {
                // Reject SYSTEM_ALERT_WINDOW floating balls/translators (TYPE_SYSTEM),
                // soft keyboards (TYPE_INPUT_METHOD), and accessibility overlays.
                if (targetWin.type != AccessibilityWindowInfo.TYPE_APPLICATION) {
                    return false
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && targetWin.isInPictureInPictureMode) {
                    return false
                }
                if (!targetWin.isActive && !targetWin.isFocused) {
                    val otherAppActive = winList.any { w ->
                        w.id != targetWin.id &&
                            w.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                            (w.isActive || w.isFocused)
                    }
                    if (otherAppActive) return false
                }
                return true
            } else {
                // Window already disappeared from WindowManager (e.g. dismissing overlay/popup):
                // only accept if className is an actual declared Activity component.
                return ForegroundAppTracker.isDeclaredActivity(this, pkg, cls)
            }
        }
        return true
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val action = event.action
        val capture = ForegroundAppTracker.remoteKeyCaptureListener

        if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            (ForegroundAppTracker.observeHardwareKeysEnabled || capture != null)
        ) {
            ForegroundAppTracker.onObservedHardwareKey(keyCode)
        }

        // 1. Allow custom remote key recorder dialog in Smart Scenes settings to capture key press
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

        // Consume matching ACTION_UP for non-volume keys whose ACTION_DOWN we consumed
        if (action == KeyEvent.ACTION_UP && consumedNonVolKeyUpCode == keyCode) {
            consumedNonVolKeyUpCode = 0
            return true
        }

        // Fast-path filter: ignore 99.9% of regular D-Pad / keyboard keys BEFORE touching KeyguardManager IPC
        val isVolumeTrigger = (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            cachedPhoneVolumeChordEnabled
        val isTvTrigger = cachedTvShortcutEnabled && isTvShortcutCandidateKey(keyCode)
        if (!isVolumeTrigger && !isTvTrigger) {
            return false
        }

        // Never trigger overlays on locked screen
        if (getSystemService<KeyguardManager>()?.isKeyguardLocked == true) {
            return false
        }

        // 2. Phone Volume Key Trigger
        if (isVolumeTrigger) {
            return handleVolumeKeyTrigger(event)
        }

        // 3. TV Remote 1-Key Quick HUD Shortcut
        if (isTvTrigger) {
            if (handleTvRemoteShortcut(event)) {
                return true
            }
        }

        return false
    }

    private fun isTvShortcutCandidateKey(keyCode: Int): Boolean {
        return when (cachedTvShortcutPreset) {
            "double_menu", "long_menu" -> keyCode == KeyEvent.KEYCODE_MENU
            "prog_red" -> keyCode == KeyEvent.KEYCODE_PROG_RED
            "prog_green" -> keyCode == KeyEvent.KEYCODE_PROG_GREEN
            "prog_yellow" -> keyCode == KeyEvent.KEYCODE_PROG_YELLOW
            "prog_blue" -> keyCode == KeyEvent.KEYCODE_PROG_BLUE
            "info" -> keyCode == KeyEvent.KEYCODE_INFO || keyCode == KeyEvent.KEYCODE_GUIDE
            "custom" -> {
                val target = cachedTvShortcutCustomKeyCode
                target > 0 && keyCode == target
            }
            else -> false
        }
    }

    private fun adjustVolumeStep(direction: Int) {
        runCatching {
            val am = getSystemService<AudioManager>() ?: return
            am.adjustSuggestedStreamVolume(
                direction,
                AudioManager.USE_DEFAULT_STREAM_TYPE,
                AudioManager.FLAG_SHOW_UI
            )
        }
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
                        if (event.repeatCount == 0) {
                            if (volDownSingleTapPending &&
                                (now - lastChordTriggerUptimeMs) >= VOLUME_CHORD_COOLDOWN_MS
                            ) {
                                // 2nd tap within window -> cancel pending single-tap lower & toggle HUD cleanly!
                                mainHandler.removeCallbacks(volDownSingleTapRunnable)
                                mainHandler.removeCallbacks(volDownHoldRepeatRunnable)
                                volDownSingleTapPending = false
                                volDownHolding = false
                                volDownHoldStartedLowering = false
                                volDownDoubleFired = true
                                lastChordTriggerUptimeMs = now
                                triggerQuickHudToggle(interactiveFocus = TvCompat.isTelevision(this))
                                return true
                            }
                            volDownDoubleFired = false
                            volDownHolding = true
                            volDownHoldStartedLowering = false
                            mainHandler.removeCallbacks(volDownHoldRepeatRunnable)
                            mainHandler.postDelayed(volDownHoldRepeatRunnable, VOLUME_HOLD_START_MS)
                        }
                        // Consume DOWN so volume does not drop before we know whether it's a double-tap
                        return true
                    }

                    KeyEvent.ACTION_UP -> {
                        mainHandler.removeCallbacks(volDownHoldRepeatRunnable)
                        volDownHolding = false
                        if (volDownDoubleFired) {
                            volDownDoubleFired = false
                            return true
                        }
                        if (volDownHoldStartedLowering) {
                            volDownHoldStartedLowering = false
                            return true
                        }
                        // First short tap released -> wait briefly for potential 2nd tap before lowering 1 notch
                        volDownSingleTapPending = true
                        mainHandler.removeCallbacks(volDownSingleTapRunnable)
                        mainHandler.postDelayed(volDownSingleTapRunnable, VOLUME_DOUBLE_TAP_DELAY_MS)
                        return true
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
                        // Consume ALL DOWN + repeat events so holding Vol+ NEVER raises system volume!
                        return true
                    }

                    KeyEvent.ACTION_UP -> {
                        mainHandler.removeCallbacks(volUpLongRunnable)
                        val fired = volUpLongFired
                        val wasPending = volUpLongPending
                        volUpLongPending = false
                        volUpLongFired = false
                        if (!fired && wasPending) {
                            // Normal short tap -> synthesize native 1-notch volume raise + UI slider
                            adjustVolumeStep(AudioManager.ADJUST_RAISE)
                        }
                        return true
                    }
                }
                return false
            }

            else -> {
                // "vol_chord": supports simultaneous Vol+ & Vol- press (<= 500ms)
                // OR rapid alternating Vol+ -> Vol- / Vol- -> Vol+ pair (<= 420ms).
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
        mainHandler.removeCallbacks(volDownSingleTapRunnable)
        mainHandler.removeCallbacks(volDownHoldRepeatRunnable)
        if (instance === this) {
            instance = null
        }
        ForegroundAppTracker.onServiceStateChanged(this, false)
        QuickHudOverlayHost.onAccessibilityDisconnected(this)
    }

    companion object {
        private const val VOLUME_CHORD_SIMULTANEOUS_MS = 500L
        private const val VOLUME_CHORD_ROCKER_MS = 420L
        private const val VOLUME_CHORD_COOLDOWN_MS = 550L
        private const val VOLUME_DOUBLE_TAP_DELAY_MS = 270L
        private const val VOLUME_HOLD_START_MS = 320L
        private const val VOLUME_HOLD_REPEAT_MS = 95L
        private const val DOUBLE_TAP_WINDOW_MS = 420L
        private const val LONG_PRESS_MENU_MS = 480L
        private const val LONG_PRESS_VOL_MS = 420L

        @Volatile
        private var cachedPhoneVolumeChordEnabled = true

        @Volatile
        private var cachedPhoneVolumeTriggerMode = "vol_down_double"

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
