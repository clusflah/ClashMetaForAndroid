package com.github.kr328.clash.util

import android.content.Context
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ConfigurationOverride
import com.github.kr328.clash.core.model.CustomTopology
import com.github.kr328.clash.core.model.ExtendedOverride
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.design.model.DarkMode
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.remote.FilesClient
import com.github.kr328.clash.service.model.AccessControlMode
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.service.store.ServiceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable
data class BackupManifest(
    val formatVersion: Int = 1,
    val createdAt: Long = System.currentTimeMillis(),
    val activeProfileName: String? = null,
    val bypassPrivateNetwork: Boolean = true,
    val dnsHijacking: Boolean = true,
    val allowBypass: Boolean = true,
    val allowIpv6: Boolean = false,
    val systemProxy: Boolean = true,
    val tunStackMode: String = "mips",
    val tunIpv4Cidr: String = "172.19.0.1/30",
    val tunIpv6Cidr: String = "fdfe:dcba:9876::1/126",
    val tunMtu: Int = 9000,
    val accessControlMode: String = AccessControlMode.AcceptAll.name,
    val accessControlPackages: List<String> = emptyList(),
    val dynamicNotification: Boolean = true,
    val tvLowMemoryMode: Boolean = false,
    val goMemoryLimitMb: Int = -1,
    val goGcPercent: Int = 50,
    val preferMrsBinary: Boolean = true,
    val delayTestMode: String = ServiceStore.DELAY_TEST_MODE_HTTP,
    val delayTestUrl: String = ServiceStore.DEFAULT_DELAY_TEST_URL,
    val backgroundProviderUpdateHours: Int = 12,
    val onDemandEnabled: Boolean = false,
    val onDemandTrustedSsids: List<String> = emptyList(),
    val onDemandAction: String = "direct",
    val startOnBoot: Boolean = false,
    val enableVpn: Boolean = true,
    val darkMode: String = DarkMode.Auto.name,
    val fontScalePreset: String = "default",
    val appLanguage: String = "system",
    val proxyHideTimeout: Boolean = false,
    val proxyFavorites: List<String> = emptyList(),
    val proxySort: String = ProxySort.Default.name,
    val aiBaseUrl: String = "",
    val aiApiKey: String = "",
    val aiModel: String = "",
    val aiRouteMode: String = "auto",
    val aiSanitizeStrict: Boolean = true,
    val aiEnableTools: Boolean = true,
    val aiProviderProfilesJson: String = "{}",
    val profiles: List<BackupProfileEntry> = emptyList(),
)

@Serializable
data class BackupProfileEntry(
    val id: String,
    val name: String,
    val type: String,
    val source: String,
    val interval: Long,
    val ageSecretKey: String? = null,
    val active: Boolean = false,
)

object BackupManager {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    suspend fun exportBackup(context: Context, out: OutputStream): Int {
        val profiles = withProfile { queryAll() }
        val filesClient = FilesClient(context)

        val persistOverride = runCatching {
            withClash { queryOverride(Clash.OverrideSlot.Persist) }
        }.getOrDefault(ConfigurationOverride())

        val extendedOverride = runCatching {
            withClash { queryExtendedOverride() }
        }.getOrDefault(ExtendedOverride())

        val customTopology = runCatching {
            withClash { queryCustomTopology() }
        }.getOrDefault(CustomTopology())

        val entries = profiles.map { p ->
            BackupProfileEntry(
                id = p.uuid.toString(),
                name = p.name,
                type = p.type.name,
                source = p.source,
                interval = p.interval,
                ageSecretKey = p.ageSecretKey,
                active = p.active
            )
        }

