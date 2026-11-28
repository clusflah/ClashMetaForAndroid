package com.github.kr328.clash

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.getSystemService
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.github.kr328.clash.common.compat.getColorCompat
import com.github.kr328.clash.common.compat.pendingIntentFlags
import com.github.kr328.clash.common.compat.startForegroundCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.remote.Remote
import com.github.kr328.clash.ui.theme.CmfaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import java.util.Locale
import kotlin.math.roundToInt

/**
 * True non-blocking system floating overlay hosting the Quick HUD Control Pod.
 *
 * Uses [WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE] + [WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL]
 * so all touches outside the floating card pass directly through to apps underneath, allowing the
 * user to operate browsers/apps while observing real-time Clash logs and active connections.
 */
class QuickHudOverlayService : Service(), CoroutineScope by MainScope() {

    private var windowManager: WindowManager? = null
    private var overlayRoot: OverlayRootLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var lifecycleOwner: OverlayComposeOwner? = null
    private var controller: QuickHudController? = null

    private var isMinimized by mutableStateOf(false)
    private var overlayAlpha by mutableFloatStateOf(0.94f)
    private var contentHeightDp by mutableFloatStateOf(190f)

    // Saved expanded position so minimizing/expanding restores gracefully
    private var expandedX: Int = 0
    private var expandedY: Int = 0
    private var miniX: Int = 0
    private var miniY: Int = 0
    private var miniPositionInitialized = false

