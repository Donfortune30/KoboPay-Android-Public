package com.kobopay.app.ui.withdrawals

import com.kobopay.app.data.withdrawals.PayoutAttemptDto
import com.kobopay.app.data.withdrawals.SandboxPayoutSummaryDto
import com.kobopay.app.data.withdrawals.WithdrawalDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 6J — customer receipt copy must NEVER imply that a payout was submitted
 * to Paystack when the server payload carries no dispatch evidence.
 *
 * Evidence sources (the only ones allowed to trigger submission wording):
 *   - `initiatedAt` on the latest attempt (set by the backend only immediately
 *     before `POST /transfer`),
 *   - a provider transfer code,
 *   - an attempt that moved past `INITIATION_UNKNOWN`,
 *   - `independentlyVerified` / `settlementLedgerTransactionId` /
 *     `releaseLedgerTransactionId` for the completion/rejection wording.
 *
 * `PROCESSING` and the `PAYOUT_INITIATED` audit event mark preparation, never dispatch.
 */
class WithdrawalPhase6JStatusClarityTest {

    private fun withdrawal(
        status: String,
        isTerminal: Boolean = false,
        settlementTx: String? = null,
        releaseTx: String? = null,
        failureCode: String? = null
    ) = WithdrawalDto(
        reference = "WDR-20261204-PHASE6J",
        amountKobo = "60000000",
        status = status,
        isTerminal = isTerminal,
        destination = com.kobopay.app.data.withdrawals.WithdrawalDestinationDto("058", "******7890", "ADA LOVELACE"),
        failureCode = failureCode,
        settlementLedgerTransactionId = settlementTx,
        releaseLedgerTransactionId = releaseTx,
        createdAt = "2026-12-04T10:00:00.000Z",
        updatedAt = "2026-12-04T10:05:00.000Z"
    )

    private fun attempt(
        state: String,
        initiatedAt: String? = null,
        transferCode: String? = null,
        verifiedStatus: String? = null,
        independentlyVerified: Boolean = false,
        independentlyVerifiedAt: String? = null,
        releaseTx: String? = null,
        settlementTx: String? = null
    ) = PayoutAttemptDto(
        attemptNo = 1,
        state = state,
        transferCode = transferCode,
        verifiedStatus = verifiedStatus,
        independentlyVerified = independentlyVerified,
        independentlyVerifiedAt = independentlyVerifiedAt,
        releaseLedgerTransactionId = releaseTx,
        settlementLedgerTransactionId = settlementTx,
        initiatedAt = initiatedAt
    )

    private fun payout(
        latestAttempt: PayoutAttemptDto?,
        transferCode: String? = null,
        settlementTx: String? = null
    ) = SandboxPayoutSummaryDto(
        transferCode = transferCode,
        settlementLedgerTransactionId = settlementTx,
        latestAttempt = latestAttempt
    )

    // --- PROCESSING must not imply submission without dispatch evidence ---

    @Test
    fun processingWithoutDispatchEvidenceShowsAwaitingOperatorApprovalNeverSubmitted() {
        val w = withdrawal("PROCESSING")
        val uninitiated = payout(attempt(state = "INITIATION_UNKNOWN", initiatedAt = null, transferCode = null))

        val copy = withdrawalStatusDetail(w, uninitiated)

        assertTrue(
            "gated copy is mandatory",
            copy.contains("Awaiting operator approval — funds reserved; payment not yet sent")
        )
        assertFalse(
            "gated copy must never claim a provider submission",
            copy.contains("Submitted to payment provider")
        )
        assertFalse(
            "gated copy must never use the legacy submission wording",
            copy.contains("submitted to the sandbox provider")
        )
        assertFalse(
            copy.contains("confirmation pending")
        )
        assertEquals("Not sent — awaiting operator approval", providerStageLabel(uninitiated.latestAttempt!!))
    }

