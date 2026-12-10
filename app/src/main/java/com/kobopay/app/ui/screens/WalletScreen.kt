package com.kobopay.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.kobopay.app.data.wallet.WalletTransaction
import com.kobopay.app.data.wallet.formatNgn
import com.kobopay.app.ui.components.BalanceCard
import com.kobopay.app.ui.components.ScreenHeader
import com.kobopay.app.ui.wallet.WalletHistoryContent
import com.kobopay.app.ui.wallet.WalletUiState
import com.kobopay.app.ui.wallet.historyContent

/**
 * Read-only wallet: balance and ledger-backed history straight from the backend.
 * Pull down anywhere to refresh; search filters the pages already loaded.
 */
/**
 * Describes which transaction type should be deleted.
 */
sealed interface TransactionDeletionTarget {
    data class Withdrawal(val reference: String) : TransactionDeletionTarget
    data class Deposit(val reference: String) : TransactionDeletionTarget
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WalletScreen(
    state: WalletUiState,
    balanceVisible: Boolean,
    onToggleBalance: () -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onOpenTransaction: (WalletTransaction) -> Unit,
    onOpenWithdrawals: () -> Unit = {},
    onRetryHistory: () -> Unit = {},
    onDeleteTransaction: ((target: TransactionDeletionTarget) -> Unit)? = null
) {
    val balanceKobo = state.balanceKobo
    val query = state.searchQuery
    val errorMessage = state.errorMessage
    val errorRetryable = state.errorRetryable

    // Delete confirmation dialog state (local to this screen instance).
    var showDeleteDialog by remember { mutableStateOf(false) }
    var deleteDialogTarget by remember { mutableStateOf<TransactionDeletionTarget?>(null) }

    PullToRefreshBox(
        isRefreshing = state.isRefreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            item(key = "wallet-header") {
                Column {
                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ScreenHeader(
                            title = "Wallet",
                            subtitle = "NGN sandbox ledger · read-only",
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = onRefresh,
                            enabled = !state.isRefreshing && !state.isLoading
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Refresh wallet")
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    BalanceCard(
                        balance = when {
                            balanceKobo != null -> formatNgn(balanceKobo)
                            state.isLoading -> "Loading…"
                            else -> "Unavailable"
                        },
                        visible = balanceVisible,
                        onToggleVisibility = onToggleBalance
                    )
                    if (errorMessage != null) {
                        Spacer(Modifier.height(12.dp))
                        WalletErrorCard(
                            message = errorMessage,
                            retryable = errorRetryable,
                            onRetry = onRefresh
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = onOpenWithdrawals,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("Withdraw to bank account")
                    }
                    Spacer(Modifier.height(16.dp))
                    OutlinedTextField(
                        value = query,
                        onValueChange = onSearchQueryChange,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Search transactions") },
                        placeholder = { Text("Reference or description") },
                        leadingIcon = {
                            Icon(Icons.Filled.Search, contentDescription = null)
                        },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = onClearSearch) {
                                    Icon(Icons.Filled.Close, contentDescription = "Clear search")
                                }
                            }
                        },
                        shape = RoundedCornerShape(14.dp)
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Transaction history",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        when {
                            state.snapshot != null -> Text(
                                "${state.snapshot.totalTransactions} total",
                                style = MaterialTheme.typography.bodySmall
                            )
                            // Never show a fabricated count while history is degraded.
                            state.historyErrorMessage != null -> Text(
                                "History unavailable",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            else -> Text(
                                "Loading…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }

            when (val content = state.historyContent()) {
                WalletHistoryContent.Loading -> item(key = "wallet-loading") {
                    WalletMessageBlock(
                        title = "Loading your wallet…",
                        subtitle = "Fetching your balance and latest transactions.",
                        showSpinner = true
                    )
                }

                WalletHistoryContent.Empty -> item(key = "wallet-empty") {
                    WalletMessageBlock(
                        title = "No transactions yet",
                        subtitle = "Your balance changes only when an authorized credit or debit " +
                            "is posted to the ledger. Nothing here is simulated.",
                        showIcon = true
                    )
                }

                is WalletHistoryContent.NoMatches -> item(key = "wallet-no-matches") {
                    WalletMessageBlock(
                        title = "No matching transactions",
                        subtitle = "Nothing in the loaded history matches " +
                            "“${content.query}”. Try a reference number or a word from the description." +
                            if (state.hasMorePages()) {
                                "\n\nOlder transactions are not loaded yet — pull down to refresh, " +
                                    "then load more to search further back."
                            } else {
                                ""
                            },
                        showIcon = true,
                        actionLabel = "Clear search",
                        onAction = onClearSearch
                    )
                }

                is WalletHistoryContent.Error -> item(key = "wallet-error") {
                    WalletMessageBlock(
                        title = "Couldn't load transactions",
                        subtitle = content.message,
                        actionLabel = if (errorRetryable) "Try again" else null,
                        onAction = onRefresh
                    )
                }

                is WalletHistoryContent.HistoryUnavailable -> item(key = "wallet-history-unavailable") {
                    WalletMessageBlock(
                        title = "Transaction history temporarily unavailable",
                        subtitle = "Your balance above is up to date. " + content.message,
                        showIcon = true,
                        actionLabel = when {
                            state.isRetryingHistory -> "Retrying…"
                            state.historyErrorRetryable -> "Try again"
                            else -> null
                        },
                        onAction = if (state.historyErrorRetryable && !state.isRetryingHistory) onRetryHistory else null
                    )
                }

                is WalletHistoryContent.Transactions -> {
                    items(content.items, key = { it.id }) { transaction ->
                        WalletTransactionItem(
                            transaction = transaction,
                            onClick = { onOpenTransaction(transaction) },
                            onDelete = { transaction ->
                                if (onDeleteTransaction != null) {
                                    val target = when {
                                        transaction.withdrawalReference?.isNotBlank() == true ->
                                            TransactionDeletionTarget.Withdrawal(transaction.withdrawalReference!!)
                                        transaction.depositReference?.isNotBlank() == true ->
                                            TransactionDeletionTarget.Deposit(transaction.depositReference!!)
                                        else -> null
                                    }
                                    if (target != null) {
                                        deleteDialogTarget = target
                                        showDeleteDialog = true
                                    }
                                }
                            }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
                    }
                    if (state.hasMorePages()) {
                        item(key = "wallet-load-more") {
                            Box(
                                Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (state.isLoadingMore) {
                                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                                } else {
                                    TextButton(
                                        onClick = onLoadMore,
                                        enabled = !state.isRefreshing
                                    ) {
                                        Text("Load older transactions")
                                    }
                                }
                            }
                        }
                    }
                    if (state.historyErrorMessage != null) {
                        // Non-blocking notice: list on screen is still valid,
                        // only the next page failed.
                        item(key = "wallet-history-note") {
                            WalletMessageBlock(
                                title = state.historyErrorMessage.orEmpty(),
                                subtitle = "You're viewing the most recent activity already loaded.",
                                actionLabel = if (state.historyErrorRetryable && !state.isLoadingMore) "Try again" else null,
                                onAction = if (state.historyErrorRetryable && !state.isLoadingMore) onLoadMore else null
                            )
                        }
                    }
                }
            }
        }
    }

    // Delete confirmation dialog.
    if (showDeleteDialog && deleteDialogTarget != null && onDeleteTransaction != null) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false; deleteDialogTarget = null },
            properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = true),
            title = { Text("Delete this transaction?") },
            text = {
                Text(
                    "This removes the failed or expired transaction from your history. " +
                        "The record and its audit trail are preserved on KoboPay's servers; " +
                        "this only hides it from your wallet view."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteTransaction(deleteDialogTarget!!)
                        showDeleteDialog = false
                        deleteDialogTarget = null
                    }
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDeleteDialog = false; deleteDialogTarget = null }
                ) { Text("Cancel") }
            },
        )
    }
}

/** True when the backend reports more transactions than have been loaded. */
private fun WalletUiState.hasMorePages(): Boolean {
    val current = snapshot ?: return false
    val total = current.totalTransactions.toLongOrNull() ?: return false
    return current.transactions.size.toLong() < total
}

@Composable
private fun WalletErrorCard(
    message: String,
    retryable: Boolean,
    onRetry: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                text = message,
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodyMedium
            )
            if (retryable) {
                TextButton(
                    onClick = onRetry,
                    modifier = Modifier.padding(top = 2.dp)
                ) {
                    Text("Try again", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun WalletMessageBlock(
    title: String,
    subtitle: String,
    showSpinner: Boolean = false,
    showIcon: Boolean = false,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 24.dp, bottom = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (showSpinner) {
            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
            Spacer(Modifier.height(14.dp))
        }
        if (showIcon) {
            Icon(
                imageVector = Icons.Outlined.ReceiptLong,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(40.dp)
            )
            Spacer(Modifier.height(12.dp))
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onAction) {
                Text(actionLabel, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
