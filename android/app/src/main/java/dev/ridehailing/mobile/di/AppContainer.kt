package dev.ridehailing.mobile.di

/**
 * Minimal application composition container for `:app`.
 * Serves as the manual dependency wiring home for future repositories and platform adapters.
 */
interface AppContainer

/**
 * Default implementation of [AppContainer] instantiated at application startup.
 */
class DefaultAppContainer : AppContainer
