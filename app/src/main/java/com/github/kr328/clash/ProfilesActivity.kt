package com.github.kr328.clash

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.util.TvDeviceInfo
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.common.util.setUUID
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.design.util.elapsedIntervalString
import com.github.kr328.clash.design.util.toBytesString
import com.github.kr328.clash.design.util.toString as profileTypeToString
import com.github.kr328.clash.remote.FilesClient
import com.github.kr328.clash.service.document.Paths
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.HudComposeDialog
import com.github.kr328.clash.ui.HudModalPrimaryButton
import com.github.kr328.clash.ui.HudModalSecondaryButton
import com.github.kr328.clash.ui.HudQrScannerBay
import com.github.kr328.clash.ui.generateHudQrBitmap
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.RemoteInputController
import com.github.kr328.clash.util.withProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

class ProfilesActivity : BaseComposeActivity() {

    private var profiles by mutableStateOf<List<Profile>>(emptyList())
    private var loading by mutableStateOf(true)
    private var updatingAll by mutableStateOf(false)
    private val updatingUuids = mutableStateMapOf<UUID, Boolean>()
    private val committingUuids = mutableStateMapOf<UUID, Boolean>()
    private var nowTickMs by mutableLongStateOf(System.currentTimeMillis())

    private var menuProfile by mutableStateOf<Profile?>(null)
    private var qrProfile by mutableStateOf<Profile?>(null)
    private var deleteConfirmProfile by mutableStateOf<Profile?>(null)

    private var pendingYamlCommitUuid: UUID? = null
    private val snackbarHostState = SnackbarHostState()

    private val yamlEditorLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val commitUuid = pendingYamlCommitUuid
        pendingYamlCommitUuid = null
        if (result.resultCode == RESULT_OK && commitUuid != null) {
            commitProfileAfterYamlEdit(commitUuid)
        } else {
            refreshProfiles()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            CmfaTheme {
                ProfilesHudScreen(
                    profiles = profiles,
                    loading = loading,
                    updatingAll = updatingAll,
                    updatingUuids = updatingUuids,
                    committingUuids = committingUuids,
                    nowMs = nowTickMs,
                    snackbarHostState = snackbarHostState,
                    onBack = { finish() },
                    onUpdateAll = ::updateAllProfiles,
                    onRemoteInput = ::openRemoteInput,
                    onOpenExtendedOverride = { startActivity(ExtendedOverrideActivity::class.intent) },
                    onCreateProfile = { startActivity(NewProfileActivity::class.intent) },
                    onActivate = ::activateProfile,
                    onQuickYaml = ::openQuickYamlEditor,
                    onBrowseFiles = ::openProfileFiles,
                    onEditProperties = ::openProfileProperties,
                    onUpdateOne = ::updateSingleProfile,
                    onOpenMenu = { menuProfile = it },
                )

                menuProfile?.let { target ->
                    ProfileActionsHudDialog(
                        profile = target,
                        onDismiss = { menuProfile = null },
                        onQuickYaml = {
                            menuProfile = null
                            openQuickYamlEditor(target)
                        },
                        onBrowseFiles = {
                            menuProfile = null
                            openProfileFiles(target)
                        },
                        onEditProperties = {
                            menuProfile = null
                            openProfileProperties(target)
                        },
                        onOpenExtendedOverride = {
                            menuProfile = null
                            startActivity(ExtendedOverrideActivity::class.intent)
                        },
                        onUpdate = {
                            menuProfile = null
                            updateSingleProfile(target)
                        },
                        onDuplicate = {
                            menuProfile = null
                            duplicateProfile(target)
                        },
                        onShareQr = {
                            menuProfile = null
                            qrProfile = target
                        },
                        onDelete = {
                            menuProfile = null
                            deleteConfirmProfile = target
                        },
                    )
                }

                qrProfile?.let { target ->
                    ProfileQrHudDialog(
                        profile = target,
                        onCopyUrl = { copySubscriptionUrl(target.source) },
                        onDismiss = { qrProfile = null },
                    )
                }

                deleteConfirmProfile?.let { target ->
                    ProfileDeleteConfirmDialog(
                        profile = target,
                        onConfirm = {
                            deleteConfirmProfile = null
                            deleteProfile(target)
                        },
                        onDismiss = { deleteConfirmProfile = null },
                    )
                }
            }
        }

