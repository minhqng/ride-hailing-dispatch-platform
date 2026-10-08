package dev.ridehailing.mobile.domain.driver.offer

/**
 * Domain port for Driver offer queries (D-W06-01).
 *
 * Classification: PROPOSED_D_DOMAIN_DECISION
 *
 * Invariants:
 * - Query-only interface in Slice 1; Accept/Reject/Countdown are strictly out of scope.
 * - Result.success(DriverOfferRef) = current offer is present.
 * - Result.success(null) = query succeeded and confirmed no active offer.
 * - Result.failure(...) = service unavailable or query failure (fail-closed).
 * - null MUST NOT represent backend unavailable.
 */
interface DriverOfferRepository {
    suspend fun getCurrentOffer(): Result<DriverOfferRef?>
}
