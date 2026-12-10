package com.kobopay.app.ui.withdrawals

import com.kobopay.app.data.withdrawals.PayoutAttemptDto
import com.kobopay.app.data.withdrawals.SandboxPayoutSummaryDto
import com.kobopay.app.data.withdrawals.WithdrawalMutationResponse
import com.kobopay.app.data.withdrawals.WithdrawalResult
import com.kobopay.app.data.withdrawals.createWithdrawalGson
import com.kobopay.app.ui.withdrawals.WithdrawalFixtures.detail
import com.kobopay.app.ui.withdrawals.WithdrawalFixtures.withdrawal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Customer-side regression tests for Paystack `status = "otp"` (`AWAITING_APPROVAL`):
 * funds stay held + Processing, read-only polling continues until independent
 * verification closes the withdrawal COMPLETED or FAILED, and the customer app
 * never initiates or finalizes a payout.
 */
class WithdrawalAwaitingApprovalRegressionTest {

    private val gson = createWithdrawalGson()
    private val realRef = "wdr_0123456789abcdef0123456789abcdef"

    @Test
    fun deserializesOtpInitiationResponseWithAttemptTransferCodeFallbackAsHeldProcessing() {
        // Mirrors backend POST /v1/withdrawals -> 202 when Paystack returns status="otp".
        val json = """
            {
              "withdrawal": {
                "reference": "$realRef",
                "amountKobo": "100000",
                "currency": "NGN",
                "status": "PROCESSING",
                "isTerminal": false,
                "destination": {
                  "bankCode": "058",
                  "accountNumberMasked": "******5001",
                  "accountName": "Test Customer 5001"
                },
                "failureCode": null,
                "holdLedgerTransactionId": "hold-tx-1",
                "releaseLedgerTransactionId": null,
                "settlementLedgerTransactionId": null,
                "settledAt": null,
                "createdAt": "2026-12-04T10:00:00.000Z",
                "updatedAt": "2026-12-04T10:01:00.000Z",
                "reservedAt": "2026-12-04T10:00:01.000Z",
                "releasedAt": null,
                "closedAt": null
              },
              "payout": {
                "enabled": true,
                "mode": "sandbox",
                "provider": "paystack_test",
                "realMoneyTransferred": false,
                "confirmationBasis": "INDEPENDENT_PROVIDER_VERIFICATION",
                "transferCode": "TRF_storedcode123",
                "settlementLedgerTransactionId": null,
                "settledAt": null,
                "latestAttempt": {
                  "attemptNo": 1,
                  "state": "AWAITING_APPROVAL",
                  "provider": "paystack_test",
                  "mode": "sandbox",
                  "transferCode": "TRF_storedcode123",
                  "verifiedStatus": "otp",
                  "verifiedDomain": "test",
                  "independentlyVerified": false,
                  "quarantineReason": null
                }
              },
              "duplicate": false,
              "independentlyVerified": false,
              "actionTaken": "AWAITING_APPROVAL"
            }
        """.trimIndent()

        val parsed = gson.fromJson(json, WithdrawalMutationResponse::class.java)
        assertEquals("AWAITING_APPROVAL", parsed.actionTaken)
        assertFalse(parsed.independentlyVerified)
        assertEquals("PROCESSING", parsed.withdrawal.status)
        assertEquals("100000", parsed.withdrawal.amountKobo)
        assertEquals("TRF_storedcode123", parsed.payout?.transferCode)
        assertEquals("AWAITING_APPROVAL", parsed.payout?.latestAttempt?.state)
        assertNull(parsed.withdrawal.settlementLedgerTransactionId)
        assertNull(parsed.withdrawal.releaseLedgerTransactionId)

        assertTrue(isAwaitingTransferApproval(parsed.withdrawal, parsed.payout))
        assertTrue(shouldPollWithdrawalDetail(parsed.withdrawal))
        assertFalse(isCompletedWithdrawal(parsed.withdrawal))
        assertFalse("PROCESSING / AWAITING_APPROVAL cannot be self-cancelled", isCancellableWithdrawal(parsed.withdrawal))

        val explanation = withdrawalStatusDetail(parsed.withdrawal, parsed.payout)
        assertTrue(explanation.contains("remain on hold"))
        assertTrue(explanation.contains("NOT yet paid out"))
        assertTrue(explanation.contains("independently verifies"))
    }

