package dev.ridehailing.mobile.presentation.rider.account

import dev.ridehailing.mobile.domain.auth.AccountProfile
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

/**
 * Fills a profile whose server name is missing with the composition-supplied
 * session name, so the "Họ và tên" row never reads "Chưa cập nhật" beside a
 * hero that already shows the known name. A blank fallback is never used and
 * no brand label is ever written into a person's profile.
 */
internal fun accountProfileWithFallbackName(
    profile: AccountProfile,
    fallbackName: String?
): AccountProfile {
    if (!profile.displayName.isNullOrBlank()) return profile
    val fallback = fallbackName?.trim().orEmpty()
    if (fallback.isEmpty()) return profile
    return profile.copy(displayName = fallback)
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
    riderAccountIdentifierOrNull(membership) ?: AccountIdentifierUnavailable

/**
 * The membership id when it is safe to show as a user-facing code.
 *
 * An email address or an opaque UUID-style internal id is not a membership
 * code; presenting one leaks the sign-in identity. Such rows are hidden
 * instead of relabelled with a made-up code.
 */
internal fun riderAccountIdentifierOrNull(membership: RiderMembershipUiState?): String? =
    (membership as? RiderMembershipUiState.Content)
        ?.data
        ?.riderId
        ?.trim()
        ?.takeIf(::isUserFacingIdentifier)

/**
 * True only when [raw] can be shown as a human-facing code. Emails and
 * UUID-shaped internal identifiers are never user-facing codes.
 */
internal fun isUserFacingIdentifier(raw: String?): Boolean {
    val value = raw?.trim().orEmpty()
    if (value.isEmpty()) return false
    if (value.contains('@')) return false
    if (INTERNAL_UUID.matches(value)) return false
    return true
}

private val INTERNAL_UUID = Regex(
    "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
)
