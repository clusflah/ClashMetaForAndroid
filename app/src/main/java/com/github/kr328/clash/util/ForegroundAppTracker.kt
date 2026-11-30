package com.github.kr328.clash.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.provider.Settings
import android.util.LruCache
import android.view.KeyEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.getSystemService
import com.github.kr328.clash.CmfaAccessibilityService
import com.github.kr328.clash.common.Global
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lightweight, privacy-safe tracker for the active foreground application and global key capture.
 *
 * Receives window state transitions from [CmfaAccessibilityService] (without reading any window
 * text content) so Quick HUD, QuickRuleDialog, and App Scene Automation all share real-time
 * foreground context.
 */
object ForegroundAppTracker {

    var serviceConnected by mutableStateOf(false)
        private set

    /** Current non-transient foreground package (may be launcher or external app). */
    var activeWindowPackage by mutableStateOf("")
        private set

    /** Most recent external user/target app (excludes self, systemUI, IMEs, and home launchers). */
    var lastTargetAppPackage by mutableStateOf("")
        private set

    var lastTargetAppLabel by mutableStateOf("")
        private set

    var lastObservedKeyLabel by mutableStateOf("")
        private set

    fun onObservedHardwareKey(keyCode: Int) {
        if (keyCode > 0) {
            lastObservedKeyLabel = "${formatKeyCodeName(keyCode)} ($keyCode)"
        }
    }

    @Volatile
    private var cachedHomePackages: Set<String> = emptySet()

    @Volatile
    private var lastHomeCacheMs: Long = 0L

    @Volatile
    private var cachedImePackages: Set<String> = emptySet()

    @Volatile
    private var lastImeCacheMs: Long = 0L

    @Volatile
    var remoteKeyCaptureListener: ((Int) -> Boolean)? = null

    @Volatile
    var observeHardwareKeysEnabled: Boolean = false

    private val labelCache = LruCache<String, String>(160)
    private val iconCache = LruCache<String, ImageBitmap>(96)

    private val IGNORED_TRANSIENT_PACKAGES = setOf(
        "android",
        "com.android.systemui",
        "com.google.android.systemui",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.android.vpndialogs",
    )

    fun onServiceStateChanged(context: Context, connected: Boolean) {
        serviceConnected = connected
        if (connected) {
            val appCtx = context.applicationContext
            Global.launch(Dispatchers.IO) {
                refreshHomeAndImeCaches(appCtx)
            }
        }
    }

    fun isAccessibilityEnabled(context: Context): Boolean {
        if (serviceConnected || CmfaAccessibilityService.instance != null) return true
        return runCatching {
            val enabled = Settings.Secure.getInt(
                context.contentResolver,
                Settings.Secure.ACCESSIBILITY_ENABLED,
                0
            ) == 1
            if (!enabled) return@runCatching false
            val raw = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            val expectedFull = ComponentName(context, CmfaAccessibilityService::class.java).flattenToString()
            val expectedShort = ComponentName(context, CmfaAccessibilityService::class.java).flattenToShortString()
            raw.split(':').any { item ->
                item.equals(expectedFull, ignoreCase = true) ||
                    item.equals(expectedShort, ignoreCase = true)
            }
        }.getOrDefault(false)
    }

    fun buildAdbActivationCommands(context: Context): String {
        val shortName = ComponentName(context, CmfaAccessibilityService::class.java).flattenToShortString()
        val existing = runCatching {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )?.trim().orEmpty()
        }.getOrDefault("")

        val mergedServices = if (existing.isNotBlank() &&
            !existing.split(':').any { it.equals(shortName, ignoreCase = true) }
        ) {
            "$existing:$shortName"
        } else {
            shortName
        }

