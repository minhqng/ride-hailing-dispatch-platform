package dev.ridehailing.mobile.presentation.driver.trip

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * D-W12-08: entered PIN must not survive Activity recreation.
 *
 * This is configuration-recreation proof (a replacement Activity instance and a
 * fresh composition), not OS process-death proof. The component holds the PIN in
 * remember-only state with no saveable or persistence path, so no plaintext can
 * survive process destruction; an executable process-death proof of the production
 * Driver flow requires an authenticated backend session (W12 server integration).
 */
@RunWith(AndroidJUnit4::class)
class PickupPinEntryRecreationTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun enteredPinIsDiscardedOnActivityRecreation() {
        val fixture = PickupPinRecreationFixture()
        check(PickupPinRecreationFixtures.current == null)
        PickupPinRecreationFixtures.current = fixture
        try {
            ActivityScenario.launch(PickupPinRecreationTestActivity::class.java).use { scenario ->
                compose.waitUntil(TIMEOUT_MILLIS) { fixture.activityCreations.get() == 1 }

                compose.onNodeWithTag("pickup_pin_input").performTextInput("123456")
                compose.onNodeWithTag("pickup_pin_submit").assertIsEnabled()
                compose.onNodeWithTag("pickup_pin_submit").performClick()
                assertEquals(listOf("123456"), fixture.submittedPins.toList())

                scenario.recreate()
                compose.waitUntil(TIMEOUT_MILLIS) { fixture.activityCreations.get() == 2 }

                val editable = compose.onNodeWithTag("pickup_pin_input")
                    .fetchSemanticsNode().config[SemanticsProperties.EditableText].text
                assertEquals("", editable)
                val progress = compose.onNodeWithTag("pickup_pin_progress")
                    .fetchSemanticsNode().config[SemanticsProperties.Text].single().text
                assertEquals("0 of 6 digits entered", progress)
                compose.onNodeWithTag("pickup_pin_submit").assertIsNotEnabled()
                compose.onNodeWithTag("pickup_pin_clear").assertIsNotEnabled()
                assertEquals(listOf("123456"), fixture.submittedPins.toList())
            }
        } finally {
            PickupPinRecreationFixtures.current = null
        }
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
    }
}