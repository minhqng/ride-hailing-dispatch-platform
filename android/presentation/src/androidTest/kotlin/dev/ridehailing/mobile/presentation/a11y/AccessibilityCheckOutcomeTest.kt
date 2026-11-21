package dev.ridehailing.mobile.presentation.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class AccessibilityCheckOutcomeTest {
    @Test
    fun successfulCheckPasses() {
        assertEquals(
            W14AccessibilityCheckOutcome.CheckExecutedAndPassed,
            executeAccessibilityCheck {},
        )
    }

    @Test
    fun runtimeInfrastructureFailureIsNotAnAccessibilityFinding() {
        assertEquals(
            W14AccessibilityCheckOutcome.TestInfrastructureFailure("checker unavailable"),
            executeAccessibilityCheck { throw IllegalStateException("checker unavailable") },
        )
    }

    @Test
    fun errorsPropagateWithoutBeingReclassified() {
        val error = AssertionError("engine error")
        try {
            executeAccessibilityCheck { throw error }
            org.junit.Assert.fail("Errors must propagate")
        } catch (actual: AssertionError) {
            assertSame(error, actual)
        }
    }
}
