package com.kobopay.app.ui.account

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.kobopay.app.data.account.AccountRepository
import com.kobopay.app.data.account.Notification
import com.kobopay.app.data.auth.AuthResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NotificationsUiState(
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val errorMessage: String? = null,
    val items: List<Notification> = emptyList(),
    val unreadCount: Int = 0
)

class NotificationsViewModel(
    private val repository: AccountRepository
) : ViewModel() {

    private val _state = MutableStateFlow(NotificationsUiState())
    val state: StateFlow<NotificationsUiState> = _state.asStateFlow()

    fun refresh() {
        if (_state.value.isRefreshing) return
        val firstLoad = _state.value.items.isEmpty()
        viewModelScope.launch {
            _state.update { it.copy(isLoading = firstLoad, isRefreshing = !firstLoad, errorMessage = null) }
            when (val result = repository.notifications(30)) {
                is AuthResult.Success -> _state.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        items = result.data.items,
                        unreadCount = result.data.unreadCount
                    )
                }
                is AuthResult.Failure -> _state.update {
                    it.copy(isLoading = false, isRefreshing = false, errorMessage = result.message)
                }
            }
        }
    }

    fun markRead(id: String) {
        viewModelScope.launch {
            when (repository.markNotificationRead(id)) {
                is AuthResult.Success -> refresh()
                is AuthResult.Failure -> Unit
            }
        }
    }

    fun markAllRead() {
        viewModelScope.launch {
            when (repository.markAllNotificationsRead()) {
                is AuthResult.Success -> refresh()
                is AuthResult.Failure -> _state.update {
                    it.copy(errorMessage = "Could not mark notifications as read.")
                }
            }
        }
    }

    fun reset() {
        _state.value = NotificationsUiState()
    }
}

class NotificationsViewModelFactory(
    private val repository: AccountRepository
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        NotificationsViewModel(repository) as T
}
