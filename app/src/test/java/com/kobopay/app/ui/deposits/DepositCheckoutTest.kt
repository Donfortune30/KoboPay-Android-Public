package com.kobopay.app.ui.deposits

import com.kobopay.app.data.deposits.DepositDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Checkout handling rules for the Paystack sandbox flow.
 *
 * The most important assertions here are negative ones: opening the hosted
 * checkout, or coming back from it, must never move the app into a "paid"
 * state. Only a server-verified status may do that.
 */
class DepositCheckoutTest {

    private fun deposit(status: String, amountKobo: String = "150000") = DepositDto(
        reference = "dep_0123456789abcdef0123456789abcdef",
        amountKobo = amountKobo,
        currency = "NGN",
        status = status,
        isExpired = false,
        createdAt = "2026-01-01T10:15:00Z",
        expiresAt = "2026-01-01T10:45:00Z"
    )

    private val paystackAvailable = PaymentInitiationNotice(
        available = true,
        reason = null,
        message = "Paystack sandbox checkout is available."
    )

    private fun pendingState(): DepositUiState = DepositUiState()
        .applyCreated(
            com.kobopay.app.data.deposits.CreatedDeposit(
                deposit = deposit("PENDING"),
                duplicate = false,
                paymentInitiation = com.kobopay.app.data.deposits.PaymentInitiationDto(
                    available = true,
                    reason = null,
                    message = "Paystack sandbox checkout is available."
                )
            )
        )

    private val trustedCheckout = DepositCheckout(
        provider = "paystack",
        mode = "test",
        reference = "dep_0123456789abcdef0123456789abcdef",
        authorizationUrl = "https://checkout.paystack.com/abc123"
    )

    @Test
    fun acceptsOnlyHttpsPaystackCheckoutUrls() {
        assertTrue(isTrustedCheckoutUrl("https://checkout.paystack.com/abc123"))
        assertTrue(isTrustedCheckoutUrl("https://paystack.com/checkout/abc"))
        assertTrue(isTrustedCheckoutUrl("https://CHECKOUT.PAYSTACK.COM/abc"))
        assertTrue(isTrustedCheckoutUrl("https://checkout.paystack.com:443/abc"))
    }

    @Test
    fun refusesUntrustedCheckoutUrls() {
        for (bad in listOf(
            "http://checkout.paystack.com/abc",
            "https://paystack.com.evil.example/abc",
            "https://evil-paystack.com/abc",
            "https://paystackXcom/abc",
            "javascript:alert(1)",
            "https://checkout.paystack.com:8443/abc",
            "https://user:pass@checkout.paystack.com/abc",
            "",
            "not a url"
        )) {
            assertFalse("expected refusal for '$bad'", isTrustedCheckoutUrl(bad))
        }
    }

    @Test
    fun startingCheckoutShowsLoadingAndClearsOldErrors() {
        val state = pendingState().copy(checkoutError = "old", verificationError = "old").beginCheckout()
        assertTrue(state.isStartingCheckout)
        assertNull(state.checkoutError)
        assertNull(state.verificationError)
        assertFalse(state.isPaid)
    }

    @Test
    fun checkoutIsOpenedOnlyForATrustedUrl() {
        val state = pendingState().beginCheckout().applyCheckout(trustedCheckout)
        assertFalse(state.isStartingCheckout)
        assertEquals(trustedCheckout, state.checkout)
        assertTrue(state.awaitingCheckoutReturn)
        assertNull(state.checkoutError)
        // Opening a checkout is not a payment.
        assertFalse(state.isPaid)
        assertEquals("Awaiting provider", state.receipt?.statusLabel)
        assertTrue(state.receipt!!.statusDetail.contains("Nothing has been charged"))
    }

    @Test
    fun anUntrustedCheckoutUrlIsRefusedAndNothingOpens() {
        val malicious = trustedCheckout.copy(authorizationUrl = "http://paystack.com.evil.example/pay")
        val state = pendingState().beginCheckout().applyCheckout(malicious)
        assertNull(state.checkout)
        assertFalse(state.awaitingCheckoutReturn)
        assertEquals(UNSAFE_CHECKOUT_URL, state.checkoutError)
        assertFalse(state.isPaid)
    }

    @Test
    fun checkoutFailureSurfacesTheServerMessage() {
        val state = pendingState().beginCheckout()
            .applyCheckoutFailure("Card payments are not available: no Paystack sandbox key is configured.")
        assertFalse(state.isStartingCheckout)
        assertEquals(
            "Card payments are not available: no Paystack sandbox key is configured.",
            state.checkoutError
        )
        assertFalse(state.isPaid)
    }

