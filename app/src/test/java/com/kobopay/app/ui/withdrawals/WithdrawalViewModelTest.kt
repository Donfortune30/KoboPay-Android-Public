package com.kobopay.app.ui.withdrawals

import androidx.lifecycle.SavedStateHandle
import com.kobopay.app.data.withdrawals.BeneficiaryListResponse
import com.kobopay.app.data.withdrawals.BeneficiaryMutationResponse
import com.kobopay.app.data.withdrawals.ResolveAccountResponse
import com.kobopay.app.data.withdrawals.WithdrawalListResponse
import com.kobopay.app.data.withdrawals.WithdrawalMutationResponse
import com.kobopay.app.data.withdrawals.WithdrawalResult
import com.kobopay.app.ui.withdrawals.WithdrawalFixtures.beneficiary
import com.kobopay.app.ui.withdrawals.WithdrawalFixtures.disabledExecution
import com.kobopay.app.ui.withdrawals.WithdrawalFixtures.enabledExecution
import com.kobopay.app.ui.withdrawals.WithdrawalFixtures.gtb
import com.kobopay.app.ui.withdrawals.WithdrawalFixtures.summary
import com.kobopay.app.ui.withdrawals.WithdrawalFixtures.withdrawal
import com.kobopay.app.ui.withdrawals.WithdrawalFixtures.zenith
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JUnit4 ViewModel state-machine tests — no Android runtime or Main dispatcher needed. */
class WithdrawalViewModelTest {

    private var keyCounter = 0
    private val sequentialKeys = {
        keyCounter++
        "wdr-app-test-key-" + keyCounter.toString().padStart(4, '0')
    }

    private fun kotlinx.coroutines.CoroutineScope.viewModel(
        fake: FakeWithdrawalDataSource,
        savedStateHandle: SavedStateHandle = SavedStateHandle()
    ) = WithdrawalViewModel(
        dataSource = fake,
        savedStateHandle = savedStateHandle,
        dispatcher = Dispatchers.Unconfined,
        scope = this,
        keyGenerator = sequentialKeys
    )

    @Test
    fun bankSearchAndVerificationUsesServerNameAndInvalidatesOnEdit() = runBlocking {
        val fake = FakeWithdrawalDataSource()
        val vm = viewModel(fake)

        vm.loadBanks()
        assertEquals(3, vm.state.value.banks.size)
        vm.onBankSearchChange("zenith")
        assertEquals(listOf("057"), vm.state.value.filteredBanks.map { it.code })
        vm.onBankSearchChange("")

        vm.selectBank(gtb)
        vm.onAccountNumberChange("0123-456 7890")
        assertEquals("0123456789", vm.state.value.accountNumberInput)

        vm.verifyAccount()
        val verified = vm.state.value.verification
        assertNotNull(verified)
        assertEquals("ADA LOVELACE", verified?.accountName)
        assertEquals("******7890", verified?.accountNumberMasked)
        assertTrue(vm.state.value.canSaveBeneficiary)

        // Editing even one digit must clear the previous bank-confirmed name immediately.
        vm.onAccountNumberChange("0123456780")
        assertNull(vm.state.value.verification)
        assertFalse(vm.state.value.canSaveBeneficiary)

        vm.verifyAccount()
        assertNotNull(vm.state.value.verification)
        vm.selectBank(zenith)
        assertNull(vm.state.value.verification)
    }

    @Test
    fun verifyAccountRejectsMissingBankOrShortNubanWithoutCallingBackend() = runBlocking {
        val fake = FakeWithdrawalDataSource()
        val vm = viewModel(fake)

        vm.verifyAccount()
        assertEquals(WITHDRAWAL_BANK_REQUIRED, vm.state.value.accountError)

        vm.selectBank(gtb)
        vm.onAccountNumberChange("12345")
        vm.verifyAccount()
        assertEquals(WITHDRAWAL_NUBAN_INVALID, vm.state.value.accountError)
        assertTrue(fake.resolveCalls.isEmpty())

        fake.resolveHandler = { _, _ ->
            WithdrawalResult.Failure("We could not confirm this account.", code = "ACCOUNT_NOT_RESOLVED", httpCode = 400)
        }
        vm.onAccountNumberChange("0123456789")
        vm.verifyAccount()
        assertNull(vm.state.value.verification)
        assertNotNull(vm.state.value.resolveError)
        assertEquals(1, fake.resolveCalls.size)
    }

