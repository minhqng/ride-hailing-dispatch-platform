package dev.ridehailing.mobile.presentation.platform

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals

internal fun platformShell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
    InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
).bufferedReader().use { it.readText() }

/** Captures both overrides before mutation and fails loudly on incomplete restoration. */
internal class PlatformWindowOverride : AutoCloseable {
    private val sizeOutput = platformShell("wm size")
    private val densityOutput = platformShell("wm density")
    private val originalSize = override(sizeOutput, "size", "\\d+x\\d+")
    private val originalDensity = override(densityOutput, "density", "\\d+")
    private fun override(text: String, kind: String, pattern: String): String? =
        Regex("Override $kind: ($pattern)").find(text)?.groupValues?.get(1)

    fun resize() {
        // `wm size` display overrides work through the shell UID on the physical
        // SM-X110 test device as well as on the emulator; the assertion below
        // still proves the override actually took effect.
        val current = originalSize ?: requireNotNull(Regex("Physical size: (\\d+x\\d+)").find(sizeOutput)).groupValues[1]
        val parts = current.split('x').map(String::toInt)
        val target = "${parts[0] * 4 / 5}x${parts[1] * 9 / 10}"
        platformShell("wm size $target")
        assertEquals(target, override(platformShell("wm size"), "size", "\\d+x\\d+"))
        Log.i("PlatformProof", "resize size=$current->$target density=${densityOutput.trim().replace('\n', ';')}")
    }

    override fun close() {
        try {
            platformShell("wm size ${originalSize ?: "reset"}")
        } finally {
            platformShell("wm density ${originalDensity ?: "reset"}")
        }
        assertEquals("Size override restoration", originalSize, override(platformShell("wm size"), "size", "\\d+x\\d+"))
        assertEquals("Density override restoration", originalDensity, override(platformShell("wm density"), "density", "\\d+"))
        Log.i("PlatformProof", "restored size=${originalSize ?: "physical"} density=${originalDensity ?: "physical"}")
    }
}
