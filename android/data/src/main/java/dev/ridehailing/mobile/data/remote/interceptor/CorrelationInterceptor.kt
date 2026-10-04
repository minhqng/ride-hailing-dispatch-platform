package dev.ridehailing.mobile.data.remote.interceptor

import dev.ridehailing.mobile.data.remote.client.CorrelationIdProvider
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Attaches a correlation identifier to outgoing HTTP requests via [CorrelationIdProvider].
 */
class CorrelationInterceptor(
    private val correlationIdProvider: CorrelationIdProvider
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val correlationId = correlationIdProvider.getCorrelationId()

        val request = if (!correlationId.isNullOrBlank()) {
            originalRequest.newBuilder()
                .header(correlationIdProvider.headerName, correlationId)
                .build()
        } else {
            originalRequest
        }

        return chain.proceed(request)
    }
}
