package dev.ridehailing.mobile.debug

import android.app.Activity
import android.app.ForegroundServiceStartNotAllowedException
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import dev.ridehailing.mobile.service.LocationForegroundService

/**
 * Debug-only probe for OS background-start enforcement. Launched via adb (never
 * under instrumentation, whose process state is exempt), backgrounded, then it
 * invokes the unchanged production service start once and records the OS answer.
 */
class BackgroundFgsProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.i(TAG, "launched pid=${Process.myPid()}")
        Handler(Looper.getMainLooper()).postDelayed({
            val outcome = try {
                LocationForegroundService.start(this, "background-fgs-probe")
                "none started=${LocationForegroundService.isServiceRunning.value}"
            } catch (error: Exception) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && error is ForegroundServiceStartNotAllowedException) {
                    error::class.java.simpleName
                } else {
                    "other:" + error::class.java.simpleName
                }
            }
            Log.i(TAG, "osRejection=$outcome pid=${Process.myPid()}")
        }, 15_000)
    }

    private companion object {
        const val TAG = "BackgroundFgsProof"
    }
}
