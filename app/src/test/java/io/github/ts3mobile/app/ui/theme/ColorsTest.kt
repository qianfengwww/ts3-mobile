package io.github.ts3mobile.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class ColorsTest {
    @Test fun creamPaletteUsesWarmSurfacesAndTerracottaAccents() {
        val scheme = tailSyncColors(dark = false)
        assertTrue(scheme.background.red > scheme.background.green)
        assertTrue(scheme.background.green > scheme.background.blue)
        assertTrue(scheme.surface.red > scheme.surface.blue)
        assertTrue(scheme.primary.red > scheme.primary.green && scheme.primary.green > scheme.primary.blue)
    }

    @Test fun lightAndDarkTextPairsHaveReadableContrast() {
        listOf(false, true).forEach { dark ->
            val scheme = tailSyncColors(dark)
            listOf(
                scheme.onSurface to scheme.surface,
                scheme.onBackground to scheme.background,
                scheme.onSurfaceVariant to scheme.surface,
                scheme.onSurfaceVariant to scheme.surfaceVariant,
                scheme.onSurface to scheme.surfaceContainer,
                scheme.onSurface to scheme.surfaceContainerHigh,
                scheme.onSurface to scheme.surfaceContainerHighest,
                scheme.onPrimary to scheme.primary,
                scheme.onPrimaryContainer to scheme.primaryContainer,
                scheme.onErrorContainer to scheme.errorContainer,
            ).forEach { (text, background) ->
                assertTrue("Readable text contrast in dark=$dark", contrast(text, background) >= 4.5f)
            }
        }
    }

    @Test fun elevatedSurfacesKeepTheWarmPaletteForMenusAndDialogs() {
        listOf(false, true).forEach { dark ->
            val scheme = tailSyncColors(dark)
            listOf(
                scheme.surfaceDim,
                scheme.surfaceBright,
                scheme.surfaceContainerLowest,
                scheme.surfaceContainerLow,
                scheme.surfaceContainer,
                scheme.surfaceContainerHigh,
                scheme.surfaceContainerHighest,
                scheme.inverseSurface,
            ).forEach { surface ->
                assertTrue("Warm surface in dark=$dark: $surface", surface.red > surface.green && surface.green > surface.blue)
            }
        }
    }

    @Test fun darkPaletteUsesSoftLowGlareGrayTypography() {
        val dark = tailSyncColors(dark = true)
        listOf(dark.onBackground, dark.onSurface, dark.onSurfaceVariant, dark.onSecondaryContainer).forEach { text ->
            val maxChannel = maxOf(text.red, text.green, text.blue)
            val minChannel = minOf(text.red, text.green, text.blue)
            assertTrue("Expected neutral gray dark-mode text, got $text", maxChannel - minChannel < 0.04f)
            assertTrue("Expected low-glare gray luminance (< 0.55), got ${text.luminance()}", text.luminance() < 0.55f)
        }
        assertTrue(dark.onSurface.luminance() > dark.onSurfaceVariant.luminance())
    }

    @Test fun darkPushToTalkReplacesBrightOrangeWithLowGlareSlateAndSage() {
        val dark = tailSyncColors(dark = true)
        val idle = pushToTalkColors(dark, active = false)
        val active = pushToTalkColors(dark, active = true)
        assertTrue("Dark idle PTT must avoid orange dominance", idle.containerColor.red <= idle.containerColor.blue)
        assertTrue("Dark active PTT must avoid orange dominance", active.containerColor.red < active.containerColor.green)
        assertTrue("Dark idle PTT container must stay low-glare", idle.containerColor.luminance() < 0.05f)
        assertTrue("Dark active PTT container must stay low-glare", active.containerColor.luminance() < 0.05f)
        assertTrue("Dark PTT idle and active states must be distinct", idle.containerColor != active.containerColor)
        assertTrue("Dark idle PTT border expected", idle.borderColor != null)
        assertTrue("Dark active PTT border expected", active.borderColor != null)
        assertTrue("Dark idle PTT readable contrast", contrast(idle.contentColor, idle.containerColor) >= 4.5f)
        assertTrue("Dark active PTT readable contrast", contrast(active.contentColor, active.containerColor) >= 4.5f)
        assertEqualsCompat(idle, floatingPushToTalkColors(dark, recording = false, transmitting = false))
        assertEqualsCompat(active, floatingPushToTalkColors(dark, recording = true, transmitting = false))
        assertEqualsCompat(active, floatingPushToTalkColors(dark, recording = true, transmitting = true))

        val light = tailSyncColors(dark = false)
        assertEqualsCompat(PushToTalkColors(light.primary, light.onPrimary), pushToTalkColors(light, active = false))
        assertEqualsCompat(PushToTalkColors(light.error, light.onError), pushToTalkColors(light, active = true))
        assertEqualsCompat(
            PushToTalkColors(light.primaryContainer, light.onPrimaryContainer),
            floatingPushToTalkColors(light, recording = false, transmitting = false),
        )
    }

    private fun assertEqualsCompat(
        expected: PushToTalkColors,
        actual: PushToTalkColors,
    ) {
        assertTrue("Expected $expected but got $actual", expected == actual)
    }

    private fun contrast(
        first: Color,
        second: Color,
    ): Float {
        val a = first.luminance()
        val b = second.luminance()
        return (max(a, b) + 0.05f) / (min(a, b) + 0.05f)
    }
}
