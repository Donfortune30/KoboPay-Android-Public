package com.kobopay.app.data.wallet

import com.google.gson.Gson
import com.kobopay.app.data.auth.ErrorEnvelope
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException
import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Locale

data class WalletSnapshot(
    val wallet: WalletDto,
    val transactions: List<WalletTransaction>,
    val totalTransactions: String,
    val page: Int,
    val pageSize: Int
)

sealed interface WalletResult<out T> {
    data class Success<T>(val value: T) : WalletResult<T>

    /**
     * [unauthorized] marks an expired or revoked session (HTTP 401).
     * [network] marks a transport failure: no connection, DNS, timeout.
     */
    data class Failure(
        val message: String,
        val unauthorized: Boolean = false,
        val network: Boolean = false
    ) : WalletResult<Nothing>
}

class WalletRepository(
    private val api: WalletApi,
    private val gson: Gson
) {
    /**
     * Balance source of truth: a single independent read of the posted-ledger
     * balance. Deliberately NOT coupled to the transactions endpoint so a
     * history failure can never blank the balance card.
     */
    suspend fun loadWallet(): WalletResult<WalletDto> = call {
        api.wallet().wallet
    }

    suspend fun load(): WalletResult<WalletSnapshot> = call {
        val wallet = api.wallet().wallet
        val history = api.transactions(page = 1, limit = HISTORY_PAGE_SIZE)
        WalletSnapshot(wallet, history.transactions, history.total, history.page, history.limit)
    }

    suspend fun transactions(page: Int, limit: Int): WalletResult<WalletTransactionsResponse> = call {
        api.transactions(page = page, limit = limit)
    }

    suspend fun transaction(id: String): WalletResult<WalletTransaction> = call {
        api.transaction(id).transaction
    }

    /**
     * Soft-delete a customer-owned FAILED/EXPIRED withdrawal. Backend enforces
     * eligibility (terminal non-completed status, no settlement, ownership).
     * On success the caller should immediately remove the transaction from the
     * local list — the row and its audit trail are preserved server-side.
     */
    suspend fun deleteWithdrawal(withdrawalReference: String): WalletResult<Unit> = call {
        val response = api.deleteWithdrawal(withdrawalReference)
        if (!response.isSuccessful) {
            val body = response.errorBody()?.string()
            val message = body?.let {
                runCatching { gson.fromJson(it, ErrorEnvelope::class.java)?.error?.message }
                    .getOrNull()
            } ?: "Delete failed (${response.code()})."
            throw HttpException(response)
        }
        Unit
    }

    /**
     * Soft-delete a customer-owned FAILED/EXPIRED deposit. Backend enforces
     * eligibility (terminal non-posted status, no ledger entries, ownership).
     * On success the caller should immediately remove the transaction from the
     * local list — the row and all linked records are preserved server-side.
     */
    suspend fun deleteDeposit(depositReference: String): WalletResult<Unit> = call {
        val response = api.deleteDeposit(depositReference)
        if (!response.isSuccessful) {
            val body = response.errorBody()?.string()
            val message = body?.let {
                runCatching { gson.fromJson(it, ErrorEnvelope::class.java)?.error?.message }
                    .getOrNull()
            } ?: "Delete failed (${response.code()})."
            throw HttpException(response)
        }
        Unit
    }

    private suspend fun <T> call(block: suspend () -> T): WalletResult<T> = try {
        WalletResult.Success(block())
    } catch (exception: HttpException) {
        val body = exception.response()?.errorBody()?.string()
        val message = body?.let {
            runCatching { gson.fromJson(it, ErrorEnvelope::class.java)?.error?.message }.getOrNull()
        } ?: "Wallet request failed (${exception.code()})."
        WalletResult.Failure(message, unauthorized = exception.code() == 401)
    } catch (exception: IOException) {
        WalletResult.Failure(
            "Unable to load your wallet. Check your connection and try again.",
            network = true
        )
    } catch (exception: Exception) {
        WalletResult.Failure(exception.message ?: "Unable to load your wallet.")
    }

    companion object {
        const val HISTORY_PAGE_SIZE = 30
    }
}

/** Format integer kobo without floating-point arithmetic. */
fun formatNgn(kobo: String): String = try {
    val amount = BigDecimal(kobo).movePointLeft(2)
    val formatter = NumberFormat.getNumberInstance(Locale("en", "NG")).apply {
        minimumFractionDigits = 2
        maximumFractionDigits = 2
    }
    "₦${formatter.format(amount)}"
} catch (_: NumberFormatException) {
    "₦0.00"
}


data class WalletTransactionDateTime(val date: String, val time: String)

/** Parse the backend's ISO-8601 timestamptz and present local date/time. */
fun formatWalletTransactionDateTime(
    timestamp: String,
    zoneId: java.time.ZoneId = java.time.ZoneId.systemDefault()
): WalletTransactionDateTime {
    val instant = runCatching { java.time.OffsetDateTime.parse(timestamp).toInstant() }.getOrNull()
        ?: runCatching { java.time.Instant.parse(timestamp) }.getOrNull()
        ?: return WalletTransactionDateTime(timestamp, "")
    val local = instant.atZone(zoneId)
    // Use a stable presentation locale while applying the supplied zone (the device zone by default).
    // The parsed Instant is not shifted or discarded: alternate ISO offsets render identically
    // when they describe the same point in time.
    return WalletTransactionDateTime(
        date = local.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)),
        time = local.format(java.time.format.DateTimeFormatter.ofPattern("h:mm a", Locale.US))
    )
}
