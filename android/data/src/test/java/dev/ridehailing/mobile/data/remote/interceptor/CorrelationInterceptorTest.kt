package dev.ridehailing.mobile.data.remote.interceptor

import dev.ridehailing.mobile.data.remote.client.CorrelationIdProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class CorrelationInterceptorTest {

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
    fun `correlation interceptor attaches configured header to outgoing request`() {
        val provider = object : CorrelationIdProvider {
            override val headerName: String = "X-Correlation-ID"
            override fun getCorrelationId(): String = "corr-test-12345"
        }

        val client = OkHttpClient.Builder()
            .addInterceptor(CorrelationInterceptor(provider))
            .build()

        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        val request = Request.Builder()
            .url(server.url("/test"))
            .build()

        val response = client.newCall(request).execute()
        response.close()

        val recordedRequest = server.takeRequest()
        assertEquals("corr-test-12345", recordedRequest.getHeader("X-Correlation-ID"))
    }

    @Test
    fun `correlation interceptor does not attach empty header`() {
        val provider = object : CorrelationIdProvider {
            override val headerName: String = "X-Correlation-ID"
            override fun getCorrelationId(): String? = null
        }

        val client = OkHttpClient.Builder()
            .addInterceptor(CorrelationInterceptor(provider))
            .build()

        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        val request = Request.Builder()
            .url(server.url("/test"))
            .build()

        val response = client.newCall(request).execute()
        response.close()

        val recordedRequest = server.takeRequest()
        assertEquals(null, recordedRequest.getHeader("X-Correlation-ID"))
    }
}
