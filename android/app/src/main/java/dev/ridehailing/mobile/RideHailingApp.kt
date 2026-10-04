package dev.ridehailing.mobile

import android.app.Application
import dev.ridehailing.mobile.di.AppContainer
import dev.ridehailing.mobile.di.DefaultAppContainer

/**
 * Process-level Application class and composition root for `:app`.
 * Holds the top-level [AppContainer] for manual dependency wiring across modules.
 */
class RideHailingApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = DefaultAppContainer(this)
    }
}
