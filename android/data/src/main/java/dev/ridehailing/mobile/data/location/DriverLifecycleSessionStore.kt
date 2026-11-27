package dev.ridehailing.mobile.data.location

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import dev.ridehailing.mobile.domain.driver.DriverSessionGrants
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * App-private noncredential recovery references and server-issued grants.
 * Local generations fence callbacks; they never grant server authority.
 * The in-memory high-water mark prevents reuse after in-process preferences
 * clearing. OS clear-app-data terminates the process and its callbacks.
 */
class DriverLifecycleSessionStore(private val preferences: DataStore<Preferences>) {
    data class CommandIdentity(val sessionId: String, val sequenceNo: Long, val epoch: Long = 0)
    data class PendingCommand(val sessionId: String, val sequenceNo: Long, val messageId: String, val epoch: Long = 0)
    data class Snapshot(val driverId: String, val sessionId: String, val nextSequence: Long,
        val generation: Long, val epoch: Long)
    data class RecoveryRequest(val requestId: String, val expectedEpoch: Long, val expectedVersion: Int)
    private val mutex = Mutex()
    private var activeDriverId: String? = null
    private var generationHighWater = 0L
    private val invalidationListeners = java.util.concurrent.CopyOnWriteArrayList<(String?) -> Unit>()
    fun addInvalidationListener(listener: (String?) -> Unit): () -> Unit {
        invalidationListeners.add(listener)
        return { invalidationListeners.remove(listener) }
    }
    private fun notifyInvalidation(owner: String?) {
        invalidationListeners.forEach { listener -> runCatching { listener(owner) } }
    }

    /** Compare auth generation captured BEFORE the state GET. Binding never mints a grant. */
    suspend fun bindAuthenticatedDriver(driverId: String, expectedGeneration: Long? = null): Long = mutex.withLock {
        require(driverId.isNotBlank())
        var generation = 0L
        preferences.edit { current ->
            assertGeneration(current, expectedGeneration)
            if (current[DRIVER] != driverId) {
                generation = Math.addExact(maxOf(current[GENERATION] ?: 0L, generationHighWater), 1L).also { generationHighWater = it }
                val previousDriver = current[DRIVER]
                val pending = captureRecovery(current)
                val pendingOwner = pending?.owner ?: previousDriver
                val retired = current[RETIRED_EPOCHS]
                val retiredOwner = current[RETIRED_EPOCHS_OWNER] ?: pendingOwner
                clearScopePreservingRecovery(current)
                current[DRIVER] = driverId
                current[GENERATION] = generation
                if (pending != null && pendingOwner == driverId) {
                    restoreRecovery(current, pending)
                } else {
                    archivedRecovery(current, driverId)?.let { restoreRecovery(current, it) }
                }
                if (retired != null && retiredOwner == driverId) {
                    current[RETIRED_EPOCHS] = retired
                    current[RETIRED_EPOCHS_OWNER] = retiredOwner
                }
            } else generation = current[GENERATION] ?: 0L
            generationHighWater = maxOf(generationHighWater, generation)
        }
        if (activeDriverId != null && activeDriverId != driverId) notifyInvalidation(activeDriverId)
        activeDriverId = driverId
        generation
    }

    suspend fun invalidate(): Long = mutex.withLock {
        var generation = 0L
        preferences.edit { current ->
            generation = Math.addExact(maxOf(current[GENERATION] ?: 0L, generationHighWater), 1L).also { generationHighWater = it }
            val pending = captureRecovery(current)
            val retired = current[RETIRED_EPOCHS]
            val retiredOwner = current[RETIRED_EPOCHS_OWNER]
            clearScopePreservingRecovery(current)
            current[GENERATION] = generation
            restoreRecovery(current, pending)
            if (retired != null) current[RETIRED_EPOCHS] = retired
            if (retiredOwner != null) current[RETIRED_EPOCHS_OWNER] = retiredOwner
        }
        notifyInvalidation(activeDriverId)
        activeDriverId = null
        generation
    }

    suspend fun currentGeneration(): Long = mutex.withLock {
        var generation = 0L
        preferences.edit { current ->
            generation = current[GENERATION] ?: 0L
            if (generation < generationHighWater) {
                generation = Math.addExact(generationHighWater, 1L)
                current[GENERATION] = generation
                notifyInvalidation(activeDriverId)
                activeDriverId = null
            }
            generationHighWater = generation
        }
        generation
    }

