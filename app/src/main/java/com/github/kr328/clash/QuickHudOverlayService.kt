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
import android.view.KeyEvent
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
import com.github.kr328.clash.design.util.TvCompat
import com.github.kr328.clash.remote.Remote
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.ui.theme.CmfaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Dual-backend floating Quick HUD Overlay supporting:
 * 1. Permission-free [WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY] via [CmfaAccessibilityService]
 *    (works on Android TV / Sony Bravia / Android Go without SYSTEM_ALERT_WINDOW)
 * 2. Standard [WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY]
 * 3. Seamless TV D-Pad interactive focus takeover when expanded + non-focusable corner mini badge when collapsed,
 *    so underlying video players never pause!
 */
class QuickHudOverlayService : Service(), CoroutineScope by MainScope() {

    private var windowManager: WindowManager? = null
    private var overlayRoot: OverlayRootLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var lifecycleOwner: OverlayComposeOwner? = null
    private var controller: QuickHudController? = null
    private var usingAccessibilityOverlay = false

    private var isMinimized by mutableStateOf(false)
    private var interactiveDpadFocus by mutableStateOf(false)
    private var overlayAlpha by mutableFloatStateOf(0.94f)
    private var contentHeightDp by mutableFloatStateOf(205f)
    private var tvCorner by mutableStateOf("top_end")

    // Saved expanded / mini positions
    private var expandedX: Int = 0
    private var expandedY: Int = 0
    private var miniX: Int = 0
    private var miniY: Int = 0
    private var miniPositionInitialized = false
    private var customDraggedExpanded = false

    // Raw screen-coordinate drag/resize anchor state
    private var dragStartRawX = 0f
    private var dragStartRawY = 0f
    private var dragStartWinX = 0
    private var dragStartWinY = 0
    private var resizeStartRawY = 0f
    private var resizeStartHeightDp = 205f

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        tvCorner = ServiceStore(this).tvOverlayCorner
        if (TvCompat.isTelevision(this)) {
            contentHeightDp = 240f
        }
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

