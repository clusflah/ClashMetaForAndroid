package com.github.kr328.clash.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.theme.*

@Composable
fun formatTriStateBoolSummary(value: Boolean?): String {
    return when (value) {
        null -> stringResource(DesignR.string.dont_modify)
        true -> stringResource(DesignR.string.enabled)
        false -> stringResource(DesignR.string.disabled)
    }
}

@Composable
fun formatPortSummary(value: Int?): String {
    return when {
        value == null -> stringResource(DesignR.string.dont_modify)
        value <= 0 -> stringResource(DesignR.string.disabled)
        else -> value.toString()
    }
}

@Composable
fun formatNullableStringSummary(value: String?, emptyLabelRes: Int): String {
    return when {
        value == null -> stringResource(DesignR.string.dont_modify)
        value.isEmpty() -> stringResource(emptyLabelRes)
        else -> value
    }
}

@Composable
fun formatStringListSummary(value: List<String>?): String {
    return when {
        value == null -> stringResource(DesignR.string.dont_modify)
        value.isEmpty() -> stringResource(DesignR.string.empty)
        else -> {
            val countStr = stringResource(DesignR.string.format_elements, value.size)
            val preview = value.take(2).joinToString(", ")
            if (value.size > 2) "$countStr · $preview…" else "$countStr · $preview"
        }
    }
}

@Composable
fun formatStringMapSummary(value: Map<String, String>?): String {
    return when {
        value == null -> stringResource(DesignR.string.dont_modify)
        value.isEmpty() -> stringResource(DesignR.string.empty)
        else -> {
            val countStr = stringResource(DesignR.string.format_elements, value.size)
            val preview = value.entries.take(2).joinToString(", ") { "${it.key}=${it.value}" }
            if (value.size > 2) "$countStr · $preview…" else "$countStr · $preview"
        }
    }
}

@Composable
fun <T> HudOverrideChoiceDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent

    HudComposeDialog(onDismissRequest = onDismiss, accentColor = accent) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                options.forEach { (optVal, label) ->
                    val isSelected = optVal == selected
                    val rowShape = RoundedCornerShape(11.dp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(rowShape)
                            .background(
                                if (isSelected) accent.copy(alpha = if (ext.isDark) 0.16f else 0.11f)
                                else ext.recessedSurface.copy(alpha = 0.80f)
                            )
                            .border(
                                0.9.dp,
                                if (isSelected) accent.copy(alpha = 0.58f) else ext.cardBorder,
                                rowShape
                            )
                            .tvFocusHighlight(11)
                            .bouncyClickable(pressedScale = 0.98f) {
                                onSelect(optVal)
                                onDismiss()
                            }
                            .padding(horizontal = 12.dp, vertical = 9.dp)
                    ) {
                        RadioButton(selected = isSelected, onClick = null)
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.cancel),
                    onClick = onDismiss
                )
            }
        }
    }
}

@Composable
fun HudOverrideNullableTextDialog(
    title: String,
    initialValue: String?,
    placeholder: String,
    isPort: Boolean = false,
    onConfirm: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent
    var draft by remember(initialValue) { mutableStateOf(initialValue ?: "") }
    var invalidPort by remember { mutableStateOf(false) }

    HudComposeDialog(onDismissRequest = onDismiss, accentColor = accent) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )

            OutlinedTextField(
                value = draft,
                onValueChange = {
                    draft = it
                    invalidPort = false
                },
                placeholder = { Text(placeholder) },
                singleLine = true,
                isError = invalidPort,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (isPort) KeyboardType.Number else KeyboardType.Text
                ),
                textStyle = HudMonoTextStyle.copy(
                    fontSize = 13.5.sp,
                    color = MaterialTheme.colorScheme.onSurface
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .tvDpadEscapeField()
            )

            if (invalidPort) {
                Text(
                    text = "0 - 65535",
                    style = MaterialTheme.typography.labelSmall,
                    color = ext.danger
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.dont_modify),
                    icon = Icons.Rounded.RestartAlt,
                    tint = ext.warning,
                    onClick = {
                        onConfirm(null)
                        onDismiss()
                    }
                )
                Spacer(Modifier.weight(1f))
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.cancel),
                    onClick = onDismiss
                )
                HudModalPrimaryButton(
                    text = stringResource(DesignR.string.ok),
                    accentColor = accent,
                    onClick = {
                        val trimmed = draft.trim()
                        if (isPort && trimmed.isNotEmpty()) {
                            val p = trimmed.toIntOrNull()
                            if (p == null || p !in 0..65535) {
                                invalidPort = true
                                return@HudModalPrimaryButton
                            }
                        }
                        onConfirm(trimmed)
                        onDismiss()
                    }
                )
            }
        }
    }
}

