package com.kobopay.app.data.withdrawals

import com.google.gson.Gson
import com.google.gson.JsonElement
import kotlinx.coroutines.CancellationException
import retrofit2.HttpException
import java.io.IOException

const val WITHDRAWAL_STORAGE_NOT_READY_CODE = "WITHDRAWAL_STORAGE_NOT_READY"
const val PAYOUT_STORAGE_NOT_READY_CODE = "PAYOUT_STORAGE_NOT_READY"
const val PAYOUTS_DISABLED_CODE = "PAYOUTS_DISABLED"
const val PAYOUT_PROVIDER_UNAVAILABLE_CODE = "PAYOUT_PROVIDER_UNAVAILABLE"
const val PAYOUT_PROVIDER_REJECTED_CODE = "PAYOUT_PROVIDER_REJECTED"
const val PAYOUT_QUARANTINED_CODE = "PAYOUT_QUARANTINED"
const val BENEFICIARY_STATE_ERROR_CODE = "BENEFICIARY_STATE_ERROR"
const val WITHDRAWAL_STATE_ERROR_CODE = "WITHDRAWAL_STATE_ERROR"
const val WITHDRAWAL_NOT_CANCELLABLE_CODE = "WITHDRAWAL_NOT_CANCELLABLE"
const val INSUFFICIENT_FUNDS_CODE = "INSUFFICIENT_FUNDS"
const val DATABASE_UNAVAILABLE_CODE = "DATABASE_UNAVAILABLE"

/** 503 codes where the staging schema or payout configuration is not ready yet. */
val WITHDRAWAL_UNAVAILABLE_CODES = setOf(
    WITHDRAWAL_STORAGE_NOT_READY_CODE,
    PAYOUT_STORAGE_NOT_READY_CODE,
    PAYOUTS_DISABLED_CODE
)

/** Non-2xx codes returned AFTER POST /v1/withdrawals has already committed the wallet hold. */
val POST_HOLD_PAYOUT_ERROR_CODES = setOf(
    PAYOUT_PROVIDER_UNAVAILABLE_CODE,
    PAYOUT_PROVIDER_REJECTED_CODE,
    PAYOUT_QUARANTINED_CODE
)

sealed interface WithdrawalResult<out T> {
    data class Success<T>(val value: T) : WithdrawalResult<T>

    /**
     * [unauthorized]: HTTP 401 — session expired/revoked.
     * [network]: transport failure — connection lost, DNS, timeout. The request
     *   may have reached the server, so any retry MUST reuse the same
     *   idempotency key.
     * [unavailable]: backend environment is not migrated or payouts are disabled.
     * [uncertainOutcome]: network failure, unreadable response, or HTTP 5xx where
     *   the server may already have committed the request.
     */
    data class Failure(
        val message: String,
        val code: String? = null,
        val httpCode: Int? = null,
        val unauthorized: Boolean = false,
        val network: Boolean = false,
        val unavailable: Boolean = false,
        val uncertainOutcome: Boolean = false,
        /** Set when the backend persisted a withdrawal row (REJECTED on 422, or held on post-hold errors). */
        val withdrawalReference: String? = null,
        /** Quarantine/failure reason from `error.details.reasonCode` when supplied. */
        val reasonCode: String? = null,
        /** True when a hold may already exist on the server — NEVER claim "balance has not changed". */
        val holdMayBeCommitted: Boolean = false
    ) : WithdrawalResult<Nothing>
}

/** Withdrawal/payout routers attach `details` (not `fields`) to some domain errors. */
internal data class WithdrawalErrorEnvelope(val error: WithdrawalApiError? = null)

internal data class WithdrawalApiError(
    val code: String? = null,
    val message: String? = null,
    val fields: Map<String, String>? = null,
    val details: Map<String, JsonElement>? = null
)

/**
 * Customer-facing copy for backend withdrawal errors. Server messages are used
 * when safe. Readiness checks that run BEFORE any write may state the balance
 * has not changed; post-hold payout errors and uncertain 5xx outcomes must NEVER
 * claim the balance is unchanged because a hold may already be committed.
 */
