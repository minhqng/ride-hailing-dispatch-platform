package dev.ridehailing.mobile.presentation.driver.income

import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import dev.ridehailing.mobile.domain.driver.DriverRatingSummary
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverRatingUiState
import org.junit.Rule
import org.junit.Test

/** The income rating card renders real stars only from a loaded server aggregate. */
class DriverIncomeRatingScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(rating: DriverRatingUiState) {
        composeTestRule.setContent {
            DriverIncomeScreenContent(
                uiState = DriverHomeUiState.Content(rating = rating),
                onAction = {}
            )
        }
    }

    @Test
    fun loadedAggregateShowsStarsAverageAndCount() {
        setContent(
            DriverRatingUiState.Loaded(
                DriverRatingSummary(average = 4.5, count = 2)
            )
        )

        composeTestRule.onNodeWithTag("driver_income_rating_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("driver_income_rating_stars").assertIsDisplayed()
        composeTestRule.onNodeWithText("4,5/5 · 2 đánh giá").assertIsDisplayed()
    }

    @Test
    fun zeroCountShowsNoRatingsInsteadOfZeroStars() {
        setContent(
            DriverRatingUiState.Loaded(
                DriverRatingSummary(average = null, count = 0)
            )
        )

        composeTestRule.onNodeWithText("Chưa có đánh giá").assertIsDisplayed()
    }

    @Test
    fun loadingShowsNeutralPlaceholderWithoutStars() {
        setContent(DriverRatingUiState.Loading)

        composeTestRule.onNodeWithText("Đang tải đánh giá…").assertIsDisplayed()
        composeTestRule.onNodeWithTag("driver_income_rating_stars").assertDoesNotExist()
    }
}
