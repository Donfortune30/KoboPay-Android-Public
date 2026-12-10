package com.kobopay.app.ui.withdrawals

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.kobopay.app.data.withdrawals.BeneficiaryDto
import com.kobopay.app.data.withdrawals.PayoutExecutionDto
import com.kobopay.app.data.withdrawals.SandboxPayoutSummaryDto
import com.kobopay.app.data.withdrawals.WithdrawalAuditEventDto
import com.kobopay.app.data.withdrawals.WithdrawalDataSource
import com.kobopay.app.data.withdrawals.WithdrawalDto
import com.kobopay.app.data.withdrawals.WithdrawalResult
import com.kobopay.app.data.withdrawals.WithdrawalSummaryDto
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface WithdrawalDetailEvent {
    /** Notifies dashboard/wallet ViewModels after a server-confirmed change. */
    data class Updated(
        val withdrawal: WithdrawalDto,
        val summary: WithdrawalSummaryDto?
    ) : WithdrawalDetailEvent
}

data class WithdrawalDetailUiState(
    val reference: String,
    val withdrawal: WithdrawalDto? = null,
    val payout: SandboxPayoutSummaryDto? = null,
    val auditTrail: List<WithdrawalAuditEventDto> = emptyList(),
    val auditChainIntact: Boolean = false,
    val summary: WithdrawalSummaryDto? = null,
    val payoutExecution: PayoutExecutionDto? = null,
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val loadError: String? = null,
    val loadErrorKind: WithdrawalErrorKind? = null,
    val showCancelConfirmation: Boolean = false,
    val isCancelling: Boolean = false,
    val actionMessage: String? = null,
    val actionError: String? = null,
    val actionErrorCode: String? = null,
    /** Payout-queue dialog: bind a verified beneficiary and send a plain RESERVED hold for operator review. */
    val showPayoutQueue: Boolean = false,
    val payoutQueueLoading: Boolean = false,
    val payoutQueueSubmitting: Boolean = false,
    val payoutQueueBeneficiaries: List<BeneficiaryDto> = emptyList(),
    val payoutQueueSelectedBeneficiaryId: String? = null,
    val payoutQueueError: String? = null
) {
    val canCancel: Boolean
        get() = !isCancelling && isCancellableWithdrawal(withdrawal)

    /** True only for a plain RESERVED hold with no payout record yet. */
    val canQueuePayout: Boolean
        get() = !isCancelling && !payoutQueueSubmitting &&
            canQueueWithdrawalForReview(withdrawal, payout, payoutExecution)

    val isCompleted: Boolean
        get() = isCompletedWithdrawal(withdrawal)

    val sessionExpired: Boolean
        get() = loadErrorKind == WithdrawalErrorKind.SESSION_EXPIRED
}

/**
 * Receipt/detail screen state machine for one owner-scoped withdrawal reference.
 *
 * Statuses, timestamps, settlement/release journal IDs and cancellation
 * eligibility always come from the backend. Refreshing never assumes a payout
 * succeeded just because it was submitted earlier.
 */