    @Test
    fun staleResolveResponseIsIgnoredWhenDigitsChangeMidFlight() = runBlocking {
        val fake = FakeWithdrawalDataSource()
        val gate = CompletableDeferred<WithdrawalResult<ResolveAccountResponse>>()
        fake.resolveHandler = { _, _ -> gate.await() }
        val vm = viewModel(fake)

        vm.selectBank(gtb)
        vm.onAccountNumberChange("0123456789")
        vm.verifyAccount()
        assertTrue(vm.state.value.isResolving)

        vm.onAccountNumberChange("0123456780")
        gate.complete(
            WithdrawalResult.Success(
                ResolveAccountResponse(
                    verification = com.kobopay.app.data.withdrawals.AccountVerificationDto(
                        bankCode = "058",
                        bankName = "Guaranty Trust Bank",
                        accountNumberMasked = "******7890",
                        accountName = "WRONG STALE NAME"
                    )
                )
            )
        )
        assertNull("stale name must never be attached to edited digits", vm.state.value.verification)
        assertFalse(vm.state.value.isResolving)
    }

    @Test
    fun savingBeneficiarySelectsItWipesRawNubanAndNeverWritesNubanToSavedState() = runBlocking {
        val fake = FakeWithdrawalDataSource()
        val savedState = SavedStateHandle()
        val vm = viewModel(fake, savedState)
        val savedEvents = mutableListOf<String>()
        val job = launch(Dispatchers.Unconfined) {
            vm.events.collect { if (it is WithdrawalEvent.BeneficiarySaved) savedEvents += it.beneficiaryId }
        }

        vm.loadBanks()
        vm.selectBank(gtb)
        vm.onAccountNumberChange("0123456789")
        vm.verifyAccount()
        vm.saveVerifiedBeneficiary()

        assertEquals(listOf("ben-1"), savedEvents)
        assertEquals("ben-1", vm.state.value.selectedBeneficiaryId)
        assertEquals("", vm.state.value.accountNumberInput)
        assertNull(vm.state.value.verification)
        assertEquals(1, fake.saveCalls.size)
        // Process-death persistence must never contain raw NUBAN or account names.
        for (key in savedState.keys()) {
            val value = savedState.get<Any?>(key)?.toString().orEmpty()
            assertFalse("raw NUBAN leaked into SavedStateHandle[$key]", "0123456789" in value)
            assertFalse("account name leaked into SavedStateHandle[$key]", "ADA LOVELACE" in value)
        }
        job.cancel()
    }

    @Test
    fun expiredBeneficiaryCannotBeSelectedOrReviewed() = runBlocking {
        val fake = FakeWithdrawalDataSource().apply {
            beneficiariesResult = WithdrawalResult.Success(
                BeneficiaryListResponse(
                    beneficiaries = listOf(beneficiary(id = "ben-expired", expired = true)),
                    total = 1
                )
            )
        }
        val vm = viewModel(fake)
        vm.refreshDashboard()

        vm.selectBeneficiary("ben-expired")
        assertNull(vm.state.value.selectedBeneficiaryId)
        assertEquals(WITHDRAWAL_BENEFICIARY_EXPIRED, vm.state.value.beneficiarySelectionError)
        vm.onAmountChange("1000")
        assertFalse(vm.reviewWithdrawal())
        assertNull(vm.state.value.confirmation)
        assertTrue(fake.createCalls.isEmpty())
    }

