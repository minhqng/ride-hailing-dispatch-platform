package dev.ridehailing.mobile.presentation.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Spatial scale tokens for consistent padding, margins, and component spacing.
 *
 * Based on the standard 4dp/8dp spatial grid to avoid scattered arbitrary dp values.
 */
object Spacing {
    val none: Dp = 0.dp
    val extraSmall: Dp = 4.dp
    val small: Dp = 8.dp
    val medium: Dp = 16.dp
    val large: Dp = 24.dp
    val extraLarge: Dp = 32.dp
}
