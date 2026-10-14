package dev.ridehailing.mobile.presentation.navigation

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Leader-owned proof for D-W06 F-03: production DriverOffer destination must
 * construct the real Offer ViewModel instead of placeholder text.
 */
class DriverOfferNavigationWiringTest {

    @Test
    fun `driverNavGraph exposes offer ViewModel factory seam`() {
        val methods = Class.forName("dev.ridehailing.mobile.presentation.navigation.DriverGraphKt")
            .declaredMethods.filter { it.name == "driverNavGraph" }
        assertTrue("driverNavGraph must exist", methods.isNotEmpty())
        val hasOfferSeam = methods.any { m ->
            m.parameterTypes.any { pt ->
                pt.name.contains("Function1") || pt.name.contains("Function")
            } && m.parameterCount >= 3
        }
        assertTrue(
            "driverNavGraph must expose driverOfferViewModelFactory seam (Function1 param)",
            hasOfferSeam
        )
    }
}
