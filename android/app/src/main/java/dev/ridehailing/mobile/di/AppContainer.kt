package dev.ridehailing.mobile.di

import dev.ridehailing.mobile.data.auth.DefaultSessionProvider
import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.domain.auth.SessionProvider

/**
 * Application composition container for `:app` (docs/02 §2.3).
 * Provides explicit composition root wiring for dependencies without service locator drift (REV-D-02).
 */
interface AppContainer {
    val sessionProvider: SessionProvider
    val transportConfig: TransportConfig
}

/**
 * Default implementation of [AppContainer] instantiated at application startup.
 */
class DefaultAppContainer : AppContainer {
    override val sessionProvider: SessionProvider = DefaultSessionProvider()
    override val transportConfig: TransportConfig = TransportConfig()
}
