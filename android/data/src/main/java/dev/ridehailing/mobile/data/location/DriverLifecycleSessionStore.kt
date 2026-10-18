package dev.ridehailing.mobile.data.location

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Durable owner of the non-secret identity carried by Driver lifecycle and
 * telemetry commands. It is deliberately a client recovery aid, never proof
 * of Driver authority: every command remains authenticated and validated by
 * the Driver service.
 *
 * Only the active authenticated Driver scope, opaque session id, next
 * sequence and a durable lifecycle generation are persisted. No credential
 * or location history is stored.
 *
 * Lifecycle generation (D-W09-05 account-switch boundary, docs/00 §524):
 * every bind of a different Driver or a logout invalidation advances a
 * durable generation counter for that account identity. A callback that
 * captured an earlier generation can never mint a new command identity:
 * allocation requests carrying a superseded generation fail closed, so a
 * stale account A collector cannot acquire account B's session or sequence
 * after an account switch. Logout clears the local identity and recovery
 * intent without mutating any Driver or Trip business state.
 */
class DriverLifecycleSessionStore(
    private val preferences: DataStore<Preferences>,
    private val sessionIdFactory: () -> String = { UUID.randomUUID().toString() }
) {
    data class CommandIdentity(val sessionId: String, val sequenceNo: Long)
    data class PendingCommand(val sessionId: String, val sequenceNo: Long, val messageId: String)

    /** Non-secret, durable view of the currently bound lifecycle identity. */
    data class Snapshot(
        val driverId: String,
        val sessionId: String,
        val nextSequence: Long,
        val generation: Long
    )

    private val mutex = Mutex()
    @Volatile private var activeDriverId: String? = null

    /**
     * Binds local recovery metadata only for an already server-authenticated
     * Driver identity. Binding a different Driver advances the durable
     * lifecycle generation and mints a fresh session; rebinding the same
     * Driver keeps the durable session and sequence so identities never
     * repeat across process restarts. Return value is the current durable
     * generation callers may pass to [nextCommandIdentity] and
     * [pendingOfflineCommand] as their allocation fence.
     */
    suspend fun bindAuthenticatedDriver(driverId: String): Long {
        require(driverId.isNotBlank()) { "driverId must not be blank" }
        mutex.withLock {
            var generation = 0L
            preferences.edit { current ->
                val storedDriver = current[KEY_DRIVER_ID]
                if (storedDriver != driverId) {
                    generation = nextGeneration(current)
                    current[KEY_DRIVER_ID] = driverId
                    current[KEY_SESSION_ID] = sessionIdFactory()
                    current[KEY_NEXT_SEQUENCE] = 0L
                    current.remove(KEY_PENDING_OFFLINE_SESSION)
                    current.remove(KEY_PENDING_OFFLINE_SEQUENCE)
                    current.remove(KEY_PENDING_OFFLINE_MESSAGE)
                    current[KEY_GENERATION] = generation
                } else {
                    generation = current[KEY_GENERATION] ?: 0L
                    if (current[KEY_SESSION_ID].isNullOrBlank()) {
                        current[KEY_SESSION_ID] = sessionIdFactory()
                    }
                    if (current[KEY_NEXT_SEQUENCE] == null) {
                        current[KEY_NEXT_SEQUENCE] = 0L
                    }
                }
            }
            activeDriverId = driverId
            return generation
        }
    }

    /**
     * Logout and account-switch hook (docs/00 §524: logout clears the session
     * and invalid local recovery metadata for that account; it never mutates
     * Trip or Driver business state). Clears the bound identity and any
     * durability-retained pending offline command atomically and advances the
     * durable generation so previously-captured generation handles can no
     * longer acquire identities. Returns the advanced generation.
     */
    suspend fun invalidate(): Long {
        mutex.withLock {
            var generation = 0L
            preferences.edit { current ->
                generation = nextGeneration(current)
                current.remove(KEY_DRIVER_ID)
                current.remove(KEY_SESSION_ID)
                current.remove(KEY_NEXT_SEQUENCE)
                current.remove(KEY_PENDING_OFFLINE_SESSION)
                current.remove(KEY_PENDING_OFFLINE_SEQUENCE)
                current.remove(KEY_PENDING_OFFLINE_MESSAGE)
                current[KEY_GENERATION] = generation
            }
            activeDriverId = null
            return generation
        }
    }

    /** Current durable generation; 0 until the first bind or invalidation. */
    suspend fun currentGeneration(): Long {
        return mutex.withLock {
            preferences.data.first()[KEY_GENERATION] ?: 0L
        }
    }

    /** Read-only snapshot of the durable lifecycle identity, or null when unbound. */
    suspend fun snapshot(): Snapshot? {
        return mutex.withLock {
            val current = preferences.data.first()
            val driverId = current[KEY_DRIVER_ID] ?: return@withLock null
            Snapshot(
                driverId = driverId,
                sessionId = current[KEY_SESSION_ID] ?: return@withLock null,
                nextSequence = current[KEY_NEXT_SEQUENCE] ?: 0L,
                generation = current[KEY_GENERATION] ?: 0L
            )
        }
    }

    /**
     * Allocates one identity durably and serially; sequence values never
     * repeat after restart. [expectedGeneration] is the generation the caller
     * captured when its lifecycle scope began: a superseded value throws, so
     * a stale account callback can never mint an identity under the current
     * account's durable session.
     */
    suspend fun nextCommandIdentity(expectedGeneration: Long? = null): CommandIdentity {
        return mutex.withLock {
            val expectedDriver = activeDriverId
                ?: throw IllegalStateException("No authenticated Driver lifecycle session is bound.")
            var result: CommandIdentity? = null
            preferences.edit { current ->
                assertCurrentGeneration(current, expectedGeneration)
                if (current[KEY_DRIVER_ID] != expectedDriver) {
                    throw IllegalStateException("Driver lifecycle identity changed; refetch authority before retrying.")
                }
                val session = current[KEY_SESSION_ID]
                    ?: throw IllegalStateException("No Driver lifecycle session is persisted.")
                val sequence = current[KEY_NEXT_SEQUENCE] ?: 0L
                result = CommandIdentity(session, sequence)
                current[KEY_NEXT_SEQUENCE] = Math.addExact(sequence, 1L)
            }
            requireNotNull(result)
        }
    }

    /**
     * A transport failure leaves this identity durable so a caller can retry
     * the same logical offline command rather than minting a second command.
     * [expectedGeneration] fences allocation against a lifecycle generation
     * already superseded by an account switch or logout.
     */
    suspend fun pendingOfflineCommand(
        messageIdFactory: () -> String,
        expectedGeneration: Long? = null
    ): PendingCommand {
        return mutex.withLock {
            val expectedDriver = activeDriverId
                ?: throw IllegalStateException("No authenticated Driver lifecycle session is bound.")
            var result: PendingCommand? = null
            preferences.edit { current ->
                assertCurrentGeneration(current, expectedGeneration)
                if (current[KEY_DRIVER_ID] != expectedDriver) {
                    throw IllegalStateException("Driver lifecycle identity changed; refetch authority before retrying.")
                }
                val session = current[KEY_SESSION_ID]
                    ?: throw IllegalStateException("No Driver lifecycle session is persisted.")
                val pendingSession = current[KEY_PENDING_OFFLINE_SESSION]
                val pendingSequence = current[KEY_PENDING_OFFLINE_SEQUENCE]
                val pendingMessage = current[KEY_PENDING_OFFLINE_MESSAGE]
                if (pendingSession == session && pendingSequence != null && !pendingMessage.isNullOrBlank()) {
                    result = PendingCommand(session, pendingSequence, pendingMessage)
                } else {
                    val sequence = current[KEY_NEXT_SEQUENCE] ?: 0L
                    val message = messageIdFactory()
                    current[KEY_NEXT_SEQUENCE] = Math.addExact(sequence, 1L)
                    current[KEY_PENDING_OFFLINE_SESSION] = session
                    current[KEY_PENDING_OFFLINE_SEQUENCE] = sequence
                    current[KEY_PENDING_OFFLINE_MESSAGE] = message
                    result = PendingCommand(session, sequence, message)
                }
            }
            requireNotNull(result)
        }
    }

    suspend fun confirmOfflineCommand(command: PendingCommand) {
        mutex.withLock {
            preferences.edit { current ->
                if (current[KEY_PENDING_OFFLINE_SESSION] == command.sessionId &&
                    current[KEY_PENDING_OFFLINE_SEQUENCE] == command.sequenceNo &&
                    current[KEY_PENDING_OFFLINE_MESSAGE] == command.messageId) {
                    current.remove(KEY_PENDING_OFFLINE_SESSION)
                    current.remove(KEY_PENDING_OFFLINE_SEQUENCE)
                    current.remove(KEY_PENDING_OFFLINE_MESSAGE)
                }
            }
        }
    }

    /**
     * Throws when the durable generation differs from [expectedGeneration]:
     * the caller's lifecycle scope was superseded (account switch or logout)
     * and it may not acquire an identity under the new account's session.
     */
    private fun assertCurrentGeneration(current: MutablePreferences, expectedGeneration: Long?) {
        if (expectedGeneration == null) return
        val currentGeneration = current[KEY_GENERATION] ?: 0L
        if (currentGeneration != expectedGeneration) {
            throw IllegalStateException(
                "Driver lifecycle generation changed ($expectedGeneration -> $currentGeneration); " +
                    "stale callback must not acquire command identity."
            )
        }
    }

    private fun nextGeneration(current: Preferences): Long =
        (current[KEY_GENERATION] ?: 0L) + 1L

    private companion object {
        val KEY_DRIVER_ID = stringPreferencesKey("lifecycle_driver_id")
        val KEY_SESSION_ID = stringPreferencesKey("lifecycle_session_id")
        val KEY_NEXT_SEQUENCE = longPreferencesKey("lifecycle_next_sequence")
        val KEY_PENDING_OFFLINE_SESSION = stringPreferencesKey("pending_offline_session")
        val KEY_PENDING_OFFLINE_SEQUENCE = longPreferencesKey("pending_offline_sequence")
        val KEY_PENDING_OFFLINE_MESSAGE = stringPreferencesKey("pending_offline_message")
        val KEY_GENERATION = longPreferencesKey("lifecycle_generation")
    }
}
