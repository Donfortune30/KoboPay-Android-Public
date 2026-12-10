package com.kobopay.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.kobopay.app.data.auth.User
import com.kobopay.app.ui.auth.AuthUiState
import com.kobopay.app.ui.components.KoboTextField
import com.kobopay.app.ui.components.PrimaryButton
import com.kobopay.app.ui.components.ScreenHeader

/**
 * Edit profile details. Phone number is immutable (it is the login +
 * OTP identity); full name and email can be changed.
 */
@Composable
fun EditProfileScreen(
    user: User?,
    uiState: AuthUiState,
    onSave: (fullName: String, email: String) -> Unit,
    onBack: () -> Unit
) {
    var fullName by rememberSaveable { mutableStateOf(user?.fullName ?: "") }
    var email by rememberSaveable { mutableStateOf(user?.email ?: "") }
    var localError by rememberSaveable { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
    ) {
        Spacer(Modifier.height(16.dp))
        ScreenHeader(
            title = "Edit profile",
            subtitle = "Update your name or email address",
            onBack = onBack
        )
        Spacer(Modifier.height(20.dp))
        KoboTextField(
            value = fullName,
            onValueChange = {
                fullName = it
                localError = null
            },
            label = "Full name",
            leadingIcon = Icons.Filled.Person
        )
        Spacer(Modifier.height(12.dp))
        KoboTextField(
            value = email,
            onValueChange = {
                email = it
                localError = null
            },
            label = "Email address",
            leadingIcon = Icons.Filled.Email,
            keyboardType = KeyboardType.Email
        )
        Spacer(Modifier.height(12.dp))
        Surface(
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "Your phone number (${user?.phone ?: "unknown"}) is your sign-in identity and cannot be changed.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(14.dp)
            )
        }
        if (localError != null) {
            Spacer(Modifier.height(10.dp))
            Surface(
                shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = localError ?: "",
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
        if (uiState.errorMessage != null) {
            Spacer(Modifier.height(10.dp))
            Surface(
                shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = uiState.errorMessage,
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
            text = "Save changes",
            isLoading = uiState.isLoading,
            onClick = {
                if (uiState.isLoading) return@PrimaryButton
                localError = when {
                    fullName.trim().length < 2 -> "Enter your full name."
                    !email.trim().contains('@') -> "Enter a valid email address."
                    else -> null
                }
                if (localError == null) onSave(fullName.trim(), email.trim())
            }
        )
        Spacer(Modifier.height(24.dp))
    }
}
