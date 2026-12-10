package com.kobopay.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kobopay.app.data.wallet.formatWalletTransactionDateTime
import com.kobopay.app.ui.receipts.shareReceipt
import com.kobopay.app.ui.receipts.walletTransactionReceiptText
import com.kobopay.app.ui.components.ScreenHeader
import com.kobopay.app.ui.wallet.WalletUiState
import com.kobopay.app.ui.wallet.authoritativeStatus
import com.kobopay.app.ui.wallet.directionLabel
import com.kobopay.app.ui.wallet.isWithdrawalJournal
import com.kobopay.app.ui.wallet.linkedDepositReference
import com.kobopay.app.ui.wallet.linkedWithdrawalReference
import com.kobopay.app.ui.wallet.signedAmountLabel
import com.kobopay.app.ui.wallet.statusLabel
import com.kobopay.app.ui.wallet.walletJournalRoleLabel
import com.kobopay.app.ui.wallet.walletTransactionStatusLabel
import com.kobopay.app.ui.withdrawals.WithdrawalInfoBanner
import com.kobopay.app.ui.withdrawals.WithdrawalStatusBadge

@Composable
fun WalletTransactionDetailScreen(
    state: WalletUiState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onOpenWithdrawal: (String) -> Unit = {},
    onOpenDeposit: (String) -> Unit = {},
    onOpenWithdrawals: () -> Unit = {}
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(16.dp))
        ScreenHeader(
            title = "Transaction details",
            subtitle = "Read-only wallet ledger record",
            onBack = onBack,
            actions = {
                state.selectedTransaction?.let { transaction ->
                    IconButton(
                        onClick = {
                            val reference = transaction.businessReference?.takeIf { it.isNotBlank() }
                                ?: transaction.reference
                            shareReceipt(
                                context,
                                "KoboPay transaction receipt $reference",
                                walletTransactionReceiptText(transaction)
                            )
                        }
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = "Share transaction receipt")
                    }
                }
            }
        )
        Spacer(Modifier.height(20.dp))
        when {
            state.detailLoading -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Spacer(Modifier.height(12.dp))
                Text(
                    "Loading transaction…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            state.detailErrorMessage != null -> Column(Modifier.fillMaxWidth()) {
                Text(
                    state.detailErrorMessage,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
                if (state.detailErrorRetryable) {
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = onRetry) {
                        Text("Try again", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            state.selectedTransaction == null -> Text("Transaction not found.")
            else -> {
                val transaction = state.selectedTransaction
                val credit = transaction.direction.equals("CREDIT", true)
                val withdrawalJournal = transaction.isWithdrawalJournal()
                val withdrawalRef = transaction.linkedWithdrawalReference()
                val depositRef = transaction.linkedDepositReference()
                val timestamp = formatWalletTransactionDateTime(transaction.createdAt)
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(20.dp)) {
                        Text(transaction.description, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                signedAmountLabel(transaction.amountKobo, transaction.direction),
                                style = MaterialTheme.typography.headlineMedium,
                                color = if (credit) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            if (withdrawalJournal) {
                                WithdrawalStatusBadge(transaction.authoritativeStatus())
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        when {
                            withdrawalJournal -> {
                                DetailLine("Withdrawal status", walletTransactionStatusLabel(transaction))
                                withdrawalRef?.let { DetailLine("Withdrawal reference", it) }
                                walletJournalRoleLabel(transaction)?.let { role ->
                                    DetailLine(
                                        "Journal role",
                                        when (role) {
                                            "Hold" -> "Hold — funds reserved, not payout completion"
                                            "Hold release" -> "Hold release — reserved funds returned to wallet"
                                            else -> role
                                        }
                                    )
                                }
                                DetailLine("Ledger journal status", "Posted (journal entry only)")
                            }
                            depositRef != null -> {
                                DetailLine("Deposit status", walletTransactionStatusLabel(transaction))
                                DetailLine("Deposit reference", depositRef)
                                DetailLine("Ledger journal status", statusLabel(transaction.status))
                            }
                            else -> {
                                DetailLine("Ledger status", statusLabel(transaction.status))
                                DetailLine("Reference", transaction.reference)
                            }
                        }
                        DetailLine("Type", transaction.type.replace('_', ' '))
                        DetailLine("Description", transaction.description)
                        DetailLine("Direction", directionLabel(transaction.direction))
                        DetailLine("Ledger transaction", transaction.id)
                        DetailLine("Date", timestamp.date)
                        DetailLine("Time", timestamp.time)
                    }
                }
                Spacer(Modifier.height(12.dp))
                when {
                    withdrawalJournal -> {
                        WithdrawalInfoBanner(
                            title = "Ledger posting ≠ bank payout",
                            message = if (withdrawalRef != null) {
                                "A posted hold debit only reserves the amount in your wallet. " +
                                    "The bank payout completes only after Paystack approves the transfer " +
                                    "and KoboPay independently verifies it."
                            } else {
                                "This hold journal is posted, but the server did not attach a live " +
                                    "withdrawal status. Open Withdrawals to view the authoritative payout status."
                            }
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = {
                                if (withdrawalRef != null) onOpenWithdrawal(withdrawalRef) else onOpenWithdrawals()
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text(if (withdrawalRef != null) "Open withdrawal receipt" else "Open withdrawal history")
                        }
                    }
                    depositRef != null -> {
                        OutlinedButton(
                            onClick = { onOpenDeposit(depositRef) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("Open deposit receipt")
                        }
                    }
                    else -> Text(
                        "Read-only wallet ledger record. Balances come directly from KoboPay's posted journal.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Column(Modifier.padding(vertical = 7.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