@Composable
fun HudOverrideStringListDialog(
    title: String,
    initialList: List<String>?,
    itemHint: String = "",
    onConfirm: (List<String>?) -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent
    var items by remember(initialList) { mutableStateOf(initialList ?: emptyList()) }
    var newEntry by remember { mutableStateOf("") }

    HudComposeDialog(onDismissRequest = onDismiss, accentColor = accent) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = newEntry,
                    onValueChange = { newEntry = it },
                    placeholder = {
                        Text(itemHint.ifBlank { stringResource(DesignR.string._new) })
                    },
                    singleLine = true,
                    textStyle = HudMonoTextStyle.copy(
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    shape = RoundedCornerShape(11.dp),
                    modifier = Modifier
                        .weight(1f)
                        .tvDpadEscapeField()
                )
                HudModalPrimaryButton(
                    text = stringResource(DesignR.string._new),
                    icon = Icons.Rounded.Add,
                    accentColor = accent,
                    onClick = {
                        val v = newEntry.trim()
                        if (v.isNotEmpty()) {
                            items = items + v
                            newEntry = ""
                        }
                    }
                )
            }

            if (items.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(72.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(ext.recessedSurface.copy(alpha = 0.7f))
                ) {
                    Text(
                        text = stringResource(DesignR.string.empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                ) {
                    itemsIndexed(items) { idx, item ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(9.dp))
                                .background(ext.recessedSurface)
                                .border(0.8.dp, ext.cardBorder, RoundedCornerShape(9.dp))
                                .padding(start = 11.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                        ) {
                            Text(
                                text = item,
                                style = HudMonoTextStyle.copy(fontSize = 12.sp),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = {
                                    items = items.filterIndexed { i, _ -> i != idx }
                                },
                                modifier = Modifier
                                    .size(30.dp)
                                    .tvFocusHighlight(15)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    tint = ext.danger,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.dont_modify),
                    icon = Icons.Rounded.RestartAlt,
                    tint = ext.warning,
                    onClick = {
                        onConfirm(null)
                        onDismiss()
                    }
                )
                Spacer(Modifier.weight(1f))
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.cancel),
                    onClick = onDismiss
                )
                HudModalPrimaryButton(
                    text = stringResource(DesignR.string.save),
                    accentColor = accent,
                    onClick = {
                        val pending = newEntry.trim()
                        val finalItems = if (pending.isNotEmpty()) items + pending else items
                        onConfirm(finalItems)
                        onDismiss()
                    }
                )
            }
        }
    }
}

@Composable
fun HudOverrideStringMapDialog(
    title: String,
    initialMap: Map<String, String>?,
    onConfirm: (Map<String, String>?) -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent
    var mapItems by remember(initialMap) {
        mutableStateOf<List<Pair<String, String>>>(
            initialMap?.entries?.map { entry -> entry.key to entry.value } ?: emptyList()
        )
    }
    var keyDraft by remember { mutableStateOf("") }
    var valDraft by remember { mutableStateOf("") }

    HudComposeDialog(onDismissRequest = onDismiss, accentColor = accent) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = keyDraft,
                    onValueChange = { keyDraft = it },
                    placeholder = { Text(stringResource(DesignR.string.key)) },
                    singleLine = true,
                    textStyle = HudMonoTextStyle.copy(
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .tvDpadEscapeField()
                )
                OutlinedTextField(
                    value = valDraft,
                    onValueChange = { valDraft = it },
                    placeholder = { Text(stringResource(DesignR.string.value)) },
                    singleLine = true,
                    textStyle = HudMonoTextStyle.copy(
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .tvDpadEscapeField()
                )
                HudModalPrimaryButton(
                    text = "+",
                    accentColor = accent,
                    onClick = {
                        val k = keyDraft.trim()
                        val v = valDraft.trim()
                        if (k.isNotEmpty() && v.isNotEmpty()) {
                            mapItems = mapItems.filterNot { it.first == k } + (k to v)
                            keyDraft = ""
                            valDraft = ""
                        }
                    }
                )
            }

            if (mapItems.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(72.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(ext.recessedSurface.copy(alpha = 0.7f))
                ) {
                    Text(
                        text = stringResource(DesignR.string.empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                ) {
                    itemsIndexed(mapItems) { idx, pair ->
                        val k = pair.first
                        val v = pair.second
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(9.dp))
                                .background(ext.recessedSurface)
                                .border(0.8.dp, ext.cardBorder, RoundedCornerShape(9.dp))
                                .padding(start = 11.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = k,
                                    style = HudMonoTextStyle.copy(fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold),
                                    color = accent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = v,
                                    style = HudMonoTextStyle.copy(fontSize = 11.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(
                                onClick = {
                                    mapItems = mapItems.filterIndexed { i, _ -> i != idx }
                                },
                                modifier = Modifier
                                    .size(30.dp)
                                    .tvFocusHighlight(15)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    tint = ext.danger,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.dont_modify),
                    icon = Icons.Rounded.RestartAlt,
                    tint = ext.warning,
                    onClick = {
                        onConfirm(null)
                        onDismiss()
                    }
                )
                Spacer(Modifier.weight(1f))
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.cancel),
                    onClick = onDismiss
                )
                HudModalPrimaryButton(
                    text = stringResource(DesignR.string.save),
                    accentColor = accent,
                    onClick = {
                        val k = keyDraft.trim()
                        val v = valDraft.trim()
                        val merged = if (k.isNotEmpty() && v.isNotEmpty()) {
                            mapItems.filterNot { it.first == k } + (k to v)
                        } else {
                            mapItems
                        }
                        onConfirm(merged.toMap())
                        onDismiss()
                    }
                )
            }
        }
    }
}

@Composable
fun HudOverrideResetConfirmDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    HudComposeDialog(onDismissRequest = onDismiss, accentColor = ext.danger) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(DesignR.string.reset_override_settings),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(DesignR.string.reset_override_settings_message),
                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.cancel),
                    onClick = onDismiss
                )
                HudModalPrimaryButton(
                    text = stringResource(DesignR.string.ok),
                    accentColor = ext.danger,
                    onClick = {
                        onConfirm()
                        onDismiss()
                    }
                )
            }
        }
    }
}