    @Test
    fun processingWithInitiatedTimestampShowsSubmittedConfirmationPending() {
        val w = withdrawal("PROCESSING")
        val submitted = payout(
            attempt(
                state = "INITIATION_UNKNOWN", // explicitly: initiatedAt is set before the POST, state lags behind
                initiatedAt = "2026-12-04T10:01:00.000Z",
                transferCode = "TRF_code123"
            )
        )

        val copy = withdrawalStatusDetail(w, submitted)

        assertTrue(copy.contains("Submitted to payment provider — confirmation pending"))
        assertFalse(copy.contains("Awaiting operator approval"))
        assertEquals(
            "Submission attempted · awaiting provider confirmation",
            providerStageLabel(submitted.latestAttempt!!)
        )
    }

    @Test
    fun processingWithTransferCodeButNoTimestampStillShowsSubmissionPending() {
        val w = withdrawal("PROCESSING")
        val withCode = payout(attempt(state = "INITIATION_UNKNOWN", transferCode = "TRF_code123"))

        assertTrue(withdrawalStatusDetail(w, withCode).contains("Submitted to payment provider"))
        assertTrue(isProviderDispatched(w, withCode))
    }

    @Test
    fun processingWithNonInitiationUnknownStateShowsSubmissionPending() {
        val w = withdrawal("PROCESSING")
        val submitted = payout(attempt(state = "SUBMITTED"))

        assertTrue(withdrawalStatusDetail(w, submitted).contains("Submitted to payment provider"))
        assertTrue(isProviderDispatched(w, submitted))
    }

    @Test
    fun processingWithProviderConfirmedSuccessAnnouncesConfirmationNotCompletion() {
        val w = withdrawal("PROCESSING")
        val verified = payout(
            attempt(
                state = "VERIFIED_SUCCESS",
                initiatedAt = "2026-12-04T10:01:00.000Z",
                transferCode = "TRF_code123",
                verifiedStatus = "success",
                independentlyVerified = true,
                independentlyVerifiedAt = "2026-12-04T10:03:00.000Z"
            )
        )

        val copy = withdrawalStatusDetail(w, verified)

        assertTrue(copy.contains("Payment provider confirmed the transfer"))
        assertFalse("still not settled yet", copy.contains("Withdrawal completed"))
        assertFalse(copy.contains("Awaiting operator approval"))
    }

    @Test
    fun processingAwaitingOtpKeepsDedicatedOtpCopy() {
        val w = withdrawal("PROCESSING")
        val otp = payout(
            attempt(
                state = "AWAITING_APPROVAL",
                initiatedAt = "2026-12-04T10:01:00.000Z",
                transferCode = "TRF_code123",
                verifiedStatus = "otp"
            )
        )

        val copy = withdrawalStatusDetail(w, otp)

        assertTrue(copy.contains("NOT yet paid out"))
        assertTrue(copy.contains("independently verifies"))
        assertEquals("Awaiting Paystack transfer OTP approval", providerStageLabel(otp.latestAttempt!!))
    }

    // --- Completion requires settlement or verification evidence ---

    @Test
    fun completedWithSettlementJournalIsCompletedWithProviderConfirmed() {
        val w = withdrawal("COMPLETED", isTerminal = true, settlementTx = "tx-settle-1")

        val copy = withdrawalStatusDetail(w, null)

        assertTrue(copy.contains("Withdrawal completed"))
        assertTrue(copy.contains("Payment provider confirmed the transfer"))
        assertTrue(copy.contains("independently verified"))
    }

    @Test
    fun completedWithVerifiedSuccessButNoSettlementJournalDoesNotClaimSettlementPosted() {
        val w = withdrawal("COMPLETED", isTerminal = true)
        val verifiedOnly = payout(
            attempt(
                state = "VERIFIED_SUCCESS",
                initiatedAt = "2026-12-04T10:01:00.000Z",
                transferCode = "TRF_code123",
                verifiedStatus = "success",
                independentlyVerified = true,
                independentlyVerifiedAt = "2026-12-04T10:03:00.000Z"
            )
        )

        val copy = withdrawalStatusDetail(w, verifiedOnly)

        assertTrue(copy.contains("independently verified"))
        assertFalse(
            "must never claim a settlement journal that does not exist",
            copy.contains("settlement ledger entry was recorded")
        )
    }

