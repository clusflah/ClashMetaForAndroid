package com.github.kr328.clash

import android.app.Application
import android.content.Context
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.compat.currentProcessName
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.remote.Remote
import com.github.kr328.clash.service.util.sendServiceRecreated
import com.github.kr328.clash.util.GeoFiles
import com.github.kr328.clash.util.clashDir
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

@Suppress("unused")
class MainApplication : Application() {

    override fun attachBaseContext(base: Context?) {
        super.attachBaseContext(base)

        Global.init(this)
    }

    override fun onCreate() {
        super.onCreate()

        val processName = currentProcessName
        Log.d("Process $processName started")

        // Run bundled GeoData / MRS extraction asynchronously on IO thread so cold start
        // never blocks the UI or Service main thread with multi-megabyte disk I/O.
        Global.launch(Dispatchers.IO) {
            runCatching { extractGeoFiles() }
                .onFailure { Log.w("Extract bundled geo files failed: ${it.message}") }
        }

        if (processName == packageName) {
            Remote.launch()
            Global.launch(Dispatchers.IO) {
                delay(1200)
                runCatching {
                    com.github.kr328.clash.util.OnDemandMonitor.start(this@MainApplication)
                }
            }
        } else {
            sendServiceRecreated()
        }
    }

    private fun extractGeoFiles() {
        clashDir.mkdirs()

        // Merge legacy case-variant duplicates (e.g. GeoIP.dat + geoip.dat) before checking assets
        GeoFiles.deduplicateCaseVariants(clashDir)

        val updateDate = runCatching {
            packageManager.getPackageInfo(packageName, 0).lastUpdateTime
        }.getOrDefault(0L)

        val bundledAssets = listOf(
            "geoip.metadb",
            "geosite.dat",
            "ASN.mmdb",
            "BundleMRS.7z",
        )

        val prefs = getSharedPreferences("geo_assets_state", Context.MODE_PRIVATE)
        val lastExtractedUpdate = prefs.getLong("last_package_update_time", -1L)
        if (lastExtractedUpdate == updateDate) {
            return
        }

        var allOk = true
        for (assetName in bundledAssets) {
            GeoFiles.removeCaseVariants(clashDir, assetName)
            val targetFile = File(clashDir, assetName)
            if (targetFile.exists() && targetFile.lastModified() < updateDate) {
                targetFile.delete()
            }
            if (!targetFile.exists() || targetFile.length() == 0L) {
                val tempFile = File(clashDir, "$assetName.tmp")
                runCatching {
                    FileOutputStream(tempFile).use { out ->
                        assets.open(assetName).use { input ->
                            input.copyTo(out)
                        }
                    }
                    if (!tempFile.renameTo(targetFile)) {
                        tempFile.copyTo(targetFile, overwrite = true)
                        tempFile.delete()
                    }
                }.onFailure {
                    allOk = false
                    tempFile.delete()
                }
            }
        }

        if (allOk) {
            prefs.edit().putLong("last_package_update_time", updateDate).apply()
        }
    }
}
