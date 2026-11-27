package dev.ridehailing.mobile.data.membership

import retrofit2.Response
import retrofit2.http.GET

/** Rider-authenticated membership read from the Trip gateway. */
interface MembershipApiService {
    @GET("membership/me")
    suspend fun getMine(): Response<RiderMembershipDto>
}
