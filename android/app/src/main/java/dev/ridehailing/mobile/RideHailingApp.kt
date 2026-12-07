package dev.ridehailing.mobile

import android.app.Application
import android.content.pm.ApplicationInfo
import com.google.firebase.messaging.FirebaseMessaging
import dev.ridehailing.mobile.data.config.TransportConfig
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
        val isDebug = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        container = DefaultAppContainer(
            context = this,
            transportConfig = TransportConfig(
                gatewayBaseUrl = BuildConfig.GATEWAY_BASE_URL,
                isDebug = isDebug
            )
        )
        if (isDebug) {
            // Local QA topic: lets a Firebase Console/FCM v1 smoke test reach
            // the debug app without extracting a device token. Guarded like
            // FirebasePushTokenSource: the google-services plugin (and thus
            // FirebaseApp) is only initialized when the untracked
            // google-services.json exists; without it the subscribe would
            // crash Application.onCreate and take every debug launch and
            // instrumented-test process down with it.
            runCatching { FirebaseMessaging.getInstance().subscribeToTopic("toi-demo") }
        }
    }
}
