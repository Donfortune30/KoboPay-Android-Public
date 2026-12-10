package com.kobopay.app

import android.content.Context
import com.kobopay.app.data.account.AccountApi
import com.kobopay.app.data.account.AccountRepository
import com.kobopay.app.data.auth.AuthApi
import com.kobopay.app.data.auth.AuthRepository
import com.kobopay.app.data.auth.CustomerSessionInterceptor
import com.kobopay.app.data.auth.SecureTokenStore
import com.kobopay.app.data.auth.SessionManager
import com.kobopay.app.data.deposits.DepositApi
import com.kobopay.app.data.deposits.DepositRepository
import com.kobopay.app.data.wallet.WalletApi
import com.kobopay.app.data.wallet.WalletRepository
import com.kobopay.app.data.withdrawals.WithdrawalApi
import com.kobopay.app.data.withdrawals.WithdrawalRepository
import com.kobopay.app.data.withdrawals.createWithdrawalGson
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/** Tiny manual dependency container (no DI framework for the sandbox app). */
class AppContainer(context: Context) {

    private val gson = createWithdrawalGson()

    val sessionManager = SessionManager(SecureTokenStore(context, gson))

    // Customer-only HTTP stack. Operator OTP approval is intentionally ABSENT here:
    // ordinary wallet customers never hold operator credentials or routes.
    private val okHttpClient = OkHttpClient.Builder()
        .addInterceptor(
            CustomerSessionInterceptor.create(
                sessionProvider = sessionManager::currentValidSession,
                onUnauthorized = sessionManager::clear
            )
        )
        .apply {
            if (BuildConfig.DEBUG) {
                addInterceptor(
                    HttpLoggingInterceptor().apply {
                        level = HttpLoggingInterceptor.Level.BASIC
                        redactHeader("Authorization")
                    }
                )
            }
        }
        .build()

    private val retrofit = Retrofit.Builder()
        .baseUrl(BuildConfig.API_BASE_URL)
        .client(okHttpClient)
        .addConverterFactory(GsonConverterFactory.create(gson))
        .build()

    private val authApi = retrofit.create(AuthApi::class.java)

    val authRepository = AuthRepository(authApi, sessionManager, gson)
    val accountRepository = AccountRepository(retrofit.create(AccountApi::class.java), gson)
    val walletRepository = WalletRepository(retrofit.create(WalletApi::class.java), gson)
    val depositRepository = DepositRepository(retrofit.create(DepositApi::class.java), gson)
    val withdrawalRepository = WithdrawalRepository(retrofit.create(WithdrawalApi::class.java), gson)
}