        val manifest = withContext(Dispatchers.IO) {
            val srv = ServiceStore(context)
            val ui = UiStore(context)
            BackupManifest(
                activeProfileName = profiles.firstOrNull { it.active }?.name,
                bypassPrivateNetwork = srv.bypassPrivateNetwork,
                dnsHijacking = srv.dnsHijacking,
                allowBypass = srv.allowBypass,
                allowIpv6 = srv.allowIpv6,
                systemProxy = srv.systemProxy,
                tunStackMode = srv.tunStackMode,
                tunIpv4Cidr = srv.tunIpv4Cidr,
                tunIpv6Cidr = srv.tunIpv6Cidr,
                tunMtu = srv.tunMtu,
                accessControlMode = srv.accessControlMode.name,
                accessControlPackages = srv.accessControlPackages.sorted(),
                dynamicNotification = srv.dynamicNotification,
                tvLowMemoryMode = srv.tvLowMemoryMode,
                goMemoryLimitMb = srv.goMemoryLimitMb,
                goGcPercent = srv.goGcPercent,
                preferMrsBinary = srv.preferMrsBinary,
                delayTestMode = srv.delayTestMode,
                delayTestUrl = srv.delayTestUrl,
                backgroundProviderUpdateHours = srv.backgroundProviderUpdateHours,
                onDemandEnabled = srv.onDemandEnabled,
                onDemandTrustedSsids = srv.onDemandTrustedSsids.sorted(),
                onDemandAction = srv.onDemandAction,
                startOnBoot = srv.startOnBoot,
                enableVpn = ui.enableVpn,
                darkMode = ui.darkMode.name,
                fontScalePreset = ui.fontScalePreset,
                appLanguage = ui.appLanguage,
                proxyHideTimeout = ui.proxyHideTimeout,
                proxyFavorites = ui.proxyFavorites.sorted(),
                proxySort = ui.proxySort.name,
                aiBaseUrl = ui.aiBaseUrl,
                // Never export decrypted API keys into unencrypted ZIP/WebDAV archives
                aiApiKey = "",
                aiModel = ui.aiModel,
                aiRouteMode = ui.aiRouteMode,
                aiSanitizeStrict = ui.aiSanitizeStrict,
                aiEnableTools = ui.aiEnableTools,
                aiProviderProfilesJson = "{}",
                profiles = entries,
            )
        }

        withContext(Dispatchers.IO) {
            ZipOutputStream(out).use { zos ->
                writeZipText(zos, "manifest.json", json.encodeToString(manifest))
                writeZipText(zos, "override_persist.json", json.encodeToString(persistOverride))
                writeZipText(zos, "override_extended.json", json.encodeToString(extendedOverride))
                writeZipText(zos, "custom_topology.json", json.encodeToString(customTopology))

                for (p in profiles) {
                    val docUri = filesClient.buildDocumentUri("${p.uuid}/config.yaml")
                    val yamlBytes = runCatching {
                        context.contentResolver.openInputStream(docUri)?.use { it.readBytes() }
                    }.getOrNull()
                    if (yamlBytes != null && yamlBytes.isNotEmpty()) {
                        zos.putNextEntry(ZipEntry("profiles/${p.uuid}/config.yaml"))
                        zos.write(yamlBytes)
                        zos.closeEntry()
                    }
                }
            }
        }
        return profiles.size
    }

    suspend fun restoreBackup(context: Context, input: InputStream): String {
        val maxEntries = 512
        val maxTotalBytes = 64L * 1024L * 1024L
        val zipContents = withContext(Dispatchers.IO) {
            val map = linkedMapOf<String, ByteArray>()
            var totalRead = 0L
            var entryCount = 0
            ZipInputStream(input).use { zis ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val entry = zis.nextEntry ?: break
                    entryCount++
                    if (entryCount > maxEntries) {
                        throw IllegalArgumentException("Backup archive contains too many entries (> $maxEntries)")
                    }
                    if (!entry.isDirectory) {
                        val bos = java.io.ByteArrayOutputStream()
                        while (true) {
                            val n = zis.read(buf)
                            if (n < 0) break
                            totalRead += n
                            if (totalRead > maxTotalBytes) {
                                throw IllegalArgumentException("Backup archive exceeds 64MB safety limit")
                            }
                            bos.write(buf, 0, n)
                        }
                        map[entry.name] = bos.toByteArray()
                    }
                    zis.closeEntry()
                }
            }
            map
        }

        val manifestBytes = zipContents["manifest.json"]
            ?: throw IllegalArgumentException("Invalid backup archive: missing manifest.json")
        val manifest = json.decodeFromString(BackupManifest.serializer(), manifestBytes.decodeToString())

