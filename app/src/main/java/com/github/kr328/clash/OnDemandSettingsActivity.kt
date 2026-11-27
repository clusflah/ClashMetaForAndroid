package com.github.kr328.clash

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.CmfaTheme
import com.github.kr328.clash.ui.theme.LocalCmfaColors
import com.github.kr328.clash.ui.theme.cmfaCardBorder
import com.github.kr328.clash.ui.theme.pressScale
import com.github.kr328.clash.ui.theme.tvFocusHighlight
import com.github.kr328.clash.ui.theme.tvTopBarDownTarget
import com.github.kr328.clash.util.OnDemandMonitor

class OnDemandSettingsActivity : BaseComposeActivity() {

    private lateinit var srvStore: ServiceStore
    private var enabled by mutableStateOf(false)
    private var action by mutableStateOf("direct")
    private var ssids by mutableStateOf<List<String>>(emptyList())
    private var inputSsid by mutableStateOf("")
    private var detectedSsid by mutableStateOf<String?>(null)

    private val locationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            detectAndPopulateCurrentWifi()
        } else {
            Toast.makeText(
                this,
                DesignR.string.opt_od_perm_hint,
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        srvStore = ServiceStore(this)
        enabled = srvStore.onDemandEnabled
        action = srvStore.onDemandAction
        ssids = srvStore.onDemandTrustedSsids.sorted()
        detectedSsid = OnDemandMonitor.readCurrentWifiSsid(this)

        setContent {
            CmfaTheme {
                OnDemandScreen(
                    enabled = enabled,
                    action = action,
                    ssids = ssids,
                    inputSsid = inputSsid,
                    detectedSsid = detectedSsid,
                    onBack = { finish() },
                    onToggleEnabled = { v ->
                        enabled = v
                        srvStore.onDemandEnabled = v
                        if (v) OnDemandMonitor.evaluateCurrent(this)
                    },
                    onSelectAction = { act ->
                        action = act
                        srvStore.onDemandAction = act
                    },
                    onInputChange = { inputSsid = it },
                    onAddSsid = { name ->
                        val cleaned = name.trim()
                        if (cleaned.isNotEmpty() && cleaned !in ssids) {
                            val next = (ssids + cleaned).sorted()
                            ssids = next
                            srvStore.onDemandTrustedSsids = next.toSet()
                            inputSsid = ""
                            OnDemandMonitor.evaluateCurrent(this)
                        }
                    },
                    onRemoveSsid = { name ->
                        val next = ssids.filterNot { it == name }
                        ssids = next
                        srvStore.onDemandTrustedSsids = next.toSet()
                        OnDemandMonitor.evaluateCurrent(this)
                    },
                    onDetectWifi = {
                        if (ContextCompat.checkSelfPermission(
                                this,
                                Manifest.permission.ACCESS_FINE_LOCATION
                            ) != PackageManager.PERMISSION_GRANTED
                        ) {
                            locationPermLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                        } else {
                            detectAndPopulateCurrentWifi()
                        }
                    }
                )
            }
        }
    }

    private fun detectAndPopulateCurrentWifi() {
        val current = OnDemandMonitor.readCurrentWifiSsid(this)
        detectedSsid = current
        if (current != null) {
            if (current !in ssids) {
                val next = (ssids + current).sorted()
                ssids = next
                srvStore.onDemandTrustedSsids = next.toSet()
                Toast.makeText(
                    this,
                    getString(DesignR.string.opt_od_added_toast, current),
                    Toast.LENGTH_SHORT
                ).show()
                OnDemandMonitor.evaluateCurrent(this)
            } else {
                Toast.makeText(
                    this,
                    getString(DesignR.string.opt_od_exists_toast, current),
                    Toast.LENGTH_SHORT
                ).show()
            }
        } else {
            Toast.makeText(
                this,
                DesignR.string.opt_od_not_detected,
                Toast.LENGTH_LONG
            ).show()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OnDemandScreen(
    enabled: Boolean,
    action: String,
    ssids: List<String>,
    inputSsid: String,
    detectedSsid: String?,
    onBack: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectAction: (String) -> Unit,
    onInputChange: (String) -> Unit,
    onAddSsid: (String) -> Unit,
    onRemoveSsid: (String) -> Unit,
    onDetectWifi: () -> Unit,
) {
    val extColors = LocalCmfaColors.current
    val firstContentFocus = remember { FocusRequester() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                modifier = Modifier.tvTopBarDownTarget(target = firstContentFocus),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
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
                        text = stringResource(DesignR.string.opt_on_demand),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Master toggle card
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (extColors.isDark) 0.55f else 0.78f)
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = stringResource(DesignR.string.opt_od_enable_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = stringResource(DesignR.string.opt_od_enable_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.82f)
                        )
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = onToggleEnabled,
                        modifier = Modifier
                            .focusRequester(firstContentFocus)
                            .tvFocusHighlight(16)
                    )
                }
            }

            // Action selection card
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = extColors.cardSurface),
                border = cmfaCardBorder(),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(DesignR.string.opt_od_action_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val dirInt = remember { MutableInteractionSource() }
                        FilterChip(
                            selected = action == "direct",
                            onClick = { onSelectAction("direct") },
                            interactionSource = dirInt,
                            label = {
                                Text(
                                    text = stringResource(DesignR.string.opt_od_action_direct),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .pressScale(dirInt, 0.95f)
                        )
                        val pauseInt = remember { MutableInteractionSource() }
                        FilterChip(
                            selected = action == "pause",
                            onClick = { onSelectAction("pause") },
                            interactionSource = pauseInt,
                            label = {
                                Text(
                                    text = stringResource(DesignR.string.opt_od_action_pause),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .pressScale(pauseInt, 0.95f)
                        )
                    }
                }
            }

            // Trusted Wi-Fi list card
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = extColors.cardSurface),
                border = cmfaCardBorder(),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = stringResource(DesignR.string.opt_od_list_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    val detectInt = remember { MutableInteractionSource() }
                    FilledTonalButton(
                        onClick = onDetectWifi,
                        interactionSource = detectInt,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .pressScale(detectInt, 0.96f)
                    ) {
                        Icon(
                            Icons.Rounded.WifiFind,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = detectedSsid?.let {
                                stringResource(DesignR.string.opt_od_add_detected, it)
                            } ?: stringResource(DesignR.string.opt_od_add_current),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = inputSsid,
                            onValueChange = onInputChange,
                            label = { Text(stringResource(DesignR.string.opt_od_ssid_label)) },
                            placeholder = { Text(stringResource(DesignR.string.opt_od_ssid_hint)) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        )
                        val addInt = remember { MutableInteractionSource() }
                        Button(
                            onClick = { onAddSsid(inputSsid) },
                            enabled = inputSsid.isNotBlank(),
                            interactionSource = addInt,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                            modifier = Modifier.pressScale(addInt, 0.94f)
                        ) {
                            Text(
                                text = stringResource(DesignR.string.opt_od_add_btn),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    if (ssids.isEmpty()) {
                        Text(
                            text = stringResource(DesignR.string.opt_od_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.animateContentSize()
                        ) {
                            ssids.forEach { ssid ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(
                                                Icons.Rounded.Wifi,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Text(
                                                text = ssid,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        IconButton(onClick = { onRemoveSsid(ssid) }) {
                                            Icon(
                                                Icons.Rounded.DeleteOutline,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
