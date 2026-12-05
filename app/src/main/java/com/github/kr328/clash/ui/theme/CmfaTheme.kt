package com.github.kr328.clash.ui.theme

import android.graphics.Bitmap as AndroidBitmap
import android.graphics.BitmapShader
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.Shader
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.github.kr328.clash.common.util.TvDeviceInfo
import com.github.kr328.clash.design.model.DarkMode
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.util.TvCompat
import kotlinx.coroutines.delay

/**
 * Route A (Dark): Deep Space Glassmorphism HUD (Linear / Raycast inspired)
 * Converged high-energy cold palette: Cyber Cyan (#00E5FF) & Electric Violet (#7C3AED).
 */
private val HudDarkColorScheme = darkColorScheme(
    primary = Color(0xFF00E5FF),
    onPrimary = Color(0xFF031720),
    primaryContainer = Color(0xFF0B2738),
    onPrimaryContainer = Color(0xFFCCF7FF),
    secondary = Color(0xFF8B5CF6),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFF1F1B3A),
    onSecondaryContainer = Color(0xFFDDD6FE),
    tertiary = Color(0xFF10B981),
    onTertiary = Color(0xFF022C22),
    tertiaryContainer = Color(0xFF0A2E25),
    onTertiaryContainer = Color(0xFFA7F3D0),
    background = Color(0xFF080B12),
    onBackground = Color(0xFFEFF4FB),
    surface = Color(0xFF080B12),
    onSurface = Color(0xFFEFF4FB),
    surfaceVariant = Color(0xFF121927),
    onSurfaceVariant = Color(0xFF9FB0CB),
    outline = Color(0xFF3F516B),
    outlineVariant = Color(0xFF1E293B),
    error = Color(0xFFF43F5E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFF3A101B),
    onErrorContainer = Color(0xFFFFD6DE),
)

/**
 * Route B (Light): Technical Cold Silver Industrial HUD (Nothing OS / Precision Instrument inspired)
 * Converged metallic silver-gray canvas + crisp monochrome + Electric Blue & Tech Cyan accents.
 */
private val HudLightColorScheme = lightColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF0F2557),
    secondary = Color(0xFF6366F1),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE0E7FF),
    onSecondaryContainer = Color(0xFF1E1B4B),
    tertiary = Color(0xFF059669),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD1FAE5),
    onTertiaryContainer = Color(0xFF064E3B),
    background = Color(0xFFEAEFF5),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFEAEFF5),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFDFE6F0),
    onSurfaceVariant = Color(0xFF526075),
    outline = Color(0xFF94A3B8),
    outlineVariant = Color(0xFFCBD5E1),
    error = Color(0xFFE11D48),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFE4E6),
    onErrorContainer = Color(0xFF881337),
)

@Immutable
data class CmfaExtendedColors(
    val isDark: Boolean,
    val canvasBg: Color,
    val cardSurface: Color,
    val cardSurfaceElevated: Color,
    val recessedSurface: Color,
    val cardBorder: Color,
    val borderHighlightStart: Color,
    val borderHighlightEnd: Color,
    val accentCyan: Color,
    val accentViolet: Color,
    val techAccent: Color,
    val reticleColor: Color,
    val terminalBg: Color,
    val terminalDivider: Color,
    val success: Color,
    val successContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val danger: Color,
)

private val DarkExtendedColors = CmfaExtendedColors(
    isDark = true,
    canvasBg = Color(0xFF080B12),
    cardSurface = Color(0xFF111827).copy(alpha = 0.72f),
    cardSurfaceElevated = Color(0xFF151F32).copy(alpha = 0.84f),
    recessedSurface = Color(0xFF0A0F1A),
    cardBorder = Color.White.copy(alpha = 0.08f),
    borderHighlightStart = Color.White.copy(alpha = 0.19f),
    borderHighlightEnd = Color.White.copy(alpha = 0.02f),
    accentCyan = Color(0xFF00E5FF),
    accentViolet = Color(0xFF7C3AED),
    techAccent = Color(0xFF00E5FF),
    reticleColor = Color(0xFF00E5FF).copy(alpha = 0.42f),
    terminalBg = Color(0xFF060910),
    terminalDivider = Color.White.copy(alpha = 0.06f),
    success = Color(0xFF10B981),
    successContainer = Color(0xFF0A2E25),
    warning = Color(0xFFF59E0B),
    warningContainer = Color(0xFF332309),
    danger = Color(0xFFF43F5E),
)

private val LightExtendedColors = CmfaExtendedColors(
    isDark = false,
    canvasBg = Color(0xFFEAEFF5),
    cardSurface = Color(0xFFFFFFFF).copy(alpha = 0.84f),
    cardSurfaceElevated = Color(0xFFFFFFFF).copy(alpha = 0.94f),
    recessedSurface = Color(0xFFDFE6F0),
    cardBorder = Color(0xFF64748B).copy(alpha = 0.16f),
    borderHighlightStart = Color(0xFFFFFFFF).copy(alpha = 0.95f),
    borderHighlightEnd = Color(0xFF64748B).copy(alpha = 0.22f),
    accentCyan = Color(0xFF0284C7),
    accentViolet = Color(0xFF6366F1),
    techAccent = Color(0xFF2563EB),
    reticleColor = Color(0xFF2563EB).copy(alpha = 0.40f),
    terminalBg = Color(0xFF0C1220),
    terminalDivider = Color.White.copy(alpha = 0.08f),
    success = Color(0xFF059669),
    successContainer = Color(0xFFD1FAE5),
    warning = Color(0xFFD97706),
    warningContainer = Color(0xFFFEF3C7),
    danger = Color(0xFFE11D48),
)

