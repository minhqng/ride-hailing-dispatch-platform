package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.data.remote.dto.PickupChallengeDto
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wire-to-domain proofs for the A-W12 rider PickupChallenge
 * (`GET /rides/{tripId}/pickup-challenge`).
 *
 * The clear PIN is an in-memory secret: this boundary must preserve it
 * verbatim once, while the domain type decides whether it may be displayed.
 */
class PickupChallengeMapperTest {

    @Test
    fun `valid dto maps every field to the domain contract`() {
        val dto = PickupChallengeDto(
            challengeId = "challenge-1",
            pin = "123456",
            expiresAt = "2099-12-31T23:59:59Z",
            state = "ACTIVE"
        )

        val domain = PickupChallengeMapper.toDomain(dto)

        assertEquals("challenge-1", domain.challengeId)
        assertEquals("123456", domain.pin)
        assertEquals("2099-12-31T23:59:59Z", domain.expiresAt)
        assertEquals("ACTIVE", domain.state)
        assertTrue(domain.isUsableState)
        assertTrue(domain.hasCanonicalPinShape)
        assertFalse(domain.isExpiredAt(0L))
    }

    @Test
    fun `non-digit or short pin never has canonical shape`() {
        listOf("12345", "1234567", "12a456", "12 456", "").forEach { invalid ->
            val domain = PickupChallengeMapper.toDomain(
                PickupChallengeDto("c", invalid, "2099-12-31T23:59:59Z", "ACTIVE")
            )
            assertFalse("PIN '$invalid' must not be displayable", domain.hasCanonicalPinShape)
        }
    }

    @Test
    fun `inactive challenge is not usable even with a canonical pin`() {
        val domain = PickupChallengeMapper.toDomain(
            PickupChallengeDto("c", "123456", "2099-12-31T23:59:59Z", "REVOKED")
        )
        assertTrue(domain.hasCanonicalPinShape)
        assertFalse(domain.isUsableState)
    }

    @Test
    fun `unparseable expiry fails closed as expired`() {
        val domain = PickupChallengeMapper.toDomain(
            PickupChallengeDto("c", "123456", "not-a-timestamp", "ACTIVE")
        )
        assertTrue(domain.isExpiredAt(0L))
    }

    @Test(expected = SerializationException::class)
    fun `missing pin on the wire is a decode failure not a blank pin`() {
        HttpClientFactory.defaultJson.decodeFromString<PickupChallengeDto>(
            """
            {
              "challengeId": "c",
              "expiresAt": "2099-12-31T23:59:59Z",
              "state": "ACTIVE"
            }
            """.trimIndent()
        )
    }
}
