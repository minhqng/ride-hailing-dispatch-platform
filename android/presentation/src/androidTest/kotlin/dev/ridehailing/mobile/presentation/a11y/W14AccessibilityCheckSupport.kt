package dev.ridehailing.mobile.presentation.a11y

import android.util.Log
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityViewCheckException
import com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityValidator
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckResult.AccessibilityCheckResultType
import java.io.File
import java.time.Instant

/**
 * W14 (D-W14-01) accessibility-check foundation for instrumented Compose tests.
 *
 * Test-only support: never referenced by production source.
 *
 * Formal outcome model (T1 contract):
 * - CHECK_EXECUTED_AND_PASSED — ATF checks ran against the live semantics tree and found
 *   no failing check at the configured throw level.
 * - CHECK_EXECUTED_WITH_VIOLATIONS — checks ran and found real accessibility issues.
 *   The full checker report is preserved verbatim; T1 never repairs or suppresses it.
 * - CHECK_NOT_EXECUTED — the check could not be attempted (surface never rendered).
 * - TEST_INFRASTRUCTURE_FAILURE — the check engine itself could not run on this device
 *   (dependency, API level, or harness problem). This must fail the owning test loudly.
 *
 * No check category is disabled and no matcher is globally suppressed anywhere in
 * this file.
 */
sealed interface W14AccessibilityCheckOutcome {
    data object CheckExecutedAndPassed : W14AccessibilityCheckOutcome

    data class CheckExecutedWithViolations(val report: String) : W14AccessibilityCheckOutcome

    data class CheckNotExecuted(val reason: String) : W14AccessibilityCheckOutcome

    data class TestInfrastructureFailure(val reason: String) : W14AccessibilityCheckOutcome
}

/**
 * Enables the officially supported Compose accessibility checks (ATF-backed, shipped as
 * `ui-test-junit4-accessibility`) and executes them against the current composition
 * root, with exception classification based on the resolved artifacts (verified from
 * the bytecode of `ui-test-junit4-accessibility` 1.12.1 and accessibility-test-framework
 * 4.1.1):
 *
 * - `enableAccessibilityChecks()` registers an ATF espresso-integration
 *   `AccessibilityValidator` (defaults: latest preset, `setRunChecksFromRootView(true)`,
 *   explicitly configured here to throw on WARNING and ERROR) as the rule's
 *   `ComposeAccessibilityValidator`.
 * - When a check finds a violation, the resolved ATF validator throws
 *   `AccessibilityViewCheckException` carrying the full check report. It maps to
 *   [W14AccessibilityCheckOutcome.CheckExecutedWithViolations] with the report
 *   preserved verbatim.
 * - Any other failure (idle-sync, registration, configuration) is infrastructure, not a
 *   finding: it maps to [W14AccessibilityCheckOutcome.TestInfrastructureFailure] and
 *   must fail the owning test. Non-`Exception` throwables propagate uncaught and fail
 *   the test as errors.
 *
 * This helper never converts a failure into PASS.
 */
fun ComposeTestRule.executeW14AccessibilityChecks(): W14AccessibilityCheckOutcome {
    return try {
        waitForIdle()
        enableAccessibilityChecks(
            AccessibilityValidator()
                .setRunChecksFromRootView(true)
                .setThrowExceptionFor(AccessibilityCheckResultType.WARNING)
        )
        executeAccessibilityCheck {
            onRoot().tryPerformAccessibilityChecks()
        }
    } catch (infrastructure: Exception) {
        W14AccessibilityCheckOutcome.TestInfrastructureFailure(
            reason = infrastructure.message ?: infrastructure.toString()
        )
    }
}

internal fun executeAccessibilityCheck(check: () -> Unit): W14AccessibilityCheckOutcome =
    try {
        check()
        W14AccessibilityCheckOutcome.CheckExecutedAndPassed
    } catch (finding: AccessibilityViewCheckException) {
        W14AccessibilityCheckOutcome.CheckExecutedWithViolations(
            report = finding.message ?: finding.toString()
        )
    } catch (unexpected: Exception) {
        W14AccessibilityCheckOutcome.TestInfrastructureFailure(
            reason = unexpected.message ?: unexpected.toString()
        )
    }

/** Footnote metadata attached to every executed check (W13 device-profile discipline). */
data class W14DeviceProfile(
    val apiLevel: Int,
    val screenWidthDp: Int,
    val screenHeightDp: Int,
    val fontScale: Float,
    val densityDpi: Int
) {
    override fun toString(): String =
        "api=$apiLevel widthDp=$screenWidthDp heightDp=$screenHeightDp " +
            "fontScale=$fontScale densityDpi=$densityDpi"
}

/**
 * Reads the live device profile from the rule's hosting activity. Returns null when the
 * rule does not host an activity (never expected for these suites).
 */
fun ComposeTestRule.currentW14DeviceProfile(): W14DeviceProfile? {
    val activity = (this as? AndroidComposeTestRule<*, *>)?.activity ?: return null
    val config = activity.resources.configuration
    return W14DeviceProfile(
        apiLevel = android.os.Build.VERSION.SDK_INT,
        screenWidthDp = config.screenWidthDp,
        screenHeightDp = config.screenHeightDp,
        fontScale = config.fontScale,
        densityDpi = config.densityDpi
    )
}

/**
 * Device-side evidence writer for accessibility outcomes. Writes UTF-8 text under the
 * app-under-test external files directory so the host can `adb pull` real artifacts
 * without granting extra permissions. Nothing here is commit-eligible source.
 */
class W14A11yEvidenceWriter(private val suiteLabel: String) {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun evidenceDir(): File {
        val dir = File(instrumentation.targetContext.getExternalFilesDir(null), "w14-a11y/$suiteLabel")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun recordCheck(
        screenLabel: String,
        deviceProfile: W14DeviceProfile?,
        outcome: W14AccessibilityCheckOutcome
    ) {
        val summary = when (outcome) {
            is W14AccessibilityCheckOutcome.CheckExecutedAndPassed ->
                "RESULT: CHECK_EXECUTED_AND_PASSED"
            is W14AccessibilityCheckOutcome.CheckExecutedWithViolations ->
                "RESULT: CHECK_EXECUTED_WITH_VIOLATIONS\nVIOLATION_REPORT:\n${outcome.report}"
            is W14AccessibilityCheckOutcome.CheckNotExecuted ->
                "RESULT: CHECK_NOT_EXECUTED\nREASON: ${outcome.reason}"
            is W14AccessibilityCheckOutcome.TestInfrastructureFailure ->
                "RESULT: TEST_INFRASTRUCTURE_FAILURE\nREASON: ${outcome.reason}"
        }
        val text = buildString {
            appendLine("SCREEN: $screenLabel")
            appendLine("DEVICE: ${deviceProfile ?: "profile-unavailable"}")
            appendLine("TIMESTAMP: ${Instant.now()}")
            appendLine(summary)
        }

        val safeName = screenLabel.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val outputFile = File(evidenceDir(), "a11y-$safeName.txt")
        outputFile.writeText(text)
        Log.i("W14A11y", "[$screenLabel] $summary")
        Log.i("W14A11y", "[$screenLabel] evidence-file: ${outputFile.absolutePath}")
    }
}
