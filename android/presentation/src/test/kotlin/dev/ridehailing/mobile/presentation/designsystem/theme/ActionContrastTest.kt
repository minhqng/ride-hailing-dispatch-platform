package dev.ridehailing.mobile.presentation.designsystem.theme

import androidx.compose.ui.graphics.Color
import dev.ridehailing.mobile.presentation.navigation.production.ProductionToiColorScheme
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PRIORITY 1 regression guard: a filled action's label must never fall below the
 * WCAG AA text bar again.
 *
 * Why this shape: `PrimaryButton` paints `onPrimary` text on `primary`, and
 * `SecondaryButton` paints `primary` text on `surfaceContainerLow`. Those are the
 * only two colour pairs the components read, but they are read *inside* a
 * Composable, and this module's `src/test` set has no Robolectric/Compose harness
 * (`presentation/build.gradle.kts:72-73` — JUnit + coroutines-test only), while
 * Compose semantics never expose resolved colours to an instrumented assertion
 * either. So the guard asserts the exact role pairs those components resolve,
 * against every scheme a production screen can be themed with. A future edit that
 * darkens white-on-coral or lightens `primary` fails here instead of in an audit.
 *
 * Thresholds: 4.5:1 for normal text (`labelLarge` is 14 sp bold), 3:1 for
 * non-text/graphical marks.
 */
class ActionContrastTest {

    @Test
    fun `primary button label clears 4_5 to 1 in the root light scheme`() {
        assertTextContrast(
            "LightColorScheme.onPrimary on primary (PrimaryButton label)",
            LightColorScheme.onPrimary,
            LightColorScheme.primary
        )
    }

    @Test
    fun `secondary button label clears 4_5 to 1 in the root light scheme`() {
        assertTextContrast(
            "LightColorScheme.primary on surfaceContainerLow (SecondaryButton label)",
            LightColorScheme.primary,
            LightColorScheme.surfaceContainerLow
        )
    }

    @Test
    fun `primary button label clears 4_5 to 1 under the production shell scheme`() {
        // ProductionToiColorScheme themes every Rider and Driver tab root.
        assertTextContrast(
            "ProductionToiColorScheme.onPrimary on primary (PrimaryButton label)",
            ProductionToiColorScheme.onPrimary,
            ProductionToiColorScheme.primary
        )
    }

    @Test
    fun `secondary button label clears 4_5 to 1 under the production shell scheme`() {
        assertTextContrast(
            "ProductionToiColorScheme.primary on surfaceContainerLow (SecondaryButton label)",
            ProductionToiColorScheme.primary,
            ProductionToiColorScheme.surfaceContainerLow
        )
    }

    @Test
    fun `the action coral clears 4_5 to 1 on every light surface it sits on`() {
        assertTextContrast("BrandCoralAction on white", BrandCoralAction, Color.White)
        assertTextContrast("BrandCoralAction on BrandSand", BrandCoralAction, BrandSand)
        assertTextContrast("BrandCoralAction on BrandPeach", BrandCoralAction, BrandPeach)
        assertTextContrast("BrandCoralAction on BrandSurface", BrandCoralAction, BrandSurface)
    }

    @Test
    fun `white content on the action coral clears 4_5 to 1`() {
        assertTextContrast("white on BrandCoralAction", Color.White, BrandCoralAction)
    }

    @Test
    fun `the vivid brand coral stays a non-text accent`() {
        // 3.10:1: legal for icons/markers (3:1) and never for label text (4.5:1).
        // Pinned so the decorative claim in the token doc cannot silently change.
        val ratio = contrast(Color.White, BrandCoral)
        assertTrue(
            "white on BrandCoral is $ratio; the decorative accent must stay >= 3:1 " +
                "for icon/marker use and below the text bar, which is exactly why " +
                "label text takes BrandCoralAction",
            ratio >= MIN_NON_TEXT_CONTRAST && ratio < MIN_TEXT_CONTRAST
        )
    }

    @Test
    fun `the ToiBrand accent tokens keep their measured roles`() {
        assertTextContrast("ToiBrand.Teal on white", ToiBrand.Teal, Color.White)
        assertTextContrast("ToiBrand.Teal on ToiBrand.Sand", ToiBrand.Teal, ToiBrand.Sand)
        assertTextContrast("ToiBrand.Teal on ToiBrand.Mint", ToiBrand.Teal, ToiBrand.Mint)
        assertTextContrast("white on ToiBrand.Teal", Color.White, ToiBrand.Teal)
        assertTextContrast("ToiBrand.TealBright on ToiBrand.Navy", ToiBrand.TealBright, ToiBrand.Navy)
        // Retargeting Teal away from the vivid coral is what fixed ~200 small
        // labels at once; this keeps the two tokens distinct on purpose.
        assertTrue(
            "Teal must stay the readable accent, not an alias of the vivid Coral",
            contrast(ToiBrand.Teal, Color.White) > contrast(ToiBrand.Coral, Color.White)
        )
    }

    private fun assertTextContrast(what: String, foreground: Color, background: Color) {
        val ratio = contrast(foreground, background)
        assertTrue(
            "$what is $ratio, below the $MIN_TEXT_CONTRAST text minimum",
            ratio >= MIN_TEXT_CONTRAST
        )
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
        const val MIN_NON_TEXT_CONTRAST = 3.0
    }
}
