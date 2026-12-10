package com.kobopay.app.ui.withdrawals

import com.kobopay.app.data.wallet.formatNgn
import com.kobopay.app.data.wallet.formatWalletTransactionDateTime
import com.kobopay.app.data.withdrawals.BankDto
import com.kobopay.app.data.withdrawals.BeneficiaryDto
import com.kobopay.app.data.withdrawals.PayoutAttemptDto
import com.kobopay.app.data.withdrawals.SandboxPayoutSummaryDto
import com.kobopay.app.data.withdrawals.WithdrawalDto
import com.kobopay.app.data.withdrawals.WithdrawalResult
import com.kobopay.app.data.withdrawals.scrubNubans
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID

/**
 * Pure JVM presentation & validation logic for Phase 6C withdrawals.
 *
 * Contains no Android imports so every rule can be unit tested on the JVM.
 * Nothing here computes wallet balances or invents provider state: available
 * balance inputs always come from backend responses.
 */
object WithdrawalLimits {
    /** ₦100.00 — matches backend MIN_WITHDRAWAL_KOBO. */
    const val MIN_KOBO = 10_000L

    /** ₦1,000,000.00 — matches backend MAX_WITHDRAWAL_KOBO (Phase 6I). */
    const val MAX_KOBO = 100_000_000L

    const val MIN_NAIRA_LABEL = "₦100.00"
    const val MAX_NAIRA_LABEL = "₦1,000,000.00"
}

private val NAIRA_INPUT_REGEX = Regex("""^([0-9]{1,12})(?:\.([0-9]{1,2}))?$""")
private val IDEMPOTENCY_KEY_REGEX = Regex("^[A-Za-z0-9._:-]{8,200}$")

const val WITHDRAWAL_AMOUNT_REQUIRED = "Enter an amount to withdraw."
const val WITHDRAWAL_AMOUNT_MALFORMED = "Use digits only, with at most two decimal places."
const val WITHDRAWAL_AMOUNT_BELOW_MIN = "Minimum withdrawal is ${WithdrawalLimits.MIN_NAIRA_LABEL}."
const val WITHDRAWAL_AMOUNT_ABOVE_MAX = "Maximum withdrawal is ${WithdrawalLimits.MAX_NAIRA_LABEL}."
const val WITHDRAWAL_BENEFICIARY_REQUIRED = "Select a verified bank account to continue."
const val WITHDRAWAL_BENEFICIARY_EXPIRED =
    "This account's verification has expired. Re-verify it before withdrawing."
const val WITHDRAWAL_BENEFICIARY_INACTIVE =
    "This bank account was removed. Add and verify it again before withdrawing."
const val WITHDRAWAL_BANK_REQUIRED = "Select a bank first."
const val WITHDRAWAL_NUBAN_INVALID = "Enter the 10-digit NUBAN account number."

/** Exact decimal-string naira → integer kobo conversion (never uses Double/Float). */
fun withdrawalNairaToKobo(input: String): String? {
    val match = NAIRA_INPUT_REGEX.matchEntire(input.trim()) ?: return null
    val whole = match.groupValues[1]
    val fraction = match.groupValues[2].padEnd(2, '0')
    return runCatching {
        BigDecimal("$whole.$fraction").movePointRight(2).toBigIntegerExact().toString()
    }.getOrNull()
}

/** Plain editable naira string for quick-amount chips (e.g. "5000.00"), from backend kobo. */
fun koboToNairaInput(kobo: String): String? = runCatching {
    val value = BigDecimal(kobo.trim()).movePointLeft(2).setScale(2, RoundingMode.UNNECESSARY)
    if (value.signum() < 0) null else value.toPlainString()
}.getOrNull()

sealed interface WithdrawalAmountValidation {
    data class Valid(val amountKobo: String, val display: String) : WithdrawalAmountValidation
    data class Invalid(val message: String) : WithdrawalAmountValidation
}

