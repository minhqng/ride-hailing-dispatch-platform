package dev.ridehailing.mobile.data.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository

/**
 * In-memory test double for [DriverOfferRepository] (D-W06-01).
 *
 * Classification: PROPOSED_D_DOMAIN_DECISION
 *
 * Invariants:
 * - Allowed ONLY in debug builds with explicit fixture configuration (config.isDebug && config.useFixtures).
 * - Enforces ARCH-RH-004: must NEVER be bound in production release builds.
 * - Supports deterministic in-memory simulation of current offer present vs no-current-offer (null).
 * - Does NOT perform HTTP networking or mock wire endpoints.
 */
class FixtureDriverOfferRepository(
    initialOffer: DriverOfferRef? = null
) : DriverOfferRepository {

    private val lock = Any()
    private var currentOffer: DriverOfferRef? = initialOffer
    private var simulatedFailure: Boolean = false

    fun setSimulatedOffer(offer: DriverOfferRef?) = synchronized(lock) {
        currentOffer = offer
    }

    fun simulateFailure(shouldFail: Boolean) = synchronized(lock) {
        simulatedFailure = shouldFail
    }

    override suspend fun getCurrentOffer(): Result<DriverOfferRef?> = synchronized(lock) {
        if (simulatedFailure) {
            return Result.failure(Exception("Simulated fixture failure."))
        }
        return Result.success(currentOffer)
    }
}
