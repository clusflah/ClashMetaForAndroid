package com.github.kr328.clash

import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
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
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.RuleFolder
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.kr328.clash.core.model.Provider
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ProvidersActivity : BaseComposeActivity() {

    private var providers by mutableStateOf<List<Provider>>(emptyList())
    private var updatingKeys = mutableStateMapOf<String, Boolean>()
    private var nowTickMs by mutableLongStateOf(System.currentTimeMillis())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            CmfaTheme {
                ProvidersHudScreen(
                    providers = providers,
                    updatingKeys = updatingKeys,
                    nowMs = nowTickMs,
                    onBack = { finish() },
                    onUpdateOne = ::updateSingleProvider,
                    onUpdateAll = ::updateAllProviders
                )
            }
        }

        reloadProviders()

        launch {
            while (isActive) {
                delay(30_000)
                if (isActivityStarted) {
                    nowTickMs = System.currentTimeMillis()
                }
            }
        }
    }

    override fun onProfileLoaded() {
        reloadProviders()
    }

    private fun providerKey(p: Provider): String = "${p.type.name}:${p.name}"

    private fun reloadProviders() {
        launch {
            providers = runCatching {
                withClash { queryProviders().sorted() }
            }.getOrDefault(emptyList())
            nowTickMs = System.currentTimeMillis()
        }
    }

    private fun updateSingleProvider(provider: Provider) {
        if (provider.vehicleType == Provider.VehicleType.Inline) return
        val key = providerKey(provider)
        if (updatingKeys[key] == true) return
        updatingKeys[key] = true
        launch {
            try {
                withClash { updateProvider(provider.type, provider.name) }
                reloadProviders()
            } catch (e: Exception) {
                Toast.makeText(
                    this@ProvidersActivity,
                    getString(DesignR.string.format_update_provider_failure, provider.name, e.message ?: ""),
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                updatingKeys.remove(key)
            }
        }
    }

    private fun updateAllProviders() {
        providers
            .filter { it.vehicleType != Provider.VehicleType.Inline }
            .forEach(::updateSingleProvider)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProvidersHudScreen(
    providers: List<Provider>,
    updatingKeys: Map<String, Boolean>,
    nowMs: Long,
    onBack: () -> Unit,
    onUpdateOne: (Provider) -> Unit,
    onUpdateAll: () -> Unit,
) {
    val ext = LocalCmfaColors.current
    val firstFocus = remember { FocusRequester() }
    val anyUpdatable = remember(providers) {
        providers.any { it.vehicleType != Provider.VehicleType.Inline }
    }

    HudBackground(active = providers.isNotEmpty()) {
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
                        Column {
                            Text(
                                text = stringResource(DesignR.string.opt_tile_providers),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${providers.size} PROVIDERS",
                                style = HudMonoTextStyle.copy(fontSize = 10.5.sp, letterSpacing = 0.6.sp),
                                color = ext.accentCyan
                            )
                        }
                    },
                    actions = {
                        if (anyUpdatable) {
                            HudFilterPill(
                                label = stringResource(DesignR.string.opt_providers_update_all),
                                selected = true,
                                onClick = onUpdateAll,
                                leadingIcon = Icons.Rounded.Sync,
                                accentColor = ext.accentCyan,
                                modifier = Modifier.padding(end = 12.dp)
                            )
                        }
                    }
                )
            }
        ) { padding ->
            if (providers.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                ) {
                    Text(
                        text = stringResource(DesignR.string.opt_providers_empty),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                ) {
                    itemsIndexed(providers, key = { _, p -> "${p.type.name}:${p.name}" }) { index, provider ->
                        val isUpdating = updatingKeys["${provider.type.name}:${provider.name}"] == true
                        val updatable = provider.vehicleType != Provider.VehicleType.Inline
                        val elapsedText = formatProviderElapsed(provider.updatedAt, nowMs)

                        HudGlassSurface(
                            cornerRadius = 14.dp,
                            highlighted = isUpdating,
                            modifier = Modifier
                                .fillMaxWidth()
                                .tvFocusHighlight(14)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp)
                            ) {
                                HudIconBadge(
                                    icon = if (provider.type == Provider.Type.Rule) {
                                        Icons.Rounded.RuleFolder
                                    } else {
                                        Icons.Rounded.Hub
                                    },
                                    tint = if (provider.type == Provider.Type.Rule) ext.accentViolet else ext.accentCyan
                                )

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(
                                        text = provider.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        HudTechBadge(
                                            text = provider.vehicleType.name,
                                            accent = ext.accentCyan
                                        )
                                        HudTechBadge(
                                            text = if (provider.type == Provider.Type.Rule) "RULESET" else "PROXYSET",
                                            accent = ext.accentViolet
                                        )
                                        Text(
                                            text = elapsedText,
                                            style = HudMonoTextStyle.copy(fontSize = 10.5.sp),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                if (updatable) {
                                    SpinningRefreshOrbButton(
                                        spinning = isUpdating,
                                        onClick = { onUpdateOne(provider) },
                                        modifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier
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

@Composable
private fun SpinningRefreshOrbButton(
    spinning: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = LocalCmfaColors.current
    val angle = if (spinning) {
        val infinite = rememberInfiniteTransition(label = "providerSyncSpin")
        val anim by infinite.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "spinDeg"
        )
        anim
    } else 0f

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(
                if (spinning) ext.accentCyan.copy(alpha = 0.16f) else ext.recessedSurface
            )
            .border(
                0.8.dp,
                if (spinning) ext.accentCyan.copy(alpha = 0.65f) else ext.cardBorder,
                CircleShape
            )
            .tvFocusHighlight(17)
            .bouncyClickable(enabled = !spinning, pressedScale = 0.90f, onClick = onClick)
    ) {
        Icon(
            imageVector = Icons.Rounded.Sync,
            contentDescription = null,
            tint = if (spinning) ext.accentCyan else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .size(17.dp)
                .graphicsLayer {
                    rotationZ = if (spinning) angle else 0f
                }
        )
    }
}

@Composable
private fun formatProviderElapsed(updatedAt: Long, nowMs: Long): String {
    if (updatedAt <= 0L) return "—"
    val diffMin = ((nowMs - updatedAt).coerceAtLeast(0L)) / 60_000L
    return when {
        diffMin < 1L -> stringResource(DesignR.string.opt_providers_just_now)
        diffMin < 60L -> stringResource(DesignR.string.opt_providers_mins_ago, diffMin.toInt())
        diffMin < 1440L -> stringResource(DesignR.string.opt_providers_hours_ago, (diffMin / 60L).toInt())
        else -> stringResource(DesignR.string.opt_providers_days_ago, (diffMin / 1440L).toInt())
    }
}
