package dev.ridehailing.mobile.domain.driver

/**
 * Authoritative business domain status for a Driver .
 *
 * Invariants:
 * - Pure business state model; strictly independent of HTTP wire serialization.
 * - Legal transitions are governed by server authority (DriverAggregate).
 */
enum class DriverStatus {
    OFFLINE,
    AVAILABLE,
    RESERVED,
    ON_TRIP
}
