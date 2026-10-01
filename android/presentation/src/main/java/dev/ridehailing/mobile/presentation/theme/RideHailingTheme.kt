package dev.ridehailing.mobile.presentation.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable

/**
 * Root Material3 theme boundary for Ride-Hailing Mobile.
 *
 * Establishes the top-level theme wrapper for the application UI. Supplies
 * explicit design-system [RideHailingTypography] tokens to the underlying [MaterialTheme].
 */
@Composable
fun RideHailingTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        typography = RideHailingTypography,
        content = content
    )
}
