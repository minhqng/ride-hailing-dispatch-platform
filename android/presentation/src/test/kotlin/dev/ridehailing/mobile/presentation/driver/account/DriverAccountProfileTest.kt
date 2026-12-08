package dev.ridehailing.mobile.presentation.driver.account

import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Account identity is rendered from real session/profile values only. Missing
 * values must stay an explicit placeholder instead of an invented name.
 */
class DriverAccountProfileTest {

    @Test
    fun `full name derives two initials`() {
        assertEquals("NM", driverInitials("Nguyễn Minh"))
    }

    @Test
    fun `single name derives one initial`() {
        assertEquals("M", driverInitials("  Minh  "))
    }

    @Test
    fun `missing name falls back to the brand initial`() {
        assertEquals("T", driverInitials(null))
        assertEquals("T", driverInitials("   "))
    }

    @Test
    fun `real profile value is trimmed and preserved`() {
        assertEquals("Nguyễn Minh", accountProfileValue("  Nguyễn Minh  "))
    }

    @Test
    fun `missing profile value is updated-soon placeholder`() {
        assertEquals("Đang cập nhật", accountProfileValue(null))
        assertEquals("Đang cập nhật", accountProfileValue("   "))
    }

    @Test
    fun `known driver profile without a name is not promised as updating`() {
        assertEquals("Nguyễn Minh", driverAccountName("  Nguyễn Minh  "))
        assertEquals("Chưa cập nhật tên", driverAccountName(null))
        assertEquals("Chưa cập nhật tên", driverAccountName("   "))
    }

    @Test
    fun `account status polls every thirty seconds`() {
        assertEquals(30.seconds, DriverAccountRefreshInterval)
    }

    @Test
    fun `an unsupported profile field states the server gap instead of promising an update`() {
        // Vehicle, documents and payout have no domain field at all, so the row
        // must not read like something is still loading.
        assertEquals("Máy chủ chưa cung cấp", AccountValueNotProvided)
    }

    @Test
    fun `current trip value is a short reference or an explicit none`() {
        assertEquals(
            "12345678",
            driverCurrentTripValue("12345678-1234-1234-1234-123456789abc")
        )
        assertEquals("TRIP-42", driverCurrentTripValue("  trip-42  "))
        assertEquals(
            "12345678 · Chợ Bến Thành → Sân bay Tân Sơn Nhất",
            driverCurrentTripValue(
                "12345678-1234-1234-1234-123456789abc",
                pickupLabel = "Chợ Bến Thành",
                dropoffLabel = "Sân bay Tân Sơn Nhất"
            )
        )
        assertEquals("Không có chuyến đang mở", driverCurrentTripValue(null))
        assertEquals("Không có chuyến đang mở", driverCurrentTripValue("   "))
    }

    @Test
    fun `location sharing copy never borrows backend availability`() {
        assertEquals("Đang tắt", driverTrackingLabel(TrackingState.Stopped))
        assertEquals("Đang bật…", driverTrackingLabel(TrackingState.Starting))
        assertEquals(
            "Đang chia sẻ",
            driverTrackingLabel(TrackingState.Running(sessionId = "s", startedAt = 1L))
        )
        assertEquals("Đang dừng…", driverTrackingLabel(TrackingState.Stopping))
        assertEquals("Cần khôi phục", driverTrackingLabel(TrackingState.RecoveryRequired("r")))
        assertEquals("Lỗi chia sẻ vị trí", driverTrackingLabel(TrackingState.Error("e")))
        assertEquals("Chưa đọc trạng thái", driverTrackingLabel(null))
    }

    @Test
    fun `permission copy distinguishes precision and permanent denial`() {
        assertEquals("Chưa được hỏi", driverPermissionLabel(PermissionState.NotDetermined))
        assertEquals("Đã từ chối", driverPermissionLabel(PermissionState.Denied))
        assertEquals("Từ chối vĩnh viễn", driverPermissionLabel(PermissionState.PermanentlyDenied))
        assertEquals(
            "Đã cấp quyền chính xác",
            driverPermissionLabel(PermissionState.Granted(LocationPrecision.PRECISE))
        )
        assertEquals(
            "Đã cấp quyền gần đúng",
            driverPermissionLabel(PermissionState.Granted(LocationPrecision.APPROXIMATE))
        )
        assertEquals("Chưa đọc trạng thái", driverPermissionLabel(null))
    }

    @Test
    fun `location service copy reflects the OS switch`() {
        assertEquals("Đang bật", driverLocationServiceLabel(LocationServiceState.Enabled))
        assertEquals("Đang tắt", driverLocationServiceLabel(LocationServiceState.Disabled))
        assertEquals("Chưa đọc trạng thái", driverLocationServiceLabel(null))
    }
}
