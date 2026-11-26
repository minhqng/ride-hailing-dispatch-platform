package dev.ridehailing.mobile.presentation.designsystem

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.LiveRegionMode
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.CheckingStatusIndicator
import dev.ridehailing.mobile.presentation.designsystem.components.ConflictStateView
import dev.ridehailing.mobile.presentation.designsystem.components.OfflineBanner
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Instrumented Compose UI tests for common resilience UX components (D-W02-06, D-W02-09).
 */
class ResilienceComponentsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun loadingButtonRetainsActionNameAndDisabledProgressState() {
        composeTestRule.setContent {
            RideHailingTheme { PrimaryButton("Request ride", {}, isLoading = true) }
        }
        composeTestRule.onNodeWithContentDescription("Request ride")
            .assertIsNotEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "In progress"))
    }

    @Test
    fun loadingMessageIsOnePoliteStatusAnnouncement() {
        composeTestRule.setContent {
            RideHailingTheme { LoadingState(message = "Rechecking trip") }
        }
        composeTestRule.onNodeWithText("Rechecking trip")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun offlineBanner_displaysOfflineMessage() {
        composeTestRule.setContent {
            RideHailingTheme {
                OfflineBanner(message = "Offline network test")
            }
        }

        composeTestRule.onNodeWithText("Offline network test").assertExists()
    }

    @Test
    fun checkingStatusIndicator_displaysCheckingMessage() {
        composeTestRule.setContent {
            RideHailingTheme {
                CheckingStatusIndicator(statusText = "Checking driver status…")
            }
        }

        composeTestRule.onNodeWithText("Checking driver status…").assertExists()
    }

    @Test
    fun conflictStateView_displaysConflictAndInvokesRefresh() {
        var refreshed = false

        composeTestRule.setContent {
            RideHailingTheme {
                ConflictStateView(
                    title = "Conflict Test",
                    message = "Version conflict occurred",
                    refreshButtonText = "Refresh Now",
                    onRefresh = { refreshed = true }
                )
            }
        }

        composeTestRule.onNodeWithText("Conflict Test").assertExists()
        composeTestRule.onNodeWithText("Version conflict occurred").assertExists()
        composeTestRule.onNodeWithText("Refresh Now").assertExists().performClick()

        assertTrue("Clicking refresh button must invoke callback", refreshed)
    }
}