    @Test
    fun completedWithSettlementEvidenceOnlyOnPayoutSummaryIsCompletedWithProviderConfirmed() {
        val w = withdrawal("COMPLETED", isTerminal = true)
        val onSummary = payout(latestAttempt = null, settlementTx = "tx-settle-1")

        assertTrue(withdrawalStatusDetail(w, onSummary).contains("Withdrawal completed"))
    }

    @Test
    fun completedWithoutAnyEvidenceDegradesToLedgerLineNeverProviderClaim() {
        val w = withdrawal("COMPLETED", isTerminal = true)

        val copy = withdrawalStatusDetail(w, null)

        assertEquals("Marked completed by KoboPay's ledger.", copy)
        assertFalse(copy.contains("Payment provider confirmed"))
    }

    // --- Provider rejection independently verified ---

    @Test
    fun failedVerifiedRejectionAnnouncesProviderRejectionAndRelease() {
        val w = withdrawal("FAILED", isTerminal = true, failureCode = "PAYOUT_FAILED", releaseTx = "tx-release-1")
        val rejected = payout(
            attempt(
                state = "VERIFIED_FAILED",
                initiatedAt = "2026-12-04T10:01:00.000Z",
                verifiedStatus = "failed",
                independentlyVerified = true,
                independentlyVerifiedAt = "2026-12-04T10:03:00.000Z",
                releaseTx = "tx-release-1"
            )
        )

        val copy = withdrawalStatusDetail(w, rejected)

        assertTrue(copy.contains("Payment provider rejected the transfer"))
        assertTrue(copy.contains("Reserved funds released"))
        assertTrue(copy.contains("released back to your available balance"))
    }

    @Test
    fun failedWithReleaseJournalButUnverifiedNeverClaimsProviderRejection() {
        val w = withdrawal("FAILED", isTerminal = true, failureCode = "PAYOUT_FAILED", releaseTx = "tx-release-1")

        val copy = withdrawalStatusDetail(w, null)

        assertTrue(copy.contains("Reserved funds released"))
        assertFalse(copy.contains("provider rejected"))
    }

    @Test
    fun failedWithoutEvidenceOrReleaseClaimsNeitherOutcome() {
        val w = withdrawal("FAILED", isTerminal = true, failureCode = "PAYOUT_FAILED")

        val copy = withdrawalStatusDetail(w, null)

        assertFalse(copy.contains("provider rejected"))
        assertFalse(copy.contains("Reserved funds released") || copy.contains("released back"))
        assertTrue(copy.contains("No settlement was recorded"))
    }

    // --- Audit timeline & timestamps ---

    @Test
    fun payoutInitiatedAuditLabelStatesPreparationNeverSandboxSubmission() {
        val label = auditEventLabel("PAYOUT_INITIATED")

        assertEquals("Payout preparation recorded — not a provider submission", label)
        assertFalse(label.contains("Sandbox payout initiated"))
    }

    @Test
    fun timestampsRenderEmDashWhenAbsentNeverFabicated() {
        assertEquals("—", formatWithdrawalTimestamp(null))
        assertEquals("—", formatWithdrawalTimestamp(""))
        assertEquals("—", formatWithdrawalTimestamp("   "))
    }

    @Test
    fun reservedAndPendingCopiesRemainFundsHeldWithoutProviderClaim() {
        val reserved = withdrawal("RESERVED")
        val pending = withdrawal("PENDING")

        for (copy in listOf(withdrawalStatusDetail(reserved, null), withdrawalStatusDetail(pending, null))) {
            assertFalse(copy.contains("Submitted to payment provider"))
            assertFalse(copy.contains("provider confirmed", ignoreCase = true))
        }
    }
}
