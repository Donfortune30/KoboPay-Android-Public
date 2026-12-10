package com.kobopay.app.ui.wallet

import com.kobopay.app.data.wallet.WalletApi
import com.kobopay.app.data.wallet.WalletBalanceResponse
import com.kobopay.app.data.wallet.WalletDto
import com.kobopay.app.data.wallet.WalletRepository
import com.kobopay.app.data.wallet.WalletResponse
import com.kobopay.app.data.wallet.WalletTransaction
import com.kobopay.app.data.wallet.WalletTransactionResponse
import com.kobopay.app.data.wallet.WalletTransactionsResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Verifies that transaction-history degradation is isolated from transaction-detail
 * operations: a detail load failure must not clear or overwrite the degraded history state,
 * and the independently loaded balance must survive both.
 */
class WalletViewModelDetailTest {

    private val walletDto = WalletDto("wallet-1", "NGN", "400000", "2026-12-04T09:00:00Z")
    private val holdTx = WalletTransaction(
        id = "tx-hold-1",
        reference = "tx-hold-1",
        type = "WITHDRAWAL_HOLD",
        description = "Withdrawal hold",
        createdAt = "2026-12-04T10:00:00Z",
        amountKobo = "100000",
        direction = "DEBIT",
        status = "POSTED",
        displayStatus = "PROCESSING",
        withdrawalReference = "wdr_12345678",
        withdrawalStatus = "PROCESSING",
        journalRole = "HOLD"
    )

    private inner class FakeWalletApi : WalletApi {
        var walletCalls = 0
        var listCalls = 0
        var detailCalls = 0
        var failList = false
        var failDetail = false
        var detailGate: CompletableDeferred<Unit>? = null

        override suspend fun wallet(): WalletResponse {
            walletCalls++
            return WalletResponse(walletDto)
        }

        override suspend fun balance(): WalletBalanceResponse =
            WalletBalanceResponse(walletDto.id, "NGN", walletDto.balanceKobo)

        override suspend fun transactions(page: Int, limit: Int): WalletTransactionsResponse {
            listCalls++
            if (failList) throw IOException("offline")
            return WalletTransactionsResponse(listOf(holdTx), page, limit, "1")
        }

        override suspend fun transaction(transactionId: String): WalletTransactionResponse {
            detailCalls++
            detailGate?.await()
            if (failDetail) throw IOException("offline")
            return WalletTransactionResponse(holdTx.copy(id = transactionId))
        }
    }

    private fun CoroutineScope.viewModel(api: FakeWalletApi) = WalletViewModel(
        repository = WalletRepository(api, com.google.gson.Gson()),
        dispatcher = Dispatchers.Unconfined,
        scope = this
    )

    @Test
    fun concurrentWalletRefreshDoesNotStrandDetailLoading() = runBlocking {
        val api = FakeWalletApi()
        val vm = viewModel(api)
        vm.refresh()
        assertEquals(1, api.walletCalls)

        // Previously loadTransaction reused `generation`; a refresh finishing in
        // between bumped `generation` and left `detailLoading = true` forever.
        api.detailGate = CompletableDeferred()
        vm.loadTransaction("tx-hold-1")
        assertTrue(vm.state.value.detailLoading)

        vm.refresh()
        api.detailGate!!.complete(Unit)

        assertFalse("detail load must complete despite background refresh", vm.state.value.detailLoading)
        assertEquals("tx-hold-1", vm.state.value.selectedTransaction?.id)
        assertEquals("PROCESSING", vm.state.value.selectedTransaction?.authoritativeStatus())
        assertNull(vm.state.value.detailErrorMessage)
    }

    @Test
    fun detailFailureDoesNotOverwriteDegradedHistoryAndListRetryStillWorks() = runBlocking {
        val api = FakeWalletApi()
        val vm = viewModel(api)
        api.failList = true
        vm.refresh()
        // Wallet balance loads independently; history failure is a degraded state,
        // not an overall error. errorMessage stays null.
        assertNull(vm.state.value.errorMessage)
        assertEquals(HISTORY_UNAVAILABLE_MESSAGE, vm.state.value.historyErrorMessage)
        assertTrue(vm.state.value.historyErrorRetryable)
        assertEquals(walletDto.balanceKobo, vm.state.value.balanceKobo)

        api.failDetail = true
        vm.loadTransaction("tx-hold-1")
        assertFalse(vm.state.value.detailLoading)
        assertEquals(OFFLINE_MESSAGE, vm.state.value.detailErrorMessage)
        assertTrue(vm.state.value.detailErrorRetryable)
        // Degraded history state is untouched by the detail failure.
        assertEquals(HISTORY_UNAVAILABLE_MESSAGE, vm.state.value.historyErrorMessage)
        assertNull(vm.state.value.errorMessage)
        assertEquals(walletDto.balanceKobo, vm.state.value.balanceKobo)

        vm.clearDetail()
        assertNull(vm.state.value.detailErrorMessage)
        assertEquals(HISTORY_UNAVAILABLE_MESSAGE, vm.state.value.historyErrorMessage)
        assertNull(vm.state.value.errorMessage)
        assertEquals(walletDto.balanceKobo, vm.state.value.balanceKobo)
    }

    @Test
    fun clearDetailDiscardsLateInFlightDetailResponse() = runBlocking {
        val api = FakeWalletApi()
        val vm = viewModel(api)
        api.detailGate = CompletableDeferred()
        vm.loadTransaction("tx-hold-1")
        assertTrue(vm.state.value.detailLoading)

        vm.clearDetail()
        assertFalse(vm.state.value.detailLoading)
        api.detailGate!!.complete(Unit)

        assertNull("late response after leaving screen must be ignored", vm.state.value.selectedTransaction)
        assertFalse(vm.state.value.detailLoading)
    }

    @Test
    fun historyFailureDegradesHistoryButKeepsBalanceAndDetailErrorUntouched() = runBlocking {
        val api = FakeWalletApi().apply { failList = true }
        val vm = viewModel(api)

        vm.refresh()
        // Balance loaded independently; history is an explicit degraded state.
        assertEquals(HISTORY_UNAVAILABLE_MESSAGE, vm.state.value.historyErrorMessage)
        assertTrue(vm.state.value.historyErrorRetryable)
        assertNull(vm.state.value.errorMessage)
        assertEquals(walletDto.balanceKobo, vm.state.value.balanceKobo)

        // A detail-transaction failure sets detail error but does not touch history.
        api.failDetail = true
        vm.loadTransaction("tx-hold-1")
        assertFalse(vm.state.value.detailLoading)
        assertEquals(OFFLINE_MESSAGE, vm.state.value.detailErrorMessage)
        assertTrue(vm.state.value.detailErrorRetryable)
        // Degraded history state is untouched by the detail failure.
        assertEquals(HISTORY_UNAVAILABLE_MESSAGE, vm.state.value.historyErrorMessage)
        assertEquals(walletDto.balanceKobo, vm.state.value.balanceKobo)

        vm.clearDetail()
        assertNull(vm.state.value.detailErrorMessage)
        assertEquals(HISTORY_UNAVAILABLE_MESSAGE, vm.state.value.historyErrorMessage)
        assertEquals(walletDto.balanceKobo, vm.state.value.balanceKobo)
    }
}
