package dev.ridehailing.mobile.presentation.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

class NavDestinationsTest {
    @Test
    fun `root graph route constants are distinct and non-empty`() {
        val routes = listOf(
            NavDestinations.ROUTE_FOUNDATION,
            NavDestinations.ROUTE_AUTH_GRAPH,
            NavDestinations.ROUTE_AUTH_ROOT,
            NavDestinations.ROUTE_RIDER_GRAPH,
            NavDestinations.ROUTE_RIDER_ROOT,
            NavDestinations.ROUTE_DRIVER_GRAPH,
            NavDestinations.ROUTE_DRIVER_ROOT
        )
        assertEquals("All route destinations must be unique", routes.size, routes.distinct().size)
        routes.forEach { route ->
            assert(route.isNotBlank()) { "Route must not be blank" }
        }
    }
}
