package dev.ridehailing.mobile.data.driver.offer

import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.dto.DriverAcceptRequestDto
import dev.ridehailing.mobile.data.remote.dto.DriverAcceptResponseDto
import dev.ridehailing.mobile.data.remote.dto.DriverOperationsQueryRequestDto
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.offer.*
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import java.util.UUID

class RealDriverAcceptCommands(
    private val api: DriverApiService,
    private val authority: DriverAcceptAuthority,
    private val attempts: DriverAcceptAttemptStore,
    private val drivers: DriverRepository,
    private val trips: TripRepository
) : DriverAcceptCommands {
    private val mutex = Mutex()
    /** Suppresses queued duplicate retry taps; an explicit status check can re-arm after uncertainty. */
    private val retriedSinceCheck = mutableSetOf<String>()
    private val dispatches = MutableStateFlow(0)
    override val dispatchCount = dispatches.asStateFlow()
    override fun addSessionInvalidationListener(listener: () -> Unit) = authority.addInvalidationListener(listener)

    override suspend fun submit(context: DriverAcceptContext): DriverAcceptResult = mutex.withLock {
        retireStaleAttempts(context.reservationId)
        val all = attempts.readAll()
        val pending = all.firstOrNull { it.context.reservationId == context.reservationId }
        if (pending != null) {
            return@withLock if (pending.context == context) DriverAcceptResult.Unknown(pending)
                else DriverAcceptResult.Conflict
        }
        if (all.size >= DriverAcceptAttemptStore.CAPACITY) return@withLock DriverAcceptResult.ContextUnavailable

        val authorization = authority.authorization(context.session) ?: return@withLock DriverAcceptResult.SessionChanged
        val driver = drivers.getDriverState().getOrNull() ?: return@withLock DriverAcceptResult.ContextUnavailable
        val trip = trips.getDriverTripById(context.tripId).getOrNull() ?: return@withLock DriverAcceptResult.ContextUnavailable
        if (!matchesReservedContext(driver, trip, context)) return@withLock DriverAcceptResult.Conflict
        if (authority.authorization(context.session) != authorization) return@withLock DriverAcceptResult.SessionChanged

        val attempt = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        attempts.write(attempt) // Disk failure prevents dispatch. Crash after this point requires reconciliation.
        dispatch(attempt, authorization)
    }

    override suspend fun retryPending(context: DriverAcceptContext): DriverAcceptResult = mutex.withLock {
        val attempt = attempts.readAll().firstOrNull { it.context.reservationId == context.reservationId }
            ?: return@withLock DriverAcceptResult.NoPendingOperation
        if (attempt.context != context) return@withLock DriverAcceptResult.Conflict
        val authorization = authority.authorization(context.session) ?: return@withLock DriverAcceptResult.SessionChanged
        val reconciled = reconcileAttempt(attempt, authorization)
        if (reconciled !is DriverAcceptResult.Unknown) return@withLock reconciled
        val driver = drivers.getDriverState().getOrNull() ?: return@withLock reconciled
        val trip = trips.getDriverTripById(context.tripId).getOrNull() ?: return@withLock reconciled
        if (!matchesReservedContext(driver, trip, context)) return@withLock reconciled
        if (authority.authorization(context.session) != authorization) return@withLock DriverAcceptResult.SessionChanged
        if (!retriedSinceCheck.add(attempt.operationId)) return@withLock reconciled
        dispatch(attempt, authorization)
    }

    private suspend fun dispatch(attempt: DriverAcceptAttempt, authorization: String): DriverAcceptResult {
        val context = attempt.context
        try {
            if (authority.authorization(context.session) != authorization) return DriverAcceptResult.SessionChanged
            dispatches.value += 1 // Actual API invocation boundary; no read or UI event increments it.
            val request = DriverAcceptRequestDto(
                attempt.operationId,
                context.reservationId,
                context.matchingRound,
                context.driverVersion,
                context.correlationId
            )
            val response = api.acceptTrip(context.tripId, authorization, request)
            if (authority.authorization(context.session) != authorization) return DriverAcceptResult.SessionChanged

            val body = if (response.isSuccessful) response.body() else response.errorBody()?.string()?.let {
                runCatching { Json.decodeFromString<DriverAcceptResponseDto>(it) }.getOrNull()
            }
            return when {
                response.code() == 200 && body?.outcome in setOf("Applied", "Replay") &&
                    body?.version != null && body.version > context.driverVersion ->
                    DriverAcceptResult.Acknowledged(attempt, body.version, body.outcome == "Replay")
                response.code() == 409 && body?.outcome == "Conflict" -> {
                    attempts.clear(attempt)
                    DriverAcceptResult.Conflict
                }
                response.code() in rejectionOutcomes && body?.outcome == rejectionOutcomes[response.code()] -> {
                    attempts.clear(attempt)
                    DriverAcceptResult.Rejected
                }
                else -> DriverAcceptResult.Unknown(attempt)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled // The durable identity survives a cancelled screen or process.
        } catch (_: Exception) {
            return DriverAcceptResult.Unknown(attempt)
        }
    }

    /**
     * Conclusively retires records the server proves were never committed for this Driver.
     * Records owned by another Driver, unreadable rows, transport failures and every record
     * for the reservation currently being processed stay durable (no eviction, no guessing).
     */
    private suspend fun retireStaleAttempts(excludeReservationId: String? = null) {
        val currentAuthorization = authority.currentAuthorization() ?: return
        val all = attempts.readAll()
        val stale = all.filter { attempt ->
            attempt.context.reservationId != excludeReservationId &&
                authority.authorization(attempt.context.session) == null
        }
        if (stale.isEmpty()) return
        val response = try {
            api.queryRuntimeOperations(
                currentAuthorization,
                DriverOperationsQueryRequestDto(stale.map { it.operationId })
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return
        }
        if (!response.isSuccessful) return
        val results = response.body()?.results ?: return
        for (result in results) {
            val attempt = stale.firstOrNull { it.operationId == result.operationId } ?: continue
            // Re-check: an attempt that became current while the query was in flight is never cleared.
            if (authority.authorization(attempt.context.session) != null) continue
            val c = attempt.context
            when (result.outcome) {
                "NotFound" -> attempts.clear(attempt)
                "Committed" -> if (result.tripId == c.tripId &&
                    result.reservationId == c.reservationId &&
                    result.matchingRound == c.matchingRound &&
                    result.expectedVersion == c.driverVersion &&
                    result.correlationId == c.correlationId) attempts.clear(attempt)
                // NotOwned and any unknown outcome retain the record.
            }
        }
    }

    override suspend fun reconcile(): DriverAcceptResult = mutex.withLock {
        retriedSinceCheck.clear()
        retireStaleAttempts()
        val all = attempts.readAll()
        if (all.isEmpty()) return@withLock DriverAcceptResult.NoPendingOperation
        val attempt = all.firstOrNull { authority.authorization(it.context.session) != null }
        if (attempt == null) {
            // A current grant exists but nothing belongs to it: the old records are stale, not a session change.
            return@withLock if (authority.currentAuthorization() != null) DriverAcceptResult.NoPendingOperation
                else DriverAcceptResult.SessionChanged
        }
        val authorization = authority.authorization(attempt.context.session)
            ?: return@withLock DriverAcceptResult.SessionChanged
        reconcileAttempt(attempt, authorization)
    }

    override suspend fun reconcileFor(context: DriverAcceptContext): DriverAcceptResult = mutex.withLock {
        retriedSinceCheck.clear()
        retireStaleAttempts(context.reservationId)
        val attempt = attempts.readAll().firstOrNull { it.context.reservationId == context.reservationId }
            ?: return@withLock DriverAcceptResult.NoPendingOperation
        if (attempt.context != context) return@withLock DriverAcceptResult.Conflict
        val authorization = authority.authorization(context.session) ?: return@withLock DriverAcceptResult.SessionChanged
        reconcileAttempt(attempt, authorization)
    }

    private suspend fun reconcileAttempt(
        attempt: DriverAcceptAttempt,
        authorization: String
    ): DriverAcceptResult {
        val c = attempt.context
        try {
            val driver = drivers.getDriverState().getOrNull() ?: return DriverAcceptResult.Unknown(attempt)
            val trip = trips.getDriverTripById(c.tripId).getOrNull() ?: return DriverAcceptResult.Unknown(attempt)
            if (authority.authorization(c.session) != authorization) return DriverAcceptResult.SessionChanged

            return when {
                matchesAssignment(driver, trip, c) && driver.version > c.driverVersion &&
                    trip.state in setOf("DRIVER_ACCEPTED", "READY_TO_START", "IN_PROGRESS") ->
                    {
                        attempts.clear(attempt)
                        DriverAcceptResult.Confirmed(attempt)
                    }
                isConclusiveConflict(driver, trip, c) -> {
                    attempts.clear(attempt)
                    DriverAcceptResult.Conflict
                }
                else -> DriverAcceptResult.Unknown(attempt)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return DriverAcceptResult.Unknown(attempt)
        }
    }

    private fun matchesReservedContext(
        driver: DriverState,
        trip: TripSnapshot,
        context: DriverAcceptContext
    ): Boolean = matchesAssignment(driver, trip, context) &&
        driver.status == DriverStatus.RESERVED &&
        driver.version == context.driverVersion &&
        trip.state == "DRIVER_RESERVED"

    private fun matchesAssignment(
        driver: DriverState,
        trip: TripSnapshot,
        context: DriverAcceptContext
    ): Boolean = driver.driverId == context.session.driverId &&
        driver.sessionEpoch == context.session.epoch &&
        driver.currentTripId == context.tripId &&
        driver.currentReservationId == context.reservationId &&
        trip.tripId == context.tripId &&
        trip.assignedDriverId == context.session.driverId &&
        trip.reservationId == context.reservationId &&
        trip.matchingRound == context.matchingRound

    private fun isConclusiveConflict(
        driver: DriverState,
        trip: TripSnapshot,
        context: DriverAcceptContext
    ): Boolean = driver.driverId == context.session.driverId &&
        driver.sessionEpoch == context.session.epoch &&
        trip.tripId == context.tripId &&
        (trip.state in terminalConflictStates ||
            trip.matchingRound > context.matchingRound ||
            (trip.assignedDriverId != null && trip.assignedDriverId != context.session.driverId))

    private companion object {
        val rejectionOutcomes = mapOf(
            400 to "ValidationFailure",
            403 to "Unauthorized",
            404 to "NotFound"
        )
        val terminalConflictStates = setOf("COMPLETED", "CANCELLED", "NO_DRIVER", "RECOVERING")
    }
}
