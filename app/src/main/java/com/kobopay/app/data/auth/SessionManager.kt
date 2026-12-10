package com.kobopay.app.data.auth

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Single source of truth for the authenticated session. */
class SessionManager(private val store: SecureTokenStore) {

    private val _session = MutableStateFlow(store.load())
    val session: StateFlow<AuthSession?> = _session.asStateFlow()

    /** Returns a non-expired session, clearing it if it has expired. */
    fun currentValidSession(): AuthSession? {
        val current = _session.value ?: return null
        if (current.isExpired) {
            clear()
            return null
        }
        return current
    }

    fun setSession(session: AuthSession) {
        store.save(session)
        _session.value = session
    }

    fun clear() {
        store.clear()
        _session.value = null
    }

    fun purgeExpired() {
        currentValidSession()
    }
}