package com.kobopay.app.ui.wallet

import com.kobopay.app.data.wallet.WalletDto
import com.kobopay.app.data.wallet.WalletSnapshot
import com.kobopay.app.data.wallet.WalletTransaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletUxTest {

    private val wallet = WalletDto("wallet-id", "NGN", "250000", "2026-01-01T00:00:00Z")

    private fun transaction(
        id: String,
        reference: String,
        description: String,
        direction: String = "CREDIT",
        amountKobo: String = "10000",
        status: String = "POSTED"
    ) = WalletTransaction(
        id = id,
        reference = reference,
        type = if (direction == "CREDIT") "DEPOSIT" else "WITHDRAWAL",
        description = description,
        createdAt = "2026-04-05T14:07:00Z",
        amountKobo = amountKobo,
        direction = direction,
        status = status
    )

    private val credit = transaction("tx-1", "KPY-DEP-0001", "Opening ledger credit")
    private val debit = transaction(
        "tx-2",
        "KPY-WDR-0002",
        "Sandbox withdrawal",
        direction = "DEBIT",
        amountKobo = "2500"
    )
    private val all = listOf(credit, debit)

    // ---------- search ----------

    @Test
    fun searchMatchesReferenceIgnoringCase() {
        assertEquals(listOf(credit), filterTransactions(all, "kpy-dep-0001"))
    }

    @Test
    fun searchMatchesDescription() {
        assertEquals(listOf(debit), filterTransactions(all, "withdrawal"))
    }

    @Test
    fun searchIgnoresSurroundingWhitespace() {
        assertEquals(listOf(credit), filterTransactions(all, "  0001  "))
    }

    @Test
    fun blankQueryKeepsEveryTransactionInBackendOrder() {
        assertEquals(all, filterTransactions(all, ""))
        assertEquals(all, filterTransactions(all, "   "))
    }

    @Test
    fun searchWithNoMatchesReturnsEmptyList() {
        assertTrue(filterTransactions(all, "no-such-reference").isEmpty())
    }

    @Test
    fun searchDoesNotMatchOnUnrelatedFields() {
        // "DEPOSIT" is the transaction type, not the reference or description.
        assertTrue(filterTransactions(listOf(credit), "DEPOSIT").isEmpty())
    }

    // ---------- history state ----------

    @Test
    fun stateWithQueryAndNoMatchesReportsNoMatchesRatherThanEmpty() {
        val state = WalletUiState(
            snapshot = WalletSnapshot(wallet, all, "2", 1, 30),
            searchQuery = "zzz"
        )
        assertEquals(WalletHistoryContent.NoMatches("zzz"), state.historyContent())
    }

    @Test
    fun stateWithQueryReportsOnlyMatchingTransactions() {
        val state = WalletUiState(
            snapshot = WalletSnapshot(wallet, all, "2", 1, 30),
            searchQuery = "opening"
        )
        assertEquals(
            WalletHistoryContent.Transactions(listOf(credit)),
            state.historyContent()
        )
    }

    @Test
    fun genuinelyEmptyHistoryStillReportsEmptyEvenWithQuery() {
        val state = WalletUiState(
            snapshot = WalletSnapshot(wallet, emptyList(), "0", 1, 30),
            searchQuery = "anything"
        )
        assertEquals(WalletHistoryContent.Empty, state.historyContent())
    }

    @Test
    fun loadedHistoryWithBlankQueryIsUnchanged() {
        val state = WalletUiState(snapshot = WalletSnapshot(wallet, all, "2", 1, 30))
        assertEquals(WalletHistoryContent.Transactions(all), state.historyContent())
    }

    // ---------- error handling ----------

    @Test
    fun unauthorizedFailureIsSessionExpiryAndIsNotRetryable() {
        val failure = walletFailure("anything", unauthorized = true, network = false)
        assertEquals(WalletErrorKind.SESSION_EXPIRED, failure.kind)
        assertEquals(SESSION_EXPIRED_MESSAGE, failure.message)
        assertFalse(failure.canRetry)
    }

    @Test
    fun transportFailureIsOfflineAndRetryable() {
        val failure = walletFailure("socket closed", unauthorized = false, network = true)
        assertEquals(WalletErrorKind.OFFLINE, failure.kind)
        assertEquals(OFFLINE_MESSAGE, failure.message)
        assertTrue(failure.canRetry)
    }

    @Test
    fun serverFailureKeepsBackendMessageAndIsRetryable() {
        val failure = walletFailure("Wallet request failed (500).", unauthorized = false, network = false)
        assertEquals(WalletErrorKind.SERVER, failure.kind)
        assertEquals("Wallet request failed (500).", failure.message)
        assertTrue(failure.canRetry)
    }

    @Test
    fun blankServerMessageFallsBackToGenericCopy() {
        val failure = walletFailure("   ", unauthorized = false, network = false)
        assertEquals(GENERIC_WALLET_MESSAGE, failure.message)
    }

    @Test
    fun sessionExpiryWinsOverTransportFlags() {
        val failure = walletFailure("offline", unauthorized = true, network = true)
        assertEquals(WalletErrorKind.SESSION_EXPIRED, failure.kind)
    }

    @Test
    fun stateExposesSessionExpiryFlag() {
        val state = WalletUiState(
            errorMessage = SESSION_EXPIRED_MESSAGE,
            errorKind = WalletErrorKind.SESSION_EXPIRED,
            errorRetryable = false
        )
        assertTrue(state.sessionExpired)
        assertFalse(WalletUiState(errorKind = WalletErrorKind.OFFLINE).sessionExpired)
    }

    // ---------- labels ----------

    @Test
    fun directionLabelsAreHumanReadable() {
        assertEquals("Credit", directionLabel("CREDIT"))
        assertEquals("Debit", directionLabel("debit"))
        assertEquals("Entry", directionLabel("ADJUSTMENT"))
    }

    @Test
    fun amountsAreSignedByDirection() {
        assertEquals("+₦100.00", signedAmountLabel("10000", "CREDIT"))
        assertEquals("−₦25.00", signedAmountLabel("2500", "DEBIT"))
        assertEquals("₦25.00", signedAmountLabel("2500", "UNKNOWN"))
    }

    @Test
    fun amountsUseIntegerKoboWithoutRounding() {
        assertEquals("+₦9,007,199,254,740.99", signedAmountLabel("900719925474099", "CREDIT"))
        assertEquals("−₦0.01", signedAmountLabel("1", "DEBIT"))
    }

    @Test
    fun statusLabelIsHumanReadableAndOnlyUnusualStatusesSurface() {
        assertEquals("Posted", statusLabel("POSTED"))
        assertEquals("Reversed", statusLabel("REVERSED"))
        assertFalse(isUnusualStatus("posted"))
        assertTrue(isUnusualStatus("REVERSED"))
    }

    @Test
    fun creditDirectionIsDetectedCaseInsensitively() {
        assertTrue(isCreditDirection("credit"))
        assertFalse(isCreditDirection("DEBIT"))
    }

    @Test
    fun queryNormalisationTrimsButPreservesCharacters() {
        assertEquals("KPY-001", normalizeWalletQuery("  KPY-001 "))
    }
}
