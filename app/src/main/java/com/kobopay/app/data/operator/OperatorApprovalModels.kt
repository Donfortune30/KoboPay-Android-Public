package com.kobopay.app.data.operator

import com.google.gson.GsonBuilder
import com.kobopay.app.data.withdrawals.SandboxPayoutSummaryDto
import com.kobopay.app.data.withdrawals.WithdrawalDto
import com.kobopay.app.data.withdrawals.WithdrawalNormalizationAdapterFactory

/**
 * Wire models for the operator-only `/v1/operator/payouts` gateway.
 *
 * NEVER referenced by customer screens, customer navigation, or `AppContainer`.
 * Responses carry masked NUBANs only and NEVER contain a transfer OTP.
 */

internal fun createOperatorGson() = GsonBuilder()
    .registerTypeAdapterFactory(WithdrawalNormalizationAdapterFactory)
    .create()

/**
 * Outbound OTP approval body. [toString] redacts the OTP so accidental logging,
 * crash reports, or analytics interpolation can never print it.
 */
data class OperatorApproveRequest internal constructor(
    val otp: String,
    val approvalRequestId: String
) {
    override fun toString(): String =
        "OperatorApproveRequest(otp=***, approvalRequestId=$approvalRequestId)"
}

data class OperatorBeneficiaryDto(
    val bankCode: String = "",
    val bankName: String = "",
    val accountNumberMasked: String = "******",
    val accountName: String = ""
)

data class OperatorQueueItemDto(
    val reference: String,
    val amountKobo: String,
    val currency: String = "NGN",
    val mode: String = "sandbox",
    val realMoneyTransferred: Boolean = false,
    val beneficiary: OperatorBeneficiaryDto? = null,
    val transferCode: String? = null,
    val attemptState: String = "AWAITING_APPROVAL",
    val verifiedStatus: String? = null,
    val independentlyVerified: Boolean = false,
    val holdRetained: Boolean = true,
    val initiatedAt: String? = null,
    val lastCheckedAt: String? = null,
    val finalizeAttemptsUsed: Int = 0,
    val maxFinalizeAttempts: Int = 3,
    val attemptsRemaining: Int = 3,
    val readyForOtp: Boolean = false,
    // Phase 6H pre-initiation authorization metadata (absent on legacy SHARED_KEY responses).
    val stage: String? = null,
    val attentionReason: String? = null,
    val providerAuthorization: String? = null,
    val riskLevel: String? = null,
    val riskCodes: List<String> = emptyList(),
    val requiredApprovals: Int = 1,
    val validApprovalCount: Int = 0,
    val canApprove: Boolean = false
)

data class OperatorQueueResponse(
    val mode: String = "sandbox",
    val realMoneyTransferred: Boolean = false,
    val count: Int = 0,
    val items: List<OperatorQueueItemDto> = emptyList()
)

data class FinalizeAuditEntryDto(
    val approvalRequestId: String? = null,
    val operatorId: String? = null,
    val status: String = "",
    val reasonCode: String? = null,
    val finalizeAttempt: Int = 0,
    val createdAt: String = ""
)

data class OperatorApprovalStateDto(
    val withdrawal: WithdrawalDto,
    val payout: SandboxPayoutSummaryDto,
    val independentlyVerified: Boolean = false,
    val holdRetained: Boolean = true,
    val awaitingApproval: Boolean = false,
    val readyForOtp: Boolean = false,
    val finalizeAttemptsUsed: Int = 0,
    val maxFinalizeAttempts: Int = 3,
    val attemptsRemaining: Int = 0,
    val finalizeHistory: List<FinalizeAuditEntryDto> = emptyList()
)

data class OperatorApprovalResultDto(
    val withdrawal: WithdrawalDto,
    val payout: SandboxPayoutSummaryDto,
    val independentlyVerified: Boolean = false,
    val holdRetained: Boolean = true,
    val awaitingApproval: Boolean = false,
    val readyForOtp: Boolean = false,
    val finalizeAttemptsUsed: Int = 0,
    val maxFinalizeAttempts: Int = 3,
    val attemptsRemaining: Int = 0,
    val finalizeHistory: List<FinalizeAuditEntryDto> = emptyList(),
    val outcome: String = "",
    val actionTaken: String = "",
    val duplicate: Boolean = false,
    val finalized: Boolean = false,
    val uncertainOutcome: Boolean = false,
    val confirmationBasis: String? = null
) {
    /** True ONLY when the server independently verified success and closed COMPLETED. */
    val isVerifiedComplete: Boolean
        get() = withdrawal.status.equals("COMPLETED", ignoreCase = true) && independentlyVerified
}

/**
 * Phase 6H one-tap authorize / reject / review envelope (`{ state, duplicate, ... }`).
 * Completion is ONLY true when `state.withdrawal.status == "COMPLETED"` AND
 * `state.independentlyVerified == true` — never from HTTP 2xx alone.
 */
data class OperatorDecisionResultDto(
    val state: OperatorApprovalStateDto,
    val duplicate: Boolean = false,
    val executed: Boolean = false,
    val awaitingSecondApproval: Boolean = false,
    val realMoneyTransferred: Boolean = false,
    val confirmationBasis: String? = null
) {
    val isVerifiedComplete: Boolean
        get() = state.withdrawal.status.equals("COMPLETED", ignoreCase = true) &&
            state.independentlyVerified
}

sealed interface OperatorResult<out T> {
    data class Success<T>(val value: T, val httpCode: Int) : OperatorResult<T>

    /**
     * [operatorUnauthorized]: HTTP 401 — operator signature missing/invalid/stale.
     *   NEVER a customer session expiry; must not clear customer auth state.
     * [operatorForbidden]: HTTP 403 — operator ID not allowlisted or HTTPS required.
     * [uncertainOutcome]: connection drop/timeout/unreadable body — retry MUST reuse
     *   the same `approvalRequestId` (with a fresh HMAC nonce).
     */
    data class Failure(
        val message: String,
        val code: String? = null,
        val httpCode: Int? = null,
        val reasonCode: String? = null,
        val operatorUnauthorized: Boolean = false,
        val operatorForbidden: Boolean = false,
        val network: Boolean = false,
        val unavailable: Boolean = false,
        val uncertainOutcome: Boolean = false,
        val state: OperatorApprovalStateDto? = null
    ) : OperatorResult<Nothing>
}
