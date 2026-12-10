package com.kobopay.app.ui.navigation

import android.net.Uri

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector

object Routes {
    const val LOGIN = "login"
    const val SIGN_UP = "sign_up"
    const val OTP = "otp"
    const val PASSWORD_RESET = "password_reset"
    const val EDIT_PROFILE = "edit_profile"
    const val NOTIFICATIONS = "notifications"
    const val SUPPORT = "support"
    const val SECURITY = "security"
    const val HOME = "home"
    const val WALLET = "wallet"
    const val PAYMENTS = "payments"
    const val DEPOSIT = "deposit"
    const val PROFILE = "profile"
    const val TRANSACTION_DETAIL = "transaction-detail/{transactionId}"

    /** Deposit detail: keyed by the backend deposit reference, never a transaction id. */
    const val DEPOSIT_DETAIL = "deposit-detail/{depositReference}"

    const val WITHDRAWALS = "withdrawals"
    const val WITHDRAWAL_NEW = "withdrawal-new"
    const val WITHDRAWAL_BENEFICIARY_ADD = "withdrawal-beneficiary-add"
    const val WITHDRAWAL_DETAIL = "withdrawal-detail/{withdrawalReference}"

    fun depositDetail(depositReference: String): String =
        "deposit-detail/" + Uri.encode(depositReference)

    fun withdrawalDetail(withdrawalReference: String): String =
        "withdrawal-detail/" + Uri.encode(withdrawalReference)
}

val mainRoutes = setOf(Routes.HOME, Routes.WALLET, Routes.PAYMENTS, Routes.PROFILE)

private data class BottomDestination(
    val route: String,
    val label: String,
    val icon: ImageVector
)

private val bottomDestinations = listOf(
    BottomDestination(Routes.HOME, "Home", Icons.Filled.Home),
    BottomDestination(Routes.WALLET, "Wallet", Icons.Filled.AccountBalanceWallet),
    BottomDestination(Routes.PAYMENTS, "Payments", Icons.Filled.GridView),
    BottomDestination(Routes.PROFILE, "Profile", Icons.Filled.Person)
)

@Composable
fun KoboPayBottomBar(
    currentRoute: String?,
    onNavigate: (String) -> Unit
) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
        bottomDestinations.forEach { destination ->
            NavigationBarItem(
                selected = currentRoute == destination.route,
                onClick = { onNavigate(destination.route) },
                icon = {
                    Icon(
                        imageVector = destination.icon,
                        contentDescription = destination.label
                    )
                },
                label = { Text(destination.label) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.primary,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            )
        }
    }
}