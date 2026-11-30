package com.github.kr328.clash.common.util

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.app.UiModeManager

object TvDeviceInfo {
    const val LOW_RAM_THRESHOLD_MB = 2560L
    const val VERY_LOW_RAM_THRESHOLD_MB = 1536L

    @Volatile
    private var cachedIsTvHardware: Boolean? = null

    @Volatile
    private var cachedTotalMemoryMb: Long? = null

    @Volatile
    private var cachedIsLowRamDevice: Boolean? = null

    fun isTelevisionHardware(context: Context): Boolean {
        cachedIsTvHardware?.let { return it }
        val result = run {
            val appCtx = context.applicationContext ?: context
            val uiModeManager = appCtx.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
            if (uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) {
                return@run true
            }
            val pm = appCtx.packageManager
            pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
                !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
        }
        cachedIsTvHardware = result
        return result
    }

    fun isLowRamDevice(context: Context): Boolean {
        cachedIsLowRamDevice?.let { return it }
        val appCtx = context.applicationContext ?: context
        val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return false
        val result = if (am.isLowRamDevice) {
            true
        } else {
            val totalMb = totalMemoryMb(appCtx)
            totalMb in 1..LOW_RAM_THRESHOLD_MB
        }
        cachedIsLowRamDevice = result
        return result
    }

    fun totalMemoryMb(context: Context): Long {
        cachedTotalMemoryMb?.let { return it }
        val appCtx = context.applicationContext ?: context
        val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return 0L
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val mb = info.totalMem / (1024L * 1024L)
        if (mb > 0L) {
            cachedTotalMemoryMb = mb
        }
        return mb
    }

    fun shouldDefaultLowMemoryMode(context: Context): Boolean {
        return isTelevisionHardware(context) || isLowRamDevice(context)
    }

    /**
     * Returns recommended Go GOMEMLIMIT in bytes for TV / low-RAM devices.
     * Returns 0L to keep default Go runtime limit on high-RAM phones.
     */
    fun recommendedGoMemoryLimitBytes(context: Context, lowMemoryPresetEnabled: Boolean): Long {
        if (!lowMemoryPresetEnabled) return 0L
        val appCtx = context.applicationContext ?: context
        val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isAndroidLowRam = am?.isLowRamDevice == true
        val totalMb = totalMemoryMb(appCtx)
        val limitMb = when {
            isAndroidLowRam || (totalMb in 1..VERY_LOW_RAM_THRESHOLD_MB) -> 48L
            totalMb in 1..LOW_RAM_THRESHOLD_MB -> 64L
            else -> 96L
        }
        return limitMb * 1024L * 1024L
    }
}
