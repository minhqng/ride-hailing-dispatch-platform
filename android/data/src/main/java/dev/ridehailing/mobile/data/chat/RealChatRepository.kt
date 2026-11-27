package dev.ridehailing.mobile.data.chat

import dev.ridehailing.mobile.data.remote.mapper.ErrorEnvelopeMapper
import dev.ridehailing.mobile.domain.chat.ChatMessage
import dev.ridehailing.mobile.domain.chat.ChatMessagesPage
import dev.ridehailing.mobile.domain.chat.ChatReadReceipt
import dev.ridehailing.mobile.domain.chat.ChatRepository
import dev.ridehailing.mobile.domain.chat.ChatUnread
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import java.io.IOException
import kotlinx.coroutines.CancellationException
import retrofit2.Response

/**
 * Production [ChatRepository] backed by
 * `GET/POST /rides/{tripId}/messages` and the additive read/unread endpoints.
 *
 * Uses the same authenticated gateway stack and canonical
 * [ErrorEnvelopeMapper] as RealTripRepository/RealQuoteRepository. Chat is
 * only open while the Trip is active, so `CHAT_CLOSED` is normalized to a
 * terminal typed error even though the wire envelope returns HTTP 409.
 * `CHAT_RATE_LIMITED` stays retryable without pretending the ride ended.
 * `CHAT_DUPLICATE_KEY` means the idempotency key was reused for a different
 * body; retrying that key cannot succeed, so it maps to a non-retryable
 * conflict.
 */
class RealChatRepository(
    private val chatApiService: ChatApiService
) : ChatRepository {

    override suspend fun getMessages(
        tripId: String,
        afterId: String?,
        limit: Int
    ): Result<ChatMessagesPage> {
        return try {
            val response = chatApiService.getMessages(
                tripId = tripId,
                afterId = afterId?.takeIf { it.isNotBlank() },
                limit = limit
            )
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.success(ChatMapper.toDomain(body))
            } else if (response.isSuccessful) {
                Result.failure(
                    AppErrorException(
                        AppError.Transient(
                            message = "The chat response was empty; retry the request.",
                            retryDirective = RetryDirective.RETRY_SAME_COMMAND
                        )
                    )
                )
            } else {
                Result.failure(httpFailure(response, isMutating = false))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(
                AppErrorException(
                    ErrorEnvelopeMapper.mapNetworkException(e, isMutating = false),
                    e
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun sendMessage(
        tripId: String,
        body: String,
        clientMessageId: String?
    ): Result<ChatMessage> {
        return try {
            val response = chatApiService.sendMessage(
                tripId = tripId,
                body = SendChatMessageRequestDto(
                    body = body,
                    clientMessageId = clientMessageId?.takeIf { it.isNotBlank() }
                )
            )
            val message = response.body()
            if (response.isSuccessful && message != null) {
                Result.success(ChatMapper.toDomain(message))
            } else if (response.isSuccessful) {
                // The POST may have committed even though no message came
                // back. Never fabricate one; the caller must reconcile by read.
                Result.failure(
                    AppErrorException(
                        AppError.UnknownOutcome(
                            message = "The message may have been sent. " +
                                "Refresh the chat before retrying.",
                            retryDirective = RetryDirective.RECONCILE_EXISTING
                        )
                    )
                )
            } else {
                Result.failure(httpFailure(response, isMutating = true))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(
                AppErrorException(
                    ErrorEnvelopeMapper.mapNetworkException(e, isMutating = true),
                    e
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun markRead(
        tripId: String,
        lastMessageId: String
    ): Result<ChatReadReceipt> {
        return try {
            val response = chatApiService.markRead(
                tripId = tripId,
                body = MarkChatReadRequestDto(lastMessageId = lastMessageId)
            )
            val receipt = response.body()
            if (response.isSuccessful && receipt != null) {
                Result.success(ChatMapper.toDomain(receipt))
            } else if (response.isSuccessful) {
                Result.failure(
                    AppErrorException(
                        AppError.Transient(
                            message = "The read receipt was empty; retry the request.",
                            retryDirective = RetryDirective.RETRY_SAME_COMMAND
                        )
                    )
                )
            } else {
                Result.failure(httpFailure(response, isMutating = true))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(
                AppErrorException(
                    ErrorEnvelopeMapper.mapNetworkException(e, isMutating = true),
                    e
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getUnread(tripId: String): Result<ChatUnread> {
        return try {
            val response = chatApiService.getUnread(tripId = tripId)
            val unread = response.body()
            if (response.isSuccessful && unread != null) {
                Result.success(ChatMapper.toDomain(unread))
            } else if (response.isSuccessful) {
                Result.failure(
                    AppErrorException(
                        AppError.Transient(
                            message = "The unread response was empty; retry the request.",
                            retryDirective = RetryDirective.RETRY_SAME_COMMAND
                        )
                    )
                )
            } else {
                Result.failure(httpFailure(response, isMutating = false))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(
                AppErrorException(
                    ErrorEnvelopeMapper.mapNetworkException(e, isMutating = false),
                    e
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun httpFailure(response: Response<*>, isMutating: Boolean): AppErrorException {
        val raw = response.errorBody()?.string()
        val statusCode = if (response.isSuccessful) 503 else response.code()
        val wireCode = ErrorEnvelopeMapper.wireCode(raw)
        val mapped = ErrorEnvelopeMapper.mapHttpError(
            statusCode = statusCode,
            rawBody = raw,
            isMutating = isMutating
        )
        val error = when (wireCode) {
            "CHAT_CLOSED" -> AppError.Terminal(
                message = mapped.message,
                retryDirective = RetryDirective.DO_NOT_RETRY
            )
            "CHAT_RATE_LIMITED" -> AppError.Transient(
                message = mapped.message,
                retryDirective = RetryDirective.RETRY_SAME_COMMAND
            )
            "CHAT_DUPLICATE_KEY" -> AppError.Conflict(
                message = mapped.message,
                retryDirective = RetryDirective.DO_NOT_RETRY
            )
            else -> mapped
        }
        return AppErrorException(error = error, wireCode = wireCode)
    }
}
