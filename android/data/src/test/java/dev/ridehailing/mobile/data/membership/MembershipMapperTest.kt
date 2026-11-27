package dev.ridehailing.mobile.data.membership

import dev.ridehailing.mobile.data.remote.mapper.ErrorEnvelopeMapper
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.membership.MembershipTier
import java.time.Instant
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

class MembershipMapperTest {

    private fun benefits() = MembershipBenefitsDto(
        discountPercent = 5,
        discountBps = 500,
        maxDiscountMinor = 50_000L
    )

    private fun stats() = MembershipStatsDto(
        from = "2026-10-28T00:00:00Z",
        to = "2026-11-27T00:00:00Z",
        windowDays = 30,
        completedTrips = 12,
        spendMinor = 1_250_000L
    )

    private fun dto(
        tier: String = "GOLD",
        nextTier: String? = "PLATINUM",
        progress: MembershipProgressDto? = null,
        updatedAt: String = "2026-11-27T08:00:00Z"
    ) = RiderMembershipDto(
        riderId = "rider-1",
        tier = tier,
        isOverride = false,
        benefits = benefits(),
        stats = stats(),
        nextTier = nextTier,
        progress = progress,
        updatedAt = updatedAt
    )

    @Test
    fun `all server tiers map verbatim`() {
        val expected = mapOf(
            "BRONZE" to MembershipTier.BRONZE,
            "SILVER" to MembershipTier.SILVER,
            "GOLD" to MembershipTier.GOLD,
            "PLATINUM" to MembershipTier.PLATINUM
        )
        expected.forEach { (wire, tier) ->
            assertEquals(tier, MembershipMapper.toDomain(dto(tier = wire)).tier)
        }
    }

    @Test
    fun `null next tier and progress stay null`() {
        val membership = MembershipMapper.toDomain(
            dto(tier = "PLATINUM", nextTier = null, progress = null)
        )

        assertEquals(MembershipTier.PLATINUM, membership.tier)
        assertNull(membership.nextTier)
        assertNull(membership.progress)
    }

    @Test
    fun `progress maps every server field`() {
        val progress = MembershipProgressDto(
            nextTier = "PLATINUM",
            tripsRequired = 40,
            spendRequiredMinor = 4_000_000L,
            tripsRemaining = 28,
            spendRemainingMinor = 2_750_000L,
            tripsProgressPercent = 30.0,
            spendProgressPercent = 31.25,
            overallProgressPercent = 30.6
        )

        val membership = MembershipMapper.toDomain(dto(progress = progress))

        assertEquals(MembershipTier.GOLD, membership.tier)
        assertEquals(MembershipTier.PLATINUM, membership.nextTier)
        assertEquals(MembershipTier.PLATINUM, membership.progress?.nextTier)
        assertEquals(40, membership.progress?.tripsRequired)
        assertEquals(4_000_000L, membership.progress?.spendRequiredMinor)
        assertEquals(28, membership.progress?.tripsRemaining)
        assertEquals(2_750_000L, membership.progress?.spendRemainingMinor)
        assertEquals(30.0, membership.progress?.tripsProgressPercent ?: -1.0, 0.0)
        assertEquals(31.25, membership.progress?.spendProgressPercent ?: -1.0, 0.0)
        assertEquals(30.6, membership.progress?.overallProgressPercent ?: -1.0, 0.0)
    }

    @Test
    fun `fractional seconds and numeric offset are accepted`() {
        val membership = MembershipMapper.toDomain(
            dto(updatedAt = "2026-11-27T08:00:00.1234567+07:00")
        )

        assertEquals(Instant.parse("2026-11-27T01:00:00.1234567Z"), membership.updatedAt)
    }

    @Test
    fun `unknown tier fails closed instead of defaulting`() {
        val failure = runCatching { MembershipMapper.toDomain(dto(tier = "DIAMOND")) }

        assertTrue(failure.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `error envelope maps authenticated failure`() {
        val error = ErrorEnvelopeMapper.mapHttpError(
            statusCode = 401,
            rawBody = """{"code":"UNAUTHENTICATED","message":"Authentication is required.","retryDirective":"REAUTH_OR_USER_ACTION","resourceId":null,"correlationId":"corr"}"""
        )

        assertTrue(error is AppError.Auth)
    }

    @Test
    fun `repository maps an unauthenticated response to a typed Auth failure`() = runTest {
        val api = FakeMembershipApi {
            Response.error(
                401,
                """{"code":"UNAUTHENTICATED","message":"Authentication is required.","retryDirective":"REAUTH_OR_USER_ACTION"}"""
                    .toResponseBody("application/json".toMediaType())
            )
        }

        val result = RealMembershipRepository(api).getMine()

        assertTrue(result.isFailure)
        val error = (result.exceptionOrNull() as? AppErrorException)?.error
        assertTrue(error is AppError.Auth)
    }

    @Test
    fun `repository maps a successful response to domain`() = runTest {
        val api = FakeMembershipApi { Response.success(dto(tier = "GOLD")) }

        val membership = RealMembershipRepository(api).getMine().getOrThrow()

        assertEquals(MembershipTier.GOLD, membership.tier)
        assertEquals(5, membership.benefits.discountPercent)
        assertEquals(50_000L, membership.benefits.maxDiscountMinor)
    }

    private class FakeMembershipApi(
        private val response: () -> Response<RiderMembershipDto>
    ) : MembershipApiService {
        override suspend fun getMine(): Response<RiderMembershipDto> = response()
    }
}
