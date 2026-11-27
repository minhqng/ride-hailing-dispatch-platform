package dev.ridehailing.mobile.data.quote

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.POST

/** Rider-authenticated price lock from the Trip gateway. */
interface QuoteApiService {
    @POST("quotes")
    suspend fun getQuote(@Body body: CreateQuoteRequestDto): Response<RideQuoteDto>
}
