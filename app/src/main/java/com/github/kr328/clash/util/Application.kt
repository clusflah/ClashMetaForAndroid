package com.github.kr328.clash.util

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import java.io.File
import java.util.zip.ZipFile

object ApplicationObserver {
    private val _createdActivities: MutableSet<Activity> = mutableSetOf()
    private val _visibleActivities: MutableSet<Activity> = mutableSetOf()

    @Volatile
    private var visibleChanged: (Boolean) -> Unit = {}

    @Volatile
    var isAppVisible: Boolean = false
        private set

    val createdActivities: Set<Activity>
        @Synchronized get() = _createdActivities.toSet()

    @Synchronized
    private fun updateVisibleLocked() {
        val next = _visibleActivities.isNotEmpty()
        if (isAppVisible != next) {
            isAppVisible = next
            visibleChanged(next)
        }
    }

    private val activityObserver = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            synchronized(this@ApplicationObserver) {
                _createdActivities.add(activity)
            }
        }

        override fun onActivityDestroyed(activity: Activity) {
            synchronized(this@ApplicationObserver) {
                _createdActivities.remove(activity)
                _visibleActivities.remove(activity)
                updateVisibleLocked()
            }
        }

        override fun onActivityStarted(activity: Activity) {
            synchronized(this@ApplicationObserver) {
                _visibleActivities.add(activity)
                updateVisibleLocked()
            }
        }

        override fun onActivityStopped(activity: Activity) {
            synchronized(this@ApplicationObserver) {
                _visibleActivities.remove(activity)
                updateVisibleLocked()
            }
        }

        override fun onActivityPaused(activity: Activity) {}
        override fun onActivityResumed(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    }

    fun onVisibleChanged(visibleChanged: (Boolean) -> Unit) {
        this.visibleChanged = visibleChanged
    }

    fun attach(application: Application) {
        application.registerActivityLifecycleCallbacks(activityObserver)
    }
}

fun Context.verifyApk(): Boolean {
    return try {
        val info = applicationInfo
        val sources = info.splitSourceDirs ?: arrayOf(info.sourceDir) ?: return false

        val regexNativeLibrary = Regex("lib/(\\S+)/libclash.so")
        val availableAbi = Build.SUPPORTED_ABIS.toSet()
        val apkAbi = sources
            .asSequence()
            .filter { File(it).exists() }
            .flatMap { path ->
                ZipFile(path).use { zf ->
                    zf.entries().asSequence()
                        .mapNotNull { regexNativeLibrary.matchEntire(it.name)?.groups?.get(1)?.value }
                        .toList()
                }.asSequence()
            }
            .toSet()

        availableAbi.intersect(apkAbi).isNotEmpty()
    } catch (e: Exception) {
        false
    }
}