        return buildString {
            appendLine("adb shell settings put secure enabled_accessibility_services $mergedServices")
            append("adb shell settings put secure accessibility_enabled 1")
        }
    }

    fun onForegroundWindowChanged(context: Context, packageName: String, className: String) {
        val pkg = packageName.trim()
        if (pkg.isBlank() || pkg in IGNORED_TRANSIENT_PACKAGES) return

        // Hot path: trigger instant synchronous TUN teardown for blacklisted apps (e.g. banking)
        // BEFORE any PackageManager / IME cache lookups or coroutine hops.
        OnDemandMonitor.tryFastBlacklistPause(context.applicationContext, pkg)

        val now = System.currentTimeMillis()
        if (now - lastImeCacheMs > 30_000L || now - lastHomeCacheMs > 60_000L) {
            lastImeCacheMs = now
            lastHomeCacheMs = now
            com.github.kr328.clash.common.Global.launch(kotlinx.coroutines.Dispatchers.IO) {
                refreshHomeAndImeCaches(context.applicationContext)
            }
        }

        // Ignore soft keyboards / IME overlays so typing never triggers "app left"
        if (pkg in cachedImePackages) return

        // Ignore our own non-Activity floating overlay window state events
        if (pkg == context.packageName && className.contains("FrameLayout")) return

        val changed = activeWindowPackage != pkg
        activeWindowPackage = pkg

        if (changed) {
            OnDemandMonitor.onForegroundAppChanged(context.applicationContext, pkg)
        }

        // Track the most recent meaningful external target app for Quick HUD & QuickRuleDialog
        if (pkg != context.packageName && !isHomeLauncherPackage(context, pkg)) {
            lastTargetAppPackage = pkg
            val cachedLabel = labelCache.get(pkg)
            if (cachedLabel != null) {
                lastTargetAppLabel = cachedLabel
            } else {
                lastTargetAppLabel = pkg
                val appCtx = context.applicationContext
                Global.launch(Dispatchers.IO) {
                    val resolved = resolveAppLabel(appCtx, pkg)
                    if (lastTargetAppPackage == pkg) {
                        lastTargetAppLabel = resolved
                    }
                }
            }
        }
    }

    fun isHomeLauncherPackage(context: Context, pkg: String): Boolean {
        if (pkg.isBlank()) return false
        if (cachedHomePackages.isEmpty()) {
            val appCtx = context.applicationContext
            Global.launch(Dispatchers.IO) {
                refreshHomeAndImeCaches(appCtx)
            }
        }
        if (pkg in cachedHomePackages) return true
        val lower = pkg.lowercase()
        return lower.contains("launcher") ||
            lower == "com.google.android.tvlauncher" ||
            lower == "com.google.android.leanbacklauncher" ||
            lower == "com.sony.dtv.homemenu" ||
            lower == "com.sony.dtv.sonytvhome"
    }

    fun resolveAppLabel(context: Context, pkg: String): String {
        if (pkg.isBlank()) return ""
        labelCache.get(pkg)?.let { return it }
        val resolved = runCatching {
            val pm = context.packageManager
            val ai = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(ai).toString().trim().ifBlank { pkg }
        }.getOrDefault(pkg)
        labelCache.put(pkg, resolved)
        return resolved
    }

    fun resolveAppIcon(context: Context, pkg: String): ImageBitmap? {
        if (pkg.isBlank()) return null
        iconCache.get(pkg)?.let { return it }
        val bmp = runCatching {
            val drawable = context.packageManager.getApplicationIcon(pkg)
            drawableToImageBitmap(drawable, sizePx = 72)
        }.getOrNull()
        if (bmp != null) {
            iconCache.put(pkg, bmp)
        }
        return bmp
    }

    @Composable
    fun rememberAppLabel(pkg: String): String {
        val context = LocalContext.current
        val state by produceState(
            initialValue = if (pkg.isBlank()) "" else (labelCache.get(pkg) ?: pkg),
            key1 = pkg
        ) {
            if (pkg.isNotBlank() && labelCache.get(pkg) == null) {
                value = withContext(Dispatchers.IO) {
                    resolveAppLabel(context.applicationContext, pkg)
                }
            }
        }
        return state
    }

    @Composable
    fun rememberAppIcon(pkg: String): ImageBitmap? {
        val context = LocalContext.current
        val state by produceState<ImageBitmap?>(
            initialValue = if (pkg.isBlank()) null else iconCache.get(pkg),
            key1 = pkg
        ) {
            if (pkg.isNotBlank() && iconCache.get(pkg) == null) {
                value = withContext(Dispatchers.IO) {
                    resolveAppIcon(context.applicationContext, pkg)
                }
            }
        }
        return state
    }

    fun formatKeyCodeName(keyCode: Int): String {
        if (keyCode <= 0) return "None"
        return KeyEvent.keyCodeToString(keyCode)
            .removePrefix("KEYCODE_")
            .replace('_', ' ')
    }

    fun isReservedNavigationKey(keyCode: Int): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_HOME,
            KeyEvent.KEYCODE_POWER,
            KeyEvent.KEYCODE_SLEEP,
            KeyEvent.KEYCODE_WAKEUP -> true
            else -> false
        }
    }

    private fun refreshHomeAndImeCaches(context: Context) {
        val now = System.currentTimeMillis()
        runCatching {
            val pm = context.packageManager
            val homePkgs = mutableSetOf<String>()
            val mainHome = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            pm.queryIntentActivities(mainHome, PackageManager.MATCH_DEFAULT_ONLY).forEach { ri ->
                ri.activityInfo?.packageName?.let { homePkgs.add(it) }
            }
            cachedHomePackages = homePkgs
            lastHomeCacheMs = now
        }
        runCatching {
            val imm = context.getSystemService<InputMethodManager>()
            cachedImePackages = imm?.enabledInputMethodList
                ?.mapNotNull { it.packageName }
                ?.toSet()
                .orEmpty()
            lastImeCacheMs = now
        }
    }

    private fun drawableToImageBitmap(drawable: Drawable, sizePx: Int): ImageBitmap {
        val w = drawable.intrinsicWidth.coerceIn(24, sizePx)
        val h = drawable.intrinsicHeight.coerceIn(24, sizePx)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap.asImageBitmap()
    }
}
