package dev.ridehailing.mobile

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.os.Bundle
import com.google.firebase.messaging.FirebaseMessaging
import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.di.AppContainer
import dev.ridehailing.mobile.di.DefaultAppContainer
import java.util.concurrent.atomic.AtomicInteger

/**
 * Process-level Application class and composition root for `:app`.
 * Holds the top-level [AppContainer] for manual dependency wiring across modules.
 *
 * Also tracks whether any Activity is started. The Driver location foreground
 * service uses this to suspend its background offer polling while the app is
 * visible: Driver Home already owns foreground offer discovery, so the service
 * must not duplicate that work.
 */
class RideHailingApp : Application() {
    lateinit var container: AppContainer
        private set

    private val startedActivities = AtomicInteger(0)

    val isAppInForeground: Boolean
        get() = startedActivities.get() > 0

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities.incrementAndGet()
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivities.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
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
