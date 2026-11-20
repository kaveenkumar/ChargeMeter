package com.chargemeter.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.chargemeter.app.data.settings.ThemeMode

/**
 * Colour system. Original palette -- an electric teal/amber pairing chosen so that the two states
 * a user reads at a glance (charging vs discharging) are distinguishable by hue *and* by
 * lightness, which keeps them readable for the most common forms of colour vision deficiency
 * rather than relying on a red/green split.
 */
private val ChargeTeal = Color(0xFF00A6A0)
private val ChargeTealDark = Color(0xFF4FD8D2)
private val DrainAmber = Color(0xFFB4690E)
private val DrainAmberLight = Color(0xFFFFB868)
private val WarnRed = Color(0xFFB3261E)
private val WarnRedLight = Color(0xFFFF897D)

private val LightScheme = lightColorScheme(
    primary = ChargeTeal,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB2F1EE),
    onPrimaryContainer = Color(0xFF00201F),
    secondary = DrainAmber,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFDDB6),
    onSecondaryContainer = Color(0xFF2B1700),
    error = WarnRed,
    onError = Color.White,
    background = Color(0xFFFAFDFC),
    onBackground = Color(0xFF191C1C),
    surface = Color(0xFFFAFDFC),
    onSurface = Color(0xFF191C1C),
    surfaceVariant = Color(0xFFDAE5E3),
    onSurfaceVariant = Color(0xFF3F4948),
)

private val DarkScheme = darkColorScheme(
    primary = ChargeTealDark,
    onPrimary = Color(0xFF003735),
    primaryContainer = Color(0xFF00504D),
    onPrimaryContainer = Color(0xFFB2F1EE),
    secondary = DrainAmberLight,
    onSecondary = Color(0xFF472A00),
    secondaryContainer = Color(0xFF663D00),
    onSecondaryContainer = Color(0xFFFFDDB6),
    error = WarnRedLight,
    onError = Color(0xFF690005),
    background = Color(0xFF191C1C),
    onBackground = Color(0xFFE0E3E2),
    surface = Color(0xFF191C1C),
    onSurface = Color(0xFFE0E3E2),
    surfaceVariant = Color(0xFF3F4948),
    onSurfaceVariant = Color(0xFFBEC9C7),
)

/** Semantic colours for charge direction, resolved against the active scheme. */
object ChargeColors {
    val charging: Color @Composable get() = MaterialTheme.colorScheme.primary
    val discharging: Color @Composable get() = MaterialTheme.colorScheme.secondary
    val warning: Color @Composable get() = MaterialTheme.colorScheme.error
}

@Composable
fun ChargeMeterTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    val context = LocalContext.current
    // Material You wallpaper extraction is API 31+; below that we fall back to our own palette.
    val scheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> DarkScheme
        else -> LightScheme
    }

    MaterialTheme(colorScheme = scheme, typography = ChargeMeterTypography, content = content)
}
