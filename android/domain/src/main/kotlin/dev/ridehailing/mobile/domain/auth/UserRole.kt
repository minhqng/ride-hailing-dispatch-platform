package dev.ridehailing.mobile.domain.auth

/**
 * Authoritative user roles recognized by the platform.
 * Single APK serves both Rider and Driver roles; role authority belongs to Identity.
 */
enum class UserRole {
    RIDER,
    DRIVER
}
