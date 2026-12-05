package com.github.kr328.clash

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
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
import com.github.kr328.clash.common.constants.Intents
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
 * Shared in-process host for the floating Quick HUD overlay window.
 *
 * Can be hosted directly by [CmfaAccessibilityService] (using [WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY],
 * requiring zero `startForegroundService()` calls so Chinese OEM phone ROMs & Android 14+ background FGS
 * restrictions never block volume-key or TV-remote summons) OR by [QuickHudOverlayService] (when using
 * `SYSTEM_ALERT_WINDOW` without Accessibility).
 */
object QuickHudOverlayHost {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var hostContext: Context? = null
    private var hostScope: CoroutineScope? = null
    private var windowManager: WindowManager? = null
    private var overlayRoot: OverlayRootLayout? = null
    private var composeViewRef: ComposeView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var lifecycleOwner: OverlayComposeOwner? = null
    private var controller: QuickHudController? = null
    private var onOverlayDismissedCallback: (() -> Unit)? = null
    private var backInvokedCallback: Any? = null

    @Volatile
    var isShowing: Boolean = false
        private set

    @Volatile
    var usingAccessibilityOverlay: Boolean = false
        private set

    val isExpandedAndInteractive: Boolean
        get() = isShowing && !isMinimized && interactiveDpadFocus

    val isMinimizedNow: Boolean
        get() = isShowing && isMinimized

    private var isMinimized by mutableStateOf(false)
    private var interactiveDpadFocus by mutableStateOf(false)
    private var initialFocusTrigger by mutableIntStateOf(0)
    private var overlayAlpha by mutableFloatStateOf(0.94f)
    private var contentHeightDp by mutableFloatStateOf(205f)
    private var tvCorner by mutableStateOf("top_end")

    private var expandedX: Int = 0
    private var expandedY: Int = 0
    private var miniX: Int = 0
    private var miniY: Int = 0
    private var miniPositionInitialized = false
    private var customDraggedExpanded = false

    private var dragStartRawX = 0f
    private var dragStartRawY = 0f
    private var dragStartWinX = 0
    private var dragStartWinY = 0
    private var resizeStartRawY = 0f
    private var resizeStartHeightDp = 205f

    /**
     * Directly toggle the floating Quick HUD from [CmfaAccessibilityService] on the main thread
     * without launching a secondary ForegroundService (bypasses Android 14+ & OEM background FGS blocks).
     */
    fun toggleDirect(
        context: Context,
        interactiveFocus: Boolean,
        tab: QuickHudTab = QuickHudTab.PROXIES,
    ): Boolean {
        val runBlock = {
            if (overlayRoot == null) {
                show(
                    context = context,
                    tab = tab,
                    interactiveFocus = interactiveFocus,
                    onDismissed = null
                )
            } else if (isMinimized) {
                interactiveDpadFocus = interactiveFocus
                setMinimizedState(false)
                true
            } else {
                handleDismissOrCollapse()
                true
            }
        }
        return if (Looper.myLooper() == Looper.getMainLooper()) {
            runBlock()
        } else {
            mainHandler.post { runBlock() }
            true
        }
    }

