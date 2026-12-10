package com.kobopay.app.data.auth

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Customer-wallet session interceptor used ONLY by [com.kobopay.app.AppContainer]'s
 * customer OkHttpClient.
 *
 * Operator approval clients MUST NEVER install this interceptor: an operator
 * endpoint's 401/403/409/422 says something about the operator signature or OTP,
 * never about the wallet customer's session token.
 */
object CustomerSessionInterceptor {
    fun create(
        sessionProvider: () -> AuthSession?,
        onUnauthorized: () -> Unit
    ): Interceptor = Interceptor { chain ->
        val original = chain.request()
        val builder = original.newBuilder()
        val session = sessionProvider()
        if (session != null && original.header("Authorization") == null) {
            builder.header("Authorization", "Bearer ${session.token}")
        }
        val request = builder.build()
        val response: Response = chain.proceed(request)
        if (response.code == 401 && request.header("Authorization") != null) {
            // Session expired or revoked: clear locally; UI reacts via StateFlow.
            onUnauthorized()
        }
        response
    }
}
