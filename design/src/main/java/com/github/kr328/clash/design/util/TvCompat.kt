package com.github.kr328.clash.design.util

import android.content.Context
import android.view.KeyEvent
import com.github.kr328.clash.common.util.TvDeviceInfo

object TvCompat {
    @Volatile
    var dpadSessionActive: Boolean = false

    fun isTelevision(context: Context): Boolean {
        if (dpadSessionActive) return true
        return TvDeviceInfo.isTelevisionHardware(context)
    }

    fun isDpadKey(keyCode: Int): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_BUTTON_A,
            KeyEvent.KEYCODE_BUTTON_L1,
            KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_CHANNEL_UP,
            KeyEvent.KEYCODE_CHANNEL_DOWN -> true
            else -> false
        }
    }
}
