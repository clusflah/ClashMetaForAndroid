package com.github.kr328.clash

import android.content.ClipData
import android.content.ClipboardManager
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ConfigurationOverride
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.*
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.clashDir
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MetaFeatureSettingsActivity : BaseComposeActivity() {

    enum class GeoImportType {
        GeoIp, GeoSite, Country, Asn
    }

    data class GeoFilesStatus(
        val geoIp: String = "",
        val geoSite: String = "",
        val country: String = "",
        val asn: String = "",
    )

    private var configState by mutableStateOf(ConfigurationOverride())
    private var configRevision by mutableIntStateOf(0)
    private var loaded by mutableStateOf(false)
    private var geoStatus by mutableStateOf(GeoFilesStatus())
    private var unknownFormatError by mutableStateOf<String?>(null)
    private var pendingGeoImportType: GeoImportType? = null

    private val validDatabaseExtensions = listOf(
        ".metadb", ".db", ".dat", ".mmdb"
    )

    private val geoFilePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val importType = pendingGeoImportType ?: return@registerForActivityResult
        pendingGeoImportType = null
        if (uri == null) return@registerForActivityResult
        launch {
            importGeoFile(uri, importType)
            refreshGeoFilesStatus()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val defaultNotImported = getString(DesignR.string.geofile_not_imported)
        geoStatus = GeoFilesStatus(
            geoIp = defaultNotImported,
            geoSite = defaultNotImported,
            country = defaultNotImported,
            asn = defaultNotImported,
        )

        launch {
            val loadedCfg = runCatching {
                withClash { queryOverride(Clash.OverrideSlot.Persist) }
            }.getOrDefault(ConfigurationOverride())
            configState = loadedCfg
            configRevision++
            loaded = true
            refreshGeoFilesStatus()
        }

        setContent {
            CmfaTheme {
                MetaFeatureSettingsHudScreen(
                    loaded = loaded,
                    config = configState,
                    revision = configRevision,
                    geoStatus = geoStatus,
                    unknownFormatMessage = unknownFormatError,
                    onDismissUnknownFormat = { unknownFormatError = null },
                    onBack = { finish() },
                    onOpenOverrideSettings = { startActivity(OverrideSettingsActivity::class.intent) },
                    onOpenExtendedOverride = { startActivity(ExtendedOverrideActivity::class.intent) },
                    onMutate = { mutator ->
                        mutator(configState)
                        configRevision++
                        persistCurrentOverride(configState)
                    },
                    onResetPage = {
                        resetMetaPageFields(configState)
                        configRevision++
                        persistCurrentOverride(configState)
                    },
                    onRequestImportGeo = { type ->
                        pendingGeoImportType = type
                        runCatching {
                            geoFilePicker.launch("*/*")
                        }.onFailure { err ->
                            pendingGeoImportType = null
                            Toast.makeText(
                                this,
                                err.localizedMessage ?: getString(DesignR.string.geofile_import_failed),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        launch {
            refreshGeoFilesStatus()
        }
    }

    private fun persistCurrentOverride(snapshot: ConfigurationOverride) {
        Global.launch {
            runCatching {
                withClash {
                    patchOverride(Clash.OverrideSlot.Persist, snapshot)
                }
            }
        }
    }

    private fun resetMetaPageFields(cfg: ConfigurationOverride) {
        cfg.unifiedDelay = null
        cfg.geodataMode = null
        cfg.geodataLoader = null
        cfg.tcpConcurrent = null
        cfg.findProcessMode = null
        cfg.sniffer.apply {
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
    }

    private suspend fun refreshGeoFilesStatus() {
        val updated = withContext(Dispatchers.IO) {
            val files = clashDir.listFiles()?.filter { it.isFile && it.length() > 0L }.orEmpty()
            val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            val notImported = getString(DesignR.string.geofile_not_imported)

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

            GeoFilesStatus(
                geoIp = formatForBaseName("geoip"),
                geoSite = formatForBaseName("geosite"),
                country = formatForBaseName("country"),
                asn = formatForBaseName("asn"),
            )
        }
        geoStatus = updated
    }

    private suspend fun importGeoFile(uri: Uri, importType: GeoImportType) {
        val cursor: Cursor? = runCatching {
            contentResolver.query(uri, null, null, null, null, null)
        }.getOrNull()

        cursor?.use {
            if (it.moveToFirst()) {
                val columnIndex = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val displayName: String = if (columnIndex != -1) it.getString(columnIndex).orEmpty() else ""
                val rawExt = displayName.substringAfterLast('.', "")
                val ext = if (rawExt.isNotEmpty()) ".${rawExt.lowercase(Locale.ROOT)}" else ""

                if (ext !in validDatabaseExtensions) {
                    unknownFormatError = getString(
                        DesignR.string.geofile_unknown_db_format_message,
                        validDatabaseExtensions.joinToString("/")
                    )
                    return
                }

                val outputFileName = when (importType) {
                    GeoImportType.GeoIp -> "geoip$ext"
                    GeoImportType.GeoSite -> "geosite$ext"
                    GeoImportType.Country -> "country$ext"
                    GeoImportType.Asn -> "ASN$ext"
                }

                val copiedOk = runCatching {
                    withContext(Dispatchers.IO) {
                        val outputFile = File(clashDir, outputFileName)
                        contentResolver.openInputStream(uri)?.use { ins ->
                            FileOutputStream(outputFile).use { outs ->
                                ins.copyTo(outs)
                            }
                            true
                        } ?: false
                    }
                }.getOrDefault(false)

                if (copiedOk) {
                    Toast.makeText(
                        this,
                        getString(DesignR.string.geofile_imported, displayName),
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    Toast.makeText(this, DesignR.string.geofile_import_failed, Toast.LENGTH_LONG).show()
                }
                return
            }
        }
        Toast.makeText(this, DesignR.string.geofile_import_failed, Toast.LENGTH_LONG).show()
    }
}

private sealed class MetaModal {
    data class Choice<T>(
        val title: String,
        val options: List<Pair<T, String>>,
        val selected: T,
        val onSelect: (T) -> Unit,
    ) : MetaModal()

    data class StringList(
        val title: String,
        val initial: List<String>?,
        val hint: String = "",
        val onSave: (List<String>?) -> Unit,
    ) : MetaModal()

    data class AgeKeyHelper(
        val hybrid: Boolean,
    ) : MetaModal()

    object ConfirmReset : MetaModal()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MetaFeatureSettingsHudScreen(
    loaded: Boolean,
    config: ConfigurationOverride,
    revision: Int,
    geoStatus: MetaFeatureSettingsActivity.GeoFilesStatus,
    unknownFormatMessage: String?,
    onDismissUnknownFormat: () -> Unit,
    onBack: () -> Unit,
    onOpenOverrideSettings: () -> Unit,
    onOpenExtendedOverride: () -> Unit,
    onMutate: ((ConfigurationOverride) -> Unit) -> Unit,
    onResetPage: () -> Unit,
    onRequestImportGeo: (MetaFeatureSettingsActivity.GeoImportType) -> Unit,
) {
    // Subscribe to in-place nested mutations of ConfigurationOverride
    @Suppress("UNUSED_EXPRESSION")
    revision

    val ext = LocalCmfaColors.current
    val firstFocus = remember { FocusRequester() }
    var activeModal by remember { mutableStateOf<MetaModal?>(null) }

    val dontModifyLabel = stringResource(DesignR.string.dont_modify)
    val enabledLabel = stringResource(DesignR.string.enabled)
    val disabledLabel = stringResource(DesignR.string.disabled)
    val triBoolOptions = listOf<Pair<Boolean?, String>>(
        null to dontModifyLabel,
        true to enabledLabel,
        false to disabledLabel,
    )

    val findProcessOptions = listOf<Pair<ConfigurationOverride.FindProcessMode?, String>>(
        null to dontModifyLabel,
        ConfigurationOverride.FindProcessMode.Off to stringResource(DesignR.string.off),
        ConfigurationOverride.FindProcessMode.Strict to stringResource(DesignR.string.strict),
        ConfigurationOverride.FindProcessMode.Always to stringResource(DesignR.string.always),
    )

    val snifferSubEnabled = config.sniffer.enable != false

    HudBackground(active = false) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    modifier = Modifier.tvTopBarDownTarget(target = firstFocus),
                    title = {
                        Text(
                            text = stringResource(DesignR.string.meta_features),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.tvFocusHighlight(24)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(DesignR.string.opt_back)
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = onOpenOverrideSettings,
                            modifier = Modifier
                                .size(38.dp)
                                .tvFocusHighlight(19)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = stringResource(DesignR.string.override),
                                tint = if (ext.isDark) ext.accentCyan else ext.techAccent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(
                            onClick = onOpenExtendedOverride,
                            modifier = Modifier
                                .size(38.dp)
                                .tvFocusHighlight(19)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Code,
                                contentDescription = stringResource(DesignR.string.opt_extended_override),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(
                            onClick = { activeModal = MetaModal.ConfirmReset },
                            modifier = Modifier
                                .size(38.dp)
                                .tvFocusHighlight(19)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.RestartAlt,
                                contentDescription = stringResource(DesignR.string.reset_override_settings),
                                tint = ext.danger,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
                )
            }
        ) { innerPadding ->
            if (!loaded) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    CircularProgressIndicator(
                        color = if (ext.isDark) ext.accentCyan else ext.techAccent,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(30.dp)
                    )
                }
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .widthIn(max = 860.dp)
                ) {
                    // ── 1. Age 密钥 ──
                    HudPreferenceGroup(title = stringResource(DesignR.string.age_key_category)) {
                        HudPreferenceRow(
                            icon = Icons.Rounded.Key,
                            title = stringResource(DesignR.string.age_key_type_x25519),
                            subtitle = stringResource(DesignR.string.age_key_generate_summary),
                            showDivider = true,
                            onClick = { activeModal = MetaModal.AgeKeyHelper(hybrid = false) },
                            modifier = Modifier.focusRequester(firstFocus)
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.EnhancedEncryption,
                            title = stringResource(DesignR.string.age_key_type_hybrid),
                            subtitle = stringResource(DesignR.string.age_key_generate_summary),
                            showDivider = false,
                            onClick = { activeModal = MetaModal.AgeKeyHelper(hybrid = true) }
                        )
                    }

                    // ── 2. 核心 Meta 设置 ──
                    val unifiedDelayTitle = stringResource(DesignR.string.unified_delay)
                    val geodataModeTitle = stringResource(DesignR.string.geodata_mode)
                    val tcpConcurrentTitle = stringResource(DesignR.string.tcp_concurrent)
                    val findProcessTitle = stringResource(DesignR.string.find_process_mode)

                    HudPreferenceGroup(title = stringResource(DesignR.string.settings)) {
                        HudPreferenceRow(
                            icon = Icons.Rounded.Speed,
                            title = unifiedDelayTitle,
                            subtitle = formatTriStateBoolSummary(config.unifiedDelay),
                            showDivider = true,
                            onClick = {
                                activeModal = MetaModal.Choice(
                                    title = unifiedDelayTitle,
                                    options = triBoolOptions,
                                    selected = config.unifiedDelay,
                                    onSelect = { v -> onMutate { it.unifiedDelay = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Public,
                            title = geodataModeTitle,
                            subtitle = formatTriStateBoolSummary(config.geodataMode),
                            showDivider = true,
                            onClick = {
                                activeModal = MetaModal.Choice(
                                    title = geodataModeTitle,
                                    options = triBoolOptions,
                                    selected = config.geodataMode,
                                    onSelect = { v -> onMutate { it.geodataMode = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.CallSplit,
                            title = tcpConcurrentTitle,
                            subtitle = formatTriStateBoolSummary(config.tcpConcurrent),
                            showDivider = true,
                            onClick = {
                                activeModal = MetaModal.Choice(
                                    title = tcpConcurrentTitle,
                                    options = triBoolOptions,
                                    selected = config.tcpConcurrent,
                                    onSelect = { v -> onMutate { it.tcpConcurrent = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.ManageSearch,
                            title = findProcessTitle,
                            subtitle = findProcessOptions.firstOrNull { it.first == config.findProcessMode }?.second ?: dontModifyLabel,
                            showDivider = false,
                            onClick = {
                                activeModal = MetaModal.Choice(
                                    title = findProcessTitle,
                                    options = findProcessOptions,
                                    selected = config.findProcessMode,
                                    onSelect = { v -> onMutate { it.findProcessMode = v } }
                                )
                            }
                        )
                    }

                    // ── 3. 嗅探设置 ──
                    val snifferStrategyTitle = stringResource(DesignR.string.strategy)
                    val sniffHttpPortsTitle = stringResource(DesignR.string.sniff_http_ports)
                    val sniffHttpOverrideTitle = stringResource(DesignR.string.sniff_http_override_destination)
                    val sniffTlsPortsTitle = stringResource(DesignR.string.sniff_tls_ports)
                    val sniffTlsOverrideTitle = stringResource(DesignR.string.sniff_tls_override_destination)
                    val sniffQuicPortsTitle = stringResource(DesignR.string.sniff_quic_ports)
                    val sniffQuicOverrideTitle = stringResource(DesignR.string.sniff_quic_override_destination)
                    val forceDnsMappingTitle = stringResource(DesignR.string.force_dns_mapping)
                    val parsePureIpTitle = stringResource(DesignR.string.parse_pure_ip)
                    val overrideDestTitle = stringResource(DesignR.string.override_destination)
                    val forceDomainTitle = stringResource(DesignR.string.force_domain)
                    val skipDomainTitle = stringResource(DesignR.string.skip_domain)
                    val skipSrcTitle = stringResource(DesignR.string.skip_src_address)
                    val skipDstTitle = stringResource(DesignR.string.skip_dst_address)

                    HudPreferenceGroup(title = stringResource(DesignR.string.sniffer_setting)) {
                        HudPreferenceRow(
                            icon = Icons.Rounded.Radar,
                            title = snifferStrategyTitle,
                            subtitle = formatTriStateBoolSummary(config.sniffer.enable),
                            showDivider = true,
                            onClick = {
                                activeModal = MetaModal.Choice(
                                    title = snifferStrategyTitle,
                                    options = triBoolOptions,
                                    selected = config.sniffer.enable,
                                    onSelect = { v -> onMutate { it.sniffer.enable = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Http,
                            title = sniffHttpPortsTitle,
                            subtitle = formatStringListSummary(config.sniffer.sniff.http.ports),
                            enabled = snifferSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = MetaModal.StringList(
                                    title = sniffHttpPortsTitle,
                                    initial = config.sniffer.sniff.http.ports,
                                    hint = "80, 8080-8880",
                                    onSave = { list -> onMutate { it.sniffer.sniff.http.ports = list } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.SwapHoriz,
                            title = sniffHttpOverrideTitle,
                            subtitle = formatTriStateBoolSummary(config.sniffer.sniff.http.overrideDestination),
                            enabled = snifferSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = MetaModal.Choice(
                                    title = sniffHttpOverrideTitle,
                                    options = triBoolOptions,
                                    selected = config.sniffer.sniff.http.overrideDestination,
                                    onSelect = { v -> onMutate { it.sniffer.sniff.http.overrideDestination = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Https,
                            title = sniffTlsPortsTitle,
                            subtitle = formatStringListSummary(config.sniffer.sniff.tls.ports),
                            enabled = snifferSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = MetaModal.StringList(
                                    title = sniffTlsPortsTitle,
                                    initial = config.sniffer.sniff.tls.ports,
                                    hint = "443, 8443",
                                    onSave = { list -> onMutate { it.sniffer.sniff.tls.ports = list } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.SwapHoriz,
                            title = sniffTlsOverrideTitle,
                            subtitle = formatTriStateBoolSummary(config.sniffer.sniff.tls.overrideDestination),
                            enabled = snifferSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = MetaModal.Choice(
                                    title = sniffTlsOverrideTitle,
                                    options = triBoolOptions,
                                    selected = config.sniffer.sniff.tls.overrideDestination,
                                    onSelect = { v -> onMutate { it.sniffer.sniff.tls.overrideDestination = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Bolt,
                            title = sniffQuicPortsTitle,
                            subtitle = formatStringListSummary(config.sniffer.sniff.quic.ports),
                            enabled = snifferSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = MetaModal.StringList(
                                    title = sniffQuicPortsTitle,
                                    initial = config.sniffer.sniff.quic.ports,
                                    hint = "443, 8443",
                                    onSave = { list -> onMutate { it.sniffer.sniff.quic.ports = list } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.SwapHoriz,
                            title = sniffQuicOverrideTitle,
                            subtitle = formatTriStateBoolSummary(config.sniffer.sniff.quic.overrideDestination),
                            enabled = snifferSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = MetaModal.Choice(
                                    title = sniffQuicOverrideTitle,
                                    options = triBoolOptions,
                                    selected = config.sniffer.sniff.quic.overrideDestination,
                                    onSelect = { v -> onMutate { it.sniffer.sniff.quic.overrideDestination = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Dns,
                            title = forceDnsMappingTitle,
                            subtitle = formatTriStateBoolSummary(config.sniffer.forceDnsMapping),
                            enabled = snifferSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = MetaModal.Choice(
                                    title = forceDnsMappingTitle,
                                    options = triBoolOptions,
                                    selected = config.sniffer.forceDnsMapping,
                                    onSelect = { v -> onMutate { it.sniffer.forceDnsMapping = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.PinDrop,
                            title = parsePureIpTitle,
                            subtitle = formatTriStateBoolSummary(config.sniffer.parsePureIp),
                            enabled = snifferSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = MetaModal.Choice(
                                    title = parsePureIpTitle,
                                    options = triBoolOptions,
                                    selected = config.sniffer.parsePureIp,
                                    onSelect = { v -> onMutate { it.sniffer.parsePureIp = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.AltRoute,
                            title = overrideDestTitle,
                            subtitle = formatTriStateBoolSummary(config.sniffer.overrideDestination),
                            enabled = snifferSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = MetaModal.Choice(
                                    title = overrideDestTitle,
                                    options = triBoolOptions,
                                    selected = config.sniffer.overrideDestination,
                                    onSelect = { v -> onMutate { it.sniffer.overrideDestination = v } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.DomainVerification,
                            title = forceDomainTitle,
                            subtitle = formatStringListSummary(config.sniffer.forceDomain),
                            enabled = snifferSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = MetaModal.StringList(
                                    title = forceDomainTitle,
                                    initial = config.sniffer.forceDomain,
                                    hint = "+.netflix.com",
                                    onSave = { list -> onMutate { it.sniffer.forceDomain = list } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.DomainDisabled,
                            title = skipDomainTitle,
                            subtitle = formatStringListSummary(config.sniffer.skipDomain),
                            enabled = snifferSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = MetaModal.StringList(
                                    title = skipDomainTitle,
                                    initial = config.sniffer.skipDomain,
                                    hint = "Mijia Cloud",
                                    onSave = { list -> onMutate { it.sniffer.skipDomain = list } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.DeviceHub,
                            title = skipSrcTitle,
                            subtitle = formatStringListSummary(config.sniffer.skipSrcAddress),
                            enabled = snifferSubEnabled,
                            showDivider = true,
                            onClick = {
                                activeModal = MetaModal.StringList(
                                    title = skipSrcTitle,
                                    initial = config.sniffer.skipSrcAddress,
                                    hint = "192.168.0.3/32",
                                    onSave = { list -> onMutate { it.sniffer.skipSrcAddress = list } }
                                )
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.GpsOff,
                            title = skipDstTitle,
                            subtitle = formatStringListSummary(config.sniffer.skipDstAddress),
                            enabled = snifferSubEnabled,
                            showDivider = false,
                            onClick = {
                                activeModal = MetaModal.StringList(
                                    title = skipDstTitle,
                                    initial = config.sniffer.skipDstAddress,
                                    hint = "192.168.0.3/32",
                                    onSave = { list -> onMutate { it.sniffer.skipDstAddress = list } }
                                )
                            }
                        )
                    }

                    // ── 4. GeoData 数据库文件 ──
                    HudPreferenceGroup(title = stringResource(DesignR.string.geox_files)) {
                        HudPreferenceRow(
                            icon = Icons.Rounded.Public,
                            title = stringResource(DesignR.string.import_geoip_file),
                            subtitle = geoStatus.geoIp,
                            showDivider = true,
                            onClick = { onRequestImportGeo(MetaFeatureSettingsActivity.GeoImportType.GeoIp) }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Language,
                            title = stringResource(DesignR.string.import_geosite_file),
                            subtitle = geoStatus.geoSite,
                            showDivider = true,
                            onClick = { onRequestImportGeo(MetaFeatureSettingsActivity.GeoImportType.GeoSite) }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Map,
                            title = stringResource(DesignR.string.import_country_file),
                            subtitle = geoStatus.country,
                            showDivider = true,
                            onClick = { onRequestImportGeo(MetaFeatureSettingsActivity.GeoImportType.Country) }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Hub,
                            title = stringResource(DesignR.string.import_asn_file),
                            subtitle = geoStatus.asn,
                            showDivider = false,
                            onClick = { onRequestImportGeo(MetaFeatureSettingsActivity.GeoImportType.Asn) }
                        )
                    }

                    Spacer(Modifier.height(16.dp))
                }
            }
        }

        // ── Modals ──
        when (val modal = activeModal) {
            is MetaModal.Choice<*> -> {
                @Suppress("UNCHECKED_CAST")
                val typed = modal as MetaModal.Choice<Any?>
                HudOverrideChoiceDialog(
                    title = typed.title,
                    options = typed.options,
                    selected = typed.selected,
                    onSelect = typed.onSelect,
                    onDismiss = { activeModal = null }
                )
            }
            is MetaModal.StringList -> {
                HudOverrideStringListDialog(
                    title = modal.title,
                    initialList = modal.initial,
                    itemHint = modal.hint,
                    onConfirm = modal.onSave,
                    onDismiss = { activeModal = null }
                )
            }
            is MetaModal.AgeKeyHelper -> {
                HudAgeKeyHelperDialog(
                    hybrid = modal.hybrid,
                    onDismiss = { activeModal = null }
                )
            }
            MetaModal.ConfirmReset -> {
                HudOverrideResetConfirmDialog(
                    onConfirm = onResetPage,
                    onDismiss = { activeModal = null }
                )
            }
            null -> Unit
        }

        if (unknownFormatMessage != null) {
            HudUnknownGeoFormatDialog(
                message = unknownFormatMessage,
                onDismiss = onDismissUnknownFormat
            )
        }
    }
}

@Composable
private fun HudAgeKeyHelperDialog(
    hybrid: Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent

    var secretKey by remember { mutableStateOf("") }
    var publicKey by remember { mutableStateOf("") }

    val secretValid = remember(secretKey) {
        secretKey.isBlank() || runCatching { Clash.veritySecretKeys(secretKey) }.getOrDefault(false)
    }
    val publicValid = remember(publicKey) {
        publicKey.isBlank() || runCatching { Clash.verityPublicKeys(publicKey) }.getOrDefault(false)
    }

    fun copyToClipboard(label: String, text: String) {
        if (text.isBlank()) return
        val data = ClipData.newPlainText(label, text)
        context.getSystemService<ClipboardManager>()?.setPrimaryClip(data)
        Toast.makeText(context, DesignR.string.copied, Toast.LENGTH_SHORT).show()
    }

    HudComposeDialog(onDismissRequest = onDismiss, accentColor = accent) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = stringResource(
                    if (hybrid) DesignR.string.age_key_type_hybrid else DesignR.string.age_key_type_x25519
                ),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )

            OutlinedTextField(
                value = secretKey,
                onValueChange = { secretKey = it },
                label = { Text(stringResource(DesignR.string.age_secret_key)) },
                singleLine = true,
                isError = !secretValid,
                textStyle = HudMonoTextStyle.copy(
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface
                ),
                shape = RoundedCornerShape(11.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .tvDpadEscapeField()
            )
            if (!secretValid) {
                Text(
                    text = stringResource(DesignR.string.age_secret_key_error),
                    style = MaterialTheme.typography.labelSmall,
                    color = ext.danger
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.age_key_generate),
                    icon = Icons.Rounded.AutoAwesome,
                    tint = accent,
                    onClick = {
                        runCatching {
                            if (hybrid) Clash.genHybridKeyPair() else Clash.genX25519KeyPair()
                        }.onSuccess { kp ->
                            secretKey = kp.secretKey
                            publicKey = kp.publicKey
                        }
                    }
                )
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.age_key_copy),
                    icon = Icons.Rounded.ContentCopy,
                    onClick = { copyToClipboard("age_secret_key", secretKey) }
                )
            }

            OutlinedTextField(
                value = publicKey,
                onValueChange = { publicKey = it },
                label = { Text(stringResource(DesignR.string.age_public_key)) },
                singleLine = true,
                isError = !publicValid,
                textStyle = HudMonoTextStyle.copy(
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface
                ),
                shape = RoundedCornerShape(11.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .tvDpadEscapeField()
            )
            if (!publicValid) {
                Text(
                    text = stringResource(DesignR.string.age_public_key_error),
                    style = MaterialTheme.typography.labelSmall,
                    color = ext.danger
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.age_key_to_public),
                    icon = Icons.Rounded.SyncAlt,
                    tint = accent,
                    onClick = {
                        publicKey = runCatching {
                            Clash.toPublicKeys(secretKey).firstOrNull().orEmpty()
                        }.getOrDefault("")
                    }
                )
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.age_key_copy),
                    icon = Icons.Rounded.ContentCopy,
                    onClick = { copyToClipboard("age_public_key", publicKey) }
                )
            }

            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalPrimaryButton(
                    text = stringResource(DesignR.string.ok),
                    accentColor = accent,
                    onClick = onDismiss
                )
            }
        }
    }
}

@Composable
private fun HudUnknownGeoFormatDialog(
    message: String,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    HudComposeDialog(onDismissRequest = onDismiss, accentColor = ext.warning) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(DesignR.string.geofile_unknown_db_format),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalPrimaryButton(
                    text = stringResource(DesignR.string.ok),
                    accentColor = ext.warning,
                    onClick = onDismiss
                )
            }
        }
    }
}
