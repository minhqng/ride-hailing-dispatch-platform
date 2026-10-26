package dev.ridehailing.mobile.navigation

import dev.ridehailing.mobile.presentation.navigation.AuthGraph
import dev.ridehailing.mobile.presentation.navigation.DriverGraph
import dev.ridehailing.mobile.presentation.navigation.RiderGraph
import dev.ridehailing.mobile.presentation.navigation.RiderTrip
import dev.ridehailing.mobile.presentation.startup.StartupRecoveryPlan

internal fun StartupRecoveryPlan.rootGraph(): Any = when (this) {
    StartupRecoveryPlan.RequireAuthentication -> AuthGraph
    StartupRecoveryPlan.RiderDefault,
    is StartupRecoveryPlan.RiderActiveTrip -> RiderGraph
    is StartupRecoveryPlan.DriverDefault -> DriverGraph
}

/** Preserve restored screens, but never preserve a graph from a different role. */
internal fun startupNavigationTargets(
    plan: StartupRecoveryPlan,
    alreadyApplied: Boolean,
    currentGraph: Any?
): List<Any> = buildList {
    if (currentGraph != plan.rootGraph()) add(plan.rootGraph())
    if (!alreadyApplied && plan is StartupRecoveryPlan.RiderActiveTrip) {
        add(RiderTrip(plan.tripId))
    }
}

/** A restored graph is only a hint; its role must be revalidated before use. */
internal fun startupPlanForNavigation(
    originalPlan: StartupRecoveryPlan,
    alreadyApplied: Boolean,
    currentGraph: Any?
): StartupRecoveryPlan = if (!alreadyApplied) originalPlan else when (currentGraph) {
    RiderGraph -> StartupRecoveryPlan.RiderDefault
    DriverGraph -> StartupRecoveryPlan.DriverDefault(false)
    else -> StartupRecoveryPlan.RequireAuthentication
}
