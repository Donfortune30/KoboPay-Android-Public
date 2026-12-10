package com.kobopay.app.ui.screens

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kobopay.app.ui.components.KoboTextField
import com.kobopay.app.ui.components.PrimaryButton
import com.kobopay.app.ui.components.ScreenHeader
import com.kobopay.app.ui.deposits.DepositErrorKind
import com.kobopay.app.ui.deposits.DepositLimits
import com.kobopay.app.ui.deposits.DepositReceipt
import com.kobopay.app.ui.deposits.DepositUiState
import com.kobopay.app.ui.deposits.checkoutToLaunch
import com.kobopay.app.ui.deposits.depositPaymentBanner

/**
 * Deposit intent screen.
 *
 * The customer enters a naira amount and KoboPay records a pending intent. No
 * provider is configured, so the screen states plainly that nothing is charged
 * and never displays a funded balance.
 */
@Composable
fun DepositScreen(
    state: DepositUiState,
    onAmountChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onStartCheckout: () -> Unit,
    onOpenCheckout: (String) -> Unit,
    onCheckoutReturned: () -> Unit,
    onRefreshHistory: () -> Unit,
    onBack: () -> Unit,
    onOpenDeposit: (String) -> Unit = {}
) {
    // Open the Paystack checkout as soon as the backend hands it over. Waiting
    // for a second tap is what made "Pay with Paystack" look like a no-op: the
    // deposit moved to Awaiting provider and nothing opened.
    var openedCheckoutUrl by rememberSaveable { mutableStateOf<String?>(null) }
    val launchUrl = state.checkoutToLaunch(openedCheckoutUrl)
    LaunchedEffect(launchUrl) {
        if (launchUrl != null) {
            // Marked before the call so a failure cannot retrigger the launch on
            // the next recomposition; the customer retries deliberately instead.
            openedCheckoutUrl = launchUrl
            runCatching { onOpenCheckout(launchUrl) }
        }
    }

    // Coming back from the Paystack checkout only triggers a server-side
    // verification; the app never assumes the payment succeeded.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, state.awaitingCheckoutReturn) {
        if (!state.awaitingCheckoutReturn) {
            onDispose { }
        } else {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) onCheckoutReturned()
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(8.dp))
        ScreenHeader(
            title = "Add money",
            subtitle = "Create a deposit request · NGN only",
            onBack = onBack
        )
        Spacer(Modifier.height(12.dp))

        PaymentUnavailableBanner(state)
        Spacer(Modifier.height(16.dp))

        KoboTextField(
            value = state.amountInput,
            onValueChange = onAmountChange,
            label = "Amount in naira (₦)",
            keyboardType = KeyboardType.Decimal
        )
        Text(
            text = "Minimum ₦0.01 · maximum ${DepositLimits.MAX_NAIRA_LABEL}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp)
        )
        state.amountError?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
        Spacer(Modifier.height(16.dp))

        PrimaryButton(
            text = "Request deposit",
            onClick = onSubmit,
            isLoading = state.isSubmitting
        )

        state.submitError?.let { message ->
            Spacer(Modifier.height(12.dp))
            MessageCard(
                title = when (state.submitErrorKind) {
                    DepositErrorKind.SESSION_EXPIRED -> "Session expired"
                    DepositErrorKind.NETWORK -> "Connection problem"
                    DepositErrorKind.CONFLICT -> "Request already used"
                    DepositErrorKind.DISABLED -> "Deposits are unavailable"
                    DepositErrorKind.VALIDATION -> "Check the amount"
                    else -> "Deposit request failed"
                },
                body = if (state.hasRetainedAttempt) {
                    "$message\n\nYour retry reuses the same request, so it cannot create a duplicate deposit."
                } else {
                    message
                },
                isError = true
            )
        }

        state.receipt?.let { receipt ->
            Spacer(Modifier.height(16.dp))
            ReceiptCard(receipt, wasResent = state.receipt?.isDuplicate == true)
            Spacer(Modifier.height(12.dp))
            PaystackPaymentBlock(
                state = state,
                onStartCheckout = onStartCheckout,
                onOpenCheckout = onOpenCheckout,
                onCheckStatus = onCheckoutReturned
            )
        }
        state.verificationMessage?.let { message ->
            Spacer(Modifier.height(12.dp))
            MessageCard(
                title = if (state.isPaid) "Deposit credited" else "Deposit status",
                body = message,
                isError = false
            )
        }
        state.verificationError?.let { message ->
            Spacer(Modifier.height(12.dp))
            MessageCard(title = "Status check failed", body = message, isError = true)
        }
        state.checkoutError?.let { message ->
            Spacer(Modifier.height(12.dp))
            MessageCard(title = "Paystack checkout", body = message, isError = true)
        }

        Spacer(Modifier.height(24.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Your deposit requests",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onRefreshHistory, enabled = !state.isHistoryLoading) {
                Text(if (state.isHistoryLoading) "Loading…" else "Refresh")
            }
        }
        Text(
            text = "Nothing listed here has been funded. KoboPay records requests only.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        when {
            state.isHistoryLoading && state.history.isEmpty() -> Text("Loading deposit requests…")
            state.historyError != null -> Text(
                text = state.historyError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
            state.history.isEmpty() -> Text(
                text = "No deposit requests yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            else -> state.history.forEach { receipt ->
                HistoryRow(receipt, onOpen = { onOpenDeposit(receipt.reference) })
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun PaystackPaymentBlock(
    state: DepositUiState,
    onStartCheckout: () -> Unit,
    onOpenCheckout: (String) -> Unit,
    onCheckStatus: () -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        // Once a usable checkout is on screen, "Pay with Paystack" would only
        // initialize a second checkout for the same intent: offer "Reopen" instead.
        if (state.canStartCheckout && state.checkout == null) {
            PrimaryButton(
                text = "Pay with Paystack (test)",
                onClick = onStartCheckout,
                isLoading = state.isStartingCheckout
            )
            Text(
                text = "Sandbox checkout only. Use Paystack test cards — no real money moves.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
        val checkout = state.checkout
        if (checkout != null) {
            Spacer(Modifier.height(8.dp))
            PrimaryButton(
                text = "Reopen Paystack checkout",
                onClick = { onOpenCheckout(checkout.authorizationUrl) }
            )
            Text(
                text = "Reference ${checkout.reference} · ${checkout.provider} ${checkout.mode} mode",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
        // Re-checking an existing deposit is always available while it is unpaid:
        // a bank transfer can confirm long after the customer leaves checkout, and
        // refreshing the status must never require starting a second transaction.
        val recheckable = state.receipt != null && !state.isPaid
        if (state.awaitingCheckoutReturn || state.isVerifying || recheckable) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = when {
                    state.isVerifying -> "Checking the payment with Paystack…"
                    state.awaitingCheckoutReturn ->
                        "After paying, return to KoboPay. Your deposit is credited only after Paystack confirms it."
                    else ->
                        "Already paid? KoboPay checks the same deposit with Paystack — this never starts a second transaction."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onCheckStatus, enabled = !state.isVerifying) {
                Text("Check status now")
            }
        }
    }
}

@Composable
private fun PaymentUnavailableBanner(state: DepositUiState) {
    val banner = depositPaymentBanner(state)
    MessageCard(
        title = banner.title,
        body = banner.body,
        isError = state.historyErrorKind == DepositErrorKind.DISABLED
    )
}

@Composable
private fun MessageCard(title: String, body: String, isError: Boolean) {
    val container = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.primaryContainer
    }
    val content = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = container),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = content
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = content,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

@Composable
private fun ReceiptCard(receipt: DepositReceipt, wasResent: Boolean) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = if (wasResent) "Deposit request already recorded" else "Deposit request created",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "This is not a payment confirmation.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Divider()
            DetailRow("Reference", receipt.reference)
            DetailRow("Amount", receipt.amountLabel)
            DetailRow("Status", receipt.statusLabel)
            DetailRow("Requested", receipt.createdLabel)
            Text(
                text = receipt.statusDetail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun HistoryRow(receipt: DepositReceipt, onOpen: () -> Unit) {
    // Every history item opens its deposit detail: the row carries the backend
    // deposit reference, which is what the detail route needs (never a
    // transaction id - an unposted deposit has no ledger transaction at all).
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = receipt.amountLabel,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = receipt.reference,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.primaryContainer
        ) {
            Text(
                text = receipt.statusLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun Divider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
}
