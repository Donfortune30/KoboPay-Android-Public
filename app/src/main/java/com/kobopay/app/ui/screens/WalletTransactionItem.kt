package com.kobopay.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kobopay.app.data.wallet.WalletTransaction
import com.kobopay.app.data.wallet.formatWalletTransactionDateTime
import com.kobopay.app.ui.wallet.authoritativeStatus
import com.kobopay.app.ui.wallet.isDeletableTransaction
import com.kobopay.app.ui.wallet.displayReference
import com.kobopay.app.ui.wallet.isCreditDirection
import com.kobopay.app.ui.wallet.isWithdrawalJournal
import com.kobopay.app.ui.wallet.shouldShowTransactionStatus
import com.kobopay.app.ui.wallet.signedAmountLabel
import com.kobopay.app.ui.wallet.walletAmountCaption
import com.kobopay.app.ui.wallet.walletJournalRoleLabel
import com.kobopay.app.ui.wallet.walletTransactionStatusLabel
import com.kobopay.app.ui.withdrawals.WithdrawalStatusBadge

/**
 * One wallet activity row: explicit Credit/Debit (and Hold/Hold-release role),
 * signed amount, local date/time, business reference (`wdr_...` when linked), and
 * the AUTHORITATIVE withdrawal/deposit status — never raw ledger `POSTED` for a
 * withdrawal hold.
 */
@Composable
fun WalletTransactionItem(
    transaction: WalletTransaction,
    onClick: () -> Unit,
    onDelete: ((transaction: WalletTransaction) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val credit = isCreditDirection(transaction.direction)
    val withdrawalRow = transaction.isWithdrawalJournal()
    val timestamp = formatWalletTransactionDateTime(transaction.createdAt)
    val meta = listOf(timestamp.date, timestamp.time)
        .filter { it.isNotBlank() }
        .joinToString(" · ")
    val deletable = onDelete != null && isDeletableTransaction(transaction)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Surface(
            shape = CircleShape,
            color = if (credit) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(42.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (credit) Icons.Filled.ArrowDownward else Icons.Filled.ArrowUpward,
                    contentDescription = if (credit) "Money in" else "Money out",
                    tint = if (credit) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                walletJournalRoleLabel(transaction)?.let { role ->
                    JournalRolePill(role.uppercase())
                    Spacer(Modifier.width(6.dp))
                }
                if (!withdrawalRow) {
                    DirectionPill(credit = credit)
                    if (shouldShowTransactionStatus(transaction)) {
                        Spacer(Modifier.width(6.dp))
                        StatusPill(walletTransactionStatusLabel(transaction))
                    }
                }
            }
            if (!withdrawalRow) Spacer(Modifier.height(4.dp))
            Text(
                text = transaction.description,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (meta.isNotEmpty()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = "Ref ${transaction.displayReference()}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = signedAmountLabel(transaction.amountKobo, transaction.direction),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (credit) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(3.dp))
            if (withdrawalRow) {
                WithdrawalStatusBadge(status = transaction.authoritativeStatus())
                Text(
                    text = walletAmountCaption(transaction),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
            } else {
                Text(
                    text = walletAmountCaption(transaction),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (deletable) {
            Spacer(Modifier.width(8.dp))
            IconButton(
                onClick = { onDelete?.invoke(transaction) },
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Delete transaction",
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun DirectionPill(credit: Boolean) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (credit) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        }
    ) {
        Text(
            text = if (credit) "CREDIT" else "DEBIT",
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = if (credit) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}

@Composable
private fun JournalRolePill(label: String) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun StatusPill(label: String) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Text(
            text = label.uppercase(),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}
