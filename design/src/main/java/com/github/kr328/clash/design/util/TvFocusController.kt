package com.github.kr328.clash.design.util

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.view.ActivityBarLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.tabs.TabLayout

class TvFocusController(private val context: Context) {
    private var attachedDecorView: View? = null
    private var lastFocusedView: View? = null
    private var active: Boolean = TvCompat.isTelevision(context)

    private val focusChangeListener = ViewTreeObserver.OnGlobalFocusChangeListener { oldFocus, newFocus ->
        if (!active && !TvCompat.dpadSessionActive) return@OnGlobalFocusChangeListener
        active = true
        clearFocusHighlight(oldFocus ?: lastFocusedView)
        if (newFocus != null && newFocus !is EditText) {
            applyFocusHighlight(newFocus)
            ensureVisibleOnScreen(newFocus)
            lastFocusedView = newFocus
        } else {
            lastFocusedView = null
        }
    }

    private val globalLayoutListener = ViewTreeObserver.OnGlobalLayoutListener {
        if (!active && !TvCompat.dpadSessionActive) return@OnGlobalLayoutListener
        val root = attachedDecorView ?: return@OnGlobalLayoutListener
        enhanceViewHierarchy(root)
    }

    fun attachToActivity(activity: Activity) {
        val decor = activity.window?.decorView ?: return
        attachToRoot(decor)
    }

    fun attachToRoot(decorView: View) {
        if (attachedDecorView === decorView) return
        detach()
        attachedDecorView = decorView
        decorView.viewTreeObserver.addOnGlobalFocusChangeListener(focusChangeListener)
        decorView.viewTreeObserver.addOnGlobalLayoutListener(globalLayoutListener)
        if (active) {
            decorView.post {
                enhanceViewHierarchy(decorView)
            }
        }
    }

    fun detach() {
        val decor = attachedDecorView ?: return
        clearFocusHighlight(lastFocusedView)
        lastFocusedView = null
        if (decor.viewTreeObserver.isAlive) {
            decor.viewTreeObserver.removeOnGlobalFocusChangeListener(focusChangeListener)
            decor.viewTreeObserver.removeOnGlobalLayoutListener(globalLayoutListener)
        }
        attachedDecorView = null
    }

    fun onContentDesignReady(contentRoot: View) {
        if (!active && !TvCompat.isTelevision(context)) return
        active = true
        contentRoot.post {
            enhanceViewHierarchy(contentRoot)
            requestInitialContentFocus(contentRoot)
        }
    }

    fun handleKeyEvent(activity: Activity, event: KeyEvent): Boolean {
        if (TvCompat.isDpadNavigationEvent(event)) {
            if (!active) {
                active = true
                TvCompat.dpadSessionActive = true
                val decor = activity.window?.decorView
                if (decor != null) {
                    enhanceViewHierarchy(decor)
                    if (activity.currentFocus == null) {
                        requestInitialContentFocus(decor)
                        return true
                    }
                }
            } else if (event.action == KeyEvent.ACTION_DOWN && activity.currentFocus == null) {
                val decor = activity.window?.decorView
                if (decor != null && requestInitialContentFocus(decor)) {
                    return true
                }
            }
        }

        if (event.action != KeyEvent.ACTION_DOWN) return false

        val decor = activity.window?.decorView ?: return false
        when (event.keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP,
            KeyEvent.KEYCODE_BUTTON_R1 -> {
                if (switchTab(decor, delta = 1)) return true
            }
            KeyEvent.KEYCODE_CHANNEL_DOWN,
            KeyEvent.KEYCODE_BUTTON_L1 -> {
                if (switchTab(decor, delta = -1)) return true
            }
            KeyEvent.KEYCODE_MENU -> {
                val fab = findFirstViewOfType(decor, FloatingActionButton::class.java)
                if (fab != null && fab.visibility == View.VISIBLE && fab.isEnabled) {
                    fab.performClick()
                    return true
                }
            }
        }
        return false
    }

    fun requestInitialContentFocus(root: View): Boolean {
        val current = root.findFocus()
        if (current != null && current.visibility == View.VISIBLE && !isInsideActivityBar(current)) {
            return false
        }
        val candidate = findFirstContentFocusable(root, skipActivityBar = true)
            ?: findFirstContentFocusable(root, skipActivityBar = false)
        return candidate?.requestFocus() == true
    }

