package dev.ridehailing.mobile.presentation.visual

import android.app.Activity
import android.graphics.Bitmap
import android.os.Build
// PixelCopy moved from android.graphics to android.view on API 36+ platforms;
// androidTest compiles against compileSdk 37 and runs on the API 36 emulator.
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Visual-baseline capture support.
 *
 * Captures the app's OWN window via the PixelCopy platform API (API 29+), so no extra
 * permission, no system-bar privacy surface, and no external screenshot tooling is
 * needed. Writes PNGs plus self-describing metadata sidecars under the app-under-test
 * external files directory; the host pulls them with `adb pull`. Test-only support:
 * never referenced by production source.
 */
object VisualSnapshots {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    fun visualDir(): File {
        val dir = File(instrumentation.targetContext.getExternalFilesDir(null), "visual-baseline")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun cleanVisualDir() {
        visualDir().deleteRecursively()
        visualDir().mkdirs()
    }

    private fun hostedActivity(rule: ComposeTestRule): Activity? =
        (rule as? AndroidComposeTestRule<*, *>)?.activity

    /**
     * Captures the current app window content. Returns false (NOT_CAPTURED) when the
     * window is not laid out or the platform copy fails; callers must surface that as
     * NOT_CAPTURED rather than fabricating a test.
     */
    fun captureWindow(rule: ComposeTestRule, outputFile: File): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Log.w(SNAPSHOT_TAG, "PixelCopy window capture needs API 29+; device is ${Build.VERSION.SDK_INT}")
            return false
        }
        val activity = hostedActivity(rule) ?: run {
            Log.w(SNAPSHOT_TAG, "Rule hosts no activity; cannot capture ${outputFile.name}")
            return false
        }
        val window = activity.window
        val decor = window.decorView
        if (decor.width == 0 || decor.height == 0) {
            Log.w(SNAPSHOT_TAG, "Window has zero bounds; skipping capture of ${outputFile.name}")
            return false
        }
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        val latch = CountDownLatch(1)
        val success = AtomicBoolean(false)

        val listener = PixelCopy.OnPixelCopyFinishedListener { result: Int ->
            try {
                if (result == PixelCopy.SUCCESS) {
                    FileOutputStream(outputFile).use { out ->
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                    success.set(true)
                } else {
                    Log.w(SNAPSHOT_TAG, "PixelCopy failed with result=$result for ${outputFile.name}")
                }
            } finally {
                latch.countDown()
            }
        }

        rule.runOnUiThread {
            PixelCopy.request(window, bitmap, listener, Handler(Looper.getMainLooper()))
        }
        return if (latch.await(10, TimeUnit.SECONDS)) success.get() else false
    }

    fun writeMetadata(
        rule: ComposeTestRule,
        baseName: String,
        screen: String,
        stateDescription: String,
        reachability: String,
        captured: Boolean
    ): Boolean {
        val activity = hostedActivity(rule)
        if (activity == null) {
            Log.w(SNAPSHOT_TAG, "Rule hosts no activity; metadata for $baseName incomplete")
            writeMinimalMetadata(baseName, screen, stateDescription, reachability, captured)
            return false
        }
        val config = activity.resources.configuration
        val metadata = buildString {
            appendLine("SCREEN: $screen")
            appendLine("STATE: $stateDescription")
            appendLine("REACHABILITY: $reachability")
            appendLine("CAPTURED: $captured")
            appendLine("API_LEVEL: ${Build.VERSION.SDK_INT}")
            appendLine("WINDOW_WIDTH_DP: ${config.screenWidthDp}")
            appendLine("WINDOW_HEIGHT_DP: ${config.screenHeightDp}")
            appendLine("FONT_SCALE: ${config.fontScale}")
            appendLine("DENSITY_DPI: ${config.densityDpi}")
            appendLine("TIMESTAMP: ${Instant.now()}")
        }
        File(visualDir(), "$baseName.txt").writeText(metadata)
        return true
    }

    private fun writeMinimalMetadata(
        baseName: String,
        screen: String,
        stateDescription: String,
        reachability: String,
        captured: Boolean
    ) {
        val metadata = buildString {
            appendLine("SCREEN: $screen")
            appendLine("STATE: $stateDescription")
            appendLine("REACHABILITY: $reachability")
            appendLine("CAPTURED: $captured")
            appendLine("API_LEVEL: ${Build.VERSION.SDK_INT}")
            appendLine("TIMESTAMP: ${Instant.now()}")
        }
        File(visualDir(), "$baseName.txt").writeText(metadata)
    }

    fun recordNotCaptured(
        rule: ComposeTestRule,
        baseName: String,
        screen: String,
        stateDescription: String,
        reachability: String,
        reason: String
    ) {
        writeMetadata(rule, baseName, screen, stateDescription, reachability, captured = false)
        val sidecar = File(visualDir(), "$baseName.txt")
        sidecar.appendText("\nNOT_CAPTURED_REASON: $reason\n")
        Log.w(SNAPSHOT_TAG, "NOT_CAPTURED $baseName: $reason")
    }

    const val SNAPSHOT_TAG = "VisualSnapshot"
}
