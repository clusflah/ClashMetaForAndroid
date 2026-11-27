package com.github.kr328.clash.service.clash.module

import android.app.Service
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.core.Clash
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

class AppListCacheModule(service: Service) : Module<Unit>(service) {
    private fun PackageInfo.uniqueUidName(): String =
        if (sharedUserId?.isNotBlank() == true) sharedUserId!! else packageName

    private fun reload() {
        val pm = service.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            PackageManager.MATCH_UNINSTALLED_PACKAGES
        } else {
            0
        }

        val uidMap = linkedMapOf<Int, String>()

        val packages = runCatching { pm.getInstalledPackages(flags) }
            .getOrElse { pm.getInstalledPackages(0) }

        packages
            .filter { it.applicationInfo != null }
            .groupBy { it.uniqueUidName() }
            .forEach { (_, v) ->
                val info = v[0]
                val uid = info.applicationInfo!!.uid
                val label = if (v.size == 1) info.packageName else info.uniqueUidName()
                uidMap[uid] = label
            }

        // Also scan all user profiles (work profile / dual-app / cloned space on HyperOS, ColorOS, etc.)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            runCatching {
                val userManager = service.getSystemService<UserManager>()
                val launcherApps = service.getSystemService<LauncherApps>()
                userManager?.userProfiles?.forEach { profile ->
                    launcherApps?.getActivityList(null, profile)?.forEach { activityInfo ->
                        val appInfo = activityInfo.applicationInfo
                        val uid = appInfo.uid
                        val pkg = appInfo.packageName
                        if (uid > 0 && !pkg.isNullOrBlank()) {
                            uidMap.putIfAbsent(uid, pkg)
                            val appId = uid % 100000
                            uidMap.putIfAbsent(appId, pkg)
                        }
                    }
                }
            }
        }

        val entries = uidMap.entries.map { it.key to it.value }
        Clash.notifyInstalledAppsChanged(entries)

        Log.d("Installed ${entries.size} packages/UIDs cached (including multi-profile)")
    }

    override suspend fun run() {
        val packageChanged = receiveBroadcast(false, Channel.CONFLATED) {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }

        while (true) {
            reload()

            packageChanged.receive()

            delay(TimeUnit.SECONDS.toMillis(10))
        }
    }
}
