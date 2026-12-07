package dev.ridehailing.mobile.presentation.rider.home

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import org.junit.Rule
import org.junit.Test

/**
 * Owner-reported Home defect (item 2): the service-tier cards moved a purely
 * local highlight while the authoritative tier and the fare stayed in Booking.
 *
 * The decision is that the row is **information only**, so this test pins the
 * absence of the affordance rather than a callback: the cards must expose no
 * click action and no selected state, the tier names must still be listed, and
 * the sheet must say where the choice actually happens. Requires a
 * device/emulator.
 */
class RiderHomeServiceCardsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    /** Fails when a node carries a `Selected` state, i.e. looks selectable. */
    private val withoutSelectedState = SemanticsMatcher("has no selected state") { node ->
        !node.config.contains(SemanticsProperties.Selected)
    }

    private fun setHomeContent() {
        composeTestRule.setContent {
            RideHailingTheme {
                RiderHomeScreenContent(
                    uiState = RiderHomeUiState.Content(),
                    onAction = {}
                )
            }
        }
    }

    @Test
    fun serviceTiersAreListedWithoutAnyClickAffordance() {
        setHomeContent()

        listOf("Xe máy", "Ô tô", "Xe lớn").forEach { tier ->
            composeTestRule.onNodeWithText(tier)
                .performScrollTo()
                .assertIsDisplayed()
                // No ripple and no button role...
                .assertHasNoClickAction()
                // ...and no selected state either.
                .assert(withoutSelectedState)
        }
    }

    @Test
    fun serviceTiersPointAtTheBookingStepInsteadOfPretendingToSelect() {
        setHomeContent()

        composeTestRule.onNodeWithText("Chọn loại xe ở bước đặt xe.")
            .performScrollTo()
            .assertIsDisplayed()

        // The old affordance copy must not come back: "Chọn" was the card's
        // price line and the old subtitle invited a selection that never existed.
        composeTestRule.onNodeWithText("Chọn dịch vụ phù hợp với bạn").assertDoesNotExist()
        composeTestRule.onNodeWithText("Chọn").assertDoesNotExist()
    }
}
