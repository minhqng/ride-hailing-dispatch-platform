package dev.ridehailing.mobile

import android.app.Application
import dev.ridehailing.mobile.di.AppContainer

/**
 * Application entry point and composition root.
 *
 * Owns the lifecycle and provision of the application-scoped [AppContainer].
 * No domain or business rules live here.
 */
class RideHailingApp : Application() {

    lateinit var appContainer: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        appContainer = AppContainer()
    }
}
