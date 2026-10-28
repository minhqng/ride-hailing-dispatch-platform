package dev.ridehailing.mobile.presentation.navigation

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.navigation
import androidx.navigation.toRoute
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripScreen
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripViewModel
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingScreen
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingViewModel

/**
 * Type-safe Rider navigation graph (D-W02-01).
 * Registers RiderHome, RiderBooking, and RiderTrip destinations.
 * Invariant: Routes pass stable IDs only, never mutable domain aggregates (ARCH-RH-006).
 *
 * The RiderBooking destination receives its ViewModel factory downward from the
 * application composition root (F1 repair): the graph never reaches upward into
 * the container itself, it only accepts the narrow screen-level factory.
 *
 * Leader W4 glue: reuses D's RiderHome "Book a Ride" navigation seam
 * (onNavigateToBooking) without changing A's booking ownership, factory,
 * idempotency or reconciliation semantics.
 *
 * A-W05 binds the single canonical RiderTrip(tripId) destination to the real
 * active-trip screen: the graph accepts a narrow per-trip factory provider
 * downward (never reaches upward into the container) plus navigation seams
 * for booking and active-trip entry. No duplicate Rider destinations exist.
 *
 * N18: the graph exposes a top-level sign-out navigation seam. RiderHome only
 * signals after the auth owner confirmed logout; the application host pops the
 * whole Rider graph so a signed-out account cannot return with Back.
 */
fun NavGraphBuilder.riderNavGraph(
    riderHomeViewModelFactory: dev.ridehailing.mobile.presentation.rider.home.RiderHomeViewModel.Factory? = null,
    riderBookingViewModelFactory: RiderBookingViewModel.Factory? = null,
    activeTripViewModelFactoryProvider: ((String) -> RiderActiveTripViewModel.Factory)? = null,
    riderTripHistoryViewModelFactory: dev.ridehailing.mobile.presentation.rider.history.RiderTripHistoryViewModel.Factory? = null,
    onNavigateToBooking: () -> Unit = {},
    onNavigateToTrip: (String) -> Unit = {},
    onNavigateToHistory: () -> Unit = {},
    onSessionEnded: () -> Unit = {}
) {
    navigation<RiderGraph>(
        startDestination = RiderHome
    ) {
        composable<RiderHome> {
            dev.ridehailing.mobile.presentation.rider.home.RiderHomeScreen(
                viewModelFactory = riderHomeViewModelFactory,
                onNavigateToBooking = onNavigateToBooking,
                onNavigateToTrip = onNavigateToTrip,
                onNavigateToHistory = onNavigateToHistory,
                onSessionEnded = onSessionEnded
            )
        }
        composable<RiderBooking> {
            RiderBookingScreen(
                viewModelFactory = riderBookingViewModelFactory,
                onNavigateToTrip = onNavigateToTrip
            )
        }
        composable<RiderTrip> { backStackEntry ->
            val route = backStackEntry.toRoute<RiderTrip>()
            val factory = activeTripViewModelFactoryProvider?.invoke(route.tripId)
            RiderActiveTripScreen(viewModelFactory = factory)
        }
        composable<RiderTripHistory> {
            dev.ridehailing.mobile.presentation.rider.history.RiderTripHistoryScreen(
                viewModelFactory = riderTripHistoryViewModelFactory
            )
        }
    }
}
