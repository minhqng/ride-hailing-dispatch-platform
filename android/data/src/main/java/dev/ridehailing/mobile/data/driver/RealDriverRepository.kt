package dev.ridehailing.mobile.data.driver

import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.dto.GoOfflineRequestDto
import dev.ridehailing.mobile.data.remote.dto.GoOnlineRequestDto
import dev.ridehailing.mobile.data.remote.mapper.DriverStateMapper
import dev.ridehailing.mobile.data.remote.mapper.ErrorEnvelopeMapper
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
    private val deviceSessionId: String = UUID.randomUUID().toString(),
    private val messageIdFactory: () -> String = { UUID.randomUUID().toString() },
    private val clock: () -> Instant = Instant::now,
    private val fixTimeoutMs: Long = 10_000L
) : DriverRepository {

    /**
     * Monotonic GoOffline sequence per device session (F-06). The previous
     * hardcoded 0 broke monotonicity across repeated offline commands with
     * the same session; each offline now uses the next sequence so freshness
     * ordering stays consistent with session/sequence assumptions.
     */
    private val offlineSequence = AtomicLong(0L)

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
        val fix = try {
            withTimeoutOrNull(fixTimeoutMs) { source.updates().firstOrNull() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        } ?: return Result.failure(
            IllegalStateException("No location fix is available; cannot authorize GoOnline.")
        )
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
            val response = driverApiService.goOffline(
                GoOfflineRequestDto(
                    deviceSessionId = deviceSessionId,
                    sequenceNo = offlineSequence.getAndIncrement(),
                    messageId = messageIdFactory()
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

    private fun mappedError(statusCode: Int, rawBody: String?, isMutating: Boolean): AppErrorException {
        val appError = ErrorEnvelopeMapper.mapHttpError(
            statusCode = statusCode,
            rawBody = rawBody,
            isMutating = isMutating
        )
        return AppErrorException(appError)
    }
}
