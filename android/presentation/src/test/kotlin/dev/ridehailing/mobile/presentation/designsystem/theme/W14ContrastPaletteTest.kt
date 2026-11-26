package dev.ridehailing.mobile.presentation.designsystem.theme

import androidx.compose.ui.graphics.Color
import kotlin.math.pow
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic WCAG 2.x contrast proof over the production color schemes.
 *
 * The observed review failures were:
 * - Login supporting text `#79747E` on `#F6F8FB` = 4.28:1 (Material default outline,
 *   absent from the production scheme, used as text).
 * - Driver Trip disabled secondary action `#B2B5B9` on `#F6F8FB` = 1.93:1, which is
 *   exactly the Material disabled content alpha (0.38) composited over the background.
 *
 * These tests pin the defective pairs as failing and the corrected production pairs
 * as passing. The 4.5:1 threshold is not reduced anywhere.
 */
class W14ContrastPaletteTest {

    private companion object {
        const val SMALL_TEXT_MIN = 4.5
        const val MATERIAL_DISABLED_CONTENT_ALPHA = 0.38f
        val HISTORICAL_OUTLINE = Color(0xFF79747E)
        val HISTORICAL_LIGHT_BACKGROUND = Color(0xFFF6F8FB)
    }

    @Test
    fun historicalLoginOutlineTextFailsOnLightBackground() {
        val ratio = contrast(HISTORICAL_OUTLINE, HISTORICAL_LIGHT_BACKGROUND)
        assertEquals(4.28, ratio, 0.005)
        assertTrue("Historical login footer $ratio must remain below $SMALL_TEXT_MIN", ratio < SMALL_TEXT_MIN)
    }

    @Test
    fun historicalDisabledAlphaTextFailsOnLightBackground() {
        val composited = composite(LightColorScheme.onSurfaceVariant, MATERIAL_DISABLED_CONTENT_ALPHA, LightColorScheme.background)
        assertEquals(0xFFB2B5B9.toInt(), composited.toArgbInt())
        val ratio = contrast(composited, LightColorScheme.background)
        assertEquals(1.93, ratio, 0.01)
        assertTrue("Historical disabled content $ratio must remain below $SMALL_TEXT_MIN", ratio < SMALL_TEXT_MIN)
    }

    @Test
    fun historicalDisabledAlphaTextFailsOnDarkBackground() {
        val composited = composite(DarkColorScheme.onSurfaceVariant, MATERIAL_DISABLED_CONTENT_ALPHA, DarkColorScheme.background)
        val ratio = contrast(composited, DarkColorScheme.background)
        assertTrue("Historical dark disabled content $ratio must remain below $SMALL_TEXT_MIN", ratio < SMALL_TEXT_MIN)
    }

    @Test
    fun correctedSupportingTextPassesInLightTheme() {
        assertAtLeast(SMALL_TEXT_MIN, LightColorScheme.onSurfaceVariant, LightColorScheme.background)
        assertAtLeast(SMALL_TEXT_MIN, LightColorScheme.onSurfaceVariant, LightColorScheme.surface)
        assertAtLeast(SMALL_TEXT_MIN, LightColorScheme.onSurfaceVariant, LightColorScheme.surfaceVariant)
        assertAtLeast(SMALL_TEXT_MIN, LightColorScheme.onSurface, LightColorScheme.background)
        assertAtLeast(SMALL_TEXT_MIN, LightColorScheme.onSurface, LightColorScheme.surface)
    }

    @Test
    fun correctedSupportingTextPassesInDarkTheme() {
        assertAtLeast(SMALL_TEXT_MIN, DarkColorScheme.onSurfaceVariant, DarkColorScheme.background)
        assertAtLeast(SMALL_TEXT_MIN, DarkColorScheme.onSurfaceVariant, DarkColorScheme.surface)
        assertAtLeast(SMALL_TEXT_MIN, DarkColorScheme.onSurfaceVariant, DarkColorScheme.surfaceVariant)
        assertAtLeast(SMALL_TEXT_MIN, DarkColorScheme.onSurface, DarkColorScheme.background)
        assertAtLeast(SMALL_TEXT_MIN, DarkColorScheme.onSurface, DarkColorScheme.surface)
    }

    @Test
    fun correctedDisabledPrimaryAndSecondaryContentPass() {
        assertAtLeast(SMALL_TEXT_MIN, LightColorScheme.onSurfaceVariant, LightColorScheme.surfaceVariant)
        assertAtLeast(SMALL_TEXT_MIN, DarkColorScheme.onSurfaceVariant, DarkColorScheme.surfaceVariant)
        assertAtLeast(SMALL_TEXT_MIN, LightColorScheme.onPrimary, LightColorScheme.primary)
        assertAtLeast(SMALL_TEXT_MIN, DarkColorScheme.onPrimary, DarkColorScheme.primary)
    }

    private fun assertAtLeast(minimum: Double, foreground: Color, background: Color) {
        val ratio = contrast(foreground, background)
        assertTrue("Expected $foreground on $background ratio $ratio >= $minimum", ratio >= minimum)
    }

    private fun composite(foreground: Color, alpha: Float, background: Color): Color {
        fun mix(f: Float, b: Float) = f * alpha + b * (1f - alpha)
        return Color(
            red = mix(foreground.red, background.red),
            green = mix(foreground.green, background.green),
            blue = mix(foreground.blue, background.blue)
        )
    }

    private fun Color.toArgbInt(): Int {
        val r = (red * 255f).roundToInt()
        val g = (green * 255f).roundToInt()
        val b = (blue * 255f).roundToInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun contrast(first: Color, second: Color): Double {
        val l1 = relativeLuminance(first)
        val l2 = relativeLuminance(second)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun relativeLuminance(color: Color): Double =
        0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)

    private fun channel(component: Float): Double {
        val c = component.toDouble()
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }
}
