package dev.ridehailing.mobile.presentation.rider.account

import dev.ridehailing.mobile.presentation.rider.membership.RiderMembershipUiState

/**
 * Display helpers for the account header. They only format the session name
 * the composition supplies; when the backend has not supplied one, the screen
 * shows the brand fallback instead of inventing a person.
 */
internal fun accountDisplayName(displayName: String?): String {
    val trimmed = displayName?.trim().orEmpty()
    return trimmed.ifEmpty { "Tài khoản TỚI" }
}

internal fun accountInitials(displayName: String?): String {
    val trimmed = displayName?.trim().orEmpty()
    if (trimmed.isEmpty()) return "TỚI"
    val words = trimmed.split(Regex("\\s+")).filter { it.isNotBlank() }
    val initials = words
        .take(2)
        .mapNotNull { it.firstOrNull()?.toString() }
        .joinToString("")
    return initials.ifEmpty { "TỚI" }.uppercase()
}

/** Rendered when no authoritative identity value exists for this session. */
internal const val AccountIdentifierUnavailable: String = "Máy chủ chưa cung cấp"

/**
 * Rendered for a field the client has no contract for at all. Distinct from
 * [AccountIdentifierUnavailable]: nothing is pending, the value simply does not
 * exist in this build's session/profile surface.
 */
internal const val AccountContactUnavailable: String = "Chưa có trong phiên này"

/**
 * The only account identifier the Rider graph can prove: the `riderId` the
 * server returns on the canonical membership read (`GET /membership/me`).
 *
 * `SessionState.Authenticated` carries the role alone and `AuthRepository`
 * exposes no profile projection, so nothing else may be printed here. A
 * loading, errored or unauthenticated membership read yields the explicit
 * unavailable copy instead of an invented id, email, phone or plate.
 */
internal fun riderAccountIdentifier(membership: RiderMembershipUiState?): String =
    (membership as? RiderMembershipUiState.Content)
        ?.data
        ?.riderId
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: AccountIdentifierUnavailable
