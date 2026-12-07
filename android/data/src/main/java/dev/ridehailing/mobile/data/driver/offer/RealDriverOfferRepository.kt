package dev.ridehailing.mobile.data.driver.offer

import dev.ridehailing.mobile.data.location.DriverLifecycleSessionStore
import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.dto.DriverOfferRejectRequestDto
import dev.ridehailing.mobile.domain.driver.offer.CurrentDriverOffer
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContext
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContextRepository
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptSession
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferActionResult
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferAuthority
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferQuery
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The current server grant, or null when no Driver grant is bound. */
fun interface DriverOfferSessionSource {
    suspend fun currentSession(): DriverAcceptSession?
}

class LifecycleDriverOfferSessionSource(
    private val store: DriverLifecycleSessionStore
) : DriverOfferSessionSource {
    override suspend fun currentSession(): DriverAcceptSession? {
        val snapshot = store.snapshot() ?: return null
        return DriverAcceptSession(snapshot.driverId, snapshot.sessionId, snapshot.epoch, snapshot.generation)
    }
}

/**
 * Production current-offer adapter. Query and reject/expiry are answered only
 * by the Trip offer surface; this class never expires an offer locally and
 * never originates a reservation identity.
 */
class RealDriverOfferRepository(
    private val api: DriverApiService,
    private val authority: DriverAcceptAuthority,
    private val sessions: DriverOfferSessionSource,
    /**
     * First-use grant bootstrap. The Identity token carries no Driver session
     * claims, so the offer surface cannot bind authority until the server grant
     * is adopted. Invoked only when no durable grant exists; it never rotates
     * an adopted grant.
     */
    private val ensureGrant: (suspend () -> Boolean)? = null
) : DriverOfferRepository, DriverAcceptContextRepository, DriverOfferAuthority {

    private val grantBootstrapMutex = Mutex()

    override suspend fun getCurrentOffer(): Result<DriverOfferRef?> =
        currentOffer().map { query ->
            (query as? DriverOfferQuery.Current)?.let { DriverOfferRef(it.offer.context.tripId) }
        }

    override suspend fun currentContext(): DriverAcceptContext? =
        currentOffer().getOrNull()?.let { (it as? DriverOfferQuery.Current)?.offer?.context }

    override suspend fun currentOffer(): Result<DriverOfferQuery> {
        var session = sessions.currentSession()
        if (session == null && ensureGrant != null) {
            val granted = try {
                grantBootstrapMutex.withLock {
                    if (sessions.currentSession() != null) {
                        true
                    } else {
                        ensureGrant()
                    }
                }
            } catch (_: Exception) {
                false
            }
            if (granted) session = sessions.currentSession()
        }
        if (session == null)
            return Result.failure(IllegalStateException("No authenticated Driver grant is bound."))
        val authorization = authority.authorization(session)
            ?: return Result.failure(IllegalStateException("Driver session changed; refresh the offer."))
        return try {
            val response = api.getCurrentOffer(authorization)
            // A poll is read-only: the only question worth answering here is whether the
            // grant the request used is still current, which is durable state. Re-resolving
            // the credential would cost two more round trips for no additional authority.
            if (!authority.revalidate(session))
                return Result.failure(IllegalStateException("Driver session changed during the offer query."))
            val body = response.body()
            if (!response.isSuccessful || body == null)
                return Result.failure(IllegalStateException("Current offer query failed (${response.code()})."))
            when (body.outcome) {
                "CURRENT" -> {
                    val dto = body.offer
                        ?: return Result.failure(IllegalStateException("CURRENT offer reply omitted its offer."))
                    val context = DriverAcceptContext(
                        tripId = dto.tripId,
                        reservationId = dto.reservationId,
                        matchingRound = dto.matchingRound,
                        driverVersion = dto.driverVersion,
                        correlationId = dto.correlationId,
                        session = session
                    )
                    Result.success(
                        DriverOfferQuery.Current(
                            CurrentDriverOffer(
                                context = context,
                                expiresAt = Instant.parse(dto.expiresAt),
                                // Same reply, same clock: this is the only value that lets a
                                // client derive a skew-free window. Absent stays absent, and an
                                // unreadable value is absent too — never a substituted time.
                                serverTime = body.serverTime?.let { runCatching { Instant.parse(it) }.getOrNull() },
                                observedAt = Instant.now()
                            )
                        )
                    )
                }
                "EXPIRED" -> Result.success(DriverOfferQuery.Expired)
                "NONE" -> Result.success(DriverOfferQuery.None)
                else -> Result.failure(IllegalStateException("Unsupported current-offer outcome '${body.outcome}'."))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun reject(offer: CurrentDriverOffer): Result<DriverOfferActionResult> =
        submit(offer, "REJECTED")

    override suspend fun expire(offer: CurrentDriverOffer): Result<DriverOfferActionResult> =
        submit(offer, "EXPIRED")

    private suspend fun submit(offer: CurrentDriverOffer, reason: String): Result<DriverOfferActionResult> {
        val context = offer.context
        val authorization = authority.authorization(context.session)
            ?: return Result.success(DriverOfferActionResult.SessionChanged)
        return try {
            val response = api.rejectOffer(
                context.tripId,
                authorization,
                DriverOfferRejectRequestDto(
                    reservationId = context.reservationId,
                    matchingRound = context.matchingRound,
                    expectedVersion = context.driverVersion,
                    correlationId = context.correlationId,
                    reason = reason
                )
            )
            if (authority.authorization(context.session) != authorization)
                return Result.success(DriverOfferActionResult.SessionChanged)
            val body = response.body()
            when {
                response.isSuccessful && body?.outcome == "Rejected" -> Result.success(DriverOfferActionResult.Rejected)
                response.isSuccessful && body?.outcome == "Expired" -> Result.success(DriverOfferActionResult.Expired)
                response.isSuccessful && body?.outcome == "AlreadyResolved" ->
                    Result.success(DriverOfferActionResult.AlreadyResolved)
                response.code() == 401 || response.code() == 403 ->
                    Result.success(DriverOfferActionResult.SessionChanged)
                response.code() == 409 -> Result.success(conflict(response.errorBody()?.string()))
                else -> Result.success(DriverOfferActionResult.Unavailable)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.success(DriverOfferActionResult.Unavailable)
        }
    }

    private fun conflict(raw: String?): DriverOfferActionResult {
        val code = runCatching {
            Json.parseToJsonElement(raw ?: "").jsonObject["code"]?.jsonPrimitive?.content
        }.getOrNull()
        return when (code) {
            "OFFER_NOT_EXPIRED" -> DriverOfferActionResult.NotExpired
            "STALE_OFFER" -> DriverOfferActionResult.Stale
            else -> DriverOfferActionResult.Unavailable
        }
    }
}
