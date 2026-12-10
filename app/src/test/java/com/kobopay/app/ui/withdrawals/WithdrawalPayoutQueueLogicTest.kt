package com.kobopay.app.ui.withdrawals

import com.kobopay.app.data.withdrawals.BeneficiaryDto
import com.kobopay.app.data.withdrawals.PayoutExecutionDto
import com.kobopay.app.data.withdrawals.SandboxPayoutSummaryDto
import com.kobopay.app.data.withdrawals.WithdrawalDestinationDto
import com.kobopay.app.data.withdrawals.WithdrawalDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-logic coverage for re-queueing a plain RESERVED hold for operator review. */
class WithdrawalPayoutQueueLogicTest {

    private val destination = WithdrawalDestinationDto("057", "******7890", "ADA LOVELACE")

    private fun withdrawal(status: String) = WithdrawalDto(
        reference = "WDR-20261204-ABCDEF123456",
        amountKobo = "250000",
        status = status,
        isTerminal = status == "COMPLETED",
        destination = destination,
        createdAt = "2026-12-04T10:00:00.000Z",
        updatedAt = "2026-12-04T10:01:00.000Z"
    )

    private fun beneficiary(
        id: String,
        bankCode: String = "057",
        masked: String = "******7890",
        active: Boolean = true,
        expired: Boolean = false
    ) = BeneficiaryDto(
        id = id,
        bankCode = bankCode,
        bankName = "Zenith Bank",
        accountNumberMasked = masked,
        accountName = "ADA LOVELACE",
        recipientRegistered = true,
        verifiedAt = "2026-12-04T09:00:00Z",
        verificationExpiresAt = "2026-12-05T09:00:00Z",
        verificationExpired = expired,
        isActive = active,
        createdAt = "2026-12-04T09:00:00Z",
        updatedAt = "2026-12-04T09:00:00Z"
    )

    private val sandboxPayout = SandboxPayoutSummaryDto(
        enabled = true,
        mode = "sandbox",
        provider = "paystack_test",
        realMoneyTransferred = false,
        beneficiaryId = "ben-1",
        attempts = emptyList()
    )

    private val executionEnabled = PayoutExecutionDto(
        enabled = true,
        mode = "sandbox",
        provider = "paystack_test",
        realMoneyTransfers = false
    )

    private val executionDisabled = PayoutExecutionDto(
        enabled = false,
        mode = null,
        provider = null,
        realMoneyTransfers = false,
        reason = "PAYOUTS_DISABLED"
    )

    // --- canQueueWithdrawalForReview ---

    @Test
    fun plainReservedHoldWithNoPayoutCanBeQueued() {
        assertTrue(canQueueWithdrawalForReview(withdrawal("RESERVED"), null, null))
        assertTrue(canQueueWithdrawalForReview(withdrawal("RESERVED"), null, executionEnabled))
        assertTrue(canQueueWithdrawalForReview(withdrawal("reserved"), null, executionEnabled))
    }

    @Test
    fun holdWithAnExistingPayoutRecordIsNeverRequeued() {
        assertFalse(canQueueWithdrawalForReview(withdrawal("RESERVED"), sandboxPayout, executionEnabled))
    }

    @Test
    fun nonReservedOrTerminalHoldsAreNotQueued() {
        assertFalse(canQueueWithdrawalForReview(withdrawal("PROCESSING"), null, executionEnabled))
        assertFalse(canQueueWithdrawalForReview(withdrawal("COMPLETED"), null, executionEnabled))
        assertFalse(canQueueWithdrawalForReview(withdrawal("CANCELLED"), null, executionEnabled))
        assertFalse(canQueueWithdrawalForReview(withdrawal("FAILED"), null, executionEnabled))
        assertFalse(canQueueWithdrawalForReview(withdrawal("RECONCILIATION_REQUIRED"), null, executionEnabled))
    }

    @Test
    fun actionIsHiddenWhenPayoutExecutionIsDisabled() {
        assertFalse(canQueueWithdrawalForReview(withdrawal("RESERVED"), null, executionDisabled))
    }

    @Test
    fun missingWithdrawalIsNeverQueued() {
        assertFalse(canQueueWithdrawalForReview(null, null, executionEnabled))
    }

    // --- defaultPayoutQueueBeneficiary ---

    @Test
    fun preselectsTheBeneficiaryMatchingTheHoldDestination() {
        val match = beneficiary("ben-match")
        val other = beneficiary("ben-other", bankCode = "044", masked = "******1111")
        assertEquals(
            match,
            defaultPayoutQueueBeneficiary(listOf(other, match), destination)
        )
    }

    @Test
    fun doesNotPreselectInactiveOrExpiredBeneficiaries() {
        val inactive = beneficiary("ben-inactive", active = false)
        val expired = beneficiary("ben-expired", expired = true)
        assertNull(defaultPayoutQueueBeneficiary(listOf(inactive, expired), destination))
    }

    @Test
    fun returnsNullWhenNothingMatches() {
        val stranger = beneficiary("ben-stranger", bankCode = "044", masked = "******1111")
        assertNull(defaultPayoutQueueBeneficiary(listOf(stranger), destination))
        assertNull(defaultPayoutQueueBeneficiary(emptyList(), destination))
        assertNull(defaultPayoutQueueBeneficiary(listOf(beneficiary("ben-match")), null))
    }
}
