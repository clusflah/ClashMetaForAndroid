package com.github.kr328.clash

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.CmfaTheme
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
                "Location permission is required by Android to read Wi-Fi SSID automatically; you can still type SSID manually.",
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
                Toast.makeText(this, "Added Wi-Fi: $current", Toast.LENGTH_SHORT).show()
                OnDemandMonitor.evaluateCurrent(this)
            } else {
                Toast.makeText(this, "Already trusted: $current", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(this, "No active Wi-Fi SSID detected (ensure Wi-Fi & Location are ON)", Toast.LENGTH_LONG).show()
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
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                title = { Text("On-Demand / 按需连接", fontWeight = FontWeight.Bold) }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Enable Trusted Wi-Fi Automation", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("Automatically adjust proxy when entering/leaving trusted home or office Wi-Fi", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = enabled, onCheckedChange = onToggleEnabled)
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Action on Trusted Wi-Fi / 连入信任 Wi-Fi 时的动作", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = action == "direct",
                        onClick = { onSelectAction("direct") },
                        label = { Text("Switch to Direct / 切直连") }
                    )
                    FilterChip(
                        selected = action == "pause",
                        onClick = { onSelectAction("pause") },
                        label = { Text("Pause Proxy / 暂停代理") }
                    )
                }
            }

            HorizontalDivider()

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Trusted Wi-Fi SSIDs / 信任 Wi-Fi 列表", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                FilledTonalButton(onClick = onDetectWifi) {
                    Icon(Icons.Rounded.WifiFind, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(detectedSsid?.let { "Add $it" } ?: "Add Current Wi-Fi")
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = inputSsid,
                    onValueChange = onInputChange,
                    label = { Text("Wi-Fi SSID") },
                    placeholder = { Text("e.g. Home-5G or Corp-WiFi") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = { onAddSsid(inputSsid) },
                    enabled = inputSsid.isNotBlank()
                ) {
                    Text("Add")
                }
            }

            if (ssids.isEmpty()) {
                Text(
                    text = "No trusted Wi-Fi networks added yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                ssids.forEach { ssid ->
                    Card(
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Icon(Icons.Rounded.Wifi, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text(ssid, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            }
                            IconButton(onClick = { onRemoveSsid(ssid) }) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove")
                            }
                        }
                    }
                }
            }
        }
    }
}
