package dev.ridehailing.mobile.presentation.driver.trip

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.domain.trip.TripStartGuard
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Instrumented Compose tests for [PickupPinEntry] (D-W12-02, D-W12-10, D-W12-12).
 * Deterministic test-only PIN values; no production data. The submit callback is a
 * presentation event only — no test asserts or fabricates a server verification result.
 */
class PickupPinEntryTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val testPin = "123456"
    private val expectedLength = testPin.length

    private fun setEntry(
        resetKey: Any? = null,
        enabled: Boolean = true,
        errorMessage: String? = null,
        submissions: MutableList<String> = mutableListOf()
    ) {
        composeTestRule.setContent {
            RideHailingTheme {
                PickupPinEntry(
                    expectedLength = expectedLength,
                    onSubmit = { submissions.add(it) },
                    resetKey = resetKey,
                    enabled = enabled,
                    errorMessage = errorMessage
                )
            }
        }
    }

    @Test
    fun initialState_emptyInput_submitAndClearDisabled() {
        setEntry()

        composeTestRule.onNodeWithTag("pickup_pin_progress")
            .assertExists()
            .fetchSemanticsNode()
            .let { node ->
                assertEquals(
                    "Đã nhập 0/$expectedLength chữ số",
                    node.config[SemanticsProperties.Text].single().text
                )
            }
        composeTestRule.onNodeWithTag("pickup_pin_submit").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("pickup_pin_clear").assertIsNotEnabled()
    }

    @Test
    fun input_filtersNonDigitCharacters() {
        val submissions = mutableListOf<String>()
        setEntry(submissions = submissions)

        composeTestRule.onNodeWithTag("pickup_pin_input").performTextInput("12ab34!c56")

        val editable = composeTestRule.onNodeWithTag("pickup_pin_input")
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertEquals("\u2022".repeat(6), editable)
        composeTestRule.onNodeWithText("Đã nhập 6/$expectedLength chữ số").assertExists()
        composeTestRule.onNodeWithTag("pickup_pin_submit").performClick()
        assertEquals(listOf(testPin), submissions)
    }

    @Test
    fun input_cappedAtExpectedLength() {
        val submissions = mutableListOf<String>()
        setEntry(submissions = submissions)

        composeTestRule.onNodeWithTag("pickup_pin_input").performTextInput("1234567890")

        val editable = composeTestRule.onNodeWithTag("pickup_pin_input")
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertEquals("\u2022".repeat(expectedLength), editable)
        composeTestRule.onNodeWithTag("pickup_pin_submit").performClick()
        assertEquals(listOf(testPin), submissions)
    }

    @Test
    fun expectedLength_isParameterized_notHardcoded() {
        val submissions = mutableListOf<String>()
        composeTestRule.setContent {
            RideHailingTheme {
                PickupPinEntry(
                    expectedLength = 4,
                    onSubmit = { submissions.add(it) }
                )
            }
        }

        composeTestRule.onNodeWithTag("pickup_pin_input").performTextInput("987654")
        composeTestRule.onNodeWithText("Đã nhập 4/4 chữ số").assertExists()
        composeTestRule.onNodeWithTag("pickup_pin_submit").assertIsEnabled().performClick()
        assertEquals(listOf("9876"), submissions)
    }

    @Test
    fun completeInput_enablesSubmit_emitsPinOnce_noVerifiedStateRendered() {
        val submissions = mutableListOf<String>()
        setEntry(submissions = submissions)

        composeTestRule.onNodeWithTag("pickup_pin_input").performTextInput(testPin)
        composeTestRule.onNodeWithTag("pickup_pin_submit").assertIsEnabled().performClick()

        assertEquals(listOf(testPin), submissions)
        composeTestRule.onNodeWithText("Đã xác minh").assertDoesNotExist()
        composeTestRule.onNodeWithText("Bắt đầu chuyến").assertDoesNotExist()
    }

    @Test
    fun buttonThenImeDoneInSameChallengeDispatchesOnce() {
        val submissions = mutableListOf<String>()
        setEntry(resetKey = "current-session-current-challenge", submissions = submissions)
        composeTestRule.onNodeWithTag("pickup_pin_input").performTextInput(testPin)
        composeTestRule.onNodeWithTag("pickup_pin_submit").performClick()
        composeTestRule.onNodeWithTag("pickup_pin_input").performImeAction()
        assertEquals(listOf(testPin), submissions)
    }

    @Test
    fun clearAllowsSamePinRetryAfterResolvedRejection() {
        val submissions = mutableListOf<String>()
        setEntry(submissions = submissions)
        composeTestRule.onNodeWithTag("pickup_pin_input").performTextInput(testPin)
        composeTestRule.onNodeWithTag("pickup_pin_input").performImeAction()
        composeTestRule.onNodeWithTag("pickup_pin_clear").performClick()
        composeTestRule.onNodeWithTag("pickup_pin_input").performTextInput(testPin)
        composeTestRule.onNodeWithTag("pickup_pin_submit").performClick()
        assertEquals(listOf(testPin, testPin), submissions)
    }

    @Test
    fun repeatedTap_emitsSingleSubmissionForSamePin() {
        val submissions = mutableListOf<String>()
        setEntry(submissions = submissions)

        composeTestRule.onNodeWithTag("pickup_pin_input").performTextInput(testPin)
        composeTestRule.onNodeWithTag("pickup_pin_submit").performClick()
        composeTestRule.onNodeWithTag("pickup_pin_submit").performClick()

        assertEquals(listOf(testPin), submissions)
    }

    @Test
    fun incompleteInput_submitDisabled() {
        val submissions = mutableListOf<String>()
        setEntry(submissions = submissions)

        composeTestRule.onNodeWithTag("pickup_pin_input").performTextInput("123")
        composeTestRule.onNodeWithTag("pickup_pin_submit").assertIsNotEnabled()
        assertTrue(submissions.isEmpty())
    }

    @Test
    fun clear_resetsInputAndDisablesActions() {
        setEntry()

        composeTestRule.onNodeWithTag("pickup_pin_input").performTextInput(testPin)
        composeTestRule.onNodeWithTag("pickup_pin_clear").assertIsEnabled().performClick()

        composeTestRule.onNodeWithText("Đã nhập 0/$expectedLength chữ số").assertExists()
        composeTestRule.onNodeWithTag("pickup_pin_submit").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("pickup_pin_clear").assertIsNotEnabled()
    }

    @Test
    fun displayedText_isMasked_doesNotExposePin() {
        setEntry()

        composeTestRule.onNodeWithTag("pickup_pin_input").performTextInput(testPin)

        val node = composeTestRule.onNodeWithTag("pickup_pin_input").fetchSemanticsNode()
        val editable = node.config[SemanticsProperties.EditableText].text
        assertEquals(
            "Field semantics must expose only masked characters",
            "\u2022".repeat(expectedLength),
            editable
        )
        assertFalse(editable.contains(testPin))
        if (node.config.contains(SemanticsProperties.Text)) {
            node.config[SemanticsProperties.Text].forEach { annotated ->
                assertFalse(
                    "Displayed semantics must not contain the raw PIN",
                    annotated.text.contains(testPin)
                )
            }
        }
    }

    @Test
    fun accessibility_labelAndInstructionsPresent() {
        setEntry()

        composeTestRule.onNodeWithText("Mã PIN đón khách").assertExists()
        composeTestRule.onNodeWithText(
            "Nhập mã PIN của hành khách để xác minh trước khi bắt đầu."
        ).assertExists()
        composeTestRule.onNodeWithTag("pickup_pin_submit").assertIsDisplayed()
        composeTestRule.onNodeWithTag("pickup_pin_clear").assertIsDisplayed()
    }

    @Test
    fun errorMessage_isPresentedWithoutLocalVerdict() {
        setEntry(errorMessage = "Không thể xác minh mã PIN. Thử lại.")

        composeTestRule.onNodeWithText("Không thể xác minh mã PIN. Thử lại.").assertExists()
        composeTestRule.onNodeWithText("Đã xác minh").assertDoesNotExist()
    }

    @Test
    fun imeActionDone_submitsOnlyWhenComplete() {
        val submissions = mutableListOf<String>()
        setEntry(submissions = submissions)

        composeTestRule.onNodeWithTag("pickup_pin_input").performTextInput("123")
        composeTestRule.onNodeWithTag("pickup_pin_input").performImeAction()
        assertTrue(submissions.isEmpty())

        composeTestRule.onNodeWithTag("pickup_pin_input").performTextInput("456")
        composeTestRule.onNodeWithTag("pickup_pin_input").performImeAction()
        assertEquals(listOf(testPin), submissions)
    }

    @Test
    fun resetKeyChange_discardsPin() {
        composeTestRule.setContent {
            RideHailingTheme {
                var contextKey by remember { mutableStateOf("assignment-1") }
                Column {
                    TextButton(
                        onClick = { contextKey = "assignment-2" },
                        modifier = Modifier.testTag("host_change_context")
                    ) {
                        Text("Change assignment")
                    }
                    PickupPinEntry(
                        expectedLength = expectedLength,
                        onSubmit = {},
                        resetKey = contextKey
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("pickup_pin_input").performTextInput(testPin)
        composeTestRule.onNodeWithText("Đã nhập $expectedLength/$expectedLength chữ số").assertExists()

        composeTestRule.onNodeWithTag("host_change_context").performClick()

        composeTestRule.onNodeWithText("Đã nhập 0/$expectedLength chữ số").assertExists()
        composeTestRule.onNodeWithTag("pickup_pin_submit").assertIsNotEnabled()
    }

    @Test
    fun unrelatedRecomposition_preservesEnteredPin() {
        composeTestRule.setContent {
            RideHailingTheme {
                var counter by remember { mutableIntStateOf(0) }
                Column {
                    TextButton(
                        onClick = { counter++ },
                        modifier = Modifier.testTag("host_recompose")
                    ) {
                        Text("Recompose $counter")
                    }
                    PickupPinEntry(
                        expectedLength = expectedLength,
                        onSubmit = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("pickup_pin_input").performTextInput("1234")
        composeTestRule.onNodeWithTag("host_recompose").performClick()
        composeTestRule.onNodeWithTag("host_recompose").performClick()

        composeTestRule.onNodeWithText("Đã nhập 4/$expectedLength chữ số").assertExists()
        val editable = composeTestRule.onNodeWithTag("pickup_pin_input")
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertEquals("\u2022".repeat(4), editable)
    }

    @Test
    fun touchTargets_clearAndSubmit_atLeast48dp() {
        setEntry()

        val minPx = with(composeTestRule.density) { 48.dp.toPx() }
        listOf("pickup_pin_clear", "pickup_pin_submit").forEach { tag ->
            val bounds = composeTestRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            assertTrue(
                "$tag width ${bounds.width} must be >= 48dp ($minPx px)",
                bounds.width >= minPx
            )
            assertTrue(
                "$tag height ${bounds.height} must be >= 48dp ($minPx px)",
                bounds.height >= minPx
            )
        }
    }

    @Test
    fun keyboardVisible_submitStaysReachableInShortScrollableHost() {
        var imeBottomPx by mutableIntStateOf(0)
        composeTestRule.setContent {
            RideHailingTheme {
                val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
                SideEffect { imeBottomPx = imeBottom }
                AppScaffold { padding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .height(220.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                        ) {
                            PickupPinEntry(
                                expectedLength = expectedLength,
                                onSubmit = {}
                            )
                        }
                    }
                }
            }
        }

        composeTestRule.onNodeWithTag("pickup_pin_input").performTouchInput { click() }
        composeTestRule.waitUntil(10_000) { imeBottomPx > 0 }
        composeTestRule.onNodeWithTag("pickup_pin_submit")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun keyboardVisible_submitCanBeScrolledAboveIme() {
        var imeBottomPx by mutableIntStateOf(0)
        composeTestRule.setContent {
            RideHailingTheme {
                val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
                SideEffect { imeBottomPx = imeBottom }
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                ) {
                    Spacer(modifier = Modifier.height(1200.dp))
                    PickupPinEntry(
                        expectedLength = expectedLength,
                        onSubmit = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("pickup_pin_input")
            .performScrollTo()
            .performTouchInput { click() }
        composeTestRule.waitUntil(10_000) { imeBottomPx > 0 }
        assertTrue("Software keyboard must be visible for this proof", imeBottomPx > 0)

        composeTestRule.onNodeWithTag("pickup_pin_submit").performScrollTo()
        composeTestRule.onRoot().performTouchInput { swipeUp() }
        composeTestRule.waitForIdle()

        val rootHeight = composeTestRule.onRoot().fetchSemanticsNode().boundsInRoot.height
        val submitBottom = composeTestRule.onNodeWithTag("pickup_pin_submit")
            .fetchSemanticsNode().boundsInRoot.bottom
        assertTrue(
            "Submit action (bottom=$submitBottom) must be scrollable above the IME top " +
                "(root=$rootHeight, ime=$imeBottomPx); requires imePadding content reservation",
            submitBottom <= rootHeight - imeBottomPx + 1f
        )
    }

    @Test
    fun disabledHost_disablesInputAndActions() {
        setEntry(enabled = false)

        composeTestRule.onNodeWithTag("pickup_pin_input").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("pickup_pin_submit").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("pickup_pin_clear").assertIsNotEnabled()
    }

    @Test
    fun submitEvent_cannotFabricateVerificationOrEnableStartTrip() {
        val submissions = mutableListOf<String>()
        setEntry(submissions = submissions)

        composeTestRule.onNodeWithTag("pickup_pin_input").performTextInput(testPin)
        composeTestRule.onNodeWithTag("pickup_pin_submit").performClick()
        assertEquals(listOf(testPin), submissions)

        val trip = TripSnapshot(
            tripId = "trip-w12-test",
            state = "READY_TO_START",
            statusVersion = 1L,
            pickup = GeoPoint(10.762622, 106.660172),
            dropoff = GeoPoint(10.776889, 106.700806),
            fareAmountMinor = 150000L,
            fareCurrency = "VND",
            matchingRound = 1,
            assignedDriverId = "driver-123",
            reservationId = "res-456",
            isPaymentAuthorized = true,
            createdAt = "2026-11-18T10:00:00Z",
            lastUpdatedAt = "2026-11-18T10:05:00Z"
        )
        assertFalse(
            "A presentation submit event must not enable StartTrip without server verification",
            TripStartGuard.canStart(trip, "driver-123", "res-456", PickupVerificationState.Unverified)
        )
        composeTestRule.onNodeWithText("Đã xác minh").assertDoesNotExist()
    }
}
