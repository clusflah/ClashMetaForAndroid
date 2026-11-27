package com.github.kr328.clash.ui

import android.app.ActivityManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.getSystemService
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.remote.Broadcasts
import com.github.kr328.clash.remote.Remote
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

    override fun attachBaseContext(newBase: Context) {
        val store = UiStore(newBase)
        val config = Configuration(newBase.resources.configuration)

        val scale = store.fontScaleMultiplier()
        if (scale != 1.0f) {
            config.fontScale = (config.fontScale.takeIf { it > 0f } ?: 1.0f) * scale
        }

        val locale = when (store.appLanguage) {
            "zh-CN" -> Locale.SIMPLIFIED_CHINESE
            "zh-TW" -> Locale.TRADITIONAL_CHINESE
            "en" -> Locale.ENGLISH
            else -> null
        }
        if (locale != null) {
            Locale.setDefault(locale)
            config.setLocale(locale)
        }

        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            runCatching { enableEdgeToEdge() }
            getSystemService<ActivityManager>()?.appTasks?.forEach { task ->
                task.setExcludeFromRecents(uiStore.hideFromRecents)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        Remote.broadcasts.addObserver(this)
    }

    override fun onStop() {
        super.onStop()
        Remote.broadcasts.removeObserver(this)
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
