package com.kobopay.app.ui.withdrawals

import com.kobopay.app.data.withdrawals.SandboxPayoutSummaryDto
import com.kobopay.app.data.withdrawals.PayoutAttemptDto
import com.kobopay.app.data.withdrawals.PayoutStatusResponse
import com.kobopay.app.data.withdrawals.WithdrawalMutationResponse
import com.kobopay.app.data.withdrawals.WithdrawalResult
import com.kobopay.app.ui.withdrawals.WithdrawalFixtures.detail
import com.kobopay.app.ui.withdrawals.WithdrawalFixtures.disabledExecution
import com.kobopay.app.ui.withdrawals.WithdrawalFixtures.summary
import com.kobopay.app.ui.withdrawals.WithdrawalFixtures.withdrawal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WithdrawalDetailViewModelTest {

    private fun kotlinx.coroutines.CoroutineScope.detailViewModel(
        reference: String,
        fake: FakeWithdrawalDataSource
    ) = WithdrawalDetailViewModel(
        reference = reference,
        dataSource = fake,
        dispatcher = Dispatchers.Unconfined,
        scope = this
    )

    @Test
    fun plainPhase6ARowLoadsReceiptWithoutQueryingPayoutEndpoint() = runBlocking {
        val w = withdrawal(status = "RESERVED")
        val fake = FakeWithdrawalDataSource().apply {
            detailHandler = { WithdrawalResult.Success(detail(w, execution = disabledExecution)) }
        }
        val vm = detailViewModel(w.reference, fake)
        val updates = mutableListOf<WithdrawalDetailEvent.Updated>()
        val job = launch(Dispatchers.Unconfined) { vm.events.collect { if (it is WithdrawalDetailEvent.Updated) updates += it } }

        vm.load()
        assertEquals("RESERVED", vm.state.value.withdrawal?.status)
        assertTrue(vm.state.value.auditChainIntact)
        assertTrue(vm.state.value.canCancel)
        assertFalse(vm.state.value.isCompleted)
        assertEquals(1, updates.size)
        assertTrue("disabled 6A row must not hit /payout", fake.payoutStatusCalls.isEmpty())
        assertEquals(0, fake.initiatePayoutCalls)
        job.cancel()
    }

    @Test
    fun mergesIndependentPayoutStatusWhenEnabledAndNeverAssumesSuccess() = runBlocking {
        val processing = withdrawal(status = "PROCESSING")
        val fake = FakeWithdrawalDataSource().apply {
            detailHandler = { WithdrawalResult.Success(detail(processing)) }
            payoutStatusHandler = { ref ->
                WithdrawalResult.Success(
                    PayoutStatusResponse(
                        withdrawal = processing,
                        payout = SandboxPayoutSummaryDto(
                            transferCode = "TRF_test_99",
                            latestAttempt = PayoutAttemptDto(state = "PENDING_PROVIDER", independentlyVerified = false)
                        )
                    )
                )
            }
        }
        val vm = detailViewModel(processing.reference, fake)
        vm.load()

        assertEquals("PROCESSING", vm.state.value.withdrawal?.status)
        assertEquals("TRF_test_99", vm.state.value.payout?.transferCode)
        assertFalse(vm.state.value.payout?.latestAttempt?.independentlyVerified ?: true)
        assertFalse(vm.state.value.isCompleted)
        assertFalse("PROCESSING cannot be cancelled", vm.state.value.canCancel)
        assertEquals(1, fake.payoutStatusCalls.size)
        assertEquals(0, fake.initiatePayoutCalls)
    }

    @Test
    fun payoutEndpointUnavailableDoesNotHideAuthoritativeWithdrawalReceipt() = runBlocking {
        val reserved = withdrawal(status = "RESERVED")
        val fake = FakeWithdrawalDataSource().apply {
            detailHandler = { WithdrawalResult.Success(detail(reserved)) }
            payoutStatusHandler = {
                WithdrawalResult.Failure(
                    "Bank payouts are not available yet",
                    code = "PAYOUT_STORAGE_NOT_READY",
                    httpCode = 503,
                    unavailable = true
                )
            }
        }
        val vm = detailViewModel(reserved.reference, fake)
        vm.load()

        assertNull(vm.state.value.loadError)
        assertEquals("RESERVED", vm.state.value.withdrawal?.status)
        assertTrue(vm.state.value.canCancel)
        assertEquals(0, fake.initiatePayoutCalls)
    }

    @Test
    fun nonCancellableStatusesIgnoreCancelRequestsWithoutCallingBackend() = runBlocking {
        for (status in listOf("PROCESSING", "COMPLETED", "FAILED", "CANCELLED", "REJECTED", "RECONCILIATION_REQUIRED")) {
            val w = withdrawal(status = status, isTerminal = status in listOf("COMPLETED", "FAILED", "CANCELLED", "REJECTED"))
            val fake = FakeWithdrawalDataSource().apply {
                detailHandler = { WithdrawalResult.Success(detail(w)) }
            }
            val vm = detailViewModel(w.reference, fake)
            vm.load()
            assertFalse(status, vm.state.value.canCancel)
            vm.requestCancel()
            assertFalse(vm.state.value.showCancelConfirmation)
            vm.confirmCancel()
            assertTrue(fake.cancelCalls.isEmpty())
        }
    }

    @Test
    fun cancellationRequiresConfirmationBlocksDoubleTapAndRefreshesAuditTrail() = runBlocking {
        val reserved = withdrawal(status = "RESERVED")
        val cancelled = withdrawal(status = "CANCELLED", isTerminal = true, releaseTx = "tx-release-1")
        val gate = CompletableDeferred<WithdrawalResult<WithdrawalMutationResponse>>()
        val fake = FakeWithdrawalDataSource().apply {
            detailHandler = { WithdrawalResult.Success(detail(reserved)) }
            cancelHandler = { _ -> gate.await() }
        }
        val vm = detailViewModel(reserved.reference, fake)
        vm.load()
        assertTrue(vm.state.value.canCancel)

        vm.requestCancel()
        assertTrue(vm.state.value.showCancelConfirmation)
        assertTrue("asking for confirmation must not cancel yet", fake.cancelCalls.isEmpty())

        vm.confirmCancel()
        vm.confirmCancel()
        assertTrue(vm.state.value.isCancelling)
        assertEquals(1, fake.cancelCalls.size)

        fake.detailHandler = { WithdrawalResult.Success(detail(cancelled)) }
        gate.complete(
            WithdrawalResult.Success(
                WithdrawalMutationResponse(
                    withdrawal = cancelled,
                    summary = summary.copy(openWithdrawals = 0)
                )
            )
        )

        assertFalse(vm.state.value.isCancelling)
        assertFalse(vm.state.value.canCancel)
        assertEquals("CANCELLED", vm.state.value.withdrawal?.status)
        assertEquals("tx-release-1", vm.state.value.withdrawal?.releaseLedgerTransactionId)
        assertNotNull(vm.state.value.actionMessage)
        assertTrue(vm.state.value.actionMessage!!.contains("returned to your available balance"))
        assertTrue("audit trail reloaded after cancellation", fake.detailCalls.size >= 2)
        assertEquals(0, fake.initiatePayoutCalls)
    }

    @Test
    fun cancel409RaceReloadsAuthoritativeStatusFromServer() = runBlocking {
        val reserved = withdrawal(status = "RESERVED")
        val processing = withdrawal(status = "PROCESSING")
        val fake = FakeWithdrawalDataSource().apply {
            detailHandler = { WithdrawalResult.Success(detail(reserved)) }
            cancelHandler = {
                WithdrawalResult.Failure(
                    "Withdrawal has already moved past cancellation.",
                    code = "WITHDRAWAL_NOT_CANCELLABLE",
                    httpCode = 409
                )
            }
        }
        val vm = detailViewModel(reserved.reference, fake)
        vm.load()

        fake.detailHandler = { WithdrawalResult.Success(detail(processing)) }
        vm.requestCancel()
        vm.confirmCancel()

        assertEquals("WITHDRAWAL_NOT_CANCELLABLE", vm.state.value.actionErrorCode)
        assertNotNull(vm.state.value.actionError)
        assertEquals("stale RESERVED replaced by server PROCESSING", "PROCESSING", vm.state.value.withdrawal?.status)
        assertFalse(vm.state.value.canCancel)
    }

    @Test
    fun cancelDialogCannotBeDismissedWhileCancelling() = runBlocking {
        val reserved = withdrawal(status = "RESERVED")
        val gate = CompletableDeferred<WithdrawalResult<WithdrawalMutationResponse>>()
        val fake = FakeWithdrawalDataSource().apply {
            detailHandler = { WithdrawalResult.Success(detail(reserved)) }
            cancelHandler = { _ -> gate.await() }
        }
        val vm = detailViewModel(reserved.reference, fake)
        vm.load()
        vm.requestCancel()
        vm.confirmCancel()

        assertTrue(vm.state.value.isCancelling)
        assertTrue("dialog stays open with spinner while cancelling", vm.state.value.showCancelConfirmation)
        vm.dismissCancel()
        assertTrue("dismiss during in-flight cancellation must be ignored", vm.state.value.showCancelConfirmation)

        gate.complete(
            WithdrawalResult.Failure("Connection interrupted.", network = true, uncertainOutcome = true)
        )
        assertFalse(vm.state.value.isCancelling)
        assertFalse(vm.state.value.showCancelConfirmation)
        assertTrue("uncertain cancellation reloads authoritative detail", fake.detailCalls.size >= 2)
    }

    @Test
    fun cancelWithdrawalStateErrorReloadsAuthoritativeStatus() = runBlocking {
        val reserved = withdrawal(status = "RESERVED")
        val completed = withdrawal(status = "COMPLETED", isTerminal = true)
        val fake = FakeWithdrawalDataSource().apply {
            detailHandler = { WithdrawalResult.Success(detail(reserved)) }
            cancelHandler = {
                WithdrawalResult.Failure(
                    "Withdrawal is COMPLETED.",
                    code = "WITHDRAWAL_STATE_ERROR",
                    httpCode = 409
                )
            }
        }
        val vm = detailViewModel(reserved.reference, fake)
        vm.load()
        fake.detailHandler = { WithdrawalResult.Success(detail(completed)) }
        vm.requestCancel()
        vm.confirmCancel()

        assertEquals("WITHDRAWAL_STATE_ERROR", vm.state.value.actionErrorCode)
        assertEquals("COMPLETED", vm.state.value.withdrawal?.status)
        assertFalse(vm.state.value.canCancel)
    }

    @Test
    fun loadFailureSurfaces401AsSessionExpiredAndNetworkAsRetryable() = runBlocking {
        val fake401 = FakeWithdrawalDataSource().apply {
            detailHandler = {
                WithdrawalResult.Failure("Your session has expired.", httpCode = 401, unauthorized = true)
            }
        }
        val vm401 = detailViewModel("WDR-401", fake401)
        vm401.load()
        assertTrue(vm401.state.value.sessionExpired)
        assertEquals(WithdrawalErrorKind.SESSION_EXPIRED, vm401.state.value.loadErrorKind)

        val fakeNet = FakeWithdrawalDataSource().apply {
            detailHandler = {
                WithdrawalResult.Failure("Connection interrupted.", network = true, uncertainOutcome = true)
            }
        }
        val vmNet = detailViewModel("WDR-NET", fakeNet)
        vmNet.load()
        assertEquals(WithdrawalErrorKind.NETWORK, vmNet.state.value.loadErrorKind)
        assertNull(vmNet.state.value.withdrawal)
    }

    @Test
    fun embeddedPayoutFromDetailAvoidsExtraPayoutFetchAndPreservesCompletedReceipt() = runBlocking {
        val completed = withdrawal(
            status = "COMPLETED",
            isTerminal = true,
            settlementTx = "tx-settle-1",
            updatedAt = "2026-12-04T10:05:00Z"
        )
        val embedded = SandboxPayoutSummaryDto(
            transferCode = "TRF_test_1000",
            settlementLedgerTransactionId = "tx-settle-1",
            settledAt = "2026-12-04T10:05:00Z",
            latestAttempt = PayoutAttemptDto(
                state = "VERIFIED_SUCCESS",
                independentlyVerified = true,
                independentlyVerifiedAt = "2026-12-04T10:05:00Z"
            )
        )
        val fake = FakeWithdrawalDataSource().apply {
            detailHandler = { WithdrawalResult.Success(detail(completed, payout = embedded)) }
            payoutStatusHandler = {
                // Even if called, a failed secondary fetch must NEVER downgrade the receipt.
                WithdrawalResult.Failure("Payout service unavailable", httpCode = 503, unavailable = true)
            }
        }
        val vm = detailViewModel(completed.reference, fake)
        vm.load()

        assertTrue(vm.state.value.isCompleted)
        assertEquals("COMPLETED", vm.state.value.withdrawal?.status)
        assertEquals("tx-settle-1", vm.state.value.payout?.settlementLedgerTransactionId)
        assertTrue(vm.state.value.payout?.latestAttempt?.independentlyVerified == true)
        assertTrue("embedded payout means no second /payout fetch needed", fake.payoutStatusCalls.isEmpty())
    }

    @Test
    fun autoRefreshPollsReadOnlyWhileAwaitingPaystackOtpAndStopsOnVerifiedCompletion() = runBlocking {
        val processing = withdrawal(status = "PROCESSING", updatedAt = "2026-12-04T10:01:00Z")
        val otpPayout = SandboxPayoutSummaryDto(
            latestAttempt = PayoutAttemptDto(
                state = "AWAITING_APPROVAL",
                verifiedStatus = "otp",
                independentlyVerified = false
            )
        )
        val completed = withdrawal(
            status = "COMPLETED",
            isTerminal = true,
            settlementTx = "tx-settle-otp",
            updatedAt = "2026-12-04T10:06:00Z"
        )
        val settledPayout = SandboxPayoutSummaryDto(
            settlementLedgerTransactionId = "tx-settle-otp",
            settledAt = "2026-12-04T10:06:00Z",
            latestAttempt = PayoutAttemptDto(state = "VERIFIED_SUCCESS", independentlyVerified = true)
        )
        val responses = ArrayDeque(
            listOf(
                WithdrawalResult.Success(detail(processing, payout = otpPayout)),
                WithdrawalResult.Success(detail(processing, payout = otpPayout)),
                WithdrawalResult.Success(detail(completed, payout = settledPayout))
            )
        )
        val fake = FakeWithdrawalDataSource().apply {
            detailHandler = { responses.removeFirst() }
        }
        val vm = WithdrawalDetailViewModel(
            reference = processing.reference,
            dataSource = fake,
            dispatcher = Dispatchers.Unconfined,
            scope = this,
            pollIntervalMs = 1L,
            maxAutoPolls = 10,
            delayFn = { }
        )
        val updates = mutableListOf<WithdrawalDetailEvent.Updated>()
        val job = launch(Dispatchers.Unconfined) {
            vm.events.collect { if (it is WithdrawalDetailEvent.Updated) updates += it }
        }

        vm.load()
        assertTrue(isAwaitingTransferApproval(vm.state.value.withdrawal!!, vm.state.value.payout))
        vm.startAutoRefresh()
        vm.startAutoRefresh() // re-entrant call is a no-op while active

        assertEquals("stops as soon as COMPLETED arrives (1 initial + 2 polls)", 3, fake.detailCalls.size)
        assertTrue(responses.isEmpty())
        assertEquals("COMPLETED", vm.state.value.withdrawal?.status)
        assertTrue(vm.state.value.isCompleted)
        assertEquals(listOf("PROCESSING", "PROCESSING", "COMPLETED"), updates.map { it.withdrawal.status })
        assertTrue("polling must never call initiatePayout", fake.initiatePayoutCalls == 0)
        job.cancel()
    }

    @Test
    fun autoRefreshStopsImmediatelyOnQuarantineAndHonoursMaxPollBound() = runBlocking {
        val quarantined = withdrawal(status = "RECONCILIATION_REQUIRED", updatedAt = "2026-12-04T10:02:00Z")
        val quarantinedPayout = SandboxPayoutSummaryDto(
            latestAttempt = PayoutAttemptDto(
                state = "QUARANTINED",
                quarantineReason = "AMOUNT_MISMATCH",
                independentlyVerified = false
            )
        )
        val fakeQuarantined = FakeWithdrawalDataSource().apply {
            detailHandler = { WithdrawalResult.Success(detail(quarantined, payout = quarantinedPayout)) }
        }
        val vmQ = WithdrawalDetailViewModel(
            reference = quarantined.reference,
            dataSource = fakeQuarantined,
            dispatcher = Dispatchers.Unconfined,
            scope = this,
            delayFn = { }
        )
        vmQ.load()
        vmQ.startAutoRefresh()
        assertEquals("sticky quarantine never polls", 1, fakeQuarantined.detailCalls.size)

        val processing = withdrawal(status = "PROCESSING")
        val fakePending = FakeWithdrawalDataSource().apply {
            detailHandler = { WithdrawalResult.Success(detail(processing, payout = SandboxPayoutSummaryDto())) }
        }
        val vmBounded = WithdrawalDetailViewModel(
            reference = processing.reference,
            dataSource = fakePending,
            dispatcher = Dispatchers.Unconfined,
            scope = this,
            maxAutoPolls = 3,
            delayFn = { }
        )
        vmBounded.load()
        vmBounded.startAutoRefresh()
        assertEquals("1 initial + maxAutoPolls(3)", 4, fakePending.detailCalls.size)
        assertEquals("PROCESSING", vmBounded.state.value.withdrawal?.status)
        assertFalse(vmBounded.state.value.isCompleted)
    }

    @Test
    fun settlementLedgerTransactionIdAloneStopsPollingEvenIfTerminalFlagWasOmitted() = runBlocking {
        val settled = withdrawal(
            status = "COMPLETED",
            settlementTx = "tx-settle-only",
            updatedAt = "2026-12-04T10:04:00Z"
        )
        val fake = FakeWithdrawalDataSource().apply {
            detailHandler = { WithdrawalResult.Success(detail(settled)) }
        }
        val vm = WithdrawalDetailViewModel(
            reference = settled.reference,
            dataSource = fake,
            dispatcher = Dispatchers.Unconfined,
            scope = this,
            delayFn = { }
        )
        vm.load()
        assertTrue(vm.state.value.isCompleted)
        vm.startAutoRefresh()
        assertEquals(1, fake.detailCalls.size)
    }
}
