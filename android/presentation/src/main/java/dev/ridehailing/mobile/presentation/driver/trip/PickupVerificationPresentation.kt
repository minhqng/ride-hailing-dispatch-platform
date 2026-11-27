package dev.ridehailing.mobile.presentation.driver.trip

import dev.ridehailing.mobile.domain.trip.PickupVerificationState

/**
 * Presentation mapping for the canonical pickup verification states (D-W12-04).
 *
 * These labels are reachable only from typed server outcomes produced by the
 * authenticated verify transport. The screen never invents a verified state.
 */
enum class PickupVerificationUiStatus {
    EDITING,
    SUBMITTING,
    VERIFIED,
    WRONG,
    LOCKED,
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
        chipLabel = "Chưa xác minh",
        supportingText = "Nhập mã PIN của hành khách để xác minh trước khi bắt đầu.",
        acceptsPinEntry = true,
        isVerified = false
    )
    PickupVerificationState.Verifying -> PickupVerificationPresentation(
        status = PickupVerificationUiStatus.SUBMITTING,
        chipLabel = "Chưa xác minh",
        supportingText = "Đang xác minh mã PIN với dịch vụ điều phối…",
        acceptsPinEntry = false,
        isVerified = false
    )
    is PickupVerificationState.Verified -> PickupVerificationPresentation(
        status = PickupVerificationUiStatus.VERIFIED,
        chipLabel = "Đã xác minh",
        supportingText = "Đã xác minh mã PIN cho chuyến hiện tại.",
        acceptsPinEntry = false,
        isVerified = true
    )
    is PickupVerificationState.Failed -> PickupVerificationPresentation(
        status = PickupVerificationUiStatus.WRONG,
        chipLabel = "Chưa xác minh",
        supportingText = "Mã PIN không được chấp nhận. Hãy hỏi hành khách mã PIN hiện tại.",
        acceptsPinEntry = true,
        isVerified = false
    )
    is PickupVerificationState.Locked -> PickupVerificationPresentation(
        status = PickupVerificationUiStatus.LOCKED,
        chipLabel = "Chưa xác minh",
        supportingText = "Mã PIN đã bị khóa tạm thời do nhập sai quá nhiều lần.",
        acceptsPinEntry = false,
        isVerified = false
    )
    PickupVerificationState.Expired -> PickupVerificationPresentation(
        status = PickupVerificationUiStatus.EXPIRED,
        chipLabel = "Chưa xác minh",
        supportingText = "Mã PIN đã hết hạn. Hãy đề nghị hành khách làm mới mã.",
        acceptsPinEntry = false,
        isVerified = false
    )
    PickupVerificationState.Revoked -> PickupVerificationPresentation(
        status = PickupVerificationUiStatus.REVOKED,
        chipLabel = "Chưa xác minh",
        supportingText = "Mã PIN không còn hiệu lực cho chuyến hiện tại.",
        acceptsPinEntry = false,
        isVerified = false
    )
    PickupVerificationState.Refreshing -> PickupVerificationPresentation(
        status = PickupVerificationUiStatus.REFRESHING,
        chipLabel = "Chưa xác minh",
        supportingText = "Đang kiểm tra trạng thái xác minh mã PIN…",
        acceptsPinEntry = false,
        isVerified = false
    )
}
