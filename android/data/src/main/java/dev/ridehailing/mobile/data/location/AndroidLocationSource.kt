package dev.ridehailing.mobile.data.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import dev.ridehailing.mobile.domain.location.LocationSample
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Snapshot of a platform last-known fix. Kept free of [Location] so local JVM
 * tests can exercise freshness/selection without a device harness.
 */
data class LastKnownLocationFix(
    val latitude: Double,
    val longitude: Double,
    val capturedAtMillis: Long,
    val accuracyMeters: Float? = null
)

/**
 * Concrete Android adapter implementing [DriverLocationSource] (D-W04-04).
 *
 * Rules:
 * - Uses single platform [LocationManager] stack; zero Google Play Services dependency.
 * - Inspects granted permissions and enabled providers with deterministic fallback:
 *   - Fine permission granted: prefers GPS -> Network -> Passive.
 *   - Coarse-only permission granted: prefers Network -> Passive (never selects GPS).
 *   - No location permission granted: returns no provider / closes flow deterministically.
 * - Before subscribing to updates, reads the freshest usable `getLastKnownLocation`
 *   among GPS/Network/Passive and emits it immediately. A cold GPS start therefore
 *   cannot make the single-update GoOnline request time out while a usable network
 *   fix already exists. Last-known fixes older than [lastKnownMaxAgeMillis] are
 *   rejected, preserving the server's stale-fix gate.
 * - Registers a **time-driven** platform update request: the capture config
 *   carries no displacement gate, because `requestLocationUpdates` suppresses a
 *   stationary device entirely when a minimum distance is set and a parked
 *   online Driver would then silently age out of the matching freshness window.
 * - Stable [deviceSessionId] generated per active tracking session flow.
 * - Monotonic [sequenceNo] incremented per valid location sample.
 * - Validates coordinate ranges before emission.
 * - Handles missing permissions and exceptions gracefully without crashing.
 * - A fix that cannot be turned into a sample is never dropped silently: the
 *   reason is reported through [onSampleRejected] (WARN in production).
 */
