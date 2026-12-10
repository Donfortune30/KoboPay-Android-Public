package com.kobopay.app.ui.withdrawals

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.kobopay.app.data.withdrawals.AccountVerificationDto
import com.kobopay.app.data.withdrawals.BankDto
import com.kobopay.app.data.withdrawals.BeneficiaryDto
import com.kobopay.app.data.withdrawals.CreateWithdrawalRequest
import com.kobopay.app.data.withdrawals.PayoutExecutionDto
import com.kobopay.app.data.withdrawals.WithdrawalDestinationInput
import com.kobopay.app.data.withdrawals.SandboxPayoutSummaryDto
import com.kobopay.app.data.withdrawals.WithdrawalDataSource
import com.kobopay.app.data.withdrawals.WithdrawalDto
import com.kobopay.app.data.withdrawals.WithdrawalListResponse
import com.kobopay.app.data.withdrawals.WithdrawalMutationResponse
import com.kobopay.app.data.withdrawals.WithdrawalResult
import com.kobopay.app.data.withdrawals.WithdrawalSummaryDto
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Immutable review snapshot shown before money is held. *
 * Either [beneficiaryId] (a saved, verified beneficiary) or [verification]
 * (a just-resolved, not-yet-saved account) must be set — never both. */
data class WithdrawalConfirmation(
    val beneficiaryId: String? = null,
    val verification: AccountVerificationDto? = null,
    val accountName: String,
    val bankName: String,
    val accountNumberMasked: String,
    val amountKobo: String,
    val amountDisplay: String
) {
    init {
        require(beneficiaryId != null || verification != null) {
            "WithdrawalConfirmation needs either a beneficiaryId or a verification"
        }
        require(beneficiaryId == null || verification == null) {
            "WithdrawalConfirmation cannot have both beneficiaryId and verification"
        }
    }
}

/** What the backend answered for a submission — never assumes completion. */
data class WithdrawalSubmissionOutcome(
    val withdrawal: WithdrawalDto,
    val payout: SandboxPayoutSummaryDto?,
    val independentlyVerified: Boolean,
    val duplicate: Boolean
)

sealed interface WithdrawalEvent {
    /** Emitted once when the backend records (or replays) a submitted withdrawal. */
    data class Submitted(val reference: String) : WithdrawalEvent

    /**
     * Emitted when POST /v1/withdrawals committed a hold and then reported a
     * definitive post-hold payout error (e.g. 409 PAYOUT_QUARANTINED, 502
     * PAYOUT_PROVIDER_REJECTED) with `details.withdrawalReference`. Opens the
     * authoritative receipt instead of leaving a dead-end error dialog.
     */
    data class HoldCommitted(val reference: String) : WithdrawalEvent

    /** Emitted when a submission outcome is uncertain so wallet balances refresh silently. */
    data object SubmissionUncertain : WithdrawalEvent

    /** Emitted once after a beneficiary is saved so the add-account screen can close. */
    data class BeneficiarySaved(val beneficiaryId: String) : WithdrawalEvent
}

data class WithdrawalUiState(
    // Dashboard (all values from backend; never computed locally)
    val summary: WithdrawalSummaryDto? = null,
    /** Wallet balance from GET /v1/wallet, used only until withdrawal summary is available. */
    val fallbackWalletBalanceKobo: String? = null,
    val history: List<WithdrawalDto> = emptyList(),
    val historyPage: Int = 1,
    val historyTotal: Int = 0,
    val hasLoadedDashboard: Boolean = false,
    val isLoadingDashboard: Boolean = false,
    val isRefreshingDashboard: Boolean = false,
    val isLoadingMoreHistory: Boolean = false,
    val dashboardError: String? = null,
    val dashboardErrorKind: WithdrawalErrorKind? = null,
    val payoutExecution: PayoutExecutionDto? = null,

    // Saved beneficiaries
    val beneficiaries: List<BeneficiaryDto> = emptyList(),
    val beneficiariesLoaded: Boolean = false,
    val isLoadingBeneficiaries: Boolean = false,
    val beneficiariesError: String? = null,
    val beneficiariesUnavailable: Boolean = false,
    val selectedBeneficiaryId: String? = null,
    val deletingBeneficiaryId: String? = null,
    val pendingDeleteBeneficiaryId: String? = null,
    val beneficiaryActionMessage: String? = null,
    val beneficiaryActionError: String? = null,

    // Add bank account flow (raw NUBAN lives ONLY in memory, never SavedStateHandle)
    val banks: List<BankDto> = emptyList(),
    val hasLoadedBanks: Boolean = false,
    val isLoadingBanks: Boolean = false,
    val banksError: String? = null,
    val bankSearch: String = "",
    val selectedBank: BankDto? = null,
    val accountNumberInput: String = "",
    val accountError: String? = null,
    val isResolving: Boolean = false,
    val verification: AccountVerificationDto? = null,
    val resolveError: String? = null,
    val isSavingBeneficiary: Boolean = false,
    val saveBeneficiaryError: String? = null,

    // Amount, review & submission
    val amountInput: String = "",
    val amountError: String? = null,
    val beneficiarySelectionError: String? = null,
    val confirmation: WithdrawalConfirmation? = null,
    val isSubmitting: Boolean = false,
    val submitError: String? = null,
    val submitErrorKind: WithdrawalErrorKind? = null,
    val submitErrorCode: String? = null,
    val canRetrySameAttempt: Boolean = false,
    /** Set if an uncertain (connection-interrupted) response still carried a committed `wdr_...` reference. */
    val uncertainAttemptReference: String? = null,
    val outcome: WithdrawalSubmissionOutcome? = null,
    /** True when an uncertain attempt is retained and awaiting a deliberate retry. */
    val hasRetainedAttempt: Boolean = false
) {
    /** Backend withdrawal summary (net of holds) wins; wallet balance is fallback only. */
    val availableBalanceKobo: String?
        get() = summary?.availableBalanceKobo ?: fallbackWalletBalanceKobo

    val selectedBeneficiary: BeneficiaryDto?
        get() = beneficiaries.firstOrNull { it.id == selectedBeneficiaryId }

    val filteredBanks: List<BankDto>
        get() = filterBanks(banks, bankSearch)

    val canSaveBeneficiary: Boolean
        get() = verification != null && selectedBank != null &&
            verification.bankCode == selectedBank.code &&
            isValidNuban(accountNumberInput) &&
            !isResolving && !isSavingBeneficiary

    val sessionExpired: Boolean
        get() = dashboardErrorKind == WithdrawalErrorKind.SESSION_EXPIRED ||
            submitErrorKind == WithdrawalErrorKind.SESSION_EXPIRED

    val withdrawalsUnavailable: Boolean
        get() = dashboardErrorKind == WithdrawalErrorKind.UNAVAILABLE && !hasLoadedDashboard

    /** Fail-closed: payouts are only enabled once the server explicitly says `enabled == true`. */
    val payoutsEnabled: Boolean
        get() = payoutExecution?.enabled == true

    /** True while resolve/save coroutines on the shared Add-Beneficiary draft are in flight. */
    val addBeneficiaryBusy: Boolean
        get() = isResolving || isSavingBeneficiary
}

