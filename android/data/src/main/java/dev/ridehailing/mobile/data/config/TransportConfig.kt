package dev.ridehailing.mobile.data.config

/**
 * Transport configuration for backend communication (docs/02 §13).
 *
 * Rules:
 * - Base URL and endpoint configurations are platform/transport concerns owned by :data.
 * - In debug builds, [DEFAULT_EMULATOR_GATEWAY_URL] connects to the local Gateway mapped to port 8080 in compose.yaml.
 * - 10.0.2.2 is valid strictly for the Android emulator host alias; it must not be treated as a production URL.
 * - Release builds must configure a real, secure HTTPS gateway base URL; release builds never fall back to fixtures.
 */
data class TransportConfig(
    val gatewayBaseUrl: String = DEFAULT_EMULATOR_GATEWAY_URL,
    val isDebug: Boolean = false,
    val useFixtures: Boolean = false,
    val connectTimeoutSeconds: Long = 10L,
    val readTimeoutSeconds: Long = 10L,
    val writeTimeoutSeconds: Long = 10L
) {
    companion object {
        // Local Docker Gateway mapped to port 8080 in compose.yaml (GATEWAY_PORT=8080)
        const val DEFAULT_EMULATOR_GATEWAY_URL = "http://10.0.2.2:8080/"
    }
}
