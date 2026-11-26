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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

interface DriverAcceptAttemptStore {
    /** The most recently persisted attempt, or null when the ledger is empty. */
    suspend fun read(): DriverAcceptAttempt?
    /** All retained attempts in persistence order. Throws on a corrupt ledger. */
    suspend fun readAll(): List<DriverAcceptAttempt>
    suspend fun write(attempt: DriverAcceptAttempt)
    suspend fun clear(attempt: DriverAcceptAttempt)

    companion object {
        /**
         * Bounded retention. Each record is a few hundred bytes and the ledger only
         * needs the current operation plus recent unresolved history for canonical
         * reconciliation and session fencing. At capacity the store fails closed:
         * it never evicts an unresolved identity that could still be replayed.
         */
        const val MAX_RETAINED_ATTEMPTS = 8
    }
}

/** Only safe operation/resource/session references are durable. No token or business truth. */
class DataStoreDriverAcceptAttemptStore(private val preferences: DataStore<Preferences>) : DriverAcceptAttemptStore {
    private val key = stringPreferencesKey("pending_accept")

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

    private fun encodeRecord(attempt: DriverAcceptAttempt): Record = with(attempt.context) {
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
    }

    private fun decodeRecord(record: Record): DriverAcceptAttempt {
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

    /** Accepts the legacy single-object ledger as well as the bounded array form. */
    private fun decodeRecords(raw: String): List<Record> =
        when (val element = Json.parseToJsonElement(raw)) {
            is JsonArray -> element.map { Json.decodeFromJsonElement(Record.serializer(), it.jsonObject) }
            is JsonObject -> listOf(Json.decodeFromJsonElement(Record.serializer(), element))
            else -> error("Corrupt Accept ledger")
        }

    override suspend fun read(): DriverAcceptAttempt? = readAll().lastOrNull()

    override suspend fun readAll(): List<DriverAcceptAttempt> {
        val value = preferences.data.first()[key] ?: return emptyList()
        // Corruption fails closed; never silently rekey or drop identity.
        return decodeRecords(value).map(::decodeRecord)
    }

    override suspend fun write(attempt: DriverAcceptAttempt) {
        preferences.edit {
            val current = it[key]?.let(::decodeRecords) ?: emptyList()
            check(current.none { record -> record.operationId == attempt.operationId }) {
                "An Accept operation with this identity already exists"
            }
            check(current.size < DriverAcceptAttemptStore.MAX_RETAINED_ATTEMPTS) {
                "Accept ledger is full"
            }
            it[key] = Json.encodeToString(current + encodeRecord(attempt))
        }
    }

    override suspend fun clear(attempt: DriverAcceptAttempt) {
        preferences.edit {
            val current = it[key]?.let(::decodeRecords) ?: return@edit
            val target = encodeRecord(attempt)
            val remaining = current.filterNot { record -> record == target }
            if (remaining.isEmpty()) it.remove(key) else it[key] = Json.encodeToString(remaining)
        }
    }
}
