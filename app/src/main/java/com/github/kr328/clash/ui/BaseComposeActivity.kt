package com.github.kr328.clash.ui

import android.app.ActivityManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.util.TvDeviceInfo
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.util.TvCompat
import com.github.kr328.clash.remote.Broadcasts
import com.github.kr328.clash.remote.Remote
import com.github.kr328.clash.ui.theme.TvComposeSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import java.util.*

abstract class BaseComposeActivity : AppCompatActivity(),
    CoroutineScope by MainScope(),
    Broadcasts.Observer {

    protected val uiStore by lazy { UiStore(this) }
    protected val clashRunning: Boolean
        get() = Remote.broadcasts.clashRunning
    protected var isActivityStarted by mutableStateOf(false)
        private set

    override fun attachBaseContext(newBase: Context) {
        val wrapped = runCatching {
            val prefs = newBase.getSharedPreferences("ui", Context.MODE_PRIVATE)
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
                newBase
            } else {
                val config = Configuration(newBase.resources.configuration)
                if (scale != 1.0f) {
                    config.fontScale = (config.fontScale.takeIf { it > 0f } ?: 1.0f) * scale
                }
                if (locale != null) {
                    Locale.setDefault(locale)
                    config.setLocale(locale)
                }
                newBase.createConfigurationContext(config)
            }
        }.getOrDefault(newBase)

        super.attachBaseContext(wrapped)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            runCatching {
                getSystemService<ActivityManager>()?.appTasks?.forEach { task ->
                    task.setExcludeFromRecents(uiStore.hideFromRecents)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        isActivityStarted = true
        Remote.ensureBound()
        Remote.broadcasts.addObserver(this)
    }

    override fun onStop() {
        super.onStop()
        isActivityStarted = false
        Remote.broadcasts.removeObserver(this)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (TvCompat.isDpadNavigationEvent(event)) {
            TvCompat.dpadSessionActive = true
            TvComposeSession.dpadActive = true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && !TvDeviceInfo.isTelevisionHardware(this)) {
            TvCompat.dpadSessionActive = false
            TvComposeSession.dpadActive = false
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onDestroy() {
        cancel()
        super.onDestroy()
    }

    override fun onServiceRecreated() {}
    override fun onStarted() {}
    override fun onStopped(cause: String?) {}
    override fun onProfileChanged() {}
    override fun onProfileUpdateCompleted(uuid: UUID?) {}
    override fun onProfileUpdateFailed(uuid: UUID?, reason: String?) {}
    override fun onProfileLoaded() {}
}
