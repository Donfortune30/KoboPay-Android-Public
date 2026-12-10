package com.kobopay.app.ui.deposits

import com.google.gson.Gson
import com.kobopay.app.data.deposits.DepositDto
import com.kobopay.app.data.deposits.DepositEvidenceDto
import com.kobopay.app.data.deposits.DepositEvidenceResponse
import com.kobopay.app.data.deposits.DepositReconciliationDto
import com.kobopay.app.data.deposits.DepositRecoveryDto
import com.kobopay.app.data.deposits.DepositRecoveryResponse
import com.kobopay.app.data.deposits.DepositRecoverySettlementDto
import com.kobopay.app.data.deposits.DepositWebhookReceiptDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 5E: a history row that says "Expired" or "Reconciliation required" must
 * open into an explanation, and the screen must offer only the action the
 * backend allows.
 *
 * Nothing asserted here can credit a deposit: the tests pin the *wording* and
 * the *availability* of an action whose safety lives on the server.
 */
class DepositDetailLogicTest {

    private val gson = Gson()
    private val reference = "dep_0123456789abcdef0123456789abcdef"

    private fun deposit(
        status: String = "EXPIRED",
        isExpired: Boolean = true
    ) = DepositDto(
        reference = reference,
        amountKobo = "250000",
        currency = "NGN",
        status = status,
        isExpired = isExpired,
        createdAt = "2026-01-02T09:30:00.000Z",
        expiresAt = "2026-01-02T09:45:00.000Z"
    )

    private fun evidence(
        classification: String,
        status: String = "EXPIRED",
        action: String? = "NONE",
        allowed: Boolean = false,
        reason: String? = null,
        expiredByTime: Boolean = false,
        providerReference: String? = reference
    ) = DepositEvidenceDto(
        reference = reference,
        status = status,
        expiredByTime = expiredByTime,
        terminal = status == "EXPIRED",
        amountKobo = "250000",
        currency = "NGN",
        provider = "paystack",
        providerReference = providerReference,
        createdAt = "2026-01-02T09:30:00.000Z",
        expiresAt = "2026-01-02T09:45:00.000Z",
        classification = classification,
        recovery = DepositRecoveryDto(action = action, allowed = allowed, reason = reason),
        message = "server message"
    )

    @Test
    fun `expired and unpaid says nothing is owed and points at a new request`() {
        val state = evidence("EXPIRED_UNPAID", action = "NEW_REQUEST")

        val message = depositDetailMessage(state, null)

        assertTrue(message.contains("Nothing was charged"))
        assertNull(depositDetailActionLabel(state.recovery))
        assertNotNull(depositDetailActionHint(state.recovery))
    }

    @Test
    fun `a parked mismatch explains the recorded reason and offers no button`() {
        val state = evidence(
            classification = "PARKED_MISMATCH",
            status = "RECONCILIATION_REQUIRED",
            action = "OPERATOR_REVIEW",
            reason = "AMOUNT_MISMATCH"
        )

        val message = depositDetailMessage(state, null)

        assertTrue(message.contains("could not be matched automatically"))
        assertTrue(message.contains("amount Paystack charged"))
        assertTrue(message.contains("manual review"))
        assertNull(depositDetailActionLabel(state.recovery))
        assertTrue(depositDetailActionHint(state.recovery)!!.contains("reviewed manually"))
    }

    @Test
    fun `a closed request that Paystack paid is never presented as unpaid`() {
        val state = evidence(
            classification = "TERMINAL_WITH_PAYMENT",
            action = "OPERATOR_REVIEW"
        )

        val message = depositDetailMessage(state, null)

        assertTrue(message.contains("successful charge"))
        assertTrue(message.contains("manual review"))
        assertFalse(message.contains("Nothing was charged"))
    }

    @Test
    fun `an in-flight checkout past its expiry still offers a status check`() {
        val state = evidence(
            classification = "IN_FLIGHT",
            status = "AWAITING_PROVIDER",
            action = "RECHECK",
            allowed = true,
            expiredByTime = true
        )

        val message = depositDetailMessage(state, null)

        assertTrue(message.contains("can still be paid"))
        assertEquals("Check status with Paystack", depositDetailActionLabel(state.recovery))
    }

