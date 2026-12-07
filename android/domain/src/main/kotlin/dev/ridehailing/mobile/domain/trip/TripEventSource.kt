package dev.ridehailing.mobile.domain.trip

import kotlinx.coroutines.flow.Flow

/**
 * Server-sent Trip snapshot channel:
 * `GET /rides/{tripId}/events` (Rider) and
 * `GET /driver/rides/{tripId}/events` (Driver).
 *
 * A capability port: fixture/legacy wiring does not implement it, so callers
 * keep their existing polling behavior. Implementations must not log tokens
 * or event payload secrets; the event payload is the canonical snapshot.
 */
interface TripEventSource {
    /**
     * Whether this source can serve a stream in the current wiring.
     *
     * A repository may implement this port for its own construction reasons
     * while holding no stream endpoint at all (for example a transport that was
     * composed without one). The capability must be answerable *before*
     * [events] is collected: otherwise the only signal is a failure inside the
     * flow, and a caller that reconnects on failure can never learn that no
     * reconnect can ever succeed. Implementations that always stream keep the
     * default.
     *
     * Callers that read false keep their polling fallback instead of
     * subscribing.
     */
    val isEventStreamAvailable: Boolean get() = true

    fun events(tripId: String, asDriver: Boolean): Flow<TripStreamEvent>
}

sealed interface TripStreamEvent {
    data class Snapshot(val snapshot: TripSnapshot) : TripStreamEvent
    data object Heartbeat : TripStreamEvent
}
