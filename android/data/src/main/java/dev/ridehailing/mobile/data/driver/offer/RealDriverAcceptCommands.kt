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
    private val acknowledgedInSession = mutableMapOf<String, DriverAcceptResult.Acknowledged>()
    override val dispatchCount = dispatches.asStateFlow()
    override fun addSessionInvalidationListener(listener: () -> Unit) = authority.addInvalidationListener(listener)

    override suspend fun submit(context: DriverAcceptContext): DriverAcceptResult = mutex.withLock {
        val retained = readLedgerOrNull() ?: return@withLock DriverAcceptResult.LedgerUnavailable
        // Canonical reconciliation first: already-conclusive records are cleared, and
        // unresolved records (including stale-session history) are retained.
        val unresolved = reconcileRetained(retained)

        // A pending operation for the SAME logical acceptance is never duplicated and
        // never receives a second operationId; only retryPending may resend it.
        val pendingSameAcceptance = unresolved.firstOrNull { sameLogicalAcceptance(it, context) }
        if (pendingSameAcceptance != null) {
            return@withLock if (authority.authorization(pendingSameAcceptance.context.session) == null) {
                DriverAcceptResult.SessionChanged
            } else {
                DriverAcceptResult.Unknown(pendingSameAcceptance)
            }
        }

        val authorization = authority.authorization(context.session) ?: return@withLock DriverAcceptResult.SessionChanged
        val driver = drivers.getDriverState().getOrNull() ?: return@withLock DriverAcceptResult.ContextUnavailable
        val trip = trips.getDriverTripById(context.tripId).getOrNull() ?: return@withLock DriverAcceptResult.ContextUnavailable
        if (!matchesReservedContext(driver, trip, context)) return@withLock DriverAcceptResult.Conflict
        if (authority.authorization(context.session) != authorization) return@withLock DriverAcceptResult.SessionChanged

        val attempt = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        try {
            attempts.write(attempt) // Disk failure prevents dispatch. Crash after this point requires reconciliation.
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@withLock DriverAcceptResult.LedgerUnavailable
        }
        if (authority.authorization(context.session) != authorization) return@withLock DriverAcceptResult.SessionChanged
        dispatchAttempt(attempt, authorization)
    }

    override suspend fun retryPending(context: DriverAcceptContext): DriverAcceptResult = mutex.withLock {
        val retained = readLedgerOrNull() ?: return@withLock DriverAcceptResult.LedgerUnavailable
        val attempt = retained.firstOrNull { sameLogicalAcceptance(it, context) }
            ?: return@withLock DriverAcceptResult.NoPendingOperation
        val authorization = authority.authorization(attempt.context.session) ?: return@withLock DriverAcceptResult.SessionChanged
        try {
            val driver = drivers.getDriverState().getOrNull() ?: return@withLock DriverAcceptResult.Unknown(attempt)
            val trip = trips.getDriverTripById(attempt.context.tripId).getOrNull() ?: return@withLock DriverAcceptResult.Unknown(attempt)
            if (authority.authorization(attempt.context.session) != authorization) return@withLock DriverAcceptResult.SessionChanged

            // Canonical state decides first. Only an already-committed acceptance may
            // converge without a resend; a conclusive conflict clears the record.
            if (matchesAssignment(driver, trip, attempt.context) &&
                driver.version > attempt.context.driverVersion &&
                trip.state in acceptedStates) {
                clearAttempt(attempt)
                return@withLock DriverAcceptResult.Confirmed(attempt)
            }
            if (isConclusiveConflict(driver, trip, attempt.context)) {
                clearAttempt(attempt)
                return@withLock DriverAcceptResult.Conflict
            }
            // Revalidate grant, reservation, round and Driver version immediately
            // before any resend. Anything else fails closed and keeps the record.
            if (!matchesReservedContext(driver, trip, attempt.context)) {
                return@withLock DriverAcceptResult.Unknown(attempt)
            }
            acknowledgedInSession[attempt.operationId]?.let { return@withLock it }
            if (attempt.context != context) return@withLock DriverAcceptResult.Unknown(attempt)
            if (authority.authorization(attempt.context.session) != authorization) return@withLock DriverAcceptResult.SessionChanged
            dispatchAttempt(attempt, authorization)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            DriverAcceptResult.Unknown(attempt)
        }
    }

    override suspend fun reconcile(): DriverAcceptResult = mutex.withLock {
        val retained = readLedgerOrNull() ?: return@withLock DriverAcceptResult.LedgerUnavailable
        if (retained.isEmpty()) return@withLock DriverAcceptResult.NoPendingOperation
        var confirmed: DriverAcceptResult.Confirmed? = null
        var conflict = false
        var sessionChanged = false
        val remaining = mutableListOf<DriverAcceptAttempt>()
        for (attempt in retained) {
            val authorization = authority.authorization(attempt.context.session)
            if (authorization == null) {
                sessionChanged = true
                remaining += attempt
                continue
            }
            when (val outcome = resolveCanonical(attempt, authorization)) {
                is DriverAcceptResult.Confirmed -> confirmed = outcome
                DriverAcceptResult.Conflict -> conflict = true
                DriverAcceptResult.SessionChanged -> {
                    sessionChanged = true
                    remaining += attempt
                }
                else -> remaining += attempt
            }
        }
        confirmed?.let { return@withLock it }
        when {
            sessionChanged -> DriverAcceptResult.SessionChanged
            remaining.isNotEmpty() -> DriverAcceptResult.Unknown(remaining.last())
            conflict -> DriverAcceptResult.Conflict
            else -> DriverAcceptResult.NoPendingOperation
        }
    }

    /**
     * Canonical, query-only resolution of one retained attempt. Clears the record only
     * when the server state is conclusive; never converts an uncertain outcome.
     */
    private suspend fun resolveCanonical(
        attempt: DriverAcceptAttempt,
        authorization: String
    ): DriverAcceptResult {
        val c = attempt.context
        return try {
            val driver = drivers.getDriverState().getOrNull() ?: return DriverAcceptResult.Unknown(attempt)
            val trip = trips.getDriverTripById(c.tripId).getOrNull() ?: return DriverAcceptResult.Unknown(attempt)
            if (authority.authorization(c.session) != authorization) return DriverAcceptResult.SessionChanged
            when {
                matchesAssignment(driver, trip, c) && driver.version > c.driverVersion &&
                    trip.state in acceptedStates -> {
                    clearAttempt(attempt)
                    DriverAcceptResult.Confirmed(attempt)
                }
                isConclusiveConflict(driver, trip, c) -> {
                    clearAttempt(attempt)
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

    /**
     * Canonical pre-pass for submit(): resolves records that are already conclusive and
     * returns the attempts that are still unresolved. Session-fenced records are kept
     * (logout must not erase unresolved same-reservation history) but never block an
     * unrelated, canonically valid context.
     */
    private suspend fun reconcileRetained(
        retained: List<DriverAcceptAttempt>
    ): List<DriverAcceptAttempt> {
        val unresolved = mutableListOf<DriverAcceptAttempt>()
        for (attempt in retained) {
            val authorization = authority.authorization(attempt.context.session)
            if (authorization == null) {
                unresolved += attempt
                continue
            }
            when (resolveCanonical(attempt, authorization)) {
                is DriverAcceptResult.Unknown -> unresolved += attempt
                DriverAcceptResult.SessionChanged -> unresolved += attempt
                else -> Unit
            }
        }
        return unresolved
    }

    /**
     * Resends THIS exact durable operation (original operationId and immutable request
     * fields). Used only by submit() for a fresh operation and by retryPending() after
     * canonical revalidation. An HTTP acknowledgement is never reported as a confirmed
     * Trip state; the record stays until canonical reconciliation proves it.
     */
    private suspend fun dispatchAttempt(
        attempt: DriverAcceptAttempt,
        authorization: String
    ): DriverAcceptResult {
        val c = attempt.context
        return try {
            if (authority.authorization(c.session) != authorization) return DriverAcceptResult.SessionChanged
            dispatches.value += 1 // Actual API invocation boundary; no read or UI event increments it.
            val request = DriverAcceptRequestDto(
                attempt.operationId,
                c.reservationId,
                c.matchingRound,
                c.driverVersion,
                c.correlationId
            )
            val response = api.acceptTrip(c.tripId, authorization, request)
            if (authority.authorization(c.session) != authorization) return DriverAcceptResult.SessionChanged

            val body = if (response.isSuccessful) response.body() else response.errorBody()?.string()?.let {
                runCatching { Json.decodeFromString<DriverAcceptResponseDto>(it) }.getOrNull()
            }
            when {
                response.code() == 200 && body?.outcome in setOf("Applied", "Replay") &&
                    body?.version != null && body.version > c.driverVersion -> {
                    val result = DriverAcceptResult.Acknowledged(attempt, body.version, body.outcome == "Replay")
                    acknowledgedInSession[attempt.operationId] = result
                    result
                }
                response.code() == 409 && body?.outcome == "Conflict" -> {
                    clearAttempt(attempt)
                    DriverAcceptResult.Conflict
                }
                response.code() in rejectionOutcomes && body?.outcome == rejectionOutcomes[response.code()] -> {
                    clearAttempt(attempt)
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

    private suspend fun clearAttempt(attempt: DriverAcceptAttempt) {
        acknowledgedInSession.remove(attempt.operationId)
        attempts.clear(attempt)
    }

    private suspend fun readLedgerOrNull(): List<DriverAcceptAttempt>? =
        try {
            attempts.readAll()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

    private fun sameLogicalAcceptance(first: DriverAcceptAttempt, other: DriverAcceptContext): Boolean =
        first.context.tripId == other.tripId &&
            first.context.reservationId == other.reservationId &&
            first.context.matchingRound == other.matchingRound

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
        val acceptedStates = setOf("DRIVER_ACCEPTED", "READY_TO_START", "IN_PROGRESS")
    }
}
