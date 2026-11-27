package dev.ridehailing.mobile.presentation.platform.tracking

import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverSessionGrants
import dev.ridehailing.mobile.domain.location.DriverLocationSource

/**
 * Process-lifetime owner of the single Driver location tracking authority.
 *
 * Activity recreation destroys the composition but retains the navigation
 * ViewModels. Creating the coordinator inside the composition therefore let a
 * surviving ViewModel and the recreated host hold different coordinators,
 * producing two collectors and a host that believed tracking had stopped.
 *
 * Both the host and every related ViewModel resolve [coordinator] from this
 * retained owner instead, so there is exactly one collector and one
 * foreground-service observation for a tracking session. The owner holds no
 * Context and carries no authorization of its own: the Driver lifecycle grant
 * remains the only authority, and session invalidation (logout, account
 * replacement or generation fencing) releases capture and the retained sample
 * before another identity can use it.
 */
class DriverTrackingSession(
    locationSource: DriverLocationSource,
    uploader: DriverLocationUploader? = null,
    sessionGrants: DriverSessionGrants? = null
) {
    val coordinator = DriverTrackingCoordinator(
        locationSource,
        uploader = uploader,
        sessionIdProvider = sessionGrants?.let { grants -> { grants.persistedSessionId() } }
    )

    private val removeInvalidationListener: (() -> Unit)? = sessionGrants?.addInvalidationListener {
        release()
    }

    /** Stops capture and drops the retained sample at the Driver identity boundary. */
    fun release() {
        coordinator.stopTracking()
        coordinator.clearRetainedState()
    }

    /** Test/composition teardown only; production retains the owner for the process lifetime. */
    fun close() {
        removeInvalidationListener?.invoke()
        release()
    }
}
