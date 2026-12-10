package com.kobopay.app.data.auth

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.PATCH
import retrofit2.http.GET
import retrofit2.http.POST
import java.time.Instant

/** Authenticated customer returned by the KoboPay sandbox backend. */
data class User(
    val id: String,
    val fullName: String,
    val phone: String,
    val email: String,
    val phoneVerified: Boolean,
    val kycStatus: String
) {
    val firstName: String
        get() = fullName.trim().substringBefore(' ').ifBlank { "Customer" }

    val initials: String
        get() = fullName.trim()
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .take(2)
            .joinToString("") { it.first().uppercase() }
            .ifBlank { "K" }
}

data class AuthSession(
    val token: String,
    val expiresAtEpochMs: Long,
    val user: User
) {
    val isExpired: Boolean
        get() = expiresAtEpochMs <= System.currentTimeMillis()
}

// --- Wire format (must match backend/README.md exactly) ---

data class UserDto(
    val id: String,
    val fullName: String,
    val phone: String,
    val email: String,
    val phoneVerified: Boolean,
    val kycStatus: String,
    val createdAt: String
)

data class RegisterRequest(
    val fullName: String,
    val phone: String,
    val email: String,
    val password: String
)

data class RegisterResponse(
    val user: UserDto,
    val otpRequired: Boolean,
    val otpExpiresInSeconds: Int,
    val devOtp: String?
)

data class LoginRequest(val phone: String, val password: String)

data class OtpRequest(val phone: String)

data class OtpRequestResponse(
    val message: String,
    val expiresInSeconds: Int,
    val devOtp: String?
)

data class OtpVerifyRequest(val phone: String, val code: String)

data class PasswordResetRequestBody(val phone: String)

data class PasswordResetRequestResponse(
    val message: String,
    val expiresInSeconds: Int,
    val devOtp: String?
)

data class PasswordResetBody(
    val phone: String,
    val code: String,
    val newPassword: String
)

data class PasswordResetResponse(val message: String)

data class UpdateProfileRequest(
    val fullName: String? = null,
    val email: String? = null
)

data class UpdateProfileResponse(val user: UserDto)

data class SessionInfo(
    val id: String,
    val current: Boolean,
    val createdAt: String,
    val expiresAt: String
)

data class SessionListResponse(val items: List<SessionInfo>)

data class LogoutAllResponse(val revoked: Int)

data class SessionResponse(
    val token: String,
    val expiresAt: String,
    val user: UserDto
)

data class SessionInfoResponse(
    val user: UserDto,
    val expiresAt: String
)

data class ErrorEnvelope(val error: ApiError?)

data class ApiError(
    val code: String?,
    val message: String?,
    val fields: Map<String, String>?
)

interface AuthApi {
    @POST("v1/auth/register")
    suspend fun register(@Body request: RegisterRequest): RegisterResponse

    @POST("v1/auth/login")
    suspend fun login(@Body request: LoginRequest): SessionResponse

    @POST("v1/auth/otp/request")
    suspend fun requestOtp(@Body request: OtpRequest): OtpRequestResponse

    @POST("v1/auth/otp/verify")
    suspend fun verifyOtp(@Body request: OtpVerifyRequest): SessionResponse

    @POST("v1/auth/password/reset-request")
    suspend fun requestPasswordReset(@Body request: PasswordResetRequestBody): PasswordResetRequestResponse

    @POST("v1/auth/password/reset")
    suspend fun resetPassword(@Body request: PasswordResetBody): PasswordResetResponse

    @PATCH("v1/auth/me")
    suspend fun updateProfile(@Body request: UpdateProfileRequest): UpdateProfileResponse

    @GET("v1/auth/sessions")
    suspend fun sessions(): SessionListResponse

    @POST("v1/auth/logout-all")
    suspend fun logoutAll(): LogoutAllResponse

    @GET("v1/auth/session")
    suspend fun session(): SessionInfoResponse

    @POST("v1/auth/logout")
    suspend fun logout(): Response<Unit>
}

fun UserDto.toDomain(): User = User(
    id = id,
    fullName = fullName,
    phone = phone,
    email = email,
    phoneVerified = phoneVerified,
    kycStatus = kycStatus
)

fun SessionResponse.toSession(): AuthSession = AuthSession(
    token = token,
    expiresAtEpochMs = Instant.parse(expiresAt).toEpochMilli(),
    user = user.toDomain()
)