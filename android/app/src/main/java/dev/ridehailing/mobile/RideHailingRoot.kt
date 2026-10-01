package dev.ridehailing.mobile

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.ridehailing.mobile.presentation.foundation.FoundationScreen
import dev.ridehailing.mobile.presentation.theme.RideHailingTheme

/**
 * Root Compose host for Ride-Hailing Mobile.
 *
 * Sits directly below [MainActivity] and establishes the root UI composition boundary.
 * Applies [RideHailingTheme] and [Surface], currently hosting [FoundationScreen].
 * Navigation graphs (AuthGraph, RiderGraph, DriverGraph) will be mounted here in D-W01-05.
 */
@Composable
fun RideHailingRoot(
    modifier: Modifier = Modifier
) {
    RideHailingTheme {
        Surface(
            modifier = modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            FoundationScreen()
        }
    }
}
