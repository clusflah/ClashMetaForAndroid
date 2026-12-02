package com.github.kr328.clash.ui

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.kr328.clash.ai.LanTvAdbClient
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun TvWirelessAdbGrantDialog(
    uiStore: UiStore,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent
    val scope = rememberCoroutineScope()

    var endpointInput by remember { mutableStateOf(uiStore.tvAdbLastEndpoint) }
    var enableAccessibility by remember { mutableStateOf(true) }
    var fixCaptivePortal by remember { mutableStateOf(false) }

    var scanning by remember { mutableStateOf(false) }
    var hasScannedOnce by remember { mutableStateOf(false) }
    var discoveredHosts by remember { mutableStateOf<List<String>>(emptyList()) }

    var granting by remember { mutableStateOf(false) }
    var progressStage by remember { mutableStateOf<LanTvAdbClient.ProgressStage?>(null) }
    var resultBanner by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    fun triggerLanScan() {
        if (scanning || granting) return
        scanning = true
        scope.launch {
            val found = runCatching {
                LanTvAdbClient.scanLanAdbHosts(context)
            }.getOrDefault(emptyList())
            discoveredHosts = found
            hasScannedOnce = true
            scanning = false
            if (found.isNotEmpty() && endpointInput.isBlank()) {
                endpointInput = found.first()
            }
        }
    }

    LaunchedEffect(Unit) {
        if (endpointInput.isBlank()) {
            triggerLanScan()
        }
    }

    fun triggerGrant() {
        if (granting) return
        val parsed = LanTvAdbClient.parseHostPort(endpointInput)
        if (parsed == null) {
            resultBanner = false to context.getString(DesignR.string.opt_tv_adb_err_invalid_ip)
            return
        }
        val normalizedEndpoint = "${parsed.first}:${parsed.second}"
        endpointInput = normalizedEndpoint
        uiStore.tvAdbLastEndpoint = normalizedEndpoint

        granting = true
        resultBanner = null
        progressStage = LanTvAdbClient.ProgressStage.CONNECTING

        scope.launch {
            val outcome = LanTvAdbClient.grantTvPrivileges(
                context = context,
                rawEndpoint = normalizedEndpoint,
                enableAccessibility = enableAccessibility,
                fixCaptivePortal = fixCaptivePortal,
                onProgress = { stage ->
                    scope.launch {
                        progressStage = stage
                    }
                },
            )
            granting = false
            progressStage = null

            outcome.fold(
                onSuccess = { summary ->
                    uiStore.tvAdbLastEndpoint = summary.endpoint
                    val extras = buildString {
                        if (summary.accessibilityEnabled) {
                            append(context.getString(DesignR.string.opt_tv_adb_result_extra_a11y))
                        }
                        if (summary.captivePortalFixed) {
                            append(context.getString(DesignR.string.opt_tv_adb_result_extra_portal))
                        }
                    }
                    val okText = context.getString(
                        DesignR.string.opt_tv_adb_result_ok_fmt,
                        summary.deviceModel,
                        summary.endpoint,
                        summary.grantedPermCount,
                        extras,
                    )
                    resultBanner = true to okText
                    Toast.makeText(context, DesignR.string.opt_priv_grant_ok, Toast.LENGTH_SHORT).show()
                },
                onFailure = { err ->
                    val errText = formatAdbError(context, err, normalizedEndpoint)
                    resultBanner = false to errText
                },
            )
        }
    }

    HudComposeDialog(
        onDismissRequest = { if (!granting) onDismiss() },
        accentColor = accent,
        dismissOnClickOutside = !granting,
        dismissOnBackPress = !granting,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            // Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudIconBadge(icon = Icons.Rounded.CastConnected, tint = accent)
                Text(
                    text = stringResource(DesignR.string.opt_tv_adb_dialog_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 430.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = stringResource(DesignR.string.opt_tv_adb_dialog_desc),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 17.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // IP Label + Scan LAN Action
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(DesignR.string.opt_tv_adb_ip_label),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    val chipShape = RoundedCornerShape(999.dp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier
                            .clip(chipShape)
                            .background(accent.copy(alpha = if (ext.isDark) 0.14f else 0.10f))
                            .border(0.8.dp, accent.copy(alpha = 0.45f), chipShape)
                            .bouncyClickable(pressedScale = 0.95f) { triggerLanScan() }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        if (scanning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.6.dp,
                                color = accent
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Radar,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        Text(
                            text = stringResource(DesignR.string.opt_tv_adb_scan_btn),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = accent
                        )
                    }
                }

                OutlinedTextField(
                    value = endpointInput,
                    onValueChange = { endpointInput = it },
                    enabled = !granting,
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = stringResource(DesignR.string.opt_tv_adb_ip_hint),
                            style = HudMonoTextStyle.copy(fontSize = 12.sp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    textStyle = HudMonoTextStyle.copy(fontSize = 13.5.sp),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                // Scan status / Discovered TV chips
                if (scanning) {
                    Text(
                        text = stringResource(DesignR.string.opt_tv_adb_scanning),
                        style = MaterialTheme.typography.labelSmall,
                        color = accent
                    )
                } else if (discoveredHosts.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(
                            text = stringResource(DesignR.string.opt_tv_adb_scan_found_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                        ) {
                            discoveredHosts.forEach { host ->
                                val selected = endpointInput.trim() == host
                                val pillShape = RoundedCornerShape(10.dp)
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    modifier = Modifier
                                        .clip(pillShape)
                                        .background(
                                            if (selected) accent.copy(alpha = if (ext.isDark) 0.20f else 0.14f)
                                            else ext.recessedSurface
                                        )
                                        .border(
                                            width = 0.9.dp,
                                            color = if (selected) accent else ext.cardBorder,
                                            shape = pillShape
                                        )
                                        .bouncyClickable(pressedScale = 0.96f) {
                                            if (!granting) endpointInput = host
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Tv,
                                        contentDescription = null,
                                        tint = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = host,
                                        style = HudMonoTextStyle.copy(
                                            fontSize = 11.5.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                        ),
                                        color = if (selected) accent else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                } else if (hasScannedOnce) {
                    Text(
                        text = stringResource(DesignR.string.opt_tv_adb_scan_empty),
                        style = MaterialTheme.typography.labelSmall.copy(lineHeight = 15.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Enhancements Toggle Rows
                AdbOptionCheckRow(
                    checked = enableAccessibility,
                    enabled = !granting,
                    label = stringResource(DesignR.string.opt_tv_adb_opt_a11y),
                    onToggle = { enableAccessibility = !enableAccessibility }
                )

                AdbOptionCheckRow(
                    checked = fixCaptivePortal,
                    enabled = !granting,
                    label = stringResource(DesignR.string.opt_tv_adb_opt_portal),
                    onToggle = { fixCaptivePortal = !fixCaptivePortal }
                )

                // Live Progress Banner
                progressStage?.let { stage ->
                    val waitingPrompt = stage == LanTvAdbClient.ProgressStage.WAITING_TV_AUTH
                    val tone = if (waitingPrompt) ext.warning else accent
                    val stageText = when (stage) {
                        LanTvAdbClient.ProgressStage.CONNECTING ->
                            stringResource(DesignR.string.opt_tv_adb_stage_connecting)
                        LanTvAdbClient.ProgressStage.WAITING_TV_AUTH ->
                            stringResource(DesignR.string.opt_tv_adb_stage_waiting_auth)
                        LanTvAdbClient.ProgressStage.GRANTING_PRIVILEGES ->
                            stringResource(DesignR.string.opt_tv_adb_stage_granting)
                        LanTvAdbClient.ProgressStage.VERIFYING ->
                            stringResource(DesignR.string.opt_tv_adb_stage_verifying)
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = tone.copy(alpha = if (ext.isDark) 0.16f else 0.11f),
                        border = BorderStroke(0.9.dp, tone.copy(alpha = 0.52f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(12.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(17.dp),
                                strokeWidth = 2.dp,
                                color = tone
                            )
                            Text(
                                text = stageText,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    fontWeight = if (waitingPrompt) FontWeight.SemiBold else FontWeight.Normal
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                // Result Banner (Success / Failure)
                resultBanner?.let { (ok, msg) ->
                    val tone = if (ok) ext.success else ext.danger
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = tone.copy(alpha = if (ext.isDark) 0.15f else 0.10f),
                        border = BorderStroke(0.9.dp, tone.copy(alpha = 0.48f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(12.dp)
                        ) {
                            Icon(
                                imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = tone,
                                modifier = Modifier
                                    .padding(top = 1.dp)
                                    .size(18.dp)
                            )
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 11.8.sp,
                                    lineHeight = 17.sp
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // Footer Buttons
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.close),
                    onClick = { if (!granting) onDismiss() },
                    modifier = Modifier.weight(0.85f)
                )
                HudModalPrimaryButton(
                    text = stringResource(
                        if (granting) DesignR.string.opt_tv_adb_btn_granting
                        else DesignR.string.opt_tv_adb_btn_grant
                    ),
                    icon = if (granting) null else Icons.Rounded.Bolt,
                    accentColor = accent,
                    onClick = ::triggerGrant,
                    modifier = Modifier.weight(1.35f)
                )
            }
        }
    }
}

@Composable
private fun AdbOptionCheckRow(
    checked: Boolean,
    enabled: Boolean,
    label: String,
    onToggle: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val shape = RoundedCornerShape(10.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(ext.recessedSurface.copy(alpha = if (ext.isDark) 0.72f else 0.65f))
            .border(0.8.dp, ext.cardBorder, shape)
            .bouncyClickable(pressedScale = 0.98f) {
                if (enabled) onToggle()
            }
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}

private fun formatAdbError(
    context: android.content.Context,
    err: Throwable,
    fallbackEndpoint: String,
): String {
    if (err is LanTvAdbClient.AdbGrantException) {
        val ep = err.endpoint.ifBlank { fallbackEndpoint }
        return when (err.kind) {
            LanTvAdbClient.FailureKind.INVALID_ENDPOINT ->
                context.getString(DesignR.string.opt_tv_adb_err_invalid_ip)
            LanTvAdbClient.FailureKind.CONNECTION_REFUSED ->
                context.getString(DesignR.string.opt_tv_adb_err_refused_fmt, ep)
            LanTvAdbClient.FailureKind.AUTH_PROMPT_TIMEOUT ->
                context.getString(DesignR.string.opt_tv_adb_err_auth_timeout_fmt, ep)
            LanTvAdbClient.FailureKind.AUTH_DENIED_OR_CLOSED ->
                context.getString(DesignR.string.opt_tv_adb_err_denied_fmt, ep)
            LanTvAdbClient.FailureKind.CONNECT_TIMEOUT ->
                context.getString(DesignR.string.opt_tv_adb_err_timeout_fmt, ep)
            LanTvAdbClient.FailureKind.CMFA_NOT_INSTALLED_ON_TV ->
                context.getString(
                    DesignR.string.opt_tv_adb_err_not_installed_fmt,
                    err.deviceModel.ifBlank { ep },
                )
            LanTvAdbClient.FailureKind.OTHER ->
                context.getString(DesignR.string.opt_tv_adb_err_other_fmt, ep, err.message ?: "Unknown")
        }
    }
    return context.getString(
        DesignR.string.opt_tv_adb_err_other_fmt,
        fallbackEndpoint,
        err.message ?: err.javaClass.simpleName,
    )
}
