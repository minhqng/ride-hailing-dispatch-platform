package dev.ridehailing.mobile.navigation

/**
 * Technical route identifiers for the root navigation skeleton.
 *
 * Keeps routing boundaries strictly technical without encoding domain or business logic.
 * Role-aware routing and type-safe argument serialization are deferred to subsequent
 * milestones (D-W02-01, D-W02-02).
 */
object RootNavRoutes {
    /**
     * Neutral foundation destination used as the root start destination prior to
     * authoritative role resolution (deferred to D-W02-02).
     */
    const val FOUNDATION = "foundation"
}

object AuthNavRoutes {
    const val GRAPH = "auth_graph"
    const val ROOT = "auth_root"
}

object RiderNavRoutes {
    const val GRAPH = "rider_graph"
    const val ROOT = "rider_root"
}

object DriverNavRoutes {
    const val GRAPH = "driver_graph"
    const val ROOT = "driver_root"
}
