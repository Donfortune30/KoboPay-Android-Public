package com.kobopay.app.ui

import androidx.activity.compose.BackHandler

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.kobopay.app.AppContainer
import com.kobopay.app.data.wallet.WalletTransaction
import com.kobopay.app.ui.auth.AuthEvent
import com.kobopay.app.ui.auth.AuthViewModel
import com.kobopay.app.ui.auth.AuthViewModelFactory
import com.kobopay.app.ui.navigation.KoboPayBottomBar
import com.kobopay.app.ui.navigation.Routes
import com.kobopay.app.ui.navigation.mainRoutes
import com.kobopay.app.ui.deposits.DepositDetailViewModel
import com.kobopay.app.ui.deposits.DepositDetailViewModelFactory
import com.kobopay.app.ui.deposits.DepositViewModel
import com.kobopay.app.ui.deposits.attemptCheckoutLaunch
import com.kobopay.app.ui.deposits.isTrustedCheckoutUrl
import com.kobopay.app.ui.deposits.DepositViewModelFactory
import com.kobopay.app.ui.account.NotificationsViewModel
import com.kobopay.app.ui.account.NotificationsViewModelFactory
import com.kobopay.app.ui.account.SecurityViewModel
import com.kobopay.app.ui.account.SecurityViewModelFactory
import com.kobopay.app.ui.account.SupportViewModel
import com.kobopay.app.ui.account.SupportViewModelFactory
import com.kobopay.app.ui.screens.AddBeneficiaryScreen
import com.kobopay.app.ui.screens.CreateAccountScreen
import com.kobopay.app.ui.screens.DepositDetailScreen
import com.kobopay.app.ui.screens.DepositScreen
import com.kobopay.app.ui.screens.EditProfileScreen
import com.kobopay.app.ui.screens.HomeScreen
import com.kobopay.app.ui.screens.LoginScreen
import com.kobopay.app.ui.screens.NotificationsScreen
import com.kobopay.app.ui.screens.PasswordResetScreen
import com.kobopay.app.ui.screens.NewWithdrawalScreen
import com.kobopay.app.ui.screens.OtpVerificationScreen
import com.kobopay.app.ui.screens.PaymentsScreen
import com.kobopay.app.ui.screens.ProfileScreen
import com.kobopay.app.ui.screens.SecurityScreen
import com.kobopay.app.ui.screens.SupportScreen
import com.kobopay.app.ui.screens.TransactionDeletionTarget
import com.kobopay.app.ui.screens.WalletScreen
import com.kobopay.app.ui.screens.WalletTransactionDetailScreen
import com.kobopay.app.ui.screens.WithdrawalDetailScreen
import com.kobopay.app.ui.screens.WithdrawalsScreen
import com.kobopay.app.ui.wallet.TransactionOpenTarget
import com.kobopay.app.ui.wallet.WalletViewModel
import com.kobopay.app.ui.wallet.WalletViewModelFactory
import com.kobopay.app.ui.wallet.transactionOpenDestination
import com.kobopay.app.ui.withdrawals.WithdrawalDetailEvent
import com.kobopay.app.ui.withdrawals.WithdrawalDetailViewModel
import com.kobopay.app.ui.withdrawals.WithdrawalDetailViewModelFactory
import com.kobopay.app.ui.withdrawals.WithdrawalEvent
import com.kobopay.app.ui.withdrawals.WithdrawalViewModel
import com.kobopay.app.ui.withdrawals.WithdrawalViewModelFactory
import kotlinx.coroutines.awaitCancellation

private val authRoutes = setOf(Routes.LOGIN, Routes.SIGN_UP, Routes.OTP, Routes.PASSWORD_RESET)

