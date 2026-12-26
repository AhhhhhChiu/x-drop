package com.xdrop.app.ui.theme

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

private val NeutralDarkColorScheme = darkColorScheme(
    primary = Color(0xFFF2F2F4),
    onPrimary = Color(0xFF141416),
    primaryContainer = Color(0xFF2B2C30),
    onPrimaryContainer = Color(0xFFF2F2F4),
    secondary = Color(0xFFC5C7CE),
    onSecondary = Color(0xFF1A1B1E),
    background = Color(0xFF0E0E10),
    onBackground = Color(0xFFF2F2F4),
    surface = Color(0xFF0E0E10),
    onSurface = Color(0xFFF2F2F4),
    surfaceContainerLowest = Color(0xFF09090B),
    surfaceContainerLow = Color(0xFF161619),
    surfaceContainer = Color(0xFF1D1D21),
    surfaceContainerHigh = Color(0xFF25252A),
    surfaceVariant = Color(0xFF232428),
    onSurfaceVariant = Color(0xFF9EA2AB),
    outline = Color(0xFF3A3C42),
    outlineVariant = Color(0xFF282A2F),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF3A0006),
)

private val NeutralLightColorScheme = lightColorScheme(
    primary = Color(0xFF141416),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE8E9ED),
    onPrimaryContainer = Color(0xFF141416),
    secondary = Color(0xFF4F535C),
    onSecondary = Color(0xFFFFFFFF),
    background = Color(0xFFF7F7F8),
    onBackground = Color(0xFF141416),
    surface = Color(0xFFF7F7F8),
    onSurface = Color(0xFF141416),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFF0F1F4),
    surfaceContainerHigh = Color(0xFFE7E8EC),
    surfaceVariant = Color(0xFFEAEBEF),
    onSurfaceVariant = Color(0xFF626670),
    outline = Color(0xFFCFD2D9),
    outlineVariant = Color(0xFFE5E7EC),
    error = Color(0xFFC62828),
    onError = Color(0xFFFFFFFF),
)

@Composable
fun XDropTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> NeutralDarkColorScheme
        else -> NeutralLightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content,
    )
}
