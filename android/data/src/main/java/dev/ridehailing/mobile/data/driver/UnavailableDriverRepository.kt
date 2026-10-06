package dev.ridehailing.mobile.data.driver

import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverState

/**
 * Fail-closed production adapter for [DriverRepository] (D-W05-01, D-W05-05, D-W05-06).
 *
 * Classification: PROPOSED_D_FAIL_CLOSED_ADAPTER
 *
 * Invariants:
 * - Active in production and normal debug builds while Member B HTTP wire contracts are unmapped.
 * - Allows [AppContainer] composition root to construct cleanly without crashing.
 * - Truthfully reports disconnection; NEVER fabricates OFFLINE, AVAILABLE, RESERVED, or ON_TRIP server states.
 * - Fails all operational state mutations closed.
 * - Zero mutable state and zero background threads.
 */
class UnavailableDriverRepository(
    private val unavailableMessage: String = "Driver dispatch service is disconnected. Background matching is currently unavailable."
) : DriverRepository {

    override suspend fun getDriverState(): Result<DriverState> {
        return Result.failure(
            Exception(unavailableMessage)
        )
    }

    override suspend fun goOnline(): Result<DriverState> {
        return Result.failure(
            Exception("Driver service is currently unavailable. Cannot transition to online.")
        )
    }

    override suspend fun goOffline(): Result<DriverState> {
        return Result.failure(
            Exception("Driver service is currently unavailable.")
        )
    }
}
