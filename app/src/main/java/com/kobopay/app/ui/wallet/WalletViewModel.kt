package com.kobopay.app.ui.wallet

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.kobopay.app.data.wallet.WalletDto
import com.kobopay.app.data.wallet.WalletRepository
import com.kobopay.app.data.wallet.WalletResult
import com.kobopay.app.data.wallet.WalletSnapshot
import com.kobopay.app.data.wallet.WalletTransaction
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Wallet screen state. Every value shown to the customer comes from the backend;
 * the app never computes or simulates a balance.
 */
data class WalletUiState(
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val errorMessage: String? = null,
    val errorKind: WalletErrorKind? = null,
    val errorRetryable: Boolean = false,
    val infoMessage: String? = null,
    val deletingWithdrawalReference: String? = null,
    val deleteErrorMessage: String? = null,
    /**
     * Last successfully retrieved balance, independent of transaction history.
     * Non-null exactly when `GET /v1/wallet` succeeded at least once this session.
     */
    val wallet: WalletDto? = null,
    /** Non-blocking degraded notice: balance loaded, history retrieval failed. */
    val historyErrorMessage: String? = null,
    val historyErrorRetryable: Boolean = false,
    val isRetryingHistory: Boolean = false,
    val snapshot: WalletSnapshot? = null,
    val selectedTransaction: WalletTransaction? = null,
    val detailLoading: Boolean = false,
    /** Detail-only error state, kept separate so opening a receipt never clobbers the wallet list error. */
    val detailErrorMessage: String? = null,
    val detailErrorRetryable: Boolean = false,
    val searchQuery: String = ""
) {
    /** True when the customer must sign in again before anything can load. */
    val sessionExpired: Boolean get() = errorKind == WalletErrorKind.SESSION_EXPIRED

    /**
     * Balance to show on screen. Backed by the independent `GET /v1/wallet`
     * read, so it survives a transaction-history failure. Never fabricated.
     */
    val balanceKobo: String? get() = snapshot?.wallet?.balanceKobo ?: wallet?.balanceKobo
}

sealed interface WalletHistoryContent {
    data object Loading : WalletHistoryContent
    data object Empty : WalletHistoryContent
    data class NoMatches(val query: String) : WalletHistoryContent
    data class Error(val message: String) : WalletHistoryContent
    /** Balance is valid; the transaction list could not be retrieved. Retryable independently. */
    data class HistoryUnavailable(val message: String) : WalletHistoryContent
    data class Transactions(val items: List<WalletTransaction>) : WalletHistoryContent
}

fun WalletUiState.historyContent(): WalletHistoryContent {
    val current = snapshot
    val degradedHistory = historyErrorMessage
    if (current == null) {
        return when {
            // Degraded state beats the balance error and the spinner: the
            // balance is still usable, only history is missing.
            degradedHistory != null && !isLoading -> WalletHistoryContent.HistoryUnavailable(degradedHistory)
            errorMessage != null && !isLoading -> WalletHistoryContent.Error(errorMessage)
            else -> WalletHistoryContent.Loading
        }
    }
    if (current.transactions.isEmpty()) return WalletHistoryContent.Empty
    val visible = filterTransactions(current.transactions, searchQuery)
    if (visible.isEmpty()) return WalletHistoryContent.NoMatches(normalizeWalletQuery(searchQuery))
    return WalletHistoryContent.Transactions(visible)
}