/**
 * Validates naira input against backend limits. When the backend has reported an
 * [availableBalanceKobo], an obvious over-balance entry is caught early for UX —
 * the backend remains authoritative and re-checks atomically on submission.
 */
fun validateWithdrawalAmount(
    input: String,
    availableBalanceKobo: String? = null
): WithdrawalAmountValidation {
    if (input.isBlank()) return WithdrawalAmountValidation.Invalid(WITHDRAWAL_AMOUNT_REQUIRED)
    val kobo = withdrawalNairaToKobo(input)
        ?: return WithdrawalAmountValidation.Invalid(WITHDRAWAL_AMOUNT_MALFORMED)
    val amount = kobo.toLongOrNull()
        ?: return WithdrawalAmountValidation.Invalid(WITHDRAWAL_AMOUNT_ABOVE_MAX)
    if (amount < WithdrawalLimits.MIN_KOBO) {
        return WithdrawalAmountValidation.Invalid(WITHDRAWAL_AMOUNT_BELOW_MIN)
    }
    if (amount > WithdrawalLimits.MAX_KOBO) {
        return WithdrawalAmountValidation.Invalid(WITHDRAWAL_AMOUNT_ABOVE_MAX)
    }
    val available = availableBalanceKobo?.trim()?.toBigIntegerOrNull()
    if (available != null && kobo.toBigInteger() > available) {
        return WithdrawalAmountValidation.Invalid(
            "Amount exceeds your available balance of ${formatNgn(available.toString())}."
        )
    }
    return WithdrawalAmountValidation.Valid(amount.toString(), formatNgn(amount.toString()))
}

/** Keeps only ASCII digits, capped at 10 characters (Unicode digits rejected). */
fun sanitizeNubanInput(raw: String): String = raw.filter { it in '0'..'9' }.take(10)

fun isValidNuban(raw: String): Boolean = raw.length == 10 && raw.all { it in '0'..'9' }

/**
 * Always renders a masked NUBAN on screen, even if an unexpected payload ever
 * contained raw digits in a masked field.
 */
fun displayMaskedAccount(maskedOrRaw: String): String {
    val scrubbed = scrubNubans(maskedOrRaw.trim())
    return if (scrubbed.isEmpty()) "******" else scrubbed
}

/** Filters the backend bank directory by name, code, or slug (case-insensitive). */
fun filterBanks(banks: List<BankDto>, query: String): List<BankDto> {
    val normalized = query.trim().lowercase()
    if (normalized.isEmpty()) return banks
    return banks.filter { bank ->
        bank.name.lowercase().contains(normalized) ||
            bank.code.contains(normalized) ||
            bank.slug?.lowercase()?.contains(normalized) == true
    }
}

// ---------------------------------------------------------------------------
// Idempotency attempt retention
// ---------------------------------------------------------------------------

fun newWithdrawalIdempotencyKey(uuid: () -> String = { UUID.randomUUID().toString() }): String =
    "wdr-app-${uuid()}"

fun isValidWithdrawalIdempotencyKey(key: String): Boolean = IDEMPOTENCY_KEY_REGEX.matches(key)

/**
 * One logical user submission attempt. Retained across process/config recreation
 * and across uncertain retries so a dropped response can never create two holds.
 */
data class PendingWithdrawalAttempt(
    val beneficiaryId: String?,
    val amountKobo: String,
    val idempotencyKey: String,
    val destinationKey: String? = null
)

/**
 * Returns the key to use for a new submission:
 * - same beneficiary + same exact kobo amount with a retained uncertain attempt →
 *   REUSES its idempotency key;
 * - changed amount/beneficiary, prior success, or prior definitive 4xx → mints a
 *   fresh key (important: 422 INSUFFICIENT_FUNDS records a REJECTED row under the
 *   old key, so retrying after funding must NOT reuse it).
 */