    @Test
    fun deleteBeneficiaryRequiresConfirmationAndHonoursInUseConflict() = runBlocking {
        val fake = FakeWithdrawalDataSource()
        val vm = viewModel(fake)
        vm.refreshDashboard()
        vm.selectBeneficiary("ben-1")

        vm.requestDeleteBeneficiary("ben-1")
        assertEquals("ben-1", vm.state.value.pendingDeleteBeneficiaryId)
        assertTrue(fake.deleteCalls.isEmpty())

        fake.deleteHandler = {
            WithdrawalResult.Failure("Account has an open withdrawal.", code = "BENEFICIARY_IN_USE", httpCode = 409)
        }
        vm.confirmDeleteBeneficiary()
        assertEquals(1, fake.deleteCalls.size)
        assertEquals(1, vm.state.value.beneficiaries.size)
        assertNotNull(vm.state.value.beneficiaryActionError)
        assertNull(vm.state.value.pendingDeleteBeneficiaryId)

        fake.deleteHandler = { id ->
            WithdrawalResult.Success(BeneficiaryMutationResponse(beneficiary(id = id, active = false)))
        }
        vm.requestDeleteBeneficiary("ben-1")
        vm.confirmDeleteBeneficiary()
        assertTrue(vm.state.value.beneficiaries.isEmpty())
        assertNull(vm.state.value.selectedBeneficiaryId)
        assertNotNull(vm.state.value.beneficiaryActionMessage)
    }

    @Test
    fun reviewValidatesAmountAgainstBackendBalanceWithoutSendingAnything() = runBlocking {
        val fake = FakeWithdrawalDataSource()
        val vm = viewModel(fake)
        vm.refreshDashboard()
        vm.selectBeneficiary("ben-1")

        vm.onAmountChange("50")
        assertFalse(vm.reviewWithdrawal())
        assertEquals(WITHDRAWAL_AMOUNT_BELOW_MIN, vm.state.value.amountError)

        vm.onAmountChange("1000000.01")
        assertFalse(vm.reviewWithdrawal())
        assertEquals(WITHDRAWAL_AMOUNT_ABOVE_MAX, vm.state.value.amountError)

        // Backend summary says ₦10,000.00 available.
        vm.onAmountChange("10000.01")
        assertFalse(vm.reviewWithdrawal())

        vm.onAmountChange("5000")
        assertTrue(vm.reviewWithdrawal())
        val confirmation = vm.state.value.confirmation
        assertEquals("500000", confirmation?.amountKobo)
        assertEquals("******7890", confirmation?.accountNumberMasked)
        assertTrue("review must not submit", fake.createCalls.isEmpty())
    }

    @Test
    fun doubleTapWhileSubmittingSendsOnceAndReservedIsNotCompleted() = runBlocking {
        val fake = FakeWithdrawalDataSource()
        val gate = CompletableDeferred<WithdrawalResult<WithdrawalMutationResponse>>()
        fake.createHandler = { _ -> gate.await() }
        val vm = viewModel(fake)
        val submittedRefs = mutableListOf<String>()
        val job = launch(Dispatchers.Unconfined) {
            vm.events.collect { if (it is WithdrawalEvent.Submitted) submittedRefs += it.reference }
        }

        vm.refreshDashboard()
        vm.selectBeneficiary("ben-1")
        vm.onAmountChange("5000")
        assertTrue(vm.reviewWithdrawal())

        vm.confirmAndSubmit()
        vm.confirmAndSubmit()
        vm.confirmAndSubmit()
        assertTrue(vm.state.value.isSubmitting)
        assertEquals(1, fake.createCalls.size)

        gate.complete(
            WithdrawalResult.Success(
                WithdrawalMutationResponse(
                    withdrawal = withdrawal(status = "RESERVED", amountKobo = "500000"),
                    summary = summary.copy(availableBalanceKobo = "500000", reservedBalanceKobo = "500000", openWithdrawals = 1),
                    independentlyVerified = false
                )
            )
        )
        assertFalse(vm.state.value.isSubmitting)
        assertEquals(1, fake.createCalls.size)
        assertEquals(listOf("WDR-20261204-ABCDEF123456"), submittedRefs)
        val outcome = vm.state.value.outcome
        assertNotNull(outcome)
        assertFalse("submission returning RESERVED is NOT completion", isCompletedWithdrawal(outcome?.withdrawal))
        assertEquals("500000", vm.state.value.summary?.availableBalanceKobo)
        assertEquals("", vm.state.value.amountInput)
        assertFalse(vm.state.value.hasRetainedAttempt)
        assertEquals(0, fake.initiatePayoutCalls)
        job.cancel()
    }

