package dev.ridehailing.mobile.data.location

import dev.ridehailing.mobile.domain.location.LocationSample
import java.util.ArrayDeque

/**
 * In-memory finite FIFO buffer for captured driver telemetry (D-W05-03, docs/02 §7.7).
 *
 * Classification: PROPOSED_D_IMPLEMENTATION_DECISION
 * Capacity decision: max 50 retained samples (tunable mobile engineering constraint, NOT a team wire contract).
 *
 * Invariants:
 * - Thread-safe synchronization across sensor and consumer scopes.
 * - Strict upper bound: retained count never exceeds [maxCapacity].
 * - When capacity is reached, drops the oldest unsent sample (FIFO eviction).
 * - Conflation: consecutive samples in the same session with identical coordinates replace the older sample,
 *   preserving fresh timestamp and monotonic sequence without consuming buffer slots for stationary duplicates.
 * - Preserves monotonic sequence ordering and never alters physical [LocationSample.messageId].
 * - Strictly in-memory; zero database or DataStore persistence.
 */
class BoundedLocationBuffer(
    val maxCapacity: Int = DEFAULT_CAPACITY
) {
    init {
        require(maxCapacity > 0) { "maxCapacity must be positive, got: $maxCapacity" }
    }

    private val lock = Any()
    private val queue = ArrayDeque<LocationSample>(maxCapacity)

    val size: Int
        get() = synchronized(lock) { queue.size }

    val isEmpty: Boolean
        get() = synchronized(lock) { queue.isEmpty() }

    val isFull: Boolean
        get() = synchronized(lock) { queue.size >= maxCapacity }

    fun enqueue(sample: LocationSample): Boolean = synchronized(lock) {
        // Conflation rule: if buffer has prior telemetry for the same deviceSessionId
        // with identical coordinates, replace the last sample with the newer sample to avoid
        // accumulating redundant stationary telemetry.
        val last = queue.peekLast()
        if (last != null &&
            last.deviceSessionId == sample.deviceSessionId &&
            last.latitude == sample.latitude &&
            last.longitude == sample.longitude &&
            sample.sequenceNo >= last.sequenceNo
        ) {
            queue.removeLast()
            queue.addLast(sample)
            return true
        }

        // Capacity eviction: drop the oldest sample if at capacity
        if (queue.size >= maxCapacity) {
            queue.removeFirst()
        }

        queue.addLast(sample)
        return true
    }

    fun dequeue(): LocationSample? = synchronized(lock) {
        return queue.pollFirst()
    }

    fun peek(): LocationSample? = synchronized(lock) {
        return queue.peekFirst()
    }

    fun drain(): List<LocationSample> = synchronized(lock) {
        val list = ArrayList<LocationSample>(queue.size)
        while (!queue.isEmpty()) {
            list.add(queue.removeFirst())
        }
        return list
    }

    /**
     * Requeues retained samples at the front preserving FIFO order (F-06).
     * Samples already in the buffer (enqueued during a flush) stay behind
     * the retained batch. If over capacity, drops from the back (newest) to
     * preserve the failed retry batch; bound is never exceeded.
     */
    fun prependAll(items: List<LocationSample>) {
        synchronized(lock) {
            if (items.isEmpty()) return
            // Insert in reverse so final front order matches input order.
            for (i in items.indices.reversed()) {
                queue.addFirst(items[i])
            }
            while (queue.size > maxCapacity) {
                queue.removeLast()
            }
        }
    }

    fun clear() = synchronized(lock) {
        queue.clear()
    }

    companion object {
        const val DEFAULT_CAPACITY = 50
    }
}
