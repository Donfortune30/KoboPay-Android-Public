package com.kobopay.app.ui.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.kobopay.app.data.auth.AuthRepository
import com.kobopay.app.data.auth.AuthResult
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

data class AuthUiState(
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
    val pendingPhone: String? = null,
    val devOtp: String? = null,
    val resetStep: PasswordResetStep = PasswordResetStep.ENTER_PHONE,
    val resetPhone: String? = null,
    val resetDevOtp: String? = null,
    val resetDone: Boolean = false,
    /** Number of consecutive failed login attempts (for backoff calculation). */
    val loginAttemptCount: Int = 0,
    /** True while a backoff delay is in effect before a retry is allowed. */
    val loginInBackoff: Boolean = false,
)

enum class PasswordResetStep {
    ENTER_PHONE,
    ENTER_CODE_AND_PASSWORD
}

sealed interface AuthEvent {
    data object Authenticated : AuthEvent
    data class OtpRequired(val phone: String) : AuthEvent
    data object LoggedOut : AuthEvent
}

class AuthViewModel(private val repository: AuthRepository) : ViewModel() {

    private val _uiState = MutableStateFlow(AuthUiState())
    val uiState: StateFlow<AuthUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<AuthEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<AuthEvent> = _events.asSharedFlow()

    fun updateProfile(fullName: String, email: String) {
        if (_uiState.value.isLoading) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(isLoading = true, errorMessage = null, infoMessage = null)
            }
            when (val result = repository.updateProfile(fullName, email)) {
                is AuthResult.Success -> _uiState.update {
                    it.copy(isLoading = false, infoMessage = "Your profile has been updated.")
                }
                is AuthResult.Failure -> _uiState.update {
                    it.copy(isLoading = false, errorMessage = result.message)
                }
            }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, infoMessage = null) }
    }

    fun login(phone: String, password: String) {
        val current = _uiState.value
        if (current.isLoading || current.loginInBackoff) return

        val trimmedPhone = phone.trim()
        val trimmedPassword = password

        if (trimmedPhone.isBlank() || trimmedPassword.isBlank()) {
            _uiState.update {
                it.copy(
                    errorMessage = "Enter your phone number and password to continue."
                )
            }
            return
        }

        val attemptCount = current.loginAttemptCount + 1
        if (attemptCount > MAX_LOGIN_ATTEMPTS) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = "Unable to sign in after several attempts. " +
                        "Please wait a few minutes and try again."
                )
            }
            return
        }

        val backoffMs = if (attemptCount > 1) {
            min(LOGIN_BACKOFF_BASE_MS * (2.0.pow(attemptCount - 1)).roundToLong(), LOGIN_BACKOFF_MAX_MS)
        } else {
            0L
        }

        if (backoffMs > 0) {
            _uiState.update {
                it.copy(
                    loginAttemptCount = attemptCount,
                    loginInBackoff = true,
                    errorMessage = null,
                    infoMessage = null
                )
            }
            viewModelScope.launch {
                delay(backoffMs)
                if (_uiState.value.loginAttemptCount == attemptCount) {
                    performLogin(trimmedPhone, trimmedPassword, attemptCount)
                }
            }
            return
        }

        performLogin(trimmedPhone, trimmedPassword, attemptCount)
    }

    private fun performLogin(phone: String, password: String, attemptCount: Int) {
        _uiState.update {
            it.copy(
                isLoading = true,
                errorMessage = null,
                infoMessage = null,
                loginAttemptCount = attemptCount,
                loginInBackoff = false
            )
        }
        viewModelScope.launch {
            when (val result = repository.login(phone, password)) {
                is AuthResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loginAttemptCount = 0,
                            loginInBackoff = false
                        )
                    }
                    _events.emit(AuthEvent.Authenticated)
                }
                is AuthResult.Failure -> {
                    val retryable = isLoginRetryable(result)
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loginAttemptCount = if (retryable) attemptCount else 0,
                            loginInBackoff = retryable && attemptCount < MAX_LOGIN_ATTEMPTS,
                            errorMessage = mapLoginError(result)
                        )
                    }
                    // Retry only transient transport failures. Invalid credentials,
                    // verification requirements, and server/business errors are never retried.
                    if (retryable && attemptCount < MAX_LOGIN_ATTEMPTS) {
                        val retryDelayMs = min(
                            LOGIN_BACKOFF_BASE_MS * 2.0.pow(attemptCount - 1).roundToLong(),
                            LOGIN_BACKOFF_MAX_MS
                        )
                        viewModelScope.launch {
                            delay(retryDelayMs)
                            val latest = _uiState.value
                            if (
                                latest.loginAttemptCount == attemptCount &&
                                latest.loginInBackoff &&
                                !latest.isLoading
                            ) {
                                performLogin(phone, password, attemptCount + 1)
                            }
                        }
                    }
                    if (result.code == "PHONE_NOT_VERIFIED") {
                        _uiState.update { it.copy(pendingPhone = phone) }
                        _events.emit(AuthEvent.OtpRequired(phone))
                    }
                }
            }
        }
    }

    /** True when the failure is a transient network error that warrants a retry */
    private fun isLoginRetryable(result: AuthResult.Failure): Boolean =
        result.code == "NETWORK_ERROR" || result.code == "UNKNOWN_ERROR"

    /** Maps backend/transport failures to clear, customer-facing copy */
    private fun mapLoginError(result: AuthResult.Failure): String = when {
        result.code == "NETWORK_ERROR" ->
            "Unable to reach KoboPay. Check your internet connection and try again."
        result.code == "UNAUTHENTICATED" -> result.message
        result.code == "SESSION_EXPIRED" || result.code == "SESSION_REVOKED" ->
            "Your session is no longer valid. Please sign in again."
        result.code == "PHONE_NOT_VERIFIED" ->
            "Please verify your phone number before signing in."
        result.code.contains("401", ignoreCase = true) -> "Invalid phone number or password."
        result.code.contains("403", ignoreCase = true) -> "Access not permitted for this account."
        result.code.contains("429", ignoreCase = true) -> "Too many attempts. Please wait a few minutes."
        result.code.contains("500", ignoreCase = true) ||
            result.code.contains("502", ignoreCase = true) ||
            result.code.contains("503", ignoreCase = true) ->
            "KoboPay's servers are temporarily unavailable. Please try again shortly."
        else -> result.message
    }

    /** Maximum number of login retry attempts before presenting a final error. */
    private const val MAX_LOGIN_ATTEMPTS = 3

    /** Base delay in milliseconds for exponential backoff. */
    private const val LOGIN_BACKOFF_BASE_MS = 1000L

    /** Maximum backoff delay in milliseconds. */
    private const val LOGIN_BACKOFF_MAX_MS = 10_000L


    fun register(fullName: String, phone: String, email: String, password: String) {
        if (_uiState.value.isLoading) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(isLoading = true, errorMessage = null, infoMessage = null)
            }
            when (val result = repository.register(
                fullName.trim(),
                phone.trim(),
                email.trim(),
                password
            )) {
                is AuthResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            infoMessage = "Account created. Verify your phone to finish registration.",
                            pendingPhone = phone.trim(),
                            devOtp = result.data.devOtp
                        )
                    }
                    _events.emit(AuthEvent.OtpRequired(phone.trim()))
                }
                is AuthResult.Failure -> _uiState.update {
                    it.copy(isLoading = false, errorMessage = result.message)
                }
            }
        }
    }

    fun verifyOtp(code: String) {
        val phone = _uiState.value.pendingPhone ?: return
        if (_uiState.value.isLoading) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(isLoading = true, errorMessage = null, infoMessage = null)
            }
            when (val result = repository.verifyOtp(phone, code)) {
                is AuthResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            pendingPhone = null,
                            devOtp = null
                        )
                    }
                    _events.emit(AuthEvent.Authenticated)
                }
                is AuthResult.Failure -> _uiState.update {
                    it.copy(isLoading = false, errorMessage = result.message)
                }
            }
        }
    }

    fun resendOtp() {
        val phone = _uiState.value.pendingPhone ?: return
        if (_uiState.value.isLoading) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(isLoading = true, errorMessage = null, infoMessage = null)
            }
            when (val result = repository.requestOtp(phone)) {
                is AuthResult.Success -> _uiState.update {
                    it.copy(
                        isLoading = false,
                        devOtp = result.data.devOtp,
                        infoMessage = "A new verification code has been generated."
                    )
                }
                is AuthResult.Failure -> _uiState.update {
                    it.copy(isLoading = false, errorMessage = result.message)
                }
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            repository.logout()
            _uiState.value = AuthUiState()
            _events.emit(AuthEvent.LoggedOut)
        }
    }

    fun requestPasswordReset(phone: String) {
        if (_uiState.value.isLoading) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(isLoading = true, errorMessage = null, infoMessage = null)
            }
            when (val result = repository.requestPasswordReset(phone.trim())) {
                is AuthResult.Success -> _uiState.update {
                    it.copy(
                        isLoading = false,
                        resetStep = PasswordResetStep.ENTER_CODE_AND_PASSWORD,
                        resetPhone = phone.trim(),
                        resetDevOtp = result.data.devOtp,
                        infoMessage = result.data.message.ifBlank {
                            "If your account is verified, a reset code has been sent."
                        }
                    )
                }
                is AuthResult.Failure -> _uiState.update {
                    it.copy(isLoading = false, errorMessage = result.message)
                }
            }
        }
    }

    fun confirmPasswordReset(code: String, newPassword: String) {
        val phone = _uiState.value.resetPhone ?: return
        if (_uiState.value.isLoading) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(isLoading = true, errorMessage = null, infoMessage = null)
            }
            when (val result = repository.resetPassword(phone, code, newPassword)) {
                is AuthResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            resetDone = true,
                            resetDevOtp = null,
                            infoMessage = result.data.message
                        )
                    }
                }
                is AuthResult.Failure -> _uiState.update {
                    it.copy(isLoading = false, errorMessage = result.message)
                }
            }
        }
    }

    fun backToResetPhoneStep() {
        _uiState.update {
            it.copy(
                resetStep = PasswordResetStep.ENTER_PHONE,
                resetPhone = null,
                resetDevOtp = null,
                errorMessage = null,
                infoMessage = null
            )
        }
    }

    fun resetPasswordResetFlow() {
        _uiState.update { it.copy(resetStep = PasswordResetStep.ENTER_PHONE, resetPhone = null, resetDevOtp = null, resetDone = false, infoMessage = null, errorMessage = null) }
    }
}

class AuthViewModelFactory(
    private val repository: AuthRepository
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        AuthViewModel(repository) as T
}