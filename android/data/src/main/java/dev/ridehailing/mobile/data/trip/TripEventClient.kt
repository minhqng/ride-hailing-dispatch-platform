package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.data.remote.dto.TripSnapshotDto
import dev.ridehailing.mobile.data.remote.mapper.TripSnapshotMapper
import dev.ridehailing.mobile.domain.trip.TripEventSource
import dev.ridehailing.mobile.domain.trip.TripStreamEvent
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Minimal Server-Sent Events reader for the Trip snapshot channel.
 *
 * The shared OkHttp client carries the existing credential/correlation
 * interceptors, so the bearer token is attached exactly like every other
 * request and is never logged. Frames follow the backend contract:
 * `event: snapshot` with a TripSnapshotDto data line, and `event: heartbeat`
 * with `{}`. A non-2xx response ends the flow with [IOException] so the
 * caller can reconnect with backoff and keep polling as fallback.
 */
class TripEventClient(
    private val client: OkHttpClient,
    private val baseUrl: String,
    private val json: Json = HttpClientFactory.defaultJson
) : TripEventSource {

    override fun events(tripId: String, asDriver: Boolean): Flow<TripStreamEvent> = callbackFlow {
        val path = if (asDriver) "driver/rides/$tripId/events" else "rides/$tripId/events"
        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + "/" + path)
            .header("Accept", "text/event-stream")
            .header("Cache-Control", "no-store")
            .get()
            .build()
        val call = client.newCall(request)
        val reader = launch(Dispatchers.IO) {
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        close(IOException("Trip event stream HTTP ${response.code}"))
                        return@use
                    }
                    val source = response.body?.source()
                        ?: run {
                            close(IOException("Trip event stream has no body"))
                            return@use
                        }
                    var eventName: String? = null
                    val data = StringBuilder()
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        when {
                            line.isEmpty() -> {
                                dispatch(eventName, data.toString())
                                eventName = null
                                data.clear()
                            }
                            line.startsWith("event:") ->
                                eventName = line.removePrefix("event:").trim()
                            line.startsWith("data:") -> {
                                if (data.isNotEmpty()) data.append('\n')
                                data.append(line.removePrefix("data:").trimStart())
                            }
                            line.startsWith(":") -> Unit // SSE comment/keep-alive
                        }
                    }
                }
                close()
            } catch (error: IOException) {
                close(error)
            } catch (error: Exception) {
                close(error)
            }
        }
        awaitClose {
            call.cancel()
            reader.cancel()
        }
    }.flowOn(Dispatchers.IO)

    private fun kotlinx.coroutines.channels.ProducerScope<TripStreamEvent>.dispatch(
        eventName: String?,
        data: String
    ) {
        when (eventName) {
            "heartbeat" -> trySend(TripStreamEvent.Heartbeat)
            "snapshot" -> {
                if (data.isBlank()) return
                val snapshot = runCatching {
                    TripSnapshotMapper.toDomain(json.decodeFromString<TripSnapshotDto>(data))
                }.getOrNull() ?: return
                trySend(TripStreamEvent.Snapshot(snapshot))
            }
            else -> Unit
        }
    }
}
