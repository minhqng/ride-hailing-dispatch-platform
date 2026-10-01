package dev.ridehailing.mobile.presentation.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable

/**
 * Root Material3 theme boundary for Ride-Hailing Mobile.
 *
 * Establishes the top-level theme wrapper for the application UI. Full design-system
 * tokens, color palettes, and typography are deferred to D-W01-04.
 */
@Composable
fun RideHailingTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        content = content
    )
}
