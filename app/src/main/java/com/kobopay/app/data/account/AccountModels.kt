package com.kobopay.app.data.account

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/** In-app notification returned by the KoboPay backend. */
data class Notification(
    val id: String,
    val type: String,
    val title: String,
    val body: String,
    val reference: String?,
    val readAt: String?,
    val createdAt: String
)

data class NotificationListResponse(
    val items: List<Notification>,
    val unreadCount: Int
)

data class MarkAllReadResponse(val updated: Int)

/** Support ticket as returned by the backend. */
data class SupportTicket(
    val id: String,
    val category: String,
    val subject: String,
    val message: String,
    val status: String,
    val createdAt: String
)

data class CreateTicketRequest(
    val category: String,
    val subject: String,
    val message: String
)

data class CreateTicketResponse(val ticket: SupportTicket)

data class TicketListResponse(
    val items: List<SupportTicket>,
    val statuses: List<String>
)

interface AccountApi {
    @GET("v1/notifications")
    suspend fun notifications(@Query("limit") limit: Int = 30): NotificationListResponse

    @POST("v1/notifications/{id}/read")
    suspend fun markRead(@Path("id") id: String): Response<Unit>

    @POST("v1/notifications/read-all")
    suspend fun markAllRead(): MarkAllReadResponse

    @POST("v1/support/tickets")
    suspend fun createTicket(@Body request: CreateTicketRequest): CreateTicketResponse

    @GET("v1/support/tickets")
    suspend fun tickets(): TicketListResponse
}
