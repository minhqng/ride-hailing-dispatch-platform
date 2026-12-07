package dev.ridehailing.mobile.presentation.startup

import dev.ridehailing.mobile.domain.auth.SessionProvider
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.presentation.rider.recovery.RiderRecoveryRouting
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.CancellationException
import java.io.IOException

/**
 * Resolved startup recovery destination for one cold-start event
 * (D-W09-02, docs/05D §13.2: session → role → recovery ID → refetch → route).
 *
 * Invariants:
 * - [RequireAuthentication] is the only lawful outcome for an untrusted
 *   session. The app composes this coordinator with its real repositories;
 *   until Identity supplies a trusted session, the production provider still
 *   fails closed to this plan.
 * - A validated Rider destination carries a tripId that came exclusively from
 *   the canonical Trip refetch — never from the recovery pointer.
 * - [DriverDefault] never claims tracking state: local tracking lifecycle is
 *   owned by DriverHome's coordinator and gates, and backend Driver state is
 *   never presented as a running foreground service.
 * - No plan grants authority from [RecoveryPreferencesRepository.lastRole] or
 *   [RecoveryPreferencesRepository.activeTripId] (RHI-019).
 */
sealed interface StartupRecoveryPlan {
    /** No trusted session: the only safe destination is the Auth graph. */
    data object RequireAuthentication : StartupRecoveryPlan

    /** Trusted Rider session without a canonically validated active Trip. */
    data object RiderDefault : StartupRecoveryPlan

    /**
     * Trusted Rider session whose recovery pointer was confirmed by the
     * canonical active-Trip refetch. [tripId] is the server-confirmed Trip.
     */
    data class RiderActiveTrip(val tripId: String) : StartupRecoveryPlan

    /**
     * Trusted Driver session. [driverStateValidated] reports whether the
     * canonical Driver state refetch succeeded; [assignedTripId] is present
     * only when the canonical state actually carries a current assignment.
     * Navigation lands on the Driver graph start; DriverHome reconciles
     * state, grants and tracking through its own established flow.
     */
    data class DriverDefault(
        val driverStateValidated: Boolean,
        val assignedTripId: String? = null
    ) : StartupRecoveryPlan
}

/**
 * Pure startup recovery coordinator (D-W09-02, D-W09-03, D-W09-05).
 *
 * Pipeline: trusted [SessionProvider] state → authoritative role → recovery
 * pointer → canonical resource refetch → validated [StartupRecoveryPlan].
 *
 * Rules:
 * - Fails closed: [SessionState.Unauthenticated] resolves to
 *   [StartupRecoveryPlan.RequireAuthentication] before any repository is
 *   touched. A production composition root must never bypass this by
 *   fabricating session state (D-W09-05).
 * - Role authority comes only from the session; [lastRole] is never read as
 *   authority and never selects a Driver destination for a Rider session.
 * - A Rider recovery pointer is validated by the canonical active-Trip
 *   refetch. UNKNOWN outcomes (refetch failure) keep the pointer, resolve to
 *   the default destination and never navigate into a resource. A
 *   server-confirmed no-active outcome clears only the exact observed
 *   pointer through the atomic compare-and-clear; a refused clear (pointer
 *   replaced mid-refetch) preserves the newer identity.
 * - Driver resolution performs one canonical state read. It never calls
 *   goOnline/goOffline/recoverSession, never adopts or rotates session
 *   grants, and never starts or claims location tracking; those lifecycles
 *   belong to DriverHome's established flow. The D-W09-03 "current offer"
 *   query is intentionally deferred to that established offer flow: the
 *   current-offer query belongs to Driver Home's lifecycle-aware foreground
 *   offer discovery, so a startup offer read would duplicate an authoritative
 *   query outside its owner, and the plan therefore makes no offer claim.
 * - Stateless between calls: repeated startup events resolve independently
 *   and can never duplicate a business mutation (this coordinator performs
 *   no business mutation at all).
 */
