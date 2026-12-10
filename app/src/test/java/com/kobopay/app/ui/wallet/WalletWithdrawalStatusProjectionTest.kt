package com.kobopay.app.ui.wallet

import com.kobopay.app.data.wallet.WalletTransaction
import com.kobopay.app.ui.withdrawals.WithdrawalStatusTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reproduces the exact sandbox report on the Android presentation layer:
 * wallet history returned `status = "POSTED"`, `direction = "DEBIT"` for a
 * WITHDRAWAL_HOLD while the withdrawal itself was `PROCESSING` awaiting Paystack OTP.
 */
class WalletWithdrawalStatusProjectionTest {

    private val holdId = "7d9e2b10-1111-4111-8111-111111111111"
    private val wdrRef = "wdr_9f8e7d6c5b4a39281706f5e4d3c2b1a0"

    private fun hold(
        displayStatus: String? = "PROCESSING",
        withdrawalStatus: String? = "PROCESSING",
        withdrawalIsTerminal: Boolean? = false,
        failureCode: String? = null,
        linked: Boolean = true
    ) = WalletTransaction(
        id = holdId,
        reference = holdId,
        type = "WITHDRAWAL_HOLD",
        description = "Withdrawal hold",
        createdAt = "2026-12-04T10:00:00.000Z",
        amountKobo = "100000",
        direction = "DEBIT",
        status = "POSTED",
        ledgerStatus = "POSTED",
        displayStatus = displayStatus,
        businessReference = if (linked) wdrRef else holdId,
        withdrawalReference = if (linked) wdrRef else null,
        withdrawalStatus = withdrawalStatus,
        withdrawalFailureCode = failureCode,
        withdrawalIsTerminal = withdrawalIsTerminal,
        journalRole = "HOLD"
    )

    @Test
    fun postedDebitHoldAwaitingPaystackOtpDisplaysProcessingNeverPosted() {
        val row = hold(displayStatus = "PROCESSING", withdrawalStatus = "PROCESSING")

        // Raw ledger fields are still POSTED + DEBIT — the bug input.
        assertEquals("POSTED", row.status)
        assertEquals("DEBIT", row.direction)

        // Presentation MUST show the authoritative withdrawal status.
        assertTrue(row.isWithdrawalJournal())
        assertEquals("PROCESSING", row.authoritativeStatus())
        assertNotEquals("POSTED", row.authoritativeStatus())
        assertEquals("Processing", walletTransactionStatusLabel(row))
        assertEquals(WithdrawalStatusTone.PENDING, walletTransactionStatusTone(row))
        assertTrue(shouldShowTransactionStatus(row))
        assertEquals("Debit · hold", walletAmountCaption(row))
        assertEquals("Hold", walletJournalRoleLabel(row))
        assertEquals(wdrRef, row.displayReference())
        assertEquals(
            TransactionOpenDestination(TransactionOpenTarget.WITHDRAWAL, wdrRef),
            transactionOpenDestination(row)
        )
    }

    @Test
    fun unlinkedOrUnmigratedHoldFailsClosedToHoldRecordedEvenIfDisplayStatusIsPosted() {
        for (projected in listOf("POSTED", null, "HOLD_RECORDED")) {
            val unlinked = hold(
                displayStatus = projected,
                withdrawalStatus = null,
                withdrawalIsTerminal = null,
                linked = false
            ).copy(journalRole = null) // type WITHDRAWAL_HOLD still identifies it

            assertEquals("HOLD_RECORDED", unlinked.authoritativeStatus())
            assertEquals("Hold recorded", walletTransactionStatusLabel(unlinked))
            assertEquals(WithdrawalStatusTone.PENDING, walletTransactionStatusTone(unlinked))
            assertTrue(shouldShowTransactionStatus(unlinked))
            assertEquals(
                TransactionOpenDestination(TransactionOpenTarget.LEDGER, holdId),
                transactionOpenDestination(unlinked)
            )
        }
    }

    @Test
    fun unlinkedReleaseJournalFailsClosedToReleaseRecorded() {
        val release = WalletTransaction(
            id = "rel-1",
            reference = "rel-1",
            type = "WITHDRAWAL_RELEASE",
            description = "Withdrawal hold release",
            createdAt = "2026-12-04T10:05:00.000Z",
            amountKobo = "100000",
            direction = "CREDIT",
            status = "POSTED"
        )
        assertEquals("RELEASE_RECORDED", release.authoritativeStatus())
        assertEquals("Release recorded", walletTransactionStatusLabel(release))
        assertNotEquals("POSTED", release.authoritativeStatus())
    }

