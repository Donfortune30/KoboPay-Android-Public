package com.kobopay.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.DialogProperties
import com.kobopay.app.data.wallet.formatNgn
import com.kobopay.app.ui.receipts.shareReceipt
import com.kobopay.app.ui.receipts.withdrawalReceiptText
import com.kobopay.app.ui.components.ScreenHeader
import com.kobopay.app.ui.withdrawals.PayoutExecutionBanner
import com.kobopay.app.ui.withdrawals.WithdrawalDetailCard
import com.kobopay.app.ui.withdrawals.WithdrawalDetailRow
import com.kobopay.app.ui.withdrawals.WithdrawalDetailUiState
import com.kobopay.app.ui.withdrawals.WithdrawalErrorKind
import com.kobopay.app.ui.withdrawals.WithdrawalMessageBlock
import com.kobopay.app.ui.withdrawals.WithdrawalNoticeCard
import com.kobopay.app.ui.withdrawals.WithdrawalStatusBadge
import com.kobopay.app.ui.withdrawals.auditEventLabel
import com.kobopay.app.ui.withdrawals.displayMaskedAccount
import com.kobopay.app.ui.withdrawals.formatWithdrawalTimestamp
import com.kobopay.app.ui.withdrawals.providerStageLabel
import com.kobopay.app.ui.withdrawals.shouldPollWithdrawalDetail
import com.kobopay.app.ui.withdrawals.shortWithdrawalReference
import com.kobopay.app.ui.withdrawals.withdrawalFailureLabel
import com.kobopay.app.ui.withdrawals.withdrawalStatusDetail
import com.kobopay.app.ui.withdrawals.withdrawalStatusLabel

