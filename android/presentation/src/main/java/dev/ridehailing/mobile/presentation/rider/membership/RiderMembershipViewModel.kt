package dev.ridehailing.mobile.presentation.rider.membership

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import dev.ridehailing.mobile.domain.membership.MembershipRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * State holder for the Rider membership section on the account tab.
 * The backend remains the only tier authority; failures surface as
 * [RiderMembershipUiState.Error] or [RiderMembershipUiState.Unauthenticated]
 * and never as an invented fallback tier.
 */
class RiderMembershipViewModel(
    private val repository: MembershipRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow<RiderMembershipUiState>(RiderMembershipUiState.Loading)
    val uiState: StateFlow<RiderMembershipUiState> = _uiState.asStateFlow()

    private var loadGeneration = 0L

    init {
        load()
    }

    fun retry() {
        load()
    }

    private fun load() {
        val generation = ++loadGeneration
        _uiState.value = RiderMembershipUiState.Loading
        viewModelScope.launch {
            val result = repository.getMine()
            if (generation != loadGeneration) return@launch
            result.fold(
                onSuccess = { membership ->
                    _uiState.value = RiderMembershipUiState.Content(membership)
                },
                onFailure = { failure ->
                    _uiState.value = failure.toUiState()
                }
            )
        }
    }

    private fun Throwable.toUiState(): RiderMembershipUiState {
        val appError = (this as? AppErrorException)?.error
        if (appError is AppError.Auth) {
            return RiderMembershipUiState.Unauthenticated
        }
        return RiderMembershipUiState.Error(
            message = appError.toDisplayMessage(this),
            retryable = appError.isRetryable()
        )
    }

    private fun AppError?.toDisplayMessage(failure: Throwable): String = when (this) {
        is AppError.NetworkUnavailable ->
            "Không kết nối được máy chủ. Kiểm tra mạng và thử lại."
        is AppError.Transient ->
            "Máy chủ tạm thời không khả dụng. Vui lòng thử lại."
        is AppError.Conflict, is AppError.UnknownOutcome ->
            "Chưa thể đồng bộ hạng thành viên. Vui lòng thử lại."
        is AppError.Validation ->
            "Dữ liệu hạng thành viên không hợp lệ."
        is AppError.Permission ->
            "Bạn không có quyền xem hạng thành viên."
        is AppError.Terminal ->
            "Không tìm thấy thông tin hạng thành viên cho tài khoản này."
        is AppError.Auth ->
            "Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại."
        is AppError.CapabilityUnavailable ->
            "Tính năng này chưa khả dụng trong bản này."
        null -> failure.message ?: "Không thể tải hạng thành viên."
    }

    private fun AppError?.isRetryable(): Boolean = when (this?.retryDirective) {
        null,
        RetryDirective.RETRY_SAME_COMMAND,
        RetryDirective.REFRESH_RESOURCE,
        RetryDirective.RECONCILE_EXISTING -> true
        RetryDirective.DO_NOT_RETRY,
        RetryDirective.REAUTH_OR_USER_ACTION,
        RetryDirective.SHOW_TERMINAL_RESULT -> false
    }

    /** Production composition factory; the repository arrives from `:app`. */
    class Factory(
        private val repository: MembershipRepository
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(RiderMembershipViewModel::class.java)) {
                "RiderMembershipViewModel.Factory can only create RiderMembershipViewModel."
            }
            return RiderMembershipViewModel(repository) as T
        }
    }
}
