package dev.ridehailing.mobile.presentation.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult

/**
 * Pure exit policy for the Driver Offer surface.
 *
 * The offer destination is a detail screen, so a back control is always
 * rendered (loading, ready, accepting and every action outcome). A confirmed or
 * acknowledged accept additionally offers an explicit way back to the driver
 * dashboard, because the outcome copy already tells the driver to return there.
 */
internal object DriverOfferExit {
    const val BACK_DESCRIPTION = "Quay lại Bảng điều khiển"
    const val HOME_ACTION_LABEL = "Về Bảng điều khiển"

    fun showsHomeAction(state: DriverAcceptUiState): Boolean {
        val result = (state as? DriverAcceptUiState.Outcome)?.result
        return result is DriverAcceptResult.Confirmed ||
            result is DriverAcceptResult.Acknowledged
    }
}
