package dev.ridehailing.mobile.data.driver.offer

import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.dto.DriverAcceptRequestDto
import dev.ridehailing.mobile.data.remote.dto.DriverAcceptResponseDto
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
    private val dispatches = MutableStateFlow(0)
    override val dispatchCount = dispatches.asStateFlow()
    override fun addSessionInvalidationListener(listener: () -> Unit) = authority.addInvalidationListener(listener)

    override suspend fun submit(context: DriverAcceptContext): DriverAcceptResult = mutex.withLock {
        val pending = attempts.read()
        if (pending != null) {
            return@withLock if (authority.authorization(pending.context.session) == null) {
                DriverAcceptResult.SessionChanged
            } else {
                DriverAcceptResult.Unknown(pending)
            }
        }

        val authorization = authority.authorization(context.session) ?: return@withLock DriverAcceptResult.SessionChanged
        val driver = drivers.getDriverState().getOrNull() ?: return@withLock DriverAcceptResult.ContextUnavailable
        val trip = trips.getDriverTripById(context.tripId).getOrNull() ?: return@withLock DriverAcceptResult.ContextUnavailable
        if (!matchesReservedContext(driver, trip, context)) return@withLock DriverAcceptResult.Conflict
        if (authority.authorization(context.session) != authorization) return@withLock DriverAcceptResult.SessionChanged

        val attempt = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        attempts.write(attempt) // Disk failure prevents dispatch. Crash after this point requires reconciliation.
        try {
            if (authority.authorization(context.session) != authorization) return@withLock DriverAcceptResult.SessionChanged
            dispatches.value += 1 // Actual API invocation boundary; no read or UI event increments it.
            val request = DriverAcceptRequestDto(
                attempt.operationId,
                context.reservationId,
                context.matchingRound,
                context.driverVersion,
                context.correlationId
            )
            val response = api.acceptTrip(context.tripId, authorization, request)
            if (authority.authorization(context.session) != authorization) return@withLock DriverAcceptResult.SessionChanged

            val body = if (response.isSuccessful) response.body() else response.errorBody()?.string()?.let {
                runCatching { Json.decodeFromString<DriverAcceptResponseDto>(it) }.getOrNull()
            }
            when {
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
            DriverAcceptResult.Unknown(attempt)
        }
    }

    override suspend fun reconcile(): DriverAcceptResult = mutex.withLock {
        val attempt = attempts.read() ?: return@withLock DriverAcceptResult.NoPendingOperation
        val c = attempt.context
        val authorization = authority.authorization(c.session) ?: return@withLock DriverAcceptResult.SessionChanged
        try {
            val driver = drivers.getDriverState().getOrNull() ?: return@withLock DriverAcceptResult.Unknown(attempt)
            val trip = trips.getDriverTripById(c.tripId).getOrNull() ?: return@withLock DriverAcceptResult.Unknown(attempt)
            if (authority.authorization(c.session) != authorization) return@withLock DriverAcceptResult.SessionChanged

            when {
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
            DriverAcceptResult.Unknown(attempt)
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
