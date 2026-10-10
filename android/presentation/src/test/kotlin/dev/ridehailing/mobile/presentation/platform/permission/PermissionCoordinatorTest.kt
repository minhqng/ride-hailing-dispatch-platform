package dev.ridehailing.mobile.presentation.platform.permission

import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.PermissionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionCoordinatorTest {

    @Test
    fun `initial state is NotDetermined`() {
        val coordinator = PermissionCoordinator()
        assertEquals(PermissionState.NotDetermined, coordinator.permissionState.value)
    }

    @Test
    fun `checkPermission before first request does not assume permanently denied`() {
        val coordinator = PermissionCoordinator()
        coordinator.checkPermission(
            hasCoarse = false,
            hasFine = false,
            shouldShowRationale = false
        )
        assertEquals(
            "Before any user interaction, lack of permission without rationale is NotDetermined, not PermanentlyDenied",
            PermissionState.NotDetermined,
            coordinator.permissionState.value
        )
    }

    @Test
    fun `onPermissionResult with fine granted resolves to PRECISE`() {
        val coordinator = PermissionCoordinator()
        coordinator.onPermissionResult(
            coarseGranted = true,
            fineGranted = true,
            shouldShowRationale = false
        )
        assertEquals(
            PermissionState.Granted(LocationPrecision.PRECISE),
            coordinator.permissionState.value
        )
    }

    @Test
    fun `onPermissionResult with coarse only resolves to APPROXIMATE`() {
        val coordinator = PermissionCoordinator()
        coordinator.onPermissionResult(
            coarseGranted = true,
            fineGranted = false,
            shouldShowRationale = false
        )
        assertEquals(
            PermissionState.Granted(LocationPrecision.APPROXIMATE),
            coordinator.permissionState.value
        )
    }

    @Test
    fun `onPermissionResult denied with rationale resolves to Denied`() {
        val coordinator = PermissionCoordinator()
        coordinator.onPermissionResult(
            coarseGranted = false,
            fineGranted = false,
            shouldShowRationale = true
        )
        assertEquals(PermissionState.Denied, coordinator.permissionState.value)
    }

    @Test
    fun `onPermissionResult denied without rationale resolves to PermanentlyDenied`() {
        val coordinator = PermissionCoordinator()
        coordinator.onPermissionResult(
            coarseGranted = false,
            fineGranted = false,
            shouldShowRationale = false
        )
        assertEquals(PermissionState.PermanentlyDenied, coordinator.permissionState.value)
    }

    @Test
    fun `checkPermission after request initiated treats lack of rationale as PermanentlyDenied`() {
        val coordinator = PermissionCoordinator()
        coordinator.markRequestInitiated()
        coordinator.checkPermission(
            hasCoarse = false,
            hasFine = false,
            shouldShowRationale = false
        )
        assertEquals(PermissionState.PermanentlyDenied, coordinator.permissionState.value)
    }

    @Test
    fun `reset restores state to NotDetermined and clears request history`() {
        val coordinator = PermissionCoordinator()
        coordinator.onPermissionResult(
            coarseGranted = false,
            fineGranted = false,
            shouldShowRationale = false
        )
        assertEquals(PermissionState.PermanentlyDenied, coordinator.permissionState.value)

        coordinator.reset()
        assertEquals(PermissionState.NotDetermined, coordinator.permissionState.value)

        coordinator.checkPermission(
            hasCoarse = false,
            hasFine = false,
            shouldShowRationale = false
        )
        assertEquals(PermissionState.NotDetermined, coordinator.permissionState.value)
    }
}
