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

    /**
     * Reads the authenticated Driver's own profile (`GET /driver/profile`).
     *
     * `Result.success(null)` means the authority answered 404
     * `DRIVER_PROFILE_NOT_FOUND`: no profile row exists, so callers fall back
     * to neutral copy instead of inventing a name or plate. A transport or
     * server failure stays a typed failure. The default keeps fixture/legacy
     * implementations honest by reporting the capability as unavailable.
     */
    suspend fun getProfile(): Result<DriverSelfProfile?> =
        Result.failure(UnsupportedOperationException("Driver profile is unavailable."))

    /**
     * Trip-owned rating aggregate (`GET /driver/rating-summary`, Driver auth).
     *
     * Returns an honest `count == 0` / null average when the Driver has not
     * been rated yet. The default keeps fixture/legacy implementations honest
     * by reporting the capability as unavailable, so the income chip renders a
     * neutral placeholder instead of a fabricated score.
     */
    suspend fun getRatingSummary(): Result<DriverRatingSummary> =
        Result.failure(UnsupportedOperationException("Driver rating summary is unavailable."))

    /** Explicit authenticated takeover. Ordinary reads and commands never rotate a grant. */
    suspend fun recoverSession(): Result<DriverState> =
        Result.failure(UnsupportedOperationException("Driver session recovery is unavailable."))

    /**
     * Explicit, user-initiated takeover that must reach the server even when the persisted
     * grant epoch already matches the server's.
     *
     * Automatic recovery ([recoverSession]) may conclude "the grant I hold is already the
     * current one" from a bare state read. That conclusion is wrong for the explicit
     * action: rotation is the only sanctioned way to re-base a lifecycle sequence fence
     * written by a previous build, so refusing to ask leaves the Driver unable to go
     * online with no path forward. Implementations that do not override this keep the
     * automatic behaviour exactly, and the server still validates expectedEpoch and the
     * CAS — nothing here bypasses a server check.
     */
    suspend fun recoverSession(force: Boolean): Result<DriverState> = recoverSession()
}