    suspend fun snapshot(): Snapshot? = mutex.withLock {
        val current = preferences.data.first()
        val epoch = current[EPOCH] ?: return@withLock null
        if (epoch <= 0) return@withLock null // Legacy client IDs are not server grants.
        Snapshot(current[DRIVER] ?: return@withLock null, current[SESSION] ?: return@withLock null,
            current[NEXT] ?: 0L, current[GENERATION] ?: 0L, epoch)
    }

    /** An unresolved operation takes priority over reuse of a previously adopted grant. */
    suspend fun pendingRecoveryOrNull(expectedGeneration: Long): RecoveryRequest? = mutex.withLock {
        val current = preferences.data.first()
        assertBound(current, expectedGeneration)
        val id = current[RECOVERY_ID] ?: return@withLock null
        if (current[RECOVERY_OWNER] != null && current[RECOVERY_OWNER] != current[DRIVER]) {
            return@withLock null
        }
        RecoveryRequest(id, requireNotNull(current[RECOVERY_EPOCH]), Math.toIntExact(requireNotNull(current[RECOVERY_VERSION])))
    }

    /** Persist operation and CAS expectations before dispatch. */
    suspend fun pendingRecovery(expectedEpoch: Long, expectedVersion: Int, expectedGeneration: Long): RecoveryRequest = mutex.withLock {
        require(expectedEpoch >= 0 && expectedVersion >= 0)
        var result: RecoveryRequest? = null
        preferences.edit { current ->
            assertBound(current, expectedGeneration)
            val requestId = current[RECOVERY_ID]
            if (requestId != null) {
                result = RecoveryRequest(requestId, requireNotNull(current[RECOVERY_EPOCH]),
                    Math.toIntExact(requireNotNull(current[RECOVERY_VERSION])))
            } else {
                val request = RecoveryRequest(UUID.randomUUID().toString(), expectedEpoch, expectedVersion)
                current[RECOVERY_ID] = request.requestId
                current[RECOVERY_EPOCH] = expectedEpoch
                current[RECOVERY_VERSION] = expectedVersion.toLong()
                current[RECOVERY_OWNER] = requireNotNull(current[DRIVER]) { "No bound Driver owns a recovery operation." }
                result = request
            }
        }
        requireNotNull(result)
    }


    suspend fun reconcileServerEpoch(serverEpoch: Long, expectedGeneration: Long? = null): Boolean = mutex.withLock {
        if (serverEpoch <= 0) return@withLock false
        val current = preferences.data.first()
        assertBound(current, expectedGeneration)
        val persisted = current[EPOCH]
        if (persisted == null || persisted <= 0 || persisted == serverEpoch) return@withLock false
        retireEpoch(persisted)
        true
    }

    /** Records one epoch as known-retired (idempotent). */
    suspend fun retireSessionEpoch(epoch: Long, expectedGeneration: Long? = null) = mutex.withLock {
        assertBound(preferences.data.first(), expectedGeneration)
        retireEpoch(epoch)
    }

    /** Known-retired epochs; samples carrying them must never be transmitted. */
    suspend fun retiredSessionEpochs(): Set<Long> = mutex.withLock {
        (preferences.data.first()[RETIRED_EPOCHS] ?: emptySet()).mapNotNull { it.toLongOrNull() }.toSet()
    }

    suspend fun isCurrentGrantAuthorized(driverId: String, epoch: Long, sessionId: String? = null): Boolean = mutex.withLock {
        val current = preferences.data.first()
        activeDriverId == driverId && current[DRIVER] == driverId &&
            (current[GENERATION] ?: 0L) >= generationHighWater &&
            epoch > 0 && current[EPOCH] == epoch &&
            (sessionId == null || current[SESSION] == sessionId) &&
            current[RECOVERY_ID] == null && epoch.toString() !in current[RETIRED_EPOCHS].orEmpty()
    }