    // Raw screen-coordinate drag/resize anchor state (prevents WindowManager coordinate feedback jitter)
    private var dragStartRawX = 0f
    private var dragStartRawY = 0f
    private var dragStartWinX = 0
    private var dragStartWinY = 0
    private var resizeStartRawY = 0f
    private var resizeStartHeightDp = 190f

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        Remote.acquireOverlayBinding()
        createNotificationChannel()
        showForegroundNotification()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            Intents.ACTION_QUICK_HUD_OVERLAY_CLOSE -> {
                stopSelf()
                return START_NOT_STICKY
            }
            Intents.ACTION_QUICK_HUD_OVERLAY_TOGGLE_MINI -> {
                if (overlayRoot != null) {
                    setMinimizedState(!isMinimized)
                }
                return START_NOT_STICKY
            }
        }

        if (!canDrawQuickHudOverlay(this)) {
            fallbackToDialogActivity(intent?.getStringExtra(Intents.EXTRA_QUICK_HUD_TAB))
            stopSelf()
            return START_NOT_STICKY
        }

        val tab = parseQuickHudTab(intent?.getStringExtra(Intents.EXTRA_QUICK_HUD_TAB))
        if (overlayRoot == null) {
            if (!attachOverlayWindow(tab)) {
                fallbackToDialogActivity(tab.toExtraKey())
                stopSelf()
                return START_NOT_STICKY
            }
        } else {
            controller?.selectTab(tab)
            if (isMinimized) {
                setMinimizedState(false)
            }
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val lp = layoutParams ?: return
        val root = overlayRoot ?: return
        if (!isMinimized) {
            lp.width = computeExpandedWidthPx()
        }
        clampAndApplyWindowPosition(lp.x, lp.y, root, lp)
    }

    override fun onDestroy() {
        running = false
        controller?.stop()
        controller = null
        detachOverlayWindow()
        Remote.releaseOverlayBinding()
        cancel()
        @Suppress("DEPRECATION")
        stopForeground(true)
        super.onDestroy()
    }

    private fun attachOverlayWindow(initialTab: QuickHudTab): Boolean {
        val wm = getSystemService<WindowManager>() ?: return false
        windowManager = wm

        val themedCtx = buildThemedUiContext()
        val owner = OverlayComposeOwner().apply {
            performAttachAndCreate()
        }
        lifecycleOwner = owner

        val ctrl = QuickHudController(
            context = this,
            scope = this,
            onLaunchActivity = { actIntent ->
                runCatching { startActivity(actIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            },
            onDismiss = { stopSelf() }
        )
        controller = ctrl
        ctrl.start(initialTab)

        val root = OverlayRootLayout(themedCtx)
        val composeView = ComposeView(themedCtx).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(owner))
            setContent {
                CmfaTheme {
                    if (isMinimized) {
                        QuickHudMiniCapsule(
                            controller = ctrl,
                            overlayAlpha = overlayAlpha,
                            onExpand = { setMinimizedState(false) },
                            onDragStart = { beginDrag(root) },
                            onDragMove = { continueDrag(root) },
                        )
                    } else {
                        QuickHudPodCard(
                            controller = ctrl,
                            isFloatingOverlay = true,
                            overlayAlpha = overlayAlpha,
                            contentHeightDp = contentHeightDp.dp,
                            onCycleOpacity = ::cycleOpacity,
                            onMinimize = { setMinimizedState(true) },
                            onDragStart = { beginDrag(root) },
                            onDragMove = { continueDrag(root) },
                            onResizeStart = { beginResize(root) },
                            onResizeMove = { continueResize(root) },
                            onDismiss = { stopSelf() },
                        )
                    }
                }
            }
        }

        root.setViewTreeLifecycleOwner(owner)
        root.setViewTreeSavedStateRegistryOwner(owner)
        root.setViewTreeViewModelStoreOwner(owner)
        root.addView(
            composeView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val dm = resources.displayMetrics
        val expandedWidth = computeExpandedWidthPx()
        expandedX = ((dm.widthPixels - expandedWidth) / 2).coerceAtLeast(0)
        expandedY = getStatusBarHeightPx() + (10 * dm.density).roundToInt()

        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            expandedWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = expandedX
            y = expandedY
        }

        val added = runCatching {
            wm.addView(root, params)
            true
        }.getOrDefault(false)

        if (!added) {
            owner.performDestroy()
            lifecycleOwner = null
            ctrl.stop()
            controller = null
            return false
        }

        overlayRoot = root
        layoutParams = params
        owner.performResume()
        return true
    }

    private fun detachOverlayWindow() {
        val root = overlayRoot
        overlayRoot = null
        layoutParams = null
        if (root != null) {
            runCatching { windowManager?.removeViewImmediate(root) }
        }
        lifecycleOwner?.performDestroy()
        lifecycleOwner = null
    }

    private fun cycleOpacity() {
        overlayAlpha = when {
            overlayAlpha > 0.85f -> 0.72f
            overlayAlpha > 0.60f -> 0.48f
            else -> 0.94f
        }
    }

    private fun setMinimizedState(minimized: Boolean) {
        if (isMinimized == minimized) return
        val lp = layoutParams ?: return
        val root = overlayRoot ?: return
        val dm = resources.displayMetrics

        if (minimized) {
            expandedX = lp.x
            expandedY = lp.y
            isMinimized = true
            lp.width = WindowManager.LayoutParams.WRAP_CONTENT
            if (!miniPositionInitialized) {
                miniX = (12 * dm.density).roundToInt()
                miniY = expandedY.coerceAtLeast(getStatusBarHeightPx() + (8 * dm.density).roundToInt())
                miniPositionInitialized = true
            }
            clampAndApplyWindowPosition(miniX, miniY, root, lp)
        } else {
            miniX = lp.x
            miniY = lp.y
            isMinimized = false
            lp.width = computeExpandedWidthPx()
            clampAndApplyWindowPosition(expandedX, expandedY, root, lp)
        }
    }

    private fun beginDrag(root: OverlayRootLayout) {
        val lp = layoutParams ?: return
        dragStartRawX = root.lastRawX
        dragStartRawY = root.lastRawY
        dragStartWinX = lp.x
        dragStartWinY = lp.y
    }

    private fun continueDrag(root: OverlayRootLayout) {
        val lp = layoutParams ?: return
        val nextX = dragStartWinX + (root.lastRawX - dragStartRawX).roundToInt()
        val nextY = dragStartWinY + (root.lastRawY - dragStartRawY).roundToInt()
        clampAndApplyWindowPosition(nextX, nextY, root, lp)
    }

    private fun beginResize(root: OverlayRootLayout) {
        resizeStartRawY = root.lastRawY
        resizeStartHeightDp = contentHeightDp
    }

    private fun continueResize(root: OverlayRootLayout) {
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val deltaDp = (root.lastRawY - resizeStartRawY) / density
        val maxContentDp = ((resources.displayMetrics.heightPixels / density) * 0.52f).coerceIn(220f, 440f)
        contentHeightDp = (resizeStartHeightDp + deltaDp).coerceIn(120f, maxContentDp)
    }

    private fun clampAndApplyWindowPosition(
        targetX: Int,
        targetY: Int,
        root: OverlayRootLayout,
        lp: WindowManager.LayoutParams,
    ) {
        val dm = resources.displayMetrics
        val viewW = if (lp.width > 0) lp.width else root.width.coerceAtLeast((140 * dm.density).roundToInt())
        val viewH = root.height.coerceAtLeast((44 * dm.density).roundToInt())
        val maxX = (dm.widthPixels - viewW).coerceAtLeast(0)
        val minY = getStatusBarHeightPx() / 2
        val maxY = (dm.heightPixels - viewH - (16 * dm.density).roundToInt()).coerceAtLeast(minY)

        lp.x = targetX.coerceIn(0, maxX)
        lp.y = targetY.coerceIn(minY, maxY)
        if (isMinimized) {
            miniX = lp.x
            miniY = lp.y
        } else {
            expandedX = lp.x
            expandedY = lp.y
        }
        runCatching { windowManager?.updateViewLayout(root, lp) }
    }

    private fun computeExpandedWidthPx(): Int {
        val dm = resources.displayMetrics
        val maxDp = if (dm.widthPixels / dm.density >= 600f) 440f else 370f
        val desired = (dm.widthPixels * 0.90f).roundToInt()
        return desired.coerceAtMost((maxDp * dm.density).roundToInt())
    }

    private fun getStatusBarHeightPx(): Int {
        val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) resources.getDimensionPixelSize(resId)
        else (28 * resources.displayMetrics.density).roundToInt()
    }

    private fun buildThemedUiContext(): Context {
        val configured = runCatching {
            val prefs = getSharedPreferences("ui", Context.MODE_PRIVATE)
            val fontPreset = prefs.getString("font_scale_preset", "default") ?: "default"
            val lang = prefs.getString("app_language", "system") ?: "system"
            val scale = when (fontPreset) {
                "small" -> 0.85f
                "large" -> 1.15f
                "xlarge" -> 1.30f
                else -> 1.0f
            }
            val locale = when (lang) {
                "zh-CN" -> Locale.SIMPLIFIED_CHINESE
                "zh-TW" -> Locale.TRADITIONAL_CHINESE
                "en" -> Locale.ENGLISH
                else -> null
            }
            if (scale == 1.0f && locale == null) {
                this
            } else {
                val cfg = Configuration(resources.configuration)
                if (scale != 1.0f) {
                    cfg.fontScale = (cfg.fontScale.takeIf { it > 0f } ?: 1.0f) * scale
                }
                if (locale != null) {
                    cfg.setLocale(locale)
                }
                createConfigurationContext(cfg)
            }
        }.getOrDefault(this)
        return ContextThemeWrapper(configured, R.style.QuickHudTheme)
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

        startForegroundCompat(R.id.nf_quick_hud_overlay, notification)
    }

    private class OverlayRootLayout(context: Context) : FrameLayout(context) {
        var lastRawX: Float = 0f
            private set
        var lastRawY: Float = 0f
            private set

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            lastRawX = ev.rawX
            lastRawY = ev.rawY
            return super.dispatchTouchEvent(ev)
        }
    }

    private class OverlayComposeOwner :
        LifecycleOwner,
        SavedStateRegistryOwner,
        ViewModelStoreOwner {

        private val lifecycleRegistry = LifecycleRegistry(this)
        private val savedStateController = SavedStateRegistryController.create(this)
        override val viewModelStore: ViewModelStore = ViewModelStore()

        override val lifecycle: Lifecycle
            get() = lifecycleRegistry

        override val savedStateRegistry: SavedStateRegistry
            get() = savedStateController.savedStateRegistry

        fun performAttachAndCreate() {
            savedStateController.performAttach()
            savedStateController.performRestore(null)
            lifecycleRegistry.currentState = Lifecycle.State.CREATED
        }

        fun performResume() {
            lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        }

        fun performDestroy() {
            lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
            viewModelStore.clear()
        }
    }

    companion object {
        private const val CHANNEL_ID = "clash_quick_hud_overlay_channel"

        @Volatile
        var running: Boolean = false
    }
}
