package com.github.kr328.clash

import android.content.ClipboardManager
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.util.TvDeviceInfo
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.model.CustomNodeEntry
import com.github.kr328.clash.core.model.CustomTopology
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.core.model.ProxyChainEntry
import com.github.kr328.clash.core.model.SelectableNodeItem
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.HudDialogCard
import com.github.kr328.clash.ui.HudModalPrimaryButton
import com.github.kr328.clash.ui.HudModalSecondaryButton
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.CustomTopologyHelper
import com.github.kr328.clash.util.RemoteInputController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class AddNodeInputMode { URI, MANUAL, YAML }
private enum class PickerRole { FRONT, LANDING }

private val MANUAL_PROTOCOLS = listOf(
    "socks5" to "Socks5",
    "http" to "HTTP",
    "ss" to "Shadowsocks",
    "vless" to "VLESS",
    "vmess" to "VMess",
    "trojan" to "Trojan",
    "hysteria2" to "Hysteria2",
)

class NodeWorkshopActivity : BaseComposeActivity() {

    companion object {
        const val EXTRA_INITIAL_TAB = "initial_tab" // "chain" or "nodes"
        const val EXTRA_PREFILL_FRONT = "prefill_front"
        const val EXTRA_PREFILL_LANDING = "prefill_landing"
    }

    private var activeTab by mutableIntStateOf(0) // 0 = Chain Proxy, 1 = Single Nodes
    private var topology by mutableStateOf(CustomTopology())
    private var selectableNodes by mutableStateOf<List<SelectableNodeItem>>(emptyList())
    private var busy by mutableStateOf(false)

    // Chain builder state
    private var frontNodeName by mutableStateOf("")
    private var landingNodeName by mutableStateOf("")
    private var chainCustomName by mutableStateOf("")
    private var autoSelectChain by mutableStateOf(true)
    private var pickerRole by mutableStateOf<PickerRole?>(null)
    private var inspectingChainProxy by mutableStateOf<Proxy?>(null)

    // Single node import state
    private var inputMode by mutableStateOf(AddNodeInputMode.URI)
    private var uriInput by mutableStateOf("")
    private var customNodeName by mutableStateOf("")
    private var yamlInput by mutableStateOf("")

    // Manual protocol form state
    private var manualProto by mutableStateOf("socks5")
    private var manualName by mutableStateOf("")
    private var manualServer by mutableStateOf("")
    private var manualPort by mutableStateOf("1080")
    private var manualUser by mutableStateOf("")
    private var manualPass by mutableStateOf("")
    private var manualCipher by mutableStateOf("aes-256-gcm")
    private var manualSni by mutableStateOf("")
    private var manualTls by mutableStateOf(false)
    private var manualInsecure by mutableStateOf(true)
    private var manualUdp by mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val initTab = intent?.getStringExtra(EXTRA_INITIAL_TAB)
        activeTab = if (initTab == "nodes") 1 else 0
        intent?.getStringExtra(EXTRA_PREFILL_FRONT)?.takeIf { it.isNotBlank() }?.let {
            frontNodeName = it
            activeTab = 0
        }
        intent?.getStringExtra(EXTRA_PREFILL_LANDING)?.takeIf { it.isNotBlank() }?.let {
            landingNodeName = it
            activeTab = 0
        }