    private suspend fun retireEpoch(epoch: Long) {
        if (epoch <= 0) return
        preferences.edit { current ->
            current[RETIRED_EPOCHS] = (current[RETIRED_EPOCHS] ?: emptySet()) + epoch.toString()
            current[RETIRED_EPOCHS_OWNER] = requireNotNull(current[DRIVER])
        }
    }

    suspend fun clearRecovery(requestId: String, expectedGeneration: Long) = mutex.withLock {
        preferences.edit { current ->
            assertBound(current, expectedGeneration)
            if (current[RECOVERY_ID] == requestId) clearRecovery(current)
        }
    }

    /** Adopt only the server result for this pending operation and unchanged authenticated scope. */
    suspend fun adoptGrant(requestId: String, sessionId: String, epoch: Long, expectedGeneration: Long): Long = mutex.withLock {
        UUID.fromString(sessionId)
        require(epoch > 0)
        var generation = 0L
        preferences.edit { current ->
            assertBound(current, expectedGeneration)
            check(current[RECOVERY_ID] == requestId) { "Recovery operation changed; refresh before retrying." }
            val previousEpoch = requireNotNull(current[RECOVERY_EPOCH])
            check(epoch > previousEpoch) { "Recovery grant epoch did not advance." }
            generation = Math.addExact(maxOf(current[GENERATION] ?: 0L, generationHighWater), 1L).also { generationHighWater = it }
            current[SESSION] = sessionId
            current[EPOCH] = epoch
            current[NEXT] = 0L
            current[GENERATION] = generation // Fence collectors still carrying the retired grant.
            if (previousEpoch > 0) {
                current[RETIRED_EPOCHS] = (current[RETIRED_EPOCHS] ?: emptySet()) + previousEpoch.toString()
                current[RETIRED_EPOCHS_OWNER] = requireNotNull(current[DRIVER])
            }
            clearOffline(current)
            clearRecovery(current)
        }
        generation
    }

    suspend fun nextCommandIdentity(expectedGeneration: Long? = null): CommandIdentity = mutex.withLock {
        var result: CommandIdentity? = null
        preferences.edit { current ->
            assertBound(current, expectedGeneration)
            val session = grantSession(current)
            val sequence = current[NEXT] ?: 0L
            result = CommandIdentity(session, sequence, requireNotNull(current[EPOCH]))
            current[NEXT] = Math.addExact(sequence, 1L)
        }
        requireNotNull(result)
    }

    suspend fun pendingOfflineCommand(messageIdFactory: () -> String, expectedGeneration: Long? = null): PendingCommand = mutex.withLock {
        var result: PendingCommand? = null
        preferences.edit { current ->
            assertBound(current, expectedGeneration)
            val session = grantSession(current)
            val epoch = requireNotNull(current[EPOCH])
            val message = current[OFFLINE_MESSAGE]
            val sequence = current[OFFLINE_SEQUENCE]
            if (message != null && sequence != null && current[OFFLINE_SESSION] == session) {
                result = PendingCommand(session, sequence, message, epoch)
            } else {
                val next = current[NEXT] ?: 0L
                val messageId = messageIdFactory()
                current[NEXT] = Math.addExact(next, 1L)
                current[OFFLINE_SESSION] = session
                current[OFFLINE_SEQUENCE] = next
                current[OFFLINE_MESSAGE] = messageId
                result = PendingCommand(session, next, messageId, epoch)
            }
        }
        requireNotNull(result)
    }

    suspend fun confirmOfflineCommand(command: PendingCommand) = mutex.withLock {
        preferences.edit { current ->
            if (current[OFFLINE_SESSION] == command.sessionId && current[OFFLINE_SEQUENCE] == command.sequenceNo &&
                current[OFFLINE_MESSAGE] == command.messageId && current[EPOCH] == command.epoch) clearOffline(current)
        }
    }

    /** Read-only view of the exact unresolved GoOffline identity; never mints a new one. */
    suspend fun pendingOfflineOrNull(expectedGeneration: Long? = null): PendingCommand? = mutex.withLock {
        val current = preferences.data.first()
        assertGeneration(current, expectedGeneration)
        val session = current[OFFLINE_SESSION] ?: return@withLock null
        val sequence = current[OFFLINE_SEQUENCE] ?: return@withLock null
        val message = current[OFFLINE_MESSAGE] ?: return@withLock null
        if (current[SESSION] != session) return@withLock null
        val epoch = current[EPOCH] ?: return@withLock null
        PendingCommand(session, sequence, message, epoch)
    }