fun withdrawalFailureMessage(
    serverCode: String?,
    httpCode: Int?,
    serverMessage: String?,
    holdMayBeCommitted: Boolean = false,
    withdrawalReference: String? = null
): String {
    val cleaned = serverMessage?.takeIf { it.isNotBlank() }?.let(::scrubNubans)
    return when (serverCode) {
        WITHDRAWAL_STORAGE_NOT_READY_CODE ->
            "Withdrawals are not available yet on this environment while KoboPay finishes " +
                "database setup. Your wallet balance has not changed. ($serverCode)"
        PAYOUT_STORAGE_NOT_READY_CODE ->
            "Bank payouts are not available yet on this environment while KoboPay finishes " +
                "database setup. Your wallet balance has not changed. ($serverCode)"
        PAYOUTS_DISABLED_CODE ->
            "Bank verification and payouts are switched off on this environment right now. " +
                "Your wallet balance has not changed."
        PAYOUT_PROVIDER_UNAVAILABLE_CODE ->
            if (holdMayBeCommitted) {
                "Your withdrawal was recorded and the amount is held safely, but KoboPay could not " +
                    "confirm the bank payout yet. No settlement was posted. Open your withdrawal " +
                    "history to see its live status; safe retry reuses the same request key."
            } else {
                "KoboPay could not reach the bank verification service. Your balance has not " +
                    "changed — please try again shortly."
            }
        PAYOUT_PROVIDER_REJECTED_CODE ->
            if (holdMayBeCommitted) {
                "Your withdrawal was recorded and the amount is on hold, but the bank provider " +
                    "rejected the payout request. No money was settled. Check the withdrawal in " +
                    "your history for its latest status."
            } else {
                cleaned ?: "The bank provider rejected this request. Check the account details and try again."
            }
        PAYOUT_QUARANTINED_CODE -> {
            val refSuffix = withdrawalReference?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""
            "Your withdrawal$refSuffix was recorded and its funds remain safely on hold while " +
                "KoboPay reviews the provider response. No automatic settlement or release will " +
                "be posted until that review finishes."
        }
        DATABASE_UNAVAILABLE_CODE ->
            "KoboPay could not confirm your request with the database. Your request may have been " +
                "recorded — retrying reuses the same request key so your money cannot be held twice."
        "ACCOUNT_NOT_RESOLVED" ->
            "We could not confirm this account with the selected bank. Check the 10-digit " +
                "account number and bank, then try again."
        "BANK_NOT_FOUND", "BANK_UNSUPPORTED" ->
            "Select a supported Nigerian bank that accepts NUBAN transfers."
        BENEFICIARY_STATE_ERROR_CODE ->
            cleaned ?: "This bank account is inactive, expired, or not ready for payouts. Re-verify it before withdrawing."
        "BENEFICIARY_VERIFICATION_EXPIRED" ->
            "This beneficiary's verification has expired. Please re-verify the account before withdrawing."
        "BENEFICIARY_INACTIVE" ->
            "This beneficiary has been removed. Add or select an active verified account."
        "BENEFICIARY_NOT_FOUND" ->
            "This beneficiary is no longer available on your account. Please select or add another."
        "BENEFICIARY_IN_USE" ->
            cleaned ?: "This beneficiary has a withdrawal in progress and cannot be removed or changed yet."
        "BENEFICIARY_DESTINATION_MISMATCH" ->
            "The account details no longer match the verified beneficiary. Please re-verify the account."
        INSUFFICIENT_FUNDS_CODE ->
            cleaned ?: "Insufficient available balance for this withdrawal (including any funds already on hold)."
        "TOO_MANY_OPEN_WITHDRAWALS" ->
            cleaned ?: "You have too many open withdrawals. Wait for one to finish or cancel an eligible request."
        WITHDRAWAL_NOT_CANCELLABLE_CODE, WITHDRAWAL_STATE_ERROR_CODE ->
            cleaned ?: "This withdrawal has already moved past the stage where it can be cancelled."
        "WITHDRAWAL_NOT_FOUND" ->
            "This withdrawal could not be found on your account."
        "IDEMPOTENCY_CONFLICT" ->
            "This request attempt was already submitted with different details. Review the " +
                "amount and beneficiary before trying a new request."
        "PHONE_NOT_VERIFIED" ->
            "Please verify your phone number before managing bank accounts or withdrawals."
        "RATE_LIMITED" ->
            cleaned ?: "Too many attempts. Please wait a few minutes and try again."
        "PAYLOAD_TOO_LARGE" ->
            "This request was too large to process. Review the details and try again."
        "UNSUPPORTED_MEDIA_TYPE" ->
            "KoboPay could not read this request format. Please update the app and try again."
        "INVALID_JSON", "INVALID_REQUEST_BODY", "VALIDATION_ERROR" ->
            cleaned ?: "Check the withdrawal amount and account details."
        else -> if (httpCode == 401) {
            "Your session has expired. Please sign in again."
        } else cleaned ?: when {
            httpCode == 401 -> "Your session has expired. Please sign in again."
            httpCode == 429 -> "Too many attempts. Please wait a few minutes and try again."
            httpCode == null -> "KoboPay could not read the server's response. If you retry, the same request " +
                "attempt is reused so you will not be charged twice."
            httpCode >= 500 && holdMayBeCommitted ->
                "KoboPay could not confirm the outcome ($httpCode). Your withdrawal may already be " +
                    "recorded and held. Refresh history to check before retrying with the same request key."
            httpCode >= 500 ->
                "KoboPay hit a temporary server error ($httpCode). Retrying reuses the same request " +
                    "key so your money cannot be held twice."
            else -> "Withdrawal request failed ($httpCode)."
        }
    }
}