    @Test
    fun settledHoldShowsCompletedAndSettledCaptionOnlyWhenBackendSaysCompleted() {
        val settled = hold(
            displayStatus = "COMPLETED",
            withdrawalStatus = "COMPLETED",
            withdrawalIsTerminal = true
        )
        assertEquals("COMPLETED", settled.authoritativeStatus())
        assertEquals("Completed", walletTransactionStatusLabel(settled))
        assertEquals(WithdrawalStatusTone.POSITIVE, walletTransactionStatusTone(settled))
        assertEquals("Debit · payout settled", walletAmountCaption(settled))
        assertEquals(
            TransactionOpenDestination(TransactionOpenTarget.WITHDRAWAL, wdrRef),
            transactionOpenDestination(settled)
        )
    }

    @Test
    fun verifiedFailureShowsFailedWithFailureCodeOnBothHoldAndRelease() {
        val failedHold = hold(
            displayStatus = "FAILED",
            withdrawalStatus = "FAILED",
            withdrawalIsTerminal = true,
            failureCode = "PAYOUT_FAILED"
        )
        assertEquals("FAILED", failedHold.authoritativeStatus())
        assertEquals(WithdrawalStatusTone.NEGATIVE, walletTransactionStatusTone(failedHold))
        assertEquals("Debit · hold released", walletAmountCaption(failedHold))
        assertEquals("PAYOUT_FAILED", failedHold.withdrawalFailureCode)

        val release = failedHold.copy(
            id = "rel-2",
            type = "WITHDRAWAL_RELEASE",
            direction = "CREDIT",
            journalRole = "RELEASE"
        )
        assertEquals("FAILED", release.authoritativeStatus())
        assertEquals("Credit · hold release", walletAmountCaption(release))
    }

    @Test
    fun quarantinedHoldShowsUnderReviewWarningNeverPosted() {
        val quarantined = hold(
            displayStatus = "RECONCILIATION_REQUIRED",
            withdrawalStatus = "RECONCILIATION_REQUIRED",
            withdrawalIsTerminal = false
        )
        assertEquals("RECONCILIATION_REQUIRED", quarantined.authoritativeStatus())
        assertEquals("Under review", walletTransactionStatusLabel(quarantined))
        assertEquals(WithdrawalStatusTone.WARNING, walletTransactionStatusTone(quarantined))
        assertEquals("Debit · hold", walletAmountCaption(quarantined))
    }

    @Test
    fun searchFindsWithdrawalByBusinessReferenceEvenThoughLedgerReferenceIsUuid() {
        val row = hold()
        assertEquals(listOf(row), filterTransactions(listOf(row), "wdr_9f8e"))
        assertEquals(listOf(row), filterTransactions(listOf(row), "F5E4D3C2B1A0"))
        assertTrue(filterTransactions(listOf(row), "nonexistent").isEmpty())
    }

    @Test
    fun postedDepositBehaviourIsPreservedAndOpensDepositReceipt() {
        val deposit = WalletTransaction(
            id = "dep-tx-1",
            reference = "dep-tx-1",
            type = "DEPOSIT",
            description = "Paystack deposit",
            createdAt = "2026-12-04T09:00:00.000Z",
            amountKobo = "500000",
            direction = "CREDIT",
            status = "POSTED",
            ledgerStatus = "POSTED",
            displayStatus = "POSTED",
            businessReference = "dep_abc123",
            depositReference = "dep_abc123",
            depositStatus = "POSTED"
        )
        assertFalse(deposit.isWithdrawalJournal())
        assertNull(deposit.withdrawalJournalRole())
        assertEquals("POSTED", deposit.authoritativeStatus())
        // Ordinary posted deposits still hide the redundant status pill, exactly as before.
        assertFalse(shouldShowTransactionStatus(deposit))
        assertEquals("Credit", walletAmountCaption(deposit))
        assertEquals("dep_abc123", deposit.displayReference())
        assertEquals(listOf(deposit), filterTransactions(listOf(deposit), "dep_abc"))
        assertEquals(
            TransactionOpenDestination(TransactionOpenTarget.DEPOSIT, "dep_abc123"),
            transactionOpenDestination(deposit)
        )
    }

    @Test
    fun plainLegacyWalletCreditWithoutProjectionFieldsStillWorks() {
        val legacy = WalletTransaction(
            id = "tx-legacy",
            reference = "tx-legacy",
            type = "WALLET_CREDIT",
            description = "Ledger credit",
            createdAt = "2026-12-04T09:00:00.000Z",
            amountKobo = "1000",
            direction = "CREDIT",
            status = "POSTED"
        )
        assertEquals("POSTED", legacy.authoritativeStatus())
        assertFalse(shouldShowTransactionStatus(legacy))
        assertEquals("tx-legacy", legacy.displayReference())
        assertEquals(
            TransactionOpenDestination(TransactionOpenTarget.LEDGER, "tx-legacy"),
            transactionOpenDestination(legacy)
        )
    }
}