class AndroidLocationSource(
    private val context: Context,
    private val lifecycleSessionStore: DriverLifecycleSessionStore? = null,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val timeProvider: () -> Long = { System.currentTimeMillis() },
    private val hasPermission: (permission: String) -> Boolean = { permission ->
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    },
    private val locationManagerProvider: () -> LocationManager? = {
        context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    },
    private val enabledProvidersProvider: (LocationManager) -> List<String> = { manager ->
        try {
            manager.getProviders(true)
        } catch (_: Exception) {
            emptyList()
        }
    },
    /**
     * Maximum age of a last-known fix that may be accepted as an initial
     * emission. The Driver backend rejects GoOnline fixes older than two
     * minutes; stay inside that window so a last-known fallback can never be
     * the reason a server-side stale-fix rejection is triggered.
     */
    private val lastKnownMaxAgeMillis: Long = DEFAULT_LAST_KNOWN_MAX_AGE_MILLIS,
    private val lastKnownFixReader: (locationManager: LocationManager, provider: String) -> LastKnownLocationFix? =
        { manager, provider -> readPlatformLastKnownFix(manager, provider) },
    private val locationUpdateRegistrar: (
        locationManager: LocationManager,
        provider: String,
        config: LocationCaptureConfig,
        listener: LocationListener
    ) -> Unit = ::defaultRegisterUpdates,
    private val locationUpdateRemover: (
        locationManager: LocationManager,
        listener: LocationListener
    ) -> Unit = { manager, listener ->
        manager.removeUpdates(listener)
    },
    /**
     * Diagnosability seam: called with an exact, self-describing reason whenever
     * capture does not start, stops, or a genuine platform fix cannot become a
     * [LocationSample]. Distinct causes must never collapse into one generic
     * message: a silent capture path is what made the dispatch failure
     * unattributable from a non-debuggable build.
     *
     * Capture correctness must never depend on logging, so the production
     * default swallows its own failure; the value is that the reason is
     * reported at all.
     */
    private val onCaptureDiagnostic: (reason: String) -> Unit = { reason ->
        runCatching { Log.w(TAG, reason) }
    }
) : DriverLocationSource {

    companion object {
        /**
         * 110 seconds leaves margin under the Driver backend's two-minute
         * GoOnline fix-age policy plus request latency.
         */
        const val DEFAULT_LAST_KNOWN_MAX_AGE_MILLIS: Long = 110_000L

        private const val FUTURE_SKEW_TOLERANCE_MILLIS: Long = 60_000L

        private const val TAG = "DriverLocation"

        @SuppressLint("MissingPermission")
        private fun readPlatformLastKnownFix(
            manager: LocationManager,
            provider: String
        ): LastKnownLocationFix? {
            val location: Location = try {
                manager.getLastKnownLocation(provider)
            } catch (_: SecurityException) {
                return null
            } catch (_: Exception) {
                return null
            } ?: return null
            val accuracy = if (location.hasAccuracy() && location.accuracy >= 0f &&
                location.accuracy.isFinite()
            ) {
                location.accuracy
            } else {
                null
            }
            return LastKnownLocationFix(
                latitude = location.latitude,
                longitude = location.longitude,
                capturedAtMillis = location.time,
                accuracyMeters = accuracy
            )
        }

        @SuppressLint("MissingPermission")
        private fun defaultRegisterUpdates(
            manager: LocationManager,
            provider: String,
            config: LocationCaptureConfig,
            listener: LocationListener
        ) {
            val looper = Looper.getMainLooper() ?: Looper.myLooper()
            // Time-driven request: no displacement gate, so a stationary
            // online Driver keeps producing genuinely new fixes.
            manager.requestLocationUpdates(
                provider,
                config.intervalMillis,
                config.minDistanceMeters,
                listener,
                looper
            )
        }
    }

    @SuppressLint("MissingPermission")
    override fun updates(config: LocationCaptureConfig): Flow<LocationSample> = callbackFlow {
        val locationManager = locationManagerProvider()
        if (locationManager == null) {
            onCaptureDiagnostic(
                "Location capture not started: LocationManager is unavailable on this device."
            )
            close()
            return@callbackFlow
        }

        val hasFine = hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
        val hasCoarse = hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)

        if (!hasFine && !hasCoarse) {
            onCaptureDiagnostic(
                "Location capture not started: no location permission granted " +
                    "(ACCESS_FINE_LOCATION=false, ACCESS_COARSE_LOCATION=false)."
            )
            close()
            return@callbackFlow
        }

        val enabledProviders = enabledProvidersProvider(locationManager)

        val provider = selectBestProvider(
            enabledProviders = enabledProviders,
            hasFineLocation = hasFine,
            hasCoarseLocation = hasCoarse
        )

        if (provider != null) {
            // The collector pins the durable lifecycle generation observed at
            // start (D-W09-05): after a logout, account switch or a session
            // recovery that adopts a newer grant, the store's generation
            // advances, so this collector's subsequent callbacks can no longer
            // mint identities and a RESTARTED collector for the current grant
            // is required (DriverTrackingCoordinator.restartTracking). The
            // fence is deliberate and is never weakened here. Legacy
            // store-less adapters mint local identities as before.
            val startGeneration = if (lifecycleSessionStore != null) {
                try {
                    lifecycleSessionStore.currentGeneration()
                } catch (e: Exception) {
                    onCaptureDiagnostic(
                        "Location capture not started: the Driver lifecycle generation could not be read " +
                            "(${e.message})."
                    )
                    close()
                    return@callbackFlow
                }
            } else {
                null
            }

            val sampleFactory = PinnedSampleFactory(
                lifecycleSessionStore = lifecycleSessionStore,
                fallbackSessionId = idGenerator(),
                startGeneration = startGeneration,
                idGenerator = idGenerator,
                onSampleRejected = onCaptureDiagnostic
            )

            // Collector-start evidence. Without this a running-but-silent
            // collector is indistinguishable from one that never subscribed,
            // which is exactly how the dispatch failure stayed unattributable
            // from a non-debuggable build.
            val startGrant = try {
                lifecycleSessionStore?.snapshot()
            } catch (_: Exception) {
                null
            }
            onCaptureDiagnostic(
                "Location capture started: provider=$provider, " +
                    "intervalMs=${config.intervalMillis}, minDistanceM=${config.minDistanceMeters}, " +
                    "startGeneration=${startGeneration ?: "unpinned"}, " +
                    "grantEpoch=${startGrant?.epoch ?: "none"}, " +
                    "grantSession=${startGrant?.sessionId ?: "none"}."
            )

            // Seed the collector with the freshest usable platform fix BEFORE
            // subscribing. This is what keeps the GoOnline single-update
            // request from timing out on a cold GPS start and what lets Driver
            // Home draw real map tiles immediately. The fix is still requested
            // below, so a more accurate fresh update replaces this seed.
            val lastKnownFix = freshestUsableLastKnownFix(
                locationManager = locationManager,
                hasFineLocation = hasFine,
                hasCoarseLocation = hasCoarse
            )
            if (lastKnownFix != null) {
                sampleFactory.create(
                    latitude = lastKnownFix.latitude,
                    longitude = lastKnownFix.longitude,
                    capturedAt = lastKnownFix.capturedAtMillis,
                    accuracy = lastKnownFix.accuracyMeters
                )?.let { seed ->
                    val sent = trySend(seed)
                    if (sent.isFailure) {
                        onCaptureDiagnostic(
                            "Location seed fix was not delivered to the collector " +
                                "(${sent.exceptionOrNull()?.message ?: "channel closed"}). " +
                                "Capture is registered but nothing is consuming it."
                        )
                    }
                }
            }

            // Both providers deliver on the main looper. Ignore old or duplicate
            // callbacks before allocating another durable sequence number.
            var newestCapture = lastKnownFix?.capturedAtMillis ?: 0L
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    // Reported before any validation or emission so the log
                    // distinguishes "the platform never called us" from "we
                    // received a fix and could not turn it into a sample".
                    onCaptureDiagnostic(
                        "Location fix received: provider=${location.provider ?: provider}, " +
                            "ageMs=${(timeProvider() - location.time).coerceAtLeast(0L)}, " +
                            "accuracyM=${if (location.hasAccuracy()) location.accuracy else null}."
                    )
                    val lat = location.latitude
                    val lon = location.longitude
                    // Validate coordinate bounds before creating domain model
                    if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || lat.isNaN() || lon.isNaN()) {
                        return
                    }

                    // A genuine platform capture timestamp is the only value
                    // that may ever travel as capturedAt: matching measures
                    // freshness from it, so a rewritten or substituted time
                    // would fabricate eligibility.
                    val capturedAt = location.time
                    if (capturedAt <= newestCapture || capturedAt > timeProvider() + FUTURE_SKEW_TOLERANCE_MILLIS) return
                    newestCapture = capturedAt
                    val accuracy = if (location.hasAccuracy() && location.accuracy >= 0f) {
                        location.accuracy
                    } else {
                        null
                    }

                    launch {
                        sampleFactory.create(lat, lon, capturedAt, accuracy)?.let { sample ->
                            // A minted sample that the channel refuses is otherwise
                            // dropped with no trace: the one failure mode the
                            // surrounding diagnostics cannot observe on their own.
                            val sent = trySend(sample)
                            if (sent.isFailure) {
                                onCaptureDiagnostic(
                                    "Location fix was minted but not delivered to the collector " +
                                        "(${sent.exceptionOrNull()?.message ?: "channel closed"})."
                                )
                            }
                        }
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) = Unit
            }

            // GPS can remain enabled indoors without producing a single fix.
            // Keep the network provider active too, sharing the same listener,
            // session and cleanup. One provider failing must not disable the other.
            val providers = if (provider == LocationManager.GPS_PROVIDER &&
                LocationManager.NETWORK_PROVIDER in enabledProviders
            ) listOf(LocationManager.NETWORK_PROVIDER, provider) else listOf(provider)
            var registered = false
            var lastFailure: String? = null
            for (candidate in providers) {
                try {
                    locationUpdateRegistrar(locationManager, candidate, config, listener)
                    registered = true
                } catch (e: Exception) {
                    lastFailure = e.javaClass.simpleName
                    onCaptureDiagnostic("Location update request failed for $candidate ($lastFailure).")
                }
            }
            if (!registered) {
                onCaptureDiagnostic("Location capture stopped: no update request succeeded ($lastFailure).")
                close()
                return@callbackFlow
            }

            awaitClose {
                onCaptureDiagnostic(
                    "Location capture flow closed: unregistering platform updates for provider=$provider."
                )
                try {
                    locationUpdateRemover(locationManager, listener)
                } catch (_: Exception) {
                    // Safe cleanup
                }
            }
        } else {
            if (enabledProviders.isEmpty()) {
                onCaptureDiagnostic(
                    "Location capture not started: no enabled location provider on this device " +
                        "(GPS/NETWORK/PASSIVE all disabled). The device location switch is off."
                )
            } else {
                onCaptureDiagnostic(
                    "Location capture not started: no enabled provider is compatible with the granted " +
                        "permission (enabled=$enabledProviders, fine=$hasFine, coarse=$hasCoarse)."
                )
            }
            close()
            return@callbackFlow
        }
    }

    /**
     * Freshest last-known fix within [lastKnownMaxAgeMillis]. A stale
     * last-known fix is intentionally NOT emitted: GoOnline must still fail
     * honestly rather than send a fix the Driver backend will reject.
     */
    private fun freshestUsableLastKnownFix(
        locationManager: LocationManager,
        hasFineLocation: Boolean,
        hasCoarseLocation: Boolean
    ): LastKnownLocationFix? {
        val now = timeProvider()
        return lastKnownProviders(hasFineLocation, hasCoarseLocation)
            .mapNotNull { candidateProvider ->
                try {
                    lastKnownFixReader(locationManager, candidateProvider)
                } catch (_: SecurityException) {
                    null
                } catch (_: Exception) {
                    null
                }
            }
            .filter { it.isUsable(now) }
            .maxByOrNull { it.capturedAtMillis }
    }

    internal fun lastKnownProviders(
        hasFineLocation: Boolean,
        hasCoarseLocation: Boolean
    ): List<String> {
        if (!hasFineLocation && !hasCoarseLocation) return emptyList()
        val providers = mutableListOf<String>()
        // GPS last-known is fine-location data. Coarse-only must never select it.
        if (hasFineLocation) providers += LocationManager.GPS_PROVIDER
        providers += LocationManager.NETWORK_PROVIDER
        providers += LocationManager.PASSIVE_PROVIDER
        return providers
    }

    private fun LastKnownLocationFix.isUsable(nowMillis: Long): Boolean {
        if (!latitude.isFinite() || !longitude.isFinite()) return false
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return false
        if (capturedAtMillis <= 0L) return false
        accuracyMeters?.let { accuracy ->
            if (!accuracy.isFinite() || accuracy < 0f) return false
        }
        val age = nowMillis - capturedAtMillis
        // A small future timestamp can be clock skew; a wild one is unusable.
        if (age < -FUTURE_SKEW_TOLERANCE_MILLIS) return false
        return age <= lastKnownMaxAgeMillis
    }

    internal fun selectBestProvider(
        enabledProviders: List<String>,
        hasFineLocation: Boolean,
        hasCoarseLocation: Boolean
    ): String? {
        if (!hasFineLocation && !hasCoarseLocation) {
            return null
        }
        return when {
            hasFineLocation && enabledProviders.contains(LocationManager.GPS_PROVIDER) -> {
                LocationManager.GPS_PROVIDER
            }
            enabledProviders.contains(LocationManager.NETWORK_PROVIDER) -> {
                LocationManager.NETWORK_PROVIDER
            }
            enabledProviders.contains(LocationManager.PASSIVE_PROVIDER) -> {
                LocationManager.PASSIVE_PROVIDER
            }
            hasFineLocation && enabledProviders.isNotEmpty() -> {
                enabledProviders.first()
            }
            else -> null
        }
    }
}

