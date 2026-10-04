package dev.ridehailing.mobile.data.config

/**
 * Transport configuration for backend communication.
 * Base URL and endpoint configurations are platform/transport concerns owned by :data (docs/02 §13).
 * Consumed by future W3 HTTP clients; zero networking libraries or calls are made in W2.
 */
data class TransportConfig(
    val gatewayBaseUrl: String = DEFAULT_GATEWAY_URL,
    val isDebug: Boolean = true
) {
    companion object {
        // Standard Android emulator loopback host for local gateway (docs/00 §12, docs/02 §13)
        const val DEFAULT_GATEWAY_URL = "http://10.0.2.2:5000"
    }
}