        setContent {
            CmfaTheme {
                NodeWorkshopScreen(
                    activeTab = activeTab,
                    clashRunning = clashRunning,
                    topology = topology,
                    selectableNodes = selectableNodes,
                    busy = busy,
                    frontNodeName = frontNodeName,
                    landingNodeName = landingNodeName,
                    chainCustomName = chainCustomName,
                    autoSelectChain = autoSelectChain,
                    inputMode = inputMode,
                    uriInput = uriInput,
                    customNodeName = customNodeName,
                    yamlInput = yamlInput,
                    manualProto = manualProto,
                    manualName = manualName,
                    manualServer = manualServer,
                    manualPort = manualPort,
                    manualUser = manualUser,
                    manualPass = manualPass,
                    manualCipher = manualCipher,
                    manualSni = manualSni,
                    manualTls = manualTls,
                    manualInsecure = manualInsecure,
                    manualUdp = manualUdp,
                    onBack = { finish() },
                    onOpenProxies = { startActivity(ProxyActivity::class.intent) },
                    onOpenRemote = ::openRemotePush,
                    onSelectTab = { activeTab = it },
                    onOpenFrontPicker = {
                        refreshData()
                        pickerRole = PickerRole.FRONT
                    },
                    onOpenLandingPicker = {
                        refreshData()
                        pickerRole = PickerRole.LANDING
                    },
                    onSwapFrontLanding = {
                        val f = frontNodeName
                        val l = landingNodeName
                        // Only swap if front is not a policy group (landing must be a concrete node)
                        val frontItem = selectableNodes.firstOrNull { it.name == f }
                        if (frontItem?.isGroup == true) {
                            Toast.makeText(
                                this@NodeWorkshopActivity,
                                "策略组仅可作为前置节点，不能作为落地节点",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            frontNodeName = l
                            landingNodeName = f
                        }
                    },
                    onChainNameChange = { chainCustomName = it },
                    onAutoSelectChange = { autoSelectChain = it },
                    onCreateChain = ::handleCreateChain,
                    onToggleChain = { id, enabled ->
                        launch {
                            topology = CustomTopologyHelper.toggleProxyChain(id, enabled)
                            delay(350)
                            refreshData()
                        }
                    },
                    onActivateChainNow = { chain ->
                        launch {
                            val grp = CustomTopologyHelper.activateChainInPrimaryGroup(chain.name, chain.targetGroup)
                            if (grp != null) {
                                Toast.makeText(
                                    this@NodeWorkshopActivity,
                                    getString(DesignR.string.opt_chain_Activated_toast, "$grp · ${chain.name}"),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    },
                    onInspectChain = { chain ->
                        inspectingChainProxy = Proxy(
                            name = chain.name,
                            title = chain.name,
                            subtitle = "CHAIN",
                            type = "Chain",
                            delay = 0,
                            isGroup = false,
                        )
                    },
                    onDeleteChain = { chain ->
                        launch {
                            topology = CustomTopologyHelper.deleteProxyChain(chain.id)
                            Toast.makeText(
                                this@NodeWorkshopActivity,
                                getString(DesignR.string.opt_chain_deleted_toast, chain.name),
                                Toast.LENGTH_SHORT
                            ).show()
                            delay(300)
                            refreshData()
                        }
                    },
                    onInputModeChange = { inputMode = it },
                    onUriInputChange = { uriInput = it },
                    onCustomNodeNameChange = { customNodeName = it },
                    onPasteClipboard = {
                        val clip = getSystemService<ClipboardManager>()
                            ?.primaryClip
                            ?.getItemAt(0)
                            ?.coerceToText(this@NodeWorkshopActivity)
                            ?.toString()
                            .orEmpty()
                        if (clip.isNotBlank()) {
                            if (inputMode == AddNodeInputMode.YAML) yamlInput = clip else uriInput = clip
                        }
                    },
                    onYamlInputChange = { yamlInput = it },
                    onManualProtoChange = { p ->
                        manualProto = p
                        if (p == "vless" || p == "trojan" || p == "hysteria2") {
                            manualTls = true
                            if (manualPort == "1080") manualPort = "443"
                        }
                    },
                    onManualNameChange = { manualName = it },
                    onManualServerChange = { manualServer = it },
                    onManualPortChange = { manualPort = it },
                    onManualUserChange = { manualUser = it },
                    onManualPassChange = { manualPass = it },
                    onManualCipherChange = { manualCipher = it },
                    onManualSniChange = { manualSni = it },
                    onManualTlsChange = { manualTls = it },
                    onManualInsecureChange = { manualInsecure = it },
                    onManualUdpChange = { manualUdp = it },
                    onSubmitSingleNode = ::handleImportSingleNode,
                    onToggleNode = { id, enabled ->
                        launch {
                            topology = CustomTopologyHelper.toggleCustomNode(id, enabled)
                            delay(350)
                            refreshData()
                        }
                    },
                    onUseNodeAsFront = { nodeName ->
                        frontNodeName = nodeName
                        activeTab = 0
                    },
                    onUseNodeAsLanding = { nodeName ->
                        landingNodeName = nodeName
                        activeTab = 0
                    },
                    onInspectNode = { node ->
                        inspectingChainProxy = Proxy(
                            name = node.name,
                            title = node.name,
                            subtitle = node.type.uppercase(),
                            type = node.type,
                            delay = 0,
                            isGroup = false,
                        )
                    },
                    onDeleteNode = { node ->
                        launch {
                            topology = CustomTopologyHelper.deleteCustomNode(node.id)
                            Toast.makeText(
                                this@NodeWorkshopActivity,
                                getString(DesignR.string.opt_node_deleted_toast, node.name),
                                Toast.LENGTH_SHORT
                            ).show()
                            delay(300)
                            refreshData()
                        }
                    }
                )

                pickerRole?.let { role ->
                    NodeSelectorHudModal(
                        role = role,
                        nodes = selectableNodes,
                        excludedNodeName = if (role == PickerRole.FRONT) landingNodeName else frontNodeName,
                        onSelect = { chosen ->
                            if (role == PickerRole.FRONT) {
                                frontNodeName = chosen.name
                            } else {
                                landingNodeName = chosen.name
                            }
                            pickerRole = null
                        },
                        onDismiss = { pickerRole = null }
                    )
                }

                inspectingChainProxy?.let { proxy ->
                    NodeInspectorDialog(
                        proxy = proxy,
                        canSelect = clashRunning,
                        isAlreadySelected = false,
                        onSelectNode = {
                            launch {
                                CustomTopologyHelper.activateChainInPrimaryGroup(proxy.name)
                            }
                        },
                        onDismiss = { inspectingChainProxy = null }
                    )
                }
            }
        }

        refreshData()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            openRemotePush()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onProfileLoaded() = refreshData()
    override fun onProfileChanged() = refreshData()

    private fun refreshData() {
        launch {
            topology = CustomTopologyHelper.queryTopology()
            selectableNodes = CustomTopologyHelper.querySelectableNodes()
        }
    }

    private fun openRemotePush() {
        launch {
            RemoteInputController.showRemoteConsole(
                activity = this@NodeWorkshopActivity,
                initialTab = "nodes",
                onStateChanged = { refreshData() }
            )
            refreshData()
        }
    }

    private fun handleCreateChain() {
        if (busy) return
        if (frontNodeName.isBlank() || landingNodeName.isBlank()) {
            Toast.makeText(this, "请先选择前置节点和落地节点", Toast.LENGTH_SHORT).show()
            return
        }
        if (frontNodeName == landingNodeName) {
            Toast.makeText(this, DesignR.string.opt_chain_same_node_err, Toast.LENGTH_SHORT).show()
            return
        }
        busy = true
        launch {
            try {
                val created = CustomTopologyHelper.createProxyChain(
                    context = this@NodeWorkshopActivity,
                    frontNode = frontNodeName,
                    landingNode = landingNodeName,
                    customName = chainCustomName,
                    autoSelect = autoSelectChain,
                )
                chainCustomName = ""
                Toast.makeText(
                    this@NodeWorkshopActivity,
                    getString(DesignR.string.opt_chain_created_toast, created.name),
                    Toast.LENGTH_LONG
                ).show()
                refreshData()
            } catch (e: Exception) {
                Toast.makeText(
                    this@NodeWorkshopActivity,
                    e.message ?: "Failed to create chain",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                busy = false
            }
        }
    }

    private fun handleImportSingleNode() {
        if (busy) return
        busy = true
        launch {
            try {
                val added = when (inputMode) {
                    AddNodeInputMode.URI -> {
                        CustomTopologyHelper.importNodesFromText(
                            context = this@NodeWorkshopActivity,
                            rawInput = uriInput,
                            customName = customNodeName
                        )
                    }
                    AddNodeInputMode.YAML -> {
                        CustomTopologyHelper.importNodesFromText(
                            context = this@NodeWorkshopActivity,
                            rawInput = yamlInput,
                            customName = customNodeName
                        )
                    }
                    AddNodeInputMode.MANUAL -> {
                        val portNum = manualPort.trim().toIntOrNull() ?: 0
                        val yaml = CustomTopologyHelper.buildManualNodeYaml(
                            protocol = manualProto,
                            name = manualName,
                            server = manualServer,
                            port = portNum,
                            userOrUuid = manualUser,
                            password = manualPass,
                            cipher = manualCipher,
                            sni = manualSni,
                            tls = manualTls,
                            skipCertVerify = manualInsecure,
                            udp = manualUdp,
                        )
                        CustomTopologyHelper.importNodesFromText(
                            context = this@NodeWorkshopActivity,
                            rawInput = yaml,
                            customName = ""
                        )
                    }
                }

                uriInput = ""
                customNodeName = ""
                yamlInput = ""
                manualName = ""
                manualServer = ""

                Toast.makeText(
                    this@NodeWorkshopActivity,
                    getString(
                        DesignR.string.opt_node_added_toast,
                        added.size,
                        added.joinToString(", ") { it.name }.take(60)
                    ),
                    Toast.LENGTH_LONG
                ).show()
                delay(300)
                refreshData()
            } catch (e: Exception) {
                Toast.makeText(
                    this@NodeWorkshopActivity,
                    e.message ?: "Import failed",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                busy = false
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NodeWorkshopScreen(
    activeTab: Int,
    clashRunning: Boolean,
    topology: CustomTopology,
    selectableNodes: List<SelectableNodeItem>,
    busy: Boolean,
    frontNodeName: String,
    landingNodeName: String,
    chainCustomName: String,
    autoSelectChain: Boolean,
    inputMode: AddNodeInputMode,
    uriInput: String,
    customNodeName: String,
    yamlInput: String,
    manualProto: String,
    manualName: String,
    manualServer: String,
    manualPort: String,
    manualUser: String,
    manualPass: String,
    manualCipher: String,
    manualSni: String,
    manualTls: Boolean,
    manualInsecure: Boolean,
    manualUdp: Boolean,
    onBack: () -> Unit,
    onOpenProxies: () -> Unit,
    onOpenRemote: () -> Unit,
    onSelectTab: (Int) -> Unit,
    onOpenFrontPicker: () -> Unit,
    onOpenLandingPicker: () -> Unit,
    onSwapFrontLanding: () -> Unit,
    onChainNameChange: (String) -> Unit,
    onAutoSelectChange: (Boolean) -> Unit,
    onCreateChain: () -> Unit,
    onToggleChain: (String, Boolean) -> Unit,
    onActivateChainNow: (ProxyChainEntry) -> Unit,
    onInspectChain: (ProxyChainEntry) -> Unit,
    onDeleteChain: (ProxyChainEntry) -> Unit,
    onInputModeChange: (AddNodeInputMode) -> Unit,
    onUriInputChange: (String) -> Unit,
    onCustomNodeNameChange: (String) -> Unit,
    onPasteClipboard: () -> Unit,
    onYamlInputChange: (String) -> Unit,
    onManualProtoChange: (String) -> Unit,
    onManualNameChange: (String) -> Unit,
    onManualServerChange: (String) -> Unit,
    onManualPortChange: (String) -> Unit,
    onManualUserChange: (String) -> Unit,
    onManualPassChange: (String) -> Unit,
    onManualCipherChange: (String) -> Unit,
    onManualSniChange: (String) -> Unit,
    onManualTlsChange: (Boolean) -> Unit,
    onManualInsecureChange: (Boolean) -> Unit,
    onManualUdpChange: (Boolean) -> Unit,
    onSubmitSingleNode: () -> Unit,
    onToggleNode: (String, Boolean) -> Unit,
    onUseNodeAsFront: (String) -> Unit,
    onUseNodeAsLanding: (String) -> Unit,
    onInspectNode: (CustomNodeEntry) -> Unit,
    onDeleteNode: (CustomNodeEntry) -> Unit,
) {
    val ext = LocalCmfaColors.current
    val firstContentFocus = remember { FocusRequester() }

    HudBackground(active = topology.chains.any { it.enabled } || topology.nodes.any { it.enabled }) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    modifier = Modifier.tvTopBarDownTarget(target = firstContentFocus),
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
                        Column {
                            Text(
                                text = stringResource(DesignR.string.opt_workshop_title),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(
                                    DesignR.string.opt_workshop_summary_counts,
                                    topology.nodes.size,
                                    topology.chains.size
                                ),
                                style = HudMonoTextStyle.copy(fontSize = 11.sp),
                                color = ext.accentCyan,
                                maxLines = 1
                            )
                        }
                    },
                    actions = {
                        IconButton(onClick = onOpenProxies, modifier = Modifier.tvFocusHighlight(24)) {
                            Icon(
                                Icons.Rounded.Public,
                                contentDescription = stringResource(DesignR.string.opt_tile_proxy),
                                tint = ext.accentViolet
                            )
                        }
                        if (TvDeviceInfo.isTelevisionHardware(LocalContext.current)) {
                            IconButton(onClick = onOpenRemote, modifier = Modifier.tvFocusHighlight(24)) {
                                Icon(
                                    Icons.Rounded.QrCode2,
                                    contentDescription = stringResource(DesignR.string.opt_node_qr_remote),
                                    tint = ext.accentCyan
                                )
                            }
                        }
                    }
                )
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                // Top Segmented Tabs: [ 链式代理（前置 ➔ 落地） | 添加单个节点 ]
                val tabs = listOf(
                    0 to stringResource(DesignR.string.opt_workshop_tab_chain),
                    1 to stringResource(DesignR.string.opt_workshop_tab_nodes),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(ext.recessedSurface)
                        .border(0.8.dp, ext.cardBorder, RoundedCornerShape(12.dp))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    tabs.forEach { (idx, label) ->
                        val selected = activeTab == idx
                        val segBg by animateColorAsState(
                            targetValue = if (selected) ext.cardSurfaceElevated else Color.Transparent,
                            label = "wsTabBg"
                        )
                        val segFg by animateColorAsState(
                            targetValue = if (selected) {
                                if (ext.isDark) ext.accentCyan else MaterialTheme.colorScheme.primary
                            } else MaterialTheme.colorScheme.onSurfaceVariant,
                            label = "wsTabFg"
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                            modifier = Modifier
                                .weight(1f)
                                .then(if (idx == activeTab) Modifier.focusRequester(firstContentFocus) else Modifier)
                                .clip(RoundedCornerShape(9.dp))
                                .background(segBg)
                                .then(
                                    if (selected) Modifier.border(
                                        0.8.dp,
                                        ext.accentCyan.copy(alpha = 0.40f),
                                        RoundedCornerShape(9.dp)
                                    ) else Modifier
                                )
                                .tvFocusHighlight(9)
                                .bouncyClickable(pressedScale = 0.96f) { onSelectTab(idx) }
                                .padding(vertical = 9.dp, horizontal = 8.dp)
                        ) {
                            Icon(
                                imageVector = if (idx == 0) Icons.Rounded.Hub else Icons.Rounded.AddCircleOutline,
                                contentDescription = null,
                                tint = segFg,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = segFg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (activeTab == 0) {
                    ChainProxyTabContent(
                        clashRunning = clashRunning,
                        chains = topology.chains,
                        selectableNodes = selectableNodes,
                        busy = busy,
                        frontNodeName = frontNodeName,
                        landingNodeName = landingNodeName,
                        chainCustomName = chainCustomName,
                        autoSelectChain = autoSelectChain,
                        onOpenFrontPicker = onOpenFrontPicker,
                        onOpenLandingPicker = onOpenLandingPicker,
                        onSwapFrontLanding = onSwapFrontLanding,
                        onChainNameChange = onChainNameChange,
                        onAutoSelectChange = onAutoSelectChange,
                        onCreateChain = onCreateChain,
                        onToggleChain = onToggleChain,
                        onActivateChainNow = onActivateChainNow,
                        onInspectChain = onInspectChain,
                        onDeleteChain = onDeleteChain,
                    )
                } else {
                    SingleNodeTabContent(
                        clashRunning = clashRunning,
                        nodes = topology.nodes,
                        busy = busy,
                        inputMode = inputMode,
                        uriInput = uriInput,
                        customNodeName = customNodeName,
                        yamlInput = yamlInput,
                        manualProto = manualProto,
                        manualName = manualName,
                        manualServer = manualServer,
                        manualPort = manualPort,
                        manualUser = manualUser,
                        manualPass = manualPass,
                        manualCipher = manualCipher,
                        manualSni = manualSni,
                        manualTls = manualTls,
                        manualInsecure = manualInsecure,
                        manualUdp = manualUdp,
                        onInputModeChange = onInputModeChange,
                        onUriInputChange = onUriInputChange,
                        onCustomNodeNameChange = onCustomNodeNameChange,
                        onPasteClipboard = onPasteClipboard,
                        onOpenRemote = onOpenRemote,
                        onYamlInputChange = onYamlInputChange,
                        onManualProtoChange = onManualProtoChange,
                        onManualNameChange = onManualNameChange,
                        onManualServerChange = onManualServerChange,
                        onManualPortChange = onManualPortChange,
                        onManualUserChange = onManualUserChange,
                        onManualPassChange = onManualPassChange,
                        onManualCipherChange = onManualCipherChange,
                        onManualSniChange = onManualSniChange,
                        onManualTlsChange = onManualTlsChange,
                        onManualInsecureChange = onManualInsecureChange,
                        onManualUdpChange = onManualUdpChange,
                        onSubmitSingleNode = onSubmitSingleNode,
                        onToggleNode = onToggleNode,
                        onUseNodeAsFront = onUseNodeAsFront,
                        onUseNodeAsLanding = onUseNodeAsLanding,
                        onInspectNode = onInspectNode,
                        onDeleteNode = onDeleteNode,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChainProxyTabContent(
    clashRunning: Boolean,
    chains: List<ProxyChainEntry>,
    selectableNodes: List<SelectableNodeItem>,
    busy: Boolean,
    frontNodeName: String,
    landingNodeName: String,
    chainCustomName: String,
    autoSelectChain: Boolean,
    onOpenFrontPicker: () -> Unit,
    onOpenLandingPicker: () -> Unit,
    onSwapFrontLanding: () -> Unit,
    onChainNameChange: (String) -> Unit,
    onAutoSelectChange: (Boolean) -> Unit,
    onCreateChain: () -> Unit,
    onToggleChain: (String, Boolean) -> Unit,
    onActivateChainNow: (ProxyChainEntry) -> Unit,
    onInspectChain: (ProxyChainEntry) -> Unit,
    onDeleteChain: (ProxyChainEntry) -> Unit,
) {
    val ext = LocalCmfaColors.current
    val isWide = LocalConfiguration.current.screenWidthDp >= 640
    val frontMeta = remember(selectableNodes, frontNodeName) {
        selectableNodes.firstOrNull { it.name == frontNodeName }
    }
    val landingMeta = remember(selectableNodes, landingNodeName) {
        selectableNodes.firstOrNull { it.name == landingNodeName }
    }
    val suggestedName = if (frontNodeName.isNotBlank() && landingNodeName.isNotBlank()) {
        "⛓️ $frontNodeName ➔ $landingNodeName"
    } else {
        "⛓️ 前置节点 ➔ 落地节点"
    }

    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        // 1. 2-Hop Chain Builder HUD Cockpit Card
        item {
            HudGlassSurface(
                cornerRadius = 16.dp,
                highlighted = frontNodeName.isNotBlank() && landingNodeName.isNotBlank(),
                elevated = true,
                showReticles = true,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        HudIconBadge(icon = Icons.Rounded.Hub, tint = ext.accentCyan)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(DesignR.string.opt_chain_builder_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(DesignR.string.opt_chain_builder_desc),
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (isWide) {
                        // Landscape / TV side-by-side 2-hop topology visualization
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            ChainHopSlotCard(
                                label = stringResource(DesignR.string.opt_chain_front_label),
                                placeholder = stringResource(DesignR.string.opt_chain_front_placeholder),
                                selectedName = frontNodeName,
                                meta = frontMeta,
                                accent = ext.accentCyan,
                                onClick = onOpenFrontPicker,
                                modifier = Modifier.weight(1f)
                            )

                            IconButton(
                                onClick = onSwapFrontLanding,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(ext.recessedSurface)
                                    .border(0.8.dp, ext.cardBorder, RoundedCornerShape(10.dp))
                                    .tvFocusHighlight(10)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SwapHoriz,
                                    contentDescription = stringResource(DesignR.string.opt_chain_swap_btn),
                                    tint = ext.accentCyan
                                )
                            }

                            ChainHopSlotCard(
                                label = stringResource(DesignR.string.opt_chain_landing_label),
                                placeholder = stringResource(DesignR.string.opt_chain_landing_placeholder),
                                selectedName = landingNodeName,
                                meta = landingMeta,
                                accent = ext.accentViolet,
                                onClick = onOpenLandingPicker,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    } else {
                        // Portrait stacked 2-hop topology
                        ChainHopSlotCard(
                            label = stringResource(DesignR.string.opt_chain_front_label),
                            placeholder = stringResource(DesignR.string.opt_chain_front_placeholder),
                            selectedName = frontNodeName,
                            meta = frontMeta,
                            accent = ext.accentCyan,
                            onClick = onOpenFrontPicker,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            HudFilterPill(
                                label = stringResource(DesignR.string.opt_chain_swap_btn),
                                selected = false,
                                leadingIcon = Icons.Rounded.SwapVert,
                                accentColor = ext.accentCyan,
                                onClick = onSwapFrontLanding
                            )
                        }
                        ChainHopSlotCard(
                            label = stringResource(DesignR.string.opt_chain_landing_label),
                            placeholder = stringResource(DesignR.string.opt_chain_landing_placeholder),
                            selectedName = landingNodeName,
                            meta = landingMeta,
                            accent = ext.accentViolet,
                            onClick = onOpenLandingPicker,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    TvOutlinedTextField(
                        value = chainCustomName,
                        onValueChange = onChainNameChange,
                        label = { Text(stringResource(DesignR.string.opt_chain_name_label)) },
                        placeholder = { Text(suggestedName) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(DesignR.string.opt_chain_auto_select),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 10.dp)
                        )
                        HudSwitch(
                            checked = autoSelectChain,
                            onCheckedChange = onAutoSelectChange
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.End,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        HudModalPrimaryButton(
                            text = stringResource(DesignR.string.opt_chain_create_btn),
                            icon = Icons.Rounded.Bolt,
                            onClick = onCreateChain,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        // 2. Existing Configured Chains List
        item {
            Text(
                text = stringResource(DesignR.string.opt_chain_list_title, chains.size),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = ext.accentCyan,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }

        if (chains.isEmpty()) {
            item {
                HudGlassSurface(cornerRadius = 12.dp, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(DesignR.string.opt_chain_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            items(chains, key = { it.id }) { chain ->
                HudGlassSurface(
                    cornerRadius = 14.dp,
                    highlighted = chain.enabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer { alpha = if (chain.enabled) 1f else 0.55f }
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                HudTechBadge(
                                    text = stringResource(DesignR.string.opt_proxy_chain_badge),
                                    accent = ext.accentViolet
                                )
                                Text(
                                    text = chain.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            HudSwitch(
                                checked = chain.enabled,
                                onCheckedChange = { onToggleChain(chain.id, it) }
                            )
                        }

                        // Visual 2-hop badges: Front ➔ Landing
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(ext.recessedSurface)
                                .border(0.8.dp, ext.cardBorder, RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            HudTechBadge(text = chain.frontNode, accent = ext.accentCyan)
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.size(14.dp)
                            )
                            HudTechBadge(text = chain.landingNode, accent = ext.accentViolet)
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (clashRunning && chain.enabled) {
                                HudModalSecondaryButton(
                                    text = stringResource(DesignR.string.opt_ni_title),
                                    icon = Icons.Rounded.TravelExplore,
                                    tint = ext.accentViolet,
                                    onClick = { onInspectChain(chain) }
                                )
                                HudModalPrimaryButton(
                                    text = stringResource(DesignR.string.opt_chain_apply_now),
                                    icon = Icons.Rounded.Check,
                                    onClick = { onActivateChainNow(chain) }
                                )
                            }
                            IconButton(
                                onClick = { onDeleteChain(chain) },
                                modifier = Modifier
                                    .size(34.dp)
                                    .tvFocusHighlight(17)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    tint = ext.danger,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChainHopSlotCard(
    label: String,
    placeholder: String,
    selectedName: String,
    meta: SelectableNodeItem?,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = LocalCmfaColors.current
    val shape = RoundedCornerShape(12.dp)

    Column(
        modifier = modifier
            .clip(shape)
            .background(ext.recessedSurface)
            .border(
                1.dp,
                if (selectedName.isNotBlank()) accent.copy(alpha = 0.60f) else ext.cardBorder,
                shape
            )
            .tvFocusHighlight(12)
            .bouncyClickable(pressedScale = 0.97f, onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = accent,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = selectedName.ifBlank { placeholder },
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (selectedName.isNotBlank()) FontWeight.Bold else FontWeight.Normal,
            color = if (selectedName.isNotBlank()) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (meta != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                HudTechBadge(text = meta.type, accent = accent)
                if (meta.isCustom) {
                    HudTechBadge(text = stringResource(DesignR.string.opt_proxy_custom_badge), accent = ext.success)
                }
                if (meta.delay in 1 until 65535) {
                    Text(
                        text = "${meta.delay} ms",
                        style = HudMonoTextStyle.copy(fontSize = 10.5.sp),
                        color = ext.success
                    )
                }
            }
        }
    }
}

@Composable
private fun SingleNodeTabContent(
    clashRunning: Boolean,
    nodes: List<CustomNodeEntry>,
    busy: Boolean,
    inputMode: AddNodeInputMode,
    uriInput: String,
    customNodeName: String,
    yamlInput: String,
    manualProto: String,
    manualName: String,
    manualServer: String,
    manualPort: String,
    manualUser: String,
    manualPass: String,
    manualCipher: String,
    manualSni: String,
    manualTls: Boolean,
    manualInsecure: Boolean,
    manualUdp: Boolean,
    onInputModeChange: (AddNodeInputMode) -> Unit,
    onUriInputChange: (String) -> Unit,
    onCustomNodeNameChange: (String) -> Unit,
    onPasteClipboard: () -> Unit,
    onOpenRemote: () -> Unit,
    onYamlInputChange: (String) -> Unit,
    onManualProtoChange: (String) -> Unit,
    onManualNameChange: (String) -> Unit,
    onManualServerChange: (String) -> Unit,
    onManualPortChange: (String) -> Unit,
    onManualUserChange: (String) -> Unit,
    onManualPassChange: (String) -> Unit,
    onManualCipherChange: (String) -> Unit,
    onManualSniChange: (String) -> Unit,
    onManualTlsChange: (Boolean) -> Unit,
    onManualInsecureChange: (Boolean) -> Unit,
    onManualUdpChange: (Boolean) -> Unit,
    onSubmitSingleNode: () -> Unit,
    onToggleNode: (String, Boolean) -> Unit,
    onUseNodeAsFront: (String) -> Unit,
    onUseNodeAsLanding: (String) -> Unit,
    onInspectNode: (CustomNodeEntry) -> Unit,
    onDeleteNode: (CustomNodeEntry) -> Unit,
) {
    val ext = LocalCmfaColors.current

    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        // 1. Add Single Node Card
        item {
            HudGlassSurface(
                cornerRadius = 16.dp,
                elevated = true,
                showReticles = true,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            HudIconBadge(icon = Icons.Rounded.AddLink, tint = ext.accentCyan)
                            Text(
                                text = stringResource(DesignR.string.opt_node_add_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            HudModalSecondaryButton(
                                text = stringResource(DesignR.string.opt_node_paste_clipboard),
                                icon = Icons.Rounded.ContentPaste,
                                onClick = onPasteClipboard
                            )
                            if (TvDeviceInfo.isTelevisionHardware(LocalContext.current)) {
                                HudModalSecondaryButton(
                                    text = stringResource(DesignR.string.opt_node_qr_remote),
                                    icon = Icons.Rounded.QrCodeScanner,
                                    tint = ext.accentCyan,
                                    onClick = onOpenRemote
                                )
                            }
                        }
                    }

                    // Mode Pills: URI | Manual | YAML
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        listOf(
                            AddNodeInputMode.URI to stringResource(DesignR.string.opt_node_mode_uri),
                            AddNodeInputMode.MANUAL to stringResource(DesignR.string.opt_node_mode_manual),
                            AddNodeInputMode.YAML to stringResource(DesignR.string.opt_node_mode_yaml),
                        ).forEach { (mode, label) ->
                            HudFilterPill(
                                label = label,
                                selected = inputMode == mode,
                                onClick = { onInputModeChange(mode) },
                                accentColor = ext.accentCyan
                            )
                        }
                    }

                    when (inputMode) {
                        AddNodeInputMode.URI -> {
                            TvOutlinedTextField(
                                value = uriInput,
                                onValueChange = onUriInputChange,
                                placeholder = { Text(stringResource(DesignR.string.opt_node_uri_hint)) },
                                minLines = 3,
                                maxLines = 6,
                                shape = RoundedCornerShape(12.dp),
                                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                                modifier = Modifier.fillMaxWidth()
                            )
                            TvOutlinedTextField(
                                value = customNodeName,
                                onValueChange = onCustomNodeNameChange,
                                label = { Text(stringResource(DesignR.string.opt_node_custom_name_label)) },
                                placeholder = { Text(stringResource(DesignR.string.opt_node_custom_name_hint)) },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        AddNodeInputMode.YAML -> {
                            TvOutlinedTextField(
                                value = yamlInput,
                                onValueChange = onYamlInputChange,
                                placeholder = { Text(stringResource(DesignR.string.opt_node_yaml_hint)) },
                                minLines = 5,
                                maxLines = 10,
                                shape = RoundedCornerShape(12.dp),
                                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        AddNodeInputMode.MANUAL -> {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                            ) {
                                MANUAL_PROTOCOLS.forEach { (key, label) ->
                                    HudFilterPill(
                                        label = label,
                                        selected = manualProto == key,
                                        onClick = { onManualProtoChange(key) },
                                        accentColor = ext.accentViolet
                                    )
                                }
                            }

                            TvOutlinedTextField(
                                value = manualName,
                                onValueChange = onManualNameChange,
                                label = { Text(stringResource(DesignR.string.opt_node_manual_name)) },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            )

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                TvOutlinedTextField(
                                    value = manualServer,
                                    onValueChange = onManualServerChange,
                                    label = { Text(stringResource(DesignR.string.opt_node_manual_server)) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(0.68f)
                                )
                                TvOutlinedTextField(
                                    value = manualPort,
                                    onValueChange = onManualPortChange,
                                    label = { Text(stringResource(DesignR.string.opt_node_manual_port)) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(0.32f)
                                )
                            }

                            if (manualProto in listOf("socks5", "http", "vmess", "vless")) {
                                TvOutlinedTextField(
                                    value = manualUser,
                                    onValueChange = onManualUserChange,
                                    label = { Text(stringResource(DesignR.string.opt_node_manual_user)) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            if (manualProto in listOf("socks5", "http", "ss", "trojan", "hysteria2")) {
                                TvOutlinedTextField(
                                    value = manualPass,
                                    onValueChange = onManualPassChange,
                                    label = { Text(stringResource(DesignR.string.opt_node_manual_pass)) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            if (manualProto in listOf("ss", "vmess")) {
                                TvOutlinedTextField(
                                    value = manualCipher,
                                    onValueChange = onManualCipherChange,
                                    label = { Text(stringResource(DesignR.string.opt_node_manual_cipher)) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            if (manualProto != "ss") {
                                TvOutlinedTextField(
                                    value = manualSni,
                                    onValueChange = onManualSniChange,
                                    label = { Text(stringResource(DesignR.string.opt_node_manual_sni)) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                            ) {
                                if (manualProto in listOf("socks5", "http", "vmess", "vless")) {
                                    HudFilterPill(
                                        label = stringResource(DesignR.string.opt_node_manual_tls),
                                        selected = manualTls,
                                        onClick = { onManualTlsChange(!manualTls) }
                                    )
                                }
                                if (manualProto != "ss") {
                                    HudFilterPill(
                                        label = stringResource(DesignR.string.opt_node_manual_insecure),
                                        selected = manualInsecure,
                                        onClick = { onManualInsecureChange(!manualInsecure) }
                                    )
                                }
                                HudFilterPill(
                                    label = stringResource(DesignR.string.opt_node_manual_udp),
                                    selected = manualUdp,
                                    onClick = { onManualUdpChange(!manualUdp) }
                                )
                            }
                        }
                    }

                    HudModalPrimaryButton(
                        text = stringResource(DesignR.string.opt_node_import_btn),
                        icon = Icons.Rounded.Save,
                        onClick = onSubmitSingleNode,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // 2. Saved Custom Nodes List
        item {
            Text(
                text = stringResource(DesignR.string.opt_node_list_title, nodes.size),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = ext.accentCyan,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }

        if (nodes.isEmpty()) {
            item {
                HudGlassSurface(cornerRadius = 12.dp, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(DesignR.string.opt_node_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            items(nodes, key = { it.id }) { node ->
                HudGlassSurface(
                    cornerRadius = 14.dp,
                    highlighted = node.enabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer { alpha = if (node.enabled) 1f else 0.55f }
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                HudTechBadge(text = node.type, accent = ext.accentCyan)
                                Text(
                                    text = node.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            HudSwitch(
                                checked = node.enabled,
                                onCheckedChange = { onToggleNode(node.id, it) }
                            )
                        }

                        Text(
                            text = if (node.port > 0) "${node.server}:${node.port}" else node.server,
                            style = HudMonoTextStyle.copy(fontSize = 11.5.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (clashRunning && node.enabled) {
                                IconButton(
                                    onClick = { onInspectNode(node) },
                                    modifier = Modifier
                                        .size(34.dp)
                                        .tvFocusHighlight(17)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.TravelExplore,
                                        contentDescription = stringResource(DesignR.string.opt_ni_title),
                                        tint = ext.accentCyan,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            HudModalSecondaryButton(
                                text = stringResource(DesignR.string.opt_ni_set_front),
                                icon = Icons.Rounded.FlightTakeoff,
                                tint = ext.accentCyan,
                                onClick = { onUseNodeAsFront(node.name) }
                            )
                            HudModalSecondaryButton(
                                text = stringResource(DesignR.string.opt_ni_set_landing),
                                icon = Icons.Rounded.FlightLand,
                                tint = ext.accentViolet,
                                onClick = { onUseNodeAsLanding(node.name) }
                            )
                            IconButton(
                                onClick = { onDeleteNode(node) },
                                modifier = Modifier
                                    .size(34.dp)
                                    .tvFocusHighlight(17)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    tint = ext.danger,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NodeSelectorHudModal(
    role: PickerRole,
    nodes: List<SelectableNodeItem>,
    excludedNodeName: String,
    onSelect: (SelectableNodeItem) -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    var query by remember { mutableStateOf("") }
    var showGroups by remember { mutableStateOf(false) }

    val filtered = remember(nodes, query, showGroups, role, excludedNodeName) {
        val q = query.trim()
        nodes.filter { item ->
            if (item.name == excludedNodeName) return@filter false
            // Landing MUST be a concrete proxy node, never a policy group
            if (role == PickerRole.LANDING && item.isGroup) return@filter false
            if (role == PickerRole.FRONT && item.isGroup && !showGroups) return@filter false
            q.isEmpty() ||
                item.name.contains(q, ignoreCase = true) ||
                item.type.contains(q, ignoreCase = true) ||
                item.server.contains(q, ignoreCase = true)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val screenW = LocalConfiguration.current.screenWidthDp
        val maxW = if (screenW >= 640) 580.dp else 400.dp
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .widthIn(max = maxW)
        ) {
            HudDialogCard(
                accentColor = if (role == PickerRole.FRONT) ext.accentCyan else ext.accentViolet
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.heightIn(max = 480.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(
                                if (role == PickerRole.FRONT) DesignR.string.opt_chain_pick_front_title
                                else DesignR.string.opt_chain_pick_landing_title
                            ),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        if (role == PickerRole.FRONT) {
                            HudFilterPill(
                                label = stringResource(DesignR.string.opt_chain_pick_show_groups),
                                selected = showGroups,
                                onClick = { showGroups = !showGroups },
                                accentColor = ext.accentCyan
                            )
                        }
                    }

                    HudSearchBar(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = stringResource(DesignR.string.opt_chain_pick_search_hint),
                        clearDescription = stringResource(DesignR.string.opt_clear)
                    )

                    if (filtered.isEmpty()) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp)
                        ) {
                            Text(
                                text = stringResource(DesignR.string.opt_chain_pick_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .fillMaxWidth()
                        ) {
                            items(filtered, key = { it.name }) { item ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(ext.recessedSurface)
                                        .border(0.8.dp, ext.cardBorder, RoundedCornerShape(10.dp))
                                        .tvFocusHighlight(10)
                                        .bouncyClickable(pressedScale = 0.98f) { onSelect(item) }
                                        .padding(horizontal = 12.dp, vertical = 10.dp)
                                ) {
                                    HudTechBadge(
                                        text = item.type,
                                        accent = if (item.isGroup) ext.warning else ext.accentCyan
                                    )
                                    if (item.isCustom) {
                                        HudTechBadge(
                                            text = stringResource(DesignR.string.opt_proxy_custom_badge),
                                            accent = ext.success
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (item.server.isNotBlank()) {
                                            Text(
                                                text = item.server,
                                                style = HudMonoTextStyle.copy(fontSize = 10.5.sp),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    if (item.delay in 1 until 65535) {
                                        Text(
                                            text = "${item.delay} ms",
                                            style = HudMonoTextStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                                            color = if (item.delay < 500) ext.success else ext.warning
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.End,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        HudModalSecondaryButton(
                            text = stringResource(DesignR.string.close),
                            onClick = onDismiss
                        )
                    }
                }
            }
        }
    }
}
