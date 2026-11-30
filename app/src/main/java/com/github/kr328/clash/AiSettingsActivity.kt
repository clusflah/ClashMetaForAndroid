package com.github.kr328.clash

import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AltRoute
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.kr328.clash.ai.AI_PROVIDER_PRESETS
import com.github.kr328.clash.ai.AiApiClient
import com.github.kr328.clash.ai.AiConfig
import com.github.kr328.clash.ai.AiProviderPreset
import com.github.kr328.clash.ai.AiRemoteConfigController
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.NetworkIpUtils
import kotlinx.coroutines.launch

class AiSettingsActivity : BaseComposeActivity() {

    private var baseUrl by mutableStateOf("")
    private var apiKey by mutableStateOf("")
    private var modelName by mutableStateOf("")
    private var routeMode by mutableStateOf(AiConfig.ROUTE_AUTO)
    private var sanitizeStrict by mutableStateOf(true)
    private var enableTools by mutableStateOf(true)
    private var testing by mutableStateOf(false)
    private var statusBanner by mutableStateOf<Pair<Boolean, String>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadFromStore()

        setContent {
            CmfaTheme {
                AiSettingsScreen(
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    modelName = modelName,
                    routeMode = routeMode,
                    sanitizeStrict = sanitizeStrict,
                    enableTools = enableTools,
                    testing = testing,
                    statusBanner = statusBanner,
                    onBack = { finish() },
                    onScanQr = {
                        launch {
                            AiRemoteConfigController.showQrConfigDialog(this@AiSettingsActivity) { synced ->
                                applyConfigToFields(synced)
                                statusBanner = true to getString(DesignR.string.opt_ai_qr_saved, synced.model)
                            }
                        }
                    },
                    onSelectPreset = { preset ->
                        val resolvedUrl = if (preset.id == "ollama") {
                            val lanPrefix = NetworkIpUtils.listLanIpv4Addresses().firstOrNull()
                                ?.substringBeforeLast('.', "192.168.1")
                                ?: "192.168.1"
                            "http://$lanPrefix.100:11434/v1"
                        } else {
                            preset.baseUrl
                        }
                        baseUrl = resolvedUrl
                        modelName = preset.defaultModel
                        routeMode = preset.recommendedRoute
                    },
                    onBaseUrlChange = { baseUrl = it },
                    onApiKeyChange = { apiKey = it },
                    onModelChange = { modelName = it },
                    onRouteModeChange = { routeMode = it },
                    onSanitizeChange = {
                        sanitizeStrict = it
                        uiStore.aiSanitizeStrict = it
                    },
                    onEnableToolsChange = {
                        enableTools = it
                        uiStore.aiEnableTools = it
                    },
                    onTest = ::runConnectionTest,
                    onSave = {
                        val cfg = currentConfig()
                        if (!cfg.isConfigured) {
                            statusBanner = false to getString(DesignR.string.opt_ai_error_missing_cfg)
                            return@AiSettingsScreen
                        }
                        AiConfig.saveToStore(uiStore, cfg)
                        Toast.makeText(this, DesignR.string.opt_ai_saved_toast, Toast.LENGTH_SHORT).show()
                        statusBanner = true to getString(DesignR.string.opt_ai_saved_toast)
                    },
                    onClear = {
                        val empty = AiConfig("", "", "", AiConfig.ROUTE_AUTO, true, true)
                        AiConfig.saveToStore(uiStore, empty)
                        applyConfigToFields(empty)
                        statusBanner = null
                        Toast.makeText(this, DesignR.string.opt_ai_cleared_toast, Toast.LENGTH_SHORT).show()
                    }
                )
            }
        }
    }

    private fun loadFromStore() {
        applyConfigToFields(AiConfig.fromStore(uiStore))
    }

    private fun applyConfigToFields(cfg: AiConfig) {
        baseUrl = cfg.baseUrl
        apiKey = cfg.apiKey
        modelName = cfg.model
        routeMode = cfg.routeMode
        sanitizeStrict = cfg.sanitizeStrict
        enableTools = cfg.enableTools
    }

    private fun currentConfig() = AiConfig(
        baseUrl = baseUrl.trim(),
        apiKey = apiKey.trim(),
        model = modelName.trim(),
        routeMode = routeMode,
        sanitizeStrict = sanitizeStrict,
        enableTools = enableTools,
    )

    private fun runConnectionTest() {
        if (testing) return
        val cfg = currentConfig()
        if (!cfg.isConfigured) {
            statusBanner = false to getString(DesignR.string.opt_ai_error_missing_cfg)
            return
        }
        AiConfig.saveToStore(uiStore, cfg)
        launch {
            testing = true
            statusBanner = true to getString(DesignR.string.opt_ai_test_running)
            val res = AiApiClient.testConnection(this@AiSettingsActivity, cfg)
            statusBanner = res.fold(
                onSuccess = { ok ->
                    val routeLabel = getString(
                        if (ok.usedDirectRoute) DesignR.string.opt_ai_route_used_direct
                        else DesignR.string.opt_ai_route_used_proxy
                    )
                    true to getString(DesignR.string.opt_ai_test_ok, ok.latencyMs, routeLabel, ok.replyPreview)
                },
                onFailure = { err ->
                    false to getString(DesignR.string.opt_ai_test_fail, err.message ?: err.toString())
                }
            )
            testing = false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AiSettingsScreen(
    baseUrl: String,
    apiKey: String,
    modelName: String,
    routeMode: String,
    sanitizeStrict: Boolean,
    enableTools: Boolean,
    testing: Boolean,
    statusBanner: Pair<Boolean, String>?,
    onBack: () -> Unit,
    onScanQr: () -> Unit,
    onSelectPreset: (AiProviderPreset) -> Unit,
    onBaseUrlChange: (String) -> Unit,
    onApiKeyChange: (String) -> Unit,
    onModelChange: (String) -> Unit,
    onRouteModeChange: (String) -> Unit,
    onSanitizeChange: (Boolean) -> Unit,
    onEnableToolsChange: (Boolean) -> Unit,
    onTest: () -> Unit,
    onSave: () -> Unit,
    onClear: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val isWide = LocalConfiguration.current.screenWidthDp >= 560
    val firstFocus = remember { FocusRequester() }
    var showKeyPlain by remember { mutableStateOf(false) }
    val compactBtnPadding = PaddingValues(horizontal = 12.dp, vertical = 11.dp)

    HudBackground(active = false) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    modifier = Modifier.tvTopBarDownTarget(target = firstFocus),
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                    navigationIcon = {
                        IconButton(onClick = onBack, modifier = Modifier.tvFocusHighlight(24)) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(DesignR.string.opt_back)
                            )
                        }
                    },
                    title = {
                        Text(
                            text = stringResource(DesignR.string.opt_ai_settings_title),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    actions = {
                        IconButton(onClick = onScanQr, modifier = Modifier.tvFocusHighlight(24)) {
                            Icon(
                                Icons.Rounded.QrCodeScanner,
                                contentDescription = stringResource(DesignR.string.opt_ai_qr_btn),
                                tint = ext.accentCyan
                            )
                        }
                    }
                )
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .animateContentSize()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Status feedback banner
                statusBanner?.let { (ok, msg) ->
                    val tone = if (ok) ext.success else ext.danger
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = tone.copy(alpha = if (ext.isDark) 0.14f else 0.10f),
                        border = BorderStroke(0.9.dp, tone.copy(alpha = 0.42f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(12.dp)
                        ) {
                            if (testing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = ext.accentCyan
                                )
                            } else {
                                Icon(
                                    imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = tone,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                // 1. Hero Phone QR Setup Card (Responsive: side-by-side on TV/wide, stacked on phone portrait)
                HudGlassSurface(
                    cornerRadius = 16.dp,
                    highlighted = true,
                    elevated = true,
                    showReticles = true,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val qrInt = remember { MutableInteractionSource() }
                    if (isWide) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp)
                        ) {
                            HudIconBadge(icon = Icons.Rounded.QrCode2, tint = ext.accentCyan)
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_qr_card_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_qr_card_desc),
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Button(
                                onClick = onScanQr,
                                interactionSource = qrInt,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 11.dp),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .focusRequester(firstFocus)
                                    .pressScale(qrInt, 0.95f)
                                    .tvFocusHighlight(12)
                            ) {
                                Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_qr_btn),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    } else {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                HudIconBadge(icon = Icons.Rounded.QrCode2, tint = ext.accentCyan)
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_qr_card_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Text(
                                text = stringResource(DesignR.string.opt_ai_qr_card_desc),
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = onScanQr,
                                interactionSource = qrInt,
                                contentPadding = compactBtnPadding,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(firstFocus)
                                    .pressScale(qrInt, 0.96f)
                                    .tvFocusHighlight(12)
                            ) {
                                Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_qr_btn),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // 2. Endpoint Presets (FlowRow so all presets including Gemini are visible without right-edge clipping)
                HudGlassSurface(cornerRadius = 16.dp, modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = stringResource(DesignR.string.opt_ai_presets_title),
                            style = MaterialTheme.typography.labelLarge,
                            color = ext.accentCyan,
                            fontWeight = FontWeight.SemiBold
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            AI_PROVIDER_PRESETS.forEach { preset ->
                                val selected = baseUrl.startsWith(preset.baseUrl, ignoreCase = true) ||
                                    (preset.id == "gemini" && baseUrl.contains("generativelanguage.googleapis.com", ignoreCase = true)) ||
                                    (preset.id == "ollama" && baseUrl.contains(":11434"))
                                HudFilterPill(
                                    label = preset.label,
                                    selected = selected,
                                    onClick = { onSelectPreset(preset) },
                                    leadingIcon = Icons.Rounded.AutoAwesome,
                                )
                            }
                        }

                        HorizontalDivider(thickness = 0.5.dp, color = ext.cardBorder)

                        Text(
                            text = stringResource(DesignR.string.opt_ai_endpoint_section),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )

                        OutlinedTextField(
                            value = baseUrl,
                            onValueChange = onBaseUrlChange,
                            label = {
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_base_url_label),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            placeholder = {
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_base_url_hint),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .tvDpadEscapeField()
                        )

                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = onApiKeyChange,
                            label = {
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_api_key_label),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            placeholder = {
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_api_key_hint),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            visualTransformation = if (showKeyPlain) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(
                                    onClick = { showKeyPlain = !showKeyPlain },
                                    modifier = Modifier.tvFocusHighlight(18)
                                ) {
                                    Icon(
                                        imageVector = if (showKeyPlain) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = null
                                    )
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .tvDpadEscapeField()
                        )

                        OutlinedTextField(
                            value = modelName,
                            onValueChange = onModelChange,
                            label = {
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_model_label),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            placeholder = {
                                Text(
                                    text = stringResource(DesignR.string.opt_ai_model_hint),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .tvDpadEscapeField()
                        )

                        val hasAnyInput = baseUrl.isNotBlank() || apiKey.isNotBlank() || modelName.isNotBlank()
                        if (isWide) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                val saveInt = remember { MutableInteractionSource() }
                                Button(
                                    onClick = onSave,
                                    enabled = !testing,
                                    interactionSource = saveInt,
                                    contentPadding = compactBtnPadding,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .pressScale(saveInt, 0.95f)
                                        .tvFocusHighlight(12)
                                ) {
                                    Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        text = stringResource(DesignR.string.opt_ai_btn_save),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                val testInt = remember { MutableInteractionSource() }
                                FilledTonalButton(
                                    onClick = onTest,
                                    enabled = !testing,
                                    interactionSource = testInt,
                                    contentPadding = compactBtnPadding,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .pressScale(testInt, 0.95f)
                                        .tvFocusHighlight(12)
                                ) {
                                    Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        text = stringResource(DesignR.string.opt_ai_btn_test),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                if (hasAnyInput) {
                                    val clrInt = remember { MutableInteractionSource() }
                                    OutlinedButton(
                                        onClick = onClear,
                                        enabled = !testing,
                                        interactionSource = clrInt,
                                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 11.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .pressScale(clrInt, 0.95f)
                                            .tvFocusHighlight(12)
                                    ) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = stringResource(DesignR.string.opt_ai_btn_clear),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        } else {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    val saveInt = remember { MutableInteractionSource() }
                                    Button(
                                        onClick = onSave,
                                        enabled = !testing,
                                        interactionSource = saveInt,
                                        contentPadding = compactBtnPadding,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .pressScale(saveInt, 0.95f)
                                            .tvFocusHighlight(12)
                                    ) {
                                        Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            text = stringResource(DesignR.string.opt_ai_btn_save),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    val testInt = remember { MutableInteractionSource() }
                                    FilledTonalButton(
                                        onClick = onTest,
                                        enabled = !testing,
                                        interactionSource = testInt,
                                        contentPadding = compactBtnPadding,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .pressScale(testInt, 0.95f)
                                            .tvFocusHighlight(12)
                                    ) {
                                        Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            text = stringResource(DesignR.string.opt_ai_btn_test),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                if (hasAnyInput) {
                                    val clrInt = remember { MutableInteractionSource() }
                                    OutlinedButton(
                                        onClick = onClear,
                                        enabled = !testing,
                                        interactionSource = clrInt,
                                        contentPadding = compactBtnPadding,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .pressScale(clrInt, 0.96f)
                                            .tvFocusHighlight(12)
                                    ) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            text = stringResource(DesignR.string.opt_ai_btn_clear),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. Anti-Deadlock Routing Strategy
                HudPreferenceGroup(title = stringResource(DesignR.string.opt_ai_route_title)) {
                    val options = listOf(
                        Triple(
                            AiConfig.ROUTE_AUTO,
                            stringResource(DesignR.string.opt_ai_route_auto),
                            stringResource(DesignR.string.opt_ai_route_auto_desc)
                        ),
                        Triple(
                            AiConfig.ROUTE_DIRECT,
                            stringResource(DesignR.string.opt_ai_route_direct),
                            stringResource(DesignR.string.opt_ai_route_direct_desc)
                        ),
                        Triple(
                            AiConfig.ROUTE_PROXY,
                            stringResource(DesignR.string.opt_ai_route_proxy),
                            stringResource(DesignR.string.opt_ai_route_proxy_desc)
                        ),
                    )
                    options.forEachIndexed { idx, (key, title, desc) ->
                        val active = routeMode == key
                        HudPreferenceRow(
                            icon = when (key) {
                                AiConfig.ROUTE_DIRECT -> Icons.Rounded.SettingsEthernet
                                AiConfig.ROUTE_PROXY -> Icons.Rounded.VpnLock
                                else -> Icons.AutoMirrored.Rounded.AltRoute
                            },
                            title = title,
                            subtitle = desc,
                            showDivider = idx < options.lastIndex,
                            onClick = { onRouteModeChange(key) },
                            trailing = {
                                RadioButton(selected = active, onClick = null)
                            }
                        )
                    }
                }

                // 4. Autonomous Tool Calling & Privacy Sanitization Switches
                HudGlassSurface(cornerRadius = 14.dp, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HudPreferenceRow(
                            icon = Icons.Rounded.TravelExplore,
                            title = stringResource(DesignR.string.opt_ai_tools_title),
                            subtitle = stringResource(DesignR.string.opt_ai_tools_desc),
                            showDivider = true,
                            onClick = { onEnableToolsChange(!enableTools) },
                            trailing = {
                                Switch(checked = enableTools, onCheckedChange = null)
                            }
                        )
                        HudPreferenceRow(
                            icon = Icons.Rounded.Shield,
                            title = stringResource(DesignR.string.opt_ai_privacy_title),
                            subtitle = stringResource(DesignR.string.opt_ai_privacy_desc),
                            showDivider = false,
                            onClick = { onSanitizeChange(!sanitizeStrict) },
                            trailing = {
                                Switch(checked = sanitizeStrict, onCheckedChange = null)
                            }
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))
            }
        }
    }
}
