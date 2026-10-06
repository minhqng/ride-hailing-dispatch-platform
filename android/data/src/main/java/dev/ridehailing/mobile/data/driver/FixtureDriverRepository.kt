package dev.ridehailing.mobile.data.driver

import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus

/**
 * In-memory test double for [DriverRepository] (D-W05-01, D-W05-05, D-W05-06).
 *
 * Classification: PROPOSED_D_DOMAIN_DECISION
 *
 * Invariants:
 * - Allowed ONLY in debug builds with explicit fixture configuration (config.isDebug && config.useFixtures).
 * - Enforces ARCH-RH-004: must NEVER be bound in production release builds.
 * - Simulates the frozen Member B DriverAggregate state transitions in memory for local testing.
 * - Does NOT perform HTTP networking or mock wire endpoints.
 */
class FixtureDriverRepository(
    initialState: DriverState = DriverState(
        driverId = "driver-fixture-01",
        status = DriverStatus.OFFLINE,
        version = 1
    )
) : DriverRepository {

    private val lock = Any()
    private var currentState: DriverState = initialState
    private var simulatedFailure: Boolean = false

    fun simulateFailure(shouldFail: Boolean) = synchronized(lock) {
        simulatedFailure = shouldFail
    }

    fun setSimulatedState(state: DriverState) = synchronized(lock) {
        currentState = state
    }

    override suspend fun getDriverState(): Result<DriverState> = synchronized(lock) {
        if (simulatedFailure) {
            return Result.failure(Exception("Simulated fixture failure."))
        }
        return Result.success(currentState)
    }

    override suspend fun goOnline(): Result<DriverState> = synchronized(lock) {
        if (simulatedFailure) {
            return Result.failure(Exception("Simulated fixture failure."))
        }
        return when (currentState.status) {
            DriverStatus.OFFLINE -> {
                currentState = currentState.copy(
                    status = DriverStatus.AVAILABLE,
                    version = currentState.version + 1
                )
                Result.success(currentState)
            }
            DriverStatus.AVAILABLE -> {
                // Idempotent safe no-op
                Result.success(currentState)
            }
            DriverStatus.RESERVED,
            DriverStatus.ON_TRIP -> {
                Result.failure(
                    IllegalStateException("Cannot transition to AVAILABLE while driver is ${currentState.status}.")
                )
            }
        }
    }

    override suspend fun goOffline(): Result<DriverState> = synchronized(lock) {
        if (simulatedFailure) {
            return Result.failure(Exception("Simulated fixture failure."))
        }
        return when (currentState.status) {
            DriverStatus.AVAILABLE -> {
                currentState = currentState.copy(
                    status = DriverStatus.OFFLINE,
                    version = currentState.version + 1
                )
                Result.success(currentState)
            }
            DriverStatus.OFFLINE -> {
                // Idempotent safe no-op
                Result.success(currentState)
            }
            DriverStatus.RESERVED,
            DriverStatus.ON_TRIP -> {
                Result.failure(
                    IllegalStateException("Cannot transition to OFFLINE while driver is ${currentState.status}.")
                )
            }
        }
    }
}
