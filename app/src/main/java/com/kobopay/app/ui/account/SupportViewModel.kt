package com.kobopay.app.ui.account

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.kobopay.app.data.account.AccountRepository
import com.kobopay.app.data.account.SupportTicket
import com.kobopay.app.data.auth.AuthResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SupportUiState(
    val isLoadingTickets: Boolean = false,
    val isSubmitting: Boolean = false,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
    val tickets: List<SupportTicket> = emptyList()
)

/** Customer support: submit and track tickets. */
class SupportViewModel(
    private val repository: AccountRepository
) : ViewModel() {

    private val _state = MutableStateFlow(SupportUiState())
    val state: StateFlow<SupportUiState> = _state.asStateFlow()

    fun loadTickets() {
        if (_state.value.isLoadingTickets) return
        viewModelScope.launch {
            _state.update { it.copy(isLoadingTickets = true, errorMessage = null) }
            when (val result = repository.supportTickets()) {
                is AuthResult.Success -> _state.update {
                    it.copy(isLoadingTickets = false, tickets = result.data.items)
                }
                is AuthResult.Failure -> _state.update {
                    it.copy(isLoadingTickets = false, errorMessage = result.message)
                }
            }
        }
    }

    fun submitTicket(category: String, subject: String, message: String) {
        if (_state.value.isSubmitting) return
        viewModelScope.launch {
            _state.update {
                it.copy(isSubmitting = true, errorMessage = null, infoMessage = null)
            }
            when (val result = repository.createSupportTicket(category, subject.trim(), message.trim())) {
                is AuthResult.Success -> {
                    _state.update {
                        it.copy(
                            isSubmitting = false,
                            infoMessage = "Ticket received. We'll get back to you via the app or email.",
                            tickets = listOf(result.data.ticket) + it.tickets
                        )
                    }
                }
                is AuthResult.Failure -> _state.update {
                    it.copy(isSubmitting = false, errorMessage = result.message)
                }
            }
        }
    }

    fun clearMessages() {
        _state.update { it.copy(errorMessage = null, infoMessage = null) }
    }

    fun reset() {
        _state.value = SupportUiState()
    }
}

class SupportViewModelFactory(
    private val repository: AccountRepository
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        SupportViewModel(repository) as T
}
