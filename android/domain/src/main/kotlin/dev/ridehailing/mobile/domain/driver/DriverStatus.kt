package dev.ridehailing.mobile.domain.driver

/**
 * Authoritative business domain status for a Driver (docs/01 §3.1, Member B DriverStatus.cs).
 *
 * Classification: FROZEN_BUSINESS_DOMAIN_SEMANTICS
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
