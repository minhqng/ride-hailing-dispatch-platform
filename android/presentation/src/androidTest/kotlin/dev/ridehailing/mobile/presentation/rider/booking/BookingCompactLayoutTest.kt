package dev.ridehailing.mobile.presentation.rider.booking

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.sizeIn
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
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.map.RideMapReadiness
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Constrained production layout, deterministic map failure; native gestures are separate. */
@RunWith(Parameterized::class)
class BookingCompactLayoutTest(private val width: Int, private val height: Int, private val fontScale: Float) {
    @get:Rule val compose = createComposeRule()

    @Test
    fun summaryManualInputAndSubmitRemainReachableWithoutImplicitCommands() {
        val actions = mutableListOf<RiderBookingUiAction>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                RideHailingTheme {
                    Box(Modifier.sizeIn(maxWidth = width.dp, maxHeight = height.dp)) {
                        MapFirstBookingForm(RiderBookingInput("0", "181", "1", "1"), true, actions::add,
                            mapReadinessOverride = RideMapReadiness.UNAVAILABLE)
                    }
                }
            }
        }
        compose.onNodeWithText("Ẩn bản đồ").performScrollTo().performClick()
        compose.onNodeWithText("Hiện bản đồ").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Bản đồ tạm thời không khả dụng").assertDoesNotExist()
        compose.onNodeWithText("Xác nhận hành trình").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("0.000000, -179.000000").assertDoesNotExist()
        compose.onNodeWithText("Nhập tọa độ thủ công").performScrollTo().performClick()
        compose.onNodeWithText("Kinh độ điểm đón").performScrollTo().assertIsDisplayed()
        assertEquals(emptyList<RiderBookingUiAction>(), actions)
        compose.onNodeWithText("Đặt xe").assertIsDisplayed().performClick()
        assertEquals(listOf(RiderBookingUiAction.SubmitRide), actions)
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}x{1}-font{2}")
        fun windows() = listOf(arrayOf<Any>(320, 480, 1f), arrayOf<Any>(640, 240, 1f), arrayOf<Any>(320, 400, 2f))
    }
}
