package dev.ridehailing.mobile.presentation.platform.notification

/**
 * The only notification tokens the router may treat as a Rider Trip hint.
 *
 * Production must leave this empty until Member C freezes the notification
 * payload vocabulary. Tests supply explicit fixture tokens; no canonical
 * eventType/resourceType enumeration is assumed by this component.
 */
data class NotificationRoutingContract(
    val riderTripEventTypes: Set<String> = emptySet(),
    val riderTripResourceTypes: Set<String> = emptySet()
) {
    fun isRiderTripHint(hint: NotificationRoutingHint): Boolean =
        hint.eventType in riderTripEventTypes && hint.resourceType in riderTripResourceTypes
}

sealed interface NotificationRouteDecision {
    /** Read-only navigation to an existing type-safe destination. */
    data class Navigate(val destination: Any) : NotificationRouteDecision

    data class Invalid(val rejection: NotificationRoutingParseResult.Rejected) :
        NotificationRouteDecision

    data object RequiresAuthentication : NotificationRouteDecision

    data class Ignored(val reason: NotificationRouteIgnoredReason) : NotificationRouteDecision

    data class Unavailable(val reason: NotificationRouteUnavailableReason) :
        NotificationRouteDecision
}

enum class NotificationRouteIgnoredReason {
    UNSUPPORTED_SIGNAL,
    DRIVER_ROUTING_DEFERRED
}

enum class NotificationRouteUnavailableReason {
    SESSION_UNAVAILABLE,
    CANONICAL_RESOURCE_UNAUTHORIZED,
    CANONICAL_RESOURCE_MISMATCH,
    CANONICAL_RESOURCE_UNAVAILABLE
}