fun resolveWithdrawalAttempt(
    prior: PendingWithdrawalAttempt?,
    beneficiaryId: String?,
    amountKobo: String,
    destinationKey: String? = null,
    generateKey: () -> String = ::newWithdrawalIdempotencyKey
): PendingWithdrawalAttempt {
    if (
        prior != null &&
        prior.beneficiaryId == beneficiaryId &&
        prior.destinationKey == destinationKey &&
        prior.amountKobo == amountKobo &&
        isValidWithdrawalIdempotencyKey(prior.idempotencyKey)
    ) {
        return prior
    }
    return PendingWithdrawalAttempt(beneficiaryId, amountKobo, generateKey(), destinationKey)
}

/**
 * Keep the key ONLY when the server may have committed without us seeing the
 * response (network drop, unreadable body, HTTP 5xx). Any 2xx or 4xx is a
 * definitive server answer: clear the key so the next deliberate tap starts a
 * fresh attempt.
 */
fun nextAttemptAfterResult(
    attempt: PendingWithdrawalAttempt,
    result: WithdrawalResult<*>
): PendingWithdrawalAttempt? = when (result) {
    is WithdrawalResult.Success -> null
    is WithdrawalResult.Failure -> if (result.uncertainOutcome) attempt else null
}

// ---------------------------------------------------------------------------
// Backend status mapping & cancellation eligibility
// ---------------------------------------------------------------------------

enum class WithdrawalStatusTone { POSITIVE, PENDING, WARNING, NEGATIVE, NEUTRAL }

enum class WithdrawalErrorKind {
    SESSION_EXPIRED,
    NETWORK,
    UNAVAILABLE,
    INSUFFICIENT_FUNDS,
    VALIDATION,
    CONFLICT,
    SERVER
}

fun WithdrawalResult.Failure.toErrorKind(): WithdrawalErrorKind = when {
    unauthorized -> WithdrawalErrorKind.SESSION_EXPIRED
    network -> WithdrawalErrorKind.NETWORK
    unavailable || (httpCode == 503 && !uncertainOutcome) -> WithdrawalErrorKind.UNAVAILABLE
    code == "INSUFFICIENT_FUNDS" -> WithdrawalErrorKind.INSUFFICIENT_FUNDS
    httpCode == 400 || httpCode == 413 || httpCode == 415 || code == "VALIDATION_ERROR" ||
        code == "INVALID_JSON" || code == "INVALID_REQUEST_BODY" || code == "ACCOUNT_NOT_RESOLVED" ||
        code == "BENEFICIARY_VERIFICATION_EXPIRED" -> WithdrawalErrorKind.VALIDATION
    httpCode == 409 -> WithdrawalErrorKind.CONFLICT
    else -> WithdrawalErrorKind.SERVER
}

/** Conservative fallback when a legacy server returns a hold journal without a linked withdrawal row. */
const val WITHDRAWAL_HOLD_RECORDED_STATUS = "HOLD_RECORDED"
const val WITHDRAWAL_RELEASE_RECORDED_STATUS = "RELEASE_RECORDED"

fun withdrawalStatusLabel(status: String): String = when (status.trim().uppercase()) {
    "PENDING" -> "Pending"
    "RESERVED" -> "Reserved"
    "PROCESSING" -> "Processing"
    "COMPLETED" -> "Completed"
    "FAILED" -> "Failed"
    "CANCELLED" -> "Cancelled"
    "REJECTED" -> "Rejected"
    "RECONCILIATION_REQUIRED" -> "Under review"
    WITHDRAWAL_HOLD_RECORDED_STATUS -> "Hold recorded"
    WITHDRAWAL_RELEASE_RECORDED_STATUS -> "Release recorded"
    else -> status.replace('_', ' ').lowercase()
        .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
}

fun withdrawalStatusTone(status: String): WithdrawalStatusTone = when (status.trim().uppercase()) {
    "COMPLETED" -> WithdrawalStatusTone.POSITIVE
    "PENDING", "RESERVED", "PROCESSING", WITHDRAWAL_HOLD_RECORDED_STATUS -> WithdrawalStatusTone.PENDING
    "RECONCILIATION_REQUIRED" -> WithdrawalStatusTone.WARNING
    "FAILED", "REJECTED" -> WithdrawalStatusTone.NEGATIVE
    else -> WithdrawalStatusTone.NEUTRAL
}

