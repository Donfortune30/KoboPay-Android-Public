package com.kobopay.app.data.withdrawals

import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * Phase 6A/6B withdrawal wire models (see backend/PAYOUT_INTEGRATION.md and
 * backend/WITHDRAWAL_FOUNDATION.md).
 *
 * Every amount is an integer kobo decimal string. Public backend projections
 * never contain full NUBAN account numbers; raw NUBANs are accepted *only* on
 * the resolve/save request bodies and are redacted from [toString] so accidental
 * logging, crash reports, or analytics interpolation can never print them.
 */

/** Backend-declared payout availability. `null` on screen means "not yet answered". */
data class PayoutExecutionDto(
    val enabled: Boolean = false,
    val mode: String? = null,
    val provider: String? = null,
    val realMoneyTransfers: Boolean = false,
    val confirmationBasis: String? = null,
    val reason: String? = null
)

data class BankDto(
    val code: String,
    val name: String,
    val slug: String? = null,
    val longcode: String? = null,
    val currency: String = "NGN",
    val country: String = "NG",
    val type: String = "nuban",
    val active: Boolean = true
)

data class BankDirectoryResponse(
    val banks: List<BankDto> = emptyList(),
    val total: Int = 0,
    val currency: String = "NGN",
    val country: String = "NG",
    val cachedAt: String? = null,
    val stale: Boolean = false,
    val payoutExecution: PayoutExecutionDto? = null
)

/** Masks a raw 10-digit NUBAN for safe diagnostic/toString rendering. */
fun maskNubanDigits(raw: String): String {
    val digits = raw.filter { it in '0'..'9' }
    return if (digits.length >= 4) "******${digits.takeLast(4)}" else "******"
}

private val NUBAN_RUN_REGEX = Regex("(?<![0-9A-Za-z])[0-9]{10,}(?![0-9A-Za-z])")

/**
 * Defense-in-depth scrub for any text before display or logging.
 * Mirrors backend `scrubAccountNumbers`: masks standalone 10+ digit runs (never
 * digit runs embedded in alphanumeric IDs such as withdrawal references).
 */
fun scrubNubans(text: String): String =
    text.replace(NUBAN_RUN_REGEX) { match -> "******${match.value.takeLast(4)}" }

data class ResolveAccountRequest(
    val bankCode: String,
    val accountNumber: String
) {
    override fun toString(): String =
        "ResolveAccountRequest(bankCode=$bankCode, accountNumber=${maskNubanDigits(accountNumber)})"
}

data class SaveBeneficiaryRequest(
    val bankCode: String,
    val accountNumber: String
) {
    override fun toString(): String =
        "SaveBeneficiaryRequest(bankCode=$bankCode, accountNumber=${maskNubanDigits(accountNumber)})"
}

data class AccountVerificationDto(
    val bankCode: String,
    val bankName: String,
    val accountNumberMasked: String,
    val accountName: String,
    val provider: String? = null,
    val mode: String? = null
)

data class ResolveAccountResponse(
    val verification: AccountVerificationDto,
    val payoutExecution: PayoutExecutionDto? = null
)

data class BeneficiaryDto(
    val id: String,
    val bankCode: String,
    val bankName: String,
    val accountNumberMasked: String,
    val accountName: String,
    val provider: String? = null,
    val mode: String? = null,
    val recipientRegistered: Boolean = false,
    val verifiedAt: String? = null,
    val verificationExpiresAt: String? = null,
    val verificationExpired: Boolean = false,
    val isActive: Boolean = true,
    val createdAt: String? = null,
    val updatedAt: String? = null
)

data class SaveBeneficiaryResponse(
    val beneficiary: BeneficiaryDto,
    val duplicate: Boolean = false,
    val reverified: Boolean = false,
    val payoutExecution: PayoutExecutionDto? = null
)

data class BeneficiaryListResponse(
    val beneficiaries: List<BeneficiaryDto> = emptyList(),
    val page: Int = 1,
    val limit: Int = 100,
    val total: Int = 0,
    val payoutExecution: PayoutExecutionDto? = null
)

