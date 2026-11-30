package com.github.kr328.clash.remote

import android.content.Context
import android.content.Intent
import com.github.kr328.clash.ApkBrokenActivity
import com.github.kr328.clash.AppCrashedActivity
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.store.AppStore
import com.github.kr328.clash.util.ApplicationObserver
import com.github.kr328.clash.util.verifyApk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

object Remote {
    val broadcasts: Broadcasts = Broadcasts(Global.application)
    val service: Service = Service(Global.application) {
        ApplicationObserver.createdActivities.forEach { it.finish() }

        val intent = AppCrashedActivity::class.intent
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        Global.application.startActivity(intent)
    }

    private val visible = Channel<Boolean>(Channel.CONFLATED)
    private val bindingLock = Any()
    private var appVisible = false
    private var overlayHoldCount = 0
    private var serviceBound = false

    private fun updateBindingLocked() {
        val shouldBind = appVisible || overlayHoldCount > 0
        if (shouldBind == serviceBound) {
            if (shouldBind) {
                service.ensureBound()
                broadcasts.register()
            }
            return
        }
        serviceBound = shouldBind
        if (shouldBind) {
            Log.d("App/Overlay becomes active (appVisible=$appVisible, overlayHoldCount=$overlayHoldCount)")
            service.bind()
            broadcasts.register()
        } else {
            Log.d("App/Overlay becomes inactive")
            service.unbind()
            broadcasts.unregister()
        }
    }

    /**
     * Proactively verifies and heals the `:background` RemoteService binding whenever an Activity
     * enters the foreground, preventing dead/frozen OEM bindings from stalling UI actions.
     */
    fun ensureBound() {
        synchronized(bindingLock) {
            if (ApplicationObserver.isAppVisible) {
                appVisible = true
            }
            if (appVisible || overlayHoldCount > 0) {
                serviceBound = true
                service.ensureBound()
                broadcasts.register()
            }
        }
    }

    fun acquireOverlayBinding() {
        synchronized(bindingLock) {
            overlayHoldCount++
            updateBindingLocked()
        }
    }

    fun releaseOverlayBinding() {
        synchronized(bindingLock) {
            overlayHoldCount = (overlayHoldCount - 1).coerceAtLeast(0)
            updateBindingLocked()
        }
    }

    fun launch() {
        ApplicationObserver.attach(Global.application)

        ApplicationObserver.onVisibleChanged { isVisible ->
            synchronized(bindingLock) {
                appVisible = isVisible
                updateBindingLocked()
            }
        }

        Global.launch(Dispatchers.IO) {
            verifyApp()
        }
    }

    private suspend fun verifyApp() {
        val context = Global.application
        val store = AppStore(context)
        val updatedAt = getLastUpdated(context)

        if (store.updatedAt != updatedAt) {
            if (!context.verifyApk()) {
                ApplicationObserver.createdActivities.forEach { it.finish() }

                val intent = ApkBrokenActivity::class.intent
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

                return context.startActivity(intent)
            } else {
                store.updatedAt = updatedAt
            }
        }
    }

    private fun getLastUpdated(context: Context): Long {
        return context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
    }
}