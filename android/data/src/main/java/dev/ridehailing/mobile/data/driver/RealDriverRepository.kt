package dev.ridehailing.mobile.data.driver

import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.dto.GoOfflineRequestDto
import dev.ridehailing.mobile.data.remote.dto.GoOnlineRequestDto
import dev.ridehailing.mobile.data.remote.mapper.DriverStateMapper
import dev.ridehailing.mobile.data.remote.mapper.ErrorEnvelopeMapper
import dev.ridehailing.mobile.data.location.DriverLifecycleSessionStore
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Production implementation of [DriverRepository] connecting to the backend Driver
 * service (W05 DriverEndpoints.cs). Driver identity is never sent; the backend derives
 * it from auth context. Every failure carries [AppErrorException] so callers branch on
 * typed errors, never message text. No success is fabricated when the backend is
 * unavailable: transport failures surface as failures, never as fake OFFLINE/AVAILABLE.
 */
class RealDriverRepository(
    private val driverApiService: DriverApiService,
    private val driverLocationSource: DriverLocationSource? = null,
    private val lifecycleSessionStore: DriverLifecycleSessionStore? = null,
    private val deviceSessionId: String = UUID.randomUUID().toString(),
    private val messageIdFactory: () -> String = { UUID.randomUUID().toString() },
    private val clock: () -> Instant = Instant::now,
    private val fixTimeoutMs: Long = 10_000L
) : DriverRepository {

    // Fixture and legacy callers without the production session store retain
    // their existing in-process monotonic behavior. Production never relies
    // on this counter: it uses the durable store above.
    private val fallbackOfflineSequence = AtomicLong(0L)

    override suspend fun getDriverState(): Result<DriverState> {
        return try {
            val response = driverApiService.getDriverState()
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null) {
                    Result.success(DriverStateMapper.toDomain(body))
                } else {
                    Result.failure(IllegalStateException("Empty Driver state response"))
                }
            } else {
                Result.failure(mappedError(response.code(), response.errorBody()?.string(), isMutating = false))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(AppErrorException(ErrorEnvelopeMapper.mapNetworkException(e, isMutating = false), e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun goOnline(): Result<DriverState> {
        // GoOnline authorizes OFFLINE → AVAILABLE against a real device fix
        // (D-W05-01). The first emission of the location source is consumed
        // with a bounded timeout; coordinates are never invented here. When
        // no fix is available the command is not issued and the failure is
        // reported honestly rather than fabricated.
        val source = driverLocationSource
            ?: return Result.failure(IllegalStateException("No location source is bound; cannot authorize GoOnline."))
        val bind = bindLifecycleSessionFromAuthority()
        if (bind is LifecycleBind.Failed) return Result.failure(bind.error)
        val boundGeneration = (bind as? LifecycleBind.Bound)?.generation
        val fix = try {
            withTimeoutOrNull(fixTimeoutMs) { source.updates().firstOrNull() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        } ?: return Result.failure(
            IllegalStateException("No location fix is available; cannot authorize GoOnline.")
        )
        // The fix is consumed under the generation bound at command start. An
        // account switch or logout in between advances the durable generation
        // (D-W09-05); this callback then goes stale and must not issue the
        // other account's first GoOnline.
        bind.freshGeneration(boundGeneration)?.let { return Result.failure(it) }
        return goOnline(
            deviceSessionId = fix.deviceSessionId,
            latitude = fix.latitude,
            longitude = fix.longitude,
            capturedAt = Instant.ofEpochMilli(fix.capturedAt),
            sequenceNo = fix.sequenceNo,
            accuracyMeters = fix.accuracyMeters?.toDouble()
        )
    }

    /**
     * GoOnline authorized by an explicit fresh location fix (D-W05-01).
     * The fix is the caller's latest tracked sample; coordinates are never invented here.
     * Session and sequence travel together from the same location flow (F-14):
     * mixing the repo session with a foreign flow sequence would regress
     * freshness ordering after offline. Callers pass the fix session verbatim.
     */
    suspend fun goOnline(
        latitude: Double,
        longitude: Double,
        capturedAt: Instant,
        sequenceNo: Long,
        accuracyMeters: Double? = null,
        deviceSessionId: String = this.deviceSessionId
    ): Result<DriverState> {
        return try {
            val response = driverApiService.goOnline(
                GoOnlineRequestDto(
                    deviceSessionId = deviceSessionId,
                    sequenceNo = sequenceNo,
                    messageId = messageIdFactory(),
                    lat = latitude,
                    lon = longitude,
                    capturedAt = capturedAt.toString(),
                    accuracyMeters = accuracyMeters
                )
            )
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null) {
                    Result.success(DriverStateMapper.toDomain(body))
                } else {
                    Result.failure(IllegalStateException("Empty Driver state response"))
                }
            } else {
                Result.failure(mappedError(response.code(), response.errorBody()?.string(), isMutating = true))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(AppErrorException(ErrorEnvelopeMapper.mapNetworkException(e, isMutating = true), e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun goOffline(): Result<DriverState> {
        return try {
            val bind = bindLifecycleSessionFromAuthority()
            if (bind is LifecycleBind.Failed) return Result.failure(bind.error)
            val boundGeneration = (bind as? LifecycleBind.Bound)?.generation
            val pending = lifecycleSessionStore
                ?.pendingOfflineCommand(messageIdFactory, expectedGeneration = boundGeneration)
            // Re-verify after allocation: an account switch or logout that
            // advanced the durable generation must not let this stale
            // callback carry the minted identity to the backend (D-W09-05).
            // An invalidated lifecycle has no snapshot at all and aborts too.
            if (pending != null) {
                val snapshot = lifecycleSessionStore.snapshot()
                if (snapshot == null || snapshot.generation != boundGeneration) {
                    return Result.failure(
                        IllegalStateException(
                            "Driver lifecycle generation changed before GoOffline was sent; refetch authority before retrying."
                        )
                    )
                }
            }
            val response = driverApiService.goOffline(
                GoOfflineRequestDto(
                    deviceSessionId = pending?.sessionId ?: deviceSessionId,
                    sequenceNo = pending?.sequenceNo ?: fallbackOfflineSequence.getAndIncrement(),
                    messageId = pending?.messageId ?: messageIdFactory()
                )
            )
            if (response.isSuccessful) {
                // Confirm only while the lifecycle generation that minted the
                // pending command is still current; a switched account leaves
                // the old pending command inert instead of confirming it.
                if (pending != null) {
                    lifecycleSessionStore.snapshot()?.let { snapshot ->
                        if (snapshot.generation == boundGeneration) {
                            lifecycleSessionStore.confirmOfflineCommand(pending)
                        }
                    }
                }
                val body = response.body()
                if (body != null) {
                    Result.success(DriverStateMapper.toDomain(body))
                } else {
                    Result.failure(IllegalStateException("Empty Driver state response"))
                }
            } else {
                Result.failure(mappedError(response.code(), response.errorBody()?.string(), isMutating = true))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(AppErrorException(ErrorEnvelopeMapper.mapNetworkException(e, isMutating = true), e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Binds local recovery metadata only after the server has authenticated
     * the Driver identity. The returned binding carries the durable
     * lifecycle generation the command runs under (D-W09-05). Legacy callers
     * without a production session store keep their previous behavior.
     */
    private suspend fun bindLifecycleSessionFromAuthority(): LifecycleBind {
        val store = lifecycleSessionStore ?: return LifecycleBind.Legacy
        return try {
            val response = driverApiService.getDriverState()
            if (!response.isSuccessful || response.body() == null) {
                LifecycleBind.Failed(
                    mappedError(response.code(), response.errorBody()?.string(), isMutating = false)
                )
            } else {
                LifecycleBind.Bound(store.bindAuthenticatedDriver(response.body()!!.driverId))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            LifecycleBind.Failed(AppErrorException(ErrorEnvelopeMapper.mapNetworkException(e, isMutating = false), e))
        } catch (e: Exception) {
            LifecycleBind.Failed(e)
        }
    }

    /** Returns a failure when the durable generation advanced past [boundGeneration]. */
    private suspend fun LifecycleBind.freshGeneration(boundGeneration: Long?): Throwable? {
        val store = lifecycleSessionStore
        if (store == null || boundGeneration == null) return null
        return if (store.currentGeneration() != boundGeneration) {
            IllegalStateException(
                "Driver lifecycle generation changed before the command was sent; refetch authority before retrying."
            )
        } else {
            null
        }
    }

    /** Sealed outcome of the per-command authority bind (docs/01 §4.2 ordering). */
    private sealed interface LifecycleBind {
        /** No durable session store: fixture/legacy seam retains old behavior. */
        object Legacy : LifecycleBind

        /** Bound and carrying the durable generation this command is fenced by. */
        data class Bound(val generation: Long) : LifecycleBind

        /** Authority fetch failed; the command is not issued. */
        data class Failed(val error: Throwable) : LifecycleBind
    }

    private fun mappedError(statusCode: Int, rawBody: String?, isMutating: Boolean): AppErrorException {
        val appError = ErrorEnvelopeMapper.mapHttpError(
            statusCode = statusCode,
            rawBody = rawBody,
            isMutating = isMutating
        )
        return AppErrorException(appError)
    }
}
