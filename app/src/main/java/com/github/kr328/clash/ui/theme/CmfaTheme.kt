package com.github.kr328.clash.ui.theme

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.kr328.clash.design.model.DarkMode
import com.github.kr328.clash.design.store.UiStore

private val ClashLightColorScheme = lightColorScheme(
    primary = Color(0xFF1A56DB),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF0A2463),
    secondary = Color(0xFF475569),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE2E8F0),
    onSecondaryContainer = Color(0xFF0F172A),
    tertiary = Color(0xFF0D9488),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFCCFBF1),
    onTertiaryContainer = Color(0xFF042F2E),
    background = Color(0xFFF5F7FB),
    onBackground = Color(0xFF111827),
    surface = Color(0xFFF5F7FB),
    onSurface = Color(0xFF111827),
    surfaceVariant = Color(0xFFE8EEF7),
    onSurfaceVariant = Color(0xFF4B5563),
    outline = Color(0xFF94A3B8),
    outlineVariant = Color(0xFFDCE3EE),
    error = Color(0xFFDC2626),
    onError = Color.White,
)

private val ClashDarkColorScheme = darkColorScheme(
    primary = Color(0xFF93C5FD),
    onPrimary = Color(0xFF082F49),
    primaryContainer = Color(0xFF1E3A5F),
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = Color(0xFFCBD5E1),
    onSecondary = Color(0xFF1E293B),
    secondaryContainer = Color(0xFF283548),
    onSecondaryContainer = Color(0xFFE2E8F0),
    tertiary = Color(0xFF5EEAD4),
    onTertiary = Color(0xFF042F2E),
    tertiaryContainer = Color(0xFF115E59),
    onTertiaryContainer = Color(0xFFCCFBF1),
    background = Color(0xFF0D1117),
    onBackground = Color(0xFFE6EDF3),
    surface = Color(0xFF0D1117),
    onSurface = Color(0xFFE6EDF3),
    surfaceVariant = Color(0xFF1C2330),
    onSurfaceVariant = Color(0xFF9BA7B8),
    outline = Color(0xFF4B5563),
    outlineVariant = Color(0xFF2A3444),
    error = Color(0xFFFCA5A5),
    onError = Color(0xFF7F1D1D),
)

@Immutable
data class CmfaExtendedColors(
    val isDark: Boolean,
    val cardSurface: Color,
    val cardBorder: Color,
    val success: Color,
    val successContainer: Color,
    val warning: Color,
    val warningContainer: Color,
)

private val LightExtendedColors = CmfaExtendedColors(
    isDark = false,
    cardSurface = Color(0xFFFFFFFF),
    cardBorder = Color(0xFFE2E8F0),
    success = Color(0xFF15803D),
    successContainer = Color(0xFFDCFCE7),
    warning = Color(0xFFD97706),
    warningContainer = Color(0xFFFEF3C7),
)

private val DarkExtendedColors = CmfaExtendedColors(
    isDark = true,
    cardSurface = Color(0xFF161C26),
    cardBorder = Color(0xFF263042),
    success = Color(0xFF4ADE80),
    successContainer = Color(0xFF143524),
    warning = Color(0xFFFBBF24),
    warningContainer = Color(0xFF3A2A10),
)

val LocalCmfaColors = staticCompositionLocalOf { LightExtendedColors }

@Composable
fun CmfaTheme(
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val darkMode = remember(context) { UiStore(context).darkMode }
    val useDark = when (darkMode) {
        DarkMode.Auto -> isSystemInDarkTheme()
        DarkMode.ForceLight -> false
        DarkMode.ForceDark -> true
    }

    val colorScheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val dynamic = if (useDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            if (useDark) {
                dynamic.copy(
                    background = Color(0xFF0E1117),
                    surface = Color(0xFF0E1117),
                )
            } else {
                dynamic.copy(
                    background = Color(0xFFF6F7FB),
                    surface = Color(0xFFF6F7FB),
                )
            }
        }
        useDark -> ClashDarkColorScheme
        else -> ClashLightColorScheme
    }

    val extendedColors = remember(useDark) {
        if (useDark) DarkExtendedColors else LightExtendedColors
    }

    CompositionLocalProvider(LocalCmfaColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content
        )
    }
}

@Composable
fun cmfaCardBorder(): BorderStroke =
    BorderStroke(0.8.dp, LocalCmfaColors.current.cardBorder)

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
 * Subtle breathing status dot used when the proxy core is actively running.
 */
@Composable
fun LivePulseDot(
    color: Color,
    dotSize: Dp = 8.dp,
    modifier: Modifier = Modifier,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "livePulse")
    val haloScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 2.1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "haloScale"
    )
    val haloAlpha by infiniteTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "haloAlpha"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(dotSize * 2.2f)
    ) {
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
        Box(
            modifier = Modifier
                .size(dotSize)
                .clip(CircleShape)
                .background(color)
        )
    }
}

fun Modifier.tvFocusHighlight(cornerRadiusDp: Int = 16): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val ringColor = MaterialTheme.colorScheme.primary
    this
        .onFocusChanged { focused = it.isFocused || it.hasFocus }
        .then(
            if (focused) {
                Modifier.border(
                    BorderStroke(2.5.dp, ringColor),
                    RoundedCornerShape(cornerRadiusDp.dp)
                )
            } else {
                Modifier
            }
        )
}

/**
 * Ensures Android TV D-Pad Down from a TopAppBar never gets trapped at the top of the screen.
 * Intercepts DPAD_DOWN key events and routes focus explicitly to the primary content target
 * (or falls back to FocusManager.moveFocus(Down)).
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
