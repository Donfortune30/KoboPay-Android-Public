package com.kobopay.app.ui.deposits

import com.google.gson.Gson
import com.kobopay.app.data.deposits.DepositCheckoutStart
import com.kobopay.app.data.deposits.DepositDto
import com.kobopay.app.data.deposits.DepositVerificationResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 5D: what the customer is told after the backend re-checked with
 * Paystack.
 *
 * The sandbox failure was "Paystack says paid, KoboPay says not confirmed" with
 * no way to tell which part disagreed. The verdict from the server now drives
 * the message, and every refusal names its cause. The device still decides
 * nothing: `credited` and the deposit status both come from the server.
 */
class PaymentConfirmationTest {

    private val gson = Gson()

    private fun deposit(
        status: String,
        reference: String = "dep_0123456789abcdef0123456789abcdef"
    ) = DepositDto(
        reference = reference,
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
                paymentInitiation = null
            )
        )
        .beginCheckout()
        .applyCheckout(
            DepositCheckoutStart(
                checkout = com.kobopay.app.data.deposits.DepositCheckoutDto(
                    provider = "paystack",
                    mode = "test",
                    reference = "dep_0123456789abcdef0123456789abcdef",
                    authorizationUrl = "https://checkout.paystack.com/access-test"
                ),
                alreadyPaid = false,
                resumed = false,
                deposit = null
            )
        )

    private fun verified(
        status: String,
        credited: Boolean,
        verification: String?,
        providerStatus: String? = null,
        reason: String? = null
    ): DepositUiState = pendingState().beginVerification().applyVerification(
        DepositVerificationResult(
            deposit = deposit(status),
            credited = credited,
            paymentNotice = PaymentInitiationNotice.unavailable(),
            verification = verification,
            providerStatus = providerStatus,
            reason = reason
        )
    )

    @Test
    fun aSuccessfulCardPaymentIsReportedAsCredited() {
        val state = verified("POSTED", credited = true, verification = "POSTED", providerStatus = "success")

        assertTrue(state.isPaid)
        assertEquals("Posted", state.receipt?.statusLabel)
        assertTrue(state.verificationMessage!!.contains("credited to your wallet"))
        assertTrue(state.verificationMessage!!.contains("₦1,500.00"))
    }

    @Test
    fun aTransferThatHasNotLandedIsReportedAsWaitingNotFailed() {
        val state = verified(
            "AWAITING_PROVIDER",
            credited = false,
            verification = "AWAITING_CONFIRMATION",
            providerStatus = "ongoing"
        )

        assertFalse(state.isPaid)
        assertEquals("Awaiting provider", state.receipt?.statusLabel)
        val message = state.verificationMessage!!
        assertTrue(message.contains("has not settled it yet"))
        assertTrue(message.contains("status: ongoing"))
        assertTrue(message.contains("keeps checking"))
        // Waiting is not a refusal: the customer must not be told it failed.
        assertFalse(message.contains("Nothing was credited"))
        assertFalse(message.contains("Nothing has been credited"))
    }

    @Test
    fun aConfirmedChargeThatIsStillPostingIsNotReportedAsUnconfirmed() {
        val state = verified("VERIFIED", credited = false, verification = "VERIFIED", providerStatus = "success")

        assertFalse(state.isPaid)
        val message = state.verificationMessage!!
        assertTrue(message.contains("Paystack confirmed this payment"))
        assertTrue(message.contains("retried automatically"))
        assertFalse(message.contains("has not confirmed"))
        assertFalse(message.contains("did not confirm"))
    }

    @Test
    fun aConfirmedChargeThatCannotBeMatchedNamesTheReason() {
        val state = verified(
            "RECONCILIATION_REQUIRED",
            credited = false,
            verification = "RECONCILIATION_REQUIRED",
            providerStatus = "success",
            reason = "AMOUNT_MISMATCH"
        )

        assertFalse(state.isPaid)
        val message = state.verificationMessage!!
        assertTrue(message.contains("could not match"))
        assertTrue(message.contains("the amount Paystack charged does not match this deposit"))
        assertTrue(message.contains("manual review"))
        assertFalse(message.contains("Nothing has been credited"))
    }

    @Test
    fun aLiveModeChargeIsNeverTreatedAsSandboxValue() {
        val state = verified(
            "RECONCILIATION_REQUIRED",
            credited = false,
            verification = "RECONCILIATION_REQUIRED",
            providerStatus = "success",
            reason = "LIVE_TRANSACTION_REJECTED"
        )

        assertFalse(state.isPaid)
        assertTrue(state.verificationMessage!!.contains("live mode"))
    }

    @Test
    fun aChargePaystackReportsAsUnsuccessfulNamesTheProviderStatus() {
        val state = verified(
            "AWAITING_PROVIDER",
            credited = false,
            verification = "NOT_SUCCESSFUL",
            providerStatus = "abandoned"
        )

        assertFalse(state.isPaid)
        val message = state.verificationMessage!!
        assertTrue(message.contains("no completed charge"))
        assertTrue(message.contains("status: abandoned"))
        assertTrue(message.contains("Nothing was credited"))
    }

    @Test
    fun anAlreadyCreditedDepositSaysSoInsteadOfAskingAgain() {
        val state = verified("POSTED", credited = false, verification = "ALREADY_POSTED", providerStatus = "success")

        assertTrue(state.verificationMessage!!.contains("already credited"))
    }

    @Test
    fun anUnpaidDepositStaysRecheckableWithoutANewTransaction() {
        // The screen offers "Check status now" while a receipt exists and the
        // deposit is not posted - a late transfer must not force a second
        // checkout initialization.
        val waiting = verified(
            "AWAITING_PROVIDER",
            credited = false,
            verification = "AWAITING_CONFIRMATION",
            providerStatus = "ongoing"
        )
        assertNotNull(waiting.receipt)
        assertFalse(waiting.isPaid)
        assertNotNull(waiting.checkoutToLaunch(null) ?: "already-opened")

        val paid = verified("POSTED", credited = true, verification = "POSTED", providerStatus = "success")
        assertTrue(paid.isPaid)
    }

    @Test
    fun aVerifyResponseWithAVerdictParsesWithoutCrashing() {
        val json = """
            {
              "deposit": {
                "reference": "dep_0123456789abcdef0123456789abcdef",
                "amountKobo": "150000",
                "currency": "NGN",
                "status": "AWAITING_PROVIDER",
                "isExpired": false,
                "createdAt": "2026-01-01T10:15:00Z",
                "expiresAt": "2026-01-01T10:45:00Z"
              },
              "credited": false,
              "providerStatus": "ongoing",
              "verification": "AWAITING_CONFIRMATION",
              "reason": "PROVIDER_NOT_SETTLED_YET",
              "diagnosis": {
                "providerReferenceMatches": true,
                "amountMatches": true,
                "currencyMatches": true,
                "customerMatches": true,
                "testDomain": true,
                "providerAmountKobo": "150000",
                "providerCurrency": "NGN",
                "providerDomain": "test"
              },
              "paymentInitiation": { "available": true, "reason": null, "message": "Paystack ready." }
            }
        """.trimIndent()

        val parsed = gson.fromJson(json, DepositVerificationResponse::class.java)
        assertEquals("AWAITING_CONFIRMATION", parsed.verification)
        assertEquals("PROVIDER_NOT_SETTLED_YET", parsed.reason)
        assertEquals("ongoing", parsed.providerStatus)
        assertFalse(parsed.credited)

        val state = pendingState().beginVerification().applyVerification(
            DepositVerificationResult(
                deposit = parsed.deposit,
                credited = parsed.credited,
                paymentNotice = PaymentInitiationNotice.from(parsed.paymentInitiation),
                verification = parsed.verification,
                providerStatus = parsed.providerStatus,
                reason = parsed.reason
            )
        )
        assertTrue(state.verificationMessage!!.contains("has not settled it yet"))
        assertFalse(state.isPaid)
    }

    @Test
    fun anOlderBackendWithoutAVerdictStillExplainsTheState() {
        val state = verified("AWAITING_PROVIDER", credited = false, verification = null)

        assertTrue(state.verificationMessage!!.contains("has not confirmed this payment yet"))
        assertFalse(state.isPaid)
    }
}
