package com.kobopay.app.ui.deposits

import com.kobopay.app.data.deposits.DepositResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Idempotency-attempt retention across uncertain deposit outcomes. */
class DepositAttemptRetentionTest {

    private val keyGenerator = { "dep-test-key" }

    @Test
    fun mintsAFreshAttemptWhenNoneIsInFlight() {
        val attempt = resolveDepositAttempt(null, "150000", keyGenerator)
        assertEquals(PendingDepositAttempt("150000", "dep-test-key"), attempt)
    }

    @Test
    fun reusesThePriorKeyWhileTheAmountIsUnchanged() {
        val prior = PendingDepositAttempt("150000", "dep-prior-key")
        val attempt = resolveDepositAttempt(prior, "150000", keyGenerator)
        assertEquals(prior, attempt)
    }

    @Test
    fun mintsAFreshAttemptWhenTheAmountChanged() {
        val prior = PendingDepositAttempt("150000", "dep-prior-key")
        val attempt = resolveDepositAttempt(prior, "250000", keyGenerator)
        assertEquals(PendingDepositAttempt("250000", "dep-test-key"), attempt)
    }

    @Test
    fun networkFailureKeepsTheAttempt() {
        val attempt = PendingDepositAttempt("150000", "dep-prior-key")
        val failure = DepositResult.Failure("Unable to reach KoboPay.", network = true, uncertainOutcome = true)
        assertEquals(attempt, nextDepositAttemptAfterResult(attempt, failure))
    }

    @Test
    fun serverFailureKeepsTheAttempt() {
        val attempt = PendingDepositAttempt("150000", "dep-prior-key")
        val failure = DepositResult.Failure("Deposit request failed (500).", code = "INTERNAL_ERROR", uncertainOutcome = true)
        assertEquals(attempt, nextDepositAttemptAfterResult(attempt, failure))
    }

    @Test
    fun definitiveClientFailuresClearTheAttempt() {
        val attempt = PendingDepositAttempt("150000", "dep-prior-key")
        assertNull(
            nextDepositAttemptAfterResult(
                attempt,
                DepositResult.Failure("Amount exceeds the maximum.", code = "AMOUNT_TOO_LARGE")
            )
        )
        assertNull(
            nextDepositAttemptAfterResult(
                attempt,
                DepositResult.Failure("That request was already used for a different amount.", conflict = true, code = "IDEMPOTENCY_CONFLICT")
            )
        )
        // 503 with a known fail-closed code means nothing was persisted (the
        // repository marks it certain), so the attempt may be dropped.
        assertNull(
            nextDepositAttemptAfterResult(
                attempt,
                DepositResult.Failure("Deposits are temporarily unavailable.", disabled = true, code = "DEPOSIT_STORAGE_NOT_READY")
            )
        )
        // A generic 503 is NOT definitive — the repository marks it uncertain.
        assertEquals(
            attempt,
            nextDepositAttemptAfterResult(
                attempt,
                DepositResult.Failure("Deposit request failed (503).", disabled = true, uncertainOutcome = true)
            )
        )
        assertNull(
            nextDepositAttemptAfterResult(
                attempt,
                DepositResult.Failure("Session expired.", unauthorized = true)
            )
        )
    }

    @Test
    fun applyFailureTogglesRetainedAttemptFlag() {
        val retained = DepositUiState().applyFailure("Unable to reach KoboPay.", DepositErrorKind.NETWORK, hasRetainedAttempt = true)
        assertEquals(true, retained.hasRetainedAttempt)
        val cleared = retained.applyFailure("Deposits are switched off.", DepositErrorKind.DISABLED, hasRetainedAttempt = false)
        assertEquals(false, cleared.hasRetainedAttempt)
    }
}