    @Test
    fun returningFromCheckoutOnlyStartsVerification() {
        val state = pendingState().beginCheckout().applyCheckout(trustedCheckout).beginVerification()
        assertTrue(state.isVerifying)
        assertFalse(state.awaitingCheckoutReturn)
        // The receipt is untouched until the server answers.
        assertEquals("Awaiting provider", state.receipt?.statusLabel)
        assertFalse(state.isPaid)
    }

    @Test
    fun pendingVerificationAnswerNeverClaimsPayment() {
        val state = pendingState().beginVerification()
            .applyVerification(
                DepositVerificationResult(
                    deposit = deposit("AWAITING_PROVIDER"),
                    credited = false,
                    paymentNotice = PaymentInitiationNotice.unavailable()
                )
            )
        assertFalse(state.isVerifying)
        assertFalse(state.isPaid)
        assertEquals("Awaiting provider", state.receipt?.statusLabel)
        assertTrue(state.verificationMessage!!.contains("has not confirmed"))
        assertFalse(state.verificationMessage!!.contains("credited to your wallet"))
    }

    @Test
    fun verifiedPaymentIsReportedAsCredited() {
        val state = pendingState().beginVerification()
            .applyVerification(
                DepositVerificationResult(
                    deposit = deposit("POSTED"),
                    credited = true,
                    paymentNotice = PaymentInitiationNotice.unavailable()
                )
            )
        assertTrue(state.isPaid)
        assertEquals("Posted", state.receipt?.statusLabel)
        assertTrue(state.verificationMessage!!.contains("credited to your wallet"))
        assertEquals("₦1,500.00", state.receipt?.amountLabel)
        assertEquals(1, state.history.size)
    }

    @Test
    fun repeatedVerificationDoesNotDoubleCountHistory() {
        val first = pendingState().beginVerification()
            .applyVerification(
                DepositVerificationResult(deposit("POSTED"), credited = true, paymentNotice = PaymentInitiationNotice.unavailable())
            )
        val second = first.beginVerification()
            .applyVerification(
                DepositVerificationResult(deposit("POSTED"), credited = false, paymentNotice = PaymentInitiationNotice.unavailable())
            )
        assertEquals(1, second.history.size)
        assertTrue(second.verificationMessage!!.contains("already credited"))
    }

    @Test
    fun failedPaymentIsReportedAsNotCredited() {
        val state = pendingState().beginVerification()
            .applyVerification(
                DepositVerificationResult(
                    deposit = deposit("FAILED"),
                    credited = false,
                    paymentNotice = PaymentInitiationNotice.unavailable()
                )
            )
        assertFalse(state.isPaid)
        assertEquals("Failed", state.receipt?.statusLabel)
        assertTrue(state.verificationMessage!!.contains("Nothing was credited"))
    }

    @Test
    fun verificationFailureKeepsThePreviousStatus() {
        val state = pendingState().beginVerification()
            .applyVerificationFailure("Paystack could not be reached.")
        assertFalse(state.isVerifying)
        assertEquals("Paystack could not be reached.", state.verificationError)
        assertEquals("Pending", state.receipt?.statusLabel)
        assertFalse(state.isPaid)
    }

    @Test
    fun checkoutIsNotOfferedWhenTheBackendHasNoProvider() {
        // Intent recorded, but no Paystack key configured server-side.
        val state = DepositUiState().applyCreated(
            com.kobopay.app.data.deposits.CreatedDeposit(deposit("PENDING"), duplicate = false, paymentInitiation = null)
        )
        assertFalse(state.canStartCheckout)
        assertFalse(state.paymentNotice.available)
        assertEquals(paystackAvailable.available, pendingState().paymentNotice.available)
    }

    @Test
    fun checkoutIsOfferedOnlyWhileTheIntentIsStillPayable() {
        assertTrue(pendingState().canStartCheckout)
        val awaiting = pendingState().beginCheckout().applyCheckout(trustedCheckout)
        // While the customer is at Paystack we do not open a second checkout.
        assertFalse(awaiting.canStartCheckout)
        val paid = pendingState().beginVerification()
            .applyVerification(
                DepositVerificationResult(deposit("POSTED"), credited = true, paymentNotice = PaymentInitiationNotice.unavailable())
            )
        assertFalse(paid.canStartCheckout)
        assertFalse(DepositUiState().canStartCheckout)
    }
}