/**
 * True while a visible receipt should poll the read-only backend detail endpoint
 * for webhook/sweep progress (e.g. Paystack OTP approval -> independent verify).
 * Terminal rows and sticky RECONCILIATION_REQUIRED rows never auto-poll.
 */
fun shouldPollWithdrawalDetail(withdrawal: WithdrawalDto?): Boolean {
    if (withdrawal == null || withdrawal.isTerminal) return false
    if (withdrawal.settlementLedgerTransactionId != null || withdrawal.releaseLedgerTransactionId != null) {
        return false
    }
    return when (withdrawal.status.trim().uppercase()) {
        "PENDING", "RESERVED", "PROCESSING" -> true
        else -> false
    }
}

/** True when Paystack reported `otp` / transfer approval is pending on the latest attempt. */
fun isAwaitingTransferApproval(
    withdrawal: WithdrawalDto,
    payout: SandboxPayoutSummaryDto?
): Boolean {
    if (!withdrawal.status.trim().equals("PROCESSING", ignoreCase = true)) return false
    val attempt = payout?.latestAttempt ?: return false
    if (attempt.quarantineReason != null) return false
    return attempt.state.trim().equals("AWAITING_APPROVAL", ignoreCase = true) ||
        attempt.verifiedStatus?.trim()?.equals("otp", ignoreCase = true) == true
}

/**
 * True only when the server payload carries actual dispatch evidence:
 * a recorded provider submission timestamp (`initiatedAt`, set by the backend
 * only immediately before POST /transfer), a provider transfer code, or an
 * attempt that moved past `INITIATION_UNKNOWN`. NEVER inferred from the
 * `PROCESSING` withdrawal status or the `PAYOUT_INITIATED` audit event
 * (that event marks payout preparation, not a provider call).
 */
fun isProviderDispatched(
    withdrawal: WithdrawalDto?,
    payout: SandboxPayoutSummaryDto?
): Boolean {
    val attempt = payout?.latestAttempt
    if (attempt?.initiatedAt != null) return true
    if (!attempt?.transferCode.isNullOrBlank()) return true
    if (!payout?.transferCode.isNullOrBlank()) return true
    val state = attempt?.state?.trim()?.uppercase()
    if (state != null && state.isNotEmpty() && state != "INITIATION_UNKNOWN") return true
    return false
}

/** True when an independently verified provider result reports failure/rejection. */
fun isProviderRejected(payout: SandboxPayoutSummaryDto?): Boolean {
    val attempt = payout?.latestAttempt ?: return false
    if (!attempt.independentlyVerified) return false
    val state = attempt.state.trim().uppercase()
    val verified = attempt.verifiedStatus?.trim()?.lowercase()
    return state == "VERIFIED_FAILED" ||
        verified == "failed" ||
        verified == "rejected" ||
        verified == "reversed"
}

/**
 * True when the provider result was independently verified and it is NOT a
 * failure/rejection (the backend sets `independently_verified_at` for any
 * independently verified outcome — failure evidence lives in
 * `VERIFIED_FAILED` / `verifiedStatus ∈ {failed, rejected, reversed}`).
 * Never true without the server's verification flags.
 */
fun isProviderVerifiedSuccess(payout: SandboxPayoutSummaryDto?): Boolean {
    val attempt = payout?.latestAttempt ?: return false
    return attempt.independentlyVerified && !isProviderRejected(payout)
}

fun hasSettlementLedgerEvidence(
    withdrawal: WithdrawalDto?,
    payout: SandboxPayoutSummaryDto?
): Boolean =
    withdrawal?.settlementLedgerTransactionId != null ||
        payout?.settlementLedgerTransactionId != null ||
        payout?.latestAttempt?.settlementLedgerTransactionId != null