val LocalCmfaColors = staticCompositionLocalOf { DarkExtendedColors }

/**
 * Tracks live D-Pad remote usage across Compose activities so even non-Leanback AOSP TV boxes
 * get TV confirm-to-edit input behavior automatically, while touch phones remain 1-tap native.
 */
object TvComposeSession {
    var dpadActive by mutableStateOf(TvCompat.dpadSessionActive)
}

val LocalTvConfirmEditMode = compositionLocalOf { false }

/** Tabular monospace style so rapid speed/latency updates never jitter horizontally. */
val HudMonoTextStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontFeatureSettings = "tnum",
)

@Composable
fun CmfaTheme(
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val darkMode = remember(context) { UiStore(context).darkMode }
    val isTvHardware = remember(context) { TvDeviceInfo.isTelevisionHardware(context) }
    val tvConfirmEdit = isTvHardware || TvComposeSession.dpadActive
    val useDark = when (darkMode) {
        DarkMode.Auto -> isSystemInDarkTheme()
        DarkMode.ForceLight -> false
        DarkMode.ForceDark -> true
    }

    val colorScheme = if (useDark) HudDarkColorScheme else HudLightColorScheme
    val extendedColors = remember(useDark) {
        if (useDark) DarkExtendedColors else LightExtendedColors
    }

    CompositionLocalProvider(
        LocalCmfaColors provides extendedColors,
        LocalTvConfirmEditMode provides tvConfirmEdit,
    ) {
        MaterialTheme(colorScheme = colorScheme) {
            // Ensure Text/Icon inside transparent Scaffolds & custom HUD Boxes inherit onSurface
            // instead of Material3's default Color.Black in dark mode.
            CompositionLocalProvider(
                LocalContentColor provides colorScheme.onSurface,
                content = content
            )
        }
    }
}

@Composable
fun cmfaCardBorder(highlighted: Boolean = false): BorderStroke {
    val ext = LocalCmfaColors.current
    val brush = if (highlighted) {
        Brush.linearGradient(
            colors = listOf(
                ext.accentCyan.copy(alpha = if (ext.isDark) 0.58f else 0.55f),
                ext.accentViolet.copy(alpha = if (ext.isDark) 0.34f else 0.28f),
                ext.borderHighlightEnd,
            )
        )
    } else {
        Brush.linearGradient(
            colors = listOf(ext.borderHighlightStart, ext.borderHighlightEnd)
        )
    }
    return BorderStroke(1.dp, brush)
}

/**
 * Pre-bakes a repeating HUD dot-matrix tile into a tiny hardware-accelerated [BitmapShader] brush
 * so full-screen canvases and dialogs draw 1 tiled rect per frame instead of thousands of circles.
 */
@Composable
fun rememberHudDotMatrixBrush(
    isDark: Boolean,
    darkStepDp: Dp = 28.dp,
    lightStepDp: Dp = 20.dp,
    darkRadiusDp: Dp = 0.8.dp,
    lightRadiusDp: Dp = 0.85.dp,
    darkAlpha: Float = 0.03f,
    lightAlpha: Float = 0.10f,
): ShaderBrush {
    val density = LocalDensity.current
    return remember(
        isDark,
        density.density,
        darkStepDp,
        lightStepDp,
        darkRadiusDp,
        lightRadiusDp,
        darkAlpha,
        lightAlpha
    ) {
        val stepPx = with(density) { (if (isDark) darkStepDp else lightStepDp).roundToPx().coerceAtLeast(8) }
        val radiusPx = with(density) { (if (isDark) darkRadiusDp else lightRadiusDp).toPx().coerceAtLeast(1f) }
        val dotColorInt = if (isDark) {
            Color.White.copy(alpha = darkAlpha).toArgb()
        } else {
            Color(0xFF475569).copy(alpha = lightAlpha).toArgb()
        }
        val bmp = AndroidBitmap.createBitmap(stepPx, stepPx, AndroidBitmap.Config.ARGB_8888)
        val c = AndroidCanvas(bmp)
        val p = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            color = dotColorInt
            style = AndroidPaint.Style.FILL
        }
        val center = stepPx * 0.5f
        c.drawCircle(center, center, radiusPx, p)
        ShaderBrush(BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT))
    }
}

/**
 * Full-screen futuristic canvas:
 * - Dark mode: Deep space #080B12 + soft radial Cyber Cyan / Electric Violet ambient glow orbs + subtle micro-grid.
 * - Light mode: Cool metallic silver #EAEFF5 + Nothing-OS style precision dot matrix + faint electric glow.
 */
