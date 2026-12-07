package dev.ridehailing.mobile.domain.trip

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import dev.ridehailing.mobile.domain.map.GeoPoint
import java.util.UUID

/**
 * Rider CreateRide orchestration for one logical submit (A-W04-M01, docs/05A §8.3).
 *
 * Owns:
 * - stable logical-submit identity: exactly one idempotency key is generated when a valid
 *   logical submit begins, held in memory for the life of the unresolved submit, and reused
 *   across double-tap gates, retries, ambiguous-timeout reconciliation and
 *   RETRY_SAME_COMMAND paths. A new key is minted only for a genuinely new submit after the
 *   previous one terminally resolved ([CreateRideDecision.Created] / [CreateRideDecision.Rejected]).
 * - repository CreateRide call and the ambiguous-outcome reconciliation decision.
 *
 * Does NOT own: HTTP construction, token storage, fare calculation, Trip authority, or any
 * durable persistence. The pending key is transient by design (A-W04 §27): process death drops
 * the pending submit and recovery reconciles authoritative server state instead of resuming
 * an unproven local command.
 *
 * The instance is meant to be held by the screen-level state holder (ViewModel), whose
 * lifecycle naturally survives configuration changes, so rotation never mints a new key.
 * This class is not thread-safe by lock; callers serialize submits (ViewModel in-flight gate).
 */
