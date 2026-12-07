package dev.ridehailing.mobile.domain.auth

/**
 * Authoritative personal information for the signed-in account
 * (`GET /auth/session`, `PATCH /auth/me`).
 *
 * [accountId] is the stable login identity and is never editable; [phone] is a
 * mutable contact value that the server keeps unique across accounts.
 * [approved] and [role] are server-owned operational state — profile editing
 * must never change them.
 */
data class AccountProfile(
    val accountId: String,
    val role: UserRole,
    val displayName: String? = null,
    val phone: String? = null,
    val approved: Boolean = false,
    val disabled: Boolean = false
)

/**
 * One validated personal-information edit.
 *
 * A null field means "leave unchanged"; [clearDisplayName]/[clearPhone] express
 * an explicit removal so a blank draft is never confused with an omitted one.
 */
data class AccountProfileUpdate(
    val displayName: String? = null,
    val phone: String? = null,
    val clearDisplayName: Boolean = false,
    val clearPhone: Boolean = false
) {
    val hasChanges: Boolean
        get() = clearDisplayName || clearPhone || displayName != null || phone != null
}
