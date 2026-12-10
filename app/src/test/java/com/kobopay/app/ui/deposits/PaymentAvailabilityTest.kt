package com.kobopay.app.ui.deposits

import com.kobopay.app.data.deposits.DepositDto
import com.kobopay.app.data.deposits.PaymentInitiationDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The deposit screen must never invent a payment-availability reason.
 *
 * Reported defect: the app showed "Payment initiation is not available yet. No
 * payment provider is configured..." while the deployed backend had the
 * Paystack key configured. The message was the app's own default, displayed
 * before (or instead of) a server answer, so it described a cause nobody had
 * reported.
 */
class PaymentAvailabilityTest {

    private fun deposit(status: String = "PENDING") = DepositDto(
        reference = "dep_0123456789abcdef0123456789abcdef",
        amountKobo = "150000",
        currency = "NGN",
        status = status,
        isExpired = false,
        createdAt = "2026-01-01T10:15:00Z",
        expiresAt = "2026-01-01T10:45:00Z"
    )

    @Test
    fun initialStateDoesNotClaimTheProviderIsMissing() {
        val state = DepositUiState()
        assertFalse(state.paymentNotice.known)
        assertFalse(state.paymentNotice.available)
        assertNull(state.paymentNotice.reason)
        assertEquals("Payments: checking", state.paymentNotice.title)
        assertEquals(PAYMENT_CHECKING_MESSAGE, state.paymentNotice.body)
        assertFalse(state.paymentNotice.body.contains("No payment provider is configured"))
    }

    @Test
    fun backendAvailabilityMakesCheckoutPossible() {
        val notice = PaymentInitiationNotice.from(
            PaymentInitiationDto(
                available = true,
                reason = null,
                message = "Paystack sandbox checkout is available."
            )
        )
        assertTrue(notice.known)
        assertTrue(notice.available)
        assertEquals("Paystack sandbox ready", notice.title)
        assertEquals("Paystack sandbox checkout is available.", notice.body)

        val state = DepositUiState()
            .applyCreated(
                com.kobopay.app.data.deposits.CreatedDeposit(
                    deposit = deposit(),
                    duplicate = false,
                    paymentInitiation = PaymentInitiationDto(available = true, message = null)
                )
            )
        assertTrue(state.paymentNotice.available)
        assertTrue(state.canStartCheckout)
    }

    @Test
    fun anAvailableProviderWithNoMessageDoesNotDisplayTheDisabledText() {
        val notice = PaymentInitiationNotice.from(PaymentInitiationDto(available = true, message = " "))
        assertTrue(notice.available)
        assertEquals(PAYMENT_AVAILABLE_MESSAGE, notice.message)
        assertFalse(notice.body.contains("No payment provider is configured"))
    }

    @Test
    fun anExplicitServerRefusalQuotesTheServerAndSurfacesItsReason() {
        val notice = PaymentInitiationNotice.from(
            PaymentInitiationDto(available = false, reason = "NO_PROVIDER_CONFIGURED", message = null)
        )
        assertTrue(notice.known)
        assertFalse(notice.available)
        assertEquals("Payments are not live yet", notice.title)
        assertTrue(notice.body.startsWith(PAYMENT_UNAVAILABLE_MESSAGE))
        assertTrue(notice.body.contains("NO_PROVIDER_CONFIGURED"))
    }

    @Test
    fun aFailedHistoryLoadFallsBackToUnknownInsteadOfUnavailable() {
        val refused = DepositUiState(
            paymentNotice = PaymentInitiationNotice.unavailable()
        )
        val afterFailure = refused.applyHistoryFailure("Unable to reach KoboPay.")
        assertFalse(afterFailure.paymentNotice.known)
        assertFalse(afterFailure.paymentNotice.available)
        assertFalse(afterFailure.paymentNotice.body.contains("No payment provider is configured"))
    }

    @Test
    fun aHistoryResponseWithoutAvailabilityStaysUnknown() {
        val state = DepositUiState(isHistoryLoading = true)
            .applyHistory(listOf(deposit()), null)
        assertFalse(state.isHistoryLoading)
        assertFalse(state.paymentNotice.known)
    }

    @Test
    fun checkoutIsBlockedWhileAvailabilityIsUnknown() {
        val state = DepositUiState()
            .applyCreated(
                com.kobopay.app.data.deposits.CreatedDeposit(
                    deposit = deposit(),
                    duplicate = false,
                    paymentInitiation = null
                )
            )
        assertFalse(state.paymentNotice.known)
        assertFalse(state.canStartCheckout)
    }
}
