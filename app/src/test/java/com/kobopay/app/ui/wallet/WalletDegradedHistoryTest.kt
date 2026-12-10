package com.kobopay.app.ui.wallet

import com.kobopay.app.data.wallet.WalletApi
import com.kobopay.app.data.wallet.WalletBalanceResponse
import com.kobopay.app.data.wallet.WalletDto
import com.kobopay.app.data.wallet.WalletRepository
import com.kobopay.app.data.wallet.WalletResponse
import com.kobopay.app.data.wallet.WalletTransaction
import com.kobopay.app.data.wallet.WalletTransactionResponse
import com.kobopay.app.data.wallet.WalletTransactionsResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException

/**
 * Regression coverage for the balance/history decoupling fix:
 * a transaction-history failure must never hide the posted-ledger balance,
 * and must never surface fabricated transactions, counts or totals.
 */
class WalletDegradedHistoryTest {

    private val walletDto = WalletDto("wallet-1", "NGN", "400000", "2026-12-04T09:00:00Z")

    private val tx = WalletTransaction(
        id = "tx-1",
        reference = "ref-1",
        type = "DEPOSIT",
        description = "Verified credit",
        createdAt = "2026-12-04T10:00:00Z",
        amountKobo = "400000",
        direction = "CREDIT",
        status = "POSTED"
    )

    private enum class HistoryFailure { NONE, HTTP_500, TIMEOUT, HTTP_401 }

    private class FakeWalletApi : WalletApi {
        var walletCalls = 0
        var listCalls = 0
        var failWalletWith: IOException? = null
        var failHistoryWith: HistoryFailure = HistoryFailure.NONE

        override suspend fun wallet(): WalletResponse {
            walletCalls++
            failWalletWith?.let { throw it }
            return WalletResponse(
                WalletDto("wallet-1", "NGN", "400000", "2026-12-04T09:00:00Z")
            )
        }

        override suspend fun balance(): WalletBalanceResponse =
            WalletBalanceResponse("wallet-1", "NGN", "400000")

        override suspend fun transactions(page: Int, limit: Int): WalletTransactionsResponse {
            listCalls++
            when (failHistoryWith) {
                HistoryFailure.NONE -> Unit
                HistoryFailure.TIMEOUT -> throw IOException("timeout")
                HistoryFailure.HTTP_500 -> throw HttpException(
                    Response.error<WalletTransactionsResponse>(
                        500,
                        """{"error":{"code":"INTERNAL_ERROR","message":"Something went wrong. Please try again."}}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                )
                HistoryFailure.HTTP_401 -> throw HttpException(
                    Response.error<WalletTransactionsResponse>(
                        401,
                        """{"error":{"code":"SESSION_EXPIRED","message":"Your session has expired. Please log in again."}}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                )
            }
            return WalletTransactionsResponse(
                listOf(
                    WalletTransaction(
                        id = "tx-1",
                        reference = "ref-1",
                        type = "DEPOSIT",
                        description = "Verified credit",
                        createdAt = "2026-12-04T10:00:00Z",
                        amountKobo = "400000",
                        direction = "CREDIT",
                        status = "POSTED"
                    )
                ),
                page,
                limit,
                "1"
            )
        }

        override suspend fun transaction(transactionId: String): WalletTransactionResponse =
            WalletTransactionResponse(
                WalletTransaction(
                    id = transactionId,
                    reference = transactionId,
                    type = "DEPOSIT",
                    description = "Verified credit",
                    createdAt = "2026-12-04T10:00:00Z",
                    amountKobo = "400000",
                    direction = "CREDIT",
                    status = "POSTED"
                )
            )
    }

    private fun CoroutineScope.viewModel(api: FakeWalletApi) = WalletViewModel(
        repository = WalletRepository(api, com.google.gson.Gson()),
        dispatcher = Dispatchers.Unconfined,
        scope = this
    )

    @Test
    fun historyHttp500_keepsBalanceVisible_andReportsDegradedHistory() = runBlocking {
        val api = FakeWalletApi().apply { failHistoryWith = HistoryFailure.HTTP_500 }
        val vm = viewModel(api)

        vm.refresh()

        // Balance rendered from GET /v1/wallet — not blank, not zero.
        assertEquals("400000", vm.state.value.balanceKobo)
        assertNotNull(vm.state.value.wallet)
        assertNull(vm.state.value.errorMessage)
        assertNull(vm.state.value.errorKind)
        assertFalse(vm.state.value.isLoading)
        assertFalse(vm.state.value.isRefreshing)
        // Explicit degraded state — never a fabricated empty list or zero totals.
        assertNull(vm.state.value.snapshot)
        assertEquals(HISTORY_UNAVAILABLE_MESSAGE, vm.state.value.historyErrorMessage)
        assertTrue(vm.state.value.historyErrorRetryable)
        assertEquals(
            WalletHistoryContent.HistoryUnavailable(HISTORY_UNAVAILABLE_MESSAGE),
            vm.state.value.historyContent()
        )
    }