@Composable
fun HudBackground(
    active: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val ext = LocalCmfaColors.current
    val glowAlpha by animateFloatAsState(
        targetValue = if (active) 1f else 0.35f,
        animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
        label = "ambientGlow"
    )

    val dotMatrixBrush = rememberHudDotMatrixBrush(isDark = ext.isDark)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ext.canvasBg)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            if (ext.isDark) {
                // Top-left cyan ambient orb
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            ext.accentCyan.copy(alpha = 0.14f * glowAlpha),
                            Color.Transparent
                        ),
                        center = Offset(w * 0.15f, h * 0.08f),
                        radius = w * 0.95f
                    ),
                    radius = w * 0.95f,
                    center = Offset(w * 0.15f, h * 0.08f)
                )
                // Mid-right electric violet ambient orb
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            ext.accentViolet.copy(alpha = 0.13f * glowAlpha),
                            Color.Transparent
                        ),
                        center = Offset(w * 0.92f, h * 0.32f),
                        radius = w * 0.85f
                    ),
                    radius = w * 0.85f,
                    center = Offset(w * 0.92f, h * 0.32f)
                )
            } else {
                // Light mode Route B: Cold metallic silver + precision dot matrix + faint electric glow
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            ext.techAccent.copy(alpha = 0.11f * glowAlpha),
                            Color.Transparent
                        ),
                        center = Offset(w * 0.18f, h * 0.06f),
                        radius = w * 0.85f
                    ),
                    radius = w * 0.85f,
                    center = Offset(w * 0.18f, h * 0.06f)
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            ext.accentViolet.copy(alpha = 0.07f * glowAlpha),
                            Color.Transparent
                        ),
                        center = Offset(w * 0.88f, h * 0.28f),
                        radius = w * 0.75f
                    ),
                    radius = w * 0.75f,
                    center = Offset(w * 0.88f, h * 0.28f)
                )
            }

            drawRect(brush = dotMatrixBrush)
        }

        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            content()
        }
    }
}

/**
 * Curved HUD corner arcs that hug the exact rounded corner geometry without clashing with rounded borders.
 */
fun Modifier.hudCornerReticles(
    color: Color,
    cornerRadius: Dp = 14.dp,
    tailLength: Dp = 6.dp,
    strokeWidth: Dp = 1.4.dp,
): Modifier = this.drawWithContent {
    drawContent()
    val sw = strokeWidth.toPx()
    val inset = sw * 0.6f
    val r = (cornerRadius.toPx() - inset).coerceAtLeast(4f)
    val d = r * 2f
    val tail = tailLength.toPx()
    val w = size.width
    val h = size.height
    val stroke = Stroke(width = sw, cap = StrokeCap.Round)

    // Top-left curved bracket
    drawArc(color, 180f, 90f, false, Offset(inset, inset), Size(d, d), style = stroke)
    drawLine(color, Offset(inset + r, inset), Offset(inset + r + tail, inset), sw, StrokeCap.Round)
    drawLine(color, Offset(inset, inset + r), Offset(inset, inset + r + tail), sw, StrokeCap.Round)

    // Top-right curved bracket
    drawArc(color, 270f, 90f, false, Offset(w - inset - d, inset), Size(d, d), style = stroke)
    drawLine(color, Offset(w - inset - r - tail, inset), Offset(w - inset - r, inset), sw, StrokeCap.Round)
    drawLine(color, Offset(w - inset, inset + r), Offset(w - inset, inset + r + tail), sw, StrokeCap.Round)

    // Bottom-left curved bracket
    drawArc(color, 90f, 90f, false, Offset(inset, h - inset - d), Size(d, d), style = stroke)
    drawLine(color, Offset(inset + r, h - inset), Offset(inset + r + tail, h - inset), sw, StrokeCap.Round)
    drawLine(color, Offset(inset, h - inset - r - tail), Offset(inset, h - inset - r), sw, StrokeCap.Round)

    // Bottom-right curved bracket
    drawArc(color, 0f, 90f, false, Offset(w - inset - d, h - inset - d), Size(d, d), style = stroke)
    drawLine(color, Offset(w - inset - r - tail, h - inset), Offset(w - inset - r, h - inset), sw, StrokeCap.Round)
    drawLine(color, Offset(w - inset, h - inset - r - tail), Offset(w - inset, h - inset - r), sw, StrokeCap.Round)
}

/**
 * Translucent HUD panel with 1px linear-gradient specular edge border (no chunky solid borders).
 */
@Composable
fun HudGlassSurface(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 14.dp,
    highlighted: Boolean = false,
    elevated: Boolean = false,
    showReticles: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val ext = LocalCmfaColors.current
    val shape = RoundedCornerShape(cornerRadius)
    val bg = if (elevated) ext.cardSurfaceElevated else ext.cardSurface
    val border = cmfaCardBorder(highlighted = highlighted)

    Box(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .border(border, shape)
            .then(
                if (showReticles) Modifier.hudCornerReticles(
                    color = if (highlighted) ext.accentCyan.copy(alpha = 0.65f) else ext.reticleColor,
                    cornerRadius = cornerRadius
                ) else Modifier
            ),
        content = content
    )
}

/**
 * Modern flat capsule HUD toggle switch (replaces legacy skinny-track big-ball switch).
 */
