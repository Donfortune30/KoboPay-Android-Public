package com.kobopay.app.ui.wallet

import com.kobopay.app.data.wallet.WalletTransaction
import com.kobopay.app.data.wallet.formatNgn
import com.kobopay.app.ui.withdrawals.WITHDRAWAL_HOLD_RECORDED_STATUS
import com.kobopay.app.ui.withdrawals.WITHDRAWAL_RELEASE_RECORDED_STATUS
import com.kobopay.app.ui.withdrawals.WithdrawalStatusTone
import com.kobopay.app.ui.withdrawals.withdrawalStatusLabel
import com.kobopay.app.ui.withdrawals.withdrawalStatusTone

/**
 * Pure presentation logic for the wallet screens. Everything here is plain
 * Kotlin so it can be unit tested on the JVM without an Android runtime.
 *
 * Nothing in this file invents balances, transactions, or ledger state: it only
 * filters and labels values the backend already returned.
 */

/** How a wallet failure should be explained to the customer. */
enum class WalletErrorKind {
    /** 401: the session token is expired or was revoked remotely. */
    SESSION_EXPIRED,

    /** No usable connection, DNS failure, read timeout, etc. */
    OFFLINE,

    /** The backend answered with an error status. */
    SERVER
}

data class WalletError(
    val kind: WalletErrorKind,
    val message: String,
    val canRetry: Boolean
)

const val SESSION_EXPIRED_MESSAGE = "Your session has expired. Please sign in again."
const val OFFLINE_MESSAGE = "You appear to be offline. Check your connection and try again."
const val GENERIC_WALLET_MESSAGE = "Something went wrong while loading your wallet. Please try again."
/** Non-blocking copy shown when the balance loaded but history retrieval failed. */
const val HISTORY_UNAVAILABLE_MESSAGE = "Transaction history is temporarily unavailable."

/**
 * Map a repository failure onto customer-facing copy and retry affordance.
 * Session expiry is deliberately not retryable: retrying cannot help, and the
 * app returns the customer to the sign-in screen.
 */
fun walletFailure(
    message: String,
    unauthorized: Boolean,
    network: Boolean
): WalletError = when {
    unauthorized -> WalletError(WalletErrorKind.SESSION_EXPIRED, SESSION_EXPIRED_MESSAGE, canRetry = false)
    network -> WalletError(WalletErrorKind.OFFLINE, OFFLINE_MESSAGE, canRetry = true)
    else -> WalletError(
        WalletErrorKind.SERVER,
        message.ifBlank { GENERIC_WALLET_MESSAGE },
        canRetry = true
    )
}

/** Trim, but never lowercase: references are compared case-insensitively in place. */
fun normalizeWalletQuery(raw: String): String = raw.trim()

/** A transaction matches when the trimmed query appears in its ledger/business reference or description. */
fun transactionMatchesQuery(transaction: WalletTransaction, query: String): Boolean {
    val normalized = normalizeWalletQuery(query)
    if (normalized.isEmpty()) return true
    return listOfNotNull(
        transaction.reference,
        transaction.businessReference,
        transaction.withdrawalReference,
        transaction.depositReference,
        transaction.description
    ).any { it.contains(normalized, ignoreCase = true) }
}

/** Filter loaded transactions, preserving the backend's newest-first ordering. */
fun filterTransactions(
    transactions: List<WalletTransaction>,
    query: String
): List<WalletTransaction> {
    val normalized = normalizeWalletQuery(query)
    if (normalized.isEmpty()) return transactions
    return transactions.filter { transactionMatchesQuery(it, normalized) }
}

/** Explicit credit/debit wording; the backend direction is never hidden from the customer. */
fun directionLabel(direction: String): String = when (direction.trim().uppercase()) {
    "CREDIT" -> "Credit"
    "DEBIT" -> "Debit"
    else -> "Entry"
}

fun isCreditDirection(direction: String): Boolean =
    direction.trim().equals("CREDIT", ignoreCase = true)

/** Signed amount for display, e.g. `+₦1,234.56` / `−₦0.01`. */
fun signedAmountLabel(amountKobo: String, direction: String): String = when {
    direction.trim().equals("CREDIT", ignoreCase = true) -> "+${formatNgn(amountKobo)}"
    direction.trim().equals("DEBIT", ignoreCase = true) -> "−${formatNgn(amountKobo)}"
    else -> formatNgn(amountKobo)
}

/** Human status label, e.g. `POSTED` -> `Posted`. */
fun statusLabel(status: String): String =
    status.trim().lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }

/** Only surface status when it is not the ordinary posted state. */
fun isUnusualStatus(status: String): Boolean =
    !status.trim().equals("POSTED", ignoreCase = true)

// ---------------------------------------------------------------------------
// Authoritative business status vs. immutable ledger POSTED marker
// ---------------------------------------------------------------------------

private val WITHDRAWAL_JOURNAL_TYPES = setOf("WITHDRAWAL_HOLD", "WITHDRAWAL_RELEASE", "WITHDRAWAL_SETTLEMENT")

fun WalletTransaction.linkedWithdrawalReference(): String? =
    withdrawalReference?.trim()?.takeIf { it.startsWith("wdr_") && it.length > 4 }

fun WalletTransaction.linkedDepositReference(): String? =
    depositReference?.trim()?.takeIf { it.isNotEmpty() }

fun WalletTransaction.withdrawalJournalRole(): String? {
    val explicit = journalRole?.trim()?.uppercase()
        ?.takeIf { it in setOf("HOLD", "RELEASE", "SETTLEMENT") }
    if (explicit != null) return explicit
    return when (type.trim().uppercase()) {
        "WITHDRAWAL_HOLD" -> "HOLD"
        "WITHDRAWAL_RELEASE" -> "RELEASE"
        "WITHDRAWAL_SETTLEMENT" -> "SETTLEMENT"
        else -> null
    }
}

