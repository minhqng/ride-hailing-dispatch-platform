package dev.ridehailing.mobile.di

/**
 * Application-scoped dependency container.
 *
 * Single manual composition boundary owned by [dev.ridehailing.mobile.RideHailingApp].
 * Application-wide dependencies (HTTP client, DataStore, repositories) will be
 * wired here as feature owners introduce them in subsequent milestones.
 */
class AppContainer
