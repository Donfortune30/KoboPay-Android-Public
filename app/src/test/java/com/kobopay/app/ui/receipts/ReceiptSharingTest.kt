package com.kobopay.app.ui.receipts

import com.kobopay.app.data.deposits.DepositDto
import com.kobopay.app.data.deposits.DepositEvidenceDto
import com.kobopay.app.data.wallet.WalletTransaction
import com.kobopay.app.data.wallet.formatNgn
import com.kobopay.app.data.withdrawals.PayoutAttemptDto
import com.kobopay.app.data.withdrawals.SandboxPayoutSummaryDto
import com.kobopay.app.data.withdrawals.WithdrawalDestinationDto
import com.kobopay.app.data.withdrawals.WithdrawalDto
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-logic coverage for the shared customer receipt texts. */
class ReceiptSharingTest {

    private val generatedAt = "2026-12-04T12:00:00Z"

    private val deposit = DepositDto(
        reference = "DEP-20261204-ABCD1234",
        amountKobo = "150000",
        currency = "NGN",
        status = "POSTED",
        isExpired = false,
        createdAt = "2026-12-04T10:15:00Z",
        expiresAt = "2026-12-04T10:45:00Z",
        postedAt = "2026-12-04T10:20:00Z",
        ledgerTransactionId = "ledger-deposit-1"
    )

    private val evidence = DepositEvidenceDto(
        reference = "DEP-20261204-ABCD1234",
        status = "POSTED",
        amountKobo = "150000",
        currency = "NGN",
        provider = "paystack",
        providerReference = "ps_ref_123",
        createdAt = "2026-12-04T10:15:00Z",
        postedAt = "2026-12-04T10:20:00Z",
        ledgerTransactionId = "ledger-deposit-1"
    )

    private fun withdrawal(status: String) = WithdrawalDto(
        reference = "WDR-20261204-ABCDEF123456",
        amountKobo = "250000",
        status = status,
        isTerminal = status == "COMPLETED",
        destination = WithdrawalDestinationDto("057", "******7890", "ADA LOVELACE"),
        holdLedgerTransactionId = "ledger-hold-1",
        settlementLedgerTransactionId = if (status == "COMPLETED") "ledger-settle-1" else null,
        createdAt = "2026-12-04T10:00:00.000Z",
        updatedAt = "2026-12-04T10:01:00.000Z",
        settledAt = if (status == "COMPLETED") "2026-12-04T10:05:00.000Z" else null
    )

    private val sandboxPayout = SandboxPayoutSummaryDto(
        enabled = true,
        mode = "sandbox",
        provider = "paystack_test",
        realMoneyTransferred = false,
        beneficiaryId = "ben-1",
        transferCode = "TRF_abc123",
        latestAttempt = PayoutAttemptDto(
            attemptNo = 1,
            state = "AWAITING_APPROVAL",
            provider = "paystack_test",
            mode = "sandbox",
            initiatedAt = "2026-12-04T10:02:00.000Z",
            independentlyVerified = false
        ),
        attempts = emptyList()
    )

    @Test
    fun depositReceiptCarriesServerTruthOnly() {
        val text = depositReceiptText(deposit, evidence, generatedAt = generatedAt)
        assertTrue(text.contains("Reference: DEP-20261204-ABCD1234"))
        assertTrue(text.contains(formatNgn("150000")))
        assertTrue(text.contains("Provider reference: ps_ref_123"))
        assertTrue(text.contains("Ledger reference: ledger-deposit-1"))
        assertTrue(text.contains("Paystack (test)"))
        assertTrue(text.contains(generatedAt))
        assertTrue(text.contains(RECEIPT_FOOTER))
    }

    @Test
    fun depositReceiptFallsBackToDepositWhenEvidenceIsMissing() {
        val text = depositReceiptText(deposit, null, generatedAt = generatedAt)
        assertTrue(text.contains("Reference: DEP-20261204-ABCD1234"))
        assertTrue(text.contains(formatNgn("150000")))
        assertTrue(text.contains("Posted"))
    }

    @Test
    fun depositReceiptNeverThrowsOnAnEmptyPayload() {
        val text = depositReceiptText(null, null, generatedAt = generatedAt)
        assertTrue(text.contains("Reference: unknown"))
        assertTrue(text.contains("Status: Unknown"))
        assertTrue(text.contains("Detail: UNKNOWN"))
        assertTrue(text.contains(RECEIPT_FOOTER))
    }

    @Test
    fun withdrawalReceiptShowsSandboxTruthAndMaskedDestination() {
        val text = withdrawalReceiptText(
            withdrawal = withdrawal("PROCESSING"),
            payout = sandboxPayout,
            bankName = "Zenith Bank",
            generatedAt = generatedAt
        )
        assertTrue(text.contains("Reference: WDR-20261204-ABCDEF123456"))
        assertTrue(text.contains(formatNgn("250000")))
        assertTrue(text.contains("Zenith Bank"))
        assertTrue(text.contains("ADA LOVELACE"))
        assertTrue(text.contains("sandbox"))
        assertTrue(text.contains("Real money transferred: No"))
        assertTrue(text.contains("TRF_abc123"))
        assertTrue(text.contains("Hold ledger reference: ledger-hold-1"))
        assertFalse("raw NUBAN must never appear", text.contains("1234567890"))
    }

    @Test
    fun walletTransactionReceiptPrefersTheBusinessReference() {
        val transaction = WalletTransaction(
            id = "txn-1",
            reference = "ledger-uuid-1",
            type = "DEPOSIT",
            description = "Deposit credit",
            createdAt = "2026-12-04T10:20:00Z",
            amountKobo = "150000",
            direction = "CREDIT",
            status = "POSTED",
            displayStatus = "Posted",
            businessReference = "DEP-20261204-ABCD1234",
            depositReference = "DEP-20261204-ABCD1234"
        )
        val text = walletTransactionReceiptText(transaction, generatedAt = generatedAt)
        assertTrue(text.contains("Reference: DEP-20261204-ABCD1234"))
        assertFalse(text.contains("ledger-uuid-1"))
        assertTrue(text.contains("Deposit credit"))
        assertTrue(text.contains("CREDIT"))
        assertTrue(text.contains(RECEIPT_FOOTER))
    }

    @Test
    fun walletTransactionReceiptFallsBackToTheLedgerReference() {
        val transaction = WalletTransaction(
            id = "txn-2",
            reference = "ledger-uuid-2",
            type = "FEE",
            description = "Fee",
            createdAt = "2026-12-04T10:20:00Z",
            amountKobo = "1000",
            direction = "DEBIT",
            status = "POSTED"
        )
        val text = walletTransactionReceiptText(transaction, generatedAt = generatedAt)
        assertTrue(text.contains("Reference: ledger-uuid-2"))
    }
}
