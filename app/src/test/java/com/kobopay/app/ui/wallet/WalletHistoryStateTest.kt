package com.kobopay.app.ui.wallet

import com.kobopay.app.data.wallet.WalletDto
import com.kobopay.app.data.wallet.WalletSnapshot
import com.kobopay.app.data.wallet.WalletTransaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WalletHistoryStateTest {
    private val wallet = WalletDto("wallet-id", "NGN", "0", "2026-01-01T00:00:00Z")

    @Test
    fun firstLoadHasLoadingState() {
        assertEquals(WalletHistoryContent.Loading, WalletUiState(isLoading = true).historyContent())
    }

    @Test
    fun failedInitialLoadHasErrorStateRatherThanEmptyState() {
        assertEquals(
            WalletHistoryContent.Error("Unable to load"),
            WalletUiState(errorMessage = "Unable to load").historyContent()
        )
    }

    @Test
    fun successfulEmptyResponseHasEmptyState() {
        val state = WalletUiState(snapshot = WalletSnapshot(wallet, emptyList(), "0", 1, 30))
        assertEquals(WalletHistoryContent.Empty, state.historyContent())
    }

    @Test
    fun transactionsStateContainsLoadedItems() {
        val transaction = WalletTransaction(
            id = "tx-id",
            reference = "tx-ref",
            type = "CREDIT",
            description = "Verified credit",
            createdAt = "2026-01-01T00:00:00Z",
            amountKobo = "100",
            direction = "CREDIT",
            status = "POSTED"
        )
        val state = WalletUiState(snapshot = WalletSnapshot(wallet, listOf(transaction), "1", 1, 30))
        assertEquals(WalletHistoryContent.Transactions(listOf(transaction)), state.historyContent())
    }

    @Test
    fun degradedHistoryStateIsExplicitlyRepresented_notAnEmptyList() {
        val state = WalletUiState(
            wallet = wallet,
            historyErrorMessage = HISTORY_UNAVAILABLE_MESSAGE,
            historyErrorRetryable = true
        )
        assertEquals(
            WalletHistoryContent.HistoryUnavailable(HISTORY_UNAVAILABLE_MESSAGE),
            state.historyContent()
        )
    }

    @Test
    fun degradedHistoryStateWinsOverBalanceErrorForTheListArea() {
        // A transient both-failed round: history notice wins; the balance error
        // still renders under the BalanceCard via state.errorMessage.
        val state = WalletUiState(
            errorMessage = "Unable to load",
            historyErrorMessage = HISTORY_UNAVAILABLE_MESSAGE,
            historyErrorRetryable = true
        )
        assertEquals(
            WalletHistoryContent.HistoryUnavailable(HISTORY_UNAVAILABLE_MESSAGE),
            state.historyContent()
        )
    }

    @Test
    fun balanceOnlyState_exposesBalanceIndependentOfHistory() {
        val state = WalletUiState(wallet = wallet, historyErrorMessage = HISTORY_UNAVAILABLE_MESSAGE)
        // No snapshot, no fabricated totals — but the backend balance is shown.
        assertNull(state.snapshot)
        assertEquals("0", state.balanceKobo)
    }
}
