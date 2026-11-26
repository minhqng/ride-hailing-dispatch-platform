package dev.ridehailing.mobile.data.notification

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.api.NotificationApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.data.remote.client.NoOpRequestCredentialProvider
import dev.ridehailing.mobile.data.remote.client.RequestCredentialProvider
import dev.ridehailing.mobile.data.remote.dto.DeviceTokenRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import retrofit2.Response
import java.io.IOException

/**
 * HTTP [DeviceTokenRegistrar] built on the shared [HttpClientFactory] stack, so
 * correlation IDs and the Rider/Driver credential interceptor apply exactly as
 * for other :data endpoints. No Firebase types are referenced here.
 *
 * Retry is bounded to [MAX_ATTEMPTS] total attempts and only covers transport
 * failures and 5xx/408/429. 400/401/403/409 are terminal (auth and conflict
 * errors must never be amplified). The token is never logged or embedded in
 * error messages.
 */
class HttpDeviceTokenRegistrar(
    config: TransportConfig,
    credentials: RequestCredentialProvider = NoOpRequestCredentialProvider(),
    private val retryDelayMillis: Long = DEFAULT_RETRY_DELAY_MILLIS
) : DeviceTokenRegistrar {

    private val api: NotificationApiService = HttpClientFactory
        .createRetrofit(
            config,
            HttpClientFactory.createOkHttpClient(config, credentialProvider = credentials)
        )
        .create(NotificationApiService::class.java)

    override suspend fun register(installationId: String, token: String): Result<Unit> =
        executeWithRetry { api.register(installationId, DeviceTokenRequest(token)) }

    override suspend fun unregister(installationId: String): Result<Unit> =
        executeWithRetry { api.unregister(installationId) }

    private suspend fun executeWithRetry(call: suspend () -> Response<Unit>): Result<Unit> {
        var lastFailure: Exception? = null
        for (attempt in 1..MAX_ATTEMPTS) {
            val failure = try {
                val response = call()
                if (response.isSuccessful) return Result.success(Unit)
                response.errorBody()?.close()
                NotificationHttpException(response.code())
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: Exception) {
                exception
            }

            lastFailure = failure
            val retryable = failure is IOException ||
                (failure is NotificationHttpException && failure.isRetryable)
            if (!retryable || attempt == MAX_ATTEMPTS) {
                return Result.failure(failure)
            }
            delay(retryDelayMillis)
        }
        return Result.failure(
            lastFailure ?: IllegalStateException("Device token request executed no attempt.")
        )
    }

    private class NotificationHttpException(val statusCode: Int) :
        Exception("Device token request failed with HTTP $statusCode.") {
        val isRetryable: Boolean
            get() = statusCode >= 500 || statusCode == 408 || statusCode == 429
    }

    companion object {
        /** Two attempts total: the initial request plus exactly one retry. */
        const val MAX_ATTEMPTS = 2

        /** Short fixed backoff; the retry is a transient-connectivity repair, not a poll. */
        const val DEFAULT_RETRY_DELAY_MILLIS = 200L
    }
}
