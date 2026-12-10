package com.kobopay.app.ui.deposits

import com.kobopay.app.data.deposits.DepositCheckoutDto
import com.kobopay.app.data.deposits.DepositCheckoutStart
import com.kobopay.app.data.deposits.DepositDto
import com.kobopay.app.data.deposits.DepositSummaryDto
import com.kobopay.app.data.deposits.PaymentInitiationDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for "tapping Pay with Paystack (test) never opens a checkout".
 *
 * The backend already moved the intent to AWAITING_PROVIDER, but the app waited
 * for a second tap before opening the URL, so nothing happened. These tests pin
 * the contract: a trusted URL is launched exactly once and automatically; a
 * missing or untrusted URL produces a specific, non-deceptive message; and no
 * checkout outcome — opened, returned from, or failed — can mark a deposit paid.
 */
class CheckoutLaunchTest {

    private val url = "https://checkout.paystack.com/access-dep_test"

    private fun deposit(status: String = "AWAITING_PROVIDER") = DepositDto(
        reference = "dep_0123456789abcdef0123456789abcdef",
        amountKobo = "150000",
        currency = "NGN",
        status = status,
        isExpired = false,
        createdAt = "2026-01-01T10:15:00Z",
        expiresAt = "2026-01-01T10:45:00Z"
    )

    private fun pendingState() = DepositUiState()
        .applyCreated(
            com.kobopay.app.data.deposits.CreatedDeposit(
                deposit = deposit("PENDING"),
                duplicate = false,
                paymentInitiation = PaymentInitiationDto(available = true, message = null)
            )
        )
        .beginCheckout()

    private fun summary(status: String? = "AWAITING_PROVIDER") = DepositSummaryDto(
        reference = "dep_0123456789abcdef0123456789abcdef",
        amountKobo = "150000",
        currency = "NGN",
        status = status,
        providerReference = "dep_0123456789abcdef0123456789abcdef"
    )

    private fun start(
        authorizationUrl: String? = url,
        alreadyPaid: Boolean = false,
        resumed: Boolean = false,
        serverDeposit: DepositSummaryDto? = summary()
    ) = DepositCheckoutStart(
        checkout = if (authorizationUrl == null) {
            null
        } else {
            DepositCheckoutDto(
                provider = "paystack",
                mode = "test",
                reference = "dep_0123456789abcdef0123456789abcdef",
                authorizationUrl = authorizationUrl,
                accessCode = null
            )
        },
        alreadyPaid = alreadyPaid,
        resumed = resumed,
        deposit = serverDeposit
    )

    @Test
    fun trustedUrlIsLaunchedExactlyOnceWithoutASecondTap() {
        val state = pendingState().applyCheckout(start())

        assertEquals(url, state.checkout?.authorizationUrl)
        assertTrue(state.awaitingCheckoutReturn)
        assertNull(state.checkoutError)
        assertFalse(state.isStartingCheckout)

        // The screen asks for a URL to open; after that it must not re-open it.
        assertEquals(url, state.checkoutToLaunch(null))
        assertNull(state.checkoutToLaunch(url))

        // Opening checkout is not a payment.
        assertFalse(state.isPaid)
        assertEquals("Awaiting provider", state.receipt?.statusLabel)
    }

    @Test
    fun aResumedCheckoutIsLaunchedLikeAFreshOne() {
        val state = pendingState().applyCheckout(start(resumed = true))
        assertEquals(url, state.checkoutToLaunch(null))
        assertTrue(state.awaitingCheckoutReturn)
        assertFalse(state.isPaid)
    }

    @Test
    fun aMissingAuthorizationUrlIsReportedAndCannotCreditAnything() {
        val state = pendingState().applyCheckout(start(authorizationUrl = null, serverDeposit = null))

        assertNull(state.checkout)
        assertNull(state.checkoutToLaunch(null))
        assertFalse(state.awaitingCheckoutReturn)
        assertEquals(MISSING_CHECKOUT_URL, state.checkoutError)
        assertFalse(state.isPaid)
    }

