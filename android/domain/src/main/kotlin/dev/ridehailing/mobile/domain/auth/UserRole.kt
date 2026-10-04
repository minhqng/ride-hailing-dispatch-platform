package dev.ridehailing.mobile.domain.auth

/**
 * Authoritative user roles recognized by the platform (docs/00 §2.2, docs/01 §1.1).
 * Single APK serves both Rider and Driver roles; role authority belongs to Identity.
 */
enum class UserRole {
    RIDER,
    DRIVER
}