    fun show(
        context: Context,
        tab: QuickHudTab,
        interactiveFocus: Boolean,
        onDismissed: (() -> Unit)? = null,
    ): Boolean {
        val appCtx = context.applicationContext
        if (!canDrawQuickHudOverlay(appCtx)) return false

        if (onDismissed != null) {
            onOverlayDismissedCallback = onDismissed
        }

        if (overlayRoot != null) {
            interactiveDpadFocus = interactiveFocus
            controller?.selectTab(tab)
            if (isMinimized) {
                setMinimizedState(false)
            } else {
                syncWindowFocusFlags()
                if (interactiveFocus) {
                    requestComposeDpadFocus()
                }
            }
            return true
        }

        hostContext = appCtx
        val store = ServiceStore(appCtx)
        tvCorner = store.tvOverlayCorner
        val isTv = TvCompat.isTelevision(appCtx)
        contentHeightDp = if (isTv) 240f else 205f
        interactiveDpadFocus = interactiveFocus
        isMinimized = false
        customDraggedExpanded = false
        miniPositionInitialized = false

        val a11yInstance = CmfaAccessibilityService.instance
        val tryA11yFirst = Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1 &&
            a11yInstance != null &&
            (store.preferAccessibilityOverlay || !hasSystemOverlayPermission(appCtx))

        val uiBaseCtx: Context = if (tryA11yFirst) (a11yInstance ?: context) else context
        val themedCtx = buildThemedUiContext(uiBaseCtx)

        val scope = MainScope()
        hostScope = scope
        Remote.acquireOverlayBinding()

        val owner = OverlayComposeOwner().apply {
            performAttachAndCreate()
        }
        lifecycleOwner = owner

        val ctrl = QuickHudController(
            context = appCtx,
            scope = scope,
            onLaunchActivity = { actIntent ->
                val launchCtx = CmfaAccessibilityService.instance ?: appCtx
                runCatching { launchCtx.startActivity(actIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            },
            onDismiss = { handleDismissOrCollapse() },
            onInlineInputModeChanged = { syncWindowFocusFlags() }
        )
        controller = ctrl
        ctrl.start(tab)

        val root = OverlayRootLayout(
            context = themedCtx,
            onBackPressed = ::handleOverlayBackKey,
            onCycleTabByKey = ::cycleTabByDirection,
            onOutsideTouch = {
                if (interactiveDpadFocus && !TvCompat.isTelevision(appCtx) && ctrl.inlineQuickRuleSeed == null) {
                    interactiveDpadFocus = false
                    syncWindowFocusFlags()
                }
            }
        )

        val composeView = ComposeView(themedCtx).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(owner))
            setContent {
                CmfaTheme {
                    if (isMinimized) {
                        QuickHudMiniCapsule(
                            controller = ctrl,
                            overlayAlpha = overlayAlpha,
                            showActiveNode = isTv,
                            onExpand = { setMinimizedState(false) },
                            onDragStart = { beginDrag(root) },
                            onDragMove = { continueDrag(root) },
                        )
                    } else {
                        QuickHudPodCard(
                            controller = ctrl,
                            isFloatingOverlay = true,
                            isTvOverlay = isTv || interactiveDpadFocus,
                            initialFocusTrigger = initialFocusTrigger,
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

        root.targetComposeView = composeView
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

        val expandedWidth = computeExpandedWidthPx(appCtx)
        val (initX, initY) = computeDockedExpandedPosition(appCtx, expandedWidth)
        expandedX = initX
        expandedY = initY

        val baseFlags = computeWindowFlags(appCtx, minimized = false, ctrl = ctrl)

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

        if (!added && hasSystemOverlayPermission(appCtx)) {
            val sysWm = appCtx.getSystemService<WindowManager>()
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
            scope.cancel()
            hostScope = null
            Remote.releaseOverlayBinding()
            return false
        }

        overlayRoot = root
        composeViewRef = composeView
        isShowing = true
        owner.performResume()
        registerBackInvokedCallback(root)

        if (shouldOverlayBeFocusable(appCtx, false, ctrl)) {
            requestComposeDpadFocus()
        }
        return true
    }

    fun toggleMinimized() {
        if (overlayRoot != null) {
            setMinimizedState(!isMinimized)
        }
    }

    fun onConfigurationChanged() {
        val ctx = hostContext ?: return
        val lp = layoutParams ?: return
        val root = overlayRoot ?: return
        lp.width = if (isMinimized) {
            computeMiniWidthPx(ctx, root.context)
        } else {
            computeExpandedWidthPx(ctx)
        }
        clampAndApplyWindowPosition(ctx, lp.x, lp.y, root, lp)
    }

    fun onAccessibilityDisconnected(context: Context) {
        if (!isShowing || !usingAccessibilityOverlay) return
        val currentTab = controller?.activeTab ?: QuickHudTab.PROXIES
        val wasInteractive = interactiveDpadFocus
        val savedDismissCallback = onOverlayDismissedCallback
        dismiss(notifyOwner = false)
        if (hasSystemOverlayPermission(context)) {
            show(context, currentTab, wasInteractive, savedDismissCallback)
        } else {
            savedDismissCallback?.invoke()
        }
    }

    fun dismiss(notifyOwner: Boolean = true) {
        val root = overlayRoot
        unregisterBackInvokedCallback(root)
        overlayRoot = null
        composeViewRef = null
        layoutParams = null
        if (root != null) {
            runCatching { windowManager?.removeViewImmediate(root) }
        }
        windowManager = null
        hostContext = null
        usingAccessibilityOverlay = false
        controller?.stop()
        controller = null
        lifecycleOwner?.performDestroy()
        lifecycleOwner = null
        hostScope?.cancel()
        hostScope = null
        if (isShowing) {
            isShowing = false
            Remote.releaseOverlayBinding()
        }
        val cb = onOverlayDismissedCallback
        onOverlayDismissedCallback = null
        if (notifyOwner) {
            cb?.invoke()
        }
    }

    fun handleBackFromAccessibilityIfNeeded(): Boolean {
        if (!isExpandedAndInteractive) return false
        return handleOverlayBackKey()
    }

    private fun handleDismissOrCollapse() {
        val ctx = hostContext
        if (ctx != null && TvCompat.isTelevision(ctx) && ServiceStore(ctx).tvCloseToMiniCapsule && !isMinimized) {
            setMinimizedState(true)
        } else {
            dismiss(notifyOwner = true)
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

    private fun registerBackInvokedCallback(root: OverlayRootLayout) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            root.post {
                runCatching {
                    val dispatcher = root.findOnBackInvokedDispatcher() ?: return@runCatching
                    val cb = OnBackInvokedCallback { handleOverlayBackKey() }
                    dispatcher.registerOnBackInvokedCallback(
                        OnBackInvokedDispatcher.PRIORITY_OVERLAY,
                        cb
                    )
                    backInvokedCallback = cb
                }
            }
        }
    }

    private fun unregisterBackInvokedCallback(root: OverlayRootLayout?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && root != null) {
            val cb = backInvokedCallback as? OnBackInvokedCallback
            if (cb != null) {
                runCatching { root.findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(cb) }
            }
        }
        backInvokedCallback = null
    }

    private fun requestComposeDpadFocus() {
        val cv = composeViewRef ?: return
        initialFocusTrigger++
        cv.post {
            cv.requestFocus()
            if (cv.childCount > 0) {
                cv.getChildAt(0)?.requestFocus()
            }
        }
        // Retry once after initial Compose layout pass so FocusRequester + AndroidComposeView are synced
        mainHandler.postDelayed({
            val view = composeViewRef ?: return@postDelayed
            if (isShowing && !isMinimized) {
                view.requestFocus()
                if (view.childCount > 0) {
                    view.getChildAt(0)?.requestFocus()
                }
            }
        }, 120L)
    }

    private fun shouldOverlayBeFocusable(ctx: Context, minimized: Boolean, ctrl: QuickHudController?): Boolean {
        if (minimized) return false
        if (interactiveDpadFocus || TvCompat.isTelevision(ctx)) return true
        return ctrl?.inlineQuickRuleSeed != null
    }

    private fun computeWindowFlags(ctx: Context, minimized: Boolean, ctrl: QuickHudController?): Int {
        return if (shouldOverlayBeFocusable(ctx, minimized, ctrl)) {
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
        val ctx = hostContext ?: return
        val lp = layoutParams ?: return
        val root = overlayRoot ?: return
        val desiredFlags = computeWindowFlags(ctx, isMinimized, controller)
        if (lp.flags != desiredFlags) {
            lp.flags = desiredFlags
            runCatching { windowManager?.updateViewLayout(root, lp) }
            if (shouldOverlayBeFocusable(ctx, isMinimized, controller)) {
                requestComposeDpadFocus()
            }
        }
    }

    private fun cycleTabByDirection(delta: Int) {
        val ctrl = controller ?: return
        val tabs = QuickHudTab.values()
        val nextIdx = (ctrl.activeTab.ordinal + delta + tabs.size) % tabs.size
        ctrl.selectTab(tabs[nextIdx])
    }

    private fun cycleCornerDock() {
        val ctx = hostContext ?: return
        val order = listOf("top_end", "bottom_end", "bottom_start", "top_start", "center")
        val next = order[(order.indexOf(tvCorner).coerceAtLeast(0) + 1) % order.size]
        tvCorner = next
        ServiceStore(ctx).tvOverlayCorner = next
        customDraggedExpanded = false

        val lp = layoutParams ?: return
        val root = overlayRoot ?: return
        if (!isMinimized) {
            val (tx, ty) = computeDockedExpandedPosition(
                ctx,
                lp.width.takeIf { it > 0 } ?: computeExpandedWidthPx(ctx)
            )
            clampAndApplyWindowPosition(ctx, tx, ty, root, lp)
        }
    }

    private fun cycleOpacity() {
        overlayAlpha = when {
            overlayAlpha > 0.85f -> 0.72f
            overlayAlpha > 0.60f -> 0.48f
            else -> 0.94f
        }
    }

    private fun setMinimizedState(minimized: Boolean) {
        val ctx = hostContext ?: return
        if (isMinimized == minimized) return
        val lp = layoutParams ?: return
        val root = overlayRoot ?: return

        if (minimized) {
            expandedX = lp.x
            expandedY = lp.y
            controller?.inlineQuickRuleSeed = null
            isMinimized = true
            lp.width = computeMiniWidthPx(ctx, root.context)
            lp.flags = computeWindowFlags(ctx, minimized = true, ctrl = controller)
            if (!miniPositionInitialized || TvCompat.isTelevision(ctx)) {
                val (mx, my) = computeDockedMiniPosition(ctx, lp.width)
                miniX = mx
                miniY = my
                miniPositionInitialized = true
            }
            clampAndApplyWindowPosition(ctx, miniX, miniY, root, lp)
        } else {
            miniX = lp.x
            miniY = lp.y
            isMinimized = false
            lp.width = computeExpandedWidthPx(ctx)
            lp.flags = computeWindowFlags(ctx, minimized = false, ctrl = controller)
            clampAndApplyWindowPosition(ctx, expandedX, expandedY, root, lp)
            if (shouldOverlayBeFocusable(ctx, false, controller)) {
                requestComposeDpadFocus()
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
        val ctx = hostContext ?: return
        val lp = layoutParams ?: return
        if (!isMinimized) customDraggedExpanded = true
        val nextX = dragStartWinX + (root.lastRawX - dragStartRawX).roundToInt()
        val nextY = dragStartWinY + (root.lastRawY - dragStartRawY).roundToInt()
        clampAndApplyWindowPosition(ctx, nextX, nextY, root, lp)
    }

    private fun beginResize(root: OverlayRootLayout) {
        resizeStartRawY = root.lastRawY
        resizeStartHeightDp = contentHeightDp
    }

    private fun continueResize(root: OverlayRootLayout) {
        val ctx = hostContext ?: return
        val density = ctx.resources.displayMetrics.density.coerceAtLeast(1f)
        val deltaDp = (root.lastRawY - resizeStartRawY) / density
        val maxContentDp = ((ctx.resources.displayMetrics.heightPixels / density) * 0.56f).coerceIn(220f, 460f)
        contentHeightDp = (resizeStartHeightDp + deltaDp).coerceIn(130f, maxContentDp)
    }

    private fun computeDockedExpandedPosition(ctx: Context, expandedWidth: Int): Pair<Int, Int> {
        val dm = ctx.resources.displayMetrics
        val isTv = TvCompat.isTelevision(ctx)
        val marginH = ((if (isTv) 24 else 12) * dm.density).roundToInt()
        val marginTop = if (isTv) (22 * dm.density).roundToInt() else getStatusBarHeightPx(ctx) + (10 * dm.density).roundToInt()
        val marginBottom = ((if (isTv) 28 else 24) * dm.density).roundToInt()
        val estimatedHeight = ((contentHeightDp + 165f) * dm.density).roundToInt()

        if (!isTv && !customDraggedExpanded && tvCorner == "top_end") {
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

    private fun computeDockedMiniPosition(ctx: Context, miniWidthPx: Int): Pair<Int, Int> {
        val dm = ctx.resources.displayMetrics
        val isTv = TvCompat.isTelevision(ctx)
        val marginH = ((if (isTv) 24 else 12) * dm.density).roundToInt()
        val marginTop = if (isTv) (20 * dm.density).roundToInt() else getStatusBarHeightPx(ctx) + (8 * dm.density).roundToInt()
        val marginBottom = ((if (isTv) 24 else 20) * dm.density).roundToInt()
        val estMiniHeight = (38 * dm.density).roundToInt()

        if (!isTv && !miniPositionInitialized) {
            return marginH to expandedY.coerceAtLeast(marginTop)
        }

        return when (tvCorner) {
            "top_start" -> marginH to marginTop
            "bottom_end" -> (dm.widthPixels - miniWidthPx - marginH).coerceAtLeast(0) to
                (dm.heightPixels - estMiniHeight - marginBottom).coerceAtLeast(marginTop)
            "bottom_start" -> marginH to
                (dm.heightPixels - estMiniHeight - marginBottom).coerceAtLeast(marginTop)
            else -> (dm.widthPixels - miniWidthPx - marginH).coerceAtLeast(0) to marginTop
        }
    }

    private fun clampAndApplyWindowPosition(
        ctx: Context,
        targetX: Int,
        targetY: Int,
        root: OverlayRootLayout,
        lp: WindowManager.LayoutParams,
    ) {
        val dm = ctx.resources.displayMetrics
        val viewW = if (lp.width > 0) lp.width else root.width.coerceAtLeast((140 * dm.density).roundToInt())
        val viewH = root.height.coerceAtLeast((44 * dm.density).roundToInt())
        val maxX = (dm.widthPixels - viewW).coerceAtLeast(0)
        val minY = if (TvCompat.isTelevision(ctx)) (12 * dm.density).roundToInt() else getStatusBarHeightPx(ctx) / 2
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

    private fun computeMiniWidthPx(ctx: Context, uiCtx: Context = overlayRoot?.context ?: ctx): Int {
        val dm = ctx.resources.displayMetrics
        val isTv = TvCompat.isTelevision(ctx)
        val fontScale = uiCtx.resources.configuration.fontScale.takeIf { it > 0f } ?: 1f
        val widthDp = computeMiniCapsuleWidthDp(showActiveNode = isTv, fontScale = fontScale)
        val maxAllowedPx = (dm.widthPixels * 0.88f).roundToInt()
        return (widthDp * dm.density).roundToInt().coerceAtMost(maxAllowedPx)
    }

    private fun computeExpandedWidthPx(ctx: Context): Int {
        val dm = ctx.resources.displayMetrics
        val widthDp = dm.widthPixels / dm.density
        val maxDp = when {
            TvCompat.isTelevision(ctx) || widthDp >= 840f -> 490f
            widthDp >= 600f -> 440f
            else -> 374f
        }
        val desired = (dm.widthPixels * 0.90f).roundToInt()
        return desired.coerceAtMost((maxDp * dm.density).roundToInt())
    }

    private fun getStatusBarHeightPx(ctx: Context): Int {
        val resId = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) ctx.resources.getDimensionPixelSize(resId)
        else (28 * ctx.resources.displayMetrics.density).roundToInt()
    }

    private fun buildThemedUiContext(base: Context): Context {
        val configured = runCatching {
            val prefs = base.getSharedPreferences("ui", Context.MODE_PRIVATE)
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
                base
            } else {
                val cfg = Configuration(base.resources.configuration)
                if (scale != 1.0f) {
                    cfg.fontScale = (cfg.fontScale.takeIf { it > 0f } ?: 1.0f) * scale
                }
                if (locale != null) {
                    cfg.setLocale(locale)
                }
                base.createConfigurationContext(cfg)
            }
        }.getOrDefault(base)
        return ContextThemeWrapper(configured, R.style.QuickHudTheme)
    }

    private class OverlayRootLayout(
        context: Context,
        private val onBackPressed: () -> Boolean,
        private val onCycleTabByKey: (Int) -> Unit,
        private val onOutsideTouch: () -> Unit,
    ) : FrameLayout(context) {

        var targetComposeView: ComposeView? = null

        var lastRawX: Float = 0f
            private set
        var lastRawY: Float = 0f
            private set

        init {
            // Crucial for TV D-Pad: NEVER let this bare FrameLayout steal View focus from ComposeView!
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            isFocusable = false
            isFocusableInTouchMode = false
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
            if (TvCompat.isDpadNavigationEvent(event)) {
                TvCompat.dpadSessionActive = true
            }
            if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                    onBackPressed()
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
            val cv = targetComposeView
            if (cv != null && !cv.hasFocus() && TvCompat.isDpadNavigationEvent(event)) {
                cv.requestFocus()
                if (cv.childCount > 0) {
                    cv.getChildAt(0)?.requestFocus()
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
}
