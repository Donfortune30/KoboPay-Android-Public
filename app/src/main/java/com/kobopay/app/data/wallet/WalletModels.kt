package com.kobopay.app.data.wallet

import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

data class WalletDto(
    val id: String,
    val currency: String,
    /** Integer kobo encoded as a decimal string to preserve 64-bit precision. */
    val balanceKobo: String,
    val createdAt: String
)

data class WalletResponse(val wallet: WalletDto)

data class WalletBalanceResponse(
    val walletId: String,
    val currency: String,
    val balanceKobo: String
)

data class WalletTransaction(
    val id: String,
    /** Legacy ledger transaction UUID (kept for backward compatibility). */
    val reference: String,
    val type: String,
    val description: String,
    val createdAt: String,
    val amountKobo: String,
    val direction: String,
    /**
     * Immutable double-entry journal status — always `POSTED`. A `POSTED`
     * `WITHDRAWAL_HOLD` debit means funds were reserved in the ledger; it NEVER
     * means the bank payout completed. Use [displayStatus] / [withdrawalStatus]
     * for customer-facing status.
     */
    val status: String,
    /** Explicit alias of [status] for the ledger journal itself. */
    val ledgerStatus: String? = null,
    /** Authoritative business status: withdrawal/deposit status when linked, else ledger status. */
    val displayStatus: String? = null,
    /** Withdrawal (`wdr_...`) or deposit reference when linked, else ledger UUID. */
    val businessReference: String? = null,
    val withdrawalReference: String? = null,
    val withdrawalStatus: String? = null,
    val withdrawalFailureCode: String? = null,
    val withdrawalIsTerminal: Boolean? = null,
    /** HOLD | RELEASE | SETTLEMENT when linked to a withdrawal journal. */
    val journalRole: String? = null,
    val withdrawalUpdatedAt: String? = null,
    val depositReference: String? = null,
    val depositStatus: String? = null
)

data class WalletTransactionsResponse(
    val transactions: List<WalletTransaction>,
    val page: Int,
    val limit: Int,
    val total: String
)

data class WalletTransactionResponse(val transaction: WalletTransaction)

interface WalletApi {
    @GET("v1/wallet")
    suspend fun wallet(): WalletResponse

    @GET("v1/wallet/balance")
    suspend fun balance(): WalletBalanceResponse

    @GET("v1/wallet/transactions")
    suspend fun transactions(
        @Query("page") page: Int = 1,
        @Query("limit") limit: Int = 20
    ): WalletTransactionsResponse

    @GET("v1/wallet/transactions/{transactionId}")
    suspend fun transaction(@Path("transactionId") transactionId: String): WalletTransactionResponse

    @DELETE("v1/withdrawals/{withdrawalReference}")
    suspend fun deleteWithdrawal(
        @Path("withdrawalReference") withdrawalReference: String
    ): retrofit2.Response<Void>

    @DELETE("v1/deposits/{depositReference}")
    suspend fun deleteDeposit(
        @Path("depositReference") depositReference: String
    ): retrofit2.Response<Void>
}
