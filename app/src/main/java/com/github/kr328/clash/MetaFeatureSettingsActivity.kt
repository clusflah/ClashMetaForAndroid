package com.github.kr328.clash

import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ConfigurationOverride
import com.github.kr328.clash.design.MetaFeatureSettingsDesign
import com.github.kr328.clash.design.util.showExceptionToast
import com.github.kr328.clash.util.clashDir
import com.github.kr328.clash.util.withClash
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.github.kr328.clash.design.R


class MetaFeatureSettingsActivity : BaseActivity<MetaFeatureSettingsDesign>() {
    override suspend fun main() {
        val configuration = withClash { queryOverride(Clash.OverrideSlot.Persist) }

        defer {
            withClash {
                patchOverride(Clash.OverrideSlot.Persist, configuration)
            }
        }

        val design = MetaFeatureSettingsDesign(
            this,
            configuration
        )

        setContentDesign(design)
        refreshGeoFilesStatus(design)

        while (isActive) {
            select<Unit> {
                events.onReceive {
                    when (it) {
                        Event.ActivityStart, Event.ProfileLoaded -> {
                            refreshGeoFilesStatus(design)
                        }
                        else -> Unit
                    }
                }
                design.requests.onReceive {
                    when (it) {
                        MetaFeatureSettingsDesign.Request.ResetOverride -> {
                            if (design.requestResetConfirm()) {
                                configuration.unifiedDelay = null
                                configuration.geodataMode = null
                                configuration.geodataLoader = null
                                configuration.tcpConcurrent = null
                                configuration.findProcessMode = null
                                configuration.sniffer.apply {
                                    enable = null
                                    sniff = ConfigurationOverride.Sniff()
                                    forceDnsMapping = null
                                    parsePureIp = null
                                    overrideDestination = null
                                    forceDomain = null
                                    skipDomain = null
                                    skipSrcAddress = null
                                    skipDstAddress = null
                                }
                                finish()
                            }
                        }
                        MetaFeatureSettingsDesign.Request.ImportGeoIp,
                        MetaFeatureSettingsDesign.Request.ImportGeoSite,
                        MetaFeatureSettingsDesign.Request.ImportCountry,
                        MetaFeatureSettingsDesign.Request.ImportASN -> {
                            try {
                                val uri = startActivityForResult(
                                    ActivityResultContracts.GetContent(),
                                    "*/*"
                                )
                                importGeoFile(uri, it)
                                refreshGeoFilesStatus(design)
                            } catch (e: Exception) {
                                design.showExceptionToast(e)
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun refreshGeoFilesStatus(design: MetaFeatureSettingsDesign) {
        val (geoIp, geoSite, country, asn) = withContext(Dispatchers.IO) {
            val files = clashDir.listFiles()?.filter { it.isFile && it.length() > 0L }.orEmpty()
            val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            val notImported = getString(R.string.geofile_not_imported)

            fun formatForBaseName(targetBase: String): String {
                val matched = files
                    .filter { file ->
                        val dotIdx = file.name.lastIndexOf('.')
                        if (dotIdx <= 0) return@filter false
                        val base = file.name.substring(0, dotIdx).lowercase(Locale.ROOT)
                        val ext = file.name.substring(dotIdx).lowercase(Locale.ROOT)
                        base == targetBase && ext in validDatabaseExtensions
                    }
                    .sortedBy { it.name.lowercase(Locale.ROOT) }

                if (matched.isEmpty()) return notImported

                return matched.joinToString("\n") { file ->
                    val size = Formatter.formatShortFileSize(this@MetaFeatureSettingsActivity, file.length())
                    val time = dateFormat.format(Date(file.lastModified()))
                    "${file.name} · $size · $time"
                }
            }

            listOf(
                formatForBaseName("geoip"),
                formatForBaseName("geosite"),
                formatForBaseName("country"),
                formatForBaseName("asn"),
            )
        }

        design.patchGeoFilesStatus(
            geoIp = geoIp,
            geoSite = geoSite,
            country = country,
            asn = asn,
        )
    }

    private val validDatabaseExtensions = listOf(
        ".metadb", ".db", ".dat", ".mmdb"
    )

    private suspend fun importGeoFile(uri: Uri?, importType: MetaFeatureSettingsDesign.Request) {
        val cursor: Cursor? = uri?.let {
            contentResolver.query(it, null, null, null, null, null)
        }
        cursor?.use {
            if (it.moveToFirst()) {
                val columnIndex = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val displayName: String =
                    if (columnIndex != -1) it.getString(columnIndex) else "";
                val ext = "." + displayName.substringAfterLast(".")

                if (!validDatabaseExtensions.contains(ext)) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.geofile_unknown_db_format)
                        .setMessage(getString(R.string.geofile_unknown_db_format_message,
                            validDatabaseExtensions.joinToString("/")))
                        .setPositiveButton("OK") { _, _ -> }
                        .show()
                    return
                }
                val outputFileName = when (importType) {
                    MetaFeatureSettingsDesign.Request.ImportGeoIp ->
                        "geoip$ext"
                    MetaFeatureSettingsDesign.Request.ImportGeoSite ->
                        "geosite$ext"
                    MetaFeatureSettingsDesign.Request.ImportCountry ->
                        "country$ext"
                    MetaFeatureSettingsDesign.Request.ImportASN ->
                        "ASN$ext"
                    else -> ""
                }

                withContext(Dispatchers.IO) {
                    val outputFile = File(clashDir, outputFileName);
                    contentResolver.openInputStream(uri).use { ins ->
                        FileOutputStream(outputFile).use { outs ->
                            ins?.copyTo(outs)
                        }
                    }
                }
                Toast.makeText(this, getString(R.string.geofile_imported, displayName),
                    Toast.LENGTH_LONG).show()
                return
            }
        }
        Toast.makeText(this, R.string.geofile_import_failed, Toast.LENGTH_LONG).show()
    }
}