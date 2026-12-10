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
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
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
import com.kobopay.app.ui.auth.AuthUiState
import com.kobopay.app.ui.components.KoboTextField
import com.kobopay.app.ui.components.PrimaryButton
import com.kobopay.app.ui.components.ScreenHeader

@Composable
fun CreateAccountScreen(
    uiState: AuthUiState,
    onCreateAccount: (fullName: String, phone: String, email: String, password: String) -> Unit,
    onBack: () -> Unit
) {
    var fullName by rememberSaveable { mutableStateOf("") }
    var phone by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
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
            title = "Create account",
            subtitle = "Open a KoboPay sandbox wallet",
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
        Spacer(Modifier.height(14.dp))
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
        Spacer(Modifier.height(14.dp))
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
        Spacer(Modifier.height(14.dp))
        KoboTextField(
            value = password,
            onValueChange = {
                password = it
                localError = null
            },
            label = "Password",
            leadingIcon = Icons.Filled.Lock,
            isPassword = true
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
        Spacer(Modifier.height(24.dp))
        PrimaryButton(
            text = "Create sandbox account",
            isLoading = uiState.isLoading,
            onClick = {
                localError = when {
                    fullName.isBlank() || phone.isBlank() ||
                        email.isBlank() || password.isBlank() ->
                        "Please fill in all fields."
                    !email.contains("@") -> "Enter a valid email address."
                    password.length < 8 ->
                        "Password must be at least 8 characters."
                    else -> null
                }
                if (localError == null) {
                    onCreateAccount(fullName, phone, email, password)
                }
            }
        )
        Spacer(Modifier.height(16.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "Sandbox only — no real account is created. The backend stores a bcrypt password hash and a hashed OTP, never the raw values.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(14.dp)
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}