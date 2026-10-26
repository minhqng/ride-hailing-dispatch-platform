package dev.ridehailing.mobile.domain.recovery

import kotlinx.coroutines.flow.Flow

/**
 * Domain port for local recovery and non-authoritative presentation preferences (docs/02 §2.5, docs/05D §7.2 D-W03-07).
 *
 * Invariants:
 * - [activeTripId] is a recovery pointer only; it never constitutes proof that an active trip exists or substitutes for server authority (RHI-019, RHI-020).
 * - [lastRole] is a transient UX/recovery hint only; it NEVER authorizes a user or overrides server role.
 * - Passwords, clear Pickup PINs, and full Trip/Driver aggregates are NEVER stored here.
 * - FCM registration metadata is deferred to Week 8 when the client push contract is established.
 */
interface RecoveryPreferencesRepository {
    val activeTripId: Flow<String?>
    val lastRole: Flow<String?>
    val safeUiPreference: Flow<String?>

    suspend fun setActiveTripId(tripId: String?)
    suspend fun setLastRole(role: String?)
    suspend fun setSafeUiPreference(preference: String?)
    suspend fun clearActiveTripId()

    /**
     * Atomically clears [activeTripId] only when it still equals [expectedTripId].
     *
     * Returns true only when this call removed the expected pointer. Implementations
     * that cannot provide an atomic compare-and-clear must fail closed and return
     * false; a read-then-clear sequence is not an atomic guarantee. The production
     * DataStore implementation performs the comparison and removal inside one
     * serialized edit.
     */
    suspend fun clearActiveTripIdIfMatches(expectedTripId: String): Boolean = false

    suspend fun clearAll()
}