    /**
     * D1: an acknowledged GoOnline accepted with a strictly newer sequence is
     * authoritative evidence that the older pending GoOffline is no longer the
     * operation to retry. Clear only the exact tuple under the owner,
     * generation, epoch and session CAS; a stale callback is a no-op.
     */
    suspend fun supersedeOfflineCommand(
        command: PendingCommand,
        onlineSequenceNo: Long,
        driverId: String,
        expectedGeneration: Long
    ): Boolean = mutex.withLock {
        var cleared = false
        preferences.edit { current ->
            if (onlineSequenceNo > command.sequenceNo &&
                isCurrentOfflineOwner(current, command, driverId, expectedGeneration)) {
                clearOffline(current)
                cleared = true
            }
        }
        cleared
    }

    /**
     * D1: the Driver service definitively rejected this exact GoOffline
     * command. Close only that tuple; never manufacture success and let the
     * next explicit intent allocate a new identity.
     */
    suspend fun rejectOfflineCommand(
        command: PendingCommand,
        driverId: String,
        expectedGeneration: Long
    ): Boolean = mutex.withLock {
        var cleared = false
        preferences.edit { current ->
            if (isCurrentOfflineOwner(current, command, driverId, expectedGeneration)) {
                clearOffline(current)
                cleared = true
            }
        }
        cleared
    }

    private fun isCurrentOfflineOwner(
        current: Preferences,
        command: PendingCommand,
        driverId: String,
        expectedGeneration: Long
    ): Boolean {
        val generation = current[GENERATION] ?: 0L
        return current[DRIVER] == driverId &&
            generation == expectedGeneration &&
            generation >= generationHighWater &&
            (activeDriverId == null || activeDriverId == driverId) &&
            current[EPOCH] == command.epoch &&
            current[SESSION] == command.sessionId &&
            current[OFFLINE_SESSION] == command.sessionId &&
            current[OFFLINE_SEQUENCE] == command.sequenceNo &&
            current[OFFLINE_MESSAGE] == command.messageId
    }

    private fun assertGeneration(current: Preferences, expected: Long?) {
        check((current[GENERATION] ?: 0L) >= generationHighWater &&
            (expected == null || (current[GENERATION] ?: 0L) == expected)) {
            "Driver lifecycle generation changed; stale callback must not acquire command identity."
        }
    }

    private fun assertBound(current: Preferences, expected: Long?) {
        assertGeneration(current, expected)
        check(activeDriverId != null && current[DRIVER] == activeDriverId) {
            "No authenticated Driver lifecycle session is bound."
        }
    }

    private fun grantSession(current: Preferences): String {
        check((current[EPOCH] ?: 0L) > 0) { "Driver session recovery required. Use Recover Driver Session." }
        check(current[EPOCH].toString() !in (current[RETIRED_EPOCHS] ?: emptySet())) { "Driver session recovery required: grant retired." }
        check(current[RECOVERY_ID] == null) { "Driver session recovery outcome is unresolved." }
        return checkNotNull(current[SESSION]) { "Driver session recovery required." }
    }

    private fun clearOffline(current: MutablePreferences) {
        current.remove(OFFLINE_SESSION)
        current.remove(OFFLINE_SEQUENCE)
        current.remove(OFFLINE_MESSAGE)
    }
    private fun clearRecovery(current: MutablePreferences) {
        val requestId = current[RECOVERY_ID]
        current[RECOVERY_REFERENCES] = (current[RECOVERY_REFERENCES] ?: emptySet()).filterNot {
            it.split('|').getOrNull(1) == requestId
        }.toSet()
        current.remove(RECOVERY_ID)
        current.remove(RECOVERY_EPOCH)
        current.remove(RECOVERY_VERSION)
        current.remove(RECOVERY_OWNER)
    }

    private data class PendingRecovery(
        val requestId: String, val expectedEpoch: Long, val expectedVersion: Long, val owner: String?)