/** Abstraction so ViewModels are exercised against deterministic fakes without network. */
interface WithdrawalDataSource {
    suspend fun loadBanks(search: String? = null): WithdrawalResult<BankDirectoryResponse>
    suspend fun resolveAccount(bankCode: String, accountNumber: String): WithdrawalResult<ResolveAccountResponse>
    suspend fun saveBeneficiary(bankCode: String, accountNumber: String): WithdrawalResult<SaveBeneficiaryResponse>
    suspend fun loadBeneficiaries(): WithdrawalResult<BeneficiaryListResponse>
    suspend fun deleteBeneficiary(beneficiaryId: String): WithdrawalResult<BeneficiaryMutationResponse>
    suspend fun createWithdrawal(request: CreateWithdrawalRequest): WithdrawalResult<WithdrawalMutationResponse>
    suspend fun loadWithdrawals(page: Int = 1, limit: Int = 20): WithdrawalResult<WithdrawalListResponse>
    suspend fun loadWithdrawalDetail(reference: String): WithdrawalResult<WithdrawalDetailResponse>
    suspend fun cancelWithdrawal(reference: String): WithdrawalResult<WithdrawalMutationResponse>
    suspend fun loadPayoutStatus(reference: String): WithdrawalResult<PayoutStatusResponse>
    suspend fun initiatePayout(reference: String, beneficiaryId: String): WithdrawalResult<WithdrawalMutationResponse>
}

/**
 * Authenticated client for Phase 6A/6B endpoints. Never computes balances,
 * invents account names, or asserts payout completion on its own.
 */
