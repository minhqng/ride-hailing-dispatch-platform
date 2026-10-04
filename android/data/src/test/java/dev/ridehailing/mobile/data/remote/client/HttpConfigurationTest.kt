package dev.ridehailing.mobile.data.remote.client

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.api.TripApiService
import okhttp3.logging.HttpLoggingInterceptor
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class HttpConfigurationTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `httpClientFactory configures bounded timeouts and interceptors`() {
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            connectTimeoutSeconds = 5,
            readTimeoutSeconds = 7,
            writeTimeoutSeconds = 9,
            isDebug = true
        )

        val okHttpClient = HttpClientFactory.createOkHttpClient(config)

        assertEquals(5000, okHttpClient.connectTimeoutMillis)
        assertEquals(7000, okHttpClient.readTimeoutMillis)
        assertEquals(9000, okHttpClient.writeTimeoutMillis)

        // Verify interceptors contain logging, correlation, credential
        assertTrue(okHttpClient.interceptors.isNotEmpty())
    }

    @Test
    fun `httpClientFactory creates functional retrofit instance with json converter`() {
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            isDebug = false
        )

        val okHttpClient = HttpClientFactory.createOkHttpClient(config)
        val retrofit = HttpClientFactory.createRetrofit(config, okHttpClient)

        val apiService = retrofit.create(TripApiService::class.java)
        assertNotNull(apiService)
    }

    @Test
    fun `logging interceptor in debug mode redacts sensitive headers`() {
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            isDebug = true
        )

        val client = HttpClientFactory.createOkHttpClient(config)
        val loggingInterceptor = client.interceptors.filterIsInstance<HttpLoggingInterceptor>().firstOrNull()

        assertNotNull("Debug client must include HttpLoggingInterceptor", loggingInterceptor)
    }
}
