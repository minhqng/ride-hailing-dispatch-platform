package dev.ridehailing.mobile.presentation.navigation.production

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the old-TỚI navigation palette: coral action, peach selection, cream
 * surface and navy labels instead of the previous green shell.
 */
class ProductionToiPaletteTest {

    @Test
    fun `bottom navigation uses old Toi coral peach and navy`() {
        assertEquals(Color(0xFFFF5A36), ProductionCoral)
        assertEquals(Color(0xFFBC3C0A), ProductionCoralAction)
        assertEquals(Color(0xFFFFE9E2), ProductionPeach)
        assertEquals(Color(0xFF0E1220), ProductionInk)
        assertEquals(ProductionCoral, ProductionRiderOrange)
        assertEquals(ProductionCoral, ProductionGreen)
        assertEquals(ProductionPeach, ProductionGreenContainer)
        // The primary role carries white label text, so it pins the accessible
        // action coral, not the vivid decorative one.
        assertEquals(ProductionCoralAction, ProductionToiColorScheme.primary)
        assertEquals(ProductionPeach, ProductionToiColorScheme.primaryContainer)
        assertEquals(ProductionSand, ProductionToiColorScheme.background)
        assertEquals(ProductionInk, ProductionToiColorScheme.onBackground)
        assertEquals(ProductionInk, ProductionToiColorScheme.onSurface)
        assertEquals(ProductionTeal, ProductionToiColorScheme.secondary)
    }

    @Test
    fun `navigation labels keep text contrast on the shell surfaces`() {
        assertReadable(ProductionInk, ProductionShellSurface)
        assertReadable(ProductionCoralInk, ProductionShellSurface)
        assertReadable(ProductionCoralInk, ProductionPeach)
        assertTrue(
            "The raised icon needs 3:1 non-text contrast",
            contrast(Color.White, ProductionCoral) >= MIN_LARGE_CONTRAST
        )
    }

    @Test
    fun `filled actions keep white label text above 4_5 to 1`() {
        // ProductionToiColorScheme is the theme every Rider/Driver tab renders
        // under, so PrimaryButton (primary/onPrimary) has to clear the text bar.
        assertReadable(
            ProductionToiColorScheme.onPrimary,
            ProductionToiColorScheme.primary
        )
        // SecondaryButton paints `primary` text on surfaceContainerLow.
        assertReadable(
            ProductionToiColorScheme.primary,
            ProductionToiColorScheme.surfaceContainerLow
        )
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
        const val MIN_LARGE_CONTRAST = 3.0
    }
}