    @Test
    fun historyTimeout_keepsBalanceVisible_andReportsDegradedHistory() = runBlocking {
        val api = FakeWalletApi().apply { failHistoryWith = HistoryFailure.TIMEOUT }
        val vm = viewModel(api)

        vm.refresh()

        assertEquals("400000", vm.state.value.balanceKobo)
        assertNull(vm.state.value.snapshot)
        assertEquals(HISTORY_UNAVAILABLE_MESSAGE, vm.state.value.historyErrorMessage)
        assertTrue(vm.state.value.historyErrorRetryable)
    }

    @Test
    fun historyUnauthorized_isDegradedAndNotRetryable() = runBlocking {
        val api = FakeWalletApi().apply { failHistoryWith = HistoryFailure.HTTP_401 }
        val vm = viewModel(api)

        vm.refresh()

        assertEquals("400000", vm.state.value.balanceKobo)
        assertEquals(HISTORY_UNAVAILABLE_MESSAGE, vm.state.value.historyErrorMessage)
        assertFalse(vm.state.value.historyErrorRetryable)
    }

    @Test
    fun walletEndpointFailure_keepsExistingErrorHandling_andDoesNotTouchHistory() = runBlocking {
        val api = FakeWalletApi().apply { failWalletWith = IOException("offline") }
        val vm = viewModel(api)

        vm.refresh()

        assertNull(vm.state.value.balanceKobo)
        assertNull(vm.state.value.wallet)
        assertNull(vm.state.value.snapshot)
        assertEquals(OFFLINE_MESSAGE, vm.state.value.errorMessage)
        assertEquals(com.kobopay.app.ui.wallet.WalletErrorKind.OFFLINE, vm.state.value.errorKind)
        assertNull(vm.state.value.historyErrorMessage)
        assertEquals(0, api.listCalls)
    }

    @Test
    fun successfulLoad_behavesAsBefore() = runBlocking {
        val api = FakeWalletApi()
        val vm = viewModel(api)

        vm.refresh()

        assertEquals(1, api.walletCalls)
        assertEquals(1, api.listCalls)
        val snapshot = vm.state.value.snapshot
        assertNotNull(snapshot)
        assertEquals(listOf(tx), snapshot!!.transactions)
        assertEquals("1", snapshot.totalTransactions)
        assertEquals(1, snapshot.page)
        assertEquals("400000", vm.state.value.balanceKobo)
        assertNull(vm.state.value.errorMessage)
        assertNull(vm.state.value.historyErrorMessage)
        assertFalse(vm.state.value.isRetryingHistory)
        assertEquals(
            WalletHistoryContent.Transactions(listOf(tx)),
            vm.state.value.historyContent()
        )
    }

    @Test
    fun retryHistory_restoresList_withoutRereadingBalance() = runBlocking {
        val api = FakeWalletApi().apply { failHistoryWith = HistoryFailure.HTTP_500 }
        val vm = viewModel(api)
        vm.refresh()
        assertEquals(1, api.walletCalls)
        assertNull(vm.state.value.snapshot)

        api.failHistoryWith = HistoryFailure.NONE
        vm.retryHistory()

        // Independent retry: history re-fetched, balance NOT re-read.
        assertEquals(1, api.walletCalls)
        assertEquals(2, api.listCalls)
        val snapshot = vm.state.value.snapshot
        assertNotNull(snapshot)
        assertEquals(listOf(tx), snapshot!!.transactions)
        assertEquals("1", snapshot.totalTransactions)
        assertNull(vm.state.value.historyErrorMessage)
        assertFalse(vm.state.value.isRetryingHistory)
        assertEquals(
            WalletHistoryContent.Transactions(listOf(tx)),
            vm.state.value.historyContent()
        )
    }

    @Test
    fun retryHistory_whenFailurePersists_staysDegraded_withoutTouchingBalance() = runBlocking {
        val api = FakeWalletApi().apply { failHistoryWith = HistoryFailure.TIMEOUT }
        val vm = viewModel(api)
        vm.refresh()

        vm.retryHistory()

        assertEquals(1, api.walletCalls)
        assertEquals(2, api.listCalls)
        assertEquals("400000", vm.state.value.balanceKobo)
        assertNull(vm.state.value.snapshot)
        assertEquals(HISTORY_UNAVAILABLE_MESSAGE, vm.state.value.historyErrorMessage)
    }

    @Test
    fun degradedState_neverCarriesZeroBalanceOrZeroTotals() = runBlocking {
        val api = FakeWalletApi().apply { failHistoryWith = HistoryFailure.HTTP_500 }
        val vm = viewModel(api)

        vm.refresh()

        // Balance is the backend's value, never a default/zero placeholder.
        assertEquals("400000", vm.state.value.balanceKobo)
        assertEquals("400000", vm.state.value.wallet?.balanceKobo)
        // No fabricated totals, counts or transactions anywhere.
        assertNull(vm.state.value.snapshot)
        assertEquals(
            WalletHistoryContent.HistoryUnavailable(HISTORY_UNAVAILABLE_MESSAGE),
            vm.state.value.historyContent()
        )
        assertFalse(vm.state.value.historyContent() is WalletHistoryContent.Empty)
        // snapshot == null: no page/total information is fabricated anywhere.
        assertNull(vm.state.value.snapshot?.totalTransactions)
        assertNull(vm.state.value.snapshot?.transactions)
    }
}