class WalletViewModel(
    private val repository: WalletRepository,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    scope: CoroutineScope? = null
) : ViewModel() {
    private val _state = MutableStateFlow(WalletUiState())
    val state: StateFlow<WalletUiState> = _state.asStateFlow()
    private var generation = 0
    private var detailGeneration = 0
    private val vmScope: CoroutineScope = scope ?: viewModelScope

    /**
     * Reload of balance plus first history page. The two reads are INDEPENDENT:
     * a history failure never blanks a successfully retrieved balance. The
     * previous values are kept on screen while refreshing so the customer never
     * sees a blank balance.
     */
    fun refresh() {
        val requestGeneration = ++generation
        val hasBalance = _state.value.wallet != null || _state.value.snapshot != null
        _state.update {
            it.copy(
                isLoading = !hasBalance,
                isRefreshing = hasBalance,
                isLoadingMore = false,
                errorMessage = null,
                errorKind = null,
                errorRetryable = false,
                infoMessage = null,
                historyErrorMessage = null,
                historyErrorRetryable = false,
                isRetryingHistory = false
            )
        }
        vmScope.launch(dispatcher) {
            when (val walletResult = repository.loadWallet()) {
                is WalletResult.Failure -> if (requestGeneration == generation) {
                    // Balance read failed: keep any prior balance/history on
                    // screen, surface the existing overall error state.
                    val failure = walletFailure(walletResult.message, walletResult.unauthorized, walletResult.network)
                    _state.update {
                        it.copy(
                            isLoading = false,
                            isRefreshing = false,
                            isLoadingMore = false,
                            errorMessage = failure.message,
                            errorKind = failure.kind,
                            errorRetryable = failure.canRetry
                        )
                    }
                }
                is WalletResult.Success -> {
                    val wallet = walletResult.value
                    when (val history = repository.transactions(page = 1, limit = WalletRepository.HISTORY_PAGE_SIZE)) {
                        is WalletResult.Success -> if (requestGeneration == generation) _state.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                isLoadingMore = false,
                                wallet = wallet,
                                snapshot = WalletSnapshot(wallet, history.value.transactions, history.value.total, history.value.page, history.value.limit),
                                errorMessage = null,
                                errorKind = null,
                                errorRetryable = false,
                                infoMessage = null,
                                historyErrorMessage = null,
                                historyErrorRetryable = false,
                                isRetryingHistory = false
                            )
                        }
                        is WalletResult.Failure -> if (requestGeneration == generation) {
                            // Balance is valid; only the history list degrades. Never
                            // fabricate transactions, counts or totals for it.
                            _state.update {
                                it.copy(
                                    isLoading = false,
                                    isRefreshing = false,
                                    isLoadingMore = false,
                                    wallet = wallet,
                                    snapshot = null,
                                    errorMessage = null,
                                    errorKind = null,
                                    errorRetryable = false,
                                    infoMessage = null,
                                    historyErrorMessage = HISTORY_UNAVAILABLE_MESSAGE,
                                    historyErrorRetryable = !history.unauthorized,
                                    isRetryingHistory = false
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Retry ONLY the transaction-history read. Never re-reads the balance; a
     * balance already on screen stays untouched. On success the list is
     * repopulated from the backend — no fabricated values ever appear.
     *
     * Bumps [generation] so a concurrent `refresh()` cannot collide with this
     * request: whichever operation started last wins, and stale in-flight
     * results are discarded by the generation check.
     */
    fun retryHistory() {
        val current = _state.value
        val wallet = current.snapshot?.wallet ?: current.wallet
        if (wallet == null) {
            // No balance at all yet: a standalone history retry is meaningless,
            // run the full load instead.
            refresh()
            return
        }
        if (current.isRetryingHistory) return
        val requestGeneration = ++generation
        _state.update {
            it.copy(
                isRetryingHistory = true,
                historyErrorMessage = null,
                historyErrorRetryable = false
            )
        }
        vmScope.launch(dispatcher) {
            when (val result = repository.transactions(page = 1, limit = WalletRepository.HISTORY_PAGE_SIZE)) {
                is WalletResult.Success -> if (requestGeneration == generation) _state.update {
                    it.copy(
                        isRetryingHistory = false,
                        wallet = wallet,
                        snapshot = WalletSnapshot(wallet, result.value.transactions, result.value.total, result.value.page, result.value.limit),
                        historyErrorMessage = null,
                        historyErrorRetryable = false
                    )
                }
                is WalletResult.Failure -> if (requestGeneration == generation) {
                    _state.update {
                        it.copy(
                            isRetryingHistory = false,
                            snapshot = null,
                            historyErrorMessage = HISTORY_UNAVAILABLE_MESSAGE,
                            historyErrorRetryable = !result.unauthorized
                        )
                    }
                }
            }
        }
    }

    /** Search runs over already loaded pages; it never triggers a fake result set. */
    fun onSearchQueryChange(query: String) {
        _state.update { it.copy(searchQuery = query) }
    }

    fun clearSearch() {
        _state.update { it.copy(searchQuery = "") }
    }

    fun retry() {
        refresh()
    }

    fun loadNextPage() {
        val current = _state.value.snapshot ?: return
        val total = current.totalTransactions.toLongOrNull() ?: return
        if (_state.value.isLoadingMore || current.transactions.size.toLong() >= total) return
        val requestGeneration = generation
        val nextPage = current.page + 1
        val pageLimit = current.pageSize
        _state.update { it.copy(isLoadingMore = true, historyErrorMessage = null, historyErrorRetryable = false) }
        vmScope.launch(dispatcher) {
            when (val result = repository.transactions(nextPage, pageLimit)) {
                is WalletResult.Success -> if (requestGeneration == generation) _state.update { state ->
                    val prior = state.snapshot ?: return@update state.copy(isLoadingMore = false)
                    state.copy(
                        isLoadingMore = false,
                        snapshot = prior.copy(
                            transactions = (prior.transactions + result.value.transactions).distinctBy { tx -> tx.id },
                            totalTransactions = result.value.total,
                            page = result.value.page,
                            pageSize = result.value.limit
                        ),
                        historyErrorMessage = null,
                        historyErrorRetryable = false
                    )
                }
                is WalletResult.Failure -> if (requestGeneration == generation) {
                    // Older pages are a history concern: the already loaded list
                    // and the balance stay intact; the notice is non-blocking.
                    _state.update {
                        it.copy(
                            isLoadingMore = false,
                            historyErrorMessage = HISTORY_UNAVAILABLE_MESSAGE,
                            historyErrorRetryable = !result.unauthorized
                        )
                    }
                }
            }
        }
    }

    /**
     * Loads one ledger transaction for the detail sheet. Uses its OWN monotonic
     * generation: a background wallet list/balance refresh must never invalidate
     * an in-flight detail load and strand `detailLoading = true` forever.
     */
    fun loadTransaction(id: String) {
        val requestGeneration = ++detailGeneration
        _state.update {
            it.copy(
                detailLoading = true,
                detailErrorMessage = null,
                detailErrorRetryable = false,
                selectedTransaction = null
            )
        }
        vmScope.launch(dispatcher) {
            when (val result = repository.transaction(id)) {
                is WalletResult.Success -> if (requestGeneration == detailGeneration) _state.update {
                    it.copy(
                        detailLoading = false,
                        selectedTransaction = result.value,
                        detailErrorMessage = null,
                        detailErrorRetryable = false
                    )
                }
                is WalletResult.Failure -> if (requestGeneration == detailGeneration) {
                    val failure = walletFailure(result.message, result.unauthorized, result.network)
                    _state.update {
                        it.copy(
                            detailLoading = false,
                            detailErrorMessage = failure.message,
                            detailErrorRetryable = failure.canRetry
                        )
                    }
                }
            }
        }
    }

    /**
     * Deletes a FAILED/EXPIRED withdrawal by server reference. On success the
     * caller removes the transaction from the local list immediately. Server
     * enforces eligibility, ownership, and soft-delete (audit-preserving).
     */
    fun deleteWithdrawal(withdrawalReference: String) {
        deleteTransaction(withdrawalReference, isWithdrawal = true)
    }

    /** Soft-deletes a customer-owned FAILED/EXPIRED deposit or withdrawal. */
    fun deleteDeposit(depositReference: String) {
        deleteTransaction(depositReference, isWithdrawal = false)
    }

    private fun deleteTransaction(reference: String, isWithdrawal: Boolean) {
        val current = _state.value
        if (current.deletingWithdrawalReference != null) return
        val requestGeneration = generation
        _state.update {
            it.copy(
                deletingWithdrawalReference = reference,
                deleteErrorMessage = null
            )
        }
        vmScope.launch(dispatcher) {
            when (
                val result = if (isWithdrawal) {
                    repository.deleteWithdrawal(reference)
                } else {
                    repository.deleteDeposit(reference)
                }
            ) {
                is WalletResult.Success -> if (requestGeneration == generation) _state.update {
                    it.copy(
                        deletingWithdrawalReference = null,
                        deleteErrorMessage = null
                    )
                }
                is WalletResult.Failure -> if (requestGeneration == generation) {
                    _state.update {
                        it.copy(
                            deletingWithdrawalReference = null,
                            deleteErrorMessage = result.message
                        )
                    }
                }
            }
        }
    }

    fun clearDetail() {
        detailGeneration++
        _state.update {
            it.copy(
                selectedTransaction = null,
                detailLoading = false,
                detailErrorMessage = null,
                detailErrorRetryable = false
            )
        }
    }

    fun reset() {
        generation++
        detailGeneration++
        _state.value = WalletUiState()
    }
}

class WalletViewModelFactory(private val repository: WalletRepository) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = WalletViewModel(repository) as T
}
