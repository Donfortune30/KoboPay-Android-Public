package com.kobopay.app.ui.receipts

import android.content.Context
import android.content.Intent
import com.kobopay.app.data.deposits.DepositDto
import com.kobopay.app.data.deposits.DepositEvidenceDto
import com.kobopay.app.data.wallet.WalletTransaction
import com.kobopay.app.data.wallet.formatNgn
import com.kobopay.app.data.wallet.formatWalletTransactionDateTime
import com.kobopay.app.data.withdrawals.SandboxPayoutSummaryDto
import com.kobopay.app.data.withdrawals.WithdrawalDto
import com.kobopay.app.ui.deposits.depositStatusLabel
import com.kobopay.app.ui.withdrawals.displayMaskedAccount
import com.kobopay.app.ui.withdrawals.providerStageLabel
import com.kobopay.app.ui.withdrawals.withdrawalStatusLabel
import java.math.BigInteger
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Customer receipt sharing (M2).
 *
 * The texts are built strictly from what the backend already returned — no
 * balances, statuses or "paid" verdicts are invented on the device. A shared
 * receipt is a snapshot: it says so, and it always carries the full reference
 * so the record can be matched server-side.
 */

private fun friendlyTimestamp(raw: String?): String? {
    val value = raw?.takeIf { it.isNotBlank() } ?: return null
    val parsed = formatWalletTransactionDateTime(value)
    return if (parsed.time.isBlank()) parsed.date else "${parsed.date}, ${parsed.time}"
}

private fun defaultGeneratedAt(): String =
    OffsetDateTime.now(ZoneOffset.UTC).toString()

private fun amountLabel(amountKobo: String?): String =
    amountKobo?.let { runCatching { formatNgn(it) }.getOrNull() } ?: "—"

private fun depositSection(deposit: DepositDto?, evidence: DepositEvidenceDto?): List<String> {
    val amount = evidence?.amountKobo ?: deposit?.amountKobo
    val status = evidence?.status ?: deposit?.status ?: "UNKNOWN" ?: "UNKNOWN"
    val expired = evidence?.expiredByTime ?: deposit?.isExpired ?: false
    val lines = mutableListOf(
        "Amount: ${amountLabel(amount)}",
        "Status: ${status?.let { depositStatusLabel(it, expired) } ?: "—"}"
    )
    val created = friendlyTimestamp(evidence?.createdAt ?: deposit?.createdAt)
    if (created != null) lines.add("Created: $created")
    friendlyTimestamp(evidence?.postedAt)?.let { lines.add("Credited: $it") }
    evidence?.provider?.takeIf { it.isNotBlank() }?.let { provider ->
        lines.add("Provider: ${if (provider == "paystack") "Paystack (test)" else provider}")
    }
    evidence?.providerReference?.takeIf { it.isNotBlank() }?.let {
        lines.add("Provider reference: $it")
    }
    evidence?.ledgerTransactionId?.takeIf { it.isNotBlank() }?.let {
        lines.add("Ledger reference: $it")
    }
    return lines
}

private fun withdrawalSection(
    withdrawal: WithdrawalDto,
    payout: SandboxPayoutSummaryDto?,
    bankName: String?
): List<String> {
    val lines = mutableListOf(
        "Amount: ${amountLabel(withdrawal.amountKobo)}",
        "Status: ${withdrawalStatusLabel(withdrawal.status)}"
    )
    friendlyTimestamp(withdrawal.createdAt)?.let { lines.add("Created: $it") }
    friendlyTimestamp(withdrawal.settledAt)?.let { lines.add("Settled: $it") }
    withdrawal.failureCode?.takeIf { it.isNotBlank() }?.let {
        lines.add("Failure reason: $it")
    }
    lines.add("Bank: ${bankName ?: "Bank code ${withdrawal.destination.bankCode}"}")
    lines.add("Account name: ${withdrawal.destination.accountName}")
    lines.add("Account number: ${displayMaskedAccount(withdrawal.destination.accountNumberMasked)}")
    withdrawal.holdLedgerTransactionId?.takeIf { it.isNotBlank() }?.let {
        lines.add("Hold ledger reference: $it")
    }
    withdrawal.settlementLedgerTransactionId?.takeIf { it.isNotBlank() }?.let {
        lines.add("Settlement ledger reference: $it")
    }
    withdrawal.releaseLedgerTransactionId?.takeIf { it.isNotBlank() }?.let {
        lines.add("Release ledger reference: $it")
    }
    if (payout != null) {
        lines.add("")
        lines.add(
            if (payout.mode.equals("sandbox", ignoreCase = true)) {
                "Payout mode: sandbox — no real money moves."
            } else {
                "Payout mode: ${payout.mode}"
            }
        )
        lines.add("Payout provider: ${payout.provider}")
        lines.add("Real money transferred: ${if (payout.realMoneyTransferred) "Yes" else "No"}")
        payout.latestAttempt?.let { attempt ->
            lines.add("Latest payout attempt: ${providerStageLabel(attempt)}")
            lines.add(
                "Independently verified: ${if (attempt.independentlyVerified) "Yes" else "Not yet"}"
            )
            friendlyTimestamp(attempt.initiatedAt)?.let { lines.add("Submitted to provider: $it") }
        }
        payout.transferCode?.takeIf { it.isNotBlank() }?.let {
            lines.add("Provider transfer code: $it")
        }
    }
    return lines
}