/**
 * Mints one [LocationSample] per genuinely delivered platform fix, under the
 * lifecycle generation the collector pinned when it started.
 *
 * The store serializes identity allocation across the initial GoOnline
 * collector, restarted tracking collectors and GoOffline. A superseded
 * generation (invalidated scope, logout, account switch, or a session recovery
 * that adopted a newer grant) fails the allocation, so the fix is skipped
 * rather than appearing under another principal's session. That skip is
 * reported through [onSampleRejected]: silently vanishing fixes are how a dead
 * collector behind a healthy-looking `TrackingState.Running` went unnoticed.
 *
 * Legacy store-less adapters keep minting local identities as before.
 */
internal class PinnedSampleFactory(
    private val lifecycleSessionStore: DriverLifecycleSessionStore?,
    private val fallbackSessionId: String,
    private val startGeneration: Long?,
    private val idGenerator: () -> String,
    private val onSampleRejected: (reason: String) -> Unit
) {
    private var sequenceNo = 0L

    suspend fun create(
        latitude: Double,
        longitude: Double,
        capturedAt: Long,
        accuracy: Float?
    ): LocationSample? {
        val identity = try {
            lifecycleSessionStore?.nextCommandIdentity(expectedGeneration = startGeneration)
                ?: DriverLifecycleSessionStore.CommandIdentity(fallbackSessionId, sequenceNo++)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            onSampleRejected("Location fix dropped: ${diagnoseIdentityRejection(e)}")
            return null
        }
        return try {
            LocationSample(
                messageId = idGenerator(),
                deviceSessionId = identity.sessionId,
                sequenceNo = identity.sequenceNo,
                latitude = latitude,
                longitude = longitude,
                capturedAt = capturedAt,
                accuracyMeters = accuracy,
                sessionEpoch = identity.epoch
            )
        } catch (e: IllegalArgumentException) {
            onSampleRejected("Location fix rejected as invalid: ${e.message}")
            null
        }
    }

    /**
     * Names the precondition that refused identity allocation.
     *
     * `nextCommandIdentity` has four independent guards — the lifecycle
     * generation fence, the bound grant, an unresolved recovery request and a
     * retired epoch — and they are fixed by completely different actions. A
     * single generic "drop" message made them indistinguishable on a
     * non-debuggable build, so each probe below is answered with its own
     * sentence. Every probe is best-effort: a diagnostic must never throw on
     * the capture path or mask the original failure.
     */
    private suspend fun diagnoseIdentityRejection(fallback: Exception): String {
        val store = lifecycleSessionStore
            ?: return "identity allocation failed (${fallback.message})."
        val currentGeneration = runCatching { store.currentGeneration() }.getOrNull()
            ?: return "identity allocation failed: the Driver lifecycle generation could not be read " +
                "(${fallback.message})."
        if (startGeneration != null && currentGeneration != startGeneration) {
            return "the Driver lifecycle generation fence refused it: this collector pinned generation " +
                "$startGeneration and the store is at $currentGeneration. Capture must be restarted " +
                "(session recovery adopted a newer grant, or the Driver identity changed)."
        }
        val snapshot = runCatching { store.snapshot() }.getOrNull()
            ?: return "the Driver session grant is missing or not adopted (no epoch/session). " +
                "Run Driver session recovery."
        val pending = runCatching { store.pendingRecoveryOrNull(currentGeneration) }.getOrNull()
        if (pending != null) {
            return "a Driver session recovery request is unresolved (requestId=${pending.requestId}). " +
                "Identity allocation refuses until that operation resolves."
        }
        val retired = runCatching { store.retiredSessionEpochs() }.getOrNull() ?: emptySet()
        if (snapshot.epoch in retired) {
            return "the Driver grant epoch ${snapshot.epoch} is retired (retired=$retired). " +
                "Run Driver session recovery."
        }
        return "the Driver grant failed its authorization preconditions " +
            "(generation=$currentGeneration, epoch=${snapshot.epoch}, session=${snapshot.sessionId}, " +
            "driver=${snapshot.driverId}): ${fallback.message}"
    }
}