/**
 * Phase 6C withdrawal dashboard, bank verification, beneficiary management and
 * withdrawal submission state machine.
 *
 * PII hygiene: raw NUBAN (`accountNumberInput`) and resolved verification are
 * kept strictly in memory and wiped as soon as a beneficiary is saved — they are
 * NEVER written to [SavedStateHandle] (which Android serializes to disk). Only
 * the non-PII idempotency attempt (beneficiary UUID + kobo amount + key) is
 * saved so process death cannot cause duplicate holds on retry.
 */
class WithdrawalViewModel(
    private val dataSource: WithdrawalDataSource,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val scope: CoroutineScope? = null,
    private val keyGenerator: () -> String = ::newWithdrawalIdempotencyKey
) : ViewModel() {

    private val _state = MutableStateFlow(
        WithdrawalUiState(
            amountInput = savedStateHandle.get<String>(KEY_AMOUNT).orEmpty(),
            selectedBeneficiaryId = savedStateHandle.get<String>(KEY_BENEFICIARY),
            bankSearch = savedStateHandle.get<String>(KEY_BANK_SEARCH).orEmpty(),
            hasRetainedAttempt = readAttempt() != null
        )
    )
    val state: StateFlow<WithdrawalUiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<WithdrawalEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<WithdrawalEvent> = _events.asSharedFlow()

    private var generation = 0
    private var resolveGeneration = 0
    private val vmScope: CoroutineScope
        get() = scope ?: viewModelScope

    // -----------------------------------------------------------------------
    // Session & dashboard
    // -----------------------------------------------------------------------

    fun onWalletBalanceUpdated(walletBalanceKobo: String?) {
        if (walletBalanceKobo == _state.value.fallbackWalletBalanceKobo) return
        _state.update { it.copy(fallbackWalletBalanceKobo = walletBalanceKobo) }
    }

    fun reset() {
        generation++
        resolveGeneration++
        clearAttempt()
        savedStateHandle.remove<String>(KEY_AMOUNT)
        savedStateHandle.remove<String>(KEY_BENEFICIARY)
        savedStateHandle.remove<String>(KEY_BANK_SEARCH)
        _state.value = WithdrawalUiState()
    }

    fun refreshDashboard() {
        val current = _state.value
        if (current.isLoadingDashboard || current.isRefreshingDashboard) return
        val requestGeneration = generation
        val hasData = current.hasLoadedDashboard
        _state.update {
            it.copy(
                isLoadingDashboard = !hasData,
                isRefreshingDashboard = hasData,
                dashboardError = null,
                dashboardErrorKind = null
            )
        }
        vmScope.launch(dispatcher) {
            val historyResult = dataSource.loadWithdrawals(page = 1, limit = HISTORY_PAGE_SIZE)
            if (requestGeneration != generation) return@launch
            when (historyResult) {
                is WithdrawalResult.Success -> applyHistoryPage(historyResult.value)
                is WithdrawalResult.Failure -> _state.update {
                    it.copy(
                        isLoadingDashboard = false,
                        isRefreshingDashboard = false,
                        dashboardError = historyResult.message,
                        dashboardErrorKind = historyResult.toErrorKind()
                    )
                }
            }
            refreshBeneficiariesInternal(requestGeneration)
        }
    }

    fun loadNextHistoryPage() {
        val current = _state.value
        if (
            !current.hasLoadedDashboard ||
            current.isLoadingDashboard ||
            current.isRefreshingDashboard ||
            current.isLoadingMoreHistory
        ) return
        if (current.history.size >= current.historyTotal) return
        val requestGeneration = generation
        val nextPage = current.historyPage + 1
        _state.update { it.copy(isLoadingMoreHistory = true) }
        vmScope.launch(dispatcher) {
            try {
                when (val result = dataSource.loadWithdrawals(page = nextPage, limit = HISTORY_PAGE_SIZE)) {
                    is WithdrawalResult.Success -> if (requestGeneration == generation) {
                        val page = result.value
                        _state.update {
                            it.copy(
                                history = (it.history + page.withdrawals).distinctBy { w -> w.reference },
                                historyPage = page.page.coerceAtLeast(it.historyPage),
                                historyTotal = page.total,
                                summary = page.summary ?: it.summary,
                                payoutExecution = page.payoutExecution ?: it.payoutExecution
                            )
                        }
                    }
                    is WithdrawalResult.Failure -> Unit // silent; manual pull-to-refresh reports errors
                }
            } finally {
                if (requestGeneration == generation) {
                    _state.update { it.copy(isLoadingMoreHistory = false) }
                }
            }
        }
    }

    private fun applyHistoryPage(page: WithdrawalListResponse) {
        _state.update {
            it.copy(
                hasLoadedDashboard = true,
                isLoadingDashboard = false,
                isRefreshingDashboard = false,
                history = page.withdrawals,
                historyPage = page.page,
                historyTotal = page.total,
                summary = page.summary ?: it.summary,
                payoutExecution = page.payoutExecution ?: it.payoutExecution,
                dashboardError = null,
                dashboardErrorKind = null
            )
        }
    }

    // -----------------------------------------------------------------------
    // Beneficiaries
    // -----------------------------------------------------------------------

    private suspend fun refreshBeneficiariesInternal(requestGeneration: Int) {
        _state.update { it.copy(isLoadingBeneficiaries = true, beneficiariesError = null) }
        when (val result = dataSource.loadBeneficiaries()) {
            is WithdrawalResult.Success -> if (requestGeneration == generation) {
                val active = result.value.beneficiaries.filter { it.isActive }
                _state.update { state ->
                    val stillExists = active.any { b -> b.id == state.selectedBeneficiaryId }
                    state.copy(
                        beneficiaries = active,
                        beneficiariesLoaded = true,
                        isLoadingBeneficiaries = false,
                        beneficiariesError = null,
                        beneficiariesUnavailable = false,
                        selectedBeneficiaryId = state.selectedBeneficiaryId?.takeIf { stillExists },
                        payoutExecution = result.value.payoutExecution ?: state.payoutExecution
                    )
                }
            }
            is WithdrawalResult.Failure -> if (requestGeneration == generation) {
                _state.update {
                    it.copy(
                        beneficiariesLoaded = true,
                        isLoadingBeneficiaries = false,
                        beneficiariesError = result.message,
                        beneficiariesUnavailable = result.unavailable ||
                            result.code == "PAYOUTS_DISABLED" || result.code == "PAYOUT_STORAGE_NOT_READY"
                    )
                }
            }
        }
    }

    fun selectBeneficiary(beneficiaryId: String) {
        if (_state.value.isSubmitting || _state.value.isSavingBeneficiary) return
        val beneficiary = _state.value.beneficiaries.firstOrNull { it.id == beneficiaryId }
        if (beneficiary == null || !isBeneficiarySelectable(beneficiary)) {
            _state.update {
                it.copy(
                    beneficiarySelectionError = if (beneficiary != null && !beneficiary.isActive) {
                        WITHDRAWAL_BENEFICIARY_INACTIVE
                    } else {
                        WITHDRAWAL_BENEFICIARY_EXPIRED
                    },
                    confirmation = null
                )
            }
            return
        }
        if (_state.value.selectedBeneficiaryId != beneficiaryId) clearAttempt()
        savedStateHandle[KEY_BENEFICIARY] = beneficiaryId
        _state.update {
            it.copy(
                selectedBeneficiaryId = beneficiaryId,
                beneficiarySelectionError = null,
                confirmation = null,
                outcome = null,
                submitError = null,
                submitErrorKind = null,
                submitErrorCode = null,
                canRetrySameAttempt = false,
                uncertainAttemptReference = null
            )
        }
    }

    fun requestDeleteBeneficiary(beneficiaryId: String) {
        if (_state.value.deletingBeneficiaryId != null) return
        _state.update { it.copy(pendingDeleteBeneficiaryId = beneficiaryId, beneficiaryActionError = null) }
    }

    fun dismissDeleteBeneficiary() {
        if (_state.value.deletingBeneficiaryId != null) return
        _state.update { it.copy(pendingDeleteBeneficiaryId = null) }
    }

    fun confirmDeleteBeneficiary() {
        val id = _state.value.pendingDeleteBeneficiaryId ?: return
        if (_state.value.deletingBeneficiaryId != null) return
        val requestGeneration = generation
        _state.update {
            it.copy(deletingBeneficiaryId = id, beneficiaryActionError = null, beneficiaryActionMessage = null)
        }
        vmScope.launch(dispatcher) {
            when (val result = dataSource.deleteBeneficiary(id)) {
                is WithdrawalResult.Success -> if (requestGeneration == generation) {
                    val removedSelection = _state.value.selectedBeneficiaryId == id
                    if (removedSelection) {
                        clearAttempt()
                        savedStateHandle.remove<String>(KEY_BENEFICIARY)
                    }
                    _state.update {
                        it.copy(
                            beneficiaries = it.beneficiaries.filterNot { b -> b.id == id },
                            selectedBeneficiaryId = if (removedSelection) null else it.selectedBeneficiaryId,
                            deletingBeneficiaryId = null,
                            pendingDeleteBeneficiaryId = null,
                            confirmation = if (removedSelection) null else it.confirmation,
                            beneficiaryActionMessage = "Bank account removed from your beneficiaries."
                        )
                    }
                }
                is WithdrawalResult.Failure -> if (requestGeneration == generation) {
                    val gone = result.code == "BENEFICIARY_NOT_FOUND"
                    _state.update {
                        it.copy(
                            beneficiaries = if (gone) it.beneficiaries.filterNot { b -> b.id == id } else it.beneficiaries,
                            deletingBeneficiaryId = null,
                            pendingDeleteBeneficiaryId = null,
                            beneficiaryActionError = if (gone) null else result.message
                        )
                    }
                }
            }
        }
    }

    fun clearBeneficiaryMessages() {
        _state.update { it.copy(beneficiaryActionMessage = null, beneficiaryActionError = null) }
    }

    // -----------------------------------------------------------------------
    // Bank directory & account verification (Add Beneficiary screen)
    // -----------------------------------------------------------------------

    fun loadBanks(force: Boolean = false) {
        val current = _state.value
        if (current.isLoadingBanks || (current.hasLoadedBanks && !force)) return
        val requestGeneration = generation
        _state.update { it.copy(isLoadingBanks = true, banksError = null) }
        vmScope.launch(dispatcher) {
            when (val result = dataSource.loadBanks()) {
                is WithdrawalResult.Success -> if (requestGeneration == generation) {
                    _state.update {
                        it.copy(
                            banks = result.value.banks.filter { b -> b.active },
                            hasLoadedBanks = true,
                            isLoadingBanks = false,
                            banksError = null,
                            payoutExecution = result.value.payoutExecution ?: it.payoutExecution
                        )
                    }
                }
                is WithdrawalResult.Failure -> if (requestGeneration == generation) {
                    _state.update {
                        it.copy(
                            hasLoadedBanks = true,
                            isLoadingBanks = false,
                            banksError = result.message
                        )
                    }
                }
            }
        }
    }

    fun onBankSearchChange(query: String) {
        if (_state.value.isSavingBeneficiary) return
        savedStateHandle[KEY_BANK_SEARCH] = query
        _state.update { it.copy(bankSearch = query) }
    }

    fun selectBank(bank: BankDto) {
        if (_state.value.isSavingBeneficiary) return
        val changed = _state.value.selectedBank?.code != bank.code
        if (changed) resolveGeneration++
        _state.update {
            it.copy(
                selectedBank = bank,
                isResolving = if (changed) false else it.isResolving,
                verification = if (changed) null else it.verification,
                resolveError = null,
                accountError = null,
                saveBeneficiaryError = null
            )
        }
    }

    fun clearSelectedBank() {
        if (_state.value.isSavingBeneficiary) return
        resolveGeneration++
        _state.update {
            it.copy(
                selectedBank = null,
                isResolving = false,
                verification = null,
                resolveError = null,
                saveBeneficiaryError = null,
                accountError = null
            )
        }
    }

    fun onAccountNumberChange(raw: String) {
        if (_state.value.isSavingBeneficiary) return
        val sanitized = sanitizeNubanInput(raw)
        val changed = sanitized != _state.value.accountNumberInput
        if (changed) resolveGeneration++
        _state.update {
            it.copy(
                accountNumberInput = sanitized,
                isResolving = if (changed) false else it.isResolving,
                // Any edit invalidates a prior resolution: a name for 0123456789
                // must never be shown for 0123456780.
                verification = if (changed) null else it.verification,
                accountError = null,
                resolveError = null,
                saveBeneficiaryError = null
            )
        }
    }

    fun verifyAccount() {
        val current = _state.value
        if (current.isResolving || current.isSavingBeneficiary) return
        val bank = current.selectedBank
        if (bank == null) {
            _state.update { it.copy(accountError = WITHDRAWAL_BANK_REQUIRED) }
            return
        }
        val accountNumber = current.accountNumberInput
        if (!isValidNuban(accountNumber)) {
            _state.update { it.copy(accountError = WITHDRAWAL_NUBAN_INVALID, verification = null) }
            return
        }
        val requestGeneration = generation
        val requestResolveGeneration = resolveGeneration
        _state.update {
            it.copy(isResolving = true, verification = null, accountError = null, resolveError = null)
        }
        vmScope.launch(dispatcher) {
            val result = dataSource.resolveAccount(bank.code, accountNumber)
            if (requestGeneration != generation) return@launch
            // Ignore a response if the user changed bank or digits while resolving;
            // onAccountNumberChange/selectBank already cleared isResolving.
            if (requestResolveGeneration != resolveGeneration) return@launch
            val stillCurrent = _state.value.let {
                it.selectedBank?.code == bank.code && it.accountNumberInput == accountNumber
            }
            if (!stillCurrent) return@launch
            when (result) {
                is WithdrawalResult.Success -> _state.update {
                    it.copy(
                        isResolving = false,
                        verification = result.value.verification,
                        payoutExecution = result.value.payoutExecution ?: it.payoutExecution
                    )
                }
                is WithdrawalResult.Failure -> _state.update {
                    it.copy(
                        isResolving = false,
                        verification = null,
                        resolveError = result.message
                    )
                }
            }
        }
    }

    fun saveVerifiedBeneficiary() {
        val current = _state.value
        if (!current.canSaveBeneficiary) return
        val bank = current.selectedBank ?: return
        val accountNumber = current.accountNumberInput
        val requestGeneration = generation
        _state.update { it.copy(isSavingBeneficiary = true, saveBeneficiaryError = null) }
        vmScope.launch(dispatcher) {
            val result = dataSource.saveBeneficiary(bank.code, accountNumber)
            if (requestGeneration != generation) return@launch
            when (result) {
                is WithdrawalResult.Success -> {
                    val saved = result.value.beneficiary
                    if (_state.value.selectedBeneficiaryId != saved.id) clearAttempt()
                    savedStateHandle[KEY_BENEFICIARY] = saved.id
                    _state.update {
                        it.copy(
                            beneficiaries = (listOf(saved) + it.beneficiaries.filterNot { b -> b.id == saved.id }),
                            selectedBeneficiaryId = saved.id,
                            isSavingBeneficiary = false,
                            beneficiariesUnavailable = false,
                            beneficiariesError = null,
                            // Wipe raw NUBAN & preview immediately after saving.
                            accountNumberInput = "",
                            verification = null,
                            accountError = null,
                            resolveError = null,
                            beneficiaryActionMessage = if (result.value.duplicate && !result.value.reverified) {
                                "Verified bank account selected."
                            } else {
                                "Bank account verified and saved."
                            },
                            payoutExecution = result.value.payoutExecution ?: it.payoutExecution
                        )
                    }
                    _events.tryEmit(WithdrawalEvent.BeneficiarySaved(saved.id))
                }
                is WithdrawalResult.Failure -> _state.update {
                    it.copy(
                        isSavingBeneficiary = false,
                        saveBeneficiaryError = result.message
                    )
                }
            }
        }
    }

    /**
     * Pre-selects the bank for an ACTIVE expired beneficiary so the customer only
     * re-enters the NUBAN. Inactive beneficiaries must be re-added, not re-verified.
     * Returns false when busy or ineligible so navigation does not open a stale draft.
     */
    fun prepareReverify(beneficiary: BeneficiaryDto): Boolean {
        if (_state.value.addBeneficiaryBusy) return false
        if (!isBeneficiaryReverifyEligible(beneficiary)) return false
        resetAddBeneficiaryDraft()
        _state.update {
            it.copy(
                selectedBank = BankDto(code = beneficiary.bankCode, name = beneficiary.bankName),
                hasLoadedBanks = it.hasLoadedBanks
            )
        }
        return true
    }

    /** Never wipes shared draft state while resolve/save coroutines are still in flight. */
    fun resetAddBeneficiaryDraft(force: Boolean = false) {
        if (!force && _state.value.addBeneficiaryBusy) return
        resolveGeneration++
        _state.update {
            it.copy(
                selectedBank = null,
                isResolving = false,
                accountNumberInput = "",
                verification = null,
                accountError = null,
                resolveError = null,
                saveBeneficiaryError = null,
                bankSearch = ""
            )
        }
        savedStateHandle[KEY_BANK_SEARCH] = ""
    }

    // -----------------------------------------------------------------------
    // Amount, confirmation & idempotent submission
    // -----------------------------------------------------------------------

    fun onAmountChange(value: String) {
        val changed = value != _state.value.amountInput
        if (changed && _state.value.confirmation != null) {
            // Editing the amount abandons any unconfirmed review snapshot; a retained
            // key is only reused when retrying the *identical* amount anyway.
        }
        savedStateHandle[KEY_AMOUNT] = value
        _state.update {
            it.copy(
                amountInput = value,
                amountError = null,
                confirmation = null,
                outcome = null,
                submitError = null,
                submitErrorKind = null,
                submitErrorCode = null,
                canRetrySameAttempt = false,
                uncertainAttemptReference = null
            )
        }
    }

    fun setQuickAmount(amountKobo: String) {
        val clamped = amountKobo.toLongOrNull()?.coerceIn(WithdrawalLimits.MIN_KOBO, WithdrawalLimits.MAX_KOBO)
            ?: return
        val input = koboToNairaInput(clamped.toString()) ?: return
        onAmountChange(input)
    }

    /** Validates inputs and opens the pre-submission review panel. Sends nothing. */
    fun reviewWithdrawal(): Boolean {
        val current = _state.value
        if (current.isSubmitting) return false
        val beneficiary = current.selectedBeneficiary
        val verification = current.verification

        // Direct destination path: verified-but-unsaved account (one-time withdrawal).
        if (verification != null) {
            val bank = current.selectedBank
            if (bank == null || bank.code != verification.bankCode) {
                _state.update { it.copy(beneficiarySelectionError = "Bank selection mismatch. Please re-verify the account.") }
                return false
            }
            val accountNumber = current.accountNumberInput
            if (!isValidNuban(accountNumber)) {
                _state.update { it.copy(beneficiarySelectionError = WITHDRAWAL_NUBAN_INVALID) }
                return false
            }
            return when (
                val validation = validateWithdrawalAmount(current.amountInput, current.availableBalanceKobo)
            ) {
                is WithdrawalAmountValidation.Invalid -> {
                    _state.update { it.copy(amountError = validation.message, confirmation = null) }
                    false
                }
                is WithdrawalAmountValidation.Valid -> {
                    _state.update {
                        it.copy(
                            amountError = null,
                            beneficiarySelectionError = null,
                            submitError = null,
                            submitErrorKind = null,
                            submitErrorCode = null,
                            outcome = null,
                            confirmation = WithdrawalConfirmation(
                                beneficiaryId = null,
                                verification = verification,
                                accountName = verification.accountName,
                                bankName = bank.name,
                                accountNumberMasked = displayMaskedAccount(accountNumber),
                                amountKobo = validation.amountKobo,
                                amountDisplay = validation.display
                            )
                        )
                    }
                    true
                }
            }
        }

        // Saved beneficiary path.
        if (beneficiary == null) {
            _state.update { it.copy(beneficiarySelectionError = WITHDRAWAL_BENEFICIARY_REQUIRED) }
            return false
        }
        if (!isBeneficiarySelectable(beneficiary)) {
            _state.update { it.copy(beneficiarySelectionError = WITHDRAWAL_BENEFICIARY_EXPIRED) }
            return false
        }
        return when (
            val validation = validateWithdrawalAmount(current.amountInput, current.availableBalanceKobo)
        ) {
            is WithdrawalAmountValidation.Invalid -> {
                _state.update { it.copy(amountError = validation.message, confirmation = null) }
                false
            }
            is WithdrawalAmountValidation.Valid -> {
                _state.update {
                    it.copy(
                        amountError = null,
                        beneficiarySelectionError = null,
                        submitError = null,
                        submitErrorKind = null,
                        submitErrorCode = null,
                        outcome = null,
                        confirmation = WithdrawalConfirmation(
                            beneficiaryId = beneficiary.id,
                            verification = null,
                            accountName = beneficiary.accountName,
                            bankName = beneficiary.bankName,
                            accountNumberMasked = displayMaskedAccount(beneficiary.accountNumberMasked),
                            amountKobo = validation.amountKobo,
                            amountDisplay = validation.display
                        )
                    )
                }
                true
            }
        }
    }

    fun dismissConfirmation() {
        if (_state.value.isSubmitting) return
        _state.update { it.copy(confirmation = null, uncertainAttemptReference = null) }
    }

    /**
     * Leaves the review dialog after a connection interruption WITHOUT discarding
     * the retained idempotency key, so the customer can inspect withdrawal history
     * first and still retry the identical (beneficiary, amount) safely later.
     */
    fun dismissConfirmationKeepAttempt() {
        if (_state.value.isSubmitting) return
        _state.update {
            it.copy(
                confirmation = null,
                submitError = null,
                submitErrorKind = null,
                submitErrorCode = null,
                canRetrySameAttempt = false,
                uncertainAttemptReference = null
            )
        }
    }

    /** Starts a fresh withdrawal form after viewing an outcome. */
    fun startNewWithdrawal() {
        if (_state.value.isSubmitting) return
        clearAttempt()
        savedStateHandle[KEY_AMOUNT] = ""
        _state.update {
            it.copy(
                amountInput = "",
                amountError = null,
                confirmation = null,
                outcome = null,
                submitError = null,
                submitErrorKind = null,
                submitErrorCode = null,
                canRetrySameAttempt = false,
                uncertainAttemptReference = null
            )
        }
    }

    fun clearOutcome() {
        _state.update { it.copy(outcome = null) }
    }

    /**
     * Submits the reviewed withdrawal once. Repeated taps while [isSubmitting]
     * are ignored; a retry after an uncertain failure reuses the retained
     * idempotency key for the identical (beneficiaryId, amountKobo) pair.
     */
    fun confirmAndSubmit() {
        val current = _state.value
        if (current.isSubmitting) return
        val confirmation = current.confirmation ?: return

        // Direct destination path: verified-but-unsaved account (one-time withdrawal).
        if (confirmation.verification != null) {
            val bank = current.selectedBank
            if (bank == null || bank.code != confirmation.verification.bankCode) {
                _state.update {
                    it.copy(
                        confirmation = null,
                        beneficiarySelectionError = "Bank selection mismatch. Please re-verify the account."
                    )
                }
                return
            }
            val accountNumber = current.accountNumberInput
            if (!isValidNuban(accountNumber)) {
                _state.update {
                    it.copy(
                        confirmation = null,
                        beneficiarySelectionError = WITHDRAWAL_NUBAN_INVALID
                    )
                }
                return
            }
            val attempt = resolveWithdrawalAttempt(
                prior = readAttempt(),
                beneficiaryId = null,
                amountKobo = confirmation.amountKobo,
                destinationKey = "${bank.code}:${accountNumber}",
                generateKey = keyGenerator
            )
            writeAttempt(attempt)
            val requestGeneration = generation
            val request = CreateWithdrawalRequest(
                amountKobo = confirmation.amountKobo,
                currency = "NGN",
                idempotencyKey = attempt.idempotencyKey,
                beneficiaryId = null,
                destination = WithdrawalDestinationInput(
                    bankCode = bank.code,
                    accountNumber = accountNumber,
                    accountName = confirmation.verification.accountName
                )
            )
            _state.update {
                it.copy(
                    isSubmitting = true,
                    submitError = null,
                    submitErrorKind = null,
                    submitErrorCode = null,
                    canRetrySameAttempt = false,
                    hasRetainedAttempt = true
                )
            }
            vmScope.launch(dispatcher) {
                val result = dataSource.createWithdrawal(request)
                if (requestGeneration != generation) return@launch
                val nextAttempt = nextAttemptAfterResult(attempt, result)
                writeAttempt(nextAttempt)
                when (result) {
                    is WithdrawalResult.Success -> applySubmissionSuccess(result.value)
                    is WithdrawalResult.Failure -> {
                        _state.update {
                            it.copy(
                                isSubmitting = false,
                                submitError = result.message,
                                submitErrorKind = result.toErrorKind(),
                                submitErrorCode = result.code,
                                canRetrySameAttempt = result.uncertainOutcome,
                                uncertainAttemptReference = result.withdrawalReference
                                    ?.takeIf { result.uncertainOutcome },
                                hasRetainedAttempt = nextAttempt != null
                            )
                        }
                        val committedReference = result.withdrawalReference
                        if (
                            committedReference != null ||
                            result.code == "INSUFFICIENT_FUNDS" ||
                            result.uncertainOutcome ||
                            result.holdMayBeCommitted
                        ) {
                            refreshDashboardAfterFailure(requestGeneration)
                        }
                        if (committedReference != null && result.holdMayBeCommitted && !result.uncertainOutcome) {
                            _events.tryEmit(WithdrawalEvent.HoldCommitted(committedReference))
                        } else if (result.uncertainOutcome) {
                            _events.tryEmit(WithdrawalEvent.SubmissionUncertain)
                        }
                    }
                }
            }
            return
        }

        // Saved beneficiary path.
        val beneficiary = current.selectedBeneficiary
        if (beneficiary == null || beneficiary.id != confirmation.beneficiaryId || !isBeneficiarySelectable(beneficiary)) {
            _state.update {
                it.copy(
                    confirmation = null,
                    beneficiarySelectionError = if (beneficiary != null && !beneficiary.isActive) {
                        WITHDRAWAL_BENEFICIARY_INACTIVE
                    } else {
                        WITHDRAWAL_BENEFICIARY_EXPIRED
                    }
                )
            }
            return
        }

        val attempt = resolveWithdrawalAttempt(
            prior = readAttempt(),
            beneficiaryId = confirmation.beneficiaryId,
            amountKobo = confirmation.amountKobo,
            generateKey = keyGenerator
        )
        writeAttempt(attempt)
        val requestGeneration = generation
        val request = CreateWithdrawalRequest(
            amountKobo = confirmation.amountKobo,
            currency = "NGN",
            idempotencyKey = attempt.idempotencyKey,
            beneficiaryId = confirmation.beneficiaryId
        )
        _state.update {
            it.copy(
                isSubmitting = true,
                submitError = null,
                submitErrorKind = null,
                submitErrorCode = null,
                canRetrySameAttempt = false,
                hasRetainedAttempt = true
            )
        }

        vmScope.launch(dispatcher) {
            val result = dataSource.createWithdrawal(request)
            if (requestGeneration != generation) return@launch
            val nextAttempt = nextAttemptAfterResult(attempt, result)
            writeAttempt(nextAttempt)
            when (result) {
                is WithdrawalResult.Success -> applySubmissionSuccess(result.value)
                is WithdrawalResult.Failure -> {
                    _state.update {
                        it.copy(
                            isSubmitting = false,
                            submitError = result.message,
                            submitErrorKind = result.toErrorKind(),
                            submitErrorCode = result.code,
                            canRetrySameAttempt = result.uncertainOutcome,
                            uncertainAttemptReference = result.withdrawalReference
                                ?.takeIf { result.uncertainOutcome },
                            hasRetainedAttempt = nextAttempt != null
                        )
                    }
                    if (
                        result.code in setOf(
                            "BENEFICIARY_STATE_ERROR",
                            "BENEFICIARY_VERIFICATION_EXPIRED",
                            "BENEFICIARY_INACTIVE",
                            "BENEFICIARY_NOT_FOUND"
                        )
                    ) {
                        _state.update { it.copy(confirmation = null) }
                        refreshBeneficiariesInternal(requestGeneration)
                    }
                    val committedReference = result.withdrawalReference
                    if (
                        committedReference != null ||
                        result.code == "INSUFFICIENT_FUNDS" ||
                        result.uncertainOutcome ||
                        result.holdMayBeCommitted
                    ) {
                        // Hold, REJECTED row, or uncertain commit may exist: re-read history & summary.
                        refreshDashboardAfterFailure(requestGeneration)
                    }
                    if (committedReference != null && result.holdMayBeCommitted && !result.uncertainOutcome) {
                        // Definitive post-hold payout error (quarantine / provider rejection):
                        // open the authoritative server receipt rather than trapping the user in a dialog.
                        _events.tryEmit(WithdrawalEvent.HoldCommitted(committedReference))
                    } else if (result.uncertainOutcome) {
                        _events.tryEmit(WithdrawalEvent.SubmissionUncertain)
                    }
                }
            }
        }
    }

    private fun refreshDashboardAfterFailure(requestGeneration: Int) {
        vmScope.launch(dispatcher) {
            if (requestGeneration != generation) return@launch
            val result = dataSource.loadWithdrawals(page = 1, limit = HISTORY_PAGE_SIZE)
            if (requestGeneration == generation && result is WithdrawalResult.Success) {
                applyHistoryPage(result.value)
            }
        }
    }

    private fun applySubmissionSuccess(response: WithdrawalMutationResponse) {
        val withdrawal = response.withdrawal
        savedStateHandle[KEY_AMOUNT] = ""
        _state.update { state ->
            val mergedHistory = if (state.history.any { it.reference == withdrawal.reference }) {
                state.history.map { if (it.reference == withdrawal.reference) withdrawal else it }
            } else {
                listOf(withdrawal) + state.history
            }
            state.copy(
                isSubmitting = false,
                hasRetainedAttempt = false,
                canRetrySameAttempt = false,
                uncertainAttemptReference = null,
                confirmation = null,
                amountInput = "",
                amountError = null,
                submitError = null,
                submitErrorKind = null,
                submitErrorCode = null,
                summary = response.summary ?: state.summary,
                history = mergedHistory,
                historyTotal = if (response.duplicate || state.history.any { it.reference == withdrawal.reference }) {
                    state.historyTotal
                } else {
                    state.historyTotal + 1
                },
                outcome = WithdrawalSubmissionOutcome(
                    withdrawal = withdrawal,
                    payout = response.payout,
                    independentlyVerified = response.independentlyVerified,
                    duplicate = response.duplicate
                ),
                payoutExecution = response.payoutExecution ?: state.payoutExecution
            )
        }
        _events.tryEmit(WithdrawalEvent.Submitted(withdrawal.reference))
    }

    fun onWithdrawalUpdatedExternally(withdrawal: WithdrawalDto, summary: WithdrawalSummaryDto?) {
        _state.update { state ->
            val exists = state.history.any { it.reference == withdrawal.reference }
            state.copy(
                history = if (exists) {
                    state.history.map { if (it.reference == withdrawal.reference) withdrawal else it }
                } else {
                    listOf(withdrawal) + state.history
                },
                summary = summary ?: state.summary,
                outcome = state.outcome?.takeIf { it.withdrawal.reference == withdrawal.reference }
                    ?.copy(withdrawal = withdrawal)
            )
        }
    }

    // -----------------------------------------------------------------------
    // SavedStateHandle attempt persistence (non-PII only)
    // -----------------------------------------------------------------------

    private fun readAttempt(): PendingWithdrawalAttempt? {
        val beneficiaryId = savedStateHandle.get<String>(KEY_ATTEMPT_BENEFICIARY) ?: return null
        val amountKobo = savedStateHandle.get<String>(KEY_ATTEMPT_AMOUNT) ?: return null
        val key = savedStateHandle.get<String>(KEY_ATTEMPT_IDEMPOTENCY) ?: return null
        return PendingWithdrawalAttempt(beneficiaryId, amountKobo, key)
    }

    private fun writeAttempt(attempt: PendingWithdrawalAttempt?) {
        if (attempt == null) {
            clearAttempt()
            return
        }
        savedStateHandle[KEY_ATTEMPT_BENEFICIARY] = attempt.beneficiaryId
        savedStateHandle[KEY_ATTEMPT_AMOUNT] = attempt.amountKobo
        savedStateHandle[KEY_ATTEMPT_IDEMPOTENCY] = attempt.idempotencyKey
    }

    private fun clearAttempt() {
        savedStateHandle.remove<String>(KEY_ATTEMPT_BENEFICIARY)
        savedStateHandle.remove<String>(KEY_ATTEMPT_AMOUNT)
        savedStateHandle.remove<String>(KEY_ATTEMPT_IDEMPOTENCY)
        _state.update { it.copy(hasRetainedAttempt = false) }
    }

    private companion object {
        const val HISTORY_PAGE_SIZE = 20
        const val KEY_AMOUNT = "wdr_amount_input"
        const val KEY_BENEFICIARY = "wdr_selected_beneficiary"
        const val KEY_BANK_SEARCH = "wdr_bank_search"
        const val KEY_ATTEMPT_BENEFICIARY = "wdr_attempt_beneficiary"
        const val KEY_ATTEMPT_AMOUNT = "wdr_attempt_amount"
        const val KEY_ATTEMPT_IDEMPOTENCY = "wdr_attempt_idempotency"
    }
}

class WithdrawalViewModelFactory(
    private val dataSource: WithdrawalDataSource
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        WithdrawalViewModel(dataSource) as T

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
        WithdrawalViewModel(
            dataSource = dataSource,
            savedStateHandle = extras.createSavedStateHandle()
        ) as T
}
