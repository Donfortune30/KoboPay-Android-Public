package com.kobopay.app.ui.deposits

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.kobopay.app.data.deposits.DepositDataSource
import com.kobopay.app.data.deposits.DepositResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Deposit intent screen state machine.
 *
 * The customer may ask KoboPay to record a deposit intent; the app never claims
 * the deposit is funded, never shows a new balance and never retries silently.
 */
class DepositViewModel(
    private val repository: DepositDataSource,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle()
) : ViewModel() {

    private val _state = MutableStateFlow(
        DepositUiState(hasRetainedAttempt = readAttempt() != null)
    )
    val state: StateFlow<DepositUiState> = _state.asStateFlow()

    fun onAmountChange(value: String) {
        // Keep the field editable while submitting is impossible; clear stale errors.
        _state.update {
            it.copy(amountInput = value, amountError = null, submitError = null, submitErrorKind = null)
        }
    }

    /** Called when the signed-in customer changes so no stale intent is shown. */
    fun reset() {
        // The retained idempotency key belongs to the previous customer — drop it.
        clearAttempt()
        _state.value = DepositUiState()
    }

    fun clearMessages() {
        _state.update { it.copy(amountError = null, submitError = null, submitErrorKind = null) }
    }

    /** Resets the visible receipt when leaving the screen so a stale success never lingers. */
    fun clearReceipt() {
        _state.update { it.copy(receipt = null) }
    }

    fun submit() {
        if (_state.value.isSubmitting) return
        val validation = validateDepositAmount(_state.value.amountInput)
        if (validation is DepositAmountValidation.Invalid) {
            _state.update {
                it.copy(amountError = validation.message, submitError = null, submitErrorKind = null)
            }
            return
        }
        val amountKobo = (validation as DepositAmountValidation.Valid).amountKobo
        // Reuse the in-flight attempt's key while the outcome may be unknown, so
        // a retry cannot create a duplicate intent (mirrors the withdrawal flow).
        val attempt = resolveDepositAttempt(prior = readAttempt(), amountKobo = amountKobo)
        writeAttempt(attempt)
        when (val submission = _state.value.beginSubmit(idempotencyKey = attempt.idempotencyKey)) {
            is DepositSubmission.Rejected -> _state.value = submission.state
            is DepositSubmission.Ready -> {
                _state.value = submission.state.copy(hasRetainedAttempt = true)
                viewModelScope.launch {
                    when (val result = repository.createDeposit(submission.request)) {
                        is DepositResult.Success -> {
                            writeAttempt(null)
                            _state.update { it.applyCreated(result.value) }
                        }
                        is DepositResult.Failure -> {
                            val nextAttempt = nextDepositAttemptAfterResult(attempt, result)
                            writeAttempt(nextAttempt)
                            _state.update {
                                it.applyFailure(
                                    result.message,
                                    result.toErrorKind(),
                                    hasRetainedAttempt = nextAttempt != null
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Asks the backend to open a Paystack sandbox checkout for the intent on
     * screen. The device never builds the URL and never decides that a payment
     * succeeded — it only opens what the backend signed off on.
     */
    fun startCheckout() {
        val current = _state.value
        val reference = current.receipt?.reference ?: return
        if (current.isStartingCheckout || current.awaitingCheckoutReturn) return
        _state.value = current.beginCheckout()
        viewModelScope.launch {
            when (val result = repository.startCheckout(reference)) {
                is DepositResult.Success -> _state.update { current ->
                    // A checkout response must never be able to crash the screen,
                    // whatever shape it arrives in.
                    runCatching { current.applyCheckout(result.value) }
                        .getOrElse { current.applyCheckoutFailure(CHECKOUT_RESPONSE_UNREADABLE) }
                }
                is DepositResult.Failure -> {
                    _state.update { it.applyCheckoutFailure(result.message) }
                    // 503 PAYSTACK_NOT_CONFIGURED means this backend process has
                    // no usable key: re-read the server's own availability so the
                    // banner reports the backend's reason instead of a stale one.
                    if (result.disabled || result.code == "DEPOSIT_STORAGE_NOT_READY") loadHistory()
                }
            }
        }
    }

    /** Called when the customer comes back from the Paystack hosted checkout. */
    fun refreshAfterCheckout() {
        val reference = _state.value.receipt?.reference ?: return
        if (_state.value.isVerifying) return
        _state.value = _state.value.beginVerification()
        viewModelScope.launch {
            when (val result = repository.verifyDeposit(reference)) {
                is DepositResult.Success -> _state.update {
                    it.applyVerification(
                        DepositVerificationResult(
                            deposit = result.value.deposit,
                            credited = result.value.credited,
                            paymentNotice = PaymentInitiationNotice.from(result.value.paymentInitiation),
                            verification = result.value.verification,
                            providerStatus = result.value.providerStatus,
                            reason = result.value.reason
                        )
                    )
                }
                is DepositResult.Failure -> _state.update { it.applyVerificationFailure(result.message) }
            }
        }
    }

    /** Refuses to open anything that is not a Paystack HTTPS checkout. */
    fun rejectCheckoutReference() {
        _state.update { it.applyCheckoutFailure(UNSAFE_CHECKOUT_URL) }
    }

    /** The device has no browser/intent handler for the checkout URL. */
    fun reportCheckoutLaunchFailure() {
        _state.update { it.applyCheckoutLaunchFailure() }
    }

    fun loadHistory() {
        if (_state.value.isHistoryLoading) return
        _state.update { it.copy(isHistoryLoading = true, historyError = null) }
        viewModelScope.launch {
            when (val result = repository.depositHistory()) {
                is DepositResult.Success -> _state.update {
                    it.applyHistory(result.value.deposits, result.value.paymentInitiation)
                }
                is DepositResult.Failure -> _state.update {
                    it.applyHistoryFailure(result.message, result.toErrorKind())
                }
            }
        }
    }

    private fun DepositResult.Failure.toErrorKind(): DepositErrorKind = when {
        unauthorized -> DepositErrorKind.SESSION_EXPIRED
        network -> DepositErrorKind.NETWORK
        conflict -> DepositErrorKind.CONFLICT
        disabled -> DepositErrorKind.DISABLED
        else -> DepositErrorKind.SERVER
    }

    private fun readAttempt(): PendingDepositAttempt? {
        val amountKobo = savedStateHandle.get<String>(KEY_ATTEMPT_AMOUNT) ?: return null
        val key = savedStateHandle.get<String>(KEY_ATTEMPT_IDEMPOTENCY) ?: return null
        return PendingDepositAttempt(amountKobo, key)
    }

    private fun writeAttempt(attempt: PendingDepositAttempt?) {
        if (attempt == null) {
            clearAttempt()
            return
        }
        savedStateHandle[KEY_ATTEMPT_AMOUNT] = attempt.amountKobo
        savedStateHandle[KEY_ATTEMPT_IDEMPOTENCY] = attempt.idempotencyKey
        _state.update { it.copy(hasRetainedAttempt = true) }
    }

    private fun clearAttempt() {
        savedStateHandle.remove<String>(KEY_ATTEMPT_AMOUNT)
        savedStateHandle.remove<String>(KEY_ATTEMPT_IDEMPOTENCY)
        _state.update { it.copy(hasRetainedAttempt = false) }
    }

    private companion object {
        const val KEY_ATTEMPT_AMOUNT = "dep_attempt_amount"
        const val KEY_ATTEMPT_IDEMPOTENCY = "dep_attempt_idempotency"
    }
}

class DepositViewModelFactory(private val repository: DepositDataSource) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = DepositViewModel(repository) as T

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
        DepositViewModel(
            repository = repository,
            savedStateHandle = extras.createSavedStateHandle()
        ) as T
}
