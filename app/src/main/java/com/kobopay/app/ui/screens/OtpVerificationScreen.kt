package com.kobopay.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.kobopay.app.ui.auth.AuthUiState
import com.kobopay.app.ui.components.KoboTextField
import com.kobopay.app.ui.components.PrimaryButton
import com.kobopay.app.ui.components.ScreenHeader

@Composable
fun OtpVerificationScreen(
    phone: String,
    devOtp: String?,
    uiState: AuthUiState,
    onVerify: (String) -> Unit,
    onResend: () -> Unit,
    onBack: () -> Unit
) {
    var code by rememberSaveable { mutableStateOf("") }
    var localError by rememberSaveable { mutableStateOf<String?>(null) }

    val errorMessage = uiState.errorMessage ?: localError

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
    ) {
        Spacer(Modifier.height(16.dp))
        ScreenHeader(
            title = "Verify phone",
            subtitle = "Enter the 6-digit code for $phone",
            onBack = onBack
        )
        Spacer(Modifier.height(20.dp))
        if (devOtp != null) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Sandbox OTP: $devOtp (no SMS is sent in this environment)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(14.dp)
                )
            }
            Spacer(Modifier.height(16.dp))
        }
        KoboTextField(
            value = code,
            onValueChange = {
                code = it.filter { char -> char.isDigit() }.take(6)
                localError = null
            },
            label = "6-digit code",
            leadingIcon = Icons.Filled.Dialpad,
            keyboardType = KeyboardType.Number
        )
        if (errorMessage != null) {
            Spacer(Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = errorMessage,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
        if (uiState.infoMessage != null) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = uiState.infoMessage,
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodySmall
            )
        }
        Spacer(Modifier.height(24.dp))
        PrimaryButton(
            text = "Verify and continue",
            isLoading = uiState.isLoading,
            onClick = {
                localError = if (code.length != 6) {
                    "Enter the 6-digit verification code."
                } else {
                    null
                }
                if (localError == null) onVerify(code)
            }
        )
        Spacer(Modifier.height(8.dp))
        TextButton(
            onClick = onResend,
            enabled = !uiState.isLoading,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Resend code")
        }
        Spacer(Modifier.height(16.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "OTPs expire after a few minutes and are attempt-limited. This sandbox never sends real SMS messages.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(14.dp)
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}