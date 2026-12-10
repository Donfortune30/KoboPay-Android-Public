package com.kobopay.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kobopay.app.data.auth.User
import com.kobopay.app.ui.components.DemoBadge
import com.kobopay.app.ui.components.DemoInfoDialog
import com.kobopay.app.ui.components.ScreenHeader

@Composable
fun ProfileScreen(
    user: User?,
    onLogout: () -> Unit,
    onEditProfile: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenSecurity: () -> Unit,
    onOpenSupport: () -> Unit
) {
    var dialogMessage by rememberSaveable { mutableStateOf<String?>(null) }

    dialogMessage?.let {
        DemoInfoDialog(
            title = "KoboPay sandbox",
            message = it,
            onDismiss = { dialogMessage = null }
        )
    }

    val fullName = user?.fullName ?: "KoboPay Customer"
    val phone = user?.phone ?: "Not available"
    val email = user?.email ?: "Not available"
    val initials = user?.initials ?: "K"
    val kycLabel = when (val status = user?.kycStatus ?: "UNVERIFIED") {
        "UNVERIFIED" -> "Not verified (sandbox)"
        else -> "$status (sandbox)"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(16.dp))
        ScreenHeader(title = "Profile", subtitle = "Your KoboPay account")
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(64.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = initials,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Spacer(Modifier.width(16.dp))
            Column {
                Text(
                    text = fullName,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = phone,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                DemoBadge()
            }
        }
        Spacer(Modifier.height(24.dp))
        SectionTitle("Personal details")
        ProfileInfoRow(Icons.Filled.Person, "Full name", fullName)
        ProfileInfoRow(Icons.Filled.Phone, "Phone number", phone)
        ProfileInfoRow(Icons.Filled.Email, "Email", email)
        Spacer(Modifier.height(20.dp))
        SectionTitle("Account")
        ProfileActionRow(
            icon = Icons.Filled.Edit,
            title = "Edit details",
            subtitle = "Change your name or email address"
        ) {
            onEditProfile()
        }
        ProfileActionRow(
            icon = Icons.Filled.Notifications,
            title = "Notifications",
            subtitle = "Deposits, withdrawals and security updates"
        ) {
            onOpenNotifications()
        }
        ProfileActionRow(
            icon = Icons.Filled.Security,
            title = "Security",
            subtitle = "Change password, view sessions, sign out everywhere"
        ) {
            onOpenSecurity()
        }
        ProfileActionRow(
            icon = Icons.Filled.HelpOutline,
            title = "Help & support",
            subtitle = "FAQs and contact the support team"
        ) {
            onOpenSupport()
        }
        Spacer(Modifier.height(20.dp))
        SectionTitle("KYC status")
        ProfileActionRow(
            icon = Icons.Filled.Info,
            title = "Identity verification",
            subtitle = kycLabel
        ) {
            dialogMessage = "Identity verification is not completed for this sandbox account. No government identity check has been performed."
        }
        Spacer(Modifier.height(28.dp))
        OutlinedButton(
            onClick = onLogout,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.colorScheme.error
            )
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Logout,
                contentDescription = null
            )
            Spacer(Modifier.width(8.dp))
            Text("Log out")
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = "KoboPay sandbox · version 1.0 · No real money or transactions",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(bottom = 8.dp)
    )
}

@Composable
private fun ProfileInfoRow(
    icon: ImageVector,
    label: String,
    value: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.width(16.dp))
        Column {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(text = value, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun ProfileActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.width(16.dp))
        Column {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}