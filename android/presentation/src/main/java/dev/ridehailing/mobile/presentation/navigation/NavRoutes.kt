package dev.ridehailing.mobile.presentation.navigation

import kotlinx.serialization.Serializable

/**
 * Type-safe navigation routes for Member D mobile platform (D-W02-01, docs/05D §6.3).
 *
 * Rules:
 * - Graph roots and argumentless destinations are modeled as @Serializable data objects.
 * - Destinations with identity carry primitive stable IDs only (ARCH-RH-006).
 * - Never pass mutable aggregate domain entities (Trip, Driver, authoritative snapshots).
 */

// Root Navigation Graphs
@Serializable
data object AuthGraph

@Serializable
data object RiderGraph

@Serializable
data object DriverGraph

// Screen Destinations (docs/05D §6.3 D-W02-01)
@Serializable
data object Login

@Serializable
data object RiderHome

@Serializable
data object RiderBooking

@Serializable
data object RiderTripHistory

@Serializable
data object RiderPromotions

@Serializable
data object RiderAccount

@Serializable
data object RiderAbout

@Serializable
data class RiderTrip(val tripId: String)

/** Rider post-trip receipt + one rating/tip write for a COMPLETED Trip. */
@Serializable
data class RiderTripComplete(val tripId: String)

@Serializable
data object DriverHome

@Serializable
data object DriverTrips

@Serializable
data object DriverIncome

@Serializable
data object DriverAccount

@Serializable
data object DriverAbout

@Serializable
data class DriverOffer(val tripId: String)

@Serializable
data class DriverTrip(val tripId: String)

@Serializable
data class TripDetail(val tripId: String)

/** Shared Rider/Driver Trip chat destination; only the stable tripId travels. */
@Serializable
data class TripChat(val tripId: String)
