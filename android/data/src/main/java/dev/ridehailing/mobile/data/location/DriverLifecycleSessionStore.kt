package dev.ridehailing.mobile.data.location

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Nonsecret server grant recovery reference; local generation is never server authority. */
class DriverLifecycleSessionStore(private val preferences: DataStore<Preferences>) {
    data class CommandIdentity(val sessionId: String, val sequenceNo: Long, val epoch: Long = 0)
    data class PendingCommand(val sessionId: String, val sequenceNo: Long, val messageId: String, val epoch: Long = 0)
    data class Snapshot(val driverId: String, val sessionId: String, val nextSequence: Long,
        val generation: Long, val epoch: Long)
    data class RecoveryRequest(val requestId: String, val expectedEpoch: Long, val expectedVersion: Int)
    private val mutex = Mutex()
    private var activeDriverId: String? = null

    /** Compare auth generation captured BEFORE the state GET. Binding never mints a grant. */
    suspend fun bindAuthenticatedDriver(driverId: String, expectedGeneration: Long? = null): Long = mutex.withLock {
        require(driverId.isNotBlank())
        var generation = 0L
        preferences.edit { current ->
            assertGeneration(current, expectedGeneration)
            if (current[DRIVER] != driverId) {
                generation = Math.addExact(current[GENERATION] ?: 0L, 1L)
                current.clear()
                current[DRIVER] = driverId
                current[GENERATION] = generation
            } else generation = current[GENERATION] ?: 0L
        }
        activeDriverId = driverId
        generation
    }

    suspend fun invalidate(): Long = mutex.withLock {
        var generation = 0L
        preferences.edit { current ->
            generation = Math.addExact(current[GENERATION] ?: 0L, 1L)
            current.clear()
            current[GENERATION] = generation
        }
        activeDriverId = null
        generation
    }

    suspend fun currentGeneration(): Long = mutex.withLock { preferences.data.first()[GENERATION] ?: 0L }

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
                result = request
            }
        }
        requireNotNull(result)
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
            check(epoch > requireNotNull(current[RECOVERY_EPOCH])) { "Recovery grant epoch did not advance." }
            generation = Math.addExact(current[GENERATION] ?: 0L, 1L)
            current[SESSION] = sessionId
            current[EPOCH] = epoch
            current[NEXT] = 0L
            current[GENERATION] = generation // Fence collectors still carrying the retired grant.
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

    private fun assertGeneration(current: Preferences, expected: Long?) {
        check(expected == null || (current[GENERATION] ?: 0L) == expected) {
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
        return checkNotNull(current[SESSION]) { "Driver session recovery required." }
    }

    private fun clearOffline(current: MutablePreferences) {
        current.remove(OFFLINE_SESSION)
        current.remove(OFFLINE_SEQUENCE)
        current.remove(OFFLINE_MESSAGE)
    }
    private fun clearRecovery(current: MutablePreferences) {
        current.remove(RECOVERY_ID)
        current.remove(RECOVERY_EPOCH)
        current.remove(RECOVERY_VERSION)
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
    }
}
