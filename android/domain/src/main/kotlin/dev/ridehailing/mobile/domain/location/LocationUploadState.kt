package dev.ridehailing.mobile.domain.location

/**
 * Domain-level telemetry upload status model (D-W05-02, D-W05-04, docs/02 §7.7).
 *
 * Classification: PROPOSED_D_DOMAIN_DECISION
 *
 * Invariants:
 * - Strictly distinguishes local in-memory buffering/unavailability from remote backend confirmation.
 * - Does NOT contain a fake "Delivered" state because remote delivery requires explicit backend ack.
 */
sealed interface LocationUploadState {
    data object Idle : LocationUploadState

    data class Buffering(
        val count: Int
    ) : LocationUploadState {
        init {
            require(count >= 0) { "Buffered count must be non-negative, got: $count" }
        }
    }

    data class Unavailable(
        val reason: String = "Location upload service is currently unavailable."
    ) : LocationUploadState

    data class Failed(
        val message: String,
        /**
         * True when the backend terminally refused the sample (HTTP 4xx such
         * as 409 STALE_COMMAND), or when the local session identity is no
         * longer current enough to send. Retrying cannot help: the session
         * must be recovered before another sample can be accepted.
         */
        val terminal: Boolean = false
    ) : LocationUploadState
}