        launch {
            while (isActive) {
                delay(TimeUnit.MINUTES.toMillis(1))
                if (isActivityStarted) {
                    nowTickMs = System.currentTimeMillis()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        refreshProfiles()
    }

    override fun onProfileChanged() {
        refreshProfiles()
    }

    override fun onProfileLoaded() {
        refreshProfiles()
    }

    override fun onProfileUpdateCompleted(uuid: UUID?) {
        if (uuid == null) return
        updatingUuids.remove(uuid)
        launch {
            val name = runCatching { withProfile { queryByUUID(uuid)?.name } }.getOrNull()
            refreshProfiles()
            Toast.makeText(
                this@ProfilesActivity,
                getString(DesignR.string.toast_profile_updated_complete, name ?: ""),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onProfileUpdateFailed(uuid: UUID?, reason: String?) {
        if (uuid == null) return
        updatingUuids.remove(uuid)
        launch {
            val name = runCatching { withProfile { queryByUUID(uuid)?.name } }.getOrNull()
            refreshProfiles()
            val result = snackbarHostState.showSnackbar(
                message = getString(DesignR.string.toast_profile_updated_failed, name ?: "", reason ?: ""),
                actionLabel = getString(DesignR.string.edit),
                duration = SnackbarDuration.Long,
            )
            if (result == SnackbarResult.ActionPerformed) {
                startActivity(PropertiesActivity::class.intent.setUUID(uuid))
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_MENU) {
            openRemoteInput()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun refreshProfiles() {
        launch {
            profiles = runCatching {
                withProfile { queryAll() }
            }.getOrDefault(emptyList())
            loading = false
            nowTickMs = System.currentTimeMillis()
        }
    }

    private fun activateProfile(profile: Profile) {
        launch {
            if (profile.imported) {
                runCatching { withProfile { setActive(profile) } }
                refreshProfiles()
            } else {
                val res = snackbarHostState.showSnackbar(
                    message = getString(DesignR.string.active_unsaved_tips),
                    actionLabel = getString(DesignR.string.edit),
                    duration = SnackbarDuration.Long,
                )
                if (res == SnackbarResult.ActionPerformed) {
                    openProfileProperties(profile)
                }
            }
        }
    }

    private fun openQuickYamlEditor(profile: Profile) {
        if (!profile.imported && profile.type != Profile.Type.File) {
            openProfileProperties(profile)
            return
        }
        val isEditable = profile.type == Profile.Type.File
        val docUri = FilesClient(this).buildDocumentUri("${profile.uuid}/${Paths.CONFIGURATION_ID}")
        pendingYamlCommitUuid = if (isEditable) profile.uuid else null
        yamlEditorLauncher.launch(
            YamlEditorActivity.createIntent(
                context = this,
                uri = docUri,
                title = "${profile.name} · ${Paths.CONFIGURATION_ID}",
                readOnly = !isEditable,
                skipSavedToast = isEditable,
            )
        )
    }

    private fun commitProfileAfterYamlEdit(uuid: UUID) {
        committingUuids[uuid] = true
        launch {
            try {
                withProfile { commit(uuid) }
                refreshProfiles()
                Toast.makeText(
                    this@ProfilesActivity,
                    DesignR.string.opt_profiles_yaml_committed,
                    Toast.LENGTH_SHORT
                ).show()
            } catch (e: Exception) {
                refreshProfiles()
                Toast.makeText(
                    this@ProfilesActivity,
                    getString(DesignR.string.opt_profiles_yaml_commit_failed, e.message ?: ""),
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                committingUuids.remove(uuid)
            }
        }
    }

    private fun openProfileFiles(profile: Profile) {
        startActivity(FilesActivity::class.intent.setUUID(profile.uuid))
    }

    private fun openProfileProperties(profile: Profile) {
        startActivity(PropertiesActivity::class.intent.setUUID(profile.uuid))
    }

    private fun updateSingleProfile(profile: Profile) {
        if (!profile.imported || profile.type == Profile.Type.File) return
        if (updatingUuids[profile.uuid] == true) return
        updatingUuids[profile.uuid] = true
        launch {
            try {
                withProfile { update(profile.uuid) }
            } catch (e: Exception) {
                updatingUuids.remove(profile.uuid)
                Toast.makeText(
                    this@ProfilesActivity,
                    getString(DesignR.string.toast_profile_updated_failed, profile.name, e.message ?: ""),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun updateAllProfiles() {
        if (updatingAll) return
        updatingAll = true
        launch {
            try {
                withProfile {
                    queryAll().forEach { p ->
                        if (p.imported && p.type != Profile.Type.File) {
                            updatingUuids[p.uuid] = true
                            update(p.uuid)
                        }
                    }
                }
            } finally {
                updatingAll = false
            }
        }
    }

    private fun duplicateProfile(profile: Profile) {
        launch {
            runCatching {
                val uuid = withProfile { clone(profile.uuid) }
                startActivity(PropertiesActivity::class.intent.setUUID(uuid))
            }.onFailure { e ->
                Toast.makeText(this@ProfilesActivity, e.message ?: "Error", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun deleteProfile(profile: Profile) {
        launch {
            runCatching { withProfile { delete(profile.uuid) } }
            refreshProfiles()
        }
    }

    private fun openRemoteInput() {
        launch {
            RemoteInputController.showForProfiles(
                activity = this@ProfilesActivity,
                autoCloseOnFirstSuccess = false,
                onChanged = { refreshProfiles() }
            )
            refreshProfiles()
        }
    }

    private fun copySubscriptionUrl(url: String) {
        if (url.isBlank()) return
        getSystemService<ClipboardManager>()?.setPrimaryClip(
            ClipData.newPlainText("Subscription URL", url)
        )
        Toast.makeText(this, DesignR.string.opt_profiles_url_copied, Toast.LENGTH_SHORT).show()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfilesHudScreen(
    profiles: List<Profile>,
    loading: Boolean,
    updatingAll: Boolean,
    updatingUuids: Map<UUID, Boolean>,
    committingUuids: Map<UUID, Boolean>,
    nowMs: Long,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onUpdateAll: () -> Unit,
    onRemoteInput: () -> Unit,
    onOpenExtendedOverride: () -> Unit,
    onCreateProfile: () -> Unit,
    onActivate: (Profile) -> Unit,
    onQuickYaml: (Profile) -> Unit,
    onBrowseFiles: (Profile) -> Unit,
    onEditProperties: (Profile) -> Unit,
    onUpdateOne: (Profile) -> Unit,
    onOpenMenu: (Profile) -> Unit,
) {
    val ext = LocalCmfaColors.current
    val firstFocus = remember { FocusRequester() }
    val anyUpdatable = remember(profiles) {
        profiles.any { it.imported && it.type != Profile.Type.File }
    }
    val hasActive = remember(profiles) { profiles.any { it.active } }

    val syncAngle = if (updatingAll) {
        val infinite = rememberInfiniteTransition(label = "profilesSyncAll")
        val anim by infinite.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "syncAllDeg"
        )
        anim
    } else 0f

    HudBackground(active = hasActive) {
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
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
                        Column {
                            Text(
                                text = stringResource(DesignR.string.profiles),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(DesignR.string.opt_profiles_subtitle_count, profiles.size),
                                style = HudMonoTextStyle.copy(fontSize = 10.5.sp, letterSpacing = 0.6.sp),
                                color = ext.accentCyan,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    actions = {
                        if (anyUpdatable) {
                            IconButton(
                                onClick = onUpdateAll,
                                modifier = Modifier.tvFocusHighlight(24)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Sync,
                                    contentDescription = stringResource(DesignR.string.update_all),
                                    tint = if (updatingAll) ext.accentCyan else LocalContentColor.current,
                                    modifier = Modifier.graphicsLayer {
                                        if (updatingAll) rotationZ = syncAngle
                                    }
                                )
                            }
                        }
                        IconButton(
                            onClick = onOpenExtendedOverride,
                            modifier = Modifier.tvFocusHighlight(24)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = stringResource(DesignR.string.opt_extended_override)
                            )
                        }
                        if (TvDeviceInfo.isTelevisionHardware(LocalContext.current)) {
                            IconButton(
                                onClick = onRemoteInput,
                                modifier = Modifier.tvFocusHighlight(24)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Devices,
                                    contentDescription = stringResource(DesignR.string.remote_input)
                                )
                            }
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .padding(end = 12.dp)
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(ext.accentCyan.copy(alpha = if (ext.isDark) 0.16f else 0.12f))
                                .border(1.dp, ext.accentCyan.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                                .tvFocusHighlight(10)
                                .bouncyClickable(pressedScale = 0.92f, onClick = onCreateProfile)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = stringResource(DesignR.string.create_profile),
                                tint = if (ext.isDark) ext.accentCyan else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                )
            }
        ) { padding ->
            when {
                loading -> {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                    ) {
                        CircularProgressIndicator(
                            color = ext.accentCyan,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }
                profiles.isEmpty() -> {
                    ProfilesEmptyState(
                        firstFocus = firstFocus,
                        onCreateProfile = onCreateProfile,
                        onRemoteInput = onRemoteInput,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                    )
                }
                else -> {
                    LazyColumn(
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                    ) {
                        itemsIndexed(profiles, key = { _, p -> p.uuid.toString() }) { index, profile ->
                            ProfileHudCard(
                                profile = profile,
                                isUpdating = updatingUuids[profile.uuid] == true,
                                isCommitting = committingUuids[profile.uuid] == true,
                                nowMs = nowMs,
                                onActivate = { onActivate(profile) },
                                onQuickYaml = { onQuickYaml(profile) },
                                onBrowseFiles = { onBrowseFiles(profile) },
                                onEditProperties = { onEditProperties(profile) },
                                onUpdateOne = { onUpdateOne(profile) },
                                onOpenMenu = { onOpenMenu(profile) },
                                cardModifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfilesEmptyState(
    firstFocus: FocusRequester,
    onCreateProfile: () -> Unit,
    onRemoteInput: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = LocalCmfaColors.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.padding(horizontal = 24.dp)
    ) {
        HudGlassSurface(
            cornerRadius = 18.dp,
            showReticles = true,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 420.dp)
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 26.dp)
            ) {
                HudIconBadge(
                    icon = Icons.Rounded.Description,
                    tint = ext.accentCyan,
                    modifier = Modifier.size(44.dp)
                )
                Text(
                    text = stringResource(DesignR.string.opt_profiles_empty_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = stringResource(DesignR.string.opt_profiles_empty_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    HudModalPrimaryButton(
                        text = stringResource(DesignR.string.create_profile),
                        icon = Icons.Rounded.Add,
                        onClick = onCreateProfile,
                        focusRequester = firstFocus,
                        modifier = Modifier.weight(1f)
                    )
                    if (TvDeviceInfo.isTelevisionHardware(LocalContext.current)) {
                        HudModalSecondaryButton(
                            text = stringResource(DesignR.string.remote_input),
                            icon = Icons.Rounded.Devices,
                            onClick = onRemoteInput,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileHudCard(
    profile: Profile,
    isUpdating: Boolean,
    isCommitting: Boolean,
    nowMs: Long,
    onActivate: () -> Unit,
    onQuickYaml: () -> Unit,
    onBrowseFiles: () -> Unit,
    onEditProperties: () -> Unit,
    onUpdateOne: () -> Unit,
    onOpenMenu: () -> Unit,
    cardModifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val ext = LocalCmfaColors.current

    val typeLabel = remember(profile.type, context) {
        profile.type.profileTypeToString(context)
    }
    val elapsedText = remember(profile.updatedAt, nowMs, context) {
        (nowMs - profile.updatedAt).coerceAtLeast(0L).elapsedIntervalString(context)
    }
    val typeIcon = when (profile.type) {
        Profile.Type.File -> Icons.Rounded.Description
        Profile.Type.Url -> Icons.Rounded.CloudQueue
        Profile.Type.External -> Icons.Rounded.Extension
    }
    val typeAccent = when {
        profile.active -> ext.accentCyan
        profile.type == Profile.Type.Url -> ext.accentViolet
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val usedBytes = (profile.upload + profile.download).coerceAtLeast(0L)
    val hasTraffic = profile.total > 1L || profile.download > 1L || profile.upload > 0L
    val hasExpire = profile.expire > 0L
    val canUpdate = profile.imported && profile.type != Profile.Type.File
    val canOpenYaml = profile.type == Profile.Type.File || profile.imported

    val spinDeg = if (isUpdating) {
        val infinite = rememberInfiniteTransition(label = "cardUpdateSpin")
        val anim by infinite.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 850, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "cardSpinDeg"
        )
        anim
    } else 0f

    HudGlassSurface(
        cornerRadius = 15.dp,
        highlighted = profile.active,
        elevated = profile.active,
        showReticles = profile.active,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Top interactive section: tap to activate, long press to open action menu
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = cardModifier
                    .fillMaxWidth()
                    .tvFocusHighlight(15)
                    .bouncyCombinedClickable(
                        pressedScale = 0.985f,
                        onClick = onActivate,
                        onLongClick = onOpenMenu,
                    )
                    .padding(horizontal = 14.dp, vertical = 13.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    // Left icon badge with subtle active glow
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(
                                if (profile.active) {
                                    ext.accentCyan.copy(alpha = if (ext.isDark) 0.16f else 0.12f)
                                } else {
                                    ext.recessedSurface
                                }
                            )
                            .border(
                                width = if (profile.active) 1.dp else 0.8.dp,
                                color = if (profile.active) ext.accentCyan.copy(alpha = 0.55f) else ext.cardBorder,
                                shape = RoundedCornerShape(11.dp)
                            )
                    ) {
                        Icon(
                            imageVector = typeIcon,
                            contentDescription = null,
                            tint = typeAccent,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Column(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = profile.name,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )

                            if (isCommitting) {
                                CircularProgressIndicator(
                                    color = ext.accentCyan,
                                    strokeWidth = 1.8.dp,
                                    modifier = Modifier.size(14.dp)
                                )
                            } else if (profile.pending) {
                                HudTechBadge(
                                    text = stringResource(DesignR.string.opt_profiles_unsaved_badge),
                                    accent = ext.warning
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            HudTechBadge(
                                text = typeLabel,
                                accent = if (profile.type == Profile.Type.Url) ext.accentViolet else ext.accentCyan
                            )
                            Text(
                                text = elapsedText,
                                style = HudMonoTextStyle.copy(fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Right active status indicator
                    if (profile.active) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(9.dp))
                                .background(ext.accentCyan.copy(alpha = if (ext.isDark) 0.14f else 0.11f))
                                .border(0.8.dp, ext.accentCyan.copy(alpha = 0.45f), RoundedCornerShape(9.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            LivePulseDot(color = ext.accentCyan, dotSize = 6.dp)
                            Text(
                                text = stringResource(DesignR.string.opt_profiles_active_badge),
                                style = HudMonoTextStyle.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.4.sp
                                ),
                                color = if (ext.isDark) ext.accentCyan else MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .clip(CircleShape)
                                .border(1.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), CircleShape)
                        )
                    }
                }

                // Subscription Traffic & Expiry Telemetry
                if (hasTraffic || hasExpire) {
                    ProfileTelemetrySection(
                        usedBytes = usedBytes,
                        totalBytes = profile.total,
                        expireMillis = profile.expire,
                        nowMs = nowMs,
                    )
                }
            }

            HorizontalDivider(
                thickness = 0.5.dp,
                color = ext.cardBorder,
                modifier = Modifier.padding(horizontal = 12.dp)
            )

            // Bottom Quick Action Strip — 1-tap direct YAML editing, Files, Update, Properties, More
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                val yamlLabel = if (profile.type == Profile.Type.File) {
                    stringResource(DesignR.string.opt_profiles_btn_edit_yaml)
                } else {
                    stringResource(DesignR.string.opt_profiles_btn_view_yaml)
                }
                ProfileQuickActionChip(
                    icon = Icons.Rounded.Code,
                    label = yamlLabel,
                    accent = if (profile.type == Profile.Type.File) ext.accentCyan else null,
                    enabled = canOpenYaml && !isCommitting,
                    onClick = onQuickYaml,
                    modifier = Modifier.weight(1.15f)
                )

                if (canUpdate) {
                    ProfileQuickActionChip(
                        icon = Icons.Rounded.Sync,
                        label = stringResource(DesignR.string.update),
                        accent = if (isUpdating) ext.accentCyan else null,
                        iconRotation = if (isUpdating) spinDeg else 0f,
                        enabled = !isUpdating,
                        onClick = onUpdateOne,
                        modifier = Modifier.weight(0.95f)
                    )
                } else {
                    ProfileQuickActionChip(
                        icon = Icons.Rounded.FolderOpen,
                        label = stringResource(DesignR.string.opt_profiles_btn_files),
                        onClick = onBrowseFiles,
                        modifier = Modifier.weight(0.95f)
                    )
                }

                ProfileQuickActionChip(
                    icon = Icons.Rounded.Tune,
                    label = stringResource(DesignR.string.opt_profiles_btn_properties),
                    onClick = onEditProperties,
                    modifier = Modifier.weight(0.95f)
                )

                // Compact More menu button
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(ext.recessedSurface.copy(alpha = if (ext.isDark) 0.72f else 0.65f))
                        .border(0.7.dp, ext.cardBorder, RoundedCornerShape(9.dp))
                        .tvFocusHighlight(9)
                        .bouncyClickable(pressedScale = 0.92f, onClick = onOpenMenu)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreHoriz,
                        contentDescription = stringResource(DesignR.string.opt_profiles_btn_more),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ProfileTelemetrySection(
    usedBytes: Long,
    totalBytes: Long,
    expireMillis: Long,
    nowMs: Long,
) {
    val ext = LocalCmfaColors.current
    val ratio = if (totalBytes > 1L) {
        (usedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
    } else 0f

    val expireDateText = remember(expireMillis) {
        if (expireMillis > 0L) {
            SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(expireMillis))
        } else ""
    }
    val daysLeft = if (expireMillis > 0L) {
        TimeUnit.MILLISECONDS.toDays(expireMillis - nowMs)
    } else Long.MAX_VALUE

    val expireColor = when {
        expireMillis <= 0L -> MaterialTheme.colorScheme.onSurfaceVariant
        expireMillis <= nowMs -> ext.danger
        daysLeft <= 7L -> ext.warning
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val barBrush = when {
        ratio >= 0.95f -> Brush.horizontalGradient(listOf(ext.danger, ext.danger))
        ratio >= 0.80f -> Brush.horizontalGradient(listOf(ext.warning, ext.danger))
        else -> Brush.horizontalGradient(listOf(ext.accentCyan, ext.accentViolet))
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(9.dp))
            .background(ext.recessedSurface.copy(alpha = if (ext.isDark) 0.65f else 0.55f))
            .border(0.6.dp, ext.cardBorder, RoundedCornerShape(9.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (totalBytes > 1L) {
                Text(
                    text = "${usedBytes.toBytesString()} / ${totalBytes.toBytesString()}",
                    style = HudMonoTextStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            } else if (usedBytes > 0L) {
                Text(
                    text = usedBytes.toBytesString(),
                    style = HudMonoTextStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else {
                Spacer(Modifier.width(1.dp))
            }

            if (expireDateText.isNotEmpty()) {
                Text(
                    text = stringResource(DesignR.string.opt_profiles_expire_prefix, expireDateText),
                    style = HudMonoTextStyle.copy(fontSize = 10.5.sp),
                    color = expireColor,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
        }

        if (totalBytes > 1L) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.18f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction = ratio.coerceAtLeast(if (usedBytes > 0L) 0.015f else 0f))
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(barBrush)
                )
            }
        }
    }
}

@Composable
private fun ProfileQuickActionChip(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color? = null,
    iconRotation: Float = 0f,
    enabled: Boolean = true,
) {
    val ext = LocalCmfaColors.current
    val resolvedAccent = accent
    val bg by animateColorAsState(
        targetValue = if (resolvedAccent != null) {
            resolvedAccent.copy(alpha = if (ext.isDark) 0.13f else 0.10f)
        } else {
            ext.recessedSurface.copy(alpha = if (ext.isDark) 0.72f else 0.65f)
        },
        label = "quickActionBg"
    )
    val borderColor = resolvedAccent?.copy(alpha = if (ext.isDark) 0.42f else 0.35f) ?: ext.cardBorder
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
        resolvedAccent != null -> if (ext.isDark) resolvedAccent else MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(bg)
            .border(0.75.dp, borderColor, RoundedCornerShape(9.dp))
            .tvFocusHighlight(9)
            .bouncyClickable(enabled = enabled, pressedScale = 0.94f, onClick = onClick)
            .padding(horizontal = 8.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier
                .size(14.dp)
                .graphicsLayer { rotationZ = iconRotation }
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.5.sp),
            fontWeight = if (resolvedAccent != null) FontWeight.SemiBold else FontWeight.Medium,
            color = contentColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ProfileActionsHudDialog(
    profile: Profile,
    onDismiss: () -> Unit,
    onQuickYaml: () -> Unit,
    onBrowseFiles: () -> Unit,
    onEditProperties: () -> Unit,
    onOpenExtendedOverride: () -> Unit,
    onUpdate: () -> Unit,
    onDuplicate: () -> Unit,
    onShareQr: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val ext = LocalCmfaColors.current
    val typeLabel = remember(profile.type, context) { profile.type.profileTypeToString(context) }
    val canUpdate = profile.imported && profile.type != Profile.Type.File
    val canShareQr = profile.imported && profile.type == Profile.Type.Url && profile.source.isNotBlank()
    val canOpenYaml = profile.type == Profile.Type.File || profile.imported

    HudComposeDialog(onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudIconBadge(icon = Icons.Rounded.Description, tint = ext.accentCyan)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = profile.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(DesignR.string.opt_profiles_menu_title),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        HudTechBadge(text = typeLabel, accent = ext.accentCyan)
                    }
                }
            }

            HudGlassSurface(
                cornerRadius = 13.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (canOpenYaml) {
                        ProfileMenuActionRow(
                            icon = Icons.Rounded.Code,
                            title = if (profile.type == Profile.Type.File) {
                                stringResource(DesignR.string.opt_profiles_btn_edit_yaml)
                            } else {
                                stringResource(DesignR.string.opt_profiles_btn_view_yaml)
                            },
                            tint = ext.accentCyan,
                            showDivider = true,
                            onClick = onQuickYaml,
                        )
                    }
                    ProfileMenuActionRow(
                        icon = Icons.Rounded.FolderOpen,
                        title = stringResource(DesignR.string.browse_files),
                        showDivider = true,
                        onClick = onBrowseFiles,
                    )
                    ProfileMenuActionRow(
                        icon = Icons.Rounded.Tune,
                        title = stringResource(DesignR.string.edit),
                        showDivider = true,
                        onClick = onEditProperties,
                    )
                    ProfileMenuActionRow(
                        icon = Icons.Rounded.AutoFixHigh,
                        title = stringResource(DesignR.string.opt_extended_override),
                        showDivider = true,
                        onClick = onOpenExtendedOverride,
                    )
                    if (canUpdate) {
                        ProfileMenuActionRow(
                            icon = Icons.Rounded.Sync,
                            title = stringResource(DesignR.string.update),
                            showDivider = true,
                            onClick = onUpdate,
                        )
                    }
                    if (profile.imported) {
                        ProfileMenuActionRow(
                            icon = Icons.Rounded.ContentCopy,
                            title = if (profile.type == Profile.Type.Url) {
                                stringResource(DesignR.string.opt_profiles_duplicate_editable)
                            } else {
                                stringResource(DesignR.string.duplicate)
                            },
                            showDivider = true,
                            onClick = onDuplicate,
                        )
                    }
                    if (canShareQr) {
                        ProfileMenuActionRow(
                            icon = Icons.Rounded.QrCode2,
                            title = stringResource(DesignR.string.share_qr_code),
                            showDivider = true,
                            onClick = onShareQr,
                        )
                    }
                    ProfileMenuActionRow(
                        icon = Icons.Rounded.DeleteOutline,
                        title = stringResource(DesignR.string.delete),
                        tint = ext.danger,
                        showDivider = false,
                        onClick = onDelete,
                    )
                }
            }

            HudModalSecondaryButton(
                text = stringResource(DesignR.string.close),
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun ProfileMenuActionRow(
    icon: ImageVector,
    title: String,
    showDivider: Boolean,
    onClick: () -> Unit,
    tint: Color? = null,
) {
    val ext = LocalCmfaColors.current
    val resolvedColor = tint ?: MaterialTheme.colorScheme.onSurface
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .tvFocusHighlight(10)
                .bouncyClickable(pressedScale = 0.985f, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint ?: if (ext.isDark) ext.accentCyan.copy(alpha = 0.85f) else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(19.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                color = resolvedColor,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f),
                modifier = Modifier.size(17.dp)
            )
        }
        if (showDivider) {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = ext.cardBorder,
                modifier = Modifier.padding(horizontal = 14.dp)
            )
        }
    }
}

@Composable
private fun ProfileQrHudDialog(
    profile: Profile,
    onCopyUrl: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    var qrBitmap by remember(profile.source) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(profile.source) {
        qrBitmap = withContext(Dispatchers.Default) {
            generateHudQrBitmap(profile.source, 640)
        }
    }

    HudComposeDialog(onDismissRequest = onDismiss) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = stringResource(DesignR.string.share_qr_code),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = profile.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = ext.accentCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            HudQrScannerBay(bitmap = qrBitmap, size = 216.dp)

            Text(
                text = profile.source,
                style = HudMonoTextStyle.copy(fontSize = 10.5.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(9.dp))
                    .background(ext.recessedSurface.copy(alpha = 0.7f))
                    .border(0.6.dp, ext.cardBorder, RoundedCornerShape(9.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.opt_profiles_copy_url),
                    icon = Icons.Rounded.ContentCopy,
                    onClick = onCopyUrl,
                    modifier = Modifier.weight(1f)
                )
                HudModalPrimaryButton(
                    text = stringResource(DesignR.string.close),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun ProfileDeleteConfirmDialog(
    profile: Profile,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = LocalCmfaColors.current

    HudComposeDialog(
        onDismissRequest = onDismiss,
        accentColor = ext.danger,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                HudIconBadge(icon = Icons.Rounded.DeleteOutline, tint = ext.danger)
                Text(
                    text = stringResource(DesignR.string.opt_profiles_delete_confirm_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Text(
                text = stringResource(DesignR.string.opt_profiles_delete_confirm_msg, profile.name),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                HudModalSecondaryButton(
                    text = stringResource(DesignR.string.cancel),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                HudModalPrimaryButton(
                    text = stringResource(DesignR.string.delete),
                    icon = Icons.Rounded.DeleteOutline,
                    accentColor = ext.danger,
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}