    @Test
    fun aBlankAuthorizationUrlIsTreatedAsMissing() {
        val state = pendingState().applyCheckout(start(authorizationUrl = "   ", serverDeposit = null))
        assertNull(state.checkout)
        assertEquals(MISSING_CHECKOUT_URL, state.checkoutError)
        assertNull(state.checkoutToLaunch(null))
    }

    @Test
    fun untrustedUrlsAreNeverLaunched() {
        val hostile = listOf(
            "http://checkout.paystack.com/access-abc",          // not HTTPS
            "https://paystack.com.evil.example/access-abc",      // look-alike host
            "https://evil.example/https://checkout.paystack.com", // host is evil.example
            "https://user:pass@checkout.paystack.com/access",     // credentials in URL
            "https://checkout.paystack.com:8443/access"           // unexpected port
        )
        for (candidate in hostile) {
            val state = pendingState().applyCheckout(start(authorizationUrl = candidate, serverDeposit = null))
            assertNull("must not expose $candidate", state.checkout)
            assertNull("must not launch $candidate", state.checkoutToLaunch(null))
            assertEquals(UNSAFE_CHECKOUT_URL, state.checkoutError)
            assertFalse(state.awaitingCheckoutReturn)
            assertFalse(state.isPaid)
        }
    }

    @Test
    fun aProviderErrorIsSurfacedAndLeavesTheDepositUnpaid() {
        val state = pendingState()
            .applyCheckoutFailure("Paystack is temporarily unavailable. Try again.")

        assertNull(state.checkout)
        assertNull(state.checkoutToLaunch(null))
        assertFalse(state.awaitingCheckoutReturn)
        assertFalse(state.isStartingCheckout)
        assertTrue(state.checkoutError!!.contains("temporarily unavailable"))
        assertFalse(state.isPaid)
        assertEquals("Pending", state.receipt?.statusLabel)
    }

    @Test
    fun aBrowserLaunchFailureIsReportedInsteadOfLookingLikeSuccess() {
        val opened = pendingState().applyCheckout(start())
        val failed = opened.applyCheckoutLaunchFailure()

        assertEquals(CHECKOUT_LAUNCH_FAILED, failed.checkoutError)
        assertFalse(failed.awaitingCheckoutReturn)
        // The link is still known, so the customer can retry deliberately.
        assertEquals(url, failed.checkout?.authorizationUrl)
        assertFalse(failed.isPaid)
    }

    @Test
    fun anAlreadyPaidDepositSaysSoAndOffersNoCheckout() {
        val state = pendingState()
            .applyCheckout(start(authorizationUrl = null, alreadyPaid = true, serverDeposit = summary("POSTED")))

        assertNull(state.checkout)
        assertNull(state.checkoutToLaunch(null))
        assertFalse(state.awaitingCheckoutReturn)
        assertNull(state.checkoutError)
        assertEquals(DEPOSIT_ALREADY_PAID_MESSAGE, state.verificationMessage)
        // "Paid" comes from the server's own deposit row, never from the client.
        assertTrue(state.isPaid)
        assertEquals("Posted", state.receipt?.statusLabel)
    }

    @Test
    fun returningFromCheckoutStillRequiresServerConfirmation() {
        val afterReturn = pendingState()
            .applyCheckout(start())
            .beginVerification()

        assertFalse(afterReturn.isPaid)
        assertFalse(afterReturn.awaitingCheckoutReturn)
        assertTrue(afterReturn.isVerifying)

        val notCredited = afterReturn.applyVerification(
            DepositVerificationResult(
                deposit = deposit("AWAITING_PROVIDER"),
                credited = false,
                paymentNotice = PaymentInitiationNotice.unknown()
            )
        )
        assertFalse(notCredited.isPaid)
        assertTrue(notCredited.verificationMessage!!.contains("has not confirmed"))

        val credited = afterReturn.applyVerification(
            DepositVerificationResult(
                deposit = deposit("POSTED"),
                credited = true,
                paymentNotice = PaymentInitiationNotice.unknown()
            )
        )
        assertTrue(credited.isPaid)
        assertTrue(credited.verificationMessage!!.contains("credited"))
    }
}
