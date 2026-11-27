package com.github.kr328.clash.common.constants

import android.content.ComponentName
import com.github.kr328.clash.common.util.packageName

object Components {
    private const val componentsPackageName = "com.github.kr328.clash"

    val MAIN_ACTIVITY = ComponentName(packageName, "$componentsPackageName.MainActivity")
    val PROPERTIES_ACTIVITY = ComponentName(packageName, "$componentsPackageName.PropertiesActivity")
    val QUICK_HUD_ACTIVITY = ComponentName(packageName, "$componentsPackageName.QuickHudActivity")
    val HUD_LOGCAT_RECEIVER = ComponentName(packageName, "$componentsPackageName.HudLogcatReceiver")
}