package dev.ridehailing.mobile.domain.trip

import dev.ridehailing.mobile.domain.map.GeoPoint

/**
 * Pure domain representation of a Trip snapshot (docs/01 §4, docs/05D §18).
 * Transformed from remote DTOs or fixtures; carries no framework or network serialization annotations.
 */
data class TripSnapshot(
    val tripId: String,
    val state: String,
    val statusVersion: Long,
    val pickup: GeoPoint,
    val dropoff: GeoPoint,
    val fareAmountMinor: Long,
    val fareCurrency: String,
    val matchingRound: Int,
    val createdAt: String,
    val lastUpdatedAt: String
)