/** Shape of GET /v1/withdrawal-beneficiaries/{beneficiaryId} (no `deactivated` flag). */
data class BeneficiaryDetailResponse(
    val beneficiary: BeneficiaryDto,
    val payoutExecution: PayoutExecutionDto? = null
)

/** Shape of DELETE /v1/withdrawal-beneficiaries/{beneficiaryId}. */
data class BeneficiaryMutationResponse(
    val beneficiary: BeneficiaryDto,
    val deactivated: Boolean = false,
    val payoutExecution: PayoutExecutionDto? = null
)

data class WithdrawalDestinationInput(
    val bankCode: String,
    val accountNumber: String,
    val accountName: String
) {
    override fun toString(): String =
        "WithdrawalDestinationInput(bankCode=" + bankCode +
            ", accountNumber=" + maskNubanDigits(accountNumber) +
            ", accountName=[REDACTED])"
}

data class CreateWithdrawalRequest(
    /** Integer kobo string — exact 64-bit precision, never a floating-point number. */
    val amountKobo: String,
    val currency: String = "NGN",
    val idempotencyKey: String,
    /** Existing verified beneficiary OR a one-time, freshly verified destination. */
    val beneficiaryId: String? = null,
    val destination: WithdrawalDestinationInput? = null
)

data class InitiatePayoutRequest(val beneficiaryId: String)

data class WithdrawalDestinationDto(
    val bankCode: String,
    val accountNumberMasked: String,
    val accountName: String
)

data class WithdrawalDto(
    val reference: String,
    val amountKobo: String,
    val currency: String = "NGN",
    val status: String,
    val isTerminal: Boolean = false,
    val destination: WithdrawalDestinationDto,
    val failureCode: String? = null,
    val holdLedgerTransactionId: String? = null,
    val releaseLedgerTransactionId: String? = null,
    val settlementLedgerTransactionId: String? = null,
    val settledAt: String? = null,
    val createdAt: String,
    val updatedAt: String,
    val reservedAt: String? = null,
    val releasedAt: String? = null,
    val closedAt: String? = null
)

data class WithdrawalSummaryDto(
    val currency: String = "NGN",
    val availableBalanceKobo: String,
    val reservedBalanceKobo: String,
    val openWithdrawals: Int = 0
)

data class PayoutBeneficiaryDto(
    val bankCode: String,
    val accountNumberMasked: String,
    val accountName: String
)

data class PayoutAttemptDto(
    val attemptNo: Int = 1,
    val state: String,
    val provider: String? = null,
    val mode: String? = null,
    val transferCode: String? = null,
    val verifiedStatus: String? = null,
    val verifiedDomain: String? = null,
    val independentlyVerified: Boolean = false,
    val independentlyVerifiedAt: String? = null,
    val verificationSource: String? = null,
    val settlementLedgerTransactionId: String? = null,
    val releaseLedgerTransactionId: String? = null,
    val failureCode: String? = null,
    val quarantineReason: String? = null,
    val initiatedAt: String? = null,
    val lastCheckedAt: String? = null,
    val createdAt: String? = null
)

data class SandboxPayoutSummaryDto(
    val enabled: Boolean = true,
    val mode: String = "sandbox",
    val provider: String = "paystack_test",
    val realMoneyTransferred: Boolean = false,
    val confirmationBasis: String? = null,
    val beneficiaryId: String? = null,
    val beneficiary: PayoutBeneficiaryDto? = null,
    val transferCode: String? = null,
    val settlementLedgerTransactionId: String? = null,
    val settledAt: String? = null,
    val latestAttempt: PayoutAttemptDto? = null,
    val attempts: List<PayoutAttemptDto> = emptyList()
)

/** Shared shape for POST /v1/withdrawals, POST /:ref/cancel, and POST /:ref/payout. */
data class WithdrawalMutationResponse(
    val withdrawal: WithdrawalDto,
    val duplicate: Boolean = false,
    val alreadyCancelled: Boolean = false,
    val summary: WithdrawalSummaryDto? = null,
    val payout: SandboxPayoutSummaryDto? = null,
    val independentlyVerified: Boolean = false,
    val actionTaken: String? = null,
    val payoutExecution: PayoutExecutionDto? = null
)