fun WalletTransaction.isWithdrawalJournal(): Boolean =
    linkedWithdrawalReference() != null ||
        withdrawalJournalRole() != null ||
        type.trim().uppercase() in WITHDRAWAL_JOURNAL_TYPES

/**
 * Customer-facing status of a wallet row.
 *
 * CRITICAL: `ledger_transactions.status` is permanently `'POSTED'` even while a
 * withdrawal is RESERVED / PROCESSING / awaiting Paystack OTP / quarantined. For
 * withdrawal journals we therefore return the backend's authoritative
 * `withdrawalStatus` (or non-POSTED `displayStatus`). If an older server has not
 * linked a withdrawal row yet, fail closed to `HOLD_RECORDED` / `RELEASE_RECORDED`
 * (pending/neutral) — NEVER report `POSTED` as if the payout completed.
 */
fun WalletTransaction.authoritativeStatus(): String {
    if (isWithdrawalJournal()) {
        val explicit = withdrawalStatus?.trim()?.takeIf { it.isNotEmpty() }
        if (explicit != null) return explicit.uppercase()
        val projected = displayStatus?.trim()?.takeIf {
            it.isNotEmpty() && !it.equals("POSTED", ignoreCase = true)
        }
        if (projected != null) return projected.uppercase()
        return if (withdrawalJournalRole() == "RELEASE") {
            WITHDRAWAL_RELEASE_RECORDED_STATUS
        } else {
            WITHDRAWAL_HOLD_RECORDED_STATUS
        }
    }
    linkedDepositReference()?.let {
        val explicit = depositStatus?.trim()?.takeIf { s -> s.isNotEmpty() }
        if (explicit != null) return explicit.uppercase()
    }
    return displayStatus?.trim()?.takeIf { it.isNotEmpty() }?.uppercase()
        ?: status.trim().ifEmpty { "POSTED" }.uppercase()
}

fun walletTransactionStatusLabel(transaction: WalletTransaction): String {
    val status = transaction.authoritativeStatus()
    return if (transaction.isWithdrawalJournal()) withdrawalStatusLabel(status) else statusLabel(status)
}

fun walletTransactionStatusTone(transaction: WalletTransaction): WithdrawalStatusTone {
    val status = transaction.authoritativeStatus()
    if (transaction.isWithdrawalJournal()) return withdrawalStatusTone(status)
    return when (status) {
        "POSTED", "COMPLETED" -> WithdrawalStatusTone.POSITIVE
        "FAILED", "REJECTED", "EXPIRED" -> WithdrawalStatusTone.NEGATIVE
        "RECONCILIATION_REQUIRED" -> WithdrawalStatusTone.WARNING
        else -> WithdrawalStatusTone.PENDING
    }
}

/** Withdrawal rows always show their live status; other rows only show non-POSTED statuses. */
fun shouldShowTransactionStatus(transaction: WalletTransaction): Boolean =
    transaction.isWithdrawalJournal() || isUnusualStatus(transaction.authoritativeStatus())

/** Customer reference shown on rows: `wdr_...` / deposit reference when linked, else ledger UUID. */
fun WalletTransaction.displayReference(): String =
    listOfNotNull(businessReference, linkedWithdrawalReference(), linkedDepositReference(), reference)
        .firstOrNull { it.isNotBlank() }
        ?: id

/** Clarifies that a debit hold reserves funds rather than paying out to the bank. */
fun walletJournalRoleLabel(transaction: WalletTransaction): String? =
    when (transaction.withdrawalJournalRole()) {
        "HOLD" -> "Hold"
        "RELEASE" -> "Hold release"
        "SETTLEMENT" -> "Settlement"
        else -> null
    }

fun walletAmountCaption(transaction: WalletTransaction): String {
    val direction = directionLabel(transaction.direction)
    return when (transaction.withdrawalJournalRole()) {
        "HOLD" -> when (transaction.authoritativeStatus()) {
            "COMPLETED" -> "$direction · payout settled"
            "FAILED", "CANCELLED", "REJECTED" -> "$direction · hold released"
            else -> "$direction · hold"
        }
        "RELEASE" -> "$direction · hold release"
        else -> direction
    }
}

/**
 * True when this wallet row is eligible for customer soft-delete:
 * - Withdrawal-linked rows: FAILED or EXPIRED (terminal, no funds at risk)
 * - Deposit-linked rows: FAILED or EXPIRED only — REJECTED is not eligible
 *   for deletion under any circumstances.
 *
 * REJECTED is NOT eligible for deletion under any circumstances.
 */
fun isDeletableTransaction(transaction: WalletTransaction): Boolean {
    val status = transaction.authoritativeStatus().trim().uppercase()
    return status == "FAILED" || status == "EXPIRED"
}

/** Where tapping a wallet activity row should navigate. */
enum class TransactionOpenTarget { WITHDRAWAL, DEPOSIT, LEDGER }

data class TransactionOpenDestination(
    val target: TransactionOpenTarget,
    val reference: String
)

fun transactionOpenDestination(transaction: WalletTransaction): TransactionOpenDestination {
    transaction.linkedWithdrawalReference()?.let {
        return TransactionOpenDestination(TransactionOpenTarget.WITHDRAWAL, it)
    }
    transaction.linkedDepositReference()?.let {
        return TransactionOpenDestination(TransactionOpenTarget.DEPOSIT, it)
    }
    return TransactionOpenDestination(TransactionOpenTarget.LEDGER, transaction.id)
}