@Composable
fun HudSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val ext = LocalCmfaColors.current
    val trackColor by animateColorAsState(
        targetValue = when {
            !enabled && checked -> ext.accentCyan.copy(alpha = 0.30f)
            !enabled -> ext.recessedSurface.copy(alpha = 0.6f)
            checked -> if (ext.isDark) ext.accentCyan.copy(alpha = 0.85f) else MaterialTheme.colorScheme.primary
            else -> ext.recessedSurface
        },
        label = "hudSwitchTrack"
    )
    val borderColor by animateColorAsState(
        targetValue = if (checked) ext.accentCyan.copy(alpha = 0.65f) else ext.cardBorder,
        label = "hudSwitchBorder"
    )
    val thumbColor by animateColorAsState(
        targetValue = when {
            checked -> if (ext.isDark) Color(0xFF04131A) else Color.White
            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 0.80f else 0.40f)
        },
        label = "hudSwitchThumb"
    )
    val thumbBias by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "hudSwitchThumbPos"
    )

    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .width(46.dp)
            .height(26.dp)
            .clip(CircleShape)
            .background(trackColor)
            .border(1.dp, borderColor, CircleShape)
            .tvFocusHighlight(13)
            .bouncyClickable(enabled = enabled, pressedScale = 0.92f) {
                onCheckedChange(!checked)
            }
            .padding(horizontal = 3.dp)
    ) {
        val maxTravelDp = 20.dp
        Box(
            modifier = Modifier
                .offset { IntOffset((maxTravelDp.toPx() * thumbBias).roundToInt(), 0) }
                .size(20.dp)
                .clip(CircleShape)
                .background(thumbColor)
        )
    }
}

/**
 * Unified cold-light linear icon badge used across Dashboard & Inset Grouped Settings cards.
 */
@Composable
fun HudIconBadge(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    tint: Color? = null,
) {
    val ext = LocalCmfaColors.current
    val resolvedTint = tint ?: if (ext.isDark) ext.accentCyan.copy(alpha = 0.88f) else MaterialTheme.colorScheme.primary
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(34.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(ext.recessedSurface)
            .border(0.8.dp, ext.cardBorder, RoundedCornerShape(9.dp))
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = resolvedTint,
            modifier = Modifier.size(18.dp)
        )
    }
}

/**
 * Inset Grouped HUD card container for modern Settings screens.
 */
@Composable
fun HudPreferenceGroup(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val ext = LocalCmfaColors.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (ext.isDark) ext.accentCyan.copy(alpha = 0.85f) else MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        HudGlassSurface(
            cornerRadius = 14.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                content = content
            )
        }
    }
}

/**
 * Standard Inset Grouped preference row (supports switch, value dialog, or navigation chevron).
 */
@Composable
fun HudPreferenceRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    enabled: Boolean = true,
    showDivider: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val ext = LocalCmfaColors.current
    val contentAlpha = if (enabled) 1f else 0.45f
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .tvFocusHighlight(12)
                .then(
                    if (onClick != null && enabled) {
                        Modifier.bouncyClickable(pressedScale = 0.985f, onClick = onClick)
                    } else Modifier
                )
                .padding(horizontal = 14.dp, vertical = 13.dp)
                .graphicsLayer { alpha = contentAlpha }
        ) {
            HudIconBadge(icon = icon)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (trailing != null) {
                trailing()
            } else if (onClick != null) {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        if (showDivider) {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = ext.cardBorder,
                modifier = Modifier.padding(start = 60.dp, end = 14.dp)
            )
        }
    }
}