    @Test
    fun `paid awaiting settlement offers a status check and never claims a credit`() {
        val state = evidence(
            classification = "PAID_AWAITING_SETTLEMENT",
            status = "VERIFIED",
            action = "RECHECK",
            allowed = true
        )

        val message = depositDetailMessage(state, null)

        assertTrue(message.contains("Paystack confirmed this payment"))
        assertTrue(message.contains("has not completed yet"))
        assertEquals("Check status with Paystack", depositDetailActionLabel(state.recovery))
    }

    @Test
    fun `settled deposits are shown as credited with no action`() {
        val state = evidence("SETTLED", status = "POSTED", action = "NONE").copy(
            postedAt = "2026-01-02T10:00:00.000Z"
        )

        val message = depositDetailMessage(state, null)

        assertTrue(message.contains("Credited to your wallet"))
        assertNull(depositDetailActionLabel(state.recovery))
    }

    @Test
    fun `unknown classification falls back to the server message`() {
        val state = evidence("SOMETHING_NEW").copy(message = "server explains this case")

        assertEquals("server explains this case", depositDetailMessage(state, null))
    }

    @Test
    fun `a load failure is shown instead of an invented status`() {
        val message = depositDetailMessage(null, "Network unavailable. Nothing was changed.")

        assertEquals("Network unavailable. Nothing was changed.", message)
    }

    @Test
    fun `details render amount provider reference and dates from evidence`() {
        val state = evidence("IN_FLIGHT", status = "AWAITING_PROVIDER", action = "RECHECK")

        assertEquals("₦2,500.00", depositDetailAmountLabel(state, deposit()))
        assertEquals("Paystack (test)", depositDetailProviderLabel(state))
        assertEquals(reference, depositDetailReferenceLabel(state))
        assertTrue(depositDetailCreatedLabel(state).contains("2026"))
        assertTrue(depositDetailExpiryLabel(state).isNotEmpty())
        assertTrue(depositDetailStatusLabel(state, deposit()).isNotEmpty())
    }

    @Test
    fun `a deposit without a checkout never shows a fabricated provider reference`() {
        val state = evidence(
            classification = "EXPIRED_UNPAID",
            status = "PENDING",
            action = "NEW_REQUEST",
            providerReference = null
        )

        assertEquals("No checkout was opened", depositDetailReferenceLabel(state))
    }

    @Test
    fun `recovery outcomes are described without over-claiming`() {
        assertTrue(
            depositRecoveryOutcomeMessage(
                DepositRecoverySettlementDto(verification = "POSTED", credited = true)
            )!!.contains("credited")
        )
        assertTrue(
            depositRecoveryOutcomeMessage(
                DepositRecoverySettlementDto(
                    verification = "RECONCILIATION_REQUIRED",
                    reason = "AMOUNT_MISMATCH"
                )
            )!!.contains("manual review")
        )
        assertTrue(
            depositRecoveryOutcomeMessage(
                DepositRecoverySettlementDto(verification = "NOT_SUCCESSFUL", providerStatus = "abandoned")
            )!!.contains("Nothing was credited")
        )
        assertTrue(
            depositRecoveryOutcomeMessage(
                DepositRecoverySettlementDto(verification = "ALREADY_POSTED")
            )!!.contains("already credited")
        )
        assertNull(depositRecoveryOutcomeMessage(null))
    }

    @Test
    fun `reconciliation history names the mismatch and the provider amount`() {
        val record = DepositReconciliationDto(
            status = "MISMATCHED",
            discrepancyCode = "AMOUNT_MISMATCH",
            providerAmountKobo = "1500",
            expectedAmountKobo = "250000",
            providerCurrency = "NGN",
            source = "PROVIDER_API",
            at = "2026-01-02T09:50:00.000Z"
        )

        val headline = depositReconciliationHeadline(record)

        assertTrue(headline.contains("Amount mismatch"))
        assertTrue(headline.contains("₦15.00"))
    }

