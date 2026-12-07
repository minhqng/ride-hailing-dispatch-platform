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
    val writeTimeoutSeconds: Long = 10L,
    /**
     * Read bound for the Trip snapshot Server-Sent Events call, which is a
     * different traffic shape from a request/response call.
     *
     * See [DEFAULT_EVENT_STREAM_READ_TIMEOUT_SECONDS] for why it must not be
     * [readTimeoutSeconds]. It is a separate field rather than a hidden
     * constant so the wire bound stays visible where every other transport
     * bound lives.
     */
    val eventStreamReadTimeoutSeconds: Long = DEFAULT_EVENT_STREAM_READ_TIMEOUT_SECONDS
) {
    companion object {
        /**
         * 45 s: three server heartbeat intervals with headroom.
         *
         * The snapshot stream is idle whenever the Trip is idle, and the only
         * traffic then is the server heartbeat every 15 s
         * (`backend/src/Services/Trip/Api/TripSnapshotStream.cs:31`). An
         * ordinary request/response read bound ([readTimeoutSeconds], 10 s) is
         * shorter than one heartbeat, so reusing it kills a healthy stream with
         * an [java.io.IOException] on every quiet Trip and forces a reconnect
         * loop. Conversely the bound must stay finite: an unbounded read would
         * leave a dead socket (or a silently dropped network) hanging for the
         * life of the screen with no reconnect and no polling fallback. Three
         * missed heartbeats is therefore the smallest margin that tolerates
         * normal jitter while still detecting a dead socket.
         */
        const val DEFAULT_EVENT_STREAM_READ_TIMEOUT_SECONDS = 45L

        /** Documented server heartbeat interval the stream bound must exceed. */
        const val SERVER_EVENT_HEARTBEAT_SECONDS = 15L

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