/**
 * Unified receipt model for all KoboPay transaction types.
 *
 * A single reusable template renders deposits, withdrawals, and wallet
 * transactions with a consistent professional fintech appearance: KoboPay
 * branding, transaction type/status, amount/currency, reference, date/time,
 * short description, payment method/bank details (masked), fee, and total.
 */
enum class TransactionReceiptType { DEPOSIT, WITHDRAWAL, WALLET_TRANSACTION }

data class TransactionReceipt(
    val type: TransactionReceiptType,
    val reference: String,
    val title: String,
    val subtitle: String?,
    val amountKobo: String?,
    val currency: String = "NGN",
    val status: String,
    val statusLabel: String,
    val description: String?,
    val dateTime: String?,
    val paymentMethod: String?,
    val accountName: String? = null,
    val maskedAccount: String?,
    val feeKobo: String? = null,
    val totalKobo: String? = null,
    val provider: String?,
    val providerReference: String?,
    val ledgerReference: String?,
    val generatedAt: String = defaultGeneratedAt()
) {
    /** Total = amount + fee (fee defaults to zero). */
    val totalDisplay: String
        get() {
            val total = totalKobo?.takeIf { it.isNotBlank() } ?: amountKobo?.let { amount ->
                runCatching {
                    (BigInteger(amount) + BigInteger(feeKobo?.takeIf { it.isNotBlank() } ?: "0")).toString()
                }.getOrNull()
            }
            return total?.let { runCatching { formatNgn(it) }.getOrNull() } ?: "—"
        }

    val feeDisplay: String
        get() = feeKobo?.let { runCatching { formatNgn(it) }.getOrNull() } ?: "₦0.00"

    val amountDisplay: String
        get() = amountKobo?.let { runCatching { formatNgn(it) }.getOrNull() } ?: "—"
}

/**
 * Single reusable receipt builder for all KoboPay transaction types.
 *
 * Produces a consistent professional layout:
 *   KoboPay — <type> receipt
 *   Reference: <ref>
 *   <status label> — <status>
 *   Amount: <amount>
 *   Fee: <fee>
 *   Total: <total>
 *   Date/Time: <datetime>
 *   Description: <description>
 *   Payment Method: <method>
 *   Account: <masked>
 *   Provider: <provider> / <providerReference>
 *   Ledger: <ledgerReference>
 *
 * Full NUBANs are never printed — only masked projections.
 */
fun buildReceiptText(receipt: TransactionReceipt): String =
    buildString {
        appendLine("KoboPay — ${receipt.title}")
        appendLine("Reference: ${receipt.reference.safeReference()}")
        appendLine("Status: ${receipt.statusLabel}")
        if (receipt.status.isNotBlank()) {
            appendLine("Detail: ${receipt.status}")
        }
        appendLine("Amount: ${receipt.amountDisplay} ${receipt.currency}")
        if (receipt.feeKobo != null) {
            appendLine("Fee: ${receipt.feeDisplay} ${receipt.currency}")
        }
        appendLine("Total: ${receipt.totalDisplay} ${receipt.currency}")
        receipt.dateTime?.let { appendLine("Date/Time: $it") }
        receipt.description?.let { appendLine("Description: $it") }
        receipt.paymentMethod?.let { appendLine("Payment Method: $it") }
        receipt.accountName?.let { appendLine("Account Name: $it") }
        receipt.maskedAccount?.let { appendLine("Account: $it") }
        receipt.provider?.let { appendLine("Provider: $it") }
        receipt.providerReference?.let { appendLine("Provider Reference: $it") }
        receipt.ledgerReference?.let { appendLine("Ledger Reference: $it") }
        appendLine("")
        appendLine("Generated from the KoboPay app at ${receipt.generatedAt} (UTC).")
        append(RECEIPT_FOOTER)
    }