    @Test
    fun networkInterruptionRetainsSameKeyAcrossRetryAndViewModelRecreation() = runBlocking {
        val fake = FakeWithdrawalDataSource()
        val savedState = SavedStateHandle()
        val firstVm = viewModel(fake, savedState)
        firstVm.refreshDashboard()
        firstVm.selectBeneficiary("ben-1")
        firstVm.onAmountChange("5000")
        assertTrue(firstVm.reviewWithdrawal())

        fake.createHandler = {
            WithdrawalResult.Failure("Connection interrupted.", network = true, uncertainOutcome = true)
        }
        firstVm.confirmAndSubmit()
        assertTrue(firstVm.state.value.canRetrySameAttempt)
        assertTrue(firstVm.state.value.hasRetainedAttempt)
        val firstKey = fake.createCalls.single().idempotencyKey

        // Simulate process recreation from SavedStateHandle.
        val restoredVm = viewModel(fake, savedState)
        restoredVm.refreshDashboard()
        assertTrue(restoredVm.state.value.hasRetainedAttempt)
        assertEquals("5000", restoredVm.state.value.amountInput)
        assertEquals("ben-1", restoredVm.state.value.selectedBeneficiaryId)
        assertTrue(restoredVm.reviewWithdrawal())

        fake.createHandler = { req ->
            WithdrawalResult.Success(
                WithdrawalMutationResponse(
                    withdrawal = withdrawal(amountKobo = req.amountKobo),
                    duplicate = true,
                    summary = summary
                )
            )
        }
        restoredVm.confirmAndSubmit()
        assertEquals(2, fake.createCalls.size)
        assertEquals("retry must reuse identical key", firstKey, fake.createCalls[1].idempotencyKey)
        assertEquals("NGN", fake.createCalls[1].currency)
        assertEquals(1, restoredVm.state.value.history.size)
        assertFalse(restoredVm.state.value.hasRetainedAttempt)
    }

    @Test
    fun changingAmountAfterUncertainFailureMintsFreshKey() = runBlocking {
        val fake = FakeWithdrawalDataSource()
        val vm = viewModel(fake)
        vm.refreshDashboard()
        vm.selectBeneficiary("ben-1")
        vm.onAmountChange("5000")
        vm.reviewWithdrawal()
        fake.createHandler = {
            WithdrawalResult.Failure("timeout", network = true, uncertainOutcome = true)
        }
        vm.confirmAndSubmit()
        val firstKey = fake.createCalls.single().idempotencyKey
        vm.dismissConfirmation()

        vm.onAmountChange("6000")
        vm.reviewWithdrawal()
        vm.confirmAndSubmit()
        assertNotEquals(firstKey, fake.createCalls[1].idempotencyKey)
    }

