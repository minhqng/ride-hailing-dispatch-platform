package dev.ridehailing.mobile.presentation.driver.home

import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.location.LocationSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DriverHomeMapPlaceholderTest {

    private fun sample() = LocationSample(
        messageId = "map-seed",
        deviceSessionId = "session",
        sequenceNo = 0L,
        latitude = 20.980438,
        longitude = 105.787170,
        capturedAt = 1_000_000L,
        accuracyMeters = 12f
    )

    @Test
    fun `no fix and missing permission offers the grant action`() {
        val placeholder = driverHomeMapPlaceholder(
            DriverHomeUiState.Content(permissionState = PermissionState.NotDetermined)
        )

        assertEquals(DriverHomeMapPlaceholderAction.GRANT_PERMISSION, placeholder?.action)
        assertEquals("Cấp quyền định vị", placeholder?.actionLabel)
    }

    @Test
    fun `permanently denied permission routes to app settings not a request loop`() {
        val placeholder = driverHomeMapPlaceholder(
            DriverHomeUiState.Content(permissionState = PermissionState.PermanentlyDenied)
        )

        assertEquals(DriverHomeMapPlaceholderAction.OPEN_APP_SETTINGS, placeholder?.action)
        assertEquals("Mở cài đặt định vị", placeholder?.actionLabel)
    }

    @Test
    fun `granted permission with disabled system location offers location settings`() {
        val placeholder = driverHomeMapPlaceholder(
            DriverHomeUiState.Content(
                permissionState = PermissionState.Granted(LocationPrecision.PRECISE),
                locationServiceState = LocationServiceState.Disabled
            )
        )

        assertEquals(DriverHomeMapPlaceholderAction.OPEN_LOCATION_SETTINGS, placeholder?.action)
        assertEquals("Bật định vị hệ thống", placeholder?.actionLabel)
    }

    @Test
    fun `granted permission and enabled services offer a retry without inventing a coordinate`() {
        val placeholder = driverHomeMapPlaceholder(
            DriverHomeUiState.Content(
                permissionState = PermissionState.Granted(LocationPrecision.PRECISE),
                locationServiceState = LocationServiceState.Enabled
            )
        )

        assertEquals(DriverHomeMapPlaceholderAction.RETRY_LOCATION, placeholder?.action)
        assertEquals("Thử lấy lại vị trí", placeholder?.actionLabel)
    }

    @Test
    fun `a real sample suppresses the placeholder so the map can render`() {
        val placeholder = driverHomeMapPlaceholder(
            DriverHomeUiState.Content(
                permissionState = PermissionState.Granted(LocationPrecision.PRECISE),
                locationServiceState = LocationServiceState.Enabled,
                lastSample = sample()
            )
        )

        assertNull(placeholder)
    }
}
