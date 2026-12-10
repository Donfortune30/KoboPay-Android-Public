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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kobopay.app.data.withdrawals.BankDto
import com.kobopay.app.ui.components.PrimaryButton
import com.kobopay.app.ui.components.ScreenHeader
import com.kobopay.app.ui.withdrawals.PayoutExecutionBanner
import com.kobopay.app.ui.withdrawals.WithdrawalDetailCard
import com.kobopay.app.ui.withdrawals.WithdrawalDetailRow
import com.kobopay.app.ui.withdrawals.WithdrawalMessageBlock
import com.kobopay.app.ui.withdrawals.WithdrawalNoticeCard
import com.kobopay.app.ui.withdrawals.WithdrawalUiState
import com.kobopay.app.ui.withdrawals.displayMaskedAccount
import com.kobopay.app.ui.withdrawals.isValidNuban

/**
 * Bank directory search, 10-digit NUBAN resolution, and beneficiary save.
 *
 * Only the server-returned account name is displayed after resolution. As soon
 * as verification succeeds the editable NUBAN field is replaced by the masked
 * server projection so raw digits are not left on screen.
 */
@Composable
fun AddBeneficiaryScreen(
    state: WithdrawalUiState,
    onLoadBanks: () -> Unit,
    onBankSearchChange: (String) -> Unit,
    onSelectBank: (BankDto) -> Unit,
    onClearSelectedBank: () -> Unit,
    onAccountNumberChange: (String) -> Unit,
    onVerifyAccount: () -> Unit,
    onSaveBeneficiary: () -> Unit,
    onBack: () -> Unit
) {
    val selectedBank = state.selectedBank
    val verification = state.verification

    BackHandler(enabled = state.addBeneficiaryBusy) {
        // Do not pop the shared Add-Beneficiary screen mid resolve/save.
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(8.dp))
        ScreenHeader(
            title = "Add bank account",
            subtitle = "Verify a Nigerian NUBAN account before withdrawing",
            onBack = if (state.addBeneficiaryBusy) null else onBack
        )

        if (state.payoutExecution?.enabled == false) {
            PayoutExecutionBanner(state.payoutExecution)
            Spacer(Modifier.height(12.dp))
        }

        // Step 1 — bank directory & search
        if (selectedBank == null) {
            Text(
                text = "1. Choose your bank",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = state.bankSearch,
                onValueChange = onBankSearchChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Search banks") },
                placeholder = { Text("e.g. GTBank, Access, Zenith, Opay") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (state.bankSearch.isNotEmpty()) {
                        IconButton(onClick = { onBankSearchChange("") }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear search")
                        }
                    }
                },
                shape = RoundedCornerShape(14.dp)
            )
            Spacer(Modifier.height(8.dp))
            when {
                state.isLoadingBanks && state.banks.isEmpty() -> {
                    WithdrawalMessageBlock(
                        title = "Loading Nigerian banks…",
                        subtitle = "Fetching the NUBAN bank directory from KoboPay.",
                        showSpinner = true
                    )
                }
                state.banksError != null && state.banks.isEmpty() -> {
                    WithdrawalNoticeCard(
                        message = state.banksError,
                        isError = true,
                        actionLabel = "Try again",
                        onAction = onLoadBanks
                    )
                }
                state.filteredBanks.isEmpty() && state.hasLoadedBanks -> {
                    WithdrawalMessageBlock(
                        title = "No matching banks",
                        subtitle = "No active NUBAN bank matches “${state.bankSearch}”. " +
                            "Check the spelling and try again.",
                        icon = Icons.Filled.AccountBalance,
                        actionLabel = "Clear search",
                        onAction = { onBankSearchChange("") }
                    )
                }
                else -> {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                    ) {
                        LazyColumn(modifier = Modifier.fillMaxWidth()) {
                            items(state.filteredBanks, key = { it.code }) { bank ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectBank(bank) }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.AccountBalance,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Text(
                                        text = bank.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "${state.filteredBanks.size} bank" +
                            (if (state.filteredBanks.size == 1) "" else "s") +
                            if (state.bankSearch.isBlank()) " · search to filter" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = "1. Selected bank",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AccountBalance,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = selectedBank.name,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onClearSelectedBank,
                            enabled = !state.isResolving && !state.isSavingBeneficiary
                        ) { Text("Change") }
                    }
                }

                Spacer(Modifier.height(20.dp))
                Text(
                    text = if (verification == null) "2. Verify account number" else "2. Verified account",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(8.dp))

                if (verification == null) {
                    OutlinedTextField(
                        value = state.accountNumberInput,
                        onValueChange = onAccountNumberChange,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = !state.isResolving,
                        label = { Text("10-digit NUBAN account number") },
                        placeholder = { Text("0123456789") },
                        isError = state.accountError != null,
                        supportingText = {
                            Text(
                                text = state.accountError
                                    ?: "${state.accountNumberInput.length}/10 digits · never stored unmasked",
                                color = if (state.accountError != null) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        },
                        // NumberPassword disables keyboard personalised learning/suggestions for PII.
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        shape = RoundedCornerShape(14.dp)
                    )
                    if (state.resolveError != null) {
                        Spacer(Modifier.height(8.dp))
                        WithdrawalNoticeCard(message = state.resolveError, isError = true)
                    }
                    Spacer(Modifier.height(12.dp))
                    PrimaryButton(
                        text = "Verify account",
                        onClick = onVerifyAccount,
                        isLoading = state.isResolving
                    )
                    if (!state.isResolving && !isValidNuban(state.accountNumberInput)) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Enter all 10 digits to verify with ${selectedBank.name}.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    WithdrawalDetailCard(title = "Account confirmed by bank") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Name returned by ${verification.bankName}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        WithdrawalDetailRow("Account name", verification.accountName)
                        WithdrawalDetailRow("Bank", verification.bankName)
                        WithdrawalDetailRow(
                            "Account number",
                            displayMaskedAccount(verification.accountNumberMasked)
                        )
                        WithdrawalDetailRow(
                            "Re-verification",
                            "Required again after 24 hours"
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Check that this name matches the account owner you intend to pay. " +
                            "KoboPay cannot recover transfers sent to someone else's account.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (state.saveBeneficiaryError != null) {
                        Spacer(Modifier.height(10.dp))
                        WithdrawalNoticeCard(message = state.saveBeneficiaryError, isError = true)
                    }
                    Spacer(Modifier.height(14.dp))
                    PrimaryButton(
                        text = "Save & use this account",
                        onClick = onSaveBeneficiary,
                        isLoading = state.isSavingBeneficiary
                    )
                    TextButton(
                        onClick = { onAccountNumberChange("") },
                        enabled = !state.isSavingBeneficiary,
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    ) {
                        Text("Use a different account number")
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
