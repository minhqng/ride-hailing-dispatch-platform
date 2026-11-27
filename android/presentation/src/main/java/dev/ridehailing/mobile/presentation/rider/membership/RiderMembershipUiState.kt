package dev.ridehailing.mobile.presentation.rider.membership

import dev.ridehailing.mobile.domain.membership.RiderMembership

/**
 * Screen state for the Rider membership section.
 * [Error] never carries a tier: the section must not fabricate membership
 * when the canonical read fails. [Unauthenticated] is terminal for this
 * section until the auth owner establishes a new session.
 */
sealed interface RiderMembershipUiState {
    data object Loading : RiderMembershipUiState

    data class Content(val data: RiderMembership) : RiderMembershipUiState

    data class Error(
        val message: String,
        val retryable: Boolean
    ) : RiderMembershipUiState

    data object Unauthenticated : RiderMembershipUiState
}
