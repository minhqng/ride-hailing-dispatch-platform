package dev.ridehailing.mobile.data.driver.offer

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptAttempt
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContext
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptSession
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

interface DriverAcceptAttemptStore {
    companion object {
        /** Shared with the command layer so overflow is handled instead of thrown. */
        const val CAPACITY = 32
    }
    suspend fun readAll(): List<DriverAcceptAttempt>
    suspend fun read(): DriverAcceptAttempt? = readAll().firstOrNull()
    suspend fun write(attempt: DriverAcceptAttempt)
    suspend fun clear(attempt: DriverAcceptAttempt)
}

/** Only safe operation/resource/session references are durable. No token or business truth. */
class DataStoreDriverAcceptAttemptStore(private val preferences: DataStore<Preferences>) : DriverAcceptAttemptStore {
    private val legacyKey = stringPreferencesKey("pending_accept")
    private val key = stringPreferencesKey("pending_accept_ledger_v2")

    @Serializable
    private data class Record(
        val operationId: String,
        val tripId: String,
        val reservationId: String,
        val matchingRound: Int,
        val driverVersion: Int,
        val correlationId: String,
        val driverId: String,
        val sessionId: String,
        val epoch: Long,
        val generation: Long
    )

    private fun encode(attempt: DriverAcceptAttempt): String = with(attempt.context) {
        Json.encodeToString(
            Record(
                attempt.operationId,
                tripId,
                reservationId,
                matchingRound,
                driverVersion,
                correlationId,
                session.driverId,
                session.sessionId,
                session.epoch,
                session.generation
            )
        )
    }

    private fun decode(record: Record): DriverAcceptAttempt {
        require(java.util.UUID.fromString(record.operationId).toString() == record.operationId) {
            "Invalid durable Accept identity"
        }
        val session = DriverAcceptSession(record.driverId, record.sessionId, record.epoch, record.generation)
        val context = DriverAcceptContext(
            record.tripId,
            record.reservationId,
            record.matchingRound,
            record.driverVersion,
            record.correlationId,
            session
        )
        return DriverAcceptAttempt(record.operationId, context)
    }

    private fun records(values: Preferences): List<Record> {
        val ledger = values[key]?.let { Json.decodeFromString<List<Record>>(it) } ?: emptyList()
        val legacy = values[legacyKey]?.let { Json.decodeFromString<Record>(it) }
        val combined = if (legacy == null) ledger else ledger + legacy
        check(combined.size <= DriverAcceptAttemptStore.CAPACITY) { "Accept ledger capacity exceeded" }
        check(combined.map { it.operationId }.distinct().size == combined.size) { "Duplicate Accept operation" }
        check(combined.map { it.reservationId }.distinct().size == combined.size) { "Duplicate Accept reservation" }
        return combined
    }

    override suspend fun readAll(): List<DriverAcceptAttempt> = records(preferences.data.first()).map(::decode)

    override suspend fun write(attempt: DriverAcceptAttempt) {
        require(java.util.UUID.fromString(attempt.operationId).toString() == attempt.operationId) {
            "Invalid durable Accept identity"
        }
        preferences.edit {
            val existing = records(it)
            check(existing.size < DriverAcceptAttemptStore.CAPACITY) { "Accept ledger is full; reconcile an older operation" }
            check(existing.none { record -> record.reservationId == attempt.context.reservationId }) {
                "An Accept for this reservation is already pending"
            }
            it[key] = Json.encodeToString(existing + Json.decodeFromString<Record>(encode(attempt)))
            it.remove(legacyKey)
        }
    }

    override suspend fun clear(attempt: DriverAcceptAttempt) {
        preferences.edit {
            val remaining = records(it).filterNot { record -> record.operationId == attempt.operationId &&
                decode(record) == attempt }
            if (remaining.isEmpty()) it.remove(key) else it[key] = Json.encodeToString(remaining)
            it.remove(legacyKey)
        }
    }
}