    @Test
    fun definitive422InsufficientFundsRotatesKeyAndRefreshesHistory() = runBlocking {
        val fake = FakeWithdrawalDataSource()
        val vm = viewModel(fake)
        vm.refreshDashboard()
        vm.selectBeneficiary("ben-1")
        vm.onAmountChange("9000")
        vm.reviewWithdrawal()

        val rejected = withdrawal(reference = "WDR-REJECTED-1", status = "REJECTED", amountKobo = "900000", isTerminal = true)
        fake.createHandler = {
            WithdrawalResult.Failure(
                message = "Insufficient available wallet balance for this withdrawal.",
                code = "INSUFFICIENT_FUNDS",
                httpCode = 422,
                withdrawalReference = "WDR-REJECTED-1"
            )
        }
        val callsBefore = fake.withdrawalsCalls
        vm.confirmAndSubmit()

        assertEquals(WithdrawalErrorKind.INSUFFICIENT_FUNDS, vm.state.value.submitErrorKind)
        assertFalse(vm.state.value.canRetrySameAttempt)
        assertFalse(vm.state.value.hasRetainedAttempt)
        val firstKey = fake.createCalls.single().idempotencyKey

        // Server committed a REJECTED row: history reload should surface it.
        fake.withdrawalsResult = WithdrawalResult.Success(
            WithdrawalListResponse(withdrawals = listOf(rejected), total = 1, summary = summary)
        )
        vm.reviewWithdrawal()
        vm.confirmAndSubmit()
        assertEquals(2, fake.createCalls.size)
        assertNotEquals("definitive 422 must mint a fresh key", firstKey, fake.createCalls[1].idempotencyKey)
        assertTrue(fake.withdrawalsCalls >= callsBefore + 1)
        assertEquals("WDR-REJECTED-1", vm.state.value.history.first().reference)
    }

    @Test
    fun handles503StorageNotReadyAndDisabledExecutionWithoutTouchingWalletBalance() = runBlocking {
        val fake = FakeWithdrawalDataSource().apply {
            withdrawalsResult = WithdrawalResult.Failure(
                message = "Withdrawals are not available yet on this environment while KoboPay finishes database setup. Your wallet balance has not changed. (WITHDRAWAL_STORAGE_NOT_READY)",
                code = "WITHDRAWAL_STORAGE_NOT_READY",
                httpCode = 503,
                unavailable = true,
                uncertainOutcome = true
            )
        }
        val vm = viewModel(fake)
        vm.onWalletBalanceUpdated("250000")
        vm.refreshDashboard()

        assertTrue(vm.state.value.withdrawalsUnavailable)
        assertEquals(WithdrawalErrorKind.UNAVAILABLE, vm.state.value.dashboardErrorKind)
        // Fallback wallet balance stays exactly what /v1/wallet reported; no local arithmetic.
        assertEquals("250000", vm.state.value.availableBalanceKobo)
        assertNull(vm.state.value.summary)

        val disabledFake = FakeWithdrawalDataSource().apply {
            withdrawalsResult = WithdrawalResult.Success(
                WithdrawalListResponse(summary = summary, payoutExecution = disabledExecution)
            )
            beneficiariesResult = WithdrawalResult.Success(
                BeneficiaryListResponse(
                    beneficiaries = listOf(beneficiary()),
                    total = 1,
                    payoutExecution = disabledExecution
                )
            )
        }
        val disabledVm = viewModel(disabledFake)
        disabledVm.refreshDashboard()
        assertEquals(false, disabledVm.state.value.payoutExecution?.enabled)
        assertTrue(disabledVm.state.value.hasLoadedDashboard)
    }

    @Test
    fun resetOnUserChangeClearsEverythingAndDropsStaleInFlightSubmission() = runBlocking {
        val fake = FakeWithdrawalDataSource()
        val gate = CompletableDeferred<WithdrawalResult<WithdrawalMutationResponse>>()
        val savedState = SavedStateHandle()
        val vm = viewModel(fake, savedState)
        val submittedRefs = mutableListOf<String>()
        val job = launch(Dispatchers.Unconfined) {
            vm.events.collect { if (it is WithdrawalEvent.Submitted) submittedRefs += it.reference }
        }

        vm.refreshDashboard()
        vm.selectBank(gtb)
        vm.onAccountNumberChange("0123456789")
        vm.verifyAccount()
        vm.selectBeneficiary("ben-1")
        vm.onAmountChange("5000")
        vm.reviewWithdrawal()
        fake.createHandler = { _ -> gate.await() }
        vm.confirmAndSubmit()

        vm.reset()
        gate.complete(
            WithdrawalResult.Success(WithdrawalMutationResponse(withdrawal = withdrawal(), summary = summary))
        )

        assertTrue(submittedRefs.isEmpty())
        assertEquals(WithdrawalUiState(), vm.state.value)
        assertTrue(savedState.keys().isEmpty())
        job.cancel()
    }

