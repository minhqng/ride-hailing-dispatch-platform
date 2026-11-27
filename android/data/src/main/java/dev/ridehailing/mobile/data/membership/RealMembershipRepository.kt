package dev.ridehailing.mobile.data.membership

import dev.ridehailing.mobile.data.remote.mapper.ErrorEnvelopeMapper
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.membership.MembershipRepository
import dev.ridehailing.mobile.domain.membership.RiderMembership
import java.io.IOException
import kotlinx.coroutines.CancellationException

/**
 * Production [MembershipRepository] backed by `GET /membership/me`.
 *
 * The read is non-mutating, so transient transport failures map with
 * `isMutating = false`; HTTP failures flow through the same canonical
 * [ErrorEnvelopeMapper] used by RealTripRepository, preserving typed
 * `UNAUTHENTICATED` / `FORBIDDEN` / `INFRASTRUCTURE_ERROR` semantics.
 */
class RealMembershipRepository(
    private val membershipApiService: MembershipApiService
) : MembershipRepository {

    override suspend fun getMine(): Result<RiderMembership> {
        return try {
            val response = membershipApiService.getMine()
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.success(MembershipMapper.toDomain(body))
            } else {
                Result.failure(
                    AppErrorException(
                        ErrorEnvelopeMapper.mapHttpError(
                            statusCode = if (response.isSuccessful) 503 else response.code(),
                            rawBody = response.errorBody()?.string(),
                            isMutating = false
                        )
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(
                AppErrorException(ErrorEnvelopeMapper.mapNetworkException(e, isMutating = false), e)
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