class CreateRideUseCase(
    private val tripRepository: TripRepository,
    private val keyGenerator: () -> String = { UUID.randomUUID().toString() }
) {

    private data class PendingSubmit(
        val key: String,
        val pickup: GeoPoint,
        val dropoff: GeoPoint,
        val serviceTier: String? = null,
        val paymentMethod: String? = null,
        val quoteId: String? = null,
        val promoCode: String? = null,
        val stops: List<GeoPoint> = emptyList(),
        val reattempted: Boolean = false
    )

    private var pending: PendingSubmit? = null

    /** True while a logical submit is started but not authoritatively resolved. */
    fun hasPendingSubmit(): Boolean = pending != null

    /**
     * Begins a new logical submit. Refuses with [CreateRideDecision.AlreadyInProgress] when a
     * previous submit is unresolved, so a duplicate tap can never mint a second key.
     */
    suspend fun submit(
        pickup: GeoPoint,
        dropoff: GeoPoint,
        serviceTier: String? = null,
        paymentMethod: String? = null,
        quoteId: String? = null,
        promoCode: String? = null,
        stops: List<GeoPoint> = emptyList()
    ): CreateRideDecision {
        if (pending != null) return CreateRideDecision.AlreadyInProgress
        val submit = PendingSubmit(
            key = keyGenerator(),
            pickup = pickup,
            dropoff = dropoff,
            serviceTier = serviceTier,
            paymentMethod = paymentMethod,
            quoteId = quoteId,
            promoCode = promoCode,
            stops = stops
        )
        pending = submit
        return executeCreate(submit)
    }

    /**
     * Re-issues the retained pending submit with THE SAME key. Returns
     * [CreateRideDecision.NoPendingOperation] when nothing is unresolved.
     */
    suspend fun retryPending(): CreateRideDecision {
        val submit = pending ?: return CreateRideDecision.NoPendingOperation
        return executeCreate(submit)
    }

    private suspend fun executeCreate(submit: PendingSubmit): CreateRideDecision {
        val result = tripRepository.createRideWithStops(
            pickup = submit.pickup,
            dropoff = submit.dropoff,
            idempotencyKey = submit.key,
            stops = submit.stops,
            serviceTier = submit.serviceTier,
            paymentMethod = submit.paymentMethod,
            quoteId = submit.quoteId,
            promoCode = submit.promoCode
        )
        return result.fold(
            onSuccess = { snapshot ->
                pending = null
                CreateRideDecision.Created(snapshot)
            },
            onFailure = { throwable ->
                onCreateFailed(submit, throwable)
            }
        )
    }

    private suspend fun onCreateFailed(submit: PendingSubmit, throwable: Throwable): CreateRideDecision {
        val error = (throwable as? AppErrorException)?.error
            ?: AppError.Transient(
                message = "Unexpected local failure while creating the ride.",
                retryDirective = RetryDirective.DO_NOT_RETRY
            )
        return when (error) {
            // Ambiguous transport/server outcome: the server may have committed.
            // Never retry blindly with a new identity; reconcile authoritative state.
            is AppError.UnknownOutcome -> reconcile(submit)
            // A 5xx-shaped Transient on a mutating call is outcome-unknown by the same
            // argument; reconcile rather than risking a duplicate logical effect.
            is AppError.Transient -> reconcile(submit)
            is AppError.Conflict ->
                if (error.retryDirective == RetryDirective.REFRESH_RESOURCE) {
                    // A different logical ride holds the Rider's active slot (RHI-031):
                    // load the authoritative Trip instead of creating anything new.
                    reconcile(submit)
                } else {
                    // Same key bound to a different request: inconsistent local submit
                    // state. Fail closed; never mint a replacement key automatically.
                    pending = null
                    CreateRideDecision.Rejected(error)
                }
            is AppError.Validation -> {
                pending = null
                CreateRideDecision.Rejected(error)
            }
            is AppError.Auth, is AppError.Permission -> {
                // Session/role failures delegate to the platform auth flow; the submit is
                // resolved without success and no fake credential is ever introduced here.
                pending = null
                CreateRideDecision.Rejected(error)
            }
            is AppError.NetworkUnavailable -> {
                // Server unreachable: retain the pending submit verbatim for a later
                // same-key retry. No Trip is fabricated locally.
                CreateRideDecision.ReconciliationUnavailable(error)
            }
            is AppError.Terminal -> {
                pending = null
                CreateRideDecision.Rejected(error)
            }
            is AppError.CapabilityUnavailable -> {
                // The deployment does not offer this route at all: no retry can
                // create it, so the submit is resolved as rejected rather than
                // retained as retryable.
                pending = null
                CreateRideDecision.Rejected(error)
            }
        }
    }

    /**
     * Authoritative reconciliation for an ambiguous or conflicting submit.
     *
     * GET active FOUND  -> [CreateRideDecision.Created] with the canonical snapshot.
     * GET active none   -> exactly one automatic same-key re-POST (bounded: [PendingSubmit.reattempted]);
     *                      a repeat miss becomes [CreateRideDecision.AwaitingConfirm] for an
     *                      explicit user-driven same-key retry.
     * GET unreachable   -> [CreateRideDecision.ReconciliationUnavailable], pending retained.
     * GET rejected      -> [CreateRideDecision.Rejected], pending resolved without success.
     */
    private suspend fun reconcile(submit: PendingSubmit): CreateRideDecision {
        val active = tripRepository.getActiveTrip()
        return active.fold(
            onSuccess = { snapshot ->
                if (snapshot != null) {
                    pending = null
                    CreateRideDecision.Created(snapshot)
                } else if (!submit.reattempted) {
                    pending = submit.copy(reattempted = true)
                    executeCreate(pending!!)
                } else {
                    CreateRideDecision.AwaitingConfirm
                }
            },
            onFailure = { throwable ->
                val error = (throwable as? AppErrorException)?.error
                when {
                    error == null -> {
                        pending = null
                        CreateRideDecision.Rejected(
                            AppError.Transient(
                                message = "Unexpected local failure while checking the existing trip.",
                                retryDirective = RetryDirective.DO_NOT_RETRY
                            )
                        )
                    }
                    error is AppError.NetworkUnavailable ||
                        (error is AppError.Transient && error.retryDirective == RetryDirective.RETRY_SAME_COMMAND) ||
                        error is AppError.UnknownOutcome -> {
                        CreateRideDecision.ReconciliationUnavailable(error)
                    }
                    else -> {
                        pending = null
                        CreateRideDecision.Rejected(error)
                    }
                }
            }
        )
    }
}
