package dev.ridehailing.mobile.presentation.rider.home

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * N18 instrumented proof: the Rider Home shell exposes a Sign Out entry and
 * dispatches the EndSession action. ViewModel unit tests own the auth-owner
 * delegation and navigation-signal proof; this test only proves UI
 * reachability. Requires a device/emulator.
 */
class RiderHomeLogoutEntryTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    // No spaces: D8 rejects generated lambda class names with spaces below DEX 040.
    fun contentExposesSignOutEntryAndDispatchesEndSession() {
        val actions = mutableListOf<RiderHomeUiAction>()
        composeTestRule.setContent {
            RideHailingTheme {
                RiderHomeScreenContent(
                    uiState = RiderHomeUiState.Content(),
                    onAction = actions::add
                )
            }
        }

        composeTestRule.onNodeWithText("Đăng xuất").performScrollTo().assertIsDisplayed().performClick()

        composeTestRule.runOnIdle {
            assertEquals(listOf<RiderHomeUiAction>(RiderHomeUiAction.EndSession), actions)
        }
    }

    @Test
    fun incompleteSignOutMessageIsVisibleAndRetryable() {
        val actions = mutableListOf<RiderHomeUiAction>()
        composeTestRule.setContent {
            RideHailingTheme {
                RiderHomeScreenContent(
                    uiState = RiderHomeUiState.Content(
                        statusMessage = "Sign-out could not finish. Retry Sign Out."
                    ),
                    onAction = actions::add
                )
            }
        }

        composeTestRule.onNodeWithText("Sign-out could not finish. Retry Sign Out.")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Đăng xuất").performScrollTo().assertIsDisplayed().performClick()
        composeTestRule.runOnIdle {
            assertEquals(listOf<RiderHomeUiAction>(RiderHomeUiAction.EndSession), actions)
        }
    }
}