        // Restore ServiceStore & UiStore settings off the main thread
        withContext(Dispatchers.IO) {
            val srv = ServiceStore(context)
            srv.bypassPrivateNetwork = manifest.bypassPrivateNetwork
            srv.dnsHijacking = manifest.dnsHijacking
            srv.allowBypass = manifest.allowBypass
            srv.allowIpv6 = manifest.allowIpv6
            srv.systemProxy = manifest.systemProxy
            srv.tunStackMode = manifest.tunStackMode
            srv.tunIpv4Cidr = manifest.tunIpv4Cidr
            srv.tunIpv6Cidr = manifest.tunIpv6Cidr
            srv.tunMtu = manifest.tunMtu
            runCatching { AccessControlMode.valueOf(manifest.accessControlMode) }
                .getOrNull()?.let { srv.accessControlMode = it }
            srv.accessControlPackages = manifest.accessControlPackages.toSet()
            srv.dynamicNotification = manifest.dynamicNotification
            srv.tvLowMemoryMode = manifest.tvLowMemoryMode
            srv.goMemoryLimitMb = manifest.goMemoryLimitMb
            srv.goGcPercent = manifest.goGcPercent
            srv.preferMrsBinary = manifest.preferMrsBinary
            srv.delayTestMode = manifest.delayTestMode
            srv.delayTestUrl = manifest.delayTestUrl
            srv.backgroundProviderUpdateHours = manifest.backgroundProviderUpdateHours
            srv.onDemandEnabled = manifest.onDemandEnabled
            srv.onDemandTrustedSsids = manifest.onDemandTrustedSsids.toSet()
            srv.onDemandAction = manifest.onDemandAction
            srv.startOnBoot = manifest.startOnBoot

            val ui = UiStore(context)
            ui.enableVpn = manifest.enableVpn
            runCatching { DarkMode.valueOf(manifest.darkMode) }.getOrNull()?.let { ui.darkMode = it }
            ui.fontScalePreset = manifest.fontScalePreset
            ui.appLanguage = manifest.appLanguage
            ui.proxyHideTimeout = manifest.proxyHideTimeout
            ui.proxyFavorites = manifest.proxyFavorites.toSet()
            runCatching { ProxySort.valueOf(manifest.proxySort) }.getOrNull()?.let { ui.proxySort = it }
            if (manifest.aiBaseUrl.isNotBlank() || manifest.aiModel.isNotBlank()) {
                ui.aiBaseUrl = manifest.aiBaseUrl
                if (manifest.aiApiKey.isNotBlank()) {
                    ui.aiApiKey = manifest.aiApiKey
                }
                ui.aiModel = manifest.aiModel
                ui.aiRouteMode = manifest.aiRouteMode
                ui.aiSanitizeStrict = manifest.aiSanitizeStrict
                ui.aiEnableTools = manifest.aiEnableTools
            }
            if (manifest.aiProviderProfilesJson.isNotBlank() && manifest.aiProviderProfilesJson != "{}") {
                ui.aiProviderProfilesJson = manifest.aiProviderProfilesJson
            }
            OnDemandMonitor.refreshConfigCache(context)
        }

        // Restore overrides
        zipContents["override_persist.json"]?.let { bytes ->
            runCatching {
                val cfg = json.decodeFromString(ConfigurationOverride.serializer(), bytes.decodeToString())
                withClash { patchOverride(Clash.OverrideSlot.Persist, cfg) }
            }
        }
        zipContents["override_extended.json"]?.let { bytes ->
            runCatching {
                val ext = json.decodeFromString(ExtendedOverride.serializer(), bytes.decodeToString())
                withClash { patchExtendedOverride(ext) }
            }
        }
        zipContents["custom_topology.json"]?.let { bytes ->
            runCatching {
                val topo = json.decodeFromString(CustomTopology.serializer(), bytes.decodeToString())
                withClash { patchCustomTopology(topo) }
            }
        }

        // Restore profiles
        val filesClient = FilesClient(context)
        var restoredProfiles = 0
        for (entry in manifest.profiles) {
            val type = runCatching { Profile.Type.valueOf(entry.type) }.getOrDefault(Profile.Type.File)
            val yamlBytes = zipContents["profiles/${entry.id}/config.yaml"]
            runCatching {
                val newUuid = withProfile {
                    val created = create(type, entry.name, entry.source, entry.ageSecretKey)
                    patch(created, entry.name, entry.source, entry.interval, entry.ageSecretKey)
                    created
                }
                if (yamlBytes != null && yamlBytes.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        val docUri = filesClient.buildDocumentUri("$newUuid/config.yaml")
                        context.contentResolver.openOutputStream(docUri, "wt")?.use { it.write(yamlBytes) }
                    }
                }
                withProfile {
                    commit(newUuid, null)
                    if (entry.active) {
                        queryByUUID(newUuid)?.let { setActive(it) }
                    }
                }
                restoredProfiles++
            }
        }

        return context.getString(DesignR.string.opt_backup_restored, restoredProfiles, manifest.profiles.size)
    }

    private fun writeZipText(zos: ZipOutputStream, name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }
}