    @Test
    fun `a checkout-amount defect is explained as ours, not the customer's`() {
        val record = DepositReconciliationDto(
            status = "MISMATCHED",
            discrepancyCode = "CHECKOUT_AMOUNT_MISMATCH",
            providerAmountKobo = "1500",
            expectedAmountKobo = "150000",
            requestedAmountKobo = "1500",
            amountVerdict = "CHECKOUT_AMOUNT_DIFFERS",
            unitFactor = "X0.01",
            amountDifferenceKobo = "-148500",
            amountExplanation =
                "The Paystack checkout asked for 1500 kobo (₦15.00) but the deposit intent is " +
                    "150000 kobo (₦1,500.00); Paystack then paid 1500 kobo (₦15.00). " +
                    "This is a checkout-amount defect on KoboPay's side, not a customer mistake."
        )

        val explanation = depositReconciliationExplanation(record)!!

        assertTrue(explanation.contains("checkout asked for"))
        assertTrue(explanation.contains("checkout-amount defect"))
        assertTrue(explanation.contains("₦15.00"))
    }

    @Test
    fun `a customer underpayment is described without blaming the checkout`() {
        val record = DepositReconciliationDto(
            status = "MISMATCHED",
            discrepancyCode = "AMOUNT_MISMATCH",
            providerAmountKobo = "100000",
            expectedAmountKobo = "150000",
            requestedAmountKobo = "150000",
            amountVerdict = "UNDERPAYMENT",
            amountDifferenceKobo = "-50000"
        )

        val explanation = depositReconciliationExplanation(record)!!

        assertTrue(explanation.contains("Less was paid"))
        assertFalse(explanation.contains("checkout"))
    }

    @Test
    fun `a matching record has no amount explanation to show`() {
        val record = DepositReconciliationDto(
            status = "MATCHED",
            providerAmountKobo = "150000",
            expectedAmountKobo = "150000",
            amountVerdict = "MATCH",
            amountMatches = true
        )

        assertNull(depositReconciliationExplanation(record))
    }

    @Test
    fun `webhook receipts distinguish a verified signature from a rejected one`() {
        val verified = depositWebhookHeadline(
            DepositWebhookReceiptDto(
                eventType = "charge.success",
                providerStatus = "success",
                signatureVerified = true,
                processingStatus = "PROCESSED"
            )
        )
        val rejected = depositWebhookHeadline(
            DepositWebhookReceiptDto(
                eventType = "charge.success",
                signatureVerified = false,
                processingStatus = "RECEIVED"
            )
        )

        assertTrue(verified.contains("signed"))
        assertTrue(rejected.contains("rejected"))
    }

    @Test
    fun `the evidence payload carries the amount verdict fields`() {
        val json = """
            {
              "deposit": { "reference": "$reference", "amountKobo": "150000", "currency": "NGN",
                           "status": "RECONCILIATION_REQUIRED", "isExpired": false,
                           "createdAt": "2026-01-02T09:30:00.000Z",
                           "expiresAt": "2026-01-02T09:45:00.000Z" },
              "evidence": {
                "reference": "$reference", "status": "RECONCILIATION_REQUIRED",
                "amountKobo": "150000", "currency": "NGN", "provider": "paystack",
                "providerReference": "$reference", "classification": "PARKED_MISMATCH",
                "recovery": { "action": "OPERATOR_REVIEW", "allowed": false, "reason": "CHECKOUT_AMOUNT_MISMATCH" },
                "reconciliation": [ {
                  "status": "MISMATCHED", "discrepancyCode": "CHECKOUT_AMOUNT_MISMATCH",
                  "providerAmountKobo": "1500", "expectedAmountKobo": "150000",
                  "requestedAmountKobo": "1500", "amountVerdict": "CHECKOUT_AMOUNT_DIFFERS",
                  "unitFactor": "X0.01", "amountDifferenceKobo": "-148500",
                  "amountMatches": false,
                  "amountExplanation": "The Paystack checkout asked for ₦15.00 but the deposit is ₦1,500.00."
                } ],
                "webhooks": [], "webhooksReadable": true, "successfulChargeEvidence": true
              }
            }
        """.trimIndent()

        val parsed = gson.fromJson(json, DepositEvidenceResponse::class.java)
        val record = parsed.evidence!!.reconciliation[0]

        assertEquals("CHECKOUT_AMOUNT_DIFFERS", record.amountVerdict)
        assertEquals("1500", record.requestedAmountKobo)
        assertEquals("-148500", record.amountDifferenceKobo)
        assertEquals("X0.01", record.unitFactor)
        assertEquals(
            "The Paystack checkout asked for ₦15.00 but the deposit is ₦1,500.00.",
            depositReconciliationExplanation(record)
        )
    }

