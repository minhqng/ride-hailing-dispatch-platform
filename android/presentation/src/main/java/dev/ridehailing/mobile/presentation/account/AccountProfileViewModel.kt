package dev.ridehailing.mobile.presentation.account

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.auth.AccountProfile
import dev.ridehailing.mobile.domain.auth.AccountProfileUpdate
import dev.ridehailing.mobile.domain.auth.AuthException
import dev.ridehailing.mobile.domain.auth.AuthRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Presentation state for the authenticated account's own personal information.
 *
 * This is a *view* of the Identity owner, never a second authority: the values
 * it renders come from [AuthRepository.readProfile] and every saved value comes
 * back from the server (`PATCH /auth/me`). Nothing is persisted locally, so a
 * failed or cancelled edit cannot leave a display that disagrees with the
 * account record.
 */
sealed interface AccountProfileUiState {
    data object Loading : AccountProfileUiState

    data class Error(
        val message: String,
        val retryable: Boolean = true
    ) : AccountProfileUiState

    data class Content(
        val profile: AccountProfile,
        val editor: AccountEditorState = AccountEditorState.Closed
    ) : AccountProfileUiState
}

/** Open/closed state of the personal-information editor. */
sealed interface AccountEditorState {
    data object Closed : AccountEditorState

    data class Open(
        val nameDraft: String = "",
        val phoneDraft: String = "",
        val initialName: String = "",
        val initialPhone: String = "",
        val nameError: String? = null,
        val phoneError: String? = null,
        val saving: Boolean = false,
        val saveError: String? = null
    ) : AccountEditorState {

        /** True once the draft differs from the persisted profile. */
        val isDirty: Boolean
            get() = nameDraft.trim() != initialName.trim() ||
                phoneDraft.trim() != initialPhone.trim()

        /**
         * Save is offered only for a valid, changed draft and never while a
         * write is in flight, so a double tap cannot submit twice.
         */
        val canSave: Boolean
            get() = !saving && isDirty && nameError == null && phoneError == null
    }
}

sealed interface AccountProfileUiAction {
    data object Retry : AccountProfileUiAction
    data object BeginEdit : AccountProfileUiAction
    data object CancelEdit : AccountProfileUiAction
    data object Save : AccountProfileUiAction
    data class NameChanged(val value: String) : AccountProfileUiAction
    data class PhoneChanged(val value: String) : AccountProfileUiAction
}

/** E.164, matching the Identity profile contract exactly. */
private val E164 = Regex("^\\+[1-9]\\d{7,14}$")

internal const val MaxDisplayNameLength = 100

/**
 * Reads and edits the signed-in account's profile.
 *
 * One instance is shared by the Rider and Driver account tabs (each tab composes
 * its own, scoped to its navigation entry), so both roles use the same contract
 * and the same validation instead of two drifting copies.
 */
