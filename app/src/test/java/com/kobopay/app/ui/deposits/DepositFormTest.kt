package com.kobopay.app.ui.deposits

import com.kobopay.app.data.deposits.CreatedDeposit
import com.kobopay.app.data.deposits.DepositDto
import com.kobopay.app.data.deposits.PaymentInitiationDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-logic coverage for the deposit intent screen: parsing, validation, state. */
class DepositFormTest {

    private val pendingDeposit = DepositDto(
        reference = "DEP-20260101-ABCD1234",
        amountKobo = "150000",
        currency = "NGN",
        status = "PENDING",
        isExpired = false,
        createdAt = "2026-01-01T10:15:00Z",
        expiresAt = "2026-01-01T10:45:00Z"
    )

    private val unavailableNotice = PaymentInitiationDto(
        available = false,
        reason = "NO_PROVIDER_CONFIGURED",
        message = "Payment initiation is not available yet."
    )

    @Test
    fun convertsNairaStringsToIntegerKobo() {
        assertEquals("150000", nairaInputToKobo("1500"))
        assertEquals("150050", nairaInputToKobo("1500.5"))
        assertEquals("150050", nairaInputToKobo("1500.50"))
        assertEquals("1", nairaInputToKobo("0.01"))
        assertEquals("150000", nairaInputToKobo("  1500  "))
    }

    @Test
    fun nairaConversionNeverUsesFloatingPoint() {
        // 0.07 is not representable in binary floating point; string maths keeps it exact.
        assertEquals("7", nairaInputToKobo("0.07"))
        assertEquals("123456789", nairaInputToKobo("1234567.89"))
        assertEquals("100", nairaInputToKobo("1.00"))
    }

    @Test
    fun rejectsMalformedNairaInput() {
        for (bad in listOf("", " ", "abc", "1.999", "-5", "1,500", "1.2.3", "1e5", "₦100")) {
            assertNull("expected reject for '$bad'", nairaInputToKobo(bad))
        }
    }

    @Test
    fun validationRejectsBlankZeroAndOversizedAmounts() {
        assertEquals(
            DepositAmountValidation.Invalid(DEPOSIT_AMOUNT_REQUIRED),
            validateDepositAmount("")
        )
        assertEquals(
            DepositAmountValidation.Invalid(DEPOSIT_AMOUNT_ZERO),
            validateDepositAmount("0")
        )
        assertEquals(
            DepositAmountValidation.Invalid(DEPOSIT_AMOUNT_ZERO),
            validateDepositAmount("0.00")
        )
        assertEquals(
            DepositAmountValidation.Invalid(DEPOSIT_AMOUNT_TOO_LARGE),
            validateDepositAmount("1000000.01")
        )
        assertEquals(
            DepositAmountValidation.Invalid(DEPOSIT_AMOUNT_MALFORMED),
            validateDepositAmount("12.345")
        )
    }

    @Test
    fun validationAcceptsTheMaximumAmountExactly() {
        assertEquals(
            DepositAmountValidation.Valid("100000000", "₦1,000,000.00"),
            validateDepositAmount("1000000")
        )
        assertEquals(
            DepositAmountValidation.Valid("150000", "₦1,500.00"),
            validateDepositAmount("1500")
        )
    }

    @Test
    fun invalidSubmitSendsNothingAndShowsFieldError() {
        val submission = DepositUiState(amountInput = "0").beginSubmit(idempotencyKey = "dep-test")
        assertTrue(submission is DepositSubmission.Rejected)
        val state = (submission as DepositSubmission.Rejected).state
        assertEquals(DEPOSIT_AMOUNT_ZERO, state.amountError)
        assertFalse(state.isSubmitting)
        assertNull(state.receipt)
    }

    @Test
    fun validSubmitBuildsAuthenticatedNgnRequestAndEntersLoading() {
        val submission = DepositUiState(amountInput = "1500").beginSubmit(idempotencyKey = "dep-key-123")
        assertTrue(submission is DepositSubmission.Ready)
        val ready = submission as DepositSubmission.Ready
        assertEquals("150000", ready.request.amountKobo)
        assertEquals("NGN", ready.request.currency)
        assertEquals("dep-key-123", ready.request.idempotencyKey)
        assertTrue(ready.state.isSubmitting)
        assertNull(ready.state.amountError)
        assertNull(ready.state.receipt)
    }

