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
    fun events(tripId: String, asDriver: Boolean): Flow<TripStreamEvent>
}

sealed interface TripStreamEvent {
    data class Snapshot(val snapshot: TripSnapshot) : TripStreamEvent
    data object Heartbeat : TripStreamEvent
}
