package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.PickupChallengeDto
import dev.ridehailing.mobile.domain.trip.PickupChallenge

/**
 * Maps the authenticated PickupChallenge wire response to the pure domain
 * contract. The PIN crosses this boundary once and stays in memory only.
 */
object PickupChallengeMapper {
    fun toDomain(dto: PickupChallengeDto): PickupChallenge = PickupChallenge(
        challengeId = dto.challengeId,
        pin = dto.pin,
        expiresAt = dto.expiresAt,
        state = dto.state
    )
}
