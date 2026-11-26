package dev.ridehailing.mobile.presentation.designsystem.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the production colors used by the strict W14 text-contrast gate. */
class ColorContrastTest {
    @Test
    fun outlinedFieldSupportingTextIsReadableOnLightSurfaces() {
        val text = LightColorScheme.outline
        assertReadable(text, LightColorScheme.background)
        assertReadable(text, LightColorScheme.surface)
        assertReadable(text, LightColorScheme.surfaceVariant)
    }

    @Test
    fun outlinedFieldSupportingTextIsReadableOnDarkSurfaces() {
        val text = DarkColorScheme.outline
        assertReadable(text, DarkColorScheme.background)
        assertReadable(text, DarkColorScheme.surface)
    }

    @Test
    fun disabledOutlinedActionTextStaysReadableWithoutEnablingTheAction() {
        // DriverTripScreen uses onSurfaceVariant for its disabled outlined action.
        assertReadable(LightColorScheme.onSurfaceVariant, LightColorScheme.background)
        assertReadable(DarkColorScheme.onSurfaceVariant, DarkColorScheme.background)
    }

    @Test
    fun originalDefectiveColorsFailTheSameContrastRule() {
        assertTrue(contrast(Color(0xFF79747E), LightColorScheme.background) < MIN_TEXT_CONTRAST)
        assertTrue(contrast(Color(0xFFB2B5B9), LightColorScheme.background) < MIN_TEXT_CONTRAST)
    }

    private fun assertReadable(foreground: Color, background: Color) {
        val ratio = contrast(foreground, background)
        assertTrue("Text contrast $ratio is below $MIN_TEXT_CONTRAST", ratio >= MIN_TEXT_CONTRAST)
    }

    private fun contrast(first: Color, second: Color): Double {
        val a = luminance(first)
        val b = luminance(second)
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }

    private fun luminance(color: Color): Double {
        fun linear(channel: Float): Double {
            val value = channel.toDouble()
            return if (value <= 0.04045) value / 12.92 else Math.pow((value + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * linear(color.red) +
            0.7152 * linear(color.green) +
            0.0722 * linear(color.blue)
    }

    private companion object {
        const val MIN_TEXT_CONTRAST = 4.5
    }
}