            Intents.ACTION_QUICK_HUD_OVERLAY_REBIND_A11Y -> {
                if (usingAccessibilityOverlay && !CmfaAccessibilityService.isConnected) {
                    val currentTab = controller?.activeTab ?: QuickHudTab.PROXIES
                    detachOverlayWindow()
                    if (!hasSystemOverlayPermission(this) || !attachOverlayWindow(currentTab)) {
                        stopSelf()
                    }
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

                if (overlayRoot == null) {
                    interactiveDpadFocus = wantFocus
                    val tab = parseQuickHudTab(intent.getStringExtra(Intents.EXTRA_QUICK_HUD_TAB))
                    if (!attachOverlayWindow(tab)) {
                        fallbackToDialogActivity(tab.toExtraKey())
                        stopSelf()
                    }
                } else if (isMinimized) {
                    interactiveDpadFocus = wantFocus
                    setMinimizedState(false)
                } else {
                    handleDismissOrCollapse()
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
        interactiveDpadFocus = wantFocus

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
            } else {
                syncWindowFocusFlags()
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

    private fun handleDismissOrCollapse() {
        val store = ServiceStore(this)
        if (TvCompat.isTelevision(this) && store.tvCloseToMiniCapsule && !isMinimized) {
            setMinimizedState(true)
        } else {
            stopSelf()
        }
    }

    private fun attachOverlayWindow(initialTab: QuickHudTab): Boolean {
        val store = ServiceStore(this)
        tvCorner = store.tvOverlayCorner

        // Resolve WindowManager & Window Type: prefer Accessibility Overlay when connected
        val a11yInstance = CmfaAccessibilityService.instance
        val tryA11yFirst = Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1 &&
            a11yInstance != null &&
            (store.preferAccessibilityOverlay || !hasSystemOverlayPermission(this))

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
            onDismiss = { handleDismissOrCollapse() },
            onInlineInputModeChanged = {
                syncWindowFocusFlags()
            }
        )
        controller = ctrl
        ctrl.start(initialTab)

        val root = OverlayRootLayout(
            context = themedCtx,
            onBackPressed = ::handleOverlayBackKey,
            onCycleTabByKey = ::cycleTabByDirection,
            onOutsideTouch = {
                if (interactiveDpadFocus && !TvCompat.isTelevision(this) && ctrl.inlineQuickRuleSeed == null) {
                    interactiveDpadFocus = false
                    syncWindowFocusFlags()
                }
            }
        )

        val isTvDevice = TvCompat.isTelevision(this)
        val composeView = ComposeView(themedCtx).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(owner))
            setContent {
                CmfaTheme {
                    if (isMinimized) {
                        QuickHudMiniCapsule(
                            controller = ctrl,
                            overlayAlpha = overlayAlpha,
                            showActiveNode = isTvDevice,
                            onExpand = { setMinimizedState(false) },
                            onDragStart = { beginDrag(root) },
                            onDragMove = { continueDrag(root) },
                        )
                    } else {
                        QuickHudPodCard(
                            controller = ctrl,
                            isFloatingOverlay = true,
                            isTvOverlay = isTvDevice,
                            overlayAlpha = overlayAlpha,
                            contentHeightDp = contentHeightDp.dp,
                            onCycleOpacity = ::cycleOpacity,
                            onCycleCornerDock = ::cycleCornerDock,
                            onMinimize = { setMinimizedState(true) },
                            onDragStart = { beginDrag(root) },
                            onDragMove = { continueDrag(root) },
                            onResizeStart = { beginResize(root) },
                            onResizeMove = { continueResize(root) },
                            onDismiss = { handleDismissOrCollapse() },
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

        val expandedWidth = computeExpandedWidthPx()
        val (initX, initY) = computeDockedExpandedPosition(expandedWidth)
        expandedX = initX
        expandedY = initY

        val baseFlags = computeWindowFlags(minimized = isMinimized, ctrl = ctrl)

        var added = false
        if (tryA11yFirst) {
            val a11yWm = a11yInstance?.getSystemService<WindowManager>()
            if (a11yWm != null) {
                val a11yParams = WindowManager.LayoutParams(
                    expandedWidth,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    baseFlags,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = expandedX
                    y = expandedY
                }
                added = runCatching {
                    a11yWm.addView(root, a11yParams)
                    windowManager = a11yWm
                    layoutParams = a11yParams
                    usingAccessibilityOverlay = true
                    true
                }.getOrDefault(false)
            }
        }

        if (!added && hasSystemOverlayPermission(this)) {
            val sysWm = getSystemService<WindowManager>()
            if (sysWm != null) {
                val sysType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                }
                val sysParams = WindowManager.LayoutParams(
                    expandedWidth,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    sysType,
                    baseFlags,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = expandedX
                    y = expandedY
                }
                added = runCatching {
                    sysWm.addView(root, sysParams)
                    windowManager = sysWm
                    layoutParams = sysParams
                    usingAccessibilityOverlay = false
                    true
                }.getOrDefault(false)
            }
        }

        if (!added) {
            owner.performDestroy()
            lifecycleOwner = null
            ctrl.stop()
            controller = null
            return false
        }

        overlayRoot = root
        owner.performResume()
        if (shouldOverlayBeFocusable(isMinimized, ctrl)) {
            root.post { root.requestFocus() }
        }
        return true
    }

    private fun shouldOverlayBeFocusable(minimized: Boolean, ctrl: QuickHudController?): Boolean {
        if (minimized) return false
        if (interactiveDpadFocus || TvCompat.isTelevision(this)) return true
        return ctrl?.inlineQuickRuleSeed != null
    }

    private fun computeWindowFlags(minimized: Boolean, ctrl: QuickHudController?): Int {
        return if (shouldOverlayBeFocusable(minimized, ctrl)) {
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }
    }

    private fun syncWindowFocusFlags() {
        val lp = layoutParams ?: return
        val root = overlayRoot ?: return
        val desiredFlags = computeWindowFlags(isMinimized, controller)
        if (lp.flags != desiredFlags) {
            lp.flags = desiredFlags
            runCatching { windowManager?.updateViewLayout(root, lp) }
            if (shouldOverlayBeFocusable(isMinimized, controller)) {
                root.post { root.requestFocus() }
            }
        }
    }

    private fun handleOverlayBackKey(): Boolean {
        val ctrl = controller
        if (ctrl != null) {
            if (ctrl.inlineQuickRuleSeed != null) {
                ctrl.inlineQuickRuleSeed = null
                syncWindowFocusFlags()
                return true
            }
            if (ctrl.inspectingProxy != null) {
                ctrl.inspectingProxy = null
                return true
            }
        }
        handleDismissOrCollapse()
        return true
    }

    private fun cycleTabByDirection(delta: Int) {
        val ctrl = controller ?: return
        val tabs = QuickHudTab.values()
        val nextIdx = (ctrl.activeTab.ordinal + delta + tabs.size) % tabs.size
        ctrl.selectTab(tabs[nextIdx])
    }

    private fun cycleCornerDock() {
        val order = listOf("top_end", "bottom_end", "bottom_start", "top_start", "center")
        val next = order[(order.indexOf(tvCorner).coerceAtLeast(0) + 1) % order.size]
        tvCorner = next
        ServiceStore(this).tvOverlayCorner = next
        customDraggedExpanded = false

        val lp = layoutParams ?: return
        val root = overlayRoot ?: return
        if (!isMinimized) {
            val (tx, ty) = computeDockedExpandedPosition(lp.width.takeIf { it > 0 } ?: computeExpandedWidthPx())
            clampAndApplyWindowPosition(tx, ty, root, lp)
        }
    }

    private fun computeDockedExpandedPosition(expandedWidth: Int): Pair<Int, Int> {
        val dm = resources.displayMetrics
        val isTv = TvCompat.isTelevision(this)
        val marginH = ((if (isTv) 24 else 12) * dm.density).roundToInt()
        val marginTop = if (isTv) (22 * dm.density).roundToInt() else getStatusBarHeightPx() + (10 * dm.density).roundToInt()
        val marginBottom = ((if (isTv) 28 else 24) * dm.density).roundToInt()
        val estimatedHeight = ((contentHeightDp + 165f) * dm.density).roundToInt()

        if (!isTv && !customDraggedExpanded && tvCorner == "top_end") {
            // Keep centered top default on handheld phones unless user clicks dock button
            val cx = ((dm.widthPixels - expandedWidth) / 2).coerceAtLeast(0)
            return cx to marginTop
        }

        return when (tvCorner) {
            "top_start" -> marginH to marginTop
            "bottom_end" -> (dm.widthPixels - expandedWidth - marginH).coerceAtLeast(0) to
                (dm.heightPixels - estimatedHeight - marginBottom).coerceAtLeast(marginTop)
            "bottom_start" -> marginH to
                (dm.heightPixels - estimatedHeight - marginBottom).coerceAtLeast(marginTop)
            "center" -> ((dm.widthPixels - expandedWidth) / 2).coerceAtLeast(0) to
                ((dm.heightPixels - estimatedHeight) / 2).coerceAtLeast(marginTop)
            else -> (dm.widthPixels - expandedWidth - marginH).coerceAtLeast(0) to marginTop
        }
    }

    private fun computeDockedMiniPosition(): Pair<Int, Int> {
        val dm = resources.displayMetrics
        val isTv = TvCompat.isTelevision(this)
        val marginH = ((if (isTv) 24 else 12) * dm.density).roundToInt()
        val marginTop = if (isTv) (20 * dm.density).roundToInt() else getStatusBarHeightPx() + (8 * dm.density).roundToInt()
        val marginBottom = ((if (isTv) 24 else 20) * dm.density).roundToInt()
        val estMiniWidth = ((if (isTv) 230 else 150) * dm.density).roundToInt()
        val estMiniHeight = (38 * dm.density).roundToInt()

        if (!isTv && !miniPositionInitialized) {
            return marginH to expandedY.coerceAtLeast(marginTop)
        }

        return when (tvCorner) {
            "top_start" -> marginH to marginTop
            "bottom_end" -> (dm.widthPixels - estMiniWidth - marginH).coerceAtLeast(0) to
                (dm.heightPixels - estMiniHeight - marginBottom).coerceAtLeast(marginTop)
            "bottom_start" -> marginH to
                (dm.heightPixels - estMiniHeight - marginBottom).coerceAtLeast(marginTop)
            else -> (dm.widthPixels - estMiniWidth - marginH).coerceAtLeast(0) to marginTop
        }
    }

    private fun detachOverlayWindow() {
        val root = overlayRoot
        overlayRoot = null
        layoutParams = null
        if (root != null) {
            runCatching { windowManager?.removeViewImmediate(root) }
        }
        windowManager = null
        usingAccessibilityOverlay = false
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

        if (minimized) {
            expandedX = lp.x
            expandedY = lp.y
            controller?.inlineQuickRuleSeed = null
            isMinimized = true
            lp.width = WindowManager.LayoutParams.WRAP_CONTENT
            lp.flags = computeWindowFlags(minimized = true, ctrl = controller)
            if (!miniPositionInitialized || TvCompat.isTelevision(this)) {
                val (mx, my) = computeDockedMiniPosition()
                miniX = mx
                miniY = my
                miniPositionInitialized = true
            }
            clampAndApplyWindowPosition(miniX, miniY, root, lp)
        } else {
            miniX = lp.x
            miniY = lp.y
            isMinimized = false
            lp.width = computeExpandedWidthPx()
            lp.flags = computeWindowFlags(minimized = false, ctrl = controller)
            clampAndApplyWindowPosition(expandedX, expandedY, root, lp)
            if (shouldOverlayBeFocusable(false, controller)) {
                root.post { root.requestFocus() }
            }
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
        if (!isMinimized) customDraggedExpanded = true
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
        val maxContentDp = ((resources.displayMetrics.heightPixels / density) * 0.56f).coerceIn(220f, 460f)
        contentHeightDp = (resizeStartHeightDp + deltaDp).coerceIn(130f, maxContentDp)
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
        val minY = if (TvCompat.isTelevision(this)) (12 * dm.density).roundToInt() else getStatusBarHeightPx() / 2
        val maxY = (dm.heightPixels - viewH - (14 * dm.density).roundToInt()).coerceAtLeast(minY)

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
        val widthDp = dm.widthPixels / dm.density
        val maxDp = when {
            TvCompat.isTelevision(this) || widthDp >= 840f -> 490f
            widthDp >= 600f -> 440f
            else -> 374f
        }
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

        runCatching {
            startForegroundCompat(R.id.nf_quick_hud_overlay, notification)
        }
    }

    private class OverlayRootLayout(
        context: Context,
        private val onBackPressed: () -> Boolean,
        private val onCycleTabByKey: (Int) -> Unit,
        private val onOutsideTouch: () -> Unit,
    ) : FrameLayout(context) {
        var lastRawX: Float = 0f
            private set
        var lastRawY: Float = 0f
            private set

        init {
            isFocusable = true
            isFocusableInTouchMode = true
        }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                onOutsideTouch()
                return false
            }
            lastRawX = ev.rawX
            lastRawY = ev.rawY
            return super.dispatchTouchEvent(ev)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (TvCompat.isDpadKey(event.keyCode)) {
                TvCompat.dpadSessionActive = true
            }
            if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                    if (onBackPressed()) return true
                }
                return true
            }
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                        onCycleTabByKey(-1)
                        return true
                    }
                    KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_CHANNEL_UP -> {
                        onCycleTabByKey(1)
                        return true
                    }
                }
            }
            return super.dispatchKeyEvent(event)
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