class StartupRecoveryCoordinator(
    private val sessionProvider: SessionProvider,
    private val recoveryPreferencesRepository: RecoveryPreferencesRepository,
    private val tripRepository: TripRepository? = null,
    private val driverRepository: DriverRepository? = null
) {

    suspend fun resolveStartupDestination(): StartupRecoveryPlan {
        val session = readSession() as? SessionState.Authenticated
            ?: return StartupRecoveryPlan.RequireAuthentication
        val plan = try {
            when (session.role) {
                UserRole.RIDER -> resolveRider()
                UserRole.DRIVER -> resolveDriver()
            }
        } catch (_: IOException) {
            // Local persistence failure is uncertainty, not permission to discard
            // a marker or navigate into an unconfirmed resource.
            when (session.role) {
                UserRole.RIDER -> StartupRecoveryPlan.RiderDefault
                UserRole.DRIVER -> StartupRecoveryPlan.DriverDefault(false)
            }
        }
        return validateForNavigation(plan)
    }

    /** Recheck at the navigation boundary too: a suspended read may outlive logout.
     * Role-only SessionState cannot detect a same-role account replacement.
     */
    suspend fun validateForNavigation(plan: StartupRecoveryPlan): StartupRecoveryPlan {
        if (plan == StartupRecoveryPlan.RequireAuthentication) return plan
        val expectedRole = when (plan) {
            StartupRecoveryPlan.RiderDefault,
            is StartupRecoveryPlan.RiderActiveTrip -> UserRole.RIDER
            is StartupRecoveryPlan.DriverDefault -> UserRole.DRIVER
            StartupRecoveryPlan.RequireAuthentication -> return plan
        }
        return if ((readSession() as? SessionState.Authenticated)?.role == expectedRole) {
            plan
        } else {
            StartupRecoveryPlan.RequireAuthentication
        }
    }

    private suspend fun readSession(): SessionState? = try {
        sessionProvider.getSessionState()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        null
    }

    private suspend fun resolveRider(): StartupRecoveryPlan {
        val marker = recoveryPreferencesRepository.activeTripId.firstOrNull()
            ?: return StartupRecoveryPlan.RiderDefault
        val tripRepository = tripRepository ?: return StartupRecoveryPlan.RiderDefault

        val result = tripRepository.getActiveTrip()
        (result.exceptionOrNull() as? CancellationException)?.let { throw it }
        if (validateForNavigation(StartupRecoveryPlan.RiderDefault) ==
            StartupRecoveryPlan.RequireAuthentication
        ) return StartupRecoveryPlan.RequireAuthentication
        val snapshot = result.getOrNull()
        return when {
            result.isSuccess && snapshot != null &&
                RiderRecoveryRouting.clearsRecoveryMarker(snapshot.state) -> {
                // A canonical terminal snapshot is the verified end of the
                // active Ride. Clear only the exact observed marker (CAS) and
                // land on Rider Home; no Receipt route exists yet.
                recoveryPreferencesRepository.clearActiveTripIdIfMatches(marker)
                StartupRecoveryPlan.RiderDefault
            }
            result.isSuccess && snapshot != null ->
                StartupRecoveryPlan.RiderActiveTrip(snapshot.tripId)
            result.isSuccess && snapshot == null -> {
                // Server confirms no active Trip for the identity this read
                // observed; clear only that exact pointer (atomic CAS — a newer
                // pointer is preserved).
                recoveryPreferencesRepository.clearActiveTripIdIfMatches(marker)
                StartupRecoveryPlan.RiderDefault
            }
            else ->
                // UNKNOWN: not proof of termination. Keep the pointer, fail
                // closed to the default destination; Home re-checks honestly.
                StartupRecoveryPlan.RiderDefault
        }
    }

    private suspend fun resolveDriver(): StartupRecoveryPlan {
        val driverRepository = driverRepository
            ?: return StartupRecoveryPlan.DriverDefault(driverStateValidated = false)
        val result = driverRepository.getDriverState()
        (result.exceptionOrNull() as? CancellationException)?.let { throw it }
        val state = result.getOrNull()
            ?: return StartupRecoveryPlan.DriverDefault(driverStateValidated = false)
        return StartupRecoveryPlan.DriverDefault(
            driverStateValidated = true,
            assignedTripId = state.currentTripId
        )
    }
}
