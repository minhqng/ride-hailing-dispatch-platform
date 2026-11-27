package dev.ridehailing.mobile.data.remote.interceptor

import dev.ridehailing.mobile.data.remote.client.RequestCredentialProvider
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Attaches authentication credentials to outgoing HTTP requests via [RequestCredentialProvider].
 * If no credential is provided (e.g. Identity contract pending), proceeds unchanged.
 */
class CredentialInterceptor(
    private val credentialProvider: RequestCredentialProvider
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val credential = runBlocking { credentialProvider.getCredential() }
        val headers = runBlocking { credentialProvider.getAdditionalHeaders() }

        var builder = originalRequest.newBuilder()
        if (credential != null && credential.headerValue.isNotBlank()) {
            builder = builder.header(credential.headerName, credential.headerValue)
        }
        headers.forEach { (name, value) ->
            if (value.isNotBlank()) builder = builder.header(name, value)
        }

        return chain.proceed(builder.build())
    }
}
