package dev.ridehailing.mobile.presentation.driver.trip

import dev.ridehailing.mobile.domain.trip.PickupVerificationState

/**
 * Presentation mapping for the canonical pickup verification states (D-W12-04).
 *
 * These labels are reachable only from explicitly typed outcomes. The production
 * VerifyPickupPin transport and challenge refetch do not exist yet, so no HTTP
 * status is translated here and the screen exposes no verification action.
 */
enum class PickupVerificationUiStatus {
    EDITING,
    SUBMITTING,
    VERIFIED,
    WRONG,
    EXPIRED,
    REVOKED,
    REFRESHING
}

data class PickupVerificationPresentation(
    val status: PickupVerificationUiStatus,
    val chipLabel: String,
    val supportingText: String,
    val acceptsPinEntry: Boolean,
    val isVerified: Boolean
)

fun PickupVerificationState.toPresentation(): PickupVerificationPresentation = when (this) {
    PickupVerificationState.Unverified -> PickupVerificationPresentation(
        status = PickupVerificationUiStatus.EDITING,
        chipLabel = "Unverified",
        supportingText = "Enter the rider's pickup PIN to verify before starting.",
        acceptsPinEntry = true,
        isVerified = false
    )
    PickupVerificationState.Verifying -> PickupVerificationPresentation(
        status = PickupVerificationUiStatus.SUBMITTING,
        chipLabel = "Unverified",
        supportingText = "Verifying the pickup PIN with the dispatch service…",
        acceptsPinEntry = false,
        isVerified = false
    )
    is PickupVerificationState.Verified -> PickupVerificationPresentation(
        status = PickupVerificationUiStatus.VERIFIED,
        chipLabel = "Verified",
        supportingText = "Pickup verified for the current assignment.",
        acceptsPinEntry = false,
        isVerified = true
    )
    is PickupVerificationState.Failed -> PickupVerificationPresentation(
        status = PickupVerificationUiStatus.WRONG,
        chipLabel = "Unverified",
        supportingText = "The pickup PIN was not accepted. Ask the rider for the current PIN.",
        acceptsPinEntry = true,
        isVerified = false
    )
    PickupVerificationState.Expired -> PickupVerificationPresentation(
        status = PickupVerificationUiStatus.EXPIRED,
        chipLabel = "Unverified",
        supportingText = "The pickup PIN expired. Ask the rider to refresh the code.",
        acceptsPinEntry = false,
        isVerified = false
    )
    PickupVerificationState.Revoked -> PickupVerificationPresentation(
        status = PickupVerificationUiStatus.REVOKED,
        chipLabel = "Unverified",
        supportingText = "This pickup PIN is no longer valid for the current assignment.",
        acceptsPinEntry = false,
        isVerified = false
    )
    PickupVerificationState.Refreshing -> PickupVerificationPresentation(
        status = PickupVerificationUiStatus.REFRESHING,
        chipLabel = "Unverified",
        supportingText = "Checking the current pickup verification status…",
        acceptsPinEntry = false,
        isVerified = false
    )
}
