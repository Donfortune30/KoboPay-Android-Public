package com.kobopay.app.ui.deposits

import com.google.gson.Gson
import com.kobopay.app.data.deposits.DepositCheckoutResponse
import com.kobopay.app.data.deposits.DepositCheckoutStart
import com.kobopay.app.data.deposits.DepositDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the crash on "Pay with Paystack (test)".
 *
 * The checkout endpoint returns a **partial** deposit summary:
 *
 * ```json
 * { "reference": "...", "amountKobo": "150000", "currency": "NGN",
 *   "status": "AWAITING_PROVIDER", "providerReference": "..." }
 * ```
 *
 * It has no `createdAt`/`expiresAt`. Gson leaves those null, and the app used to
 * feed that object into `DepositReceipt`, whose non-null constructor parameter
 * then threw:
 *
 * `java.lang.NullPointerException: Parameter specified as non-null is null:
 *  method com.kobopay.app.ui.deposits.DepositReceipt.<init>, parameter createdLabel`
 *
 * These tests parse the real wire payload through Gson, so the shape is exercised
 * exactly as it arrives from the backend.
 */
class CheckoutResponseParsingTest {

    private val gson = Gson()

    private val checkoutJson = """
        {
          "deposit": {
            "reference": "dep_0123456789abcdef0123456789abcdef",
            "amountKobo": "150000",
            "currency": "NGN",
            "status": "AWAITING_PROVIDER",
            "providerReference": "dep_0123456789abcdef0123456789abcdef"
          },
          "checkout": {
            "provider": "paystack",
            "mode": "test",
            "reference": "dep_0123456789abcdef0123456789abcdef",
            "authorizationUrl": "https://checkout.paystack.com/access-dep_test",
            "accessCode": null
          },
          "alreadyPaid": false,
          "resumed": false,
          "paymentInitiation": { "available": true, "reason": null, "message": "Paystack ready." }
        }
    """.trimIndent()

    private fun pendingState() = DepositUiState()
        .applyCreated(
            com.kobopay.app.data.deposits.CreatedDeposit(
                deposit = DepositDto(
                    reference = "dep_0123456789abcdef0123456789abcdef",
                    amountKobo = "150000",
                    currency = "NGN",
                    status = "PENDING",
                    isExpired = false,
                    createdAt = "2026-01-01T10:15:00Z",
                    expiresAt = "2026-01-01T10:45:00Z"
                ),
                duplicate = false,
                paymentInitiation = null
            )
        )
        .beginCheckout()

    private fun startFrom(json: String): DepositCheckoutStart {
        val response = gson.fromJson(json, DepositCheckoutResponse::class.java)
        return DepositCheckoutStart(
            checkout = response.checkout,
            alreadyPaid = response.alreadyPaid,
            resumed = response.resumed,
            deposit = response.deposit
        )
    }

    @Test
    fun aCheckoutResponseWithoutTimestampsNoLongerCrashes() {
        val state = pendingState().applyCheckout(startFrom(checkoutJson))

        assertEquals(
            "https://checkout.paystack.com/access-dep_test",
            state.checkout?.authorizationUrl
        )
        assertTrue(state.awaitingCheckoutReturn)
        assertNull(state.checkoutError)
        assertFalse(state.isStartingCheckout)
        assertFalse(state.isPaid)
        // The receipt keeps the amount it already had and takes the server status.
        assertEquals("Awaiting provider", state.receipt?.statusLabel)
        assertEquals("₦1,500.00", state.receipt?.amountLabel)
    }

    @Test
    fun theAutoLaunchStillFiresForAParsedResponse() {
        val state = pendingState().applyCheckout(startFrom(checkoutJson))
        assertEquals(
            "https://checkout.paystack.com/access-dep_test",
            state.checkoutToLaunch(null)
        )
        assertNull(state.checkoutToLaunch("https://checkout.paystack.com/access-dep_test"))
    }

    @Test
    fun anAlreadyPaidSummaryAppliesTheServerStatusOnly() {
        val body = """
            {
              "deposit": { "reference": "dep_x", "amountKobo": "150000", "status": "POSTED" },
              "checkout": null,
              "alreadyPaid": true
            }
        """.trimIndent()
        val state = pendingState().applyCheckout(startFrom(body))

        assertNull(state.checkout)
        assertNull(state.checkoutToLaunch(null))
        assertFalse(state.awaitingCheckoutReturn)
        assertEquals(DEPOSIT_ALREADY_PAID_MESSAGE, state.verificationMessage)
        // "Paid" is only ever the server's own status string.
        assertEquals("Posted", state.receipt?.statusLabel)
        assertTrue(state.isPaid)
    }

    @Test
    fun aMissingCheckoutBlockIsReportedInsteadOfCrashing() {
        val body = """
            { "deposit": { "reference": "dep_x", "status": "AWAITING_PROVIDER" }, "checkout": null }
        """.trimIndent()
        val state = pendingState().applyCheckout(startFrom(body))

        assertNull(state.checkout)
        assertNull(state.checkoutToLaunch(null))
        assertFalse(state.awaitingCheckoutReturn)
        assertEquals(MISSING_CHECKOUT_URL, state.checkoutError)
        assertFalse(state.isPaid)
    }

    @Test
    fun aCheckoutUrlNullInThePayloadIsTreatedAsMissing() {
        val body = """
            {
              "deposit": { "reference": "dep_x", "status": "AWAITING_PROVIDER" },
              "checkout": { "provider": "paystack", "mode": "test", "reference": "dep_x", "authorizationUrl": null }
            }
        """.trimIndent()
        val state = pendingState().applyCheckout(startFrom(body))

        assertNull(state.checkout)
        assertNull(state.checkoutToLaunch(null))
        assertEquals(MISSING_CHECKOUT_URL, state.checkoutError)
    }

    @Test
    fun aReceiptSurvivesAPartialDepositPayload() {
        // Defence in depth: whatever the API sends, building a receipt must not
        // throw. Missing timestamps become an empty label, never a null parameter.
        val partial = gson.fromJson(
            """{ "reference": "dep_x", "amountKobo": "150000", "status": "PENDING" }""",
            DepositDto::class.java
        )
        val receipt = DepositReceipt.from(partial)

        assertEquals("dep_x", receipt.reference)
        assertEquals("₦1,500.00", receipt.amountLabel)
        assertEquals("Pending", receipt.statusLabel)
        assertEquals("", receipt.createdLabel)
    }

    @Test
    fun launchingNeverThrowsEvenWhenThePlatformDoes() {
        assertFalse(attemptCheckoutLaunch("https://checkout.paystack.com/abc") { throw SecurityException("no browser") })
        assertFalse(attemptCheckoutLaunch("https://checkout.paystack.com/abc") { throw RuntimeException("NPE") })
        assertFalse(attemptCheckoutLaunch("https://checkout.paystack.com/abc") { throw NullPointerException() })
        assertFalse(attemptCheckoutLaunch("http://checkout.paystack.com/abc") { error("must not be called") })

        var opened: String? = null
        assertTrue(attemptCheckoutLaunch("https://checkout.paystack.com/abc") { opened = it })
        assertEquals("https://checkout.paystack.com/abc", opened)
    }
}
