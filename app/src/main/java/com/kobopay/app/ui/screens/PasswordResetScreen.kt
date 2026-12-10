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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Phone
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
import com.kobopay.app.ui.auth.PasswordResetStep
import com.kobopay.app.ui.components.KoboTextField
import com.kobopay.app.ui.components.PrimaryButton
import com.kobopay.app.ui.components.ScreenHeader

/**
 * Two-step password reset backed by the backend OTP flow.
 *  1. ENTER_PHONE — request a reset code (generic response; no account enumeration).
 *  2. ENTER_CODE_AND_PASSWORD — verify the code and set a new password.
 * On success every session (including the current one) is revoked server-side,
 * so the app returns to the sign-in screen.
 */
@Composable
fun PasswordResetScreen(
    uiState: AuthUiState,
    onRequestCode: (phone: String) -> Unit,
    onConfirmReset: (code: String, newPassword: String) -> Unit,
    onUseDifferentPhone: () -> Unit,
    onBack: () -> Unit
) {
    var phone by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var newPassword by rememberSaveable { mutableStateOf("") }
    var confirmPassword by rememberSaveable { mutableStateOf("") }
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
            title = "Reset password",
            subtitle = if (uiState.resetStep == PasswordResetStep.ENTER_PHONE) {
                "We'll send a 6-digit reset code to your phone"
            } else {
                "Enter the code sent to ${uiState.resetPhone ?: "your phone"}"
            },
            onBack = onBack
        )
        Spacer(Modifier.height(20.dp))

        if (uiState.resetDevOtp != null) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Sandbox OTP: ${uiState.resetDevOtp} (no SMS is sent in this environment)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(14.dp)
                )
            }
            Spacer(Modifier.height(16.dp))
        }

        if (uiState.resetStep == PasswordResetStep.ENTER_PHONE) {
            KoboTextField(
                value = phone,
                onValueChange = {
                    phone = it
                    localError = null
                },
                label = "Phone number",
                leadingIcon = Icons.Filled.Phone,
                keyboardType = KeyboardType.Phone
            )
            Spacer(Modifier.height(16.dp))
            ErrorSurface(errorMessage)
            InfoText(uiState.infoMessage)
            Spacer(Modifier.height(24.dp))
            PrimaryButton(
                text = "Send reset code",
                isLoading = uiState.isLoading,
                onClick = {
                    if (uiState.isLoading) return@PrimaryButton
                    localError = if (phone.trim().length < 8) {
                        "Enter the phone number you registered with."
                    } else {
                        null
                    }
                    if (localError == null) onRequestCode(phone.trim())
                }
            )
            Spacer(Modifier.height(16.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "If the account exists and the phone is verified, a reset code will be sent. Unverified accounts must finish registration first.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(14.dp)
                )
            }
        } else {
            KoboTextField(
                value = code,
                onValueChange = {
                    code = it.filter { char -> char.isDigit() }.take(6)
                    localError = null
                },
                label = "6-digit reset code",
                leadingIcon = Icons.Filled.Dialpad,
                keyboardType = KeyboardType.Number
            )
            Spacer(Modifier.height(12.dp))
            KoboTextField(
                value = newPassword,
                onValueChange = {
                    newPassword = it
                    localError = null
                },
                label = "New password (at least 8 characters)",
                leadingIcon = Icons.Filled.Lock,
                isPassword = true
            )
            Spacer(Modifier.height(12.dp))
            KoboTextField(
                value = confirmPassword,
                onValueChange = {
                    confirmPassword = it
                    localError = null
                },
                label = "Confirm new password",
                leadingIcon = Icons.Filled.Lock,
                isPassword = true
            )
            Spacer(Modifier.height(10.dp))
            ErrorSurface(errorMessage)
            InfoText(uiState.infoMessage)
            Spacer(Modifier.height(24.dp))
            PrimaryButton(
                text = "Reset password",
                isLoading = uiState.isLoading,
                onClick = {
                    if (uiState.isLoading) return@PrimaryButton
                    localError = when {
                        code.length != 6 -> "Enter the 6-digit reset code."
                        newPassword.length < 8 -> "Password must be at least 8 characters."
                        newPassword != confirmPassword -> "The passwords do not match."
                        else -> null
                    }
                    if (localError == null) onConfirmReset(code, newPassword)
                }
            )
            Spacer(Modifier.height(8.dp))
            TextButton(
                onClick = onUseDifferentPhone,
                enabled = !uiState.isLoading,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Use a different phone number")
            }
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Resetting your password signs you out of all sessions. OTPs expire after a few minutes and are attempt-limited.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(14.dp)
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ErrorSurface(message: String?) {
    if (message == null) return
    Spacer(Modifier.height(10.dp))
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = message,
            color = MaterialTheme.colorScheme.onErrorContainer,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(12.dp)
        )
    }
}

@Composable
private fun InfoText(message: String?) {
    if (message == null) return
    Spacer(Modifier.height(10.dp))
    Text(
        text = message,
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.bodySmall
    )
}
