package com.github.kr328.clash

import android.Manifest.permission.INTERNET
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.core.content.getSystemService
import com.github.kr328.clash.design.AccessControlDesign
import com.github.kr328.clash.design.model.AppInfo
import com.github.kr328.clash.design.util.toAppInfo
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.util.RemoteInputController
import com.github.kr328.clash.util.startClashService
import com.github.kr328.clash.util.stopClashService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext

class AccessControlActivity : BaseActivity<AccessControlDesign>() {
    override suspend fun main() {
        val service = ServiceStore(this)

        val selected = withContext(Dispatchers.IO) {
            service.accessControlPackages.toMutableSet()
        }

        defer {
            withContext(Dispatchers.IO) {
                val changed = selected != service.accessControlPackages
                service.accessControlPackages = selected
                if (clashRunning && changed) {
                    stopClashService()
                    while (clashRunning) {
                        delay(200)
                    }
                    startClashService()
                }
            }
        }

        val design = AccessControlDesign(this, uiStore, selected)

        setContentDesign(design)

        design.requests.send(AccessControlDesign.Request.ReloadApps)

        while (isActive) {
            select<Unit> {
                events.onReceive {

                }
                design.requests.onReceive {
                    when (it) {
                        AccessControlDesign.Request.ReloadApps -> {
                            design.patchApps(loadApps(selected))
                        }

                        AccessControlDesign.Request.SelectAll -> {
                            val all = withContext(Dispatchers.Default) {
                                design.apps.map(AppInfo::packageName)
                            }

                            selected.clear()
                            selected.addAll(all)

                            design.rebindAll()
                        }

                        AccessControlDesign.Request.SelectNone -> {
                            selected.clear()

                            design.rebindAll()
                        }

                        AccessControlDesign.Request.SelectInvert -> {
                            val all = withContext(Dispatchers.Default) {
                                design.apps.map(AppInfo::packageName).toSet() - selected
                            }

                            selected.clear()
                            selected.addAll(all)

                            design.rebindAll()
                        }

                        AccessControlDesign.Request.Import -> {
                            val clipboard = getSystemService<ClipboardManager>()
                            val data = clipboard?.primaryClip

                            if (data != null && data.itemCount > 0) {
                                val packages = data.getItemAt(0).text.split("\n").toSet()
                                val all = design.apps.map(AppInfo::packageName).intersect(packages)

                                selected.clear()
                                selected.addAll(all)
                            }

                            design.rebindAll()
                        }

                        AccessControlDesign.Request.Export -> {
                            val clipboard = getSystemService<ClipboardManager>()

                            val data = ClipData.newPlainText(
                                "packages",
                                selected.joinToString("\n")
                            )

                            clipboard?.setPrimaryClip(data)
                        }

                        AccessControlDesign.Request.OpenRemoteControl -> {
                            // Persist current unsaved selections first so phone sees exact state
                            withContext(Dispatchers.IO) {
                                service.accessControlPackages = selected.toSet()
                            }
                            RemoteInputController.showRemoteConsole(
                                activity = this@AccessControlActivity,
                                initialTab = "apps",
                                onStateChanged = {
                                    val updated = withContext(Dispatchers.IO) {
                                        service.accessControlPackages
                                    }
                                    selected.clear()
                                    selected.addAll(updated)
                                    design.patchApps(loadApps(selected))
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    private suspend fun loadApps(selected: Set<String>): List<AppInfo> =
        withContext(Dispatchers.IO) {
            val reverse = uiStore.accessControlReverse
            val sort = uiStore.accessControlSort
            val systemApp = uiStore.accessControlSystemApp

            val base = compareByDescending<AppInfo> { it.packageName in selected }
            val comparator = if (reverse) base.thenDescending(sort) else base.then(sort)

            val pm = packageManager
            val queryFlags = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                PackageManager.GET_PERMISSIONS or PackageManager.MATCH_UNINSTALLED_PACKAGES
            } else {
                PackageManager.GET_PERMISSIONS
            }

            val packageMap = linkedMapOf<String, PackageInfo>()
            runCatching { pm.getInstalledPackages(queryFlags) }
                .getOrElse { pm.getInstalledPackages(PackageManager.GET_PERMISSIONS) }
                .forEach { info -> packageMap[info.packageName] = info }

            // Discover launchable apps across normal launcher, TV leanback launcher,
            // and all user profiles (work profile / HyperOS / ColorOS dual-app space)
            val launchablePackages = mutableSetOf<String>()
            runCatching {
                val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
                    .mapNotNull { it.activityInfo?.packageName }
                    .forEach { launchablePackages.add(it) }
            }
            runCatching {
                val tvIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                pm.queryIntentActivities(tvIntent, PackageManager.MATCH_ALL)
                    .mapNotNull { it.activityInfo?.packageName }
                    .forEach { launchablePackages.add(it) }
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
                runCatching {
                    val userManager = getSystemService(android.os.UserManager::class.java)
                    val launcherApps = getSystemService(android.content.pm.LauncherApps::class.java)
                    userManager?.userProfiles?.forEach { profile ->
                        launcherApps?.getActivityList(null, profile)?.forEach { info ->
                            val pkg = info.applicationInfo.packageName
                            if (!pkg.isNullOrBlank()) {
                                launchablePackages.add(pkg)
                                if (pkg !in packageMap) {
                                    runCatching {
                                        pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS)
                                    }.getOrNull()?.let { packageMap[pkg] = it }
                                }
                            }
                        }
                    }
                }
            }

            // Ensure critical Google / Play Store packages on Chinese ROMs (HyperOS/ColorOS)
            // are never missed when installed under hidden/updated system flags
            listOf(
                "com.android.vending",
                "com.google.android.gms",
                "com.google.android.gsf",
            ).forEach { essentialPkg ->
                if (essentialPkg !in packageMap) {
                    runCatching {
                        pm.getPackageInfo(essentialPkg, queryFlags)
                    }.getOrNull()?.let { packageMap[essentialPkg] = it }
                }
            }

            packageMap.values.asSequence()
                .filter {
                    it.packageName != packageName
                }
                .filter {
                    it.applicationInfo != null
                }
                .filter {
                    systemApp ||
                        it.packageName in selected ||
                        it.requestedPermissions?.contains(INTERNET) == true ||
                        it.applicationInfo!!.uid < android.os.Process.FIRST_APPLICATION_UID ||
                        it.packageName in launchablePackages
                }
                .filter {
                    val isUpdatedSystem = (it.applicationInfo!!.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                    systemApp ||
                        it.packageName in selected ||
                        !it.isSystemApp ||
                        isUpdatedSystem ||
                        it.packageName in launchablePackages
                }
                .map {
                    it.toAppInfo(pm)
                }
                .sortedWith(comparator)
                .toList()
        }

    private val PackageInfo.isSystemApp: Boolean
        get() {
            return applicationInfo?.flags?.and(ApplicationInfo.FLAG_SYSTEM) != 0
        }
}