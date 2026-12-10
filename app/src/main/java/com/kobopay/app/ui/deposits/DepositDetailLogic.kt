package com.kobopay.app.ui.deposits

import com.kobopay.app.data.deposits.DepositDto
import com.kobopay.app.data.deposits.DepositEvidenceDto
import com.kobopay.app.data.deposits.DepositReconciliationDto
import com.kobopay.app.data.deposits.DepositRecoveryDto
import com.kobopay.app.data.deposits.DepositRecoverySettlementDto
import com.kobopay.app.data.deposits.DepositWebhookReceiptDto
import com.kobopay.app.data.wallet.formatNgn
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Phase 5E deposit detail screen state.
 *
 * Everything shown here is a projection of backend evidence: the intent status,
 * the Paystack reference, the recorded reconciliation checks and the durable
 * webhook receipts. The screen offers actions the backend declares as allowed
 * (`recovery.action`) and never invents one — nothing on this screen can credit
 * a deposit.
 */
data class DepositDetailUiState(
    val reference: String,
    val isLoading: Boolean = true,
    val isRecovering: Boolean = false,
    val loadError: String? = null,
    val deposit: DepositDto? = null,
    val evidence: DepositEvidenceDto? = null,
    val actionMessage: String? = null,
    val actionError: String? = null,
    /** Settled by this recovery attempt, when the backend credited it. */
    val credited: Boolean = false
) {
    val classification: String get() = evidence?.classification ?: "UNKNOWN"
    val recoveryAction: String get() = evidence?.recovery?.action ?: "NONE"
    val canRefresh: Boolean get() = !isRecovering && !isLoading
    val canRecover: Boolean get() = recoveryAction == "RECHECK" && !isRecovering
    val summary: String get() = depositDetailMessage(evidence, loadError)
}

/** What the detail screen says, in one sentence, for the current evidence. */
fun depositDetailMessage(evidence: DepositEvidenceDto?, loadError: String?): String {
    if (loadError != null) return loadError
    if (evidence == null) return "Reading this deposit's payment evidence…"
    val reason = verificationReasonLabel(evidence.recovery?.reason)
    return when (evidence.classification) {
        "SETTLED" ->
            "Credited to your wallet on ${label(evidence.postedAt) ?: "record"}. Nothing is owed."
        "PAID_AWAITING_SETTLEMENT" ->
            "Paystack confirmed this payment, but crediting your wallet has not completed yet. " +
                "KoboPay retries automatically, and a status check retries it now."
        "PARKED_MISMATCH" ->
            "A Paystack charge exists for this deposit, but it could not be matched automatically" +
                (reason?.let { " ($it)" } ?: "") +
                ". Nothing has been credited. Automatic crediting is refused for this case, so it " +
                "needs a manual review."
        "TERMINAL_WITH_PAYMENT" ->
            "This request was closed, yet Paystack has a successful charge linked to it. Nothing " +
                "has been credited automatically: a closed request is never reopened by a status " +
                "check, so this needs a manual review."
        "EXPIRED_UNPAID" ->
            "Nothing was charged for this request and nothing is owed. Start a new deposit " +
                "request to add money."
        "IN_FLIGHT" ->
            if (evidence.expiredByTime) {
                "This request is past its expiry on screen, but its Paystack checkout still " +
                    "exists, so it can still be paid. KoboPay credits your wallet only when " +
                    "Paystack confirms the payment."
            } else {
                "Paystack has not reported a completed charge yet. KoboPay keeps checking and " +
                    "credits your wallet only when Paystack confirms the payment."
            }
        else -> evidence.message ?: "KoboPay is still working out this deposit's payment state."
    }
}

/** Title for the recovery button, or null when the backend allows no action. */
fun depositDetailActionLabel(recovery: DepositRecoveryDto?): String? = when (recovery?.action) {
    "RECHECK" -> "Check status with Paystack"
    "NEW_REQUEST" -> null
    "OPERATOR_REVIEW" -> null
    "NONE" -> null
    else -> null
}

/** Explains why no button is offered, so the screen never looks broken. */
fun depositDetailActionHint(recovery: DepositRecoveryDto?): String? = when (recovery?.action) {
    "NEW_REQUEST" -> "No charge exists for this request. Create a new deposit request to add money."
    "OPERATOR_REVIEW" ->
        "No automatic action is available: this one is reviewed manually so a mismatch can " +
            "never be credited by mistake."
    "NONE" -> null
    else -> null
}

/** Message for a completed recovery attempt. */
fun depositRecoveryOutcomeMessage(settlement: DepositRecoverySettlementDto?): String? {
    if (settlement == null) return null
    val reason = verificationReasonLabel(settlement.reason)
    return when {
        settlement.credited ->
            "Paystack confirmed the payment and your wallet has been credited."
        settlement.verification == "ALREADY_POSTED" ->
            "This deposit was already credited to your wallet."
        settlement.verification == "RECONCILIATION_REQUIRED" ->
            "Paystack has a charge for this deposit that does not match" +
                (reason?.let { " ($it)" } ?: "") +
                ". Nothing was credited; it needs a manual review."
        settlement.verification == "AWAITING_CONFIRMATION" ->
            "Paystack still has not settled this payment" +
                (settlement.providerStatus?.let { " (status: $it)" } ?: "") +
                ". Nothing was credited yet; KoboPay keeps checking."
        settlement.verification == "NOT_SUCCESSFUL" ->
            "Paystack reports no completed charge for this deposit" +
                (settlement.providerStatus?.let { " (status: $it)" } ?: "") +
                ". Nothing was credited."
        settlement.verification == "VERIFIED" ->
            "Paystack confirmed the payment. Crediting your wallet is still in progress."
        else -> "The status check finished without a new credit."
    }
}

/** Amount label for evidence, falling back to the deposit itself. */
fun depositDetailAmountLabel(evidence: DepositEvidenceDto?, deposit: DepositDto?): String =
    evidence?.amountKobo?.let { runCatching { formatNgn(it) }.getOrNull() }
        ?: deposit?.let { runCatching { formatNgn(it.amountKobo) }.getOrNull() }
        ?: "—"

fun depositDetailStatusLabel(evidence: DepositEvidenceDto?, deposit: DepositDto?): String {
    val status = evidence?.status ?: deposit?.status ?: return "—"
    val expired = evidence?.expiredByTime ?: deposit?.isExpired ?: false
    return depositStatusLabel(status, expired)
}

fun depositDetailProviderLabel(evidence: DepositEvidenceDto?): String {
    val provider = evidence?.provider?.takeIf { it.isNotBlank() } ?: return "—"
    return if (provider == "paystack") "Paystack (test)" else provider
}

fun depositDetailReferenceLabel(evidence: DepositEvidenceDto?): String =
    evidence?.providerReference?.takeIf { it.isNotBlank() } ?: "No checkout was opened"

fun depositDetailCreatedLabel(evidence: DepositEvidenceDto?): String =
    label(evidence?.createdAt) ?: "—"

fun depositDetailExpiryLabel(evidence: DepositEvidenceDto?): String {
    val expires = label(evidence?.expiresAt) ?: return "—"
    return when {
        evidence?.postedAt != null -> "$expires (paid and credited)"
        evidence?.expiredByTime == true -> "$expires (past — a checkout may still be payable)"
        else -> expires
    }
}

/** Money the provider reported, when a reconciliation record carries one. */
fun depositDetailProviderAmountLabel(record: DepositReconciliationDto?): String? =
    record?.providerAmountKobo?.let { runCatching { formatNgn(it) }.getOrNull() }

/**
 * Server-written explanation of an amount difference, when there is one.
 *
 * The verdict matters more than the code: `CHECKOUT_AMOUNT_DIFFERS` names a
 * defect in KoboPay's own checkout amount, while under/overpayment means the
 * customer paid something other than what the checkout asked.
 */
fun depositReconciliationExplanation(record: DepositReconciliationDto): String? =
    record.amountExplanation?.takeIf { it.isNotBlank() }
        ?: when (record.amountVerdict) {
            "CHECKOUT_AMOUNT_DIFFERS" ->
                "The Paystack checkout asked for a different amount than this deposit, so the " +
                    "payment could never match. Nothing is credited; this needs a manual review."
            "UNDERPAYMENT" ->
                "Less was paid than this deposit asked for. Nothing is credited automatically."
            "OVERPAYMENT" ->
                "More was paid than this deposit asked for. Nothing is credited automatically."
            "ROUNDING_1_KOBO" ->
                "The paid amount differs by one kobo. Nothing is credited automatically."
            else -> null
        }

fun depositReconciliationHeadline(record: DepositReconciliationDto): String = when {
    record.amountMatches && record.status == "MATCHED" ->
        "Matched ${record.expectedAmountKobo?.let { runCatching { formatNgn(it) }.getOrNull() } ?: ""}"
    record.discrepancyCode != null ->
        record.discrepancyCode.replace('_', ' ').lowercase().replaceFirstChar { it.titlecase() } +
            (depositDetailProviderAmountLabel(record)?.let { " — Paystack: $it" } ?: "")
    else -> record.status?.let { status ->
        status.replace('_', ' ').lowercase().replaceFirstChar { it.titlecase() }
    } ?: "Recorded"
}

fun depositWebhookHeadline(receipt: DepositWebhookReceiptDto): String {
    val event = receipt.eventType ?: "event"
    val status = receipt.providerStatus?.let { " ($it)" } ?: ""
    val signature = if (receipt.signatureVerified) "signed" else "rejected: bad signature"
    return "$event$status · $signature · ${receipt.processingStatus ?: "RECEIVED"}"
}

private fun label(raw: String?): String? {
    val value = raw?.takeIf { it.isNotBlank() } ?: return null
    return runCatching {
        OffsetDateTime.parse(value).toInstant()
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm"))
    }.getOrDefault(value)
}
