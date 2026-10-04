package dev.ridehailing.mobile.data.remote.interceptor

import dev.ridehailing.mobile.data.remote.client.RequestCredential
import dev.ridehailing.mobile.data.remote.client.RequestCredentialProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class CredentialInterceptorTest {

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
    fun `credential interceptor attaches authorization header when credential present`() {
        val provider = object : RequestCredentialProvider {
            override suspend fun getCredential(): RequestCredential {
                return RequestCredential(
                    headerName = "Authorization",
                    headerValue = "Bearer test-jwt-token"
                )
            }
        }

        val client = OkHttpClient.Builder()
            .addInterceptor(CredentialInterceptor(provider))
            .build()

        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        val request = Request.Builder()
            .url(server.url("/test"))
            .build()

        val response = client.newCall(request).execute()
        response.close()

        val recordedRequest = server.takeRequest()
        assertEquals("Bearer test-jwt-token", recordedRequest.getHeader("Authorization"))
    }

    @Test
    fun `credential interceptor does not attach header when credential is null`() {
        val provider = object : RequestCredentialProvider {
            override suspend fun getCredential(): RequestCredential? = null
        }

        val client = OkHttpClient.Builder()
            .addInterceptor(CredentialInterceptor(provider))
            .build()

        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        val request = Request.Builder()
            .url(server.url("/test"))
            .build()

        val response = client.newCall(request).execute()
        response.close()

        val recordedRequest = server.takeRequest()
        assertEquals(null, recordedRequest.getHeader("Authorization"))
    }
}