    @Test
    fun readOnlyAutoRefreshFollowsAwaitingApprovalUntilIndependentlyVerifiedCompletion() = runBlocking {
        val processing = withdrawal(reference = realRef, status = "PROCESSING")
        val awaitingPayout = SandboxPayoutSummaryDto(
            transferCode = "TRF_storedcode123",
            latestAttempt = PayoutAttemptDto(
                state = "AWAITING_APPROVAL",
                transferCode = "TRF_storedcode123",
                verifiedStatus = "otp",
                independentlyVerified = false
            )
        )
        val snapshots = java.util.ArrayDeque(
            listOf(
                detail(processing, payout = awaitingPayout),
                detail(processing.copy(updatedAt = "2026-12-04T10:02:00Z"), payout = awaitingPayout),
                detail(
                    withdrawal(
                        reference = realRef,
                        status = "COMPLETED",
                        isTerminal = true,
                        settlementTx = "tx-settle-1",
                        updatedAt = "2026-12-04T10:03:00Z"
                    ),
                    payout = awaitingPayout.copy(
                        settlementLedgerTransactionId = "tx-settle-1",
                        latestAttempt = awaitingPayout.latestAttempt!!.copy(
                            state = "VERIFIED_SUCCESS",
                            verifiedStatus = "success",
                            independentlyVerified = true
                        )
                    )
                )
            )
        )
        val fake = FakeWithdrawalDataSource().apply {
            detailHandler = { WithdrawalResult.Success(snapshots.removeFirst()) }
        }
        val vm = WithdrawalDetailViewModel(
            reference = realRef,
            dataSource = fake,
            dispatcher = Dispatchers.Unconfined,
            scope = this,
            delayFn = { }
        )

        vm.startAutoRefresh()

        assertEquals(3, fake.detailCalls.size)
        assertEquals("COMPLETED", vm.state.value.withdrawal?.status)
        assertTrue(vm.state.value.isCompleted)
        assertTrue(vm.state.value.payout?.latestAttempt?.independentlyVerified == true)
        assertEquals(0, fake.initiatePayoutCalls)
        assertTrue(fake.createCalls.isEmpty())
        assertTrue(fake.cancelCalls.isEmpty())
    }

    @Test
    fun readOnlyAutoRefreshStopsOnVerifiedFailureWithHoldReleased() = runBlocking {
        val processing = withdrawal(reference = realRef, status = "PROCESSING")
        val awaitingPayout = SandboxPayoutSummaryDto(
            transferCode = "TRF_storedcode123",
            latestAttempt = PayoutAttemptDto(
                state = "AWAITING_APPROVAL",
                verifiedStatus = "otp",
                independentlyVerified = false
            )
        )
        val snapshots = java.util.ArrayDeque(
            listOf(
                detail(processing, payout = awaitingPayout),
                detail(
                    withdrawal(
                        reference = realRef,
                        status = "FAILED",
                        isTerminal = true,
                        releaseTx = "tx-release-1",
                        failureCode = "PAYOUT_FAILED",
                        updatedAt = "2026-12-04T10:05:00Z"
                    ),
                    payout = awaitingPayout.copy(
                        latestAttempt = awaitingPayout.latestAttempt!!.copy(
                            state = "VERIFIED_FAILED",
                            verifiedStatus = "failed",
                            independentlyVerified = true,
                            releaseLedgerTransactionId = "tx-release-1"
                        )
                    )
                )
            )
        )
        val fake = FakeWithdrawalDataSource().apply {
            detailHandler = { WithdrawalResult.Success(snapshots.removeFirst()) }
        }
        val vm = WithdrawalDetailViewModel(
            reference = realRef,
            dataSource = fake,
            dispatcher = Dispatchers.Unconfined,
            scope = this,
            delayFn = { }
        )

        vm.startAutoRefresh()

        assertEquals(2, fake.detailCalls.size)
        assertEquals("FAILED", vm.state.value.withdrawal?.status)
        assertFalse(vm.state.value.isCompleted)
        assertEquals("tx-release-1", vm.state.value.withdrawal?.releaseLedgerTransactionId)
        assertTrue(withdrawalStatusDetail(vm.state.value.withdrawal!!, vm.state.value.payout).contains("released back"))
        assertEquals(0, fake.initiatePayoutCalls)
    }

}