private fun String?.safeReference(): String =
    this?.takeIf { it.isNotBlank() } ?: "unknown"

const val RECEIPT_FOOTER =
    "This is a snapshot of KoboPay's records at the time it was shared. " +
        "Statuses change; the authoritative record is always in the KoboPay app."

fun depositReceiptText(
    deposit: DepositDto?,
    evidence: DepositEvidenceDto?,
    generatedAt: String = defaultGeneratedAt()
): String {
    val reference = evidence?.reference?.takeIf { it.isNotBlank() }
        ?: deposit?.reference?.takeIf { it.isNotBlank() }
        ?: "unknown"
    val amount = evidence?.amountKobo ?: deposit?.amountKobo
    val status = evidence?.status ?: deposit?.status
    val expired = evidence?.expiredByTime ?: deposit?.isExpired ?: false
    return buildReceiptText(
        TransactionReceipt(
            type = TransactionReceiptType.DEPOSIT,
            reference = reference,
            title = "deposit receipt",
            subtitle = null,
            amountKobo = amount,
            currency = "NGN",
            status = status,
            statusLabel = depositStatusLabel(status, expired),
            description = null,
            dateTime = friendlyTimestamp(evidence?.createdAt ?: deposit?.createdAt),
            paymentMethod = evidence?.provider?.let {
                if (it == "paystack") "Paystack (test)" else it
            },
            maskedAccount = null,
            feeKobo = null,
            totalKobo = null,
            provider = evidence?.provider,
            providerReference = evidence?.providerReference,
            ledgerReference = evidence?.ledgerTransactionId,
            generatedAt = generatedAt,
        )
    )
}

fun withdrawalReceiptText(
    withdrawal: WithdrawalDto,
    payout: SandboxPayoutSummaryDto?,
    bankName: String?,
    generatedAt: String = defaultGeneratedAt()
): String {
    val statusLabel = withdrawalStatusLabel(withdrawal.status)
    return buildReceiptText(
        TransactionReceipt(
            type = TransactionReceiptType.WITHDRAWAL,
            reference = withdrawal.reference,
            title = "withdrawal receipt",
            subtitle = null,
            amountKobo = withdrawal.amountKobo,
            currency = withdrawal.currency,
            status = withdrawal.status,
            statusLabel = statusLabel,
            description = null,
            dateTime = friendlyTimestamp(withdrawal.createdAt),
            paymentMethod = "Bank transfer (${bankName ?: withdrawal.destination.bankCode})",
            accountName = withdrawal.destination.accountName,
            maskedAccount = withdrawal.destination.accountNumberMasked?.let {
                displayMaskedAccount(it)
            },
            feeKobo = null,
            totalKobo = null,
            provider = payout?.provider,
            providerReference = payout?.transferCode,
            ledgerReference = withdrawal.settlementLedgerTransactionId,
            generatedAt = generatedAt,
        )
    )
}

fun walletTransactionReceiptText(
    transaction: WalletTransaction,
    generatedAt: String = defaultGeneratedAt()
): String {
    val reference = transaction.businessReference?.takeIf { it.isNotBlank() }
        ?: transaction.reference
    return buildReceiptText(
        TransactionReceipt(
            type = TransactionReceiptType.WALLET_TRANSACTION,
            reference = reference,
            title = "wallet transaction receipt",
            subtitle = null,
            amountKobo = transaction.amountKobo,
            currency = "NGN",
            status = transaction.displayStatus?.takeIf { it.isNotBlank() } ?: transaction.status,
            statusLabel = transaction.displayStatus?.takeIf { it.isNotBlank() } ?: transaction.status,
            description = transaction.description,
            dateTime = friendlyTimestamp(transaction.createdAt),
            paymentMethod = null,
            maskedAccount = null,
            feeKobo = null,
            totalKobo = null,
            provider = null,
            providerReference = transaction.withdrawalReference ?: transaction.depositReference,
            ledgerReference = null,
            generatedAt = generatedAt,
        )
    )
}

/**
 * Opens the platform share sheet. Best-effort: a missing share target or a
 * revoked activity result must never crash the receipt screen.
 */
fun shareReceipt(context: Context, subject: String, text: String): Boolean = runCatching {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    val chooser = Intent.createChooser(intent, subject)
    if (context !is android.app.Activity) {
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(chooser)
}.isSuccess
