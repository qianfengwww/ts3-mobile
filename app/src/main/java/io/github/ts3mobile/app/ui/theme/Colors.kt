package io.github.ts3mobile.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

internal data class PushToTalkColors(
    val containerColor: Color,
    val contentColor: Color,
    val borderColor: Color? = null,
)

internal fun pushToTalkColors(
    colorScheme: ColorScheme,
    active: Boolean,
): PushToTalkColors =
    if (colorScheme.background.luminance() < 0.5f) {
        if (active) DarkPushToTalkActive else DarkPushToTalkIdle
    } else if (active) {
        PushToTalkColors(colorScheme.error, colorScheme.onError)
    } else {
        PushToTalkColors(colorScheme.primary, colorScheme.onPrimary)
    }

internal fun floatingPushToTalkColors(
    colorScheme: ColorScheme,
    recording: Boolean,
    transmitting: Boolean,
): PushToTalkColors =
    if (colorScheme.background.luminance() < 0.5f) {
        if (transmitting || recording) DarkPushToTalkActive else DarkPushToTalkIdle
    } else {
        when {
            transmitting -> PushToTalkColors(colorScheme.error, colorScheme.onError)
            recording -> PushToTalkColors(colorScheme.primary, colorScheme.onPrimary)
            else -> PushToTalkColors(colorScheme.primaryContainer, colorScheme.onPrimaryContainer)
        }
    }

private val DarkPushToTalkIdle =
    PushToTalkColors(
        containerColor = Color(0xFF262D34),
        contentColor = Color(0xFFB8C0C8),
        borderColor = Color(0xFF39444F),
    )

private val DarkPushToTalkActive =
    PushToTalkColors(
        containerColor = Color(0xFF213D32),
        contentColor = Color(0xFFB6D0C4),
        borderColor = Color(0xFF356150),
    )

// Warm paper and terracotta, following TailSync's Canvas palette. No dynamic colors.
internal fun tailSyncColors(dark: Boolean) = if (dark) DarkColors else LightColors

private val LightColors =
    lightColorScheme(
        primary = Color(0xFFB94D2B), onPrimary = Color(0xFFFFFDF7),
        primaryContainer = Color(0xFFF7E6DC), onPrimaryContainer = Color(0xFFA84023),
        secondary = Color(0xFF71665E), onSecondary = Color(0xFFFFFDF7),
        secondaryContainer = Color(0xFFEFE8D8), onSecondaryContainer = Color(0xFF4B4235),
        tertiary = Color(0xFF8D4F1A), onTertiary = Color(0xFFFFFDF7),
        tertiaryContainer = Color(0xFFF3E3CB), onTertiaryContainer = Color(0xFF754018),
        background = Color(0xFFFCF9F3), onBackground = Color(0xFF292520),
        surface = Color(0xFFFFFCF8), onSurface = Color(0xFF292520),
        surfaceVariant = Color(0xFFEFE9DC), onSurfaceVariant = Color(0xFF71665E),
        // Material 3 menus/dialogs use these roles instead of surface.
        surfaceDim = Color(0xFFE7DFCF), surfaceBright = Color(0xFFFFFCF8),
        surfaceContainerLowest = Color(0xFFFFFCF8), surfaceContainerLow = Color(0xFFFBF7EE),
        surfaceContainer = Color(0xFFFFFAF0), surfaceContainerHigh = Color(0xFFF8F1E4),
        surfaceContainerHighest = Color(0xFFEEE5D5),
        inverseSurface = Color(0xFF393127), inverseOnSurface = Color(0xFFF5EFE3), inversePrimary = Color(0xFFF2AB8A),
        outline = Color(0xFF847967), outlineVariant = Color(0xFFE3D9C6),
        surfaceTint = Color.Transparent,
        error = Color(0xFFA02D2E), onError = Color(0xFFFFFDF7),
        errorContainer = Color(0xFFF8E2DB), onErrorContainer = Color(0xFF8D2E27),
    )

private val DarkColors =
    darkColorScheme(
        primary = Color(0xFFE08A63), onPrimary = Color(0xFF24130B),
        primaryContainer = Color(0xFF3E2A20), onPrimaryContainer = Color(0xFFC8BEB8),
        secondary = Color(0xFF96989B), onSecondary = Color(0xFF161412),
        secondaryContainer = Color(0xFF2B2722), onSecondaryContainer = Color(0xFFB0B2B5),
        tertiary = Color(0xFFD19766), onTertiary = Color(0xFF311E0C),
        tertiaryContainer = Color(0xFF3D2C1E), onTertiaryContainer = Color(0xFFC4BBB3),
        background = Color(0xFF161412), onBackground = Color(0xFFB0B2B5),
        surface = Color(0xFF201D1A), onSurface = Color(0xFFB0B2B5),
        surfaceVariant = Color(0xFF282420), onSurfaceVariant = Color(0xFF96989B),
        surfaceDim = Color(0xFF161412), surfaceBright = Color(0xFF3A342E),
        surfaceContainerLowest = Color(0xFF12100E), surfaceContainerLow = Color(0xFF1D1A17),
        surfaceContainer = Color(0xFF24211D), surfaceContainerHigh = Color(0xFF2B2722),
        surfaceContainerHighest = Color(0xFF322D28),
        inverseSurface = Color(0xFFD8D3CC), inverseOnSurface = Color(0xFF24211D), inversePrimary = Color(0xFF9A4025),
        outline = Color(0xFF7D8084), outlineVariant = Color(0xFF45413C),
        surfaceTint = Color.Transparent,
        error = Color(0xFFE58E7E), onError = Color(0xFF38140E),
        errorContainer = Color(0xFF462720), onErrorContainer = Color(0xFFE5B3A8),
    )