fun hasReleaseLedgerEvidence(
    withdrawal: WithdrawalDto?,
    payout: SandboxPayoutSummaryDto?
): Boolean =
    withdrawal?.releaseLedgerTransactionId != null ||
        payout?.latestAttempt?.releaseLedgerTransactionId != null

private fun attemptDispatchEvidence(attempt: PayoutAttemptDto): Boolean =
    attempt.initiatedAt != null || !attempt.transferCode.isNullOrBlank()

/**
 * Evidence-based provider stage wording for the receipt. Never claims a
 * submission happened when the attempt carries no dispatch evidence.
 */
fun providerStageLabel(attempt: PayoutAttemptDto): String = when (attempt.state.trim().uppercase()) {
    "INITIATION_UNKNOWN" ->
        if (attemptDispatchEvidence(attempt)) {
            "Submission attempted · awaiting provider confirmation"
        } else {
            "Not sent — awaiting operator approval"
        }
    "SUBMITTED" -> "Submitted · awaiting independent verification"
    "AWAITING_APPROVAL" -> "Awaiting Paystack transfer OTP approval"
    "VERIFIED_SUCCESS" -> "Independently verified success"
    "VERIFIED_FAILED" -> "Independently verified failure"
    "INITIATION_FAILED" -> "Rejected before provider acceptance"
    "QUARANTINED" -> "Paused for KoboPay review"
    else -> attempt.state.replace('_', ' ')
}

fun withdrawalFailureLabel(code: String?): String? = when (code?.trim()?.uppercase()) {
    null, "", "OWNER_CANCELLED", "CUSTOMER_REQUESTED" -> null
    "INSUFFICIENT_FUNDS" -> "Insufficient available balance"
    "RESERVATION_INCOMPLETE" -> "Reservation could not be completed"
    "PAYOUT_FAILED" -> "Bank payout failed"
    "PAYOUT_BLOCKED" -> "Payout blocked before submission"
    "PAYOUT_REVERSED", "REVERSED_AFTER_SETTLEMENT" -> "Bank payout was reversed after settlement"
    "POST_SETTLEMENT_STATUS_CHANGE", "SUCCEEDED_AFTER_RELEASE" -> "Provider status changed after closure"
    "TRANSFER_ACTIVE_AFTER_CLOSE" -> "Provider transfer still active after closure"
    "PROVIDER_INITIATION_REJECTED" -> "Provider rejected the transfer request"
    "VALIDATION_ERROR" -> "Invalid request details"
    "AMOUNT_MISMATCH" -> "Provider amount mismatch"
    "REFERENCE_MISMATCH", "TRANSFER_CODE_MISMATCH", "INVALID_TRANSFER_CODE", "MISSING_TRANSFER_CODE" ->
        "Provider transfer reference mismatch"
    "ATTEMPT_STATE_DRIFT" -> "Unexpected payout state change"
    "UNKNOWN_PROVIDER_STATUS" -> "Unrecognized provider status"
    "LIVE_DOMAIN_FORBIDDEN" -> "Blocked non-sandbox provider response"
    "MISSING_TEST_DOMAIN" -> "Provider environment could not be confirmed"
    "WEBHOOK_STATUS_CONFLICT" -> "Conflicting provider status"
    "WEBHOOK_PAYLOAD_CONFLICT" -> "Conflicting provider notification"
    "PAYOUT_MAX_AGE_EXCEEDED" -> "Timed out awaiting provider confirmation"
    "MAX_VERIFICATION_ATTEMPTS_EXCEEDED" -> "Provider could not be reached to confirm status"
    else -> code.replace('_', ' ').lowercase()
        .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
}

/**
 * Accurate, non-committal explanation of a backend status. Never claims funds
 * settled or were released unless the backend's own fields say so.
 */