    @Test
    fun loadNextHistoryPageBlocksReentrantTapsAppendsDistinctRowsAndRecoversAfterFailure() = runBlocking {
        val page1 = (1..20).map { withdrawal(reference = "WDR-P1-$it") }
        val page2 = (21..25).map { withdrawal(reference = "WDR-P2-$it") }
        val gate = CompletableDeferred<WithdrawalResult<WithdrawalListResponse>>()
        val fake = FakeWithdrawalDataSource().apply {
            withdrawalsHandler = { page, limit ->
                if (page == 1) {
                    WithdrawalResult.Success(
                        WithdrawalListResponse(
                            withdrawals = page1,
                            page = 1,
                            limit = limit,
                            total = 25,
                            summary = summary,
                            payoutExecution = enabledExecution
                        )
                    )
                } else {
                    gate.await()
                }
            }
        }
        val vm = viewModel(fake)
        vm.refreshDashboard()
        assertEquals(20, vm.state.value.history.size)

        vm.loadNextHistoryPage()
        assertTrue(vm.state.value.isLoadingMoreHistory)
        vm.loadNextHistoryPage()
        vm.loadNextHistoryPage()
        assertEquals("reentrant taps must not issue duplicate page-2 reads", listOf(1, 2), fake.withdrawalPageCalls)

        gate.complete(
            WithdrawalResult.Success(
                WithdrawalListResponse(withdrawals = page2 + page1.first(), page = 2, limit = 20, total = 25)
            )
        )
        assertFalse(vm.state.value.isLoadingMoreHistory)
        assertEquals(2, vm.state.value.historyPage)
        assertEquals(25, vm.state.value.history.size)

        // Further taps are no-ops once loaded == total, even if total grows later until refresh.
        vm.loadNextHistoryPage()
        assertEquals(listOf(1, 2), fake.withdrawalPageCalls)

        // A failed page load clears the guard so the user can try again.
        vm.refreshDashboard()
        var failNext = true
        fake.withdrawalsHandler = { page, limit ->
            if (page == 1) {
                WithdrawalResult.Success(
                    WithdrawalListResponse(withdrawals = page1, page = 1, limit = limit, total = 25, summary = summary)
                )
            } else if (failNext) {
                WithdrawalResult.Failure("offline", network = true)
            } else {
                WithdrawalResult.Success(
                    WithdrawalListResponse(withdrawals = page2, page = 2, limit = limit, total = 25)
                )
            }
        }
        vm.loadNextHistoryPage()
        assertFalse(vm.state.value.isLoadingMoreHistory)
        assertEquals(1, vm.state.value.historyPage)
        failNext = false
        vm.loadNextHistoryPage()
        assertEquals(25, vm.state.value.history.size)
    }

    @Test
    fun sharedAddBeneficiaryDraftIsNeverWipedMidSaveAndInactiveCannotReverify() = runBlocking {
        val gate = CompletableDeferred<WithdrawalResult<com.kobopay.app.data.withdrawals.SaveBeneficiaryResponse>>()
        val fake = FakeWithdrawalDataSource()
        val vm = viewModel(fake)
        vm.refreshDashboard()
        vm.selectBank(gtb)
        vm.onAccountNumberChange("0123457890")
        vm.verifyAccount()
        assertNotNull(vm.state.value.verification)

        fake.saveHandler = { _, _ -> gate.await() }
        vm.saveVerifiedBeneficiary()
        assertTrue(vm.state.value.isSavingBeneficiary)
        assertTrue(vm.state.value.addBeneficiaryBusy)

        vm.resetAddBeneficiaryDraft()
        vm.onAccountNumberChange("9999999999")
        vm.selectBank(zenith)
        assertFalse("busy draft reset must be ignored", vm.prepareReverify(beneficiary(expired = true)))
        assertEquals("0123457890", vm.state.value.accountNumberInput)
        assertEquals(gtb.code, vm.state.value.selectedBank?.code)
        assertNotNull(vm.state.value.verification)

        gate.complete(
            WithdrawalResult.Success(
                com.kobopay.app.data.withdrawals.SaveBeneficiaryResponse(beneficiary = beneficiary())
            )
        )
        assertFalse(vm.state.value.addBeneficiaryBusy)
        assertFalse("inactive beneficiary must never be re-verified", vm.prepareReverify(beneficiary(active = false, expired = true)))
        assertTrue("active expired beneficiary can re-verify", vm.prepareReverify(beneficiary(expired = true)))
        assertEquals(gtb.code, vm.state.value.selectedBank?.code)
        assertEquals("", vm.state.value.accountNumberInput)
    }

