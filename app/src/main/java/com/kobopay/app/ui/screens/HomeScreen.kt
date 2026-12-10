package com.kobopay.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Receipt
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kobopay.app.data.wallet.WalletSnapshot
import com.kobopay.app.data.wallet.WalletTransaction
import com.kobopay.app.data.wallet.formatNgn
import com.kobopay.app.ui.components.BalanceCard
import com.kobopay.app.ui.components.QuickAction
import com.kobopay.app.ui.wallet.WalletUiState

@Composable
fun HomeScreen(
    firstName: String,
    walletState: WalletUiState,
    balanceVisible: Boolean,
    onToggleBalance: () -> Unit,
    onRefreshWallet: () -> Unit,
    onOpenDeposit: () -> Unit,
    onOpenPayments: () -> Unit,
    onOpenWallet: () -> Unit,
    onOpenWithdrawals: () -> Unit,
    onOpenTransaction: (WalletTransaction) -> Unit,
    unreadNotifications: Int = 0,
    onOpenNotifications: () -> Unit = {}
) {
    val snapshot: WalletSnapshot? = walletState.snapshot
    val balanceKobo = walletState.balanceKobo
    val balance = when {
        balanceKobo != null -> formatNgn(balanceKobo)
        walletState.isLoading -> "Loading…"
        else -> "Unavailable"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Hello, $firstName 👋",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Your KoboPay sandbox wallet",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onOpenNotifications) {
                BadgedBox(
                    badge = {
                        if (unreadNotifications > 0) {
                            Badge { Text(if (unreadNotifications > 9) "9+" else unreadNotifications.toString()) }
                        }
                    }
                ) {
                    androidx.compose.material3.Icon(
                        imageVector = Icons.Filled.Notifications,
                        contentDescription = if (unreadNotifications > 0) {
                            "Notifications, $unreadNotifications unread"
                        } else {
                            "Notifications"
                        }
                    )
                }
            }
            TextButton(onClick = onRefreshWallet, enabled = !walletState.isRefreshing) {
                Text(if (walletState.isRefreshing) "Refreshing…" else "Refresh")
            }
        }
        Spacer(Modifier.height(20.dp))
        BalanceCard(balance, balanceVisible, onToggleBalance)
        if (walletState.errorMessage != null) {
            Text(
                walletState.errorMessage,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp)
            )
        } else if (walletState.infoMessage != null && snapshot != null) {
            Text(
                walletState.infoMessage,
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
        Spacer(Modifier.height(24.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            QuickAction(icon = Icons.Filled.Add, label = "Add Money", onClick = onOpenDeposit)
            QuickAction(icon = Icons.AutoMirrored.Filled.Send, label = "Transfer", onClick = onOpenWallet)
            QuickAction(icon = Icons.Filled.AccountBalance, label = "Withdraw", onClick = onOpenWithdrawals)
            QuickAction(icon = Icons.Filled.Receipt, label = "Pay Bills", onClick = onOpenPayments)
        }
        Spacer(Modifier.height(28.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Recent activity",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onOpenWallet) { Text("See all") }
        }
        Text(
            text = "Wallet ledger activity · tap a withdrawal for its live payout status",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        when {
            snapshot != null && snapshot.transactions.isNotEmpty() ->
                snapshot.transactions.take(3).forEach { transaction ->
                    WalletTransactionItem(transaction, onClick = { onOpenTransaction(transaction) })
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
                }
            snapshot != null -> Text(
                "No transactions yet. Your wallet starts at ₦0.00.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            // No fabricated empty state while history is degraded or loading.
            walletState.historyErrorMessage != null -> Text(
                walletState.historyErrorMessage.orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            walletState.isLoading || walletState.isRefreshing ->
                Text("Loading wallet activity…")
            else -> Text(
                "Wallet activity is unavailable right now.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}