    private fun clearScopePreservingRecovery(current: MutablePreferences) {
        val references = (current[RECOVERY_REFERENCES] ?: emptySet()).toMutableSet()
        captureRecovery(current)?.let { pending ->
            pending.owner?.let { owner ->
                val encodedOwner = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(owner.toByteArray(Charsets.UTF_8))
                references.add("$encodedOwner|${pending.requestId}|${pending.expectedEpoch}|${pending.expectedVersion}")
            }
        }
        current.clear()
        if (references.isNotEmpty()) current[RECOVERY_REFERENCES] = references
    }

    private fun archivedRecovery(current: Preferences, driverId: String): PendingRecovery? {
        val owner = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(driverId.toByteArray(Charsets.UTF_8))
        return current[RECOVERY_REFERENCES].orEmpty().firstNotNullOfOrNull { reference ->
            val parts = reference.split('|')
            if (parts.size != 4 || parts[0] != owner) null else {
                val epoch = parts[2].toLongOrNull()
                val version = parts[3].toLongOrNull()
                if (epoch == null || version == null) null else PendingRecovery(parts[1], epoch, version, driverId)
            }
        }
    }

    private fun captureRecovery(current: Preferences): PendingRecovery? {
        val requestId = current[RECOVERY_ID] ?: return null
        val expectedEpoch = current[RECOVERY_EPOCH] ?: return null
        val expectedVersion = current[RECOVERY_VERSION] ?: return null
        return PendingRecovery(requestId, expectedEpoch, expectedVersion, current[RECOVERY_OWNER] ?: current[DRIVER])
    }

    private fun restoreRecovery(current: MutablePreferences, pending: PendingRecovery?) {
        if (pending == null) return
        current[RECOVERY_ID] = pending.requestId
        current[RECOVERY_EPOCH] = pending.expectedEpoch
        current[RECOVERY_VERSION] = pending.expectedVersion
        if (pending.owner != null) current[RECOVERY_OWNER] = pending.owner
    }

    private companion object {
        val DRIVER = stringPreferencesKey("lifecycle_driver_id")
        val SESSION = stringPreferencesKey("lifecycle_session_id")
        val NEXT = longPreferencesKey("lifecycle_next_sequence")
        val EPOCH = longPreferencesKey("server_session_epoch")
        val GENERATION = longPreferencesKey("lifecycle_generation")
        val OFFLINE_SESSION = stringPreferencesKey("pending_offline_session")
        val OFFLINE_SEQUENCE = longPreferencesKey("pending_offline_sequence")
        val OFFLINE_MESSAGE = stringPreferencesKey("pending_offline_message")
        val RECOVERY_ID = stringPreferencesKey("session_recovery_request")
        val RECOVERY_EPOCH = longPreferencesKey("session_recovery_expected_epoch")
        val RECOVERY_VERSION = longPreferencesKey("session_recovery_expected_version")
        val RECOVERY_OWNER = stringPreferencesKey("session_recovery_owner")
        val RECOVERY_REFERENCES = stringSetPreferencesKey("principal_recovery_references")
        val RETIRED_EPOCHS_OWNER = stringPreferencesKey("retired_session_epochs_owner")
        val RETIRED_EPOCHS = stringSetPreferencesKey("retired_session_epochs")
    }
}


class DriverLifecycleSessionGrants(private val store: DriverLifecycleSessionStore) : DriverSessionGrants {
    override fun addInvalidationListener(listener: (String?) -> Unit): () -> Unit = store.addInvalidationListener(listener)
    override suspend fun persistedSessionEpoch(): Long? = store.snapshot()?.epoch
    override suspend fun persistedSessionId(): String? = store.snapshot()?.sessionId
    override suspend fun retiredSessionEpochs(): Set<Long> = store.retiredSessionEpochs()
    override suspend fun isCurrentGrantAuthorized(state: dev.ridehailing.mobile.domain.driver.DriverState): Boolean {
        return store.isCurrentGrantAuthorized(state.driverId, state.sessionEpoch)
    }
    override suspend fun canUpload(sample: dev.ridehailing.mobile.domain.location.LocationSample): Boolean {
        val grant = store.snapshot() ?: return false
        return store.isCurrentGrantAuthorized(grant.driverId, sample.sessionEpoch, sample.deviceSessionId)
    }
}
