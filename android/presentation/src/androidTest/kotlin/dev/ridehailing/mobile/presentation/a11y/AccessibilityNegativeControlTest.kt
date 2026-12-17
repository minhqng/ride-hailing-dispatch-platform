package dev.ridehailing.mobile.presentation.a11y

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Negative control for the accessibility gate: the deliberately inaccessible composable
 * below lives here and nowhere else, never in production source.
 *
 * Purpose: verify that the instrumented checker genuinely detects real violations.
 *
 * - If the checker detects the planted violation, this test PASSES (detection expected).
 * - If the checker ever degrades to a silent no-op (e.g., the validator failed to
 *   register), the outcome would be CHECK_EXECUTED_AND_PASSED and this test FAILS red.
 *
 * A passing negative-control test means detection works, not that the violating UI is
 * accessible. The opposite direction is enforced strictly by [AccessibilityFindingsSmokeTest]: its
 * assertion accepts only CHECK_EXECUTED_AND_PASSED, so any real violation fed to
 * the ordinary gate fails that gate.
 */
@RunWith(AndroidJUnit4::class)
class AccessibilityNegativeControlTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var evidenceWriter: A11yReportWriter

    @Before
    fun setUp() {
        evidenceWriter = A11yReportWriter(suiteLabel = "negative-control")
    }

    @Test
    fun negativeControl_planted24dpUnlabeledClickable_isDetectedAsViolation() {
        composeTestRule.setContent {
            // Deliberately inaccessible: clickable 24dp, no semantics label.
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clickable(onClickLabel = null) { /* no-op click sink */ }
            )
        }

        val outcome = composeTestRule.executeAccessibilityChecks()
        val profile = composeTestRule.currentDeviceProfile()
        // Record BEFORE asserting so the planted-violation report survives every outcome.
        evidenceWriter.recordCheck("negative-control-24dp-unlabeled-clickable", profile, outcome)
        org.junit.Assert.assertTrue(
            "Detection contract violated - expected CHECK_EXECUTED_WITH_VIOLATIONS, got: $outcome. " +
                "If the checker reported CHECK_EXECUTED_AND_PASSED here, the accessibility " +
                "checker is not executing and every green smoke result is meaningless.",
            outcome is AccessibilityCheckOutcome.CheckExecutedWithViolations
        )
        // The checker's actual findings travel in the report text; it must be present.
        val report =
            (outcome as AccessibilityCheckOutcome.CheckExecutedWithViolations).report
        assertNotNull(report)
    }
}
