package dev.ridehailing.mobile.presentation.platform.permission

import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.PermissionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Presentation coordinator for runtime location permission state (D-W04-02).
 *
 * Rules:
 * - Accurately differentiates [PermissionState.NotDetermined] from [PermissionState.PermanentlyDenied]
 *   by tracking whether a request was previously initiated.
 * - Resolves precise vs approximate location precision levels.
 * - Handles rationale presentation and settings redirect state.
 */
class PermissionCoordinator(
    initialState: PermissionState = PermissionState.NotDetermined
) {
    private val _permissionState = MutableStateFlow(initialState)
    val permissionState: StateFlow<PermissionState> = _permissionState.asStateFlow()

    private var hasRequestedOnce: Boolean = false

    fun checkPermission(
        hasCoarse: Boolean,
        hasFine: Boolean,
        shouldShowRationale: Boolean
    ) {
        _permissionState.value = when {
            hasFine -> PermissionState.Granted(LocationPrecision.PRECISE)
            hasCoarse -> PermissionState.Granted(LocationPrecision.APPROXIMATE)
            !hasRequestedOnce -> PermissionState.NotDetermined
            shouldShowRationale -> PermissionState.Denied
            else -> PermissionState.PermanentlyDenied
        }
    }

    fun onPermissionResult(
        coarseGranted: Boolean,
        fineGranted: Boolean,
        shouldShowRationale: Boolean
    ) {
        hasRequestedOnce = true
        _permissionState.value = when {
            fineGranted -> PermissionState.Granted(LocationPrecision.PRECISE)
            coarseGranted -> PermissionState.Granted(LocationPrecision.APPROXIMATE)
            shouldShowRationale -> PermissionState.Denied
            else -> PermissionState.PermanentlyDenied
        }
    }

    fun markRequestInitiated() {
        hasRequestedOnce = true
    }

    fun reset() {
        hasRequestedOnce = false
        _permissionState.value = PermissionState.NotDetermined
    }
}
