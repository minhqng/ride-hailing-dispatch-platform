package dev.ridehailing.mobile.domain.driver.offer

/**
 * Minimal domain reference to an active driver offer (D-W06-01).
 *
 * Classification: PROPOSED_D_INTERNAL_MODEL_NOT_WIRE_DTO
 *
 * Invariants:
 * - [tripId] must be non-blank.
 * - Represents a local domain resource reference for query and navigation correlation.
 * - Does NOT claim to be a wire DTO and carries NO business authority.
 */
data class DriverOfferRef(
    val tripId: String
) {
    init {
        require(tripId.isNotBlank()) { "tripId must not be blank" }
    }
}
