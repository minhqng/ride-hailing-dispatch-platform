package dev.ridehailing.mobile.presentation.rider.booking

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.map.MapPointTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookingActivityRecreationTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun recreationRetainsSelectionsTargetAndValidationWithoutSubmitting() {
        val repository = BookingRecreationRepository()
        BookingRecreationFixtures.current = repository
        try {
            ActivityScenario.launch(BookingRecreationTestActivity::class.java).use { scenario ->
                lateinit var before: BookingRecreationTestActivity
                lateinit var model: RiderBookingViewModel
                scenario.onActivity {
                    before = it
                    model = ViewModelProvider(it)[RiderBookingViewModel::class.java]
                    model.onAction(RiderBookingUiAction.MapPointSelected(MapPointTarget.PICKUP, GeoPoint(0.0, 0.0)))
                    model.onAction(RiderBookingUiAction.MapPointSelected(MapPointTarget.DROPOFF, GeoPoint(1.0, 1.0)))
                }
                compose.onNodeWithContentDescription("Đổi điểm đến").performScrollTo().performClick()
                scenario.recreate()
                scenario.onActivity {
                    assertNotSame(before, it)
                    assertSame(model, ViewModelProvider(it)[RiderBookingViewModel::class.java])
                }
                compose.onNodeWithText("Chọn điểm đến — đã chọn").assertIsSelected()
                compose.onNodeWithText("Tọa độ").performScrollTo().performClick()
                compose.onNodeWithText("0.000000, 0.000000").performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("1.000000, 1.000000").performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("Đặt xe").assertIsDisplayed()
                assertEquals(0, repository.createCalls.get())
                scenario.onActivity { model.onAction(RiderBookingUiAction.PickupLongitudeChanged("181")) }
                compose.onNodeWithText("-179.000000").assertDoesNotExist()
                compose.onNodeWithText("Đặt xe").performClick()
                compose.onNodeWithText("Tọa độ ngoài phạm vi: vĩ độ -90..90, kinh độ -180..180.").assertExists()
                scenario.recreate()
                compose.onNodeWithText("Tọa độ ngoài phạm vi: vĩ độ -90..90, kinh độ -180..180.").assertExists()
                assertEquals(0, repository.createCalls.get())
                scenario.onActivity {
                    model.onAction(RiderBookingUiAction.PickupLongitudeChanged("0"))
                    model.onAction(RiderBookingUiAction.SubmitRide)
                }
                compose.waitForIdle()
                assertEquals(1, repository.createCalls.get())
                scenario.recreate()
                compose.waitForIdle()
                assertEquals(1, repository.createCalls.get())
                compose.onNodeWithText("Ride Created").assertDoesNotExist()
            }
        } finally {
            BookingRecreationFixtures.current = null
        }
    }
}
