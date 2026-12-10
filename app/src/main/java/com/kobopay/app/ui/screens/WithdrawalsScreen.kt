package com.kobopay.app.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kobopay.app.data.withdrawals.BeneficiaryDto
import com.kobopay.app.ui.components.PrimaryButton
import com.kobopay.app.ui.components.ScreenHeader
import com.kobopay.app.ui.withdrawals.BeneficiaryCard
import com.kobopay.app.ui.withdrawals.PayoutExecutionBanner
import com.kobopay.app.ui.withdrawals.WithdrawalBalanceCard
import com.kobopay.app.ui.withdrawals.WithdrawalErrorKind
import com.kobopay.app.ui.withdrawals.WithdrawalHistoryRow
import com.kobopay.app.ui.withdrawals.WithdrawalInfoBanner
import com.kobopay.app.ui.withdrawals.WithdrawalMessageBlock
import com.kobopay.app.ui.withdrawals.WithdrawalNoticeCard
import com.kobopay.app.ui.withdrawals.WithdrawalUiState
import com.kobopay.app.ui.withdrawals.displayMaskedAccount
import com.kobopay.app.ui.withdrawals.isBeneficiaryReverifyEligible
import com.kobopay.app.ui.withdrawals.isBeneficiarySelectable
import kotlinx.coroutines.delay

