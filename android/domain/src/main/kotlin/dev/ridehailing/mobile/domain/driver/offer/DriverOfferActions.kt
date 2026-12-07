package dev.ridehailing.mobile.domain.driver.offer

import java.time.Duration
import java.time.Instant

/**
 * Server-owned current offer projection. [context] is the exact identity the
 * Accept command must echo; [expiresAt] is display metadata and never local
 * authority (RHI-021). Only a fresh server query produces this value.
 *
 * [serverTime] and [observedAt] together are what makes a client-side check
 * clock-safe. `expiresAt` and `serverTime` come from the *same* server reply, so
 * their difference is the window the server still owned at reply time and is
 * unaffected by any device clock; [observedAt] is this device's reading of
 * "arrival", so the difference can be anchored locally. Both are optional
 * because a reduced payload may omit them, and absent must stay absent rather
 * than be filled with a device reading.
 */
data class CurrentDriverOffer(
    val context: DriverAcceptContext,
    val expiresAt: Instant,
    val serverTime: Instant? = null,
    val observedAt: Instant? = null
) {
    /**
     * The server window expressed on this device's clock, or [expiresAt] when
     * the reply did not carry enough to anchor it.
     *
     * This is a *refusal* bound only: it can stop the client from issuing a
     * doomed Accept or Expire, and it can never grant, extend or manufacture an
     * offer. The server alone decides whether a reservation exists or expired.
     */
    fun localDeadline(): Instant =
        if (serverTime != null && observedAt != null) {
            observedAt.plus(Duration.between(serverTime, expiresAt))
        } else {
            expiresAt
        }

    /** True only when this device can prove the server window already closed. */
    fun isPastLocalDeadline(now: Instant = Instant.now()): Boolean =
        !now.isBefore(localDeadline())
}

sealed interface DriverOfferQuery {
    data class Current(val offer: CurrentDriverOffer) : DriverOfferQuery
    data object Expired : DriverOfferQuery
    data object None : DriverOfferQuery
}

sealed interface DriverOfferActionResult {
    data object Rejected : DriverOfferActionResult
    data object Expired : DriverOfferActionResult
    /** The exact offer was already resolved by an earlier retry. */
    data object AlreadyResolved : DriverOfferActionResult
    /** Stale/foreign reservation or the server no longer exposes it. */
    data object Stale : DriverOfferActionResult
    /** EXPIRED was requested before the server-owned deadline. */
    data object NotExpired : DriverOfferActionResult
    data object SessionChanged : DriverOfferActionResult
    data object Unavailable : DriverOfferActionResult
}

/**
 * Current-offer query plus explicit reject/expiry requests. The server decides
 * every outcome; a local countdown only triggers the request and can never
 * expire or release the reservation by itself.
 */
interface DriverOfferAuthority {
    suspend fun currentOffer(): Result<DriverOfferQuery>
    suspend fun reject(offer: CurrentDriverOffer): Result<DriverOfferActionResult>
    suspend fun expire(offer: CurrentDriverOffer): Result<DriverOfferActionResult>
}
