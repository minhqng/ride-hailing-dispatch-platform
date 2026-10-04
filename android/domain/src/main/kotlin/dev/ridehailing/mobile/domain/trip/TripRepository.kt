package dev.ridehailing.mobile.domain.trip

/**
 * Domain port for Trip lifecycle queries and recovery (docs/04 §W3, docs/05D §7.2 D-W03-05).
 * W3 consumes read-only active trip lookup for Rider recovery; command mutations belong to W4+.
 */
interface TripRepository {
    suspend fun getActiveTrip(): Result<TripSnapshot?>
}
