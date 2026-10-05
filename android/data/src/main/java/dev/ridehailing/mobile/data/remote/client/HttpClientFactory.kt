package dev.ridehailing.mobile.data.remote.client

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.interceptor.CorrelationInterceptor
import dev.ridehailing.mobile.data.remote.interceptor.CredentialInterceptor
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit

/**
 * Factory for creating configured [OkHttpClient] and [Retrofit] instances (D-W03-01).
 *
 * Rules:
 * - Bounded timeouts configured explicitly from [TransportConfig].
 * - Sensitive headers (Authorization, Cookie) are strictly redacted from logs (docs/05D §7.2, §22).
 * - Release builds do not emit verbose body logs.
 * - Injects [CorrelationInterceptor] and [CredentialInterceptor].
 */
object HttpClientFactory {

    val defaultJson: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    fun createOkHttpClient(
        config: TransportConfig,
        correlationIdProvider: CorrelationIdProvider = DefaultCorrelationIdProvider(),
        credentialProvider: RequestCredentialProvider = NoOpRequestCredentialProvider()
    ): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(config.connectTimeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(config.readTimeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(config.writeTimeoutSeconds, TimeUnit.SECONDS)
            .addInterceptor(CorrelationInterceptor(correlationIdProvider))
            .addInterceptor(CredentialInterceptor(credentialProvider))

        if (config.isDebug) {
            val loggingInterceptor = HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.HEADERS
                redactHeader("Authorization")
                redactHeader("Cookie")
                redactHeader("Set-Cookie")
                // A-W04: the CreateRide logical-submit identity must never appear in
                // logs even at debug level; it is opaque and single-purpose.
                redactHeader("Idempotency-Key")
            }
            builder.addInterceptor(loggingInterceptor)
        }

        return builder.build()
    }

    fun createRetrofit(
        config: TransportConfig,
        okHttpClient: OkHttpClient,
        json: Json = defaultJson
    ): Retrofit {
        val contentType = "application/json".toMediaType()
        return Retrofit.Builder()
            .baseUrl(config.gatewayBaseUrl)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory(contentType))
            .build()
    }
}
