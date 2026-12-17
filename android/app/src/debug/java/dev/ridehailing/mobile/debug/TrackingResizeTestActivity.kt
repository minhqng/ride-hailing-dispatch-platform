package dev.ridehailing.mobile.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.SideEffect
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import dev.ridehailing.mobile.di.AppContainer
import dev.ridehailing.mobile.domain.driver.*
import dev.ridehailing.mobile.domain.location.*
import dev.ridehailing.mobile.navigation.RideHailingNavHost
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.navigation.DriverGraph
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingSession
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow

/** Debug-only composition of the unchanged app NavHost and real foreground service bridge. */
class TrackingResizeTestActivity : ComponentActivity() {
    lateinit var navController: NavHostController
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val fixture = checkNotNull(TrackingResizeFixtures.current)
        fixture.activityCreations.incrementAndGet()
        setContent {
            RideHailingTheme {
                val nav = rememberNavController()
                SideEffect { navController = nav }
                RideHailingNavHost(navController = nav, startDestination = DriverGraph, appContainer = fixture.container)
            }
        }
    }
}

/** Isolates the platform lifecycle check from live dispatch and physical location telemetry. */
class TrackingResizeFixture(base: AppContainer, sessionGrants: DriverSessionGrants? = null) {
    val activityCreations = AtomicInteger()
    val collectors = AtomicInteger()
    val mutations = AtomicInteger()
    val source = object : DriverLocationSource {
        override fun updates(config: LocationCaptureConfig) = flow<LocationSample> {
            collectors.incrementAndGet()
            awaitCancellation()
        }
    }
    val uploader = object : DriverLocationUploader {
        override val uploadState = MutableStateFlow<LocationUploadState>(LocationUploadState.Unavailable())
        override fun enqueueSample(sample: LocationSample) = false
        override fun clearSamples() = Unit
    }
    val grants = sessionGrants ?: object : DriverSessionGrants {
        override suspend fun persistedSessionEpoch() = 1L
        override suspend fun retiredSessionEpochs() = emptySet<Long>()
    }
    val trackingSession = DriverTrackingSession(source, uploader, grants)
    val driver = object : DriverRepository {
        override suspend fun getDriverState() = Result.success(
            DriverState("platform-driver", DriverStatus.ON_TRIP, 7, "platform-trip", "platform-reservation", 1)
        )
        override suspend fun goOnline(): Result<DriverState> {
            mutations.incrementAndGet()
            error("Window changes must not go online")
        }
        override suspend fun goOffline(): Result<DriverState> {
            mutations.incrementAndGet()
            error("Window changes must not go offline")
        }
        override suspend fun recoverSession(): Result<DriverState> {
            mutations.incrementAndGet()
            error("Window changes must not take over a session")
        }
    }
    val container = object : AppContainer by base {
        override val driverRepository = driver
        override val driverLocationSource = source
        override val driverLocationUploader = uploader
        override val driverSessionGrants = grants
        override val driverTrackingSession = trackingSession
    }
}

object TrackingResizeFixtures { @Volatile var current: TrackingResizeFixture? = null }
