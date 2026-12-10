package com.kobopay.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kobopay.app.data.deposits.DepositReconciliationDto
import com.kobopay.app.data.deposits.DepositWebhookReceiptDto
import com.kobopay.app.ui.receipts.depositReceiptText
import com.kobopay.app.ui.receipts.shareReceipt
import com.kobopay.app.ui.components.PrimaryButton
import com.kobopay.app.ui.components.ScreenHeader
import com.kobopay.app.ui.deposits.DepositDetailUiState
import com.kobopay.app.ui.deposits.depositDetailActionHint
import com.kobopay.app.ui.deposits.depositDetailActionLabel
import com.kobopay.app.ui.deposits.depositDetailAmountLabel
import com.kobopay.app.ui.deposits.depositDetailCreatedLabel
import com.kobopay.app.ui.deposits.depositDetailExpiryLabel
import com.kobopay.app.ui.deposits.depositDetailProviderLabel
import com.kobopay.app.ui.deposits.depositDetailReferenceLabel
import com.kobopay.app.ui.deposits.depositDetailStatusLabel
import com.kobopay.app.ui.deposits.depositReconciliationExplanation
import com.kobopay.app.ui.deposits.depositReconciliationHeadline
import com.kobopay.app.ui.deposits.depositWebhookHeadline

/**
 * One deposit, explained (Phase 5E).
 *
 * Shows what the backend recorded for this deposit reference: amount, dates,
 * provider, provider reference, status and the evidence behind it. Actions: a
 * status check that makes the *server* re-verify with Paystack, and sharing a
 * plain-text snapshot of exactly what the server returned. The screen never
 * asserts that a deposit was paid.
 */
@Composable
fun DepositDetailScreen(
    state: DepositDetailUiState,
    onRefresh: () -> Unit,
    onCheckStatus: () -> Unit,
    onBack: () -> Unit,
    onStartNewDeposit: () -> Unit
) {
    val evidence = state.evidence
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        ScreenHeader(
            title = "Deposit details",
            subtitle = "Reference ${state.reference}",
            onBack = onBack,
            actions = {
                if (state.evidence != null || state.deposit != null) {
                    val reference = state.evidence?.reference ?: state.deposit?.reference ?: state.reference
                    IconButton(
                        onClick = {
                            shareReceipt(
                                context,
                                "KoboPay deposit receipt $reference",
                                depositReceiptText(state.deposit, state.evidence)
                            )
                        }
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = "Share deposit receipt")
                    }
                }
            }
        )

        if (state.isLoading && evidence == null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 32.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                CircularProgressIndicator()
            }
            return@Column
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            )
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    text = depositDetailAmountLabel(evidence, state.deposit),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = depositDetailStatusLabel(evidence, state.deposit),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = state.summary,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        if (state.loadError != null) {
            Spacer(Modifier.height(12.dp))
            NoticeCard(
                message = state.loadError,
                isError = true,
                actionLabel = "Try again",
                onAction = onRefresh
            )
        }

        if (state.actionError != null) {
            Spacer(Modifier.height(12.dp))
            NoticeCard(message = state.actionError, isError = true)
        }

        if (state.actionMessage != null) {
            Spacer(Modifier.height(12.dp))
            NoticeCard(
                message = state.actionMessage,
                isError = false,
                actionLabel = if (state.credited) null else "Refresh",
                onAction = if (state.credited) null else onRefresh
            )
        }

        Spacer(Modifier.height(16.dp))
        DetailCard(title = "Payment details") {
            DetailRow("Amount", depositDetailAmountLabel(evidence, state.deposit))
            DetailRow("Status", depositDetailStatusLabel(evidence, state.deposit))
            DetailRow("Provider", depositDetailProviderLabel(evidence))
            DetailRow("Provider reference", depositDetailReferenceLabel(evidence))
            DetailRow("Deposit reference", state.reference)
            DetailRow("Created", depositDetailCreatedLabel(evidence))
            DetailRow("Expires", depositDetailExpiryLabel(evidence))
            evidence?.verifiedAt?.let { DetailRow("Paystack confirmed", it) }
            evidence?.postedAt?.let { DetailRow("Credited", it) }
            evidence?.ledgerTransactionId?.let { DetailRow("Ledger entry", it) }
        }

        if (evidence != null && evidence.reconciliation.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            DetailCard(title = "Reconciliation checks") {
                evidence.reconciliation.take(5).forEachIndexed { index, record ->
                    if (index > 0) HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    ReconciliationRow(record)
                }
            }
        }

        if (evidence != null && evidence.webhooks.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            DetailCard(title = "Paystack notifications") {
                evidence.webhooks.take(5).forEachIndexed { index, receipt ->
                    if (index > 0) HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    WebhookRow(receipt)
                }
            }
        }

        if (evidence != null && !evidence.webhooksReadable) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Paystack notifications could not be read on this deployment. " +
                    "The status above still comes from KoboPay's own records.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(20.dp))

        val actionLabel = depositDetailActionLabel(evidence?.recovery)
        if (actionLabel != null) {
            PrimaryButton(
                text = actionLabel,
                onClick = onCheckStatus,
                isLoading = state.isRecovering
            )
        } else {
            depositDetailActionHint(evidence?.recovery)?.let { hint ->
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (evidence?.classification == "EXPIRED_UNPAID") {
                Spacer(Modifier.height(12.dp))
                PrimaryButton(
                    text = "Start a new deposit",
                    onClick = onStartNewDeposit
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onRefresh, enabled = state.canRefresh) {
            Text(if (state.isLoading) "Refreshing…" else "Refresh details")
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = "Nothing on this screen can credit your wallet. Money is added only after " +
                "Paystack confirms the payment and KoboPay verifies it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun DetailCard(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            modifier = Modifier.weight(1.3f),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun ReconciliationRow(record: DepositReconciliationDto) {
    Column {
        Text(
            text = depositReconciliationHeadline(record),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )
        Text(
            text = buildString {
                append(record.source ?: "unknown source")
                append(" · ")
                append(record.at ?: "time not recorded")
                record.providerStatus?.let { append(" · Paystack: $it") }
                record.providerCurrency?.let { append(" · $it") }
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        depositReconciliationExplanation(record)?.let { explanation ->
            Spacer(Modifier.height(4.dp))
            Text(
                text = explanation,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun WebhookRow(receipt: DepositWebhookReceiptDto) {
    Column {
        Text(
            text = depositWebhookHeadline(receipt),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )
        Text(
            text = buildString {
                append(receipt.at ?: "time not recorded")
                if (receipt.attempts > 1) append(" · ${receipt.attempts} attempts")
                receipt.lastErrorCode?.let { append(" · $it") }
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun NoticeCard(
    message: String,
    isError: Boolean,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = if (isError) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        }
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isError) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSecondaryContainer
                }
            )
            if (actionLabel != null && onAction != null) {
                TextButton(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}
