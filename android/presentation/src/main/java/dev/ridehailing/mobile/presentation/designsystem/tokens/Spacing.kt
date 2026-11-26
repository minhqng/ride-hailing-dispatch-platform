package dev.ridehailing.mobile.presentation.designsystem.tokens

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Platform spacing tokens for consistent layout metrics across the mobile app.
 */
@Immutable
object Spacing {
    val tiny: Dp = 2.dp
    val extraSmall: Dp = 4.dp
    val small: Dp = 8.dp
    val medium: Dp = 16.dp
    val large: Dp = 24.dp
    val extraLarge: Dp = 32.dp
    val huge: Dp = 48.dp

    /** Horizontal page gutter for full-screen product surfaces. */
    val screenHorizontal: Dp = 20.dp

    /** Default inner padding for a [dev.ridehailing.mobile.presentation.designsystem.components.SectionCard]. */
    val cardPadding: Dp = 20.dp

    /** Bottom breathing room above a sticky action bar. */
    val actionBar: Dp = 96.dp
}