/**
 * Borderless recessed HUD search bar (replaces heavy form-style OutlinedTextField).
 * On TV / D-Pad sessions, moving focus onto the bar highlights it without popping up the IME
 * until the user explicitly presses Confirm (DPAD_CENTER / ENTER / BUTTON_A).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HudSearchBar(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    clearDescription: String,
    modifier: Modifier = Modifier,
) {
    val ext = LocalCmfaColors.current
    var directFocused by remember { mutableStateOf(false) }
    val tvMode = LocalTvConfirmEditMode.current && !directFocused
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val imeVisible = WindowInsets.isImeVisible

    var editing by remember { mutableStateOf(false) }
    var outerFocused by remember { mutableStateOf(false) }
    var confirmDown by remember { mutableStateOf(false) }
    var hadInnerFocus by remember(editing) { mutableStateOf(false) }
    var sawImeOpen by remember(editing) { mutableStateOf(false) }

    val outerFocusRequester = remember { FocusRequester() }
    val innerFocusRequester = remember { FocusRequester() }
    val interactionSource = remember { MutableInteractionSource() }
    val innerFocused by interactionSource.collectIsFocusedAsState()

    LaunchedEffect(editing) {
        if (editing && tvMode) {
            delay(16)
            runCatching { innerFocusRequester.requestFocus() }
            keyboardController?.show()
        }
    }

    LaunchedEffect(editing, imeVisible) {
        if (!tvMode || !editing) return@LaunchedEffect
        if (imeVisible) {
            sawImeOpen = true
        } else if (sawImeOpen) {
            editing = false
            runCatching { outerFocusRequester.requestFocus() }
        }
    }

    val visuallyFocused = innerFocused || (tvMode && outerFocused)
    val borderWidth = if (tvMode && outerFocused && !editing) 1.8.dp else 1.dp
    val borderColor by animateColorAsState(
        targetValue = if (visuallyFocused) ext.accentCyan.copy(alpha = if (tvMode && outerFocused) 0.9f else 0.65f) else ext.cardBorder,
        label = "searchBorder"
    )

    val rowModifier = if (tvMode) {
        modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(ext.recessedSurface)
            .border(borderWidth, borderColor, RoundedCornerShape(12.dp))
            .focusRequester(outerFocusRequester)
            .onFocusChanged { outerFocused = it.isFocused }
            .onPreviewKeyEvent { event ->
                if (!editing && outerFocused && isTvConfirmKeyCode(event.nativeKeyEvent.keyCode)) {
                    when (event.type) {
                        KeyEventType.KeyDown -> {
                            confirmDown = true
                            true
                        }
                        KeyEventType.KeyUp -> {
                            if (confirmDown) {
                                confirmDown = false
                                editing = true
                            }
                            true
                        }
                        else -> false
                    }
                } else {
                    false
                }
            }
            .pointerInput(editing) {
                if (!editing) {
                    detectTapGestures { editing = true }
                }
            }
            .focusable()
            .padding(horizontal = 12.dp)
    } else {
        modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(ext.recessedSurface)
            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = rowModifier
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = if (visuallyFocused) ext.accentCyan else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                interactionSource = interactionSource,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        keyboardController?.hide()
                        if (tvMode) {
                            editing = false
                            runCatching { outerFocusRequester.requestFocus() }
                        }
                    },
                    onDone = {
                        keyboardController?.hide()
                        if (tvMode) {
                            editing = false
                            runCatching { outerFocusRequester.requestFocus() }
                        }
                    }
                ),
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface
                ),
                cursorBrush = SolidColor(ext.accentCyan),
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (tvMode) {
                            Modifier
                                .focusRequester(innerFocusRequester)
                                .focusProperties { canFocus = editing }
                                .onFocusChanged { st ->
                                    if (st.isFocused) {
                                        hadInnerFocus = true
                                    } else if (hadInnerFocus && editing) {
                                        editing = false
                                    }
                                }
                                .onPreviewKeyEvent { event ->
                                    if (event.type == KeyEventType.KeyDown) {
                                        when (event.nativeKeyEvent.keyCode) {
                                            NativeKeyEvent.KEYCODE_DPAD_DOWN -> {
                                                keyboardController?.hide()
                                                editing = false
                                                focusManager.moveFocus(FocusDirection.Down)
                                                true
                                            }
                                            NativeKeyEvent.KEYCODE_DPAD_UP -> {
                                                keyboardController?.hide()
                                                editing = false
                                                focusManager.moveFocus(FocusDirection.Up)
                                                true
                                            }
                                            NativeKeyEvent.KEYCODE_ESCAPE -> {
                                                keyboardController?.hide()
                                                editing = false
                                                runCatching { outerFocusRequester.requestFocus() }
                                                true
                                            }
                                            else -> false
                                        }
                                    } else false
                                }
                        } else {
                            Modifier
                                .onFocusChanged { directFocused = it.hasFocus }
                                .tvDpadEscapeField()
                        }
                    )
            )
        }
        if (value.isNotEmpty()) {
            IconButton(
                onClick = { onValueChange("") },
                modifier = Modifier
                    .size(28.dp)
                    .tvFocusHighlight(14)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = clearDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

/**
 * TV-friendly drop-in replacement for Material3 [OutlinedTextField].
 * - On phones (touch): delegates directly to native [OutlinedTextField] with zero extra taps.
 * - On Android TV / D-Pad navigation: moving the D-Pad cursor onto the field highlights its border
 *   without popping up the fullscreen/on-screen IME. Pressing Confirm (OK / Enter) activates editing
 *   and opens the IME; dismissing the IME or pressing Done cleanly exits editing mode.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvOutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    shape: Shape = RoundedCornerShape(12.dp),
    colors: TextFieldColors? = null,
) {
    var directFocused by remember { mutableStateOf(false) }
    val tvMode = LocalTvConfirmEditMode.current && !directFocused
    if (!tvMode || !enabled || readOnly) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier.onFocusChanged { directFocused = it.hasFocus },
            enabled = enabled,
            readOnly = readOnly,
            textStyle = textStyle,
            label = label,
            placeholder = placeholder,
            leadingIcon = leadingIcon,
            trailingIcon = trailingIcon,
            supportingText = supportingText,
            isError = isError,
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            singleLine = singleLine,
            maxLines = maxLines,
            minLines = minLines,
            shape = shape,
            colors = colors ?: OutlinedTextFieldDefaults.colors(),
        )
        return
    }

    val ext = LocalCmfaColors.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val imeVisible = WindowInsets.isImeVisible

    var editing by remember { mutableStateOf(false) }
    var outerFocused by remember { mutableStateOf(false) }
    var confirmDown by remember { mutableStateOf(false) }
    var hadInnerFocus by remember(editing) { mutableStateOf(false) }
    var sawImeOpen by remember(editing) { mutableStateOf(false) }

    val outerFocusRequester = remember { FocusRequester() }
    val innerFocusRequester = remember { FocusRequester() }

    LaunchedEffect(editing) {
        if (editing) {
            delay(16)
            runCatching { innerFocusRequester.requestFocus() }
            keyboardController?.show()
        }
    }

    LaunchedEffect(editing, imeVisible) {
        if (!editing) return@LaunchedEffect
        if (imeVisible) {
            sawImeOpen = true
        } else if (sawImeOpen) {
            editing = false
            runCatching { outerFocusRequester.requestFocus() }
        }
    }

    val resolvedKeyboardOptions = if (singleLine &&
        (keyboardOptions.imeAction == ImeAction.Default || keyboardOptions.imeAction == ImeAction.Unspecified)
    ) {
        keyboardOptions.copy(imeAction = ImeAction.Done)
    } else {
        keyboardOptions
    }

    val finishEdit: () -> Unit = {
        keyboardController?.hide()
        editing = false
        runCatching { outerFocusRequester.requestFocus() }
    }

    val resolvedKeyboardActions = KeyboardActions(
        onDone = {
            keyboardActions.onDone?.invoke(this)
            finishEdit()
        },
        onGo = {
            keyboardActions.onGo?.invoke(this)
            finishEdit()
        },
        onNext = {
            keyboardActions.onNext?.invoke(this)
            finishEdit()
        },
        onSearch = {
            keyboardActions.onSearch?.invoke(this)
            finishEdit()
        },
        onSend = {
            keyboardActions.onSend?.invoke(this)
            finishEdit()
        },
        onPrevious = keyboardActions.onPrevious,
    )

    val effectiveColors = if (outerFocused && !editing) {
        OutlinedTextFieldDefaults.colors(
            unfocusedBorderColor = if (isError) ext.danger else ext.accentCyan,
            unfocusedLabelColor = if (isError) ext.danger else ext.accentCyan,
        )
    } else {
        colors ?: OutlinedTextFieldDefaults.colors()
    }

    Box(
        modifier = modifier
            .focusRequester(outerFocusRequester)
            .onFocusChanged { outerFocused = it.isFocused }
            .onPreviewKeyEvent { event ->
                if (!editing && outerFocused && isTvConfirmKeyCode(event.nativeKeyEvent.keyCode)) {
                    when (event.type) {
                        KeyEventType.KeyDown -> {
                            confirmDown = true
                            true
                        }
                        KeyEventType.KeyUp -> {
                            if (confirmDown) {
                                confirmDown = false
                                editing = true
                            }
                            true
                        }
                        else -> false
                    }
                } else {
                    false
                }
            }
            .pointerInput(editing) {
                if (!editing) {
                    detectTapGestures { editing = true }
                }
            }
            .focusable()
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = true,
            readOnly = false,
            textStyle = textStyle,
            label = label,
            placeholder = placeholder,
            leadingIcon = leadingIcon,
            trailingIcon = trailingIcon,
            supportingText = supportingText,
            isError = isError,
            visualTransformation = visualTransformation,
            keyboardOptions = resolvedKeyboardOptions,
            keyboardActions = resolvedKeyboardActions,
            singleLine = singleLine,
            maxLines = maxLines,
            minLines = minLines,
            shape = shape,
            colors = effectiveColors,
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(innerFocusRequester)
                .focusProperties { canFocus = editing }
                .onFocusChanged { st ->
                    if (st.isFocused) {
                        hadInnerFocus = true
                    } else if (hadInnerFocus && editing) {
                        editing = false
                    }
                }
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown) {
                        when (event.nativeKeyEvent.keyCode) {
                            NativeKeyEvent.KEYCODE_DPAD_DOWN -> if (singleLine) {
                                keyboardController?.hide()
                                editing = false
                                focusManager.moveFocus(FocusDirection.Down)
                                true
                            } else false
                            NativeKeyEvent.KEYCODE_DPAD_UP -> if (singleLine) {
                                keyboardController?.hide()
                                editing = false
                                focusManager.moveFocus(FocusDirection.Up)
                                true
                            } else false
                            NativeKeyEvent.KEYCODE_ESCAPE -> {
                                finishEdit()
                                true
                            }
                            NativeKeyEvent.KEYCODE_BACK -> if (!imeVisible) {
                                finishEdit()
                                true
                            } else false
                            else -> false
                        }
                    } else false
                }
        )
    }
}

fun isTvConfirmKeyCode(keyCode: Int): Boolean {
    return keyCode == NativeKeyEvent.KEYCODE_DPAD_CENTER ||
        keyCode == NativeKeyEvent.KEYCODE_ENTER ||
        keyCode == NativeKeyEvent.KEYCODE_NUMPAD_ENTER ||
        keyCode == NativeKeyEvent.KEYCODE_BUTTON_A
}

/**
 * Recessed HUD filter pill with glowing hairline active border (replaces heavy outline FilterChip).
 */
