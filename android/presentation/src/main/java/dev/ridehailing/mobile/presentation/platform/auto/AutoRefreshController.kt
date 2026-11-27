package dev.ridehailing.mobile.presentation.platform.auto

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Exponential backoff applied after a refresh attempt fails.
 *
 * Defaults match the app polling policy: 2s, 4s, 8s ... capped at 30s. A
 * successful refresh always returns the delay to [initial].
 *
 * @property initial delay after the first failed attempt.
 * @property maximum upper bound for the delay, however many attempts fail.
 * @property multiplier growth factor applied to each consecutive failure.
 */
data class AutoRefreshBackoff(
    val initial: Duration = 2.seconds,
    val maximum: Duration = 30.seconds,
    val multiplier: Int = 2
) {
    init {
        require(initial > Duration.ZERO) { "initial backoff must be positive" }
        require(maximum >= initial) { "maximum backoff must be at least initial" }
        require(multiplier >= 1) { "backoff multiplier must be at least 1" }
    }

    internal fun next(current: Duration): Duration = minOf(current * multiplier, maximum)
}

/**
 * Reusable polling loop for one feed, owned by a ViewModel or a screen scope.
 *
 * ### When to use auto-refresh
 * Use this for feeds that have no push channel: the home active-trip summary,
 * trip history, membership, earnings, and the chat fallback. Prefer SSE or a
 * WebSocket stream for latency-sensitive, high-churn data (live trip progress,
 * chat while the stream is healthy); auto-refresh is the fallback, not a
 * replacement for an existing stream. Polling a stream-backed screen increases
 * battery use and server load without improving freshness.
 *
 * ### Behaviour
 * - [start] runs [block] immediately, then every [interval] after each success.
 * - Runs are sequential. A slow [block] delays the next run instead of
 *   overlapping it; a mutex also protects restarts whose cancellation has not
 *   completed yet.
 * - A thrown [Exception] counts as a failure and schedules the next attempt
 *   with [AutoRefreshBackoff]. A success resets the delay to [interval].
 * - Cancelling the returned job, [stop], or cancelling the owning scope stops
 *   the loop. A [CancellationException] from an inner timeout still counts as
 *   a failed attempt while the loop itself remains active.
 * - Calling [start] with the same key and interval while the loop is active is
 *   a no-op. A different key or interval cancels the old loop and starts a new
 *   one immediately, which makes trip/screen changes deterministic.
 *
 * ### Battery and lifecycle rules
 * Poll only while the data is on screen. Use the longest interval the UI can
 * tolerate (roughly 5s for an active trip, 15-30s for history, membership and
 * earnings), keep one loop per feed, and call [stop] as soon as the screen or
 * scope no longer needs updates. Compose screens should normally use
 * [AutoRefreshEffect], which ties the loop to `STARTED` and visibility.
 */
class AutoRefreshController(
    private val backoff: AutoRefreshBackoff = AutoRefreshBackoff()
) {
    private val lock = Any()
    private val runMutex = Mutex()

    private var loopJob: Job? = null
    private var activeKey: Any? = null
    private var activeInterval: Duration? = null

    /** True while a loop is active (including while [block] is running). */
    val isRunning: Boolean
        get() = synchronized(lock) { loopJob?.isActive == true }

    /**
     * Starts polling without a restart key. Equivalent to
     * `start(scope, interval, key = null, block = block)`.
     */
    fun start(
        scope: CoroutineScope,
        interval: Duration,
        block: suspend () -> Unit
    ): Job = start(scope = scope, interval = interval, key = null, block = block)

    /**
     * Starts or replaces the polling loop.
     *
     * @param scope scope that owns the loop; cancelling it cancels the loop.
     * @param interval delay between successful runs. Must be positive.
     * @param key stable identity for the polled screen or trip. Changing it
     *   restarts the loop immediately and resets backoff. Equality is used,
     *   so prefer ids or other stable values.
     * @param block refresh action. Throw to signal failure; return normally to
     *   signal success. It should cooperate with cancellation.
     * @return the job running the loop. Cancelling it stops polling.
     */
    fun start(
        scope: CoroutineScope,
        interval: Duration,
        key: Any?,
        block: suspend () -> Unit
    ): Job {
        require(interval > Duration.ZERO) { "interval must be positive" }

        synchronized(lock) {
            val existing = loopJob
            if (existing != null && existing.isActive &&
                activeKey == key && activeInterval == interval
            ) {
                return existing
            }

            existing?.cancel()
            activeKey = key
            activeInterval = interval

            // LAZY keeps the block from running before the job reference is
            // visible to stop()/start() from another thread.
            val launched = scope.launch(start = CoroutineStart.LAZY) {
                runLoop(interval = interval, block = block)
            }
            loopJob = launched
            launched.start()
            return launched
        }
    }

    /** Cancels the active loop. Safe to call repeatedly and while stopped. */
    fun stop() {
        synchronized(lock) {
            loopJob?.cancel()
            loopJob = null
            activeKey = null
            activeInterval = null
        }
    }

    private suspend fun runLoop(interval: Duration, block: suspend () -> Unit) {
        var nextBackoff = backoff.initial
        while (currentCoroutineContext().isActive) {
            var failed = false
            runMutex.withLock {
                try {
                    block()
                } catch (cancellation: CancellationException) {
                    // Re-throw when the loop itself was cancelled. An inner
                    // timeout (withTimeout) leaves the loop active and is a
                    // failed attempt worth retrying.
                    currentCoroutineContext().ensureActive()
                    failed = true
                } catch (_: Exception) {
                    failed = true
                }
            }

            if (!currentCoroutineContext().isActive) return

            if (failed) {
                delay(nextBackoff)
                nextBackoff = backoff.next(nextBackoff)
            } else {
                nextBackoff = backoff.initial
                delay(interval)
            }
        }
    }
}
