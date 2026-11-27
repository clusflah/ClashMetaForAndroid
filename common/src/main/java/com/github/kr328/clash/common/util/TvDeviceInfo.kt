package com.github.kr328.clash.common.util

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.app.UiModeManager

object TvDeviceInfo {
    const val LOW_RAM_THRESHOLD_MB = 2560L
    const val VERY_LOW_RAM_THRESHOLD_MB = 1536L

    fun isTelevisionHardware(context: Context): Boolean {
        val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        if (uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) {
            return true
        }
        val pm = context.packageManager
        if (pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) {
            return true
        }
        if (!pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)) {
            return true
        }
        return false
    }

    fun isLowRamDevice(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return false
        if (am.isLowRamDevice) return true
        val totalMb = totalMemoryMb(context)
        return totalMb in 1..LOW_RAM_THRESHOLD_MB
    }

    fun totalMemoryMb(context: Context): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return 0L
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.totalMem / (1024L * 1024L)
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
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isAndroidLowRam = am?.isLowRamDevice == true
        val totalMb = totalMemoryMb(context)
        val limitMb = when {
            isAndroidLowRam || (totalMb in 1..VERY_LOW_RAM_THRESHOLD_MB) -> 48L
            totalMb in 1..LOW_RAM_THRESHOLD_MB -> 64L
            else -> 96L
        }
        return limitMb * 1024L * 1024L
    }
}
