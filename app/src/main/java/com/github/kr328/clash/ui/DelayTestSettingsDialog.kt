package com.github.kr328.clash.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.ui.theme.*

data class DelayTestUrlPreset(
    val label: String,
    val url: String,
)

val DELAY_TEST_URL_PRESETS: List<DelayTestUrlPreset> = listOf(
    DelayTestUrlPreset("Google 204 (Default)", "https://www.gstatic.com/generate_204"),
    DelayTestUrlPreset("Cloudflare 204", "https://cp.cloudflare.com/generate_204"),
    DelayTestUrlPreset("Google Main", "https://www.google.com/generate_204"),
    DelayTestUrlPreset("Microsoft Connect", "http://www.msftconnecttest.com/connecttest.txt"),
    DelayTestUrlPreset("Apple Captive", "https://captive.apple.com/hotspot-detect.html"),
)

fun isValidDelayTestUrl(raw: String): Boolean {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return false
    val hostPart = trimmed.substringAfter("://").substringBefore("/")
    return hostPart.isNotBlank() && !hostPart.contains(' ')
}

@Composable
fun delayTestModeLabel(mode: String): String = when (mode) {
    ServiceStore.DELAY_TEST_MODE_UNIFIED -> stringResource(DesignR.string.opt_delay_mode_unified)
    ServiceStore.DELAY_TEST_MODE_TCP -> stringResource(DesignR.string.opt_delay_mode_tcp)
    else -> stringResource(DesignR.string.opt_delay_mode_http)
}

@Composable
fun delayTestModeShortLabel(mode: String): String = when (mode) {
    ServiceStore.DELAY_TEST_MODE_UNIFIED -> stringResource(DesignR.string.opt_delay_mode_short_unified)
    ServiceStore.DELAY_TEST_MODE_TCP -> stringResource(DesignR.string.opt_delay_mode_short_tcp)
    else -> stringResource(DesignR.string.opt_delay_mode_short_http)
}

