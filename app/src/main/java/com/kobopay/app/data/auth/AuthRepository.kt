package com.kobopay.app.data.auth

import com.google.gson.Gson
import retrofit2.HttpException
import java.io.IOException
import java.time.Instant

sealed interface AuthResult<out T> {
    data class Success<T>(val data: T) : AuthResult<T>
    data class Failure(val code: String, val message: String) : AuthResult<Nothing>
}

/**
 * Talks to the documented KoboPay sandbox API and persists successful
 * sessions. No endpoint or response shape is guessed — see backend/README.md.
 */
class AuthRepository(
    private val api: AuthApi,
    private val sessionManager: SessionManager,
    private val gson: Gson
) {

    suspend fun register(
        fullName: String,
        phone: String,
        email: String,
        password: String
    ): AuthResult<RegisterResponse> = execute {
        api.register(RegisterRequest(fullName, phone, email, password))
    }

    suspend fun login(phone: String, password: String): AuthResult<SessionResponse> {
        val result = execute { api.login(LoginRequest(phone, password)) }
        if (result is AuthResult.Success) {
            sessionManager.setSession(result.data.toSession())
        }
        return result
    }

    suspend fun requestOtp(phone: String): AuthResult<OtpRequestResponse> = execute {
        api.requestOtp(OtpRequest(phone))
    }

    suspend fun requestPasswordReset(phone: String): AuthResult<PasswordResetRequestResponse> = execute {
        api.requestPasswordReset(PasswordResetRequestBody(phone))
    }

    suspend fun resetPassword(
        phone: String,
        code: String,
        newPassword: String
    ): AuthResult<PasswordResetResponse> {
        val result = execute {
            api.resetPassword(PasswordResetBody(phone, code, newPassword))
        }
        if (result is AuthResult.Success) {
            // The backend revokes every session for the user on reset, so the
            // locally stored session (including this one) is dead. Clear it.
            sessionManager.clear()
        }
        return result
    }

    suspend fun verifyOtp(phone: String, code: String): AuthResult<SessionResponse> {
        val result = execute { api.verifyOtp(OtpVerifyRequest(phone, code)) }
        if (result is AuthResult.Success) {
            sessionManager.setSession(result.data.toSession())
        }
        return result
    }

    suspend fun updateProfile(
        fullName: String?,
        email: String?
    ): AuthResult<UserDto> {
        val result = execute {
            api.updateProfile(UpdateProfileRequest(
                fullName = fullName?.takeIf { it.isNotBlank() },
                email = email?.takeIf { it.isNotBlank() }
            ))
        }
        return when (result) {
            is AuthResult.Success -> {
                val current = sessionManager.currentValidSession()
                if (current != null) {
                    sessionManager.setSession(
                        current.copy(user = result.data.user.toDomain())
                    )
                }
                AuthResult.Success(result.data.user)
            }
            is AuthResult.Failure -> result
        }
    }

    suspend fun sessions(): AuthResult<SessionListResponse> = execute { api.sessions() }

    suspend fun logoutAll(): AuthResult<LogoutAllResponse> {
        val result = execute { api.logoutAll() }
        if (result is AuthResult.Success) {
            sessionManager.clear()
        }
        return result
    }

    suspend fun refreshSession() {
        val current = sessionManager.currentValidSession() ?: return
        when (val result = execute { api.session() }) {
            is AuthResult.Success -> sessionManager.setSession(
                AuthSession(
                    token = current.token,
                    expiresAtEpochMs = Instant.parse(result.data.expiresAt).toEpochMilli(),
                    user = result.data.user.toDomain()
                )
            )
            is AuthResult.Failure -> {
                if (result.code in SESSION_ENDING_CODES) sessionManager.clear()
            }
        }
    }

    suspend fun logout() {
        runCatching { api.logout() }
        sessionManager.clear()
    }

    private suspend fun <T> execute(block: suspend () -> T): AuthResult<T> =
        try {
            AuthResult.Success(block())
        } catch (exception: HttpException) {
            val rawBody = exception.response()?.errorBody()?.string()
            val apiError = rawBody?.let {
                runCatching {
                    gson.fromJson(it, ErrorEnvelope::class.java)
                }.getOrNull()
            }?.error
            val fieldMessage = apiError?.fields?.values?.firstOrNull()
            AuthResult.Failure(
                code = apiError?.code ?: "HTTP_${exception.code()}",
                message = listOfNotNull(apiError?.message, fieldMessage)
                    .joinToString(" — ")
                    .ifBlank { "Request failed (${exception.code()})." }
            )
        } catch (exception: IOException) {
            AuthResult.Failure(
                code = "NETWORK_ERROR",
                message = "Unable to reach the KoboPay sandbox. Check your connection."
            )
        } catch (exception: Exception) {
            AuthResult.Failure(
                code = "UNKNOWN_ERROR",
                message = exception.message ?: "Unexpected error."
            )
        }

    private companion object {
        val SESSION_ENDING_CODES = setOf(
            "UNAUTHENTICATED",
            "SESSION_EXPIRED",
            "SESSION_REVOKED"
        )
    }
}