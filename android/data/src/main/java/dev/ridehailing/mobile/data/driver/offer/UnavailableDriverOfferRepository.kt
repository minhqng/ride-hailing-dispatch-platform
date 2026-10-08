package dev.ridehailing.mobile.data.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository

/**
 * Fail-closed production adapter for [DriverOfferRepository] (D-W06-01).
 *
 * Classification: PROPOSED_D_FAIL_CLOSED_ADAPTER
 *
 * Invariants:
 * - Active in production and normal debug builds while backend offer wire routes are unmapped.
 * - Allows [AppContainer] composition root to construct cleanly without crashing.
 * - Fails all query operations closed; NEVER fabricates an active offer or success(null).
 * - Zero mutable state and zero background threads.
 */
class UnavailableDriverOfferRepository(
    private val unavailableMessage: String = "Driver offer service is unavailable. Dispatch offers cannot be queried."
) : DriverOfferRepository {

    override suspend fun getCurrentOffer(): Result<DriverOfferRef?> {
        return Result.failure(
            Exception(unavailableMessage)
        )
    }
}