    @Test
    fun postHoldQuarantineNavigatesToReceiptAndUncertain500RetainsKeyAndRefreshesSummary() = runBlocking {
        val fake = FakeWithdrawalDataSource()
        val vm = viewModel(fake)
        val events = mutableListOf<WithdrawalEvent>()
        val job = launch(Dispatchers.Unconfined) { vm.events.collect { events += it } }

        vm.refreshDashboard()
        vm.selectBeneficiary("ben-1")
        vm.onAmountChange("5000")
        vm.reviewWithdrawal()
        val heldRow = withdrawal(reference = "WDR-QUAR-1", status = "RECONCILIATION_REQUIRED")
        fake.withdrawalsResult = WithdrawalResult.Success(
            WithdrawalListResponse(
                withdrawals = listOf(heldRow),
                total = 1,
                summary = summary.copy(availableBalanceKobo = "500000", reservedBalanceKobo = "500000", openWithdrawals = 1)
            )
        )
        fake.createHandler = {
            WithdrawalResult.Failure(
                message = "Your withdrawal (WDR-QUAR-1) was recorded and its funds remain safely on hold.",
                code = "PAYOUT_QUARANTINED",
                httpCode = 409,
                withdrawalReference = "WDR-QUAR-1",
                reasonCode = "AMOUNT_MISMATCH",
                holdMayBeCommitted = true
            )
        }
        vm.confirmAndSubmit()
        assertEquals(listOf<WithdrawalEvent>(WithdrawalEvent.HoldCommitted("WDR-QUAR-1")), events)
        assertFalse("definitive 409 must not retain idempotency key", vm.state.value.hasRetainedAttempt)
        assertEquals("500000", vm.state.value.summary?.availableBalanceKobo)
        assertEquals("WDR-QUAR-1", vm.state.value.history.first().reference)

        // Uncertain 500 on a fresh submission retains key, refreshes summary, emits SubmissionUncertain.
        events.clear()
        vm.startNewWithdrawal()
        vm.onAmountChange("5000")
        vm.reviewWithdrawal()
        val callsBefore = fake.withdrawalsCalls
        fake.createHandler = {
            WithdrawalResult.Failure(
                message = "Database unavailable",
                code = "DATABASE_UNAVAILABLE",
                httpCode = 503,
                uncertainOutcome = true,
                holdMayBeCommitted = true
            )
        }
        vm.confirmAndSubmit()
        assertEquals(listOf<WithdrawalEvent>(WithdrawalEvent.SubmissionUncertain), events)
        assertTrue(vm.state.value.canRetrySameAttempt)
        assertTrue(vm.state.value.hasRetainedAttempt)
        assertEquals(WithdrawalErrorKind.SERVER, vm.state.value.submitErrorKind)
        assertTrue("uncertain submission must re-read summary", fake.withdrawalsCalls >= callsBefore + 1)
        val retainedKey = fake.createCalls.last().idempotencyKey
        vm.confirmAndSubmit()
        assertEquals(retainedKey, fake.createCalls.last().idempotencyKey)
        job.cancel()
    }