    internal fun enhanceViewHierarchy(view: View) {
        if (view.visibility != View.VISIBLE) return

        when (view) {
            is RecyclerView -> {
                view.isFocusable = false
                view.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                if (view.getTag(R.id.tag_tv_recycler_hooked) != true) {
                    view.setTag(R.id.tag_tv_recycler_hooked, true)
                    view.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
                        override fun onChildViewAttachedToWindow(child: View) {
                            if (active || TvCompat.dpadSessionActive) {
                                enhanceViewHierarchy(child)
                            }
                        }

                        override fun onChildViewDetachedFromWindow(child: View) {
                            if (child === lastFocusedView) {
                                clearFocusHighlight(child)
                                lastFocusedView = null
                            }
                        }
                    })
                }
            }
            is ScrollView -> {
                view.isFocusable = false
                view.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            }
            is NestedScrollView -> {
                view.isFocusable = false
                view.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            }
            is HorizontalScrollView -> {
                view.isFocusable = false
                view.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            }
            is ViewPager2 -> {
                view.isFocusable = false
            }
            is CoordinatorLayout -> {
                view.isFocusable = false
            }
            is FloatingActionButton -> {
                if (view.isEnabled) {
                    view.isFocusable = true
                }
            }
            is EditText -> {
                return
            }
            else -> {
                if (view.isClickable && view.isEnabled && !view.isFocusable) {
                    view.isFocusable = true
                }
            }
        }

        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                enhanceViewHierarchy(view.getChildAt(i))
            }
        }
    }

    private fun applyFocusHighlight(view: View) {
        if (view.getTag(R.id.tag_tv_focus_active) == true) return
        view.setTag(R.id.tag_tv_focus_active, true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val origForeground = view.foreground
            view.setTag(R.id.tag_tv_orig_foreground, origForeground)
            val borderDrawable = createFocusBorderDrawable(view)
            view.foreground = if (origForeground != null) {
                LayerDrawable(arrayOf(origForeground, borderDrawable))
            } else {
                borderDrawable
            }
        }

        view.setTag(R.id.tag_tv_orig_translation_z, view.translationZ)
        view.translationZ = view.translationZ + dp(4f)

        val isCompactControl = view.width in 1..dpInt(96f) && view.height in 1..dpInt(96f)
        val targetScale = if (isCompactControl) 1.06f else 1.015f
        view.animate()
            .scaleX(targetScale)
            .scaleY(targetScale)
            .setDuration(110L)
            .start()
    }

    private fun clearFocusHighlight(view: View?) {
        if (view == null) return
        if (view.getTag(R.id.tag_tv_focus_active) != true) return
        view.setTag(R.id.tag_tv_focus_active, false)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val origForeground = view.getTag(R.id.tag_tv_orig_foreground) as? Drawable
            view.foreground = origForeground
            view.setTag(R.id.tag_tv_orig_foreground, null)
        }

        val origZ = view.getTag(R.id.tag_tv_orig_translation_z) as? Float
        if (origZ != null) {
            view.translationZ = origZ
        }

        view.animate()
            .scaleX(1.0f)
            .scaleY(1.0f)
            .setDuration(90L)
            .start()
    }

    private fun createFocusBorderDrawable(target: View): Drawable {
        val accent = resolveFocusAccentColor(target.context)
        val fillTint = Color.argb(
            26,
            Color.red(accent),
            Color.green(accent),
            Color.blue(accent)
        )
        val radius = if (target.width > 0 && target.width == target.height && target.width <= dpInt(64f)) {
            target.width / 2f
        } else {
            dp(10f)
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(fillTint)
            setStroke(dpInt(2.5f).coerceAtLeast(2), accent)
        }
    }

    private fun resolveFocusAccentColor(ctx: Context): Int {
        val tv = TypedValue()
        val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        if (night) {
            return Color.parseColor("#38BDF8")
        }
        if (ctx.theme.resolveAttribute(androidx.appcompat.R.attr.colorPrimary, tv, true) && tv.data != 0) {
            return tv.data
        }
        return Color.parseColor("#0284C7")
    }

    private fun ensureVisibleOnScreen(focused: View) {
        val margin = dpInt(72f)
        val rect = Rect(0, -margin, focused.width, focused.height + margin)
        focused.requestRectangleOnScreen(rect, false)
    }

    private fun isInsideActivityBar(view: View): Boolean {
        var p = view.parent
        while (p is View) {
            if (p is ActivityBarLayout) return true
            p = p.parent
        }
        return false
    }

    private fun findFirstContentFocusable(view: View, skipActivityBar: Boolean): View? {
        if (view.visibility != View.VISIBLE || !view.isEnabled) return null
        if (skipActivityBar && view is ActivityBarLayout) return null

        if (view.isFocusable && view !is RecyclerView && view !is ScrollView &&
            view !is NestedScrollView && view !is ViewPager2 && view !is CoordinatorLayout
        ) {
            return view
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findFirstContentFocusable(view.getChildAt(i), skipActivityBar)
                if (found != null) return found
            }
        }
        return null
    }

    private fun switchTab(root: View, delta: Int): Boolean {
        val tabLayout = findFirstViewOfType(root, TabLayout::class.java) ?: return false
        val count = tabLayout.tabCount
        if (count <= 1) return false
        val next = (tabLayout.selectedTabPosition + delta + count) % count
        val tab = tabLayout.getTabAt(next) ?: return false
        tab.select()
        return true
    }

    private fun <T : View> findFirstViewOfType(root: View, clazz: Class<T>): T? {
        if (root.visibility != View.VISIBLE) return null
        if (clazz.isInstance(root)) return clazz.cast(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findFirstViewOfType(root.getChildAt(i), clazz)
                if (found != null) return found
            }
        }
        return null
    }

    private fun dp(value: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        )
    }

    private fun dpInt(value: Float): Int = (dp(value) + 0.5f).toInt()

    companion object {
        /**
         * Call immediately AFTER dialog.show() so existing OnShowListener and
         * OnDismissListener callbacks on the Dialog are never overwritten.
         */
        fun enhanceShownDialog(dialog: Dialog) {
            val ctx = dialog.context
            if (!TvCompat.isTelevision(ctx)) return

            if (dialog is BottomSheetDialog) {
                val sheet = dialog.findViewById<FrameLayout>(
                    com.google.android.material.R.id.design_bottom_sheet
                )
                if (sheet != null) {
                    runCatching {
                        val behavior = BottomSheetBehavior.from(sheet)
                        behavior.state = BottomSheetBehavior.STATE_EXPANDED
                        behavior.skipCollapsed = true
                    }
                }
            }

            val decor = dialog.window?.decorView ?: return
            val controller = TvFocusController(ctx).also { it.active = true }
            controller.attachToRoot(decor)

            decor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    controller.detach()
                }
            })

            decor.post {
                controller.enhanceViewHierarchy(decor)
                controller.requestInitialContentFocus(decor)
            }
        }
    }
}