@Composable
fun KoboPayApp(container: AppContainer) {
    val navController = rememberNavController()
    val authViewModel: AuthViewModel = viewModel(
        factory = AuthViewModelFactory(container.authRepository)
    )
    val authState by authViewModel.uiState.collectAsState()
    val walletViewModel: WalletViewModel = viewModel(
        factory = WalletViewModelFactory(container.walletRepository)
    )
    val walletState by walletViewModel.state.collectAsState()
    val depositViewModel: DepositViewModel = viewModel(
        factory = DepositViewModelFactory(container.depositRepository)
    )
    val depositState by depositViewModel.state.collectAsState()
    val withdrawalViewModel: WithdrawalViewModel = viewModel(
        factory = WithdrawalViewModelFactory(container.withdrawalRepository)
    )
    val withdrawalState by withdrawalViewModel.state.collectAsState()
    val notificationsViewModel: NotificationsViewModel = viewModel(
        factory = NotificationsViewModelFactory(container.accountRepository)
    )
    val notificationsState by notificationsViewModel.state.collectAsState()
    val supportViewModel: SupportViewModel = viewModel(
        factory = SupportViewModelFactory(container.accountRepository)
    )
    val supportState by supportViewModel.state.collectAsState()
    val securityViewModel: SecurityViewModel = viewModel(
        factory = SecurityViewModelFactory(container.authRepository)
    )
    val securityState by securityViewModel.state.collectAsState()
    val session by container.sessionManager.session.collectAsState()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    var balanceVisible by rememberSaveable { mutableStateOf(true) }

    val startDestination = remember {
        val restored = container.sessionManager.session.value
        if (restored != null && !restored.isExpired) Routes.HOME else Routes.LOGIN
    }

    fun openTab(route: String) {
        navController.navigate(route) {
            popUpTo(Routes.HOME) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    /**
     * Wallet activity rows linked to a withdrawal or deposit open their
     * AUTHORITATIVE domain receipt (live payout status), never a raw POSTED
     * ledger record that could be mistaken for payout completion.
     */
    fun openWalletTransaction(transaction: WalletTransaction) {
        val destination = transactionOpenDestination(transaction)
        when (destination.target) {
            TransactionOpenTarget.WITHDRAWAL ->
                navController.navigate(Routes.withdrawalDetail(destination.reference))
            TransactionOpenTarget.DEPOSIT -> {
                depositViewModel.clearMessages()
                depositViewModel.clearReceipt()
                navController.navigate(Routes.depositDetail(destination.reference))
            }
            TransactionOpenTarget.LEDGER ->
                navController.navigate("transaction-detail/${destination.reference}")
        }
    }

    // Validate the restored session against the backend on launch.
    LaunchedEffect(Unit) {
        container.authRepository.refreshSession()
    }

    // Each signed-in customer loads only their server-owned wallet data.
    LaunchedEffect(session?.user?.id) {
        walletViewModel.reset()
        depositViewModel.reset()
        withdrawalViewModel.reset()
        notificationsViewModel.reset()
        supportViewModel.reset()
        securityViewModel.reset()
        if (session != null) {
            walletViewModel.refresh()
            notificationsViewModel.refresh()
        }
    }

    // Share the backend wallet balance as a read-only fallback until withdrawal summary loads.
    LaunchedEffect(walletState.snapshot?.wallet?.balanceKobo) {
        withdrawalViewModel.onWalletBalanceUpdated(walletState.snapshot?.wallet?.balanceKobo)
    }

    // Re-read wallet activity when returning to Home / Wallet so webhook- or
    // sweep-settled withdrawals update both balances and linked activity rows.
    LaunchedEffect(currentRoute) {
        if (session == null) return@LaunchedEffect
        if (
            (currentRoute == Routes.HOME || currentRoute == Routes.WALLET) &&
            walletViewModel.state.value.snapshot != null
        ) {
            walletViewModel.refresh()
        }
        if (currentRoute == Routes.HOME || currentRoute == Routes.PROFILE) {
            notificationsViewModel.refresh()
        }
    }

    // One-shot withdrawal navigation events (submission receipt & saved beneficiary).
    LaunchedEffect(Unit) {
        withdrawalViewModel.events.collect { event ->
            when (event) {
                is WithdrawalEvent.Submitted -> {
                    walletViewModel.refresh()
                    navController.navigate(Routes.withdrawalDetail(event.reference)) {
                        popUpTo(Routes.WITHDRAWALS) { inclusive = false }
                        launchSingleTop = true
                    }
                }
                is WithdrawalEvent.HoldCommitted -> {
                    walletViewModel.refresh()
                    navController.navigate(Routes.withdrawalDetail(event.reference)) {
                        popUpTo(Routes.WITHDRAWALS) { inclusive = false }
                        launchSingleTop = true
                    }
                }
                WithdrawalEvent.SubmissionUncertain -> {
                    walletViewModel.refresh()
                }
                is WithdrawalEvent.BeneficiarySaved -> {
                    navController.popBackStack()
                }
            }
        }
    }

    // One-shot navigation events from the auth flow.
    LaunchedEffect(Unit) {
        authViewModel.events.collect { event ->
            when (event) {
                AuthEvent.Authenticated -> navController.navigate(Routes.HOME) {
                    popUpTo(0) { inclusive = true }
                }
                is AuthEvent.OtpRequired -> navController.navigate(Routes.OTP) {
                    launchSingleTop = true
                }
                AuthEvent.LoggedOut -> navController.navigate(Routes.LOGIN) {
                    popUpTo(0) { inclusive = true }
                }
            }
        }
    }

    // Session expiry or remote revocation returns the customer to login.
    LaunchedEffect(session) {
        if (session == null) {
            val route = navController.currentBackStackEntry?.destination?.route
            if (route != null && route !in authRoutes) {
                navController.navigate(Routes.LOGIN) {
                    popUpTo(0) { inclusive = true }
                }
            }
        }
    }

    Scaffold(
        bottomBar = {
            if (currentRoute != null && currentRoute in mainRoutes) {
                KoboPayBottomBar(
                    currentRoute = currentRoute,
                    onNavigate = ::openTab
                )
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = Modifier.padding(innerPadding)
        ) {
            composable(Routes.LOGIN) {
                LoginScreen(
                    uiState = authState,
                    onLogin = { phone, password ->
                        authViewModel.login(phone, password)
                    },
                    onSignUp = {
                        authViewModel.clearMessages()
                        navController.navigate(Routes.SIGN_UP)
                    },
                    onForgotPassword = {
                        authViewModel.resetPasswordResetFlow()
                        authViewModel.clearMessages()
                        navController.navigate(Routes.PASSWORD_RESET)
                    }
                )
            }
            composable(Routes.SIGN_UP) {
                CreateAccountScreen(
                    uiState = authState,
                    onCreateAccount = { fullName, phone, email, password ->
                        authViewModel.register(fullName, phone, email, password)
                    },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Routes.EDIT_PROFILE) {
                EditProfileScreen(
                    user = session?.user,
                    uiState = authState,
                    onSave = { fullName, email -> authViewModel.updateProfile(fullName, email) },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Routes.NOTIFICATIONS) {
                LaunchedEffect(Unit) { notificationsViewModel.refresh() }
                NotificationsScreen(
                    state = notificationsState,
                    onRefresh = { notificationsViewModel.refresh() },
                    onMarkRead = { id -> notificationsViewModel.markRead(id) },
                    onMarkAllRead = { notificationsViewModel.markAllRead() },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Routes.SUPPORT) {
                SupportScreen(
                    state = supportState,
                    onSubmitTicket = { category, subject, message ->
                        supportViewModel.submitTicket(category, subject, message)
                    },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Routes.SECURITY) {
                LaunchedEffect(Unit) { securityViewModel.loadSessions() }
                SecurityScreen(
                    state = securityState,
                    onChangePassword = {
                        authViewModel.resetPasswordResetFlow()
                        authViewModel.clearMessages()
                        navController.navigate(Routes.PASSWORD_RESET)
                    },
                    onSignOutAll = { securityViewModel.signOutEverywhere() },
                    onRefreshSessions = { securityViewModel.loadSessions() },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Routes.PASSWORD_RESET) {
                // The backend revokes every session on reset, so once the reset
                // succeeds there is nothing left to do on this screen — return to
                // sign-in instead of stranding the customer on a dead end.
                LaunchedEffect(authState.resetDone) {
                    if (authState.resetDone) {
                        authViewModel.resetPasswordResetFlow()
                        authViewModel.clearMessages()
                        navController.navigate(Routes.LOGIN) {
                            popUpTo(0) { inclusive = true }
                        }
                    }
                }
                PasswordResetScreen(
                    uiState = authState,
                    onRequestCode = { phone -> authViewModel.requestPasswordReset(phone) },
                    onConfirmReset = { code, newPassword ->
                        authViewModel.confirmPasswordReset(code, newPassword)
                    },
                    onUseDifferentPhone = { authViewModel.backToResetPhoneStep() },
                    onBack = {
                        authViewModel.resetPasswordResetFlow()
                        navController.popBackStack()
                    }
                )
            }
            composable(Routes.OTP) {
                OtpVerificationScreen(
                    phone = authState.pendingPhone ?: "",
                    devOtp = authState.devOtp,
                    uiState = authState,
                    onVerify = { code -> authViewModel.verifyOtp(code) },
                    onResend = { authViewModel.resendOtp() },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Routes.HOME) {
                HomeScreen(
                    firstName = session?.user?.firstName ?: "Customer",
                    walletState = walletState,
                    balanceVisible = balanceVisible,
                    onToggleBalance = { balanceVisible = !balanceVisible },
                    onRefreshWallet = { walletViewModel.refresh() },
                    onOpenDeposit = { navController.navigate(Routes.DEPOSIT) },
                    onOpenPayments = { openTab(Routes.PAYMENTS) },
                    onOpenWallet = { openTab(Routes.WALLET) },
                    onOpenWithdrawals = { navController.navigate(Routes.WITHDRAWALS) },
                    onOpenTransaction = { tx -> openWalletTransaction(tx) },
                    unreadNotifications = notificationsState.unreadCount,
                    onOpenNotifications = { navController.navigate(Routes.NOTIFICATIONS) }
                )
            }
            composable(Routes.WALLET) {
                WalletScreen(
                    state = walletState,
                    balanceVisible = balanceVisible,
                    onToggleBalance = { balanceVisible = !balanceVisible },
                    onRefresh = { walletViewModel.refresh() },
                    onLoadMore = { walletViewModel.loadNextPage() },
                    onSearchQueryChange = { query -> walletViewModel.onSearchQueryChange(query) },
                    onClearSearch = { walletViewModel.clearSearch() },
                    onOpenTransaction = { tx -> openWalletTransaction(tx) },
                    onOpenWithdrawals = { navController.navigate(Routes.WITHDRAWALS) },
                    onRetryHistory = { walletViewModel.retryHistory() },
                    onDeleteTransaction = { target ->
                        when (target) {
                            is TransactionDeletionTarget.Withdrawal ->
                                walletViewModel.deleteWithdrawal(target.reference)
                            is TransactionDeletionTarget.Deposit ->
                                walletViewModel.deleteDeposit(target.reference)
                        }
                    }
                )
            }
            composable(Routes.WITHDRAWALS) {
                LaunchedEffect(Unit) { withdrawalViewModel.refreshDashboard() }
                WithdrawalsScreen(
                    state = withdrawalState,
                    walletBalanceKobo = walletState.snapshot?.wallet?.balanceKobo,
                    balanceVisible = balanceVisible,
                    onToggleBalance = { balanceVisible = !balanceVisible },
                    onRefresh = {
                        walletViewModel.refresh()
                        withdrawalViewModel.refreshDashboard()
                    },
                    onLoadMore = withdrawalViewModel::loadNextHistoryPage,
                    onStartWithdrawal = { beneficiaryId ->
                        if (beneficiaryId != null) withdrawalViewModel.selectBeneficiary(beneficiaryId)
                        navController.navigate(Routes.WITHDRAWAL_NEW)
                    },
                    onAddBeneficiary = {
                        withdrawalViewModel.resetAddBeneficiaryDraft()
                        navController.navigate(Routes.WITHDRAWAL_BENEFICIARY_ADD)
                    },
                    onReverifyBeneficiary = { beneficiary ->
                        if (withdrawalViewModel.prepareReverify(beneficiary)) {
                            navController.navigate(Routes.WITHDRAWAL_BENEFICIARY_ADD)
                        }
                    },
                    onSelectBeneficiary = withdrawalViewModel::selectBeneficiary,
                    onRequestDeleteBeneficiary = withdrawalViewModel::requestDeleteBeneficiary,
                    onDismissDeleteBeneficiary = withdrawalViewModel::dismissDeleteBeneficiary,
                    onConfirmDeleteBeneficiary = withdrawalViewModel::confirmDeleteBeneficiary,
                    onClearBeneficiaryMessages = withdrawalViewModel::clearBeneficiaryMessages,
                    onOpenWithdrawal = { reference ->
                        navController.navigate(Routes.withdrawalDetail(reference))
                    },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Routes.WITHDRAWAL_NEW) {
                LaunchedEffect(Unit) {
                    if (!withdrawalState.hasLoadedDashboard || !withdrawalState.beneficiariesLoaded) {
                        withdrawalViewModel.refreshDashboard()
                    }
                }
                NewWithdrawalScreen(
                    state = withdrawalState,
                    phoneVerified = session?.user?.phoneVerified == true,
                    onAmountChange = withdrawalViewModel::onAmountChange,
                    onQuickAmount = withdrawalViewModel::setQuickAmount,
                    onSelectBeneficiary = withdrawalViewModel::selectBeneficiary,
                    onAddBeneficiary = {
                        withdrawalViewModel.resetAddBeneficiaryDraft()
                        navController.navigate(Routes.WITHDRAWAL_BENEFICIARY_ADD)
                    },
                    onReverifyBeneficiary = { beneficiary ->
                        if (withdrawalViewModel.prepareReverify(beneficiary)) {
                            navController.navigate(Routes.WITHDRAWAL_BENEFICIARY_ADD)
                        }
                    },
                    onReview = { withdrawalViewModel.reviewWithdrawal() },
                    onDismissConfirmation = withdrawalViewModel::dismissConfirmation,
                    onConfirmSubmit = withdrawalViewModel::confirmAndSubmit,
                    onRefresh = withdrawalViewModel::refreshDashboard,
                    onBack = {
                        withdrawalViewModel.dismissConfirmation()
                        navController.popBackStack()
                    },
                    onCheckUncertainStatus = {
                        val committedRef = withdrawalState.uncertainAttemptReference
                        withdrawalViewModel.dismissConfirmationKeepAttempt()
                        walletViewModel.refresh()
                        if (committedRef != null) {
                            navController.navigate(Routes.withdrawalDetail(committedRef)) {
                                popUpTo(Routes.WITHDRAWALS) { inclusive = false }
                                launchSingleTop = true
                            }
                        } else {
                            navController.popBackStack()
                        }
                    }
                )
            }
            composable(Routes.WITHDRAWAL_BENEFICIARY_ADD) {
                LaunchedEffect(Unit) { withdrawalViewModel.loadBanks() }
                AddBeneficiaryScreen(
                    state = withdrawalState,
                    onLoadBanks = { withdrawalViewModel.loadBanks(force = true) },
                    onBankSearchChange = withdrawalViewModel::onBankSearchChange,
                    onSelectBank = withdrawalViewModel::selectBank,
                    onClearSelectedBank = withdrawalViewModel::clearSelectedBank,
                    onAccountNumberChange = withdrawalViewModel::onAccountNumberChange,
                    onVerifyAccount = withdrawalViewModel::verifyAccount,
                    onSaveBeneficiary = withdrawalViewModel::saveVerifiedBeneficiary,
                    onBack = {
                        if (!withdrawalState.addBeneficiaryBusy) {
                            withdrawalViewModel.resetAddBeneficiaryDraft()
                            navController.popBackStack()
                        }
                    }
                )
            }
            composable(
                route = Routes.WITHDRAWAL_DETAIL,
                arguments = listOf(navArgument("withdrawalReference") { type = NavType.StringType })
            ) { entry ->
                val withdrawalReference = entry.arguments?.getString("withdrawalReference").orEmpty()
                val detailViewModel: WithdrawalDetailViewModel = viewModel(
                    key = "withdrawal-detail-$withdrawalReference",
                    factory = WithdrawalDetailViewModelFactory(
                        reference = withdrawalReference,
                        dataSource = container.withdrawalRepository
                    )
                )
                val detailState by detailViewModel.state.collectAsState()
                LaunchedEffect(withdrawalReference) {
                    if (withdrawalReference.isNotEmpty()) detailViewModel.load()
                }
                // Poll read-only status ONLY while this receipt is visible/started;
                // stops automatically once the backend reports a terminal state.
                val lifecycleOwner = LocalLifecycleOwner.current
                LaunchedEffect(detailViewModel, lifecycleOwner) {
                    lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        detailViewModel.startAutoRefresh()
                        try {
                            awaitCancellation()
                        } finally {
                            detailViewModel.stopAutoRefresh()
                        }
                    }
                }
                LaunchedEffect(detailViewModel) {
                    detailViewModel.events.collect { event ->
                        when (event) {
                            is WithdrawalDetailEvent.Updated -> {
                                withdrawalViewModel.onWithdrawalUpdatedExternally(
                                    event.withdrawal,
                                    event.summary
                                )
                                if (
                                    event.withdrawal.isTerminal ||
                                    event.withdrawal.status.equals("RECONCILIATION_REQUIRED", ignoreCase = true)
                                ) {
                                    walletViewModel.refresh()
                                }
                            }
                        }
                    }
                }
                val bankCode = detailState.withdrawal?.destination?.bankCode
                val bankName = withdrawalState.beneficiaries.firstOrNull { it.bankCode == bankCode }?.bankName
                    ?: withdrawalState.banks.firstOrNull { it.code == bankCode }?.name
                WithdrawalDetailScreen(
                    state = detailState,
                    bankName = bankName,
                    onRefresh = detailViewModel::load,
                    onRequestCancel = detailViewModel::requestCancel,
                    onDismissCancel = detailViewModel::dismissCancel,
                    onConfirmCancel = detailViewModel::confirmCancel,
                    onRequestPayoutQueue = detailViewModel::requestPayoutQueue,
                    onDismissPayoutQueue = detailViewModel::dismissPayoutQueue,
                    onSelectPayoutQueueBeneficiary = detailViewModel::selectPayoutQueueBeneficiary,
                    onConfirmPayoutQueue = detailViewModel::confirmPayoutQueue,
                    onStartNewWithdrawal = {
                        navController.navigate(Routes.WITHDRAWALS) {
                            popUpTo(Routes.WITHDRAWALS) { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(
                route = Routes.TRANSACTION_DETAIL,
                arguments = listOf(navArgument("transactionId") { type = NavType.StringType })
            ) { entry ->
                val transactionId = entry.arguments?.getString("transactionId").orEmpty()
                LaunchedEffect(transactionId) { walletViewModel.loadTransaction(transactionId) }
                BackHandler {
                    walletViewModel.clearDetail()
                    navController.popBackStack()
                }
                WalletTransactionDetailScreen(
                    state = walletState,
                    onRetry = { walletViewModel.loadTransaction(transactionId) },
                    onOpenWithdrawal = { reference ->
                        navController.navigate(Routes.withdrawalDetail(reference))
                    },
                    onOpenDeposit = { reference ->
                        depositViewModel.clearMessages()
                        depositViewModel.clearReceipt()
                        navController.navigate(Routes.depositDetail(reference))
                    },
                    onOpenWithdrawals = { navController.navigate(Routes.WITHDRAWALS) },
                    onBack = {
                        walletViewModel.clearDetail()
                        navController.popBackStack()
                    }
                )
            }
            composable(Routes.PAYMENTS) {
                PaymentsScreen(onOpenDeposit = { navController.navigate(Routes.DEPOSIT) })
            }
            composable(Routes.DEPOSIT) {
                LaunchedEffect(Unit) { depositViewModel.loadHistory() }
                val context = LocalContext.current
                DepositScreen(
                    state = depositState,
                    onAmountChange = depositViewModel::onAmountChange,
                    onSubmit = depositViewModel::submit,
                    onStartCheckout = depositViewModel::startCheckout,
                    onOpenCheckout = { url ->
                        // attemptCheckoutLaunch re-validates the URL and contains every
                        // Throwable the platform can raise (no browser, unresolvable
                        // intent, SecurityException, null-safety surprises), so a
                        // checkout can never take the app down.
                        val trusted = isTrustedCheckoutUrl(url)
                        val opened = attemptCheckoutLaunch(url) { safeUrl ->
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
                                // A non-Activity context must pass NEW_TASK, or the
                                // platform throws and the deposit stays unpayable.
                                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            context.startActivity(intent)
                        }
                        when {
                            opened -> Unit
                            trusted -> depositViewModel.reportCheckoutLaunchFailure()
                            else -> depositViewModel.rejectCheckoutReference()
                        }
                    },
                    onCheckoutReturned = depositViewModel::refreshAfterCheckout,
                    onRefreshHistory = depositViewModel::loadHistory,
                    onBack = {
                        depositViewModel.clearMessages()
                        depositViewModel.clearReceipt()
                        navController.popBackStack()
                    },
                    onOpenDeposit = { depositReference ->
                        // Route on the backend deposit reference: an unposted
                        // deposit has no ledger transaction id to open.
                        depositViewModel.clearMessages()
                        depositViewModel.clearReceipt()
                        navController.navigate(Routes.depositDetail(depositReference))
                    }
                )
            }
            composable(
                route = Routes.DEPOSIT_DETAIL,
                arguments = listOf(navArgument("depositReference") { type = NavType.StringType })
            ) { entry ->
                val depositReference = entry.arguments?.getString("depositReference").orEmpty()
                val detailViewModel: DepositDetailViewModel = viewModel(
                    key = "deposit-detail-$depositReference",
                    factory = DepositDetailViewModelFactory(
                        depositReference = depositReference,
                        repository = container.depositRepository
                    )
                )
                val detailState by detailViewModel.state.collectAsState()
                LaunchedEffect(depositReference) {
                    if (depositReference.isNotEmpty()) detailViewModel.load()
                }
                DepositDetailScreen(
                    state = detailState,
                    onRefresh = detailViewModel::load,
                    onCheckStatus = detailViewModel::checkStatus,
                    onBack = { navController.popBackStack() },
                    onStartNewDeposit = {
                        navController.popBackStack()
                        navController.navigate(Routes.DEPOSIT)
                    }
                )
            }
            composable(Routes.PROFILE) {
                ProfileScreen(
                    user = session?.user,
                    onLogout = { authViewModel.logout() },
                    onEditProfile = {
                        authViewModel.clearMessages()
                        navController.navigate(Routes.EDIT_PROFILE)
                    },
                    onOpenNotifications = { navController.navigate(Routes.NOTIFICATIONS) },
                    onOpenSecurity = { navController.navigate(Routes.SECURITY) },
                    onOpenSupport = {
                        supportViewModel.loadTickets()
                        navController.navigate(Routes.SUPPORT)
                    }
                )
            }
        }
    }
}