    @Test
    fun payoutsEnabledFailsClosedUntilServerExplicitlyEnablesExecution() {
        assertFalse(WithdrawalUiState().payoutsEnabled)
        assertFalse(WithdrawalUiState(payoutExecution = disabledExecution).payoutsEnabled)
        assertTrue(WithdrawalUiState(payoutExecution = enabledExecution).payoutsEnabled)
    }

    @Test
    fun checkStatusAfterConnectionInterruptionKeepsAttemptThenSafeRetryReusesExactKeyWithoutSecondPayout() = runBlocking {
        val fake = FakeWithdrawalDataSource()
        val vm = viewModel(fake)
        vm.refreshDashboard()
        vm.selectBeneficiary("ben-1")
        vm.onAmountChange("1000")
        assertTrue(vm.reviewWithdrawal())

        // (1) Connection interrupted AFTER confirmation (user's exact step 1).
        fake.createHandler = {
            WithdrawalResult.Failure(
                message = "Connection interrupted.",
                network = true,
                uncertainOutcome = true,
                holdMayBeCommitted = true
            )
        }
        vm.confirmAndSubmit()
        val firstKey = fake.createCalls.single().idempotencyKey
        assertTrue(vm.state.value.canRetrySameAttempt)
        assertTrue(vm.state.value.hasRetainedAttempt)
        assertNotNull(vm.state.value.confirmation)

        // Customer taps "Check withdrawal status": dialog closes, attempt key is RETAINED.
        vm.dismissConfirmationKeepAttempt()
        assertNull(vm.state.value.confirmation)
        assertNull(vm.state.value.submitError)
        assertTrue(vm.state.value.hasRetainedAttempt)
        assertFalse(vm.state.value.canRetrySameAttempt)

        // Later the customer reviews the SAME amount + beneficiary and retries:
        // exact same idempotency key is sent; server replays the ONE existing payout (OTP pending).
        val replayed = withdrawal(status = "PROCESSING", amountKobo = "100000")
        fake.createHandler = {
            WithdrawalResult.Success(
                WithdrawalMutationResponse(
                    withdrawal = replayed,
                    duplicate = true,
                    summary = summary.copy(availableBalanceKobo = "900000", reservedBalanceKobo = "100000", openWithdrawals = 1),
                    independentlyVerified = false,
                    actionTaken = "AWAITING_APPROVAL",
                    payoutExecution = enabledExecution
                )
            )
        }
        assertTrue(vm.reviewWithdrawal())
        vm.confirmAndSubmit()

        assertEquals(2, fake.createCalls.size)
        assertEquals(firstKey, fake.createCalls[1].idempotencyKey)
        assertFalse(vm.state.value.hasRetainedAttempt)
        assertEquals("PROCESSING", vm.state.value.outcome?.withdrawal?.status)
        assertFalse(vm.state.value.outcome?.independentlyVerified ?: true)
        assertEquals(0, fake.initiatePayoutCalls)
    }

    @Test
    fun uncertainFailureCarryingCommittedReferenceExposesItForDirectReceiptNavigation() = runBlocking {
        val fake = FakeWithdrawalDataSource()
        val vm = viewModel(fake)
        vm.refreshDashboard()
        vm.selectBeneficiary("ben-1")
        vm.onAmountChange("1000")
        assertTrue(vm.reviewWithdrawal())

        fake.createHandler = {
            WithdrawalResult.Failure(
                message = "Gateway timeout",
                httpCode = 504,
                uncertainOutcome = true,
                holdMayBeCommitted = true,
                withdrawalReference = "wdr_committed_after_timeout"
            )
        }
        vm.confirmAndSubmit()
        assertTrue(vm.state.value.canRetrySameAttempt)
        assertEquals("wdr_committed_after_timeout", vm.state.value.uncertainAttemptReference)
        vm.dismissConfirmationKeepAttempt()
        assertNull(vm.state.value.uncertainAttemptReference)
        assertTrue(vm.state.value.hasRetainedAttempt)
    }
}
