package dev.ridehailing.mobile.presentation.toi.location

import dev.ridehailing.mobile.presentation.toi.backend.HttpUrlConnectionToiBackendTransport
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendRequest
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendSession
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendTransport
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Wire body matching the Driver `POST /driver/location` contract. */
@Serializable
internal data class ToiDriverLocationBody(
    val deviceSessionId: String,
    val sequenceNo: Long,
    val messageId: String,
    val lat: Double,
    val lon: Double,
    val capturedAt: String,
    val accuracyMeters: Double? = null,
    val sessionEpoch: Long,
)

/**
 * Debug-only telemetry uploader. Each call consumes one monotonic sequence
 * shared with go-online/go-offline (injected by [ToiDemoState]), mints a fresh
 * message id and carries the session epoch. Transport stays injectable so unit
 * tests never open a socket.
 */
class ToiDriverLocationReporter(
    gateway: String,
    private val driverToken: String,
    private val deviceSessionId: String,
    private val sessionEpoch: Long,
    private val transport: ToiBackendTransport = HttpUrlConnectionToiBackendTransport,
    startSequence: Long = 0L,
    sequenceProvider: (() -> Long)? = null,
) {
    private val baseUrl = gateway.trim().trimEnd('/')
    private val initialSequence = startSequence
    private val localSequence = AtomicLong(startSequence)
    private val nextSequence = sequenceProvider ?: { localSequence.getAndIncrement() }
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    /** Last locally-emitted sequence, or -1 before the first ping. Test-visible. */
    val lastSequenceNo: Long
        get() = localSequence.get().let { if (it == initialSequence) -1L else it - 1L }

    suspend fun report(fix: ToiLocationFix): Result<Unit> = try {
        require(fix.isValid) { "Invalid location fix" }
        val body = json.encodeToString(
            ToiDriverLocationBody(
                deviceSessionId = deviceSessionId,
                sequenceNo = nextSequence(),
                messageId = UUID.randomUUID().toString(),
                lat = fix.latitude,
                lon = fix.longitude,
                capturedAt = Instant.ofEpochMilli(fix.capturedAtMillis).toString(),
                accuracyMeters = fix.accuracyMeters,
                sessionEpoch = sessionEpoch,
            ),
        )
        withContext(Dispatchers.IO) {
            val response = transport.execute(
                ToiBackendRequest(
                    method = "POST",
                    url = "$baseUrl/driver/location",
                    body = body,
                    headers = mapOf(
                        "Authorization" to "Bearer $driverToken",
                        "Accept" to "application/json",
                        "Content-Type" to "application/json; charset=utf-8",
                    ),
                    connectTimeoutMillis = TIMEOUT_MILLIS,
                    readTimeoutMillis = TIMEOUT_MILLIS,
                ),
            )
            check(response.statusCode in 200..299) {
                "Driver location upload failed (${response.statusCode})"
            }
        }
        Result.success(Unit)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    companion object {
        const val TIMEOUT_MILLIS = 5_000
        const val PING_INTERVAL_MILLIS = 10_000L
    }
}

/** Builds the reporter only for a complete injected Driver session. */
fun toiDriverLocationReporterFor(
    session: ToiBackendSession?,
    sequenceProvider: (() -> Long)? = null,
): ToiDriverLocationReporter? {
    if (session == null || !session.isConfigured) return null
    if (session.driverSessionId.isBlank()) return null
    if (session.driverSessionEpoch < 0L) return null
    return ToiDriverLocationReporter(
        gateway = session.gateway,
        driverToken = session.driverToken,
        deviceSessionId = session.driverSessionId,
        sessionEpoch = session.driverSessionEpoch,
        sequenceProvider = sequenceProvider,
    )
}
