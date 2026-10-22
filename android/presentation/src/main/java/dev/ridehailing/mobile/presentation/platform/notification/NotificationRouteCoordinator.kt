package dev.ridehailing.mobile.presentation.platform.notification

import dev.ridehailing.mobile.domain.auth.SessionProvider
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.presentation.navigation.RiderTrip
import kotlinx.coroutines.CancellationException

/**
 * Pure, stateless routing foundation for untrusted notification signals
 * (D-W08-05 foundation, docs/05D §2.9).
 *
 * A signal may only produce a read-only navigation decision after:
 * 1. bounded payload parsing;
 * 2. current authoritative session lookup;
 * 3. role/contract match;
 * 4. canonical Rider-scoped Trip refetch.
 *
 * It never executes Accept/Reject/Start/Complete/Cancel, never changes Driver
 * availability, never marks Payment successful and never caches payload state.
 * Activity/deeplink wiring remains deferred until FCM and payload contracts exist.
 */
class NotificationRouteCoordinator(
    private val sessionProvider: SessionProvider,
    private val tripRepository: TripRepository,
    private val contract: NotificationRoutingContract = NotificationRoutingContract()
) {
    suspend fun resolve(payload: Map<String, String>): NotificationRouteDecision {
        val parsed = NotificationRoutingPayloadParser.parse(payload)
        if (parsed is NotificationRoutingParseResult.Rejected) {
            return NotificationRouteDecision.Invalid(parsed)
        }
        val hint = (parsed as NotificationRoutingParseResult.Accepted).hint

        val session = try {
            sessionProvider.getSessionState()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            return NotificationRouteDecision.Unavailable(
                NotificationRouteUnavailableReason.SESSION_UNAVAILABLE
            )
        }

        return when (session) {
            is SessionState.Unauthenticated -> NotificationRouteDecision.RequiresAuthentication
            is SessionState.Authenticated -> when (session.role) {
                UserRole.RIDER -> resolveRiderTrip(hint)
                // Driver Offer/Trip entry points are not safe yet: the Offer wire
                // is unmapped and DriverTrip is still a placeholder destination.
                UserRole.DRIVER -> NotificationRouteDecision.Ignored(
                    NotificationRouteIgnoredReason.DRIVER_ROUTING_DEFERRED
                )
            }
        }
    }

    private suspend fun resolveRiderTrip(hint: NotificationRoutingHint): NotificationRouteDecision {
        if (!contract.isRiderTripHint(hint)) {
            return NotificationRouteDecision.Ignored(
                NotificationRouteIgnoredReason.UNSUPPORTED_SIGNAL
            )
        }

        val result = try {
            // Rider-scoped canonical GET. The server decides whether this
            // authenticated session may read the resource; the payload never does.
            tripRepository.getTripById(hint.resourceId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            return NotificationRouteDecision.Unavailable(
                NotificationRouteUnavailableReason.CANONICAL_RESOURCE_UNAVAILABLE
            )
        }

        return result.fold(
            onSuccess = { snapshot ->
                when {
                    snapshot == null -> NotificationRouteDecision.Unavailable(
                        NotificationRouteUnavailableReason.CANONICAL_RESOURCE_UNAUTHORIZED
                    )
                    snapshot.tripId != hint.resourceId -> NotificationRouteDecision.Unavailable(
                        NotificationRouteUnavailableReason.CANONICAL_RESOURCE_MISMATCH
                    )
                    else -> NotificationRouteDecision.Navigate(RiderTrip(snapshot.tripId))
                }
            },
            onFailure = { throwable ->
                when ((throwable as? AppErrorException)?.error) {
                    is AppError.Auth,
                    is AppError.Permission -> NotificationRouteDecision.Unavailable(
                        NotificationRouteUnavailableReason.CANONICAL_RESOURCE_UNAUTHORIZED
                    )
                    else -> NotificationRouteDecision.Unavailable(
                        NotificationRouteUnavailableReason.CANONICAL_RESOURCE_UNAVAILABLE
                    )
                }
            }
        )
    }
}
