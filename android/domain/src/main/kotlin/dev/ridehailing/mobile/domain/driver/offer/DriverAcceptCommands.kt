package dev.ridehailing.mobile.domain.driver.offer

import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/** Server-granted identity, bound locally to one authenticated generation. No credentials. */
data class DriverAcceptSession(val driverId: String, val sessionId: String, val epoch: Long, val generation: Long) {
    init {
        require(driverId.isNotBlank() && driverId.length <= 128)
        require(UUID.fromString(sessionId).toString() == sessionId && epoch > 0 && generation >= 0)
    }
}

/** Must come from a current authoritative Offer, not a route, cache, or RESERVED label. */
data class DriverAcceptContext(
    val tripId: String,
    val reservationId: String,
    val matchingRound: Int,
    val driverVersion: Int,
    val correlationId: String,
    val session: DriverAcceptSession
) {
    init {
        listOf(tripId, reservationId).forEach {
            require(UUID.fromString(it).toString() == it && UUID.fromString(it) != UUID(0, 0))
        }
        require(matchingRound >= 0 && driverVersion in 0 until Int.MAX_VALUE)
        require(correlationId.isNotBlank() && correlationId.length <= 128 && correlationId.toByteArray(Charsets.UTF_8).size <= 255)
    }
}

data class DriverAcceptAttempt(val operationId: String, val context: DriverAcceptContext)

sealed interface DriverAcceptResult {
    data class Acknowledged(val attempt: DriverAcceptAttempt, val version: Int, val replay: Boolean) : DriverAcceptResult
    data class Unknown(val attempt: DriverAcceptAttempt) : DriverAcceptResult
    data class Confirmed(val attempt: DriverAcceptAttempt) : DriverAcceptResult
    data object ContextUnavailable : DriverAcceptResult
    data object SessionChanged : DriverAcceptResult
    data object Conflict : DriverAcceptResult
    data object Rejected : DriverAcceptResult
    data object NoPendingOperation : DriverAcceptResult
    /** The durable Accept ledger is corrupt or exhausted. Fail closed; never dispatch or invent identity. */
    data object LedgerUnavailable : DriverAcceptResult
}

/** Query-only until a supported current-Offer contract supplies every required field. */
fun interface DriverAcceptContextRepository {
    suspend fun currentContext(): DriverAcceptContext?
}

interface DriverAcceptCommands {
    val dispatchCount: StateFlow<Int>
    /** Persists identity before dispatch; an existing uncertain operation is never replayed. */
    suspend fun submit(context: DriverAcceptContext): DriverAcceptResult
    /**
     * Explicit recovery path. Canonical reconciliation runs first; only when the pending
     * operation's exact reservation, round, driver version and session authority still
     * permit it, and the server replay contract can deduplicate it, is the SAME durable
     * operation resent with its original operationId and immutable request fields.
     * Never runs automatically (relaunch only reconciles) and never mints a new identity.
     */
    suspend fun retryPending(context: DriverAcceptContext): DriverAcceptResult
    /** Canonical reads only. Safe on relaunch and explicit Retry; never dispatches Accept. */
    suspend fun reconcile(): DriverAcceptResult
    fun addSessionInvalidationListener(listener: () -> Unit): () -> Unit = {}
}