class WithdrawalRepository(
    private val api: WithdrawalApi,
    private val gson: Gson
) : WithdrawalDataSource {

    override suspend fun loadBanks(search: String?): WithdrawalResult<BankDirectoryResponse> = call {
        api.banks(search?.trim()?.takeIf { it.isNotEmpty() })
    }

    override suspend fun resolveAccount(
        bankCode: String,
        accountNumber: String
    ): WithdrawalResult<ResolveAccountResponse> = call {
        api.resolveAccount(ResolveAccountRequest(bankCode.trim(), accountNumber.trim()))
    }

    override suspend fun saveBeneficiary(
        bankCode: String,
        accountNumber: String
    ): WithdrawalResult<SaveBeneficiaryResponse> = call {
        api.saveBeneficiary(SaveBeneficiaryRequest(bankCode.trim(), accountNumber.trim()))
    }

    override suspend fun loadBeneficiaries(): WithdrawalResult<BeneficiaryListResponse> = call {
        api.beneficiaries(page = 1, limit = 100, includeInactive = false)
    }

    override suspend fun deleteBeneficiary(
        beneficiaryId: String
    ): WithdrawalResult<BeneficiaryMutationResponse> = call {
        api.deleteBeneficiary(beneficiaryId)
    }

    override suspend fun createWithdrawal(
        request: CreateWithdrawalRequest
    ): WithdrawalResult<WithdrawalMutationResponse> = call(mutationMayHold = true) {
        api.createWithdrawal(request)
    }

    override suspend fun loadWithdrawals(
        page: Int,
        limit: Int
    ): WithdrawalResult<WithdrawalListResponse> = call {
        api.withdrawals(page = page, limit = limit)
    }

    override suspend fun loadWithdrawalDetail(
        reference: String
    ): WithdrawalResult<WithdrawalDetailResponse> = call {
        api.withdrawal(reference)
    }

    override suspend fun cancelWithdrawal(
        reference: String
    ): WithdrawalResult<WithdrawalMutationResponse> = call {
        api.cancelWithdrawal(reference)
    }

    override suspend fun loadPayoutStatus(
        reference: String
    ): WithdrawalResult<PayoutStatusResponse> = call {
        api.payoutStatus(reference)
    }

    override suspend fun initiatePayout(
        reference: String,
        beneficiaryId: String
    ): WithdrawalResult<WithdrawalMutationResponse> = call(mutationMayHold = true) {
        api.initiatePayout(reference, InitiatePayoutRequest(beneficiaryId))
    }

    private suspend fun <T> call(
        mutationMayHold: Boolean = false,
        block: suspend () -> T
    ): WithdrawalResult<T> = try {
        WithdrawalResult.Success(normalizeWithdrawalPayload(block()))
    } catch (exception: HttpException) {
        val httpCode = exception.code()
        val envelope = exception.response()?.errorBody()?.string()?.let { raw ->
            runCatching { gson.fromJson(raw, WithdrawalErrorEnvelope::class.java) }.getOrNull()
        }
        val serverCode = envelope?.error?.code?.trim()?.takeIf { it.isNotEmpty() }
        val fieldMessage = envelope?.error?.fields?.values?.firstOrNull()
        val serverMessage = listOfNotNull(
            envelope?.error?.message?.takeIf { it.isNotBlank() },
            fieldMessage?.takeIf { it.isNotBlank() }
        ).joinToString(" — ").takeIf { it.isNotBlank() }
        val persistedReference = envelope?.error?.details?.stringDetail("withdrawalReference")
        val reasonCode = envelope?.error?.details?.stringDetail("reasonCode")
        val readinessBlocked = httpCode == 503 && serverCode in WITHDRAWAL_UNAVAILABLE_CODES
        // 502 PAYOUT_PROVIDER_REJECTED is our server's deterministic mapping of a definitive
        // provider rejection (not an edge/server outage); replaying the same key cannot succeed.
        val definitiveDomainRejection = serverCode == PAYOUT_PROVIDER_REJECTED_CODE
        val uncertain = !readinessBlocked && !definitiveDomainRejection && (httpCode == null || httpCode >= 500)
        val holdMayBeCommitted = mutationMayHold && (
            serverCode in POST_HOLD_PAYOUT_ERROR_CODES ||
                (persistedReference != null && serverCode != INSUFFICIENT_FUNDS_CODE && httpCode != 422) ||
                uncertain
        )
        WithdrawalResult.Failure(
            message = withdrawalFailureMessage(
                serverCode = serverCode,
                httpCode = httpCode,
                serverMessage = serverMessage,
                holdMayBeCommitted = holdMayBeCommitted,
                withdrawalReference = persistedReference
            ),
            code = serverCode,
            httpCode = httpCode,
            unauthorized = httpCode == 401,
            unavailable = readinessBlocked,
            uncertainOutcome = uncertain,
            withdrawalReference = persistedReference,
            reasonCode = reasonCode,
            holdMayBeCommitted = holdMayBeCommitted
        )
    } catch (exception: IOException) {
        WithdrawalResult.Failure(
            message = "Connection interrupted. Check your internet and tap retry — KoboPay will " +
                "safely reuse the same request so it cannot be submitted twice.",
            network = true,
            uncertainOutcome = true,
            holdMayBeCommitted = mutationMayHold
        )
    } catch (exception: CancellationException) {
        throw exception
    } catch (exception: Exception) {
        WithdrawalResult.Failure(
            message = withdrawalFailureMessage(null, null, null, holdMayBeCommitted = mutationMayHold),
            uncertainOutcome = true,
            holdMayBeCommitted = mutationMayHold
        )
    }
}

private fun Map<String, JsonElement>.stringDetail(key: String): String? =
    this[key]
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
        ?.asString
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let(::scrubNubans)