@Composable
private fun DelayModeOptionItem(
    selected: Boolean,
    title: String,
    description: String,
    badge: String,
    onClick: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val shape = RoundedCornerShape(12.dp)
    val bg = if (selected) {
        ext.accentCyan.copy(alpha = if (ext.isDark) 0.14f else 0.10f)
    } else {
        ext.recessedSurface.copy(alpha = if (ext.isDark) 0.72f else 0.65f)
    }
    val border = if (selected) {
        ext.accentCyan.copy(alpha = 0.55f)
    } else {
        ext.cardBorder
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .tvFocusHighlight(12)
            .bouncyClickable(pressedScale = 0.98f, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Icon(
            imageVector = if (selected) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (selected) {
                if (ext.isDark) ext.accentCyan else MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outline
            },
            modifier = Modifier.size(19.dp)
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier.weight(1f)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                HudTechBadge(
                    text = badge,
                    accent = if (selected) ext.accentCyan else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun DelayTestModeHudDialog(
    selectedMode: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current

    HudComposeDialog(onDismissRequest = onDismiss) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                HudIconBadge(icon = Icons.Rounded.Speed, tint = ext.accentCyan)
                Text(
                    text = stringResource(DesignR.string.opt_delay_mode_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            DelayModeOptionItem(
                selected = selectedMode == ServiceStore.DELAY_TEST_MODE_HTTP,
                title = stringResource(DesignR.string.opt_delay_mode_http),
                description = stringResource(DesignR.string.opt_delay_mode_http_desc),
                badge = "HTTP",
                onClick = { onSelect(ServiceStore.DELAY_TEST_MODE_HTTP) }
            )
            DelayModeOptionItem(
                selected = selectedMode == ServiceStore.DELAY_TEST_MODE_UNIFIED,
                title = stringResource(DesignR.string.opt_delay_mode_unified),
                description = stringResource(DesignR.string.opt_delay_mode_unified_desc),
                badge = "UNIFIED",
                onClick = { onSelect(ServiceStore.DELAY_TEST_MODE_UNIFIED) }
            )
            DelayModeOptionItem(
                selected = selectedMode == ServiceStore.DELAY_TEST_MODE_TCP,
                title = stringResource(DesignR.string.opt_delay_mode_tcp),
                description = stringResource(DesignR.string.opt_delay_mode_tcp_desc),
                badge = "TCP",
                onClick = { onSelect(ServiceStore.DELAY_TEST_MODE_TCP) }
            )

            HudModalSecondaryButton(
                text = stringResource(DesignR.string.cancel),
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
fun DelayTestUrlHudDialog(
    initialUrl: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    var urlInput by remember(initialUrl) { mutableStateOf(initialUrl) }
    var invalidError by remember { mutableStateOf(false) }

    HudComposeDialog(onDismissRequest = onDismiss) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                HudIconBadge(icon = Icons.Rounded.Link, tint = ext.accentCyan)
                Text(
                    text = stringResource(DesignR.string.opt_delay_url_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Text(
                text = stringResource(DesignR.string.opt_delay_url_presets),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = ext.accentCyan
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DELAY_TEST_URL_PRESETS.forEach { preset ->
                    val isSelected = urlInput.trim() == preset.url
                    val shape = RoundedCornerShape(10.dp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(
                                if (isSelected) ext.accentCyan.copy(alpha = if (ext.isDark) 0.14f else 0.10f)
                                else ext.recessedSurface.copy(alpha = if (ext.isDark) 0.72f else 0.65f)
                            )
                            .border(
                                width = if (isSelected) 1.dp else 0.7.dp,
                                color = if (isSelected) ext.accentCyan.copy(alpha = 0.55f) else ext.cardBorder,
                                shape = shape
                            )
                            .tvFocusHighlight(10)
                            .bouncyClickable(pressedScale = 0.98f) {
                                urlInput = preset.url
                                invalidError = false
                            }
                            .padding(horizontal = 11.dp, vertical = 8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = preset.label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = preset.url,
                                style = HudMonoTextStyle.copy(fontSize = 10.5.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = if (ext.isDark) ext.accentCyan else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = urlInput,
                onValueChange = {
                    urlInput = it
                    invalidError = false
                },
                label = { Text(stringResource(DesignR.string.opt_delay_url_custom_label)) },
                singleLine = true,
                isError = invalidError,
                supportingText = if (invalidError) {
                    { Text(stringResource(DesignR.string.opt_delay_url_invalid)) }
                } else null,
                textStyle = HudMonoTextStyle.copy(fontSize = 12.sp),
                modifier = Modifier
                    .fillMaxWidth()
                    .tvDpadEscapeField()
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.opt_delay_url_reset),
                    onClick = {
                        urlInput = ServiceStore.DEFAULT_DELAY_TEST_URL
                        invalidError = false
                    },
                    modifier = Modifier.weight(1f)
                )
                HudModalPrimaryButton(
                    text = stringResource(DesignR.string.ok),
                    icon = Icons.Rounded.Check,
                    onClick = {
                        val trimmed = urlInput.trim()
                        if (!isValidDelayTestUrl(trimmed)) {
                            invalidError = true
                        } else {
                            onConfirm(trimmed)
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
fun DelayTestCombinedHudDialog(
    initialMode: String,
    initialUrl: String,
    onSave: (mode: String, url: String, runTestNow: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    var mode by remember(initialMode) { mutableStateOf(initialMode) }
    var urlInput by remember(initialUrl) { mutableStateOf(initialUrl) }
    var invalidError by remember { mutableStateOf(false) }

    HudComposeDialog(onDismissRequest = onDismiss) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                HudIconBadge(icon = Icons.Rounded.Speed, tint = ext.accentCyan)
                Text(
                    text = stringResource(DesignR.string.opt_delay_config_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            // 1. Test method
            Text(
                text = stringResource(DesignR.string.opt_delay_mode_title),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = ext.accentCyan
            )
            DelayModeOptionItem(
                selected = mode == ServiceStore.DELAY_TEST_MODE_HTTP,
                title = stringResource(DesignR.string.opt_delay_mode_http),
                description = stringResource(DesignR.string.opt_delay_mode_http_desc),
                badge = "HTTP",
                onClick = { mode = ServiceStore.DELAY_TEST_MODE_HTTP }
            )
            DelayModeOptionItem(
                selected = mode == ServiceStore.DELAY_TEST_MODE_UNIFIED,
                title = stringResource(DesignR.string.opt_delay_mode_unified),
                description = stringResource(DesignR.string.opt_delay_mode_unified_desc),
                badge = "UNIFIED",
                onClick = { mode = ServiceStore.DELAY_TEST_MODE_UNIFIED }
            )
            DelayModeOptionItem(
                selected = mode == ServiceStore.DELAY_TEST_MODE_TCP,
                title = stringResource(DesignR.string.opt_delay_mode_tcp),
                description = stringResource(DesignR.string.opt_delay_mode_tcp_desc),
                badge = "TCP",
                onClick = { mode = ServiceStore.DELAY_TEST_MODE_TCP }
            )

            HorizontalDivider(thickness = 0.6.dp, color = ext.cardBorder)

            // 2. Test URL
            Text(
                text = stringResource(DesignR.string.opt_delay_url_title),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = ext.accentCyan
            )

            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                DELAY_TEST_URL_PRESETS.forEach { preset ->
                    val isSelected = urlInput.trim() == preset.url
                    val shape = RoundedCornerShape(9.dp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(
                                if (isSelected) ext.accentCyan.copy(alpha = if (ext.isDark) 0.14f else 0.10f)
                                else ext.recessedSurface.copy(alpha = if (ext.isDark) 0.72f else 0.65f)
                            )
                            .border(
                                width = if (isSelected) 1.dp else 0.7.dp,
                                color = if (isSelected) ext.accentCyan.copy(alpha = 0.55f) else ext.cardBorder,
                                shape = shape
                            )
                            .tvFocusHighlight(9)
                            .bouncyClickable(pressedScale = 0.98f) {
                                urlInput = preset.url
                                invalidError = false
                            }
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = preset.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = preset.url,
                                style = HudMonoTextStyle.copy(fontSize = 10.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = if (ext.isDark) ext.accentCyan else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = urlInput,
                onValueChange = {
                    urlInput = it
                    invalidError = false
                },
                label = { Text(stringResource(DesignR.string.opt_delay_url_custom_label)) },
                singleLine = true,
                isError = invalidError,
                supportingText = if (invalidError) {
                    { Text(stringResource(DesignR.string.opt_delay_url_invalid)) }
                } else null,
                textStyle = HudMonoTextStyle.copy(fontSize = 12.sp),
                modifier = Modifier
                    .fillMaxWidth()
                    .tvDpadEscapeField()
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.ok),
                    onClick = {
                        val trimmed = urlInput.trim()
                        if (!isValidDelayTestUrl(trimmed)) {
                            invalidError = true
                        } else {
                            onSave(mode, trimmed, false)
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
                HudModalPrimaryButton(
                    text = stringResource(DesignR.string.opt_delay_save_and_test),
                    icon = Icons.Rounded.Speed,
                    onClick = {
                        val trimmed = urlInput.trim()
                        if (!isValidDelayTestUrl(trimmed)) {
                            invalidError = true
                        } else {
                            onSave(mode, trimmed, true)
                        }
                    },
                    modifier = Modifier.weight(1.25f)
                )
            }
        }
    }
}