/**
 * Withdrawal receipt & live server status.
 *
 * Refresh performs read-only GETs, and sharing copies only what the server
 * returned. The single mutating action — "Send for payout review" — binds a
 * verified beneficiary to a plain RESERVED hold and queues it for operator
 * review; it NEVER triggers a provider dispatch. The screen never infers or
 * asserts completion from a submission response.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WithdrawalDetailScreen(
    state: WithdrawalDetailUiState,
    bankName: String?,
    onRefresh: () -> Unit,
    onRequestCancel: () -> Unit,
    onDismissCancel: () -> Unit,
    onConfirmCancel: () -> Unit,
    onStartNewWithdrawal: () -> Unit,
    onBack: () -> Unit,
    onRequestPayoutQueue: () -> Unit,
    onDismissPayoutQueue: () -> Unit,
    onSelectPayoutQueueBeneficiary: (String) -> Unit,
    onConfirmPayoutQueue: () -> Unit
) {
    val withdrawal = state.withdrawal
    val payout = state.payout
    val context = LocalContext.current

    BackHandler(enabled = state.isCancelling) {
        // Block system back while a cancellation commit is in flight.
    }

    if (state.showCancelConfirmation && withdrawal != null) {
        val held = withdrawal.status.equals("RESERVED", ignoreCase = true)
        AlertDialog(
            onDismissRequest = { if (!state.isCancelling) onDismissCancel() },
            properties = DialogProperties(
                dismissOnBackPress = !state.isCancelling,
                dismissOnClickOutside = !state.isCancelling
            ),
            title = { Text("Cancel this withdrawal?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    if (held) {
                        "Cancel ${formatNgn(withdrawal.amountKobo)} to " +
                            "${displayMaskedAccount(withdrawal.destination.accountNumberMasked)}?\n\n" +
                            "The held amount will be released back to your available balance. " +
                            "This cannot be undone."
                    } else {
                        "Cancel ${formatNgn(withdrawal.amountKobo)} before any funds are held?\n\n" +
                            "This cannot be undone."
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = onConfirmCancel, enabled = !state.isCancelling) {
                    if (state.isCancelling) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Cancelling…")
                        }
                    } else {
                        Text("Yes, cancel withdrawal", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissCancel, enabled = !state.isCancelling) {
                    Text("Keep withdrawal")
                }
            }
        )
    }

    if (state.showPayoutQueue && withdrawal != null) {
        AlertDialog(
            onDismissRequest = { if (!state.payoutQueueSubmitting) onDismissPayoutQueue() },
            properties = DialogProperties(
                dismissOnBackPress = !state.payoutQueueSubmitting,
                dismissOnClickOutside = !state.payoutQueueSubmitting
            ),
            title = { Text("Send for payout review?", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        "Choose the verified beneficiary this payout belongs to. Sending it only " +
                            "queues the withdrawal for operator review — an operator authorizes " +
                            "every payout, and no money moves at this step."
                    )
                    Spacer(Modifier.height(12.dp))
                    if (state.payoutQueueLoading) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Loading verified beneficiaries…")
                        }
                    } else {
                        state.payoutQueueBeneficiaries.forEach { beneficiary ->
                            val selected = beneficiary.id == state.payoutQueueSelectedBeneficiaryId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !state.payoutQueueSubmitting) {
                                        onSelectPayoutQueueBeneficiary(beneficiary.id)
                                    }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (selected) {
                                        Icons.Filled.RadioButtonChecked
                                    } else {
                                        Icons.Filled.RadioButtonUnchecked
                                    },
                                    contentDescription = null,
                                    tint = if (selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                                Spacer(Modifier.width(12.dp))
                                Column {
                                    Text(beneficiary.accountName, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        text = "${beneficiary.bankName} • " +
                                            displayMaskedAccount(beneficiary.accountNumberMasked),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        state.payoutQueueError?.let { message ->
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmPayoutQueue,
                    enabled = state.payoutQueueSelectedBeneficiaryId != null &&
                        !state.payoutQueueSubmitting && !state.payoutQueueLoading
                ) {
                    if (state.payoutQueueSubmitting) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Send for review")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissPayoutQueue,
                    enabled = !state.payoutQueueSubmitting
                ) {
                    Text("Not now")
                }
            }
        )
    }

    PullToRefreshBox(
        isRefreshing = state.isRefreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp)
        ) {
            item(key = "wdr-detail-header") {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ScreenHeader(
                        title = "Withdrawal receipt",
                        subtitle = shortWithdrawalReference(state.reference),
                        onBack = if (state.isCancelling) null else onBack,
                        modifier = Modifier.weight(1f)
                    )
                    if (withdrawal != null) {
                        IconButton(
                            onClick = {
                                shareReceipt(
                                    context,
                                    "KoboPay withdrawal receipt ${withdrawal.reference}",
                                    withdrawalReceiptText(withdrawal, payout, bankName)
                                )
                            }
                        ) {
                            Icon(Icons.Filled.Share, contentDescription = "Share withdrawal receipt")
                        }
                    }
                    IconButton(
                        onClick = onRefresh,
                        enabled = !state.isRefreshing && !state.isLoading && !state.isCancelling
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh withdrawal status")
                    }
                }
            }

            if (state.isLoading && withdrawal == null) {
                item(key = "wdr-detail-loading") {
                    WithdrawalMessageBlock(
                        title = "Loading withdrawal…",
                        subtitle = "Fetching the latest server status and audit trail.",
                        showSpinner = true
                    )
                }
            }

            if (state.loadError != null) {
                item(key = "wdr-detail-load-error") {
                    Spacer(Modifier.height(8.dp))
                    WithdrawalNoticeCard(
                        message = state.loadError,
                        isError = true,
                        actionLabel = if (state.loadErrorKind != WithdrawalErrorKind.SESSION_EXPIRED) {
                            "Try again"
                        } else null,
                        onAction = onRefresh
                    )
                    Spacer(Modifier.height(12.dp))
                }
            }

            if (state.actionMessage != null) {
                item(key = "wdr-detail-action-ok") {
                    WithdrawalNoticeCard(message = state.actionMessage, isError = false)
                    Spacer(Modifier.height(12.dp))
                }
            }
            if (state.actionError != null) {
                item(key = "wdr-detail-action-err") {
                    WithdrawalNoticeCard(message = state.actionError, isError = true)
                    Spacer(Modifier.height(12.dp))
                }
            }

            if (withdrawal != null) {
                item(key = "wdr-detail-hero") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Column(Modifier.padding(20.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = formatNgn(withdrawal.amountKobo),
                                    style = MaterialTheme.typography.headlineMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f)
                                )
                                WithdrawalStatusBadge(withdrawal.status)
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = withdrawalStatusDetail(withdrawal, payout),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            withdrawalFailureLabel(withdrawal.failureCode)?.let { reason ->
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = "Reason: $reason (${withdrawal.failureCode})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                            if (shouldPollWithdrawalDetail(withdrawal)) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = "Live status: this receipt checks KoboPay automatically while open.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }

                if (state.canCancel || state.isCancelling) {
                    item(key = "wdr-detail-cancel") {
                        Button(
                            onClick = onRequestCancel,
                            enabled = !state.isCancelling && !state.isRefreshing,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                            )
                        ) {
                            if (state.isCancelling) {
                                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            } else {
                                Text(
                                    text = if (withdrawal.status.equals("RESERVED", ignoreCase = true)) {
                                        "Cancel & release hold"
                                    } else {
                                        "Cancel withdrawal"
                                    },
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                }

                if (state.canQueuePayout) {
                    item(key = "wdr-detail-queue") {
                        OutlinedButton(
                            onClick = onRequestPayoutQueue,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("Send for payout review", fontWeight = FontWeight.SemiBold)
                        }
                        Text(
                            text = "This withdrawal holds funds but has no payout queued yet. " +
                                "Sending it queues it for operator review — an operator authorizes every payout.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp, bottom = 12.dp)
                        )
                    }
                }

                item(key = "wdr-detail-destination") {
                    WithdrawalDetailCard(title = "Destination account") {
                        WithdrawalDetailRow("Account name", withdrawal.destination.accountName)
                        WithdrawalDetailRow(
                            "Bank",
                            bankName ?: "Bank code ${withdrawal.destination.bankCode}"
                        )
                        WithdrawalDetailRow(
                            "Account number",
                            displayMaskedAccount(withdrawal.destination.accountNumberMasked)
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                }

                if (payout != null || state.payoutExecution != null) {
                    item(key = "wdr-detail-payout") {
                        if (payout != null) {
                            WithdrawalDetailCard(
                                title = if (payout.mode.equals("sandbox", ignoreCase = true)) {
                                    "Sandbox payout verification"
                                } else {
                                    "Payout verification"
                                }
                            ) {
                                WithdrawalDetailRow(
                                    "Provider",
                                    when (payout.provider) {
                                        "paystack_test" -> "Paystack (test mode)"
                                        else -> payout.provider
                                    }
                                )
                                WithdrawalDetailRow(
                                    "Real money moved",
                                    if (payout.realMoneyTransferred) "Yes" else "No — sandbox only"
                                )
                                WithdrawalDetailRow(
                                    "Independently verified",
                                    when {
                                        payout.latestAttempt?.independentlyVerified == true -> "Yes"
                                        else -> "Not yet"
                                    }
                                )
                                payout.latestAttempt?.let { attempt ->
                                    WithdrawalDetailRow(
                                        "Provider status",
                                        providerStageLabel(attempt)
                                    )
                                    attempt.initiatedAt?.let {
                                        WithdrawalDetailRow("Submitted at", formatWithdrawalTimestamp(it))
                                    }
                                }
                                payout.latestAttempt?.independentlyVerifiedAt?.let {
                                    WithdrawalDetailRow("Verified at", formatWithdrawalTimestamp(it))
                                }
                                payout.transferCode?.let {
                                    WithdrawalDetailRow("Transfer code", it, selectable = true)
                                }
                                WithdrawalDetailRow("Payout attempts", payout.attempts.size.toString())
                                payout.latestAttempt?.quarantineReason?.let {
                                    WithdrawalDetailRow("Review reason", it)
                                }
                            }
                        } else {
                            PayoutExecutionBanner(state.payoutExecution)
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                }

                item(key = "wdr-detail-receipt") {
                    WithdrawalDetailCard(title = "Receipt & ledger references") {
                        WithdrawalDetailRow("Reference", withdrawal.reference, selectable = true)
                        WithdrawalDetailRow("Currency", withdrawal.currency)
                        WithdrawalDetailRow("Amount (kobo)", withdrawal.amountKobo)
                        WithdrawalDetailRow("Created", formatWithdrawalTimestamp(withdrawal.createdAt))
                        WithdrawalDetailRow("Last updated", formatWithdrawalTimestamp(withdrawal.updatedAt))
                        withdrawal.reservedAt?.let {
                            WithdrawalDetailRow("Reserved at", formatWithdrawalTimestamp(it))
                        }
                        withdrawal.releasedAt?.let {
                            WithdrawalDetailRow("Released at", formatWithdrawalTimestamp(it))
                        }
                        withdrawal.settledAt?.let {
                            WithdrawalDetailRow("Settled at", formatWithdrawalTimestamp(it))
                        }
                        withdrawal.closedAt?.let {
                            WithdrawalDetailRow("Closed at", formatWithdrawalTimestamp(it))
                        }
                        withdrawal.holdLedgerTransactionId?.let {
                            WithdrawalDetailRow("Hold journal", it, selectable = true)
                        }
                        withdrawal.releaseLedgerTransactionId?.let {
                            WithdrawalDetailRow("Release journal", it, selectable = true)
                        }
                        withdrawal.settlementLedgerTransactionId?.let {
                            WithdrawalDetailRow("Settlement journal", it, selectable = true)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }

                item(key = "wdr-detail-audit-header") {
                    WithdrawalDetailCard(title = "Status timeline") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (state.auditChainIntact) {
                                    Icons.Filled.CheckCircle
                                } else {
                                    Icons.Filled.Shield
                                },
                                contentDescription = null,
                                tint = if (state.auditChainIntact) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (state.auditChainIntact) {
                                    "Backend audit chain verified"
                                } else {
                                    "Audit chain reported by server"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        if (state.auditTrail.isEmpty()) {
                            Text(
                                text = "No audit events returned.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            state.auditTrail.forEachIndexed { index, event ->
                                if (index > 0) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(vertical = 8.dp),
                                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                                    )
                                }
                                Text(
                                    text = auditEventLabel(event.eventType),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "Event · ${event.eventType}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = buildString {
                                        event.fromStatus?.let {
                                            append(withdrawalStatusLabel(it))
                                            append(" → ")
                                        }
                                        append(withdrawalStatusLabel(event.toStatus))
                                        append(" · ")
                                        append(formatWithdrawalTimestamp(event.createdAt))
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (event.reasonCode != null) {
                                    Text(
                                        text = "Reason code: ${event.reasonCode}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }

            item(key = "wdr-detail-actions") {
                OutlinedButton(
                    onClick = onStartNewWithdrawal,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !state.isCancelling
                ) {
                    Text("Back to withdrawals")
                }
                Spacer(Modifier.height(28.dp))
            }
        }
    }
}
