package dev.ridehailing.mobile.domain.driver

/**
 * Domain port for Driver operational state queries and transition intents (D-W05-01, D-W05-05, D-W05-06).
 *
 * Classification: PROPOSED_D_DOMAIN_DECISION
 *
 * Invariants:
 * - Represents an authority boundary between the local Android client and server Driver aggregate.
 * - Local invocation of [goOnline] or [goOffline] does NOT guarantee immediate server transition.
 * - Returns Kotlin [Result] adhering to established project repository patterns.
 */
interface DriverRepository {
    suspend fun getDriverState(): Result<DriverState>
    suspend fun goOnline(): Result<DriverState>
    suspend fun goOffline(): Result<DriverState>
    /** Explicit authenticated takeover. Ordinary reads and commands never rotate a grant. */
    suspend fun recoverSession(): Result<DriverState> =
        Result.failure(UnsupportedOperationException("Driver session recovery is unavailable."))
}
