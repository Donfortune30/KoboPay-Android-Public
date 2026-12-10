package com.kobopay.app.ui.deposits

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.kobopay.app.data.deposits.DepositDataSource
import com.kobopay.app.data.deposits.DepositEvidence
import com.kobopay.app.data.deposits.DepositRecoveryResult
import com.kobopay.app.data.deposits.DepositResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * One deposit's detail screen (Phase 5E).
 *
 * Read path only, plus a recovery call the backend vets: the screen can ask the
 * server to re-check Paystack, and the server alone decides whether that is
 * allowed and whether anything is credited. Nothing here writes a balance.
 */
class DepositDetailViewModel(
    private val depositReference: String,
    private val repository: DepositDataSource
) : ViewModel() {

    private val _state = MutableStateFlow(DepositDetailUiState(reference = depositReference))
    val state: StateFlow<DepositDetailUiState> = _state.asStateFlow()

    fun load() {
        _state.update { it.copy(isLoading = true, loadError = null, actionMessage = null, actionError = null) }
        viewModelScope.launch {
            when (val result = repository.depositEvidence(depositReference)) {
                is DepositResult.Success -> applyEvidence(result.value)
                is DepositResult.Failure -> _state.update {
                    it.copy(isLoading = false, loadError = result.message)
                }
            }
        }
    }

    /** A manual status check: the backend re-verifies with Paystack before any credit. */
    fun checkStatus() {
        if (_state.value.isRecovering) return
        _state.update {
            it.copy(isRecovering = true, actionMessage = null, actionError = null, credited = false)
        }
        viewModelScope.launch {
            when (val result = repository.recoverDeposit(depositReference)) {
                is DepositResult.Success -> applyRecovery(result.value)
                is DepositResult.Failure -> _state.update {
                    it.copy(
                        isRecovering = false,
                        actionError = result.message,
                        credited = false
                    )
                }
            }
        }
    }

    private fun applyEvidence(value: DepositEvidence) {
        _state.update {
            it.copy(
                isLoading = false,
                loadError = null,
                deposit = value.deposit,
                evidence = value.evidence
            )
        }
    }

    private fun applyRecovery(value: DepositRecoveryResult) {
        val settled = value.settlement
        _state.update {
            it.copy(
                isLoading = false,
                isRecovering = false,
                deposit = value.deposit,
                evidence = value.evidence,
                credited = settled?.credited == true,
                actionMessage = depositRecoveryOutcomeMessage(settled)
                    ?: "Status checked. Nothing needed to change.",
                actionError = null
            )
        }
    }
}

class DepositDetailViewModelFactory(
    private val depositReference: String,
    private val repository: DepositDataSource
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        DepositDetailViewModel(depositReference, repository) as T
}
