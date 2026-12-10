package com.kobopay.app.data.account

import com.google.gson.Gson
import com.kobopay.app.data.auth.AuthResult
import com.kobopay.app.data.auth.ErrorEnvelope
import retrofit2.HttpException
import java.io.IOException

/**
 * Account services (notifications, support tickets, profile edit, sessions).
 * Error mapping mirrors AuthRepository so the UI treats all failures the same.
 */
class AccountRepository(
    private val api: AccountApi,
    private val gson: Gson
) {

    suspend fun notifications(limit: Int = 30): AuthResult<NotificationListResponse> =
        execute { api.notifications(limit) }

    suspend fun markNotificationRead(id: String): AuthResult<Unit> = execute {
        api.markRead(id)
        Unit
    }

    suspend fun markAllNotificationsRead(): AuthResult<MarkAllReadResponse> =
        execute { api.markAllRead() }

    suspend fun createSupportTicket(
        category: String,
        subject: String,
        message: String
    ): AuthResult<CreateTicketResponse> = execute {
        api.createTicket(CreateTicketRequest(category, subject, message))
    }

    suspend fun supportTickets(): AuthResult<TicketListResponse> = execute { api.tickets() }

    private suspend fun <T> execute(block: suspend () -> T): AuthResult<T> =
        try {
            AuthResult.Success(block())
        } catch (exception: HttpException) {
            val rawBody = exception.response()?.errorBody()?.string()
            val apiError = rawBody?.let {
                runCatching { gson.fromJson(it, ErrorEnvelope::class.java) }.getOrNull()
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
                message = "Unable to reach the KoboPay backend. Check your connection."
            )
        } catch (exception: Exception) {
            AuthResult.Failure(
                code = "UNKNOWN_ERROR",
                message = exception.message ?: "Unexpected error."
            )
        }
}
