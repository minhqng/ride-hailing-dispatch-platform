package dev.ridehailing.mobile.presentation.rider.account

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
