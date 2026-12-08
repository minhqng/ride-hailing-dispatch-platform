package dev.ridehailing.mobile.presentation.driver.home

import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure presentation projection for the TỚI dashboard: the authoritative
 * dispatch state must stay honest in the floating pill and GoOnline card.
 */
class DriverHomeStatusCopyTest {

    private fun content(
        status: DriverStatus? = null,
        isBackendAvailable: Boolean = false,
        hasStatusCheckCompleted: Boolean = false,
        isReconciling: Boolean = false,
        isMutationOutcomeUnconfirmed: Boolean = false,
        isDriverStateStale: Boolean = false,
        isSessionActionRequired: Boolean = false,
        isAccountPermissionRequired: Boolean = false,
        activeTripId: String? = null
    ) = DriverHomeUiState.Content(
        driverState = status?.let {
            DriverState(driverId = "driver-1", status = it, version = 1)
        },
        isBackendAvailable = isBackendAvailable,
        hasStatusCheckCompleted = hasStatusCheckCompleted,
        isReconciling = isReconciling,
        isMutationOutcomeUnconfirmed = isMutationOutcomeUnconfirmed,
        isDriverStateStale = isDriverStateStale,
        isSessionActionRequired = isSessionActionRequired,
        isAccountPermissionRequired = isAccountPermissionRequired,
        activeTripId = activeTripId
    )

    @Test
    fun `available driver renders online and ready`() {
        val copy = driverHomeStatusCopy(content(status = DriverStatus.AVAILABLE))
        assertEquals("Đang trực tuyến", copy.chipLabel)
        assertEquals("Sẵn sàng nhận chuyến", copy.headline)
        assertEquals(StatusStyle.SUCCESS, copy.style)
        assertTrue(copy.isOnline)
    }

    @Test
    fun `offline driver renders offline and not ready`() {
        val copy = driverHomeStatusCopy(content(status = DriverStatus.OFFLINE))
        assertEquals("Đang ngoại tuyến", copy.chipLabel)
        assertEquals("Chưa nhận chuyến", copy.headline)
        assertEquals(StatusStyle.WARNING, copy.style)
        assertFalse(copy.isOnline)
    }

    @Test
    fun `reconciliation never claims a confirmed online state`() {
        val copy = driverHomeStatusCopy(
            content(status = DriverStatus.OFFLINE, isReconciling = true)
        )
        assertEquals("Đang kiểm tra", copy.chipLabel)
        assertEquals("Đang đồng bộ trạng thái", copy.headline)
        assertEquals(StatusStyle.WARNING, copy.style)
        assertFalse(copy.isOnline)
    }

    @Test
    fun `unconfirmed mutation stays fenced`() {
        val copy = driverHomeStatusCopy(
            content(status = DriverStatus.OFFLINE, isMutationOutcomeUnconfirmed = true)
        )
        assertEquals("Đang kiểm tra", copy.chipLabel)
        assertEquals("Đang đồng bộ trạng thái", copy.headline)
        assertFalse(copy.isOnline)
    }

    @Test
    fun `session rejection is actionable`() {
        val copy = driverHomeStatusCopy(
            content(status = DriverStatus.OFFLINE, isSessionActionRequired = true)
        )
        assertEquals("Cần đăng nhập", copy.chipLabel)
        assertEquals("Cần khôi phục phiên", copy.headline)
        assertEquals(StatusStyle.ERROR, copy.style)
    }

    @Test
    fun `cold start does not claim disconnection`() {
        val copy = driverHomeStatusCopy(content())
        assertEquals("Chưa kiểm tra trạng thái", copy.chipLabel)
        assertEquals("Chưa có trạng thái", copy.headline)
        assertEquals(StatusStyle.NEUTRAL, copy.style)
    }

    @Test
    fun `stale state is labelled as stale`() {
        val copy = driverHomeStatusCopy(
            content(status = DriverStatus.AVAILABLE, isDriverStateStale = true)
        )
        assertEquals("Trạng thái cũ", copy.chipLabel)
        assertEquals("Trạng thái cần làm mới", copy.headline)
        assertEquals(StatusStyle.WARNING, copy.style)
    }

    @Test
    fun `reserved without a trip id is opening the trip not holding it`() {
        val state = DriverHomeUiState.Content(
            driverState = DriverState(
                driverId = "driver-1",
                status = DriverStatus.RESERVED,
                version = 2,
                currentReservationId = "reservation-1"
            )
        )
        assertTrue(state.isOpeningTrip)
        val copy = driverHomeStatusCopy(state)
        assertEquals("Đang mở chuyến", copy.chipLabel)
        assertEquals("Đang mở chuyến…", copy.headline)
    }

    @Test
    fun `a confirmed reservation resolves the trip from its server offer identity`() {
        val state = DriverState(
            driverId = "driver-1",
            status = DriverStatus.RESERVED,
            version = 2,
            currentTripId = null,
            currentReservationId = "reservation-1"
        )
        assertEquals(
            "trip-900",
            driverHomeActiveTripId(state, mapOf("reservation-1" to "trip-900"))
        )
        assertEquals(
            "trip-900",
            driverHomeActiveTripId(
                state.copy(currentTripId = "trip-900"),
                emptyMap()
            )
        )
        assertNull(driverHomeActiveTripId(state, emptyMap()))
    }

    @Test
    fun `a finished assignment never keeps a stale current trip id`() {
        val available = DriverState(
            driverId = "driver-1",
            status = DriverStatus.AVAILABLE,
            version = 3,
            currentTripId = "trip-900"
        )
        assertNull(driverHomeActiveTripId(available, emptyMap()))
        assertFalse(
            DriverHomeUiState.Content(driverState = available).isOpeningTrip
        )
    }
}
