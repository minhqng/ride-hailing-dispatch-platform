package dev.ridehailing.mobile.presentation.a11y

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.designsystem.components.ConflictStateView
import dev.ridehailing.mobile.presentation.designsystem.components.EmptyState
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.driver.trip.DriverTripScreenContent
import dev.ridehailing.mobile.presentation.driver.trip.DriverTripUiState
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingInput
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingScreenContent
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class CompactRecoveryActionTest(private val case: String, private val action: String) {
    @get:Rule val compose = createComposeRule()

    @Test
    fun recoveryActionCanBeScrolledIntoShortWindowWithLargeText() {
        var actions = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                RideHailingTheme {
                    Box(Modifier.sizeIn(maxWidth = 320.dp, maxHeight = 240.dp)) {
                        when (case) {
                            "error" -> ErrorState(message, onRetryClick = { actions++ })
                            "nested-error" -> Column(Modifier.verticalScroll(rememberScrollState())) {
                                ErrorState(message, onRetryClick = { actions++ })
                            }
                            "empty" -> EmptyState("No current offer", message, actionText = "Refresh", onActionClick = { actions++ })
                            "conflict" -> ConflictStateView(onRefresh = { actions++ }, message = message)
                            "driver-unknown" -> DriverTripScreenContent(
                                DriverTripUiState.UnknownOutcome(message, "Start"), false, onAction = { actions++ })
                            "booking-offline" -> RiderBookingScreenContent(
                                RiderBookingUiState.NetworkUnavailable(message, RiderBookingInput()), { actions++ })
                            else -> error("Unknown compact recovery fixture: $case")
                        }
                    }
                }
            }
        }
        assertEquals(0, actions)
        compose.onNodeWithText(action).performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, actions)
    }

    companion object {
        private const val message = "Network unavailable. The last confirmed state is retained. Recheck the server before retrying."
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun cases() = listOf(
            arrayOf("error", "Retry"), arrayOf("nested-error", "Retry"), arrayOf("empty", "Refresh"),
            arrayOf("conflict", "Refresh State"), arrayOf("driver-unknown", "Reconcile Status"),
            arrayOf("booking-offline", "Retry request"),
        )
    }
}
