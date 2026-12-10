package com.kobopay.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kobopay.app.ui.account.SupportUiState
import com.kobopay.app.ui.components.KoboTextField
import com.kobopay.app.ui.components.PrimaryButton
import com.kobopay.app.ui.components.ScreenHeader

private val faqEntries = listOf(
    "How long does a deposit take?" to
        "Deposits are credited only after Paystack confirms the payment. This is usually instant for cards, and can take a few minutes for bank transfers. Refresh the Wallet screen to see updates.",
    "Why is my balance different from my available balance?" to
        "Withdrawals hold the reserved amount while they are being processed. The reserved amount is not available to spend until the withdrawal completes or the hold is released.",
    "My withdrawal is taking long. What should I do?" to
        "Sandbox withdrawals go through operator review. You can track the live status from the Withdrawals screen. If it stays in review or needs attention, contact support and include the withdrawal reference.",
    "I was debited but got no bill/credit. What now?" to
        "Open a ticket below with the related reference (deposit reference, withdrawal reference or transaction id) and we will investigate from both the ledger and the provider side.",
    "How do I change my password?" to
        "Go to Profile → Security → Change password. We'll send a reset code to your phone by SMS and sign out all sessions when you save the new password.",
    "Is my money safe?" to
        "This is a sandbox environment: no real money moves. Balances, ledger entries and payouts are computed end-to-end so the same controls will protect live funds once the service goes live."
)

private val ticketCategories = listOf("DEPOSIT", "WITHDRAWAL", "BENEFICIARY", "ACCOUNT", "SECURITY", "OTHER")

@Composable
fun SupportScreen(
    state: SupportUiState,
    onSubmitTicket: (category: String, subject: String, message: String) -> Unit,
    onBack: () -> Unit
) {
    var selectedCategory by rememberSaveable { mutableStateOf("ACCOUNT") }
    var subject by rememberSaveable { mutableStateOf("") }
    var message by rememberSaveable { mutableStateOf("") }
    var localError by rememberSaveable { mutableStateOf<String?>(null) }
    var expandedFaq by rememberSaveable { mutableStateOf<Int?>(null) }

    androidx.compose.runtime.LaunchedEffect(state.infoMessage) {
        if (state.infoMessage != null) {
            subject = ""
            message = ""
            localError = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(16.dp))
        ScreenHeader(
            title = "Help & support",
            subtitle = "Answers, and a direct line to the support team",
            onBack = onBack
        )
        Spacer(Modifier.height(12.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
        ) {
            Text(
                text = "Frequently asked questions",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(8.dp))
            faqEntries.forEachIndexed { index, (question, answer) ->
                val expanded = expandedFaq == index
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                ) {
                    Surface(
                        onClick = { expandedFaq = if (expanded) null else index },
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text(
                                text = question,
                                style = MaterialTheme.typography.bodyLarge
                            )
                            androidx.compose.animation.AnimatedVisibility(visible = expanded) {
                                Text(
                                    text = answer,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 8.dp)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            Text(
                text = "Contact support",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Describe the issue and include any related reference. We'll respond in the app.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Category",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(6.dp))
            CategoryChips(
                categories = ticketCategories,
                selected = selectedCategory,
                onSelected = { selectedCategory = it }
            )
            Spacer(Modifier.height(12.dp))
            KoboTextField(
                value = subject,
                onValueChange = {
                    subject = it
                    localError = null
                },
                label = "Subject (e.g. Withdrawal stuck — ref wdr_…)"
            )
            Spacer(Modifier.height(12.dp))
            KoboTextField(
                value = message,
                onValueChange = {
                    message = it
                    localError = null
                },
                label = "Describe the issue (at least 10 characters)"
            )
            if (localError != null) {
                Spacer(Modifier.height(8.dp))
                ErrorText(localError ?: "")
            }
            if (state.errorMessage != null) {
                Spacer(Modifier.height(8.dp))
                ErrorText(state.errorMessage)
            }
            if (state.infoMessage != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = state.infoMessage,
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Spacer(Modifier.height(16.dp))
            PrimaryButton(
                text = "Send support request",
                isLoading = state.isSubmitting,
                onClick = {
                    if (state.isSubmitting) return@PrimaryButton
                    localError = when {
                        subject.trim().length < 3 -> "Give your ticket a short subject."
                        message.trim().length < 10 -> "Describe the issue in at least 10 characters."
                        else -> null
                    }
                    if (localError == null) onSubmitTicket(selectedCategory, subject, message)
                }
            )

            Spacer(Modifier.height(20.dp))
            Text(
                text = "Your recent tickets",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(8.dp))
            if (state.tickets.isEmpty()) {
                Text(
                    text = "No tickets yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                state.tickets.take(10).forEach { ticket ->
                    androidx.compose.foundation.layout.Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp)
                    ) {
                        androidx.compose.foundation.layout.Row(
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = ticket.subject,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = ticket.status,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Text(
                            text = "${ticket.category} · ${ticket.id.take(8)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    HorizontalDivider()
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
private fun CategoryChips(
    categories: List<String>,
    selected: String,
    onSelected: (String) -> Unit
) {
    // Two rows of chips so all categories are reachable on small screens.
    val rows = categories.chunked(3)
    androidx.compose.foundation.layout.Column(
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)
    ) {
        rows.forEach { row ->
            androidx.compose.foundation.layout.Row(
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)
            ) {
                row.forEach { category ->
                    FilterChip(
                        selected = selected == category,
                        onClick = { onSelected(category) },
                        label = { Text(category) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ErrorText(message: String) {
    Text(
        text = message,
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall
    )
}