/**
 * Phase 6C withdrawal dashboard: backend balances, withdrawal history with
 * current server statuses, saved bank accounts, and a prominent Withdraw CTA.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WithdrawalsScreen(
    state: WithdrawalUiState,
    walletBalanceKobo: String?,
    balanceVisible: Boolean,
    onToggleBalance: () -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onStartWithdrawal: (String?) -> Unit,
    onAddBeneficiary: () -> Unit,
    onReverifyBeneficiary: (BeneficiaryDto) -> Unit,
    onSelectBeneficiary: (String) -> Unit,
    onRequestDeleteBeneficiary: (String) -> Unit,
    onDismissDeleteBeneficiary: () -> Unit,
    onConfirmDeleteBeneficiary: () -> Unit,
    onClearBeneficiaryMessages: () -> Unit,
    onOpenWithdrawal: (String) -> Unit,
    onBack: (() -> Unit)? = null
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val payoutsEnabled = state.payoutsEnabled
    val storageBlocked = state.dashboardErrorKind == WithdrawalErrorKind.UNAVAILABLE &&
        !state.hasLoadedDashboard
    val canWithdraw = payoutsEnabled && !storageBlocked

    if (state.beneficiaryActionMessage != null) {
        LaunchedEffect(state.beneficiaryActionMessage) {
            delay(4_000)
            onClearBeneficiaryMessages()
        }
    }

    val pendingDelete = state.beneficiaries.firstOrNull { it.id == state.pendingDeleteBeneficiaryId }
    if (pendingDelete != null) {
        AlertDialog(
            onDismissRequest = onDismissDeleteBeneficiary,
            title = { Text("Remove bank account?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Remove ${pendingDelete.accountName} (${pendingDelete.bankName} · " +
                        "${displayMaskedAccount(pendingDelete.accountNumberMasked)}) from your " +
                        "saved accounts?\n\nExisting withdrawals are not affected. Accounts with " +
                        "an open withdrawal cannot be removed until it finishes or is cancelled."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmDeleteBeneficiary,
                    enabled = state.deletingBeneficiaryId == null
                ) {
                    if (state.deletingBeneficiaryId != null) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Remove", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissDeleteBeneficiary,
                    enabled = state.deletingBeneficiaryId == null
                ) { Text("Keep account") }
            }
        )
    }

    PullToRefreshBox(
        isRefreshing = state.isRefreshingDashboard,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp)
        ) {
            item(key = "wdr-header") {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ScreenHeader(
                        title = "Withdraw",
                        subtitle = "Send money to a verified Nigerian bank account",
                        onBack = onBack,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onRefresh,
                        enabled = !state.isRefreshingDashboard && !state.isLoadingDashboard
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh withdrawals")
                    }
                }
            }

            item(key = "wdr-balance") {
                WithdrawalBalanceCard(
                    walletBalanceKobo = walletBalanceKobo,
                    summary = state.summary,
                    visible = balanceVisible,
                    onToggleVisibility = onToggleBalance,
                    isLoading = state.isLoadingDashboard
                )
            }

            if (state.dashboardError != null) {
                item(key = "wdr-dashboard-error") {
                    Spacer(Modifier.height(12.dp))
                    if (state.dashboardErrorKind == WithdrawalErrorKind.UNAVAILABLE) {
                        WithdrawalInfoBanner(
                            title = "Withdrawals temporarily unavailable",
                            message = state.dashboardError,
                            actionLabel = "Check again",
                            onAction = onRefresh
                        )
                    } else {
                        WithdrawalNoticeCard(
                            message = state.dashboardError,
                            isError = true,
                            actionLabel = if (state.hasLoadedDashboard ||
                                state.dashboardErrorKind != WithdrawalErrorKind.SESSION_EXPIRED
                            ) "Try again" else null,
                            onAction = onRefresh
                        )
                    }
                }
            }

            if (state.payoutExecution != null && state.dashboardError == null) {
                item(key = "wdr-execution") {
                    Spacer(Modifier.height(12.dp))
                    PayoutExecutionBanner(state.payoutExecution)
                }
            }

            if (state.beneficiaryActionMessage != null) {
                item(key = "wdr-beneficiary-ok") {
                    Spacer(Modifier.height(12.dp))
                    WithdrawalNoticeCard(
                        message = state.beneficiaryActionMessage,
                        isError = false
                    )
                }
            }
            if (state.beneficiaryActionError != null) {
                item(key = "wdr-beneficiary-err") {
                    Spacer(Modifier.height(12.dp))
                    WithdrawalNoticeCard(
                        message = state.beneficiaryActionError,
                        isError = true
                    )
                }
            }

            item(key = "wdr-cta") {
                Spacer(Modifier.height(16.dp))
                PrimaryButton(
                    text = "Withdraw to bank account",
                    onClick = { onStartWithdrawal(null) },
                    isLoading = state.isLoadingDashboard && !state.hasLoadedDashboard,
                    enabled = canWithdraw
                )
                if (!canWithdraw && !state.isLoadingDashboard) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "New withdrawals resume once sandbox payouts and storage are enabled on the server.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(18.dp))
            }

            item(key = "wdr-tabs") {
                Row {
                    FilterChip(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        label = {
                            Text(
                                if (state.hasLoadedDashboard) "History (${state.historyTotal})"
                                else "History"
                            )
                        }
                    )
                    Spacer(Modifier.size(8.dp))
                    FilterChip(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        label = {
                            Text(
                                if (state.beneficiariesLoaded && !state.beneficiariesUnavailable) {
                                    "Bank accounts (${state.beneficiaries.size})"
                                } else {
                                    "Bank accounts"
                                }
                            )
                        }
                    )
                }
                Spacer(Modifier.height(8.dp))
            }

            if (selectedTab == 0) {
                when {
                    state.isLoadingDashboard && !state.hasLoadedDashboard -> {
                        item(key = "wdr-history-loading") {
                            WithdrawalMessageBlock(
                                title = "Loading withdrawals…",
                                subtitle = "Fetching your latest withdrawal requests and statuses.",
                                showSpinner = true
                            )
                        }
                    }
                    !state.hasLoadedDashboard && state.dashboardError != null -> {
                        item(key = "wdr-history-blocked") {
                            WithdrawalMessageBlock(
                                title = if (storageBlocked) {
                                    "Withdrawal history is not ready yet"
                                } else {
                                    "Couldn't load withdrawals"
                                },
                                subtitle = if (storageBlocked) {
                                    "Your wallet and transaction history remain available in the Wallet tab."
                                } else {
                                    state.dashboardError
                                },
                                icon = Icons.Filled.ReceiptLong,
                                actionLabel = if (state.dashboardErrorKind != WithdrawalErrorKind.SESSION_EXPIRED) {
                                    "Try again"
                                } else null,
                                onAction = onRefresh
                            )
                        }
                    }
                    state.history.isEmpty() -> {
                        item(key = "wdr-history-empty") {
                            WithdrawalMessageBlock(
                                title = "No withdrawals yet",
                                subtitle = if (canWithdraw) {
                                    "When you withdraw to a verified bank account, each request and " +
                                        "its live backend status will appear here."
                                } else {
                                    "You have no withdrawal requests on record."
                                },
                                icon = Icons.Filled.ReceiptLong,
                                actionLabel = if (canWithdraw) "Make a withdrawal" else null,
                                onAction = if (canWithdraw) ({ onStartWithdrawal(null) }) else null
                            )
                        }
                    }
                    else -> {
                        items(state.history, key = { it.reference }) { withdrawal ->
                            WithdrawalHistoryRow(
                                withdrawal = withdrawal,
                                onClick = { onOpenWithdrawal(withdrawal.reference) }
                            )
                        }
                        if (state.history.size < state.historyTotal) {
                            item(key = "wdr-history-more") {
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    TextButton(
                                        onClick = onLoadMore,
                                        enabled = !state.isRefreshingDashboard && !state.isLoadingMoreHistory
                                    ) {
                                        if (state.isLoadingMoreHistory) {
                                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                            Spacer(Modifier.size(8.dp))
                                        }
                                        Text("Load older withdrawals (${state.history.size}/${state.historyTotal})")
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                item(key = "wdr-beneficiary-add") {
                    OutlinedButton(
                        onClick = onAddBeneficiary,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = canWithdraw
                    ) {
                        Text("+ Add a bank account")
                    }
                    Spacer(Modifier.height(12.dp))
                }
                when {
                    state.isLoadingBeneficiaries && state.beneficiaries.isEmpty() -> {
                        item(key = "wdr-ben-loading") {
                            WithdrawalMessageBlock(
                                title = "Loading bank accounts…",
                                subtitle = "Checking your saved verified accounts.",
                                showSpinner = true
                            )
                        }
                    }
                    state.beneficiariesError != null && state.beneficiaries.isEmpty() -> {
                        item(key = "wdr-ben-error") {
                            WithdrawalNoticeCard(
                                message = state.beneficiariesError,
                                isError = true,
                                actionLabel = if (!state.beneficiariesUnavailable) "Try again" else "Check again",
                                onAction = onRefresh
                            )
                        }
                    }
                    state.beneficiaries.isEmpty() -> {
                        item(key = "wdr-ben-empty") {
                            WithdrawalMessageBlock(
                                title = "No saved bank accounts",
                                subtitle = "Verify a 10-digit NUBAN account once and reuse it for " +
                                    "withdrawals. KoboPay confirms the account name with the bank " +
                                    "before anything is saved.",
                                icon = Icons.Filled.AccountBalance,
                                actionLabel = if (canWithdraw) "Add bank account" else null,
                                onAction = if (canWithdraw) onAddBeneficiary else null
                            )
                        }
                    }
                    else -> {
                        items(state.beneficiaries, key = { it.id }) { beneficiary ->
                            BeneficiaryCard(
                                beneficiary = beneficiary,
                                selected = beneficiary.id == state.selectedBeneficiaryId,
                                onSelect = { onSelectBeneficiary(beneficiary.id) },
                                onDelete = { onRequestDeleteBeneficiary(beneficiary.id) },
                                actionLabel = when {
                                    !isBeneficiarySelectable(beneficiary) -> null
                                    !canWithdraw -> null
                                    else -> "Withdraw to this account"
                                },
                                onAction = when {
                                    isBeneficiaryReverifyEligible(beneficiary) ->
                                        ({ onReverifyBeneficiary(beneficiary) })
                                    !isBeneficiarySelectable(beneficiary) || !canWithdraw -> null
                                    else -> ({ onStartWithdrawal(beneficiary.id) })
                                }
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                    }
                }
            }

            item(key = "wdr-bottom-space") {
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