class WithdrawalDetailViewModel(
    private val reference: String,
    private val dataSource: WithdrawalDataSource,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val scope: CoroutineScope? = null,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val maxAutoPolls: Int = DEFAULT_MAX_AUTO_POLLS,
    private val delayFn: suspend (Long) -> Unit = { delay(it) }
) : ViewModel() {

    private val _state = MutableStateFlow(WithdrawalDetailUiState(reference = reference))
    val state: StateFlow<WithdrawalDetailUiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<WithdrawalDetailEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<WithdrawalDetailEvent> = _events.asSharedFlow()

    private var generation = 0
    private var pollJob: Job? = null
    private val vmScope: CoroutineScope
        get() = scope ?: viewModelScope

    fun load() {
        if (_state.value.isLoading || _state.value.isRefreshing) return
        vmScope.launch(dispatcher) { refreshOnce() }
    }

    /**
     * One suspending read-only refresh. Uses the atomic `GET /v1/withdrawals/:ref`
     * payload (including embedded `payout` when present) and only falls back to
     * `GET /:ref/payout` when the server omitted `payout` on an active payout.
     */
    private suspend fun refreshOnce() {
        val current = _state.value
        if (current.isLoading || current.isRefreshing) return
        val hasData = current.withdrawal != null
        val requestGeneration = ++generation
        _state.update {
            it.copy(
                isLoading = !hasData,
                isRefreshing = hasData,
                loadError = null,
                loadErrorKind = null
            )
        }
        when (val result = dataSource.loadWithdrawalDetail(reference)) {
            is WithdrawalResult.Success -> if (requestGeneration == generation) {
                val detail = result.value
                val execution = detail.payoutExecution ?: _state.value.payoutExecution
                val embeddedPayout = detail.payout
                _state.update {
                    it.copy(
                        withdrawal = detail.withdrawal,
                        payout = embeddedPayout ?: it.payout,
                        auditTrail = detail.auditTrail,
                        auditChainIntact = detail.auditChainIntact,
                        summary = detail.summary ?: it.summary,
                        payoutExecution = execution,
                        isLoading = false,
                        isRefreshing = false,
                        loadError = null,
                        loadErrorKind = null
                    )
                }
                val mergedSummary = _state.value.summary
                _events.tryEmit(WithdrawalDetailEvent.Updated(detail.withdrawal, mergedSummary))
                if (embeddedPayout == null && shouldReadPayout(detail.withdrawal, execution)) {
                    mergePayoutStatus(requestGeneration)
                }
            }
            is WithdrawalResult.Failure -> if (requestGeneration == generation) {
                _state.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        loadError = result.message,
                        loadErrorKind = result.toErrorKind()
                    )
                }
            }
        }
    }

    /**
     * Bounded read-only polling while the receipt is visible (started by Compose
     * `repeatOnLifecycle(STARTED)`). Never initiates or retries a payout — only
     * GETs the authoritative status so Paystack OTP approval -> webhook/sweep
     * verification updates PROCESSING -> COMPLETED / FAILED without manual refresh.
     * Stops immediately on any terminal/released/settled/quarantined state.
     */
    fun startAutoRefresh() {
        if (pollJob?.isActive == true) return
        pollJob = vmScope.launch(dispatcher) {
            var polls = 0
            while (currentCoroutineContext().isActive && polls < maxAutoPolls) {
                val current = _state.value
                if (current.loadErrorKind == WithdrawalErrorKind.SESSION_EXPIRED) break
                val before = current.withdrawal
                if (before != null && !shouldPollWithdrawalDetail(before)) break
                if (!current.isLoading && !current.isRefreshing && !current.isCancelling) {
                    refreshOnce()
                    polls += 1
                }
                val after = _state.value.withdrawal
                if (after != null && !shouldPollWithdrawalDetail(after)) break
                if (_state.value.loadErrorKind == WithdrawalErrorKind.SESSION_EXPIRED) break
                delayFn(pollIntervalMs)
            }
        }
    }

    fun stopAutoRefresh() {
        pollJob?.cancel()
        pollJob = null
    }

    override fun onCleared() {
        stopAutoRefresh()
        super.onCleared()
    }

    private fun shouldReadPayout(
        withdrawal: WithdrawalDto,
        execution: PayoutExecutionDto?
    ): Boolean {
        if (execution?.enabled == true) return true
        return withdrawal.settlementLedgerTransactionId != null ||
            withdrawal.status.uppercase() in setOf("PROCESSING", "COMPLETED", "RECONCILIATION_REQUIRED")
    }

    /**
     * Payout detail is supplementary: a plain Phase 6A row has no payout record
     * (404) and a disabled/unmigrated 6B environment answers 503. Neither may
     * hide the authoritative withdrawal receipt.
     */
    private suspend fun mergePayoutStatus(requestGeneration: Int) {
        if (requestGeneration != generation) return
        when (val result = dataSource.loadPayoutStatus(reference)) {
            is WithdrawalResult.Success -> if (requestGeneration == generation) {
                var accepted: WithdrawalDto? = null
                var acceptedSummary: WithdrawalSummaryDto? = null
                _state.update { current ->
                    val incoming = result.value.withdrawal
                    val existing = current.withdrawal
                    // Never regress a newer authoritative status with an older payout read.
                    val acceptWithdrawal = existing == null ||
                        !isOlderTimestamp(incoming.updatedAt, existing.updatedAt)
                    if (acceptWithdrawal && incoming != existing) {
                        accepted = incoming
                        acceptedSummary = current.summary
                    }
                    current.copy(
                        withdrawal = if (acceptWithdrawal) incoming else existing,
                        payout = result.value.payout ?: current.payout,
                        payoutExecution = result.value.payoutExecution ?: current.payoutExecution
                    )
                }
                accepted?.let { updated ->
                    _events.tryEmit(WithdrawalDetailEvent.Updated(updated, acceptedSummary))
                }
            }
            is WithdrawalResult.Failure -> Unit
        }
    }

    fun requestCancel() {
        if (!_state.value.canCancel) return
        _state.update { it.copy(showCancelConfirmation = true, actionError = null, actionMessage = null) }
    }

    fun dismissCancel() {
        if (_state.value.isCancelling) return
        _state.update { it.copy(showCancelConfirmation = false) }
    }

    fun confirmCancel() {
        val current = _state.value
        if (current.isCancelling || !current.canCancel) return
        val requestGeneration = generation
        _state.update {
            it.copy(
                isCancelling = true,
                showCancelConfirmation = true,
                actionError = null,
                actionErrorCode = null,
                actionMessage = null
            )
        }
        vmScope.launch(dispatcher) {
            when (val result = dataSource.cancelWithdrawal(reference)) {
                is WithdrawalResult.Success -> if (requestGeneration == generation) {
                    val response = result.value
                    val message = when {
                        response.alreadyCancelled -> "This withdrawal was already cancelled."
                        response.withdrawal.releaseLedgerTransactionId != null ->
                            "Withdrawal cancelled. The held amount was returned to your available balance."
                        else -> "Withdrawal cancelled. No funds were held."
                    }
                    _state.update {
                        it.copy(
                            withdrawal = response.withdrawal,
                            summary = response.summary ?: it.summary,
                            payoutExecution = response.payoutExecution ?: it.payoutExecution,
                            isCancelling = false,
                            showCancelConfirmation = false,
                            actionMessage = message
                        )
                    }
                    _events.tryEmit(
                        WithdrawalDetailEvent.Updated(response.withdrawal, response.summary)
                    )
                    // Reload audit trail so the receipt timeline includes FUNDS_RELEASED.
                    reloadAfterCancel(requestGeneration)
                }
                is WithdrawalResult.Failure -> if (requestGeneration == generation) {
                    _state.update {
                        it.copy(
                            isCancelling = false,
                            showCancelConfirmation = false,
                            actionError = result.message,
                            actionErrorCode = result.code
                        )
                    }
                    if (
                        result.code in setOf(
                            "WITHDRAWAL_NOT_CANCELLABLE",
                            "WITHDRAWAL_STATE_ERROR",
                            "WITHDRAWAL_NOT_FOUND"
                        ) || result.uncertainOutcome
                    ) {
                        // Server state may have moved on (or commit outcome is uncertain): re-read status.
                        load()
                    }
                }
            }
        }
    }

    fun requestPayoutQueue() {
        if (!_state.value.canQueuePayout) return
        _state.update {
            it.copy(
                showPayoutQueue = true,
                payoutQueueLoading = true,
                payoutQueueSubmitting = false,
                payoutQueueBeneficiaries = emptyList(),
                payoutQueueSelectedBeneficiaryId = null,
                payoutQueueError = null
            )
        }
        val requestGeneration = generation
        vmScope.launch(dispatcher) {
            when (val result = dataSource.loadBeneficiaries()) {
                is WithdrawalResult.Success -> if (requestGeneration == generation) {
                    val selectable = result.value.beneficiaries.filter { isBeneficiarySelectable(it) }
                    val preselect = defaultPayoutQueueBeneficiary(
                        selectable,
                        _state.value.withdrawal?.destination
                    )
                    _state.update {
                        it.copy(
                            payoutQueueLoading = false,
                            payoutQueueBeneficiaries = selectable,
                            payoutQueueSelectedBeneficiaryId = preselect?.id,
                            payoutQueueError = if (selectable.isEmpty()) {
                                "No verified beneficiaries. Add and verify one before queueing this payout."
                            } else {
                                null
                            }
                        )
                    }
                }
                is WithdrawalResult.Failure -> if (requestGeneration == generation) {
                    _state.update {
                        it.copy(payoutQueueLoading = false, payoutQueueError = result.message)
                    }
                }
            }
        }
    }

    fun dismissPayoutQueue() {
        if (_state.value.payoutQueueSubmitting) return
        _state.update { it.copy(showPayoutQueue = false, payoutQueueError = null) }
    }

    fun selectPayoutQueueBeneficiary(beneficiaryId: String) {
        _state.update {
            if (it.payoutQueueSubmitting) it
            else it.copy(payoutQueueSelectedBeneficiaryId = beneficiaryId, payoutQueueError = null)
        }
    }

    /**
     * Binds the selected verified beneficiary to this held withdrawal and sends
     * it for operator payout review. The customer NEVER triggers a provider
     * dispatch here — operators authorize every payout with their own OTPs.
     */
    fun confirmPayoutQueue() {
        val current = _state.value
        if (current.payoutQueueSubmitting || !current.showPayoutQueue) return
        val beneficiaryId = current.payoutQueueSelectedBeneficiaryId
        if (beneficiaryId == null) {
            _state.update { it.copy(payoutQueueError = "Select a verified beneficiary first.") }
            return
        }
        val requestGeneration = generation
        _state.update { it.copy(payoutQueueSubmitting = true, payoutQueueError = null) }
        vmScope.launch(dispatcher) {
            when (val result = dataSource.initiatePayout(reference, beneficiaryId)) {
                is WithdrawalResult.Success -> if (requestGeneration == generation) {
                    val response = result.value
                    val message = if (response.withdrawal.status.equals("PROCESSING", ignoreCase = true)) {
                        "Sent for payout review. An operator authorizes every payout — " +
                            "nothing moves until then."
                    } else {
                        "Payout request updated. The receipt shows the latest status."
                    }
                    _state.update {
                        it.copy(
                            withdrawal = response.withdrawal,
                            summary = response.summary ?: it.summary,
                            payout = response.payout ?: it.payout,
                            payoutExecution = response.payoutExecution ?: it.payoutExecution,
                            showPayoutQueue = false,
                            payoutQueueSubmitting = false,
                            payoutQueueError = null,
                            actionMessage = message
                        )
                    }
                    _events.tryEmit(
                        WithdrawalDetailEvent.Updated(response.withdrawal, response.summary)
                    )
                    // Re-read so the audit trail and receipt reflect the queued attempt.
                    reloadAfterCancel(requestGeneration)
                }
                is WithdrawalResult.Failure -> if (requestGeneration == generation) {
                    _state.update {
                        it.copy(payoutQueueSubmitting = false, payoutQueueError = result.message)
                    }
                    if (
                        result.uncertainOutcome ||
                        result.code in setOf(
                            "WITHDRAWAL_STATE_ERROR",
                            "WITHDRAWAL_NOT_FOUND",
                            "BENEFICIARY_STATE_ERROR",
                            "BENEFICIARY_VERIFICATION_EXPIRED",
                            "BENEFICIARY_INACTIVE",
                            "BENEFICIARY_NOT_FOUND"
                        )
                    ) {
                        // Server state may have moved on (or outcome is unknown): re-read.
                        load()
                    }
                }
            }
        }
    }

    private suspend fun reloadAfterCancel(requestGeneration: Int) {
        if (requestGeneration != generation) return
        when (val result = dataSource.loadWithdrawalDetail(reference)) {
            is WithdrawalResult.Success -> if (requestGeneration == generation) {
                _state.update {
                    it.copy(
                        withdrawal = result.value.withdrawal,
                        auditTrail = result.value.auditTrail,
                        auditChainIntact = result.value.auditChainIntact,
                        summary = result.value.summary ?: it.summary
                    )
                }
            }
            is WithdrawalResult.Failure -> Unit
        }
    }

    fun clearActionMessages() {
        _state.update { it.copy(actionMessage = null, actionError = null, actionErrorCode = null) }
    }

    private companion object {
        const val DEFAULT_POLL_INTERVAL_MS = 5_000L
        const val DEFAULT_MAX_AUTO_POLLS = 120
    }
}

private fun isOlderTimestamp(candidate: String, reference: String): Boolean {
    val candidateInstant = runCatching { java.time.Instant.parse(candidate) }.getOrNull()
        ?: runCatching { java.time.OffsetDateTime.parse(candidate).toInstant() }.getOrNull()
        ?: return false
    val referenceInstant = runCatching { java.time.Instant.parse(reference) }.getOrNull()
        ?: runCatching { java.time.OffsetDateTime.parse(reference).toInstant() }.getOrNull()
        ?: return false
    return candidateInstant.isBefore(referenceInstant)
}

class WithdrawalDetailViewModelFactory(
    private val reference: String,
    private val dataSource: WithdrawalDataSource
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        WithdrawalDetailViewModel(reference, dataSource) as T
}
