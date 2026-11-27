package dev.ridehailing.mobile.data.auth.development

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.location.DriverLifecycleSessionStore
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.data.remote.client.RequestCredentialProvider
import dev.ridehailing.mobile.domain.auth.AuthRepository

/**
 * Composition helper for the Development-only identity demo.
 *
 * This factory is deliberately separate from DataModule so the production
 * fail-closed graph is unchanged until the parent explicitly opts in. It
 * refuses non-debug transport, and the same [DevelopmentSessionStore] instance
 * is shared by the auth repository and the credential provider.
 */
object DevelopmentIdentityDemo {

    fun create(
        transportConfig: TransportConfig,
        identityBaseUrl: String,
        demoPassword: String,
        sessionStore: DevelopmentSessionStore = InMemoryDevelopmentSessionStore(),
        lifecycleSessionStore: DriverLifecycleSessionStore? = null,
        lifecycleInvalidation: (suspend () -> Unit)? = null,
        localStateCleanup: (suspend () -> Unit)? = null
    ): DevelopmentIdentityDemoWiring {
        require(transportConfig.isDebug) {
            "The Development identity demo is only available with debug transport."
        }
        require(identityBaseUrl.startsWith("http://") || identityBaseUrl.startsWith("https://")) {
            "identityBaseUrl must be an absolute HTTP(S) URL."
        }
        val normalizedBaseUrl = identityBaseUrl.trimEnd('/') + "/"
        val identityConfig = transportConfig.copy(gatewayBaseUrl = normalizedBaseUrl)

        val credentialProvider = DevelopmentRequestCredentialProvider(sessionStore, lifecycleSessionStore)
        val client = HttpClientFactory.createOkHttpClient(
            identityConfig,
            credentialProvider = credentialProvider
        )
        val api = HttpClientFactory.createRetrofit(identityConfig, client)
            .create(DevelopmentIdentityApi::class.java)

        return DevelopmentIdentityDemoWiring(
            authRepository = DevelopmentAuthRepository(
                api = api,
                sessionStore = sessionStore,
                demoPassword = demoPassword,
                lifecycleInvalidation = lifecycleInvalidation,
                localStateCleanup = localStateCleanup
            ),
            credentialProvider = credentialProvider,
            sessionStore = sessionStore
        )
    }
}

class DevelopmentIdentityDemoWiring(
    val authRepository: AuthRepository,
    val credentialProvider: RequestCredentialProvider,
    val sessionStore: DevelopmentSessionStore
)
