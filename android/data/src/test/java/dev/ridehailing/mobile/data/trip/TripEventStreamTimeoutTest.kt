package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.trip.TripStreamEvent
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The snapshot channel is idle by design between Trip transitions: the only
 * traffic on a quiet Trip is the server heartbeat
 * (`backend/src/Services/Trip/Api/TripSnapshotStream.cs:31`, every 15 s). A read
 * bound shorter than that gap kills a healthy stream, so the stream call must
 * carry its own longer read bound while staying finite for a dead socket.
 *
 * MockWebServer's throttling paces bytes instead of pausing a live stream, so
 * these proofs drive a real loopback socket: one frame, a controlled silent
 * gap, the next frame, then close.
 */
class TripEventStreamTimeoutTest {

    @Test
    fun `an idle gap longer than the ordinary read timeout keeps the stream open`() {
        val server = GappedEventServer(
            frames = listOf(HEARTBEAT_FRAME, HEARTBEAT_FRAME),
            gapMillisBetweenFrames = 2_000
        )
        try {
            // The ordinary transport bound is 1 s; the 2 s idle gap is the
            // production shape (10 s bound vs 15 s heartbeat) on a small clock.
            val config = config(server, ordinaryReadTimeoutSeconds = 1)
            val events = streamAll(server, config)

            assertEquals(
                listOf(TripStreamEvent.Heartbeat, TripStreamEvent.Heartbeat),
                events
            )
        } finally {
            server.close()
        }
    }

    @Test
    fun `a real server close still ends the stream`() {
        val server = GappedEventServer(frames = listOf(HEARTBEAT_FRAME), gapMillisBetweenFrames = 0)
        try {
            val config = config(server, ordinaryReadTimeoutSeconds = 1)
            assertEquals(listOf(TripStreamEvent.Heartbeat), streamAll(server, config))
        } finally {
            server.close()
        }
    }

    @Test
    fun `a silent socket fails inside the stream bound instead of hanging`() {
        // No frame ever arrives: the widened bound must still be finite, so a
        // dead socket surfaces as an IOException the reconnect loop can see.
        val server = GappedEventServer(
            frames = listOf(HEARTBEAT_FRAME),
            gapMillisBetweenFrames = 0,
            delayBeforeFramesMillis = 2_500
        )
        try {
            val config = config(server, ordinaryReadTimeoutSeconds = 1)
            val failure = runCatching {
                runBlocking {
                    TripEventClient(
                        HttpClientFactory.createOkHttpClient(config),
                        config.gatewayBaseUrl,
                        readTimeoutSeconds = 1
                    ).events("trip-stream", asDriver = false).toList()
                }
            }.exceptionOrNull()

            assertTrue("expected an IOException, got $failure", failure is IOException)
        } finally {
            server.close()
        }
    }

    @Test
    fun `the stream read bound clears the heartbeat with a margin and stays bounded`() {
        val defaults = TransportConfig()
        assertTrue(
            "the stream bound must exceed the server heartbeat",
            defaults.eventStreamReadTimeoutSeconds >
                TransportConfig.SERVER_EVENT_HEARTBEAT_SECONDS
        )
        assertTrue(
            "the stream bound must stay finite so a dead socket still fails",
            defaults.eventStreamReadTimeoutSeconds <= MAX_STREAM_BOUND_SECONDS
        )
        assertTrue(
            "deriving the stream bound must never narrow the ordinary transport one",
            defaults.eventStreamReadTimeoutSeconds > defaults.readTimeoutSeconds
        )
    }

    @Test
    fun `the derived stream client applies the configured stream bound`() {
        val server = GappedEventServer(frames = emptyList(), gapMillisBetweenFrames = 0)
        try {
            val config = config(server, ordinaryReadTimeoutSeconds = 1)
            val base: OkHttpClient = HttpClientFactory.createOkHttpClient(config)
            val client = TripEventClient(base, config.gatewayBaseUrl, readTimeoutSeconds = 3)

            assertEquals(3_000, client.streamReadTimeoutMillis)
            assertEquals(1_000, base.readTimeoutMillis)
        } finally {
            server.close()
        }
    }

    @Test
    fun `deriving the stream client leaves the shared transport client unchanged`() {
        val server = GappedEventServer(frames = emptyList(), gapMillisBetweenFrames = 0)
        try {
            val config = config(server, ordinaryReadTimeoutSeconds = 1)
            val base: OkHttpClient = HttpClientFactory.createOkHttpClient(config)
            val before = base.readTimeoutMillis
            TripEventClient(base, config.gatewayBaseUrl)
            assertEquals(before, base.readTimeoutMillis)
        } finally {
            server.close()
        }
    }

    private fun config(server: GappedEventServer, ordinaryReadTimeoutSeconds: Long) = TransportConfig(
        gatewayBaseUrl = server.baseUrl,
        isDebug = false,
        connectTimeoutSeconds = 5,
        readTimeoutSeconds = ordinaryReadTimeoutSeconds,
        writeTimeoutSeconds = 5
    )

    private fun streamAll(server: GappedEventServer, config: TransportConfig): List<TripStreamEvent> =
        runBlocking {
            TripEventClient(
                HttpClientFactory.createOkHttpClient(config),
                config.gatewayBaseUrl
            ).events("trip-stream", asDriver = false).toList()
        }

    private companion object {
        const val HEARTBEAT_FRAME = "event: heartbeat\ndata: {}\n\n"
        const val MAX_STREAM_BOUND_SECONDS = 120L
    }
}

/**
 * Minimal HTTP/1.1 server for one request: writes [frames] as chunked
 * `text/event-stream` bodies with an optional silent gap between them, then
 * closes the connection.
 */
private class GappedEventServer(
    private val frames: List<String>,
    private val gapMillisBetweenFrames: Long,
    private val delayBeforeFramesMillis: Long = 0
) : AutoCloseable {

    private val serverSocket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))

    init {
        thread(isDaemon = true, name = "gapped-event-server") { serve() }
    }

    val baseUrl: String get() = "http://127.0.0.1:${serverSocket.localPort}/"

    private fun serve() {
        try {
            serverSocket.accept().use { socket ->
                val input = socket.getInputStream().bufferedReader()
                while (true) {
                    val line = input.readLine() ?: break
                    if (line.isEmpty()) break
                }
                val output = socket.getOutputStream()
                output.write(
                    (
                        "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: text/event-stream\r\n" +
                            "Cache-Control: no-store\r\n" +
                            "Connection: close\r\n" +
                            "Transfer-Encoding: chunked\r\n\r\n"
                        ).toByteArray()
                )
                output.flush()
                if (delayBeforeFramesMillis > 0) Thread.sleep(delayBeforeFramesMillis)
                frames.forEachIndexed { index, frame ->
                    if (index > 0 && gapMillisBetweenFrames > 0) Thread.sleep(gapMillisBetweenFrames)
                    writeChunk(output, frame)
                }
                output.write("0\r\n\r\n".toByteArray())
                output.flush()
            }
        } catch (_: IOException) {
            // The client cancelled the stream; nothing left to serve.
        }
    }

    private fun writeChunk(output: java.io.OutputStream, frame: String) {
        val bytes = frame.toByteArray()
        output.write("${bytes.size.toString(16)}\r\n".toByteArray())
        output.write(bytes)
        output.write("\r\n".toByteArray())
        output.flush()
    }

    override fun close() {
        runCatching { serverSocket.close() }
    }
}
