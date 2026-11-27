package dev.ridehailing.mobile.data.chat

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * Rider- or Driver-authenticated Trip chat endpoints. The authenticated
 * caller is identified by the shared credential interceptor, never by the
 * request body.
 */
interface ChatApiService {

    @GET("rides/{tripId}/messages")
    suspend fun getMessages(
        @Path("tripId") tripId: String,
        @Query("afterId") afterId: String?,
        @Query("limit") limit: Int
    ): Response<ChatMessagesPageDto>

    @POST("rides/{tripId}/messages")
    suspend fun sendMessage(
        @Path("tripId") tripId: String,
        @Body body: SendChatMessageRequestDto
    ): Response<ChatMessageDto>

    @POST("rides/{tripId}/messages/read")
    suspend fun markRead(
        @Path("tripId") tripId: String,
        @Body body: MarkChatReadRequestDto
    ): Response<ChatReadReceiptDto>

    @GET("rides/{tripId}/messages/unread")
    suspend fun getUnread(
        @Path("tripId") tripId: String
    ): Response<ChatUnreadDto>
}
