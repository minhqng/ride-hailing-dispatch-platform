package dev.ridehailing.mobile.presentation.rider.home

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import org.junit.Rule
import org.junit.Test

/**
 * Home no longer duplicates a tab-level destination.
 *
 * The sheet used to carry its own "Lịch sử" and "Đăng xuất" buttons: History is
 * the "Chuyến đi" tab and sign-out lives in "Tài khoản", so both rows were a
 * second path to the same place. This proof keeps the duplication from coming
 * back; the instrumented sign-out proof now lives on the Account screen
 * (`rider/account/RiderAccountLogoutTest`), where the control actually is.
 *
 * Requires a device/emulator.
 */
class RiderHomeLogoutEntryTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    // No spaces: D8 rejects generated lambda class names with spaces below DEX 040.
    fun homeSheetExposesNeitherSignOutNorHistoryRows() {
        composeTestRule.setContent {
            RideHailingTheme {
                RiderHomeScreenContent(
                    uiState = RiderHomeUiState.Content(),
                    onAction = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Đăng xuất").assertDoesNotExist()
        composeTestRule.onNodeWithText("Lịch sử").assertDoesNotExist()
    }

    @Test
    fun anIncompleteSignOutMessageStaysVisibleWithoutADuplicateButton() {
        // The status line is real server feedback and must survive the row removal.
        val message = "Không thể đăng xuất. Vui lòng thử lại."
        composeTestRule.setContent {
            RideHailingTheme {
                RiderHomeScreenContent(
                    uiState = RiderHomeUiState.Content(statusMessage = message),
                    onAction = {}
                )
            }
        }

        composeTestRule.onNodeWithText(message).assertIsDisplayed()
        composeTestRule.onNodeWithText("Đăng xuất").assertDoesNotExist()
    }
}