fun withdrawalStatusDetail(
    withdrawal: WithdrawalDto,
    payout: SandboxPayoutSummaryDto? = null
): String = when (withdrawal.status.trim().uppercase()) {
    "PENDING" ->
        "Request recorded. Waiting for KoboPay to place a hold on your wallet."
    "RESERVED" ->
        "The amount is on hold in your wallet. Bank payout has not started; you can still cancel."
    "PROCESSING" ->
        when {
            isAwaitingTransferApproval(withdrawal, payout) ->
                "Awaiting Paystack transfer approval (Paystack sent a transfer OTP for this sandbox " +
                    "transfer). Your funds remain on hold — NOT yet paid out. Status stays Processing " +
                    "until Paystack approves the transfer and KoboPay independently verifies it."
            isProviderVerifiedSuccess(payout) ->
                "Payment provider confirmed the transfer. KoboPay is completing the settlement ledger " +
                    "entry — your funds remain reserved until settlement posts. This is not yet a completed withdrawal."
            isProviderDispatched(withdrawal, payout) ->
                "Submitted to payment provider — confirmation pending. Your funds remain on hold until " +
                    "KoboPay independently verifies the transfer; never from the submission alone."
            else ->
                "Awaiting operator approval — funds reserved; payment not yet sent. No payment provider " +
                    "has been contacted yet; KoboPay sends only after operator approval and independent verification."
        }
    "COMPLETED" ->
        if (hasSettlementLedgerEvidence(withdrawal, payout)) {
            if (isProviderRejected(payout)) {
                // Contradictory evidence: settlement journal with a provider-verified failure —
                // do not reassure; flag for review.
                "Withdrawal marked completed, but the provider result was verified as rejected. " +
                    "KoboPay's records are being reviewed; see the release journal for returned funds."
            } else {
                "Withdrawal completed. Payment provider confirmed the transfer — independently verified — " +
                    "and the settlement ledger entry was recorded."
            }
        } else if (isProviderVerifiedSuccess(payout)) {
            // Provider confirmed the transfer independently, but no settlement journal is
            // present yet — never claim a settlement entry the backend hasn't posted.
            "Withdrawal completed. Payment provider confirmed the transfer — independently verified. " +
                "Settlement ledger confirmation is still pending."
        } else {
            "Marked completed by KoboPay's ledger."
        }
    "FAILED" -> {
        val providerRejected = isProviderRejected(payout)
        val reason = withdrawalFailureLabel(withdrawal.failureCode)
        val prefix = when {
            providerRejected && reason != null -> "Payment provider rejected the transfer ($reason). "
            providerRejected -> "Payment provider rejected the transfer. "
            reason != null -> "$reason. "
            else -> "This withdrawal failed. "
        }
        prefix + if (hasReleaseLedgerEvidence(withdrawal, payout)) {
            "Reserved funds released. The held amount was released back to your available balance."
        } else {
            "No settlement was recorded. Refresh for the latest balance status."
        }
    }
    "CANCELLED" ->
        if (hasReleaseLedgerEvidence(withdrawal, payout)) {
            "Cancelled and the held amount was released back to your available balance."
        } else {
            "Cancelled before any funds were held."
        }
    "REJECTED" -> {
        val reason = withdrawalFailureLabel(withdrawal.failureCode)
        if (reason != null) "Rejected: $reason. No funds were held."
        else "Rejected before any funds were held."
    }
    "RECONCILIATION_REQUIRED" -> {
        val reason = withdrawalFailureLabel(
            payout?.latestAttempt?.quarantineReason ?: withdrawal.failureCode
        )
        val detail = if (reason != null) " ($reason)" else ""
        if (withdrawal.settlementLedgerTransactionId != null) {
            "Paused for KoboPay review$detail. This payout was settled before a reversal or " +
                "conflict was detected; no further automatic ledger changes will be made."
        } else {
            "Paused for KoboPay review$detail. Your funds remain reserved and no automatic " +
                "ledger changes will be made while the provider record is checked."
        }
    }
    else -> "Status reported by KoboPay."
}