@Composable
fun HudFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    accentColor: Color = LocalCmfaColors.current.accentCyan,
) {
    val ext = LocalCmfaColors.current
    val bg by animateColorAsState(
        targetValue = if (selected) accentColor.copy(alpha = if (ext.isDark) 0.14f else 0.12f)
        else ext.recessedSurface,
        label = "pillBg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) accentColor.copy(alpha = 0.65f) else ext.cardBorder,
        label = "pillBorder"
    )
    val textColor by animateColorAsState(
        targetValue = if (selected) {
            if (ext.isDark) accentColor else MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        label = "pillText"
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(1.dp, borderColor, RoundedCornerShape(10.dp))
            .tvFocusHighlight(10)
            .bouncyClickable(pressedScale = 0.94f, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 7.dp)
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(14.dp)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = textColor,
            maxLines = 1,
            softWrap = false
        )
    }
}

/**
 * Compact monospace technical protocol badge (e.g. VLESS, TROJAN, FALLBACK).
 */
@Composable
fun HudTechBadge(
    text: String,
    modifier: Modifier = Modifier,
    accent: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val ext = LocalCmfaColors.current
    Surface(
        shape = RoundedCornerShape(5.dp),
        color = accent.copy(alpha = if (ext.isDark) 0.10f else 0.08f),
        border = BorderStroke(0.7.dp, accent.copy(alpha = 0.28f)),
        modifier = modifier
    ) {
        Text(
            text = text.uppercase(),
            style = HudMonoTextStyle.copy(
                fontSize = 9.5.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.5.sp,
            ),
            color = accent,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
        )
    }
}