    @Test
    fun generatedIdempotencyKeyIsBackendSafeAndUnique() {
        var counter = 0
        val generator = { "uuid-${counter++}" }
        val first = newDepositIdempotencyKey(generator)
        val second = newDepositIdempotencyKey(generator)
        assertEquals("dep-uuid-0", first)
        assertEquals("dep-uuid-1", second)
        assertTrue(first.matches(Regex("^[A-Za-z0-9._:-]{8,200}$")))
    }

    @Test
    fun createdIntentIsShownAsPendingNotAsPaid() {
        val state = DepositUiState(amountInput = "1500", isSubmitting = true)
            .applyCreated(CreatedDeposit(pendingDeposit, duplicate = false, paymentInitiation = unavailableNotice))

        assertFalse(state.isSubmitting)
        val receipt = state.receipt!!
        assertEquals("DEP-20260101-ABCD1234", receipt.reference)
        assertEquals("₦1,500.00", receipt.amountLabel)
        assertEquals("Pending", receipt.statusLabel)
        assertTrue(receipt.statusDetail.contains("Nothing has been charged"))
        assertTrue(state.paymentNotice.message.isNotBlank())
        assertEquals(listOf(receipt), state.history)
    }

    @Test
    fun replayedRequestIsLabelledAsAlreadyRecordedAndNotDuplicatedInHistory() {
        val first = DepositUiState().applyCreated(
            CreatedDeposit(pendingDeposit, duplicate = false, paymentInitiation = unavailableNotice)
        )
        val replay = first.applyCreated(
            CreatedDeposit(pendingDeposit, duplicate = true, paymentInitiation = unavailableNotice)
        )
        assertTrue(replay.receipt!!.isDuplicate)
        assertEquals(1, replay.history.size)
    }

    @Test
    fun failureClearsLoadingAndKeepsNoReceipt() {
        val state = DepositUiState(amountInput = "1500", isSubmitting = true)
            .applyFailure("Unable to reach KoboPay.", DepositErrorKind.NETWORK)
        assertFalse(state.isSubmitting)
        assertEquals("Unable to reach KoboPay.", state.submitError)
        assertEquals(DepositErrorKind.NETWORK, state.submitErrorKind)
        assertNull(state.receipt)
    }

    @Test
    fun sessionExpiryIsSurfacedForTheCaller() {
        val state = DepositUiState().applyFailure("Sign in again.", DepositErrorKind.SESSION_EXPIRED)
        assertTrue(state.sessionExpired)
    }

    @Test
    fun historyResponsePopulatesReceiptsAndProviderNotice() {
        val state = DepositUiState(isHistoryLoading = true)
            .applyHistory(listOf(pendingDeposit), unavailableNotice)
        assertFalse(state.isHistoryLoading)
        assertEquals(1, state.history.size)
        assertFalse(state.paymentNotice.available)
        assertEquals("NO_PROVIDER_CONFIGURED", state.paymentNotice.reason)
    }

    @Test
    fun providerNoticeStaysUnknownUntilTheServerAnswers() {
        // A missing payload means "we do not know", not "no provider exists".
        val notice = PaymentInitiationNotice.from(null)
        assertFalse(notice.available)
        assertFalse(notice.known)
        assertEquals(PAYMENT_CHECKING_MESSAGE, notice.message)
        assertFalse(notice.body.contains("No payment provider is configured"))
    }

    @Test
    fun statusLabelsCoverExpiryAndUnknownValues() {
        assertEquals("Pending", depositStatusLabel("PENDING"))
        assertEquals("Pending", depositStatusLabel("PENDING", isExpired = false))
        assertEquals("Expired", depositStatusLabel("PENDING", isExpired = true))
        assertEquals("Posted", depositStatusLabel("POSTED"))
        assertEquals("Reconciliation required", depositStatusLabel("RECONCILIATION_REQUIRED"))
        assertEquals("Something new", depositStatusLabel("something_new"))
    }

    @Test
    fun postedStatusSaysCreditedOnlyWhenTheBackendSaysPosted() {
        assertTrue(depositStatusDetail("POSTED").contains("Credited"))
        assertFalse(depositStatusDetail("PENDING").contains("Credited"))
    }

    @Test
    fun receiptAmountUsesTheServerAmountNotTheTypedInput() {
        val other = pendingDeposit.copy(amountKobo = "2500", reference = "DEP-2")
        val receipt = DepositReceipt.from(other)
        assertEquals("₦25.00", receipt.amountLabel)
        assertEquals("DEP-2", receipt.reference)
    }
}
