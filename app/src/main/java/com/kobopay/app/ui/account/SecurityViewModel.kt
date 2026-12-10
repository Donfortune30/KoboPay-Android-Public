package com.kobopay.app.ui.account

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.kobopay.app.data.auth.AuthRepository
import com.kobopay.app.data.auth.AuthResult
import com.kobopay.app.data.auth.SessionInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SecurityUiState(
    val isLoading: Boolean = false,
    val isSigningOut: Boolean = false,
    val errorMessage: String? = null,
    val sessions: List<SessionInfo> = emptyList()
)

/** Security settings: session list + sign out of every device. */
class SecurityViewModel(
    private val repository: AuthRepository
) : ViewModel() {

    private val _state = MutableStateFlow(SecurityUiState())
    val state: StateFlow<SecurityUiState> = _state.asStateFlow()

    fun loadSessions() {
        if (_state.value.isLoading) return
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true, errorMessage = null) }
            when (val result = repository.sessions()) {
                is AuthResult.Success -> _state.update {
                    it.copy(isLoading = false, sessions = result.data.items)
                }
                is AuthResult.Failure -> _state.update {
                    it.copy(isLoading = false, errorMessage = result.message)
                }
            }
        }
    }

    fun signOutEverywhere() {
        if (_state.value.isSigningOut) return
        viewModelScope.launch {
            _state.update { it.copy(isSigningOut = true, errorMessage = null) }
            when (repository.logoutAll()) {
                is AuthResult.Success -> {
                    // Local session was cleared by the repository; the app-wide
                    // session state now routes the customer to sign-in.
                    _state.update { it.copy(isSigningOut = false) }
                }
                is AuthResult.Failure -> _state.update { current ->
                    // Even a failed server call must not strand the customer in a
                    // falsely-"active" UI; surface the error honestly.
                    current.copy(isSigningOut = false, errorMessage = "Could not sign out of all devices. Please try again.")
                }
            }
        }
    }

    fun reset() {
        _state.value = SecurityUiState()
    }
}

class SecurityViewModelFactory(
    private val repository: AuthRepository
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        SecurityViewModel(repository) as T
}
