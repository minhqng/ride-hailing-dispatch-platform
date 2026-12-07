package dev.ridehailing.mobile.presentation.toi

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.toi.driver.ToiDriverAccountScreen
import dev.ridehailing.mobile.presentation.toi.driver.ToiDriverCompleteScreen
import dev.ridehailing.mobile.presentation.toi.driver.ToiDriverInTripScreen
import dev.ridehailing.mobile.presentation.toi.driver.ToiDriverIncomeScreen
import dev.ridehailing.mobile.presentation.toi.driver.ToiDriverOfferScreen
import dev.ridehailing.mobile.presentation.toi.driver.ToiDriverPickupScreen
import dev.ridehailing.mobile.presentation.toi.driver.ToiDriverTripsScreen
import dev.ridehailing.mobile.presentation.toi.rider.ToiAccountScreen
import dev.ridehailing.mobile.presentation.toi.rider.ToiBookingConfirmScreen
import dev.ridehailing.mobile.presentation.toi.rider.ToiDestinationSearchScreen
import dev.ridehailing.mobile.presentation.toi.rider.ToiMatchingScreen
import dev.ridehailing.mobile.presentation.toi.rider.ToiPromotionsScreen
import dev.ridehailing.mobile.presentation.toi.rider.ToiTripCompleteScreen
import dev.ridehailing.mobile.presentation.toi.rider.ToiTripHistoryScreen

/**
 * Root of the debug-only TỚI demo. Every destination is a real screen; the
 * shared [ToiDemoState] drives all flows. No production code depends on this.
 */
@Composable
fun ToiDemoApp(
    state: ToiDemoState,
    modifier: Modifier = Modifier
) {
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.notice) {
        val message = state.notice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(
            message = message,
            duration = SnackbarDuration.Short,
        )
        state.clearNotice()
    }

    BackHandler(
        enabled = state.screen != ToiDemoScreen.RiderHome &&
            state.screen != ToiDemoScreen.DriverHome,
    ) {
        state.back()
    }

    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ToiBrand.Sand)
        ) {
            key(state.screen) {
                var visible by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) { visible = true }
                AnimatedVisibility(
                    visible = visible,
                    modifier = Modifier.fillMaxSize(),
                    enter = fadeIn(animationSpec = tween(240)) +
                        slideInVertically(
                            initialOffsetY = { it / 24 },
                            animationSpec = tween(300),
                        ),
                ) {
                    ToiScreenContent(state)
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 84.dp),
        )
    }
}

@Composable
private fun ToiScreenContent(state: ToiDemoState) {
    when (state.screen) {
        ToiDemoScreen.RiderHome -> ToiRiderHomeScreen(state)
        ToiDemoScreen.DestinationSearch -> ToiDestinationSearchScreen(state)
        ToiDemoScreen.BookingConfirm -> ToiBookingConfirmScreen(state)
        ToiDemoScreen.Matching -> ToiMatchingScreen(state)
        ToiDemoScreen.ActiveTrip -> ToiActiveTripScreen(state)
        ToiDemoScreen.TripComplete -> ToiTripCompleteScreen(state)
        ToiDemoScreen.TripHistory -> ToiTripHistoryScreen(state)
        ToiDemoScreen.Promotions -> ToiPromotionsScreen(state)
        ToiDemoScreen.Account -> ToiAccountScreen(state)
        ToiDemoScreen.About -> ToiAboutScreen(onBack = { state.back() })

        ToiDemoScreen.DriverHome -> ToiDriverHomeScreen(state)
        ToiDemoScreen.DriverOffer -> ToiDriverOfferScreen(state)
        ToiDemoScreen.DriverPickup -> ToiDriverPickupScreen(state)
        ToiDemoScreen.DriverInTrip -> ToiDriverInTripScreen(state)
        ToiDemoScreen.DriverComplete -> ToiDriverCompleteScreen(state)
        ToiDemoScreen.DriverTrips -> ToiDriverTripsScreen(state)
        ToiDemoScreen.DriverIncome -> ToiDriverIncomeScreen(state)
        ToiDemoScreen.DriverAccount -> ToiDriverAccountScreen(state)
    }
}

/**
 * Deep-links a screenshot/demo launch to a screen. Unknown or null keys keep
 * the rider home screen.
 */
fun seedToiDemo(state: ToiDemoState, key: String?) {
    when (key?.trim()?.lowercase()) {
        "search" -> state.seedScreen(ToiDemoScreen.DestinationSearch)
        "booking" -> state.seedScreen(ToiDemoScreen.BookingConfirm)
        "matching" -> {
            state.seedScreen(ToiDemoScreen.Matching)
            state.seedTripStage(ToiTripStage.Searching)
        }
        "trip" -> {
            state.seedScreen(ToiDemoScreen.ActiveTrip)
            state.seedTripStage(ToiTripStage.DriverAssigned)
        }
        "complete" -> {
            state.seedScreen(ToiDemoScreen.TripComplete)
            state.seedTripStage(ToiTripStage.Completed)
        }
        "history" -> state.seedScreen(ToiDemoScreen.TripHistory)
        "promos" -> state.seedScreen(ToiDemoScreen.Promotions)
        "account" -> state.seedScreen(ToiDemoScreen.Account)
        "about" -> state.seedScreen(ToiDemoScreen.About)
        "driver" -> state.seedScreen(ToiDemoScreen.DriverHome)
        "driver-offer" -> state.seedScreen(ToiDemoScreen.DriverOffer)
        "driver-pickup" -> {
            state.seedScreen(ToiDemoScreen.DriverPickup)
            state.seedTripStage(ToiTripStage.DriverAssigned)
        }
        "driver-trip" -> {
            state.seedScreen(ToiDemoScreen.DriverInTrip)
            state.seedTripStage(ToiTripStage.InTrip)
        }
        "driver-complete" -> {
            state.seedScreen(ToiDemoScreen.DriverComplete)
            state.seedTripStage(ToiTripStage.Completed)
        }
        "driver-trips" -> state.seedScreen(ToiDemoScreen.DriverTrips)
        "driver-income" -> state.seedScreen(ToiDemoScreen.DriverIncome)
        "driver-account" -> state.seedScreen(ToiDemoScreen.DriverAccount)
        else -> state.seedScreen(ToiDemoScreen.RiderHome)
    }
}
