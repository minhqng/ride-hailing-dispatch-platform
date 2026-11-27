package dev.ridehailing.mobile.presentation.driver.home

import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        isAccountPermissionRequired: Boolean = false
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
        isAccountPermissionRequired = isAccountPermissionRequired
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
}
