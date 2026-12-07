package dev.ridehailing.mobile.data.config

/**
 * Transport configuration for backend communication (docs/02 §13).
 *
 * Rules:
 * - Base URL and endpoint configurations are platform/transport concerns owned by :data.
 * - [gatewayBaseUrl] has NO development default. A build that does not inject a real endpoint
 *   gets [UNCONFIGURED_GATEWAY_BASE_URL], a reserved, guaranteed non-resolvable sentinel: it is
 *   a valid Retrofit base URL (so composition can be unit-tested without a network) that can
 *   never reach a developer machine. It is a fail-closed placeholder, not a fallback endpoint.
 * - Every build type injects the real value explicitly (`BuildConfig.GATEWAY_BASE_URL`),
 *   produced by the per-build-type `buildConfigField` declarations in `:app`'s build script.
 * - Debug builds point at [DEFAULT_EMULATOR_GATEWAY_URL], which the `debug` build type injects.
 *   That constant is retained as the single documented debug-only literal; it is not a default
 *   for [gatewayBaseUrl] and no release code path can reach it.
 * - Release builds must be configured with a real, secure HTTPS gateway base URL; a
 *   distributable release refuses to build without one (see the distribution endpoint
 *   contract in `android/app/build.gradle.kts`). Release builds never fall back to fixtures.
 */
data class TransportConfig(
    // Never defaulted to a host: an unconfigured transport fails closed instead of silently
    // connecting somewhere. See UNCONFIGURED_GATEWAY_BASE_URL.
    val gatewayBaseUrl: String = UNCONFIGURED_GATEWAY_BASE_URL,
    val isDebug: Boolean = false,
    val useFixtures: Boolean = false,
    val connectTimeoutSeconds: Long = 10L,
    val readTimeoutSeconds: Long = 10L,
    val writeTimeoutSeconds: Long = 10L
) {
    companion object {
        /**
         * "No endpoint configured." `.invalid` is reserved by RFC 2606 and never resolves, so a
         * build that forgot to inject an endpoint cannot send traffic anywhere — it fails at the
         * first request instead of talking to a development host. A distributable release is
         * blocked at build time long before this value could be shipped.
         */
        const val UNCONFIGURED_GATEWAY_BASE_URL = "https://unconfigured.invalid/"

        /**
         * Local Docker Gateway mapped to port 8080 in compose.yaml (GATEWAY_PORT=8080).
         *
         * DEBUG CONSTRUCTION ONLY. 10.0.2.2 is the Android emulator's alias for the host
         * loopback and is meaningless, and unusable, in a distributed build. The `debug` build
         * type injects this same value through `buildConfigField`; it is deliberately NOT a
         * default for [gatewayBaseUrl], and nothing in a release variant can reach it.
         */
        const val DEFAULT_EMULATOR_GATEWAY_URL = "http://10.0.2.2:8080/"
    }
}