/**
 * Real-time translucent gradient sparkline for live upload / download telemetry.
 */
@Composable
fun HudSparkline(
    samples: List<Float>,
    lineColor: Color,
    modifier: Modifier = Modifier,
) {
    val linePath = remember { Path() }
    val fillPath = remember { Path() }
    val fillBrush = remember(lineColor) {
        Brush.verticalGradient(
            colors = listOf(
                lineColor.copy(alpha = 0.24f),
                lineColor.copy(alpha = 0.01f),
            )
        )
    }

    Canvas(modifier = modifier) {
        if (samples.size < 2) return@Canvas
        val w = size.width
        val h = size.height
        val maxVal = (samples.maxOrNull() ?: 0f).coerceAtLeast(1024f)
        val stepX = w / (samples.size - 1).coerceAtLeast(1)

        linePath.reset()
        fillPath.reset()
        samples.forEachIndexed { idx, value ->
            val ratio = (value / maxVal).coerceIn(0f, 1f)
            val x = idx * stepX
            val y = h - (ratio * h * 0.78f) - h * 0.08f
            if (idx == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, h)
                fillPath.lineTo(x, y)
            } else {
                val prevX = (idx - 1) * stepX
                val prevRatio = (samples[idx - 1] / maxVal).coerceIn(0f, 1f)
                val prevY = h - (prevRatio * h * 0.78f) - h * 0.08f
                val ctrlX = (prevX + x) * 0.5f
                linePath.cubicTo(ctrlX, prevY, ctrlX, y, x, y)
                fillPath.cubicTo(ctrlX, prevY, ctrlX, y, x, y)
            }
        }
        fillPath.lineTo(w, h)
        fillPath.close()

        drawPath(
            path = fillPath,
            brush = fillBrush,
        )
        drawPath(
            path = linePath,
            color = lineColor.copy(alpha = 0.80f),
            style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

/**
 * Rolling animated tabular numeric readout for live speeds & traffic counters.
 */
@Composable
fun AnimatedNumericText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    AnimatedContent(
        targetState = text,
        transitionSpec = {
            (slideInVertically(tween(180)) { it / 4 } + fadeIn(tween(160)))
                .togetherWith(slideOutVertically(tween(140)) { -it / 4 } + fadeOut(tween(120)))
        },
        label = "rollingCounter",
        modifier = modifier
    ) { value ->
        Text(
            text = value,
            style = style.merge(HudMonoTextStyle),
            color = color,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Energy core orbital badge: concentric breathing pulse rings + slow rotating sweep arc when active.
 */
@Composable
fun HudEnergyOrb(
    running: Boolean,
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    val ext = LocalCmfaColors.current

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(54.dp)
    ) {
        if (running) {
            val infinite = rememberInfiniteTransition(label = "energyOrb")
            val sweepAngle by infinite.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 3600, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "orbSweep"
            )
            val rippleScale by infinite.animateFloat(
                initialValue = 0.92f,
                targetValue = 1.48f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 2000, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "orbRippleScale"
            )
            val rippleAlpha by infinite.animateFloat(
                initialValue = 0.45f,
                targetValue = 0f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 2000, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "orbRippleAlpha"
            )

            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val baseRadius = size.minDimension * 0.40f
                // Concentric breathing pulse ring
                drawCircle(
                    color = ext.accentCyan.copy(alpha = rippleAlpha),
                    radius = baseRadius * rippleScale,
                    center = center,
                    style = Stroke(width = 1.2.dp.toPx())
                )
                // Rotating sweep energy arc
                val arcSize = Size(baseRadius * 2.15f, baseRadius * 2.15f)
                val topLeft = Offset(center.x - arcSize.width / 2f, center.y - arcSize.height / 2f)
                drawArc(
                    brush = Brush.sweepGradient(
                        0.0f to Color.Transparent,
                        0.55f to ext.accentViolet.copy(alpha = 0.55f),
                        0.95f to ext.accentCyan,
                        1.0f to Color.Transparent,
                        center = center
                    ),
                    startAngle = sweepAngle,
                    sweepAngle = 210f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }

        val coreBg by animateColorAsState(
            targetValue = if (running) ext.accentCyan.copy(alpha = if (ext.isDark) 0.16f else 0.14f)
            else ext.recessedSurface,
            label = "orbCoreBg"
        )
        val coreBorder by animateColorAsState(
            targetValue = if (running) ext.accentCyan.copy(alpha = 0.55f) else ext.cardBorder,
            label = "orbCoreBorder"
        )
        val iconTint by animateColorAsState(
            targetValue = if (running) ext.accentCyan else MaterialTheme.colorScheme.onSurfaceVariant,
            label = "orbIconTint"
        )

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(coreBg)
                .border(1.dp, coreBorder, CircleShape)
        ) {
            AnimatedContent(
                targetState = icon,
                transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) },
                label = "orbIcon"
            ) { vec ->
                Icon(
                    imageVector = vec,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

/**
 * 3-bar micro signal strength meter for proxy latency spectrum visualization.
 */
@Composable
fun HudSignalBars(
    level: Int, // 0 = timeout/none, 1 = high latency, 2 = medium, 3 = fast
    activeColor: Color,
    modifier: Modifier = Modifier,
) {
    val inactiveColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
    Canvas(modifier = modifier.size(width = 14.dp, height = 11.dp)) {
        val barWidth = 2.6.dp.toPx()
        val gap = 2.dp.toPx()
        val heights = listOf(0.42f, 0.70f, 1.0f)
        heights.forEachIndexed { idx, frac ->
            val bh = size.height * frac
            val x = idx * (barWidth + gap)
            val y = size.height - bh
            drawRoundRect(
                color = if (idx < level) activeColor else inactiveColor,
                topLeft = Offset(x, y),
                size = Size(barWidth, bh),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(1.2.dp.toPx())
            )
        }
    }
}

/**
 * GPU-accelerated spring scale effect bound to any InteractionSource (buttons, chips, cards).
 */
fun Modifier.pressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.965f,
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "pressScale"
    )
    this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Combines silky spring press-down animation, Material 3 ink ripple, and crisp micro-haptic feedback.
 */
fun Modifier.bouncyClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.965f,
    haptic: Boolean = true,
    onClick: () -> Unit,
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val view = LocalView.current
    val indication = LocalIndication.current

    this
        .pressScale(interactionSource = interactionSource, pressedScale = pressedScale)
        .clickable(
            interactionSource = interactionSource,
            indication = indication,
            enabled = enabled,
            onClick = {
                if (haptic) {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                onClick()
            }
        )
}

/**
 * Combines spring press-down animation, ripple, tap haptic, and long-press haptic feedback.
 * Notice: [onLongClick] works even when [clickEnabled] is false so read-only nodes can still be inspected.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.bouncyCombinedClickable(
    clickEnabled: Boolean = true,
    pressedScale: Float = 0.965f,
    haptic: Boolean = true,
    onLongClick: () -> Unit,
    onClick: () -> Unit,
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val view = LocalView.current
    val indication = LocalIndication.current

    this
        .pressScale(interactionSource = interactionSource, pressedScale = pressedScale)
        .combinedClickable(
            interactionSource = interactionSource,
            indication = indication,
            enabled = true,
            onClick = {
                if (clickEnabled) {
                    if (haptic) {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    onClick()
                }
            },
            onLongClick = {
                if (haptic) {
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                }
                onLongClick()
            }
        )
}

/**
 * Subtle breathing status dot used when the proxy core or live radar is active.
 * Pass [active] = false when idle or minimized to render a static status dot with zero 60fps wakeups.
 */
@Composable
fun LivePulseDot(
    color: Color,
    dotSize: Dp = 7.dp,
    active: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(dotSize * 2.2f)
    ) {
        if (active) {
            val infiniteTransition = rememberInfiniteTransition(label = "livePulse")
            val haloScale by infiniteTransition.animateFloat(
                initialValue = 1f,
                targetValue = 2.2f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "haloScale"
            )
            val haloAlpha by infiniteTransition.animateFloat(
                initialValue = 0.50f,
                targetValue = 0f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "haloAlpha"
            )

            Box(
                modifier = Modifier
                    .size(dotSize)
                    .graphicsLayer {
                        scaleX = haloScale
                        scaleY = haloScale
                        alpha = haloAlpha
                    }
                    .clip(CircleShape)
                    .background(color)
            )
        }
        Box(
            modifier = Modifier
                .size(dotSize)
                .clip(CircleShape)
                .background(color)
        )
    }
}

fun Modifier.tvFocusHighlight(cornerRadiusDp: Int = 14): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val ringColor = LocalCmfaColors.current.accentCyan
    this
        .onFocusChanged { focused = it.isFocused || it.hasFocus }
        .then(
            if (focused) {
                Modifier.border(
                    BorderStroke(2.dp, ringColor),
                    RoundedCornerShape(cornerRadiusDp.dp)
                )
            } else {
                Modifier
            }
        )
}

/**
 * Ensures Android TV D-Pad Down from a TopAppBar never gets trapped at the top of the screen.
 */
fun Modifier.tvTopBarDownTarget(
    target: FocusRequester? = null,
    onMoveDown: (() -> Boolean)? = null,
): Modifier = composed {
    val focusManager = LocalFocusManager.current
    this.onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown &&
            event.nativeKeyEvent.keyCode == NativeKeyEvent.KEYCODE_DPAD_DOWN
        ) {
            if (onMoveDown != null && onMoveDown()) {
                return@onPreviewKeyEvent true
            }
            if (target != null && runCatching { target.requestFocus(); true }.getOrDefault(false)) {
                return@onPreviewKeyEvent true
            }
            focusManager.moveFocus(FocusDirection.Down)
            true
        } else {
            false
        }
    }
}

/**
 * Prevents single-line Compose TextFields from trapping Android TV D-Pad Up/Down navigation.
 */
fun Modifier.tvDpadEscapeField(): Modifier = composed {
    val focusManager = LocalFocusManager.current
    this.onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown) {
            when (event.nativeKeyEvent.keyCode) {
                NativeKeyEvent.KEYCODE_DPAD_DOWN -> {
                    focusManager.moveFocus(FocusDirection.Down)
                    true
                }
                NativeKeyEvent.KEYCODE_DPAD_UP -> {
                    focusManager.moveFocus(FocusDirection.Up)
                    true
                }
                else -> false
            }
        } else {
            false
        }
    }
}
