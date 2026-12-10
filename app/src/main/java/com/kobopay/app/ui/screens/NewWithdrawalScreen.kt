package com.kobopay.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.kobopay.app.data.wallet.formatNgn
import com.kobopay.app.data.withdrawals.BeneficiaryDto
import com.kobopay.app.ui.components.ScreenHeader
import com.kobopay.app.ui.withdrawals.BeneficiaryCard
import com.kobopay.app.ui.withdrawals.PayoutExecutionBanner
import com.kobopay.app.ui.withdrawals.WithdrawalDetailRow
import com.kobopay.app.ui.withdrawals.WithdrawalErrorKind
import com.kobopay.app.ui.withdrawals.WithdrawalInfoBanner
import com.kobopay.app.ui.withdrawals.WithdrawalLimits
import com.kobopay.app.ui.withdrawals.WithdrawalNoticeCard
import com.kobopay.app.ui.withdrawals.WithdrawalUiState
import com.kobopay.app.ui.withdrawals.isBeneficiaryReverifyEligible

/**
 * Withdrawal amount + verified destination selection + explicit review step.
 *
 * Nothing is sent until the customer taps Review and then Confirm. While a
 * submission is in flight, repeated taps are ignored by the ViewModel.
 */
@Composable
fun NewWithdrawalScreen(
    state: WithdrawalUiState,
    phoneVerified: Boolean,
    onAmountChange: (String) -> Unit,
    onQuickAmount: (String) -> Unit,
    onSelectBeneficiary: (String) -> Unit,
    onAddBeneficiary: () -> Unit,
    onReverifyBeneficiary: (BeneficiaryDto) -> Unit,
    onReview: () -> Unit,
    onDismissConfirmation: () -> Unit,
    onConfirmSubmit: () -> Unit,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
    onCheckUncertainStatus: () -> Unit = {}
) {
    val payoutsEnabled = state.payoutsEnabled
    val storageUnavailable = state.dashboardErrorKind == WithdrawalErrorKind.UNAVAILABLE ||
        state.beneficiariesUnavailable
    val blocked = !payoutsEnabled || storageUnavailable

    val confirmation = state.confirmation
    BackHandler(enabled = state.isSubmitting || confirmation != null) {
        if (!state.isSubmitting) onDismissConfirmation()
    }
    if (confirmation != null) {
        val definitiveError = state.submitError != null && !state.canRetrySameAttempt
        AlertDialog(
            onDismissRequest = { if (!state.isSubmitting) onDismissConfirmation() },
            properties = DialogProperties(
                dismissOnBackPress = !state.isSubmitting,
                dismissOnClickOutside = !state.isSubmitting
            ),
            title = { Text("Confirm withdrawal", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        text = confirmation.amountDisplay,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(10.dp))
                    WithdrawalDetailRow("Account name", confirmation.accountName)
                    WithdrawalDetailRow("Bank", confirmation.bankName)
                    WithdrawalDetailRow("Account", confirmation.accountNumberMasked)
                    WithdrawalDetailRow("Amount (kobo)", "${confirmation.amountKobo} kobo")
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    Text(
                        text = "KoboPay places a hold on your available balance first. Submitting " +
                            "this request does not mean the bank payout has completed — the next " +
                            "screen shows the live backend status.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (state.submitError != null) {
                        Spacer(Modifier.height(10.dp))
                        WithdrawalNoticeCard(message = state.submitError, isError = true)
                    }
                    if (state.canRetrySameAttempt && !state.isSubmitting) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "Your hold — and Paystack transfer approval (OTP) — may already " +
                                "be recorded. Check the live status first, or retry safely: KoboPay " +
                                "reuses the exact same request key, so a second payout cannot be created.",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = onCheckUncertainStatus,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Check withdrawal status")
                        }
                    }
                }
            },
            confirmButton = {
                when {
                    state.isSubmitting -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        ) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.size(8.dp))
                            Text("Submitting…")
                        }
                    }
                    definitiveError -> {
                        TextButton(onClick = onDismissConfirmation) {
                            Text("Edit withdrawal")
                        }
                    }
                    else -> {
                        Button(onClick = onConfirmSubmit) {
                            Text(
                                if (state.canRetrySameAttempt) "Retry same request"
                                else "Confirm ${confirmation.amountDisplay}"
                            )
                        }
                    }
                }
            },
            dismissButton = if (!state.isSubmitting && !definitiveError) {
                {
                    TextButton(onClick = onDismissConfirmation) { Text("Edit") }
                }
            } else {
                null
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(8.dp))
        ScreenHeader(
            title = "Withdraw funds",
            subtitle = "${WithdrawalLimits.MIN_NAIRA_LABEL} min · ${WithdrawalLimits.MAX_NAIRA_LABEL} max per withdrawal",
            onBack = if (state.isSubmitting) null else onBack
        )

        if (state.payoutExecution != null) {
            PayoutExecutionBanner(state.payoutExecution)
            Spacer(Modifier.height(12.dp))
        }

        if (state.dashboardErrorKind == WithdrawalErrorKind.UNAVAILABLE && state.dashboardError != null) {
            WithdrawalInfoBanner(
                title = "Withdrawals temporarily unavailable",
                message = state.dashboardError,
                actionLabel = "Check again",
                onAction = onRefresh
            )
            Spacer(Modifier.height(12.dp))
        } else if (state.beneficiariesError != null && state.beneficiariesUnavailable) {
            WithdrawalInfoBanner(
                title = "Bank accounts unavailable",
                message = state.beneficiariesError,
                actionLabel = "Check again",
                onAction = onRefresh
            )
            Spacer(Modifier.height(12.dp))
        }

        if (!phoneVerified) {
            WithdrawalInfoBanner(
                title = "Phone verification required",
                message = "Verify your phone number on your KoboPay account before verifying bank " +
                    "accounts or withdrawing."
            )
            Spacer(Modifier.height(12.dp))
        }

        // Backend balance summary
        val available = state.availableBalanceKobo
        Text(
            text = buildString {
                append("Available balance: ")
                append(available?.let(::formatNgn) ?: "Unavailable")
                state.summary?.let {
                    append("  ·  On hold: ")
                    append(formatNgn(it.reservedBalanceKobo))
                }
            },
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(16.dp))

        // Step 1 — verified beneficiary
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "1. Destination bank account",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onAddBeneficiary, enabled = !state.isSubmitting) {
                Text("+ Add account")
            }
        }
        if (state.beneficiaries.isEmpty()) {
            OutlinedButton(
                onClick = onAddBeneficiary,
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.isSubmitting && payoutsEnabled
            ) {
                Text("Verify & add a bank account first")
            }
        } else {
            state.beneficiaries.forEach { beneficiary ->
                BeneficiaryCard(
                    beneficiary = beneficiary,
                    selected = beneficiary.id == state.selectedBeneficiaryId,
                    onSelect = { if (!state.isSubmitting) onSelectBeneficiary(beneficiary.id) },
                    actionLabel = null,
                    onAction = if (!state.isSubmitting && isBeneficiaryReverifyEligible(beneficiary)) {
                        { onReverifyBeneficiary(beneficiary) }
                    } else {
                        null
                    }
                )
                Spacer(Modifier.height(8.dp))
            }
        }
        if (state.beneficiarySelectionError != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = state.beneficiarySelectionError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        Spacer(Modifier.height(20.dp))

        // Step 2 — exact naira amount
        Text(
            text = "2. Amount (NGN)",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = state.amountInput,
            onValueChange = onAmountChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Amount in naira") },
            placeholder = { Text("e.g. 5000.00") },
            prefix = { Text("₦ ") },
            isError = state.amountError != null,
            supportingText = {
                Text(
                    text = state.amountError
                        ?: "Between ${WithdrawalLimits.MIN_NAIRA_LABEL} and ${WithdrawalLimits.MAX_NAIRA_LABEL}",
                    color = if (state.amountError != null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            shape = RoundedCornerShape(14.dp)
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(100_000L, 500_000L, 1_000_000L).forEach { kobo ->
                AssistChip(
                    onClick = { onQuickAmount(kobo.toString()) },
                    label = { Text(formatNgn(kobo.toString()).removeSuffix(".00")) }
                )
            }
            val maxKobo = available?.toLongOrNull()
                ?.coerceAtMost(WithdrawalLimits.MAX_KOBO)
            if (maxKobo != null && maxKobo >= WithdrawalLimits.MIN_KOBO) {
                AssistChip(
                    onClick = { onQuickAmount(maxKobo.toString()) },
                    label = { Text("Max") }
                )
            }
        }

        if (state.hasRetainedAttempt && state.submitError == null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "An interrupted request attempt is saved. Reviewing the same amount and " +
                    "account will safely reuse its request key.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onReview,
            enabled = !blocked && !state.isSubmitting,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(14.dp)
        ) {
            if (state.isSubmitting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
            } else {
                Text(
                    text = if (blocked) "Withdrawals unavailable" else "Review withdrawal",
                    style = MaterialTheme.typography.titleMedium
                )
            }
        }
        if (blocked) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "New withdrawals are paused until the server enables sandbox payouts and " +
                    "completes storage setup. Your wallet balance is unaffected.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(28.dp))
    }
}
