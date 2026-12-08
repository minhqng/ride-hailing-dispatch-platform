package dev.ridehailing.mobile.data.driver

import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.dto.GoOfflineRequestDto
import dev.ridehailing.mobile.data.remote.dto.GoOnlineRequestDto
import dev.ridehailing.mobile.data.remote.dto.SessionRecoveryRequestDto
import dev.ridehailing.mobile.data.remote.dto.SessionGrantDto
import dev.ridehailing.mobile.data.remote.mapper.DriverProfileMapper
import dev.ridehailing.mobile.data.remote.mapper.DriverRatingSummaryMapper
import dev.ridehailing.mobile.data.remote.mapper.DriverStateMapper
import dev.ridehailing.mobile.data.remote.mapper.ErrorEnvelopeMapper
import dev.ridehailing.mobile.data.remote.mapper.RideProductMapper
import dev.ridehailing.mobile.data.location.DriverLifecycleSessionStore
import dev.ridehailing.mobile.domain.driver.DriverDailyEarnings
import dev.ridehailing.mobile.domain.driver.DriverEarningsRepository
import dev.ridehailing.mobile.domain.driver.DriverEarningsSummary
import dev.ridehailing.mobile.domain.driver.DriverEarningsTripPage
import dev.ridehailing.mobile.domain.driver.DriverRatingSummary
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverSelfProfile
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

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
) : DriverRepository, DriverEarningsRepository {

    // Fixture and legacy callers without the production session store retain
    // their existing in-process monotonic behavior. Production never relies
    // on this counter: it uses the durable store above.
    private val fallbackOfflineSequence = AtomicLong(0L)

    override suspend fun getDriverState(): Result<DriverState> {
        return try {
            val beforeGet = lifecycleSessionStore?.currentGeneration()
            val response = driverApiService.getDriverState()
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null) {
                    val state = DriverStateMapper.toDomain(body)
                    lifecycleSessionStore?.let { store ->
                        val generation = store.bindAuthenticatedDriver(state.driverId, beforeGet)
                        store.reconcileServerEpoch(state.sessionEpoch, generation)
                    }
                    Result.success(state)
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

    /**
     * `GET /driver/profile`. A 404 `DRIVER_PROFILE_NOT_FOUND` is a definitive
     * "no profile row" answer, so it resolves to success(null) and the header
     * falls back to neutral copy. Every other failure stays typed; no identity
     * is ever fabricated.
     */
    override suspend fun getProfile(): Result<DriverSelfProfile?> {
        return try {
            val response = driverApiService.getOwnProfile()
            val body = response.body()
            when {
                response.isSuccessful && body != null ->
                    Result.success(DriverProfileMapper.toDomain(body))
                response.isSuccessful ->
                    Result.failure(IllegalStateException("Empty Driver profile response"))
                response.code() == 404 ->
                    Result.success(null)
                else ->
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

    /**
     * `GET /driver/rating-summary`. The score and count are Trip-owned facts;
     * a zero count stays success with a null average so the income surface can
     * say "Chưa có đánh giá" instead of inventing stars.
     */
    override suspend fun getRatingSummary(): Result<DriverRatingSummary> {
        return try {
            val response = driverApiService.getRatingSummary()
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.success(DriverRatingSummaryMapper.toDomain(body))
            } else if (!response.isSuccessful && response.code() == 404) {
                Result.failure(
                    UnsupportedOperationException(
                        "Driver rating summary is not available on this backend."
                    )
                )
            } else {
                Result.failure(mappedError(
                    if (response.isSuccessful) 503 else response.code(),
                    response.errorBody()?.string(),
                    isMutating = false
                ))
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
            sessionEpoch = fix.sessionEpoch,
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
        deviceSessionId: String = this.deviceSessionId,
        sessionEpoch: Long = 0
    ): Result<DriverState> {
        return try {
            val store = lifecycleSessionStore
            val grant = store?.snapshot()
            if (store != null) {
                check(grant != null) { "Driver session recovery required." }
                check(grant.sessionId == deviceSessionId && grant.epoch == sessionEpoch) {
                    "Driver session recovery required; location belongs to another grant."
                }
            }
            // Capture the exact older pending tuple before dispatch. Only this
            // tuple may be superseded by the acknowledged GoOnline response.
            val pending = if (store != null && grant != null) {
                store.pendingOfflineOrNull(grant.generation)
            } else {
                null
            }
            val response = driverApiService.goOnline(
                GoOnlineRequestDto(
                    deviceSessionId = deviceSessionId,
                    sequenceNo = sequenceNo,
                    messageId = messageIdFactory(),
                    lat = latitude,
                    lon = longitude,
                    capturedAt = capturedAt.toString(),
                    accuracyMeters = accuracyMeters,
                    sessionEpoch = sessionEpoch
                )
            )
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null) {
                    val state = DriverStateMapper.toDomain(body)
                    // D1: an acknowledged AVAILABLE response under the same
                    // authenticated grant and a strictly newer accepted
                    // sequence supersedes the older pending GoOffline. A lost
                    // response or an unrelated state transition never does.
                    if (store != null && grant != null && pending != null &&
                        state.status == DriverStatus.AVAILABLE &&
                        state.driverId == grant.driverId &&
                        state.sessionEpoch == grant.epoch) {
                        store.supersedeOfflineCommand(
                            command = pending,
                            onlineSequenceNo = sequenceNo,
                            driverId = state.driverId,
                            expectedGeneration = grant.generation
                        )
                    }
                    Result.success(state)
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
            val boundGrant = if (pending != null) {
                val snapshot = lifecycleSessionStore.snapshot()
                if (snapshot == null || snapshot.generation != boundGeneration) {
                    return Result.failure(
                        IllegalStateException(
                            "Driver lifecycle generation changed before GoOffline was sent; refetch authority before retrying."
                        )
                    )
                }
                snapshot
            } else {
                null
            }
            val response = driverApiService.goOffline(
                GoOfflineRequestDto(
                    deviceSessionId = pending?.sessionId ?: deviceSessionId,
                    sequenceNo = pending?.sequenceNo ?: fallbackOfflineSequence.getAndIncrement(),
                    messageId = pending?.messageId ?: messageIdFactory(),
                    sessionEpoch = pending?.epoch ?: 0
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
                val rawError = response.errorBody()?.string()
                // D1: only a verified Driver-service rejection of this exact
                // command may terminalize the pending identity. Ambiguous 409
                // provenance, unknown codes, timeouts, IO and 5xx keep it.
                if (response.code() == 409 && pending != null && boundGrant != null &&
                    boundGeneration != null && isDefinitiveGoOfflineRejection(rawError)) {
                    lifecycleSessionStore.rejectOfflineCommand(
                        command = pending,
                        driverId = boundGrant.driverId,
                        expectedGeneration = boundGeneration
                    )
                }
                Result.failure(mappedError(response.code(), rawError, isMutating = true))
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
            val expectedGeneration = store.currentGeneration()
            val response = driverApiService.getDriverState()
            if (!response.isSuccessful || response.body() == null) {
                LifecycleBind.Failed(
                    mappedError(response.code(), response.errorBody()?.string(), isMutating = false)
                )
            } else {
                val state = requireNotNull(response.body())
                val generation = store.bindAuthenticatedDriver(state.driverId, expectedGeneration)
                val grant = store.snapshot()
                check(grant != null && grant.epoch == state.sessionEpoch) {
                    "Driver session recovery required. Use Recover Driver Session."
                }
                LifecycleBind.Bound(generation)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            LifecycleBind.Failed(AppErrorException(ErrorEnvelopeMapper.mapNetworkException(e, isMutating = false), e))
        } catch (e: Exception) {
            LifecycleBind.Failed(e)
        }
    }

    /** Automatic recovery; see [recoverSession] with `force` for the explicit user action. */
    override suspend fun recoverSession(): Result<DriverState> = recoverSession(force = false)

    /**
     * Only this explicit action can request a new server grant. Reads/online/location never rotate.
     *
     * [force] distinguishes the explicit "Recover Driver session" control from automatic
     * recovery (startup bootstrap, offer-grant ensure). Automatic recovery may short-circuit
     * on a matching epoch because retrying must not rotate again. The explicit action must
     * NOT: rotation is the only sanctioned re-base of a lifecycle sequence fence written by
     * a previous build (server: `lifecycle_sequence_no = -1` on a real recovery), so
     * short-circuiting leaves the Driver permanently unable to go online. An unresolved
     * earlier operation still wins - [DriverLifecycleSessionStore.pendingRecovery] reuses
     * its request id, so forcing cannot create a second takeover.
     */
    override suspend fun recoverSession(force: Boolean): Result<DriverState> {
        val store = lifecycleSessionStore
            ?: return Result.failure(IllegalStateException("Durable Driver session recovery is unavailable."))
        return try {
            val beforeGet = store.currentGeneration()
            val response = driverApiService.getDriverState()
            if (!response.isSuccessful) return Result.failure(mappedError(response.code(), response.errorBody()?.string(), false))
            val state = requireNotNull(response.body()) { "Empty Driver state response" }
            val generation = store.bindAuthenticatedDriver(state.driverId, beforeGet)
            val persisted = store.snapshot()
            // A grant adopted before a lost final refetch is already known. Reconcile it;
            // retrying recovery must not rotate again. An unresolved earlier operation takes priority.
            // An EXPLICIT takeover skips this: matching epochs are exactly the case where a
            // previous build's sequence fence still needs re-basing, and only rotation does that.
            if (!force && persisted != null && persisted.driverId == state.driverId &&
                persisted.epoch == state.sessionEpoch &&
                store.pendingRecoveryOrNull(generation) == null) {
                check(store.currentGeneration() == generation) { "Driver lifecycle generation changed during recovery." }
                return Result.success(DriverStateMapper.toDomain(state))
            }
            val request = store.pendingRecovery(state.sessionEpoch, state.version, generation)
            var grantResponse = driverApiService.getSessionRecovery(request.requestId)
            if (grantResponse.code() == 404) {
                check(store.currentGeneration() == generation) { "Driver lifecycle generation changed before recovery dispatch." }
                grantResponse = try {
                    driverApiService.recoverSession(SessionRecoveryRequestDto(request.requestId, request.expectedEpoch, request.expectedVersion))
                } catch (e: IOException) {
                    // Resolve this exact operation. Never create another takeover on a lost response.
                    driverApiService.getSessionRecovery(request.requestId)
                }
                if (grantResponse.code() >= 500) {
                    grantResponse = driverApiService.getSessionRecovery(request.requestId)
                }
            }
            if (!grantResponse.isSuccessful) {
                if (grantResponse.code() == 409) {
                    store.retireSessionEpoch(request.expectedEpoch, generation)
                    store.clearRecovery(request.requestId, generation)
                }
                if (grantResponse.code() == 404 || grantResponse.code() >= 500) {
                    return Result.failure(AppErrorException(AppError.UnknownOutcome(
                        message = "Driver session recovery outcome is unconfirmed. Retry recovery to check the same operation.",
                        resourceId = request.requestId
                    )))
                }
                return Result.failure(mappedError(grantResponse.code(), grantResponse.errorBody()?.string(), true))
            }
            val grant: SessionGrantDto = requireNotNull(grantResponse.body()) { "Empty Driver session grant" }
            check(grant.requestId == request.requestId) { "Recovery response belongs to another operation." }
            val adoptedGeneration = store.adoptGrant(grant.requestId, grant.sessionId, grant.epoch, generation)
            // Refetch after adoption before any reservation-sensitive command can proceed.
            val refreshed = driverApiService.getDriverState()
            check(store.currentGeneration() == adoptedGeneration) { "Driver lifecycle generation changed during recovery." }
            if (!refreshed.isSuccessful) return Result.failure(mappedError(refreshed.code(), refreshed.errorBody()?.string(), false))
            val current = requireNotNull(refreshed.body())
            check(current.driverId == state.driverId && current.sessionEpoch == grant.epoch) {
                "Driver session was superseded; recover the current session before continuing."
            }
            Result.success(DriverStateMapper.toDomain(current))
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(AppErrorException(ErrorEnvelopeMapper.mapNetworkException(e, isMutating = true), e))
        } catch (e: Exception) {
            Result.failure(e)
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

    /**
     * True only for the Driver contract's definitive GoOffline rejection
     * codes. Parses the stable envelope `code`, never the message string.
     * An unparseable or unknown 409 is ambiguous and keeps the pending tuple.
     */
    private fun isDefinitiveGoOfflineRejection(rawBody: String?): Boolean {
        if (rawBody.isNullOrBlank()) return false
        val code = runCatching {
            Json.parseToJsonElement(rawBody).jsonObject["code"]?.jsonPrimitive?.content
        }.getOrNull()
        return code == "STALE_COMMAND" || code == "STATE_CONFLICT"
    }

    private fun mappedError(statusCode: Int, rawBody: String?, isMutating: Boolean): AppErrorException {
        val appError = ErrorEnvelopeMapper.mapHttpError(
            statusCode = statusCode,
            rawBody = rawBody,
            isMutating = isMutating
        )
        return AppErrorException(appError)
    }

    override suspend fun getEarningsSummary(days: Int): Result<DriverEarningsSummary> {
        return try {
            val response = driverApiService.getEarningsSummary(days.coerceIn(1, 365))
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.success(RideProductMapper.toDomain(body))
            } else if (!response.isSuccessful && response.code() == 404) {
                Result.failure(UnsupportedOperationException("Driver earnings are not available on this backend."))
            } else {
                Result.failure(mappedError(
                    if (response.isSuccessful) 503 else response.code(),
                    response.errorBody()?.string(),
                    isMutating = false
                ))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(AppErrorException(ErrorEnvelopeMapper.mapNetworkException(e, isMutating = false), e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getDailyEarnings(days: Int): Result<DriverDailyEarnings> {
        return try {
            val response = driverApiService.getDailyEarnings(days.coerceIn(1, 365))
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.success(RideProductMapper.toDomain(body))
            } else if (!response.isSuccessful && response.code() == 404) {
                Result.failure(UnsupportedOperationException("Driver earnings are not available on this backend."))
            } else {
                Result.failure(mappedError(
                    if (response.isSuccessful) 503 else response.code(),
                    response.errorBody()?.string(),
                    isMutating = false
                ))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(AppErrorException(ErrorEnvelopeMapper.mapNetworkException(e, isMutating = false), e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getEarningsTrips(
        limit: Int,
        cursor: String?
    ): Result<DriverEarningsTripPage> {
        return try {
            val response = driverApiService.getEarningsTrips(limit.coerceIn(1, 100), cursor)
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.success(RideProductMapper.toDomain(body))
            } else if (!response.isSuccessful && response.code() == 404) {
                // Backend predates the per-trip history endpoint: callers keep
                // the aggregate-only view instead of inventing rows.
                Result.failure(UnsupportedOperationException("Driver earnings trip history is not available on this backend."))
            } else {
                Result.failure(mappedError(
                    if (response.isSuccessful) 503 else response.code(),
                    response.errorBody()?.string(),
                    isMutating = false
                ))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(AppErrorException(ErrorEnvelopeMapper.mapNetworkException(e, isMutating = false), e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
