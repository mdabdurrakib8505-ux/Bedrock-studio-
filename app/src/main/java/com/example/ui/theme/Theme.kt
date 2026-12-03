package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.core.model.AccentTheme
import com.example.core.model.EditorTheme

private val ObsidianDarkScheme = darkColorScheme(
    primary = EmeraldPrimary,
    onPrimary = EmeraldOnPrimary,
    primaryContainer = EmeraldContainer,
    onPrimaryContainer = EmeraldOnContainer,
    secondary = CyanSecondary,
    onSecondary = CyanOnSecondary,
    secondaryContainer = CyanContainer,
    onSecondaryContainer = CyanOnContainer,
    tertiary = AmberTertiary,
    onTertiary = AmberOnTertiary,
    tertiaryContainer = AmberContainer,
    onTertiaryContainer = AmberOnContainer,
    background = ObsidianBg,
    onBackground = ObsidianText,
    surface = ObsidianSurface,
    onSurface = ObsidianText,
    surfaceVariant = ObsidianSurfaceVariant,
    onSurfaceVariant = ObsidianTextMuted,
    outline = ObsidianOutline,
    error = StudioError
)

private val AmoledDarkScheme = ObsidianDarkScheme.copy(
    background = AmoledBg,
    surface = AmoledSurface,
    surfaceVariant = AmoledSurfaceVariant
)

private val DaylightScheme = lightColorScheme(
    primary = LightEmeraldPrimary,
    onPrimary = LightOnPrimary,
    primaryContainer = LightEmeraldContainer,
    onPrimaryContainer = LightOnContainer,
    secondary = Color(0xFF0284C7),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0F2FE),
    onSecondaryContainer = Color(0xFF002538),
    tertiary = Color(0xFFB45309),
    onTertiary = Color.White,
    background = LightBg,
    onBackground = Color(0xFF0F172A),
    surface = LightSurface,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = Color(0xFF475569),
    outline = LightOutline,
    error = Color(0xFFDC2626)
)

private fun ColorScheme.withAccent(accent: AccentTheme, isLight: Boolean): ColorScheme = when (accent) {
    AccentTheme.EMERALD -> this
    AccentTheme.CYAN -> if (isLight) {
        copy(primary = Color(0xFF0284C7), onPrimary = Color.White, primaryContainer = Color(0xFFE0F2FE), onPrimaryContainer = Color(0xFF002538))
    } else {
        copy(primary = CyanSecondary, onPrimary = CyanOnSecondary, primaryContainer = CyanContainer, onPrimaryContainer = CyanOnContainer)
    }
    AccentTheme.AMBER -> if (isLight) {
        copy(primary = Color(0xFFB45309), onPrimary = Color.White, primaryContainer = Color(0xFFFEF3C7), onPrimaryContainer = Color(0xFF451A03))
    } else {
        copy(primary = AmberTertiary, onPrimary = AmberOnTertiary, primaryContainer = AmberContainer, onPrimaryContainer = AmberOnContainer)
    }
    AccentTheme.VIOLET -> if (isLight) {
        copy(primary = Color(0xFF7E22CE), onPrimary = Color.White, primaryContainer = Color(0xFFF3E8FF), onPrimaryContainer = Color(0xFF3B0764))
    } else {
        copy(primary = Color(0xFFC084FC), onPrimary = Color(0xFF3B0764), primaryContainer = Color(0xFF4C1D95), onPrimaryContainer = Color(0xFFF3E8FF))
    }
}

val StudioShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun BedrockStudioTheme(
    editorTheme: EditorTheme = EditorTheme.DARK,
    accentTheme: AccentTheme = AccentTheme.EMERALD,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val baseScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (editorTheme == EditorTheme.LIGHT) dynamicLightColorScheme(context)
            else dynamicDarkColorScheme(context)
        }
        editorTheme == EditorTheme.LIGHT -> DaylightScheme.withAccent(accentTheme, isLight = true)
        editorTheme == EditorTheme.AMOLED -> AmoledDarkScheme.withAccent(accentTheme, isLight = false)
        else -> ObsidianDarkScheme.withAccent(accentTheme, isLight = false)
    }

    MaterialTheme(
        colorScheme = baseScheme,
        typography = BedrockTypography,
        shapes = StudioShapes,
        content = content
    )
}
