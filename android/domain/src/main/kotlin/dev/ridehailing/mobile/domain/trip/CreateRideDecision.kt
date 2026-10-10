package dev.ridehailing.mobile.domain.trip

import dev.ridehailing.mobile.domain.error.AppError

/**
 * Outcome vocabulary for one logical Rider CreateRide submit (A-W04-M01, docs/05A §8.3).
 *
 * A logical submit owns exactly one stable idempotency key. Terminal decisions ([Created],
 * [Rejected]) resolve and release the pending submit; non-terminal decisions ([AwaitingConfirm],
 * [ReconciliationUnavailable]) retain it so every later retry reconciles under the SAME key.
 * No decision ever invents a replacement key for an unresolved submit (RHI-006).
 */
sealed interface CreateRideDecision {

    /**
     * Canonical Trip snapshot known: fresh create, same-key replay, or authoritative
     * active-trip reconciliation. The pending submit is resolved.
     */
    data class Created(val snapshot: TripSnapshot) : CreateRideDecision

    /**
     * POST outcome was ambiguous (timeout/interruption/unknown server error) and the
     * authoritative active-trip lookup found nothing. The server is reachable and holds
     * no Trip for this Rider, so the previous attempt provably did not commit; the caller
     * may re-issue the POST with THE SAME key. The pending submit is retained.
     */
    data object AwaitingConfirm : CreateRideDecision

    /**
     * Neither the POST outcome nor the authoritative lookup could be resolved (network
     * unavailable on either leg). The pending submit is retained with its original key;
     * a later explicit retry resumes under the SAME key. Never fabricates a Trip locally.
     */
    data class ReconciliationUnavailable(val error: AppError) : CreateRideDecision

    /**
     * Terminal fail-closed rejection: locally/authoritatively invalid request, conflicting
     * key usage, unresolvable active-trip conflict, auth/session failure, or unexpected
     * local failure. The pending submit is resolved WITHOUT success; no automatic new key
     * is generated. A genuinely new user intent starts a new logical submit afterwards.
     */
    data class Rejected(val error: AppError) : CreateRideDecision

    /**
     * A submit was requested while a previous logical submit is still unresolved.
     * The pending submit (and its key) is untouched; the duplicate is dropped.
     */
    data object AlreadyInProgress : CreateRideDecision

    /**
     * A retry was requested with no unresolved pending submit. Nothing was sent.
     */
    data object NoPendingOperation : CreateRideDecision
}
