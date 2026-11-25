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
    suspend fun read(): DriverAcceptAttempt?
    suspend fun write(attempt: DriverAcceptAttempt)
    suspend fun clear(attempt: DriverAcceptAttempt)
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

    override suspend fun read(): DriverAcceptAttempt? {
        val value = preferences.data.first()[key] ?: return null
        val record = Json.decodeFromString<Record>(value) // Corruption fails closed; never silently rekeys.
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

    override suspend fun write(attempt: DriverAcceptAttempt) {
        preferences.edit {
            check(it[key] == null) { "An Accept is already pending" }
            it[key] = encode(attempt)
        }
    }

    override suspend fun clear(attempt: DriverAcceptAttempt) {
        preferences.edit { if (it[key] == encode(attempt)) it.remove(key) }
    }
}
