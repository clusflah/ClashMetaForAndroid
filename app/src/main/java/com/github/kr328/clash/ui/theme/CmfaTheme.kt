package com.github.kr328.clash.ui.theme

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.border
import com.github.kr328.clash.design.model.DarkMode
import com.github.kr328.clash.design.store.UiStore

private val ClashLightColorScheme = lightColorScheme(
    primary = Color(0xFF1E4F8F),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E4FF),
    onPrimaryContainer = Color(0xFF001B3E),
    secondary = Color(0xFF4F5E78),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD7E3F8),
    onSecondaryContainer = Color(0xFF0B1C32),
    tertiary = Color(0xFF006B5A),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFF8EF6DD),
    onTertiaryContainer = Color(0xFF00201A),
    background = Color(0xFFF6F8FC),
    onBackground = Color(0xFF181C20),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF181C20),
    surfaceVariant = Color(0xFFE7ECF5),
    onSurfaceVariant = Color(0xFF42474E),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
)

private val ClashDarkColorScheme = darkColorScheme(
    primary = Color(0xFFA9C7FF),
    onPrimary = Color(0xFF003063),
    primaryContainer = Color(0xFF0B4585),
    onPrimaryContainer = Color(0xFFD6E4FF),
    secondary = Color(0xFFBBC7DB),
    onSecondary = Color(0xFF253144),
    secondaryContainer = Color(0xFF3B485C),
    onSecondaryContainer = Color(0xFFD7E3F8),
    tertiary = Color(0xFF70D9C1),
    onTertiary = Color(0xFF00382E),
    tertiaryContainer = Color(0xFF005144),
    onTertiaryContainer = Color(0xFF8EF6DD),
    background = Color(0xFF0F1318),
    onBackground = Color(0xFFE2E6ED),
    surface = Color(0xFF171C24),
    onSurface = Color(0xFFE2E6ED),
    surfaceVariant = Color(0xFF222935),
    onSurfaceVariant = Color(0xFFC2C7D0),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
)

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
            if (useDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        useDark -> ClashDarkColorScheme
        else -> ClashLightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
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
