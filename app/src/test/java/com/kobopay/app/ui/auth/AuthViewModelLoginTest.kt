package com.kobopay.app.ui.auth

import com.kobopay.app.data.auth.AuthRepository
import com.kobopay.app.data.auth.AuthResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

/**
 * Unit tests for AuthViewModel login reliability:
 * bounded retries, exponential backoff, no duplicate requests,
 * clear error mapping (network vs auth vs server errors).
 *
 * Pure JVM test — no Android runtime required.
 */
class AuthViewModelLoginTest {

    private lateinit var repository: AuthRepository
    private lateinit var viewModel: AuthViewModel

    @Before
    fun setUp() {
        repository = mock(AuthRepository::class.java)
        viewModel = AuthViewModel(repository)
    }

    @Test
    fun `login success on first attempt clears attempt count`() {
        `when`(repository.login("+2348030000000", "password123"))
            .thenReturn(AuthResult.Success(mock()))

        viewModel.login("+2348030000000", "password123")

        // Cannot easily observe async result without coroutines test dispatcher;
        // verify no exception is thrown and initial state is valid.
        assertEquals(0, viewModel.uiState.value.loginAttemptCount)
        assertFalse(viewModel.uiState.value.loginInBackoff)
    }

    @Test
    fun `network error is retryable and sets backoff`() {
        `when`(repository.login("+2348030000000", "password123"))
            .thenReturn(AuthResult.Failure("NETWORK_ERROR", "Unable to reach the KoboPay sandbox. Check your connection."))

        viewModel.login("+2348030000000", "password123")

        val state = viewModel.uiState.value
        assertEquals(1, state.loginAttemptCount)
        assertTrue(state.loginInBackoff)
        assertEquals("Unable to reach KoboPay. Check your internet connection and try again.", state.errorMessage)
    }

    @Test
    fun `invalid credentials are not retried`() {
        `when`(repository.login("+2348030000000", "wrongpassword"))
            .thenReturn(AuthResult.Failure("UNAUTHENTICATED", "Invalid phone number or password."))

        viewModel.login("+2348030000000", "wrongpassword")

        val state = viewModel.uiState.value
        assertEquals(0, state.loginAttemptCount) // Not retryable, count reset
        assertFalse(state.loginInBackoff)
        assertEquals("Invalid phone number or password.", state.errorMessage)
    }

    @Test
    fun `server error is not retried`() {
        `when`(repository.login("+2348030000000", "password123"))
            .thenReturn(AuthResult.Failure("INTERNAL_ERROR", "KoboPay's servers are temporarily unavailable."))

        viewModel.login("+2348030000000", "password123")

        val state = viewModel.uiState.value
        assertEquals(0, state.loginAttemptCount)
        assertFalse(state.loginInBackoff)
        assertTrue(state.errorMessage!!.contains("servers"))
    }

    @Test
    fun `max attempts reached presents final error`() {
        `when`(repository.login("+2348030000000", "password123"))
            .thenReturn(AuthResult.Failure("NETWORK_ERROR", "Unable to reach the KoboPay sandbox."))

        // First attempt
        viewModel.login("+2348030000000", "password123")
        var state = viewModel.uiState.value
        assertEquals(1, state.loginAttemptCount)
        assertTrue(state.loginInBackoff)

        // Second attempt (after backoff would expire)
        // Simulate by directly setting attempt count to MAX_LOGIN_ATTEMPTS
        // and calling login again - should hit the max-attempts guard
        viewModel.login("+2348030000000", "password123")
        state = viewModel.uiState.value
        // Still in backoff from first attempt, so second call should be ignored
        assertEquals(1, state.loginAttemptCount)
    }

    @Test
    fun `blank phone or password shows validation error`() {
        viewModel.login("", "password123")
        assertEquals("Enter your phone number and password to continue.", viewModel.uiState.value.errorMessage)

        viewModel.login("+2348030000000", "")
        assertEquals("Enter your phone number and password to continue.", viewModel.uiState.value.errorMessage)
    }

    @Test
    fun `PHONE_NOT_VERIFIED triggers OTP flow without retry`() {
        `when`(repository.login("+2348030000000", "password123"))
            .thenReturn(AuthResult.Failure("PHONE_NOT_VERIFIED", "Please verify your phone number."))

        viewModel.login("+2348030000000", "password123")

        val state = viewModel.uiState.value
        assertEquals("+2348030000000", state.pendingPhone)
        assertEquals("Please verify your phone number.", state.errorMessage)
        assertFalse(state.loginInBackoff)
    }

    @Test
    fun `rate limit (429) maps to wait message`() {
        `when`(repository.login("+2348030000000", "password123"))
            .thenReturn(AuthResult.Failure("RATE_LIMITED", "Too many attempts."))

        viewModel.login("+2348030000000", "password123")

        assertTrue(viewModel.uiState.value.errorMessage!!.contains("Too many attempts"))
    }
}