class AccountProfileViewModel(
    private val authRepository: AuthRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow<AccountProfileUiState>(
        AccountProfileUiState.Loading
    )
    val uiState: StateFlow<AccountProfileUiState> = _uiState.asStateFlow()

    private var loadGeneration = 0L

    init {
        load()
    }

    fun onAction(action: AccountProfileUiAction) {
        when (action) {
            AccountProfileUiAction.Retry -> load()
            AccountProfileUiAction.BeginEdit -> beginEdit()
            AccountProfileUiAction.CancelEdit -> cancelEdit()
            AccountProfileUiAction.Save -> save()
            is AccountProfileUiAction.NameChanged -> updateDraft(name = action.value)
            is AccountProfileUiAction.PhoneChanged -> updateDraft(phone = action.value)
        }
    }

    private fun load() {
        val generation = ++loadGeneration
        val current = _uiState.value
        if (current !is AccountProfileUiState.Content) {
            _uiState.value = AccountProfileUiState.Loading
        }
        viewModelScope.launch {
            val result = authRepository.readProfile()
            if (generation != loadGeneration) return@launch
            result.fold(
                onSuccess = { profile ->
                    // A reload keeps an open editor only when it is the same
                    // account; otherwise the drafts would be edited against a
                    // different record.
                    val editor = (current as? AccountProfileUiState.Content)
                        ?.takeIf { it.profile.accountId == profile.accountId }
                        ?.editor
                        ?: AccountEditorState.Closed
                    _uiState.value = AccountProfileUiState.Content(profile, editor)
                },
                onFailure = { failure ->
                    _uiState.value = failure.toUiState(current)
                }
            )
        }
    }

    private fun beginEdit() {
        val content = _uiState.value as? AccountProfileUiState.Content ?: return
        val profile = content.profile
        _uiState.value = content.copy(
            editor = AccountEditorState.Open(
                nameDraft = profile.displayName.orEmpty(),
                phoneDraft = profile.phone.orEmpty(),
                initialName = profile.displayName.orEmpty(),
                initialPhone = profile.phone.orEmpty()
            )
        )
    }

    private fun cancelEdit() {
        val content = _uiState.value as? AccountProfileUiState.Content ?: return
        _uiState.value = content.copy(editor = AccountEditorState.Closed)
    }

    private fun updateDraft(name: String? = null, phone: String? = null) {
        val content = _uiState.value as? AccountProfileUiState.Content ?: return
        val open = content.editor as? AccountEditorState.Open ?: return
        val next = open.copy(
            nameDraft = name ?: open.nameDraft,
            phoneDraft = phone ?: open.phoneDraft,
            nameError = null,
            phoneError = null,
            saveError = null
        )
        _uiState.value = content.copy(
            editor = next.copy(
                nameError = validateName(next.nameDraft),
                phoneError = validatePhone(next.phoneDraft)
            )
        )
    }

    private fun save() {
        val content = _uiState.value as? AccountProfileUiState.Content ?: return
        val open = content.editor as? AccountEditorState.Open ?: return
        if (open.saving) return

        val nameError = validateName(open.nameDraft)
        val phoneError = validatePhone(open.phoneDraft)
        if (nameError != null || phoneError != null || !open.isDirty) {
            _uiState.value = content.copy(
                editor = open.copy(nameError = nameError, phoneError = phoneError)
            )
            return
        }

        val trimmedName = open.nameDraft.trim()
        val trimmedPhone = open.phoneDraft.trim()
        val update = AccountProfileUpdate(
            displayName = trimmedName.takeIf { it != open.initialName.trim() && it.isNotEmpty() },
            phone = trimmedPhone.takeIf { it != open.initialPhone.trim() && it.isNotEmpty() },
            clearDisplayName = trimmedName.isEmpty() && open.initialName.isNotEmpty(),
            clearPhone = trimmedPhone.isEmpty() && open.initialPhone.isNotEmpty()
        )

        _uiState.value = content.copy(editor = open.copy(saving = true, saveError = null))
        viewModelScope.launch {
            val result = authRepository.updateProfile(update)
            val latest = _uiState.value as? AccountProfileUiState.Content ?: return@launch
            result.fold(
                onSuccess = { profile ->
                    // The server answer is the new truth; the draft is dropped
                    // so the screen can never show a value the server refused.
                    _uiState.value = latest.copy(
                        profile = profile,
                        editor = AccountEditorState.Closed
                    )
                },
                onFailure = { failure ->
                    // Keep every character the user typed so a rejected value
                    // can be corrected instead of retyped.
                    val current = latest.editor as? AccountEditorState.Open ?: return@fold
                    _uiState.value = latest.copy(
                        editor = current.copy(
                            saving = false,
                            saveError = failure.toSaveMessage()
                        )
                    )
                }
            )
        }
    }

    private fun validateName(draft: String): String? {
        val trimmed = draft.trim()
        return when {
            trimmed.length > MaxDisplayNameLength ->
                "Tên hiển thị tối đa $MaxDisplayNameLength ký tự."
            else -> null
        }
    }

    private fun validatePhone(draft: String): String? {
        val trimmed = draft.trim()
        if (trimmed.isEmpty()) return null
        return if (E164.matches(trimmed)) {
            null
        } else {
            "Số điện thoại phải ở dạng quốc tế, ví dụ +84912345678."
        }
    }

    private fun Throwable.toUiState(
        previous: AccountProfileUiState
    ): AccountProfileUiState {
        val code = (this as? AuthException)?.code
        // A failed refresh must not blank an already-loaded profile: keep the
        // settled content and let the screen's own retry re-read.
        if (previous is AccountProfileUiState.Content && code == "NETWORK_UNAVAILABLE") {
            return previous.copy(editor = AccountEditorState.Closed)
        }
        return AccountProfileUiState.Error(
            message = toLoadMessage(code),
            retryable = code != "UNAUTHENTICATED" && code != "ACCOUNT_DISABLED"
        )
    }

    private fun toLoadMessage(code: String?): String = when (code) {
        "NETWORK_UNAVAILABLE" -> "Không kết nối được máy chủ. Kiểm tra mạng và thử lại."
        "UNAUTHENTICATED" -> "Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại."
        "ACCOUNT_DISABLED" -> "Tài khoản đã bị khoá."
        else -> "Chưa tải được thông tin cá nhân. Vui lòng thử lại."
    }

    private fun Throwable.toSaveMessage(): String = when ((this as? AuthException)?.code) {
        "PHONE_ALREADY_IN_USE" ->
            "Số điện thoại này đã thuộc một tài khoản khác."
        "INVALID_REQUEST" -> "Thông tin chưa hợp lệ. Vui lòng kiểm tra lại."
        "UNAUTHENTICATED" -> "Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại."
        "NETWORK_UNAVAILABLE" -> "Không kết nối được máy chủ. Thay đổi chưa được lưu."
        else -> "Chưa lưu được thay đổi. Vui lòng thử lại."
    }

    /** Production composition factory; the Identity port arrives from `:app`. */
    class Factory(
        private val authRepository: AuthRepository
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(AccountProfileViewModel::class.java)) {
                "AccountProfileViewModel.Factory can only create AccountProfileViewModel."
            }
            return AccountProfileViewModel(authRepository) as T
        }
    }
}
