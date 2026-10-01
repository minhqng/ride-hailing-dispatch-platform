package dev.ridehailing.mobile.navigation

import kotlinx.serialization.Serializable

/**
 * Type-safe navigation route representations for the root navigation skeleton.
 *
 * Implements D-W02-01 canonical route representation via @Serializable objects.
 * Supersedes legacy string-based route constants with compile-time type-safe destinations.
 * No route arguments are required by current destinations. Role resolution is deferred to D-W02-02.
 */

@Serializable
data object FoundationRoute

@Serializable
data object AuthGraphRoute

@Serializable
data object AuthRootRoute

@Serializable
data object RiderGraphRoute

@Serializable
data object RiderRootRoute

@Serializable
data object DriverGraphRoute

@Serializable
data object DriverRootRoute