/**
 * Self-service cancellation is allowed only while the backend still reports
 * PENDING (unheld) or RESERVED (held, payout not started). The server enforces
 * this authoritatively with 409 WITHDRAWAL_NOT_CANCELLABLE.
 */
fun isCancellableWithdrawal(withdrawal: WithdrawalDto?): Boolean {
    val status = withdrawal?.status?.trim()?.uppercase() ?: return false
    if (withdrawal.isTerminal || withdrawal.settlementLedgerTransactionId != null) return false
    return status == "PENDING" || status == "RESERVED"
}

fun isBeneficiarySelectable(beneficiary: BeneficiaryDto): Boolean =
    beneficiary.isActive && !beneficiary.verificationExpired

/** Re-verification is only meaningful for an ACTIVE beneficiary whose 24h verification lapsed. */
fun isBeneficiaryReverifyEligible(beneficiary: BeneficiaryDto): Boolean =
    beneficiary.isActive && beneficiary.verificationExpired

fun auditEventLabel(eventType: String): String = when (eventType.trim().uppercase()) {
    "REQUEST_CREATED" -> "Request created"
    "STATUS_CHANGED" -> "Status updated"
    "FUNDS_HELD" -> "Funds placed on hold"
    "FUNDS_RELEASED" -> "Held funds released"
    "BENEFICIARY_BOUND" -> "Verified bank account linked"
    "PAYOUT_INITIATED" -> "Payout preparation recorded — not a provider submission"
    "PAYOUT_VERIFIED" -> "Independently verified with provider"
    "PAYOUT_SETTLED" -> "Settlement posted"
    "PAYOUT_FAILED" -> "Payout failed"
    "PAYOUT_QUARANTINED" -> "Flagged for KoboPay review"
    "IDEMPOTENT_REPLAY" -> "Duplicate request safely ignored"
    else -> eventType.replace('_', ' ').lowercase()
        .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
}


/** Queueing is allowed only for an untouched RESERVED hold, before any payout record or ledger settlement exists. */
fun canQueueWithdrawalForReview(
    withdrawal: WithdrawalDto?,
    payout: SandboxPayoutSummaryDto?,
    payoutExecution: com.kobopay.app.data.withdrawals.PayoutExecutionDto?
): Boolean {
    if (withdrawal == null || payout != null) return false
    if (!withdrawal.status.equals("RESERVED", ignoreCase = true)) return false
    if (withdrawal.isTerminal) return false
    if (withdrawal.settlementLedgerTransactionId != null || withdrawal.releaseLedgerTransactionId != null) return false
    return payoutExecution?.enabled == true
}

/** Preselect only an exact destination match; never silently choose an unrelated beneficiary. */
fun defaultPayoutQueueBeneficiary(
    beneficiaries: List<BeneficiaryDto>,
    destination: com.kobopay.app.data.withdrawals.WithdrawalDestinationDto?
): BeneficiaryDto? {
    destination ?: return null
    return beneficiaries.firstOrNull { beneficiary ->
        beneficiary.bankCode == destination.bankCode &&
            beneficiary.accountNumberMasked == destination.accountNumberMasked &&
            beneficiary.accountName.equals(destination.accountName, ignoreCase = true) &&
            isBeneficiarySelectable(beneficiary)
    }
}

fun formatWithdrawalTimestamp(raw: String?): String {
    val value = raw?.takeIf { it.isNotBlank() } ?: return "—"
    val parsed = formatWalletTransactionDateTime(value)
    return if (parsed.time.isBlank()) parsed.date else "${parsed.date}, ${parsed.time}"
}

/** Short reference for list rows; full reference is always shown on the receipt. */
fun shortWithdrawalReference(reference: String): String =
    if (reference.length <= 18) reference else "${reference.take(12)}…${reference.takeLast(6)}"

/** True when completion may be displayed — strictly mirrors server status. */
fun isCompletedWithdrawal(withdrawal: WithdrawalDto?): Boolean =
    withdrawal?.status?.trim()?.equals("COMPLETED", ignoreCase = true) == true
