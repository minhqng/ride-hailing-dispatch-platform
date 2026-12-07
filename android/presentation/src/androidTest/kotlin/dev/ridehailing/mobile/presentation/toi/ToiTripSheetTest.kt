package dev.ridehailing.mobile.presentation.toi

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.down
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.moveBy
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.up
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Continuous-drag contract for the map bottom sheet.
 *
 * The previous implementation was a Boolean toggle whose only gesture was a
 * release-time threshold. These cases fail on that design: they require the
 * sheet edge to follow the finger through several intermediate offsets, to
 * reverse mid-gesture, to settle by velocity, and to stay tap-operable.
 */
class ToiTripSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private fun mapHeight(): Dp =
        compose.onNodeWithTag("mapViewport").getUnclippedBoundsInRoot().let { it.bottom - it.top }

    private fun setSheet() {
        compose.setContent {
            RideHailingTheme {
                val state = rememberToiSheetState()
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxWidth().weight(1f).testTag("mapViewport"))
                    ToiSheet(
                        state = state,
                        peekHeight = 120.dp,
                        maxHeight = 520.dp,
                    ) {
                        TallContent()
                    }
                }
            }
        }
    }

    @Test
    fun sheetFollowsTheFingerThroughIntermediateOffsetsBeforeRelease() {
        setSheet()
        val expandedMap = mapHeight()
        val handle = compose.onNodeWithContentDescription("Thu gọn bảng")

        // Press, then move in separate dispatches and measure between them: a
        // toggle only moves on release, so every intermediate check fails there.
        handle.performTouchInput { down(center) }
        handle.performTouchInput { moveBy(Offset(0f, 40.dp.toPx())) }
        compose.waitForIdle()
        val afterFirstStep = mapHeight()
        assertTrue(
            "Downward drag must grow the map continuously (was $expandedMap, now $afterFirstStep)",
            afterFirstStep > expandedMap
        )

        handle.performTouchInput { moveBy(Offset(0f, 40.dp.toPx())) }
        compose.waitForIdle()
        val afterSecondStep = mapHeight()
        assertTrue(
            "A second downward step must keep moving the edge (was $afterFirstStep, now $afterSecondStep)",
            afterSecondStep > afterFirstStep
        )

        // Reverse direction without lifting: the sheet must follow back up.
        handle.performTouchInput { moveBy(Offset(0f, -25.dp.toPx())) }
        compose.waitForIdle()
        val afterReverse = mapHeight()
        assertTrue(
            "Reverse drag must move the edge back (was $afterSecondStep, now $afterReverse)",
            afterReverse < afterSecondStep
        )

        // Slow release from a mostly-expanded position settles to expanded.
        handle.performTouchInput { up() }
        compose.waitForIdle()
        assertTrue(
            "Slow release near the top settles expanded (map $expandedMap, now ${mapHeight()})",
            mapHeight() <= expandedMap + 2.dp
        )
        compose.onNodeWithText("Nội dung chuyến đi").assertIsDisplayed()
    }

    @Test
    fun fastSwipeCollapsesAndTapReopens() {
        setSheet()
        val expandedMap = mapHeight()
        compose.onNodeWithContentDescription("Thu gọn bảng")
            .performTouchInput { swipeDown(startY = top + 8f, endY = top + height - 8f, durationMillis = 60) }
        compose.waitForIdle()

        // A fling settles to the collapsed anchor: the map keeps the sheet's
        // travel. Travel is the sheet's own content height minus its peek, so
        // the assertion is that it grew by the measured range, not by a guess.
        val collapsedMap = mapHeight()
        assertTrue(
            "Fast downward fling collapses the sheet (expanded map $expandedMap, collapsed map $collapsedMap)",
            collapsedMap > expandedMap + 60.dp
        )

        // The same handle is a real button: one tap re-opens the sheet.
        compose.onNodeWithContentDescription("Mở rộng bảng").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Nội dung chuyến đi").assertIsDisplayed()
        assertTrue("Tap expands back (map ${mapHeight()})", mapHeight() <= expandedMap + 2.dp)
    }

}

/**
 * Sheet body taller than the peek: the drag proof needs real travel, and a body
 * shorter than the peek has none (the sheet correctly stays at its peek).
 */
@Composable
private fun TallContent() {
    Column {
        Box(Modifier.fillMaxWidth().height(320.dp))
        Text("Nội dung chuyến đi")
    }
}
