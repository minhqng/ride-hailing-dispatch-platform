package dev.ridehailing.mobile.presentation.platform.auto

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AutoRefreshControllerTest {

    @Test
    fun `runs immediately and then at the requested interval`() = runTest {
        val runs = mutableListOf<Long>()
        val controller = AutoRefreshController()

        controller.start(backgroundScope, interval = 1.seconds) {
            runs += testScheduler.currentTime
        }

        runCurrent()
        assertEquals("first run must be immediate", listOf(0L), runs)

        advanceBy(999.milliseconds)
        assertEquals(listOf(0L), runs)

        advanceBy(1.milliseconds)
        assertEquals(listOf(0L, 1_000L), runs)

        advanceBy(1.seconds)
        assertEquals(listOf(0L, 1_000L, 2_000L), runs)
    }

    @Test
    fun `never overlaps a slow refresh`() = runTest {
        val starts = mutableListOf<Long>()
        var active = 0
        var maxActive = 0
        val controller = AutoRefreshController()

        controller.start(backgroundScope, interval = 1.seconds) {
            active += 1
            maxActive = maxOf(maxActive, active)
            starts += testScheduler.currentTime
            try {
                // Longer than the interval: the next run must wait.
                delay(2_500)
            } finally {
                active -= 1
            }
        }

        runCurrent()
        advanceBy(1.seconds)
        advanceBy(1.seconds)
        assertEquals("a slow run must delay, not duplicate, the next run", 1, starts.size)
        assertEquals(1, maxActive)

        // The first run ends at 2500; the next interval starts at 3500.
        advanceBy(1_500.milliseconds)
        assertEquals(listOf(0L, 3_500L), starts)
        assertEquals(1, maxActive)
    }

    @Test
    fun `backs off exponentially and resets after success`() = runTest {
        val starts = mutableListOf<Long>()
        val failedAttempts = setOf(0, 1, 3)
        var attempt = 0
        val controller = AutoRefreshController()

        controller.start(backgroundScope, interval = 5.seconds) {
            val index = attempt++
            starts += testScheduler.currentTime
            if (index in failedAttempts) {
                throw IllegalStateException("feed unavailable")
            }
        }

        runCurrent() // t=0, attempt 0 fails
        advanceBy(2.seconds) // t=2000, attempt 1 fails
        advanceBy(4.seconds) // t=6000, attempt 2 succeeds
        advanceBy(5.seconds) // t=11000, attempt 3 fails
        advanceBy(2.seconds) // t=13000, backoff reset by the success above

        assertEquals(
            "failure delay must grow 2s -> 4s, reset to 2s after success",
            listOf(0L, 2_000L, 6_000L, 11_000L, 13_000L),
            starts
        )
    }

    @Test
    fun `backoff is capped at the configured maximum`() = runTest {
        val starts = mutableListOf<Long>()
        val controller = AutoRefreshController()

        controller.start(backgroundScope, interval = 5.seconds) {
            starts += testScheduler.currentTime
            error("still down")
        }

        runCurrent() // 0
        advanceBy(2.seconds) // 2000
        advanceBy(4.seconds) // 6000
        advanceBy(8.seconds) // 14000
        advanceBy(16.seconds) // 30000
        advanceBy(30.seconds) // 60000
        advanceBy(30.seconds) // 90000

        assertEquals(
            listOf(0L, 2_000L, 6_000L, 14_000L, 30_000L, 60_000L, 90_000L),
            starts
        )
    }

    @Test
    fun `stop cancels the loop and prevents further runs`() = runTest {
        val starts = mutableListOf<Long>()
        val controller = AutoRefreshController()

        val job = controller.start(backgroundScope, interval = 1.seconds) {
            starts += testScheduler.currentTime
        }

        runCurrent()
        advanceBy(1.seconds)
        assertEquals(2, starts.size)
        assertTrue(controller.isRunning)

        controller.stop()
        assertFalse(controller.isRunning)
        assertTrue(job.isCancelled)

        advanceBy(10.seconds)
        assertEquals("no run may happen after stop", 2, starts.size)

        // stop is idempotent
        controller.stop()
        assertFalse(controller.isRunning)
    }

    @Test
    fun `cancelling the returned job stops the loop`() = runTest {
        val starts = mutableListOf<Long>()
        val controller = AutoRefreshController()

        val job = controller.start(backgroundScope, interval = 1.seconds) {
            starts += testScheduler.currentTime
        }

        runCurrent()
        assertEquals(1, starts.size)

        job.cancel()
        testScheduler.runCurrent()
        advanceBy(5.seconds)

        assertEquals(1, starts.size)
        assertFalse(controller.isRunning)
    }

    @Test
    fun `changing the key restarts immediately and isolates the old loop`() = runTest {
        val firstScreen = mutableListOf<Long>()
        val secondScreen = mutableListOf<Long>()
        val controller = AutoRefreshController()

        controller.start(backgroundScope, interval = 1.seconds, key = "trip-a") {
            firstScreen += testScheduler.currentTime
        }
        runCurrent()
        advanceBy(1.seconds)
        assertEquals(listOf(0L, 1_000L), firstScreen)

        controller.start(backgroundScope, interval = 1.seconds, key = "trip-b") {
            secondScreen += testScheduler.currentTime
        }
        runCurrent()
        assertEquals("a new key must refresh immediately", listOf(1_000L), secondScreen)

        advanceBy(1.seconds)
        assertEquals("the old key must stop polling", listOf(0L, 1_000L), firstScreen)
        assertEquals(listOf(1_000L, 2_000L), secondScreen)
    }

    @Test
    fun `restarting with the same key keeps the existing loop`() = runTest {
        val starts = mutableListOf<Long>()
        val controller = AutoRefreshController()

        val first = controller.start(backgroundScope, interval = 1.seconds, key = "same") {
            starts += testScheduler.currentTime
        }
        runCurrent()
        advanceBy(500.milliseconds)

        val second = controller.start(backgroundScope, interval = 1.seconds, key = "same") {
            starts += testScheduler.currentTime
        }
        runCurrent()

        assertSame(first, second)
        assertEquals("same key must not trigger an extra immediate run", listOf(0L), starts)
    }

    @Test
    fun `disabled or invisible screens do not start the loop`() = runTest {
        var runs = 0
        val controller = AutoRefreshController()

        if (autoRefreshShouldRun(enabled = false, visible = true)) {
            controller.start(backgroundScope, interval = 1.seconds) { runs += 1 }
        }
        if (autoRefreshShouldRun(enabled = true, visible = false)) {
            controller.start(backgroundScope, interval = 1.seconds) { runs += 1 }
        }
        if (autoRefreshShouldRun(enabled = false, visible = false)) {
            controller.start(backgroundScope, interval = 1.seconds) { runs += 1 }
        }

        runCurrent()
        advanceBy(10.seconds)
        assertEquals(0, runs)
        assertFalse(controller.isRunning)

        if (autoRefreshShouldRun(enabled = true, visible = true)) {
            controller.start(backgroundScope, interval = 1.seconds) { runs += 1 }
        }
        runCurrent()
        assertEquals("enabling the effect starts a fresh immediate run", 1, runs)
    }

    private fun TestScope.advanceBy(duration: Duration) {
        testScheduler.advanceTimeBy(duration.inWholeMilliseconds)
        testScheduler.runCurrent()
    }
}
