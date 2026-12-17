package dev.ridehailing.mobile.domain.driver.offer

/**
 * Domain port for Driver offer queries.
 *
 * Invariants:
 * - Query-only interface; Accept/Reject/Countdown are out of scope.
 * - Result.success(DriverOfferRef) = current offer is present.
 * - Result.success(null) = query succeeded and confirmed no active offer.
 * - Result.failure(...) = service unavailable or query failure (fail-closed).
 * - null MUST NOT represent backend unavailable.
 */
interface DriverOfferRepository {
    suspend fun getCurrentOffer(): Result<DriverOfferRef?>
}
