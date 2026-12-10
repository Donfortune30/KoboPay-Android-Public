package com.kobopay.app.ui.deposits

import com.kobopay.app.data.deposits.DEPOSIT_STORAGE_NOT_READY_CODE
import com.kobopay.app.data.deposits.depositFailureMessage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the "Add Money shows 'Something went wrong'" report.
 *
 * The backend now names the cause (503 DEPOSIT_STORAGE_NOT_READY when the
 * deployment's database is behind the code). The app must pass that through as
 * something the customer can act on, instead of a generic failure or a silent
 * "checking" banner.
 */
class DepositFailureMessageTest {

    @Test
    fun storageNotReadyIsExplainedAndSaysNothingWasCharged() {
        val message = depositFailureMessage(DEPOSIT_STORAGE_NOT_READY_CODE, 503, "server text")
        assertTrue(message.contains("temporarily unavailable"))
        assertTrue(message.contains("not migrated"))
        assertTrue(message.contains(DEPOSIT_STORAGE_NOT_READY_CODE))
        assertTrue(message.contains("Nothing was charged"))
    }

    @Test
    fun knownCodesBeatTheGenericServerText() {
        assertTrue(depositFailureMessage("DEPOSITS_DISABLED", 503, "x").contains("switched off"))
        assertTrue(
            depositFailureMessage("PAYSTACK_NOT_CONFIGURED", 503, "x")
                .contains("Card payments are not configured")
        )
    }

    @Test
    fun aRefusedRecoveryExplainsThatManualReviewIsNeeded() {
        val message = depositFailureMessage(
            "RECONCILIATION_REVIEW_REQUIRED",
            409,
            "A Paystack payment exists but was not matched automatically (amount mismatch)."
        )
        assertTrue(message.contains("amount mismatch"))
        assertFalse(message.contains("Something went wrong"))
    }

    @Test
    fun unknownCodesUseTheServerMessageBecauseItIsMoreAccurate() {
        val message = depositFailureMessage("SOMETHING_ELSE", 400, "Amount must be a string.")
        assertTrue(message.contains("Amount must be a string."))
    }

    @Test
    fun missingServerTextStillProducesAUsefulStatus() {
        assertTrue(depositFailureMessage(null, 409, null).contains("already used"))
        assertTrue(depositFailureMessage(null, 429, null).contains("Too many deposit requests"))
        assertTrue(depositFailureMessage(null, 500, null).contains("500"))
    }

    @Test
    fun storageFailureNeverReadsAsAPaymentOrAProviderProblem() {
        val message = depositFailureMessage(DEPOSIT_STORAGE_NOT_READY_CODE, 503, null)
        assertFalse(message.contains("not configured"))
        assertFalse(message.contains("Paystack key"))
        assertFalse(message.lowercase().contains("paid"))
    }

    @Test
    fun bannerStopsSayingCheckingWhenTheServerRefusedAvailability() {
        val state = DepositUiState(isHistoryLoading = false)
            .applyHistoryFailure(
                depositFailureMessage(DEPOSIT_STORAGE_NOT_READY_CODE, 503, null),
                DepositErrorKind.DISABLED
            )
        val banner = depositPaymentBanner(state)
        assertTrue(banner.title.contains("unavailable"))
        assertTrue(banner.body.contains(DEPOSIT_STORAGE_NOT_READY_CODE))
        assertFalse(banner.body.contains("Checking whether"))
    }

    @Test
    fun bannerStillChecksWhileTheRequestIsInFlight() {
        val banner = depositPaymentBanner(DepositUiState(isHistoryLoading = true))
        assertTrue(banner.title.contains("checking", ignoreCase = true))
    }
}
