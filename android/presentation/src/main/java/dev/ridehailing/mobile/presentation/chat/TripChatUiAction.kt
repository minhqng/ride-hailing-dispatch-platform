package dev.ridehailing.mobile.presentation.chat

/**
 * Screen actions for Trip chat. Polling and read cursor updates are driven
 * only by the visible screen.
 */
sealed interface TripChatUiAction {
    data object RetryLoad : TripChatUiAction
    data object Poll : TripChatUiAction
    data class DraftChanged(val value: String) : TripChatUiAction
    data object Send : TripChatUiAction
    data object RetrySend : TripChatUiAction

    /** The destination entered STARTED; newest messages may be marked read. */
    data object ChatVisible : TripChatUiAction

    /** The destination left STARTED; stop marking read until visible again. */
    data object ChatHidden : TripChatUiAction
}
