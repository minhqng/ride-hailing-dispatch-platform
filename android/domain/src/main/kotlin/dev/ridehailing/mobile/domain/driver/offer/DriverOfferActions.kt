package dev.ridehailing.mobile.domain.driver.offer

import java.time.Instant

/**
 * Server-owned current offer projection. [context] is the exact identity the
 * Accept command must echo; [expiresAt] is display metadata and never local
 * authority (RHI-021). Only a fresh server query produces this value.
 */
data class CurrentDriverOffer(
    val context: DriverAcceptContext,
    val expiresAt: Instant
)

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
