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

        val request = if (credential != null && credential.headerValue.isNotBlank()) {
            originalRequest.newBuilder()
                .header(credential.headerName, credential.headerValue)
                .build()
        } else {
            originalRequest
        }

        return chain.proceed(request)
    }
}