data class WithdrawalListResponse(
    val withdrawals: List<WithdrawalDto> = emptyList(),
    val page: Int = 1,
    val limit: Int = 20,
    val total: Int = 0,
    val summary: WithdrawalSummaryDto? = null,
    val payoutExecution: PayoutExecutionDto? = null
)

data class WithdrawalAuditEventDto(
    val sequenceNo: Int,
    val eventType: String,
    val fromStatus: String? = null,
    val toStatus: String,
    val actorType: String = "SYSTEM",
    val reasonCode: String? = null,
    val ledgerTransactionId: String? = null,
    val previousEventHash: String? = null,
    val eventHash: String? = null,
    val createdAt: String
)

data class WithdrawalDetailResponse(
    val withdrawal: WithdrawalDto,
    /** Embedded from the same backend read when payout attempts exist (null on plain 6A holds). */
    val payout: SandboxPayoutSummaryDto? = null,
    val auditTrail: List<WithdrawalAuditEventDto> = emptyList(),
    val auditChainIntact: Boolean = false,
    val summary: WithdrawalSummaryDto? = null,
    val payoutExecution: PayoutExecutionDto? = null
)

data class PayoutStatusResponse(
    val withdrawal: WithdrawalDto,
    val payout: SandboxPayoutSummaryDto? = null,
    val payoutExecution: PayoutExecutionDto? = null
)

interface WithdrawalApi {
    @GET("v1/banks")
    suspend fun banks(@Query("search") search: String? = null): BankDirectoryResponse

    @POST("v1/withdrawal-beneficiaries/resolve")
    suspend fun resolveAccount(@Body request: ResolveAccountRequest): ResolveAccountResponse

    @POST("v1/withdrawal-beneficiaries")
    suspend fun saveBeneficiary(@Body request: SaveBeneficiaryRequest): SaveBeneficiaryResponse

    @GET("v1/withdrawal-beneficiaries")
    suspend fun beneficiaries(
        @Query("page") page: Int = 1,
        @Query("limit") limit: Int = 100,
        @Query("includeInactive") includeInactive: Boolean = false
    ): BeneficiaryListResponse

    @GET("v1/withdrawal-beneficiaries/{beneficiaryId}")
    suspend fun beneficiary(@Path("beneficiaryId") beneficiaryId: String): BeneficiaryDetailResponse

    @DELETE("v1/withdrawal-beneficiaries/{beneficiaryId}")
    suspend fun deleteBeneficiary(@Path("beneficiaryId") beneficiaryId: String): BeneficiaryMutationResponse

    @POST("v1/withdrawals")
    suspend fun createWithdrawal(@Body request: CreateWithdrawalRequest): WithdrawalMutationResponse

    @GET("v1/withdrawals")
    suspend fun withdrawals(
        @Query("page") page: Int = 1,
        @Query("limit") limit: Int = 20
    ): WithdrawalListResponse

    @GET("v1/withdrawals/{withdrawalReference}")
    suspend fun withdrawal(
        @Path("withdrawalReference") withdrawalReference: String
    ): WithdrawalDetailResponse

    @POST("v1/withdrawals/{withdrawalReference}/cancel")
    suspend fun cancelWithdrawal(
        @Path("withdrawalReference") withdrawalReference: String
    ): WithdrawalMutationResponse

    @GET("v1/withdrawals/{withdrawalReference}/payout")
    suspend fun payoutStatus(
        @Path("withdrawalReference") withdrawalReference: String
    ): PayoutStatusResponse

    @POST("v1/withdrawals/{withdrawalReference}/payout")
    suspend fun initiatePayout(
        @Path("withdrawalReference") withdrawalReference: String,
        @Body request: InitiatePayoutRequest
    ): WithdrawalMutationResponse
}