    @Test
    fun `the evidence response parses the backend payload verbatim`() {
        val json = """
            {
              "deposit": {
                "reference": "$reference",
                "amountKobo": "250000",
                "currency": "NGN",
                "status": "RECONCILIATION_REQUIRED",
                "isExpired": false,
                "createdAt": "2026-01-02T09:30:00.000Z",
                "expiresAt": "2026-01-02T09:45:00.000Z"
              },
              "evidence": {
                "reference": "$reference",
                "status": "RECONCILIATION_REQUIRED",
                "expiredByTime": false,
                "terminal": true,
                "amountKobo": "250000",
                "currency": "NGN",
                "provider": "paystack",
                "providerReference": "$reference",
                "classification": "PARKED_MISMATCH",
                "recovery": { "action": "OPERATOR_REVIEW", "allowed": false, "reason": "AMOUNT_MISMATCH" },
                "reconciliation": [
                  {
                    "at": "2026-01-02T09:50:00.000Z",
                    "source": "PROVIDER_API",
                    "status": "MISMATCHED",
                    "discrepancyCode": "AMOUNT_MISMATCH",
                    "providerAmountKobo": "1500",
                    "expectedAmountKobo": "250000",
                    "providerCurrency": "NGN",
                    "amountMatches": false
                  }
                ],
                "webhooks": [
                  {
                    "at": "2026-01-02T09:49:00.000Z",
                    "eventType": "charge.success",
                    "providerStatus": "success",
                    "signatureVerified": true,
                    "processingStatus": "PROCESSED",
                    "attempts": 1
                  }
                ],
                "webhooksReadable": true,
                "successfulChargeEvidence": true,
                "message": "A Paystack payment exists but was not matched automatically."
              }
            }
        """.trimIndent()

        val parsed = gson.fromJson(json, DepositEvidenceResponse::class.java)

        assertNotNull(parsed.deposit)
        assertNotNull(parsed.evidence)
        assertEquals("PARKED_MISMATCH", parsed.evidence!!.classification)
        assertEquals("OPERATOR_REVIEW", parsed.evidence!!.recovery!!.action)
        assertEquals(1, parsed.evidence!!.reconciliation.size)
        assertEquals("1500", parsed.evidence!!.reconciliation[0].providerAmountKobo)
        assertEquals(1, parsed.evidence!!.webhooks.size)
        assertTrue(parsed.evidence!!.webhooks[0].signatureVerified)
        // The detail screen keeps the deposit projection and the evidence in step.
        assertEquals(parsed.deposit!!.reference, parsed.evidence!!.reference)
    }

    @Test
    fun `a recovery response that credited carries the new status and evidence`() {
        val json = """
            {
              "deposit": {
                "reference": "$reference",
                "amountKobo": "250000",
                "currency": "NGN",
                "status": "POSTED",
                "isExpired": false,
                "createdAt": "2026-01-02T09:30:00.000Z",
                "expiresAt": "2026-01-02T09:45:00.000Z",
                "postedAt": "2026-01-02T10:00:00.000Z"
              },
              "evidence": {
                "reference": "$reference",
                "status": "POSTED",
                "amountKobo": "250000",
                "currency": "NGN",
                "provider": "paystack",
                "providerReference": "$reference",
                "classification": "SETTLED",
                "recovery": { "action": "NONE", "allowed": false },
                "reconciliation": [],
                "webhooks": [],
                "webhooksReadable": true,
                "successfulChargeEvidence": true,
                "message": "Credited."
              },
              "settlement": {
                "verification": "POSTED",
                "credited": true,
                "providerStatus": "success",
                "reason": null
              }
            }
        """.trimIndent()

        val parsed = gson.fromJson(json, DepositRecoveryResponse::class.java)

        assertEquals("POSTED", parsed.deposit!!.status)
        assertTrue(parsed.settlement!!.credited)
        assertEquals("SETTLED", parsed.evidence!!.classification)
        assertEquals("NONE", parsed.evidence!!.recovery!!.action)
    }
}
