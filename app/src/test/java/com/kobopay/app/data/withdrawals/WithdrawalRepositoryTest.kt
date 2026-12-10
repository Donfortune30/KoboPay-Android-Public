package com.kobopay.app.data.withdrawals

import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException

/** Wire-contract, PII-redaction, and transport/error mapping coverage for Phase 6C. */
class WithdrawalRepositoryTest {

    private val gson = Gson()

    // --- Real Gson DTO parsing ---

    @Test
    fun parsesWithdrawalListSummaryAndDisabledExecution() {
        val json = """{
          "withdrawals": [{
            "reference": "WDR-20261204-ABCDEF123456",
            "amountKobo": "50000000",
            "currency": "NGN",
            "status": "RESERVED",
            "isTerminal": false,
            "destination": {"bankCode": "057", "accountNumberMasked": "******7890", "accountName": "ADA LOVELACE"},
            "failureCode": null,
            "holdLedgerTransactionId": "tx-hold-1",
            "releaseLedgerTransactionId": null,
            "settlementLedgerTransactionId": null,
            "settledAt": null,
            "createdAt": "2026-12-04T10:00:00.000Z",
            "updatedAt": "2026-12-04T10:00:01.000Z",
            "reservedAt": "2026-12-04T10:00:01.000Z",
            "releasedAt": null,
            "closedAt": null
          }],
          "page": 1,
          "limit": 20,
          "total": 1,
          "summary": {
            "currency": "NGN",
            "availableBalanceKobo": "900719925474099",
            "reservedBalanceKobo": "50000000",
            "openWithdrawals": 1
          },
          "payoutExecution": {
            "enabled": false,
            "mode": "disabled",
            "provider": "disabled",
            "realMoneyTransfers": false,
            "confirmationBasis": "NONE",
            "reason": "PAYOUTS_ENABLED is false"
          }
        }""".trimIndent()

        val parsed = gson.fromJson(json, WithdrawalListResponse::class.java)
        assertEquals(1, parsed.total)
        assertEquals("50000000", parsed.withdrawals.single().amountKobo)
        assertEquals("RESERVED", parsed.withdrawals.single().status)
        assertEquals("******7890", parsed.withdrawals.single().destination.accountNumberMasked)
        assertEquals("900719925474099", parsed.summary?.availableBalanceKobo)
        assertEquals(1, parsed.summary?.openWithdrawals)
        assertEquals(false, parsed.payoutExecution?.enabled)
        assertEquals("NONE", parsed.payoutExecution?.confirmationBasis)
        assertEquals("PAYOUTS_ENABLED is false", parsed.payoutExecution?.reason)
    }

    @Test
    fun parsesMutationResponseWithPayoutWithoutAssumingCompletion() {
        val json = """{
          "withdrawal": {
            "reference": "WDR-1",
            "amountKobo": "150000",
            "currency": "NGN",
            "status": "PROCESSING",
            "isTerminal": false,
            "destination": {"bankCode": "044", "accountNumberMasked": "******1234", "accountName": "GRACE HOPPER"},
            "createdAt": "2026-12-04T10:00:00Z",
            "updatedAt": "2026-12-04T10:00:05Z"
          },
          "duplicate": false,
          "summary": {"currency": "NGN", "availableBalanceKobo": "350000", "reservedBalanceKobo": "150000", "openWithdrawals": 1},
          "payout": {
            "enabled": true,
            "mode": "sandbox",
            "provider": "paystack_test",
            "realMoneyTransferred": false,
            "confirmationBasis": "INDEPENDENT_PROVIDER_VERIFICATION",
            "transferCode": "TRF_test_123",
            "latestAttempt": {"attemptNo": 1, "state": "PENDING_PROVIDER", "independentlyVerified": false},
            "attempts": [{"attemptNo": 1, "state": "PENDING_PROVIDER", "independentlyVerified": false}]
          },
          "independentlyVerified": false,
          "actionTaken": "PAYOUT_STARTED",
          "payoutExecution": {
            "enabled": true,
            "mode": "sandbox",
            "provider": "paystack_test",
            "realMoneyTransfers": false,
            "confirmationBasis": "INDEPENDENT_PROVIDER_VERIFICATION"
          }
        }""".trimIndent()

        val parsed = gson.fromJson(json, WithdrawalMutationResponse::class.java)
        assertEquals("PROCESSING", parsed.withdrawal.status)
        assertFalse(parsed.independentlyVerified)
        assertEquals("PAYOUT_STARTED", parsed.actionTaken)
        assertEquals("TRF_test_123", parsed.payout?.transferCode)
        assertEquals(false, parsed.payout?.latestAttempt?.independentlyVerified)
        assertNull(parsed.payoutExecution?.reason)
        assertTrue(parsed.payoutExecution?.enabled == true)
    }

    @Test
    fun parsesDetailAuditTrailAndBeneficiaryExpiryFields() {
        val detailJson = """{
          "withdrawal": {
            "reference": "WDR-2",
            "amountKobo": "10000",
            "status": "CANCELLED",
            "isTerminal": true,
            "destination": {"bankCode": "058", "accountNumberMasked": "******4321", "accountName": "CHINEDU OKAFOR"},
            "createdAt": "2026-12-04T09:00:00Z",
            "updatedAt": "2026-12-04T09:05:00Z"
          },
          "auditTrail": [{
            "sequenceNo": 1,
            "eventType": "REQUEST_CREATED",
            "fromStatus": null,
            "toStatus": "PENDING",
            "actorType": "CUSTOMER",
            "reasonCode": null,
            "previousEventHash": null,
            "eventHash": "${"a".repeat(64)}",
            "createdAt": "2026-12-04T09:00:00Z"
          }],
          "auditChainIntact": true
        }""".trimIndent()
        val detail = gson.fromJson(detailJson, WithdrawalDetailResponse::class.java)
        assertTrue(detail.auditChainIntact)
        assertNull(detail.auditTrail.single().fromStatus)
        assertEquals("REQUEST_CREATED", detail.auditTrail.single().eventType)

        val beneficiariesJson = """{
          "beneficiaries": [{
            "id": "ben-1",
            "bankCode": "058",
            "bankName": "Guaranty Trust Bank",
            "accountNumberMasked": "******4321",
            "accountName": "CHINEDU OKAFOR",
            "provider": "paystack_test",
            "mode": "sandbox",
            "recipientRegistered": true,
            "verifiedAt": "2026-12-03T09:00:00Z",
            "verificationExpiresAt": "2026-12-04T09:00:00Z",
            "verificationExpired": true,
            "isActive": true,
            "createdAt": "2026-12-03T09:00:00Z",
            "updatedAt": "2026-12-03T09:00:00Z"
          }],
          "page": 1,
          "limit": 100,
          "total": 1
        }""".trimIndent()
        val list = gson.fromJson(beneficiariesJson, BeneficiaryListResponse::class.java)
        assertTrue(list.beneficiaries.single().verificationExpired)
        assertTrue(list.beneficiaries.single().recipientRegistered)
    }

    @Test
    fun createWithdrawalRequestSerializesKoboAsExactDecimalString() {
        val request = CreateWithdrawalRequest(
            amountKobo = "50000000",
            currency = "NGN",
            idempotencyKey = "wdr-app-123e4567-e89b-12d3-a456-426614174000",
            beneficiaryId = "ben-1"
        )
        val json = gson.toJson(request)
        assertTrue(json.contains("\"amountKobo\":\"50000000\""))
        assertTrue(json.contains("\"currency\":\"NGN\""))
        assertTrue(json.contains("\"beneficiaryId\":\"ben-1\""))
    }

    @Test
    fun requestToStringNeverLeaksRawNuban() {
        val rawNuban = "0123457890"
        val resolve = ResolveAccountRequest("057", rawNuban).toString()
        val save = SaveBeneficiaryRequest("057", rawNuban).toString()
        assertFalse(rawNuban in resolve)
        assertFalse(rawNuban in save)
        assertTrue("******7890" in resolve)
        assertTrue("******7890" in save)
    }

    // --- Repository transport & error mapping ---

    private fun httpError(code: Int, body: String): HttpException =
        HttpException(Response.error<Any>(code, body.toResponseBody(null)))

    @Test
    fun mapsReadiness503ErrorsAsUnavailableAndCertainRejection() = runBlocking {
        for (code in listOf(WITHDRAWAL_STORAGE_NOT_READY_CODE, PAYOUT_STORAGE_NOT_READY_CODE, PAYOUTS_DISABLED_CODE)) {
            val repo = WithdrawalRepository(ThrowingApi(httpError(503, """{"error":{"code":"$code","message":"not ready"}}""")), gson)
            val result = repo.loadWithdrawals()
            val failure = result as WithdrawalResult.Failure
            assertEquals(code, failure.code)
            assertTrue(failure.unavailable)
            assertFalse(failure.unauthorized)
            assertFalse(failure.network)
            assertTrue(failure.message.contains("balance has not changed"))
        }
    }

    @Test
    fun mapsInsufficientFundsAndCapturesPersistedRejectedReference() = runBlocking {
        val body = """{"error":{"code":"INSUFFICIENT_FUNDS","message":"Insufficient available wallet balance for this withdrawal.","details":{"withdrawalReference":"WDR-REJ-1","duplicate":false}}}"""
        val repo = WithdrawalRepository(ThrowingApi(httpError(422, body)), gson)
        val failure = repo.createWithdrawal(
            CreateWithdrawalRequest("500000", "NGN", "wdr-app-12345678", "ben-1")
        ) as WithdrawalResult.Failure
        assertEquals("INSUFFICIENT_FUNDS", failure.code)
        assertEquals(422, failure.httpCode)
        assertEquals("WDR-REJ-1", failure.withdrawalReference)
        assertFalse("definitive 422 must not be treated as uncertain", failure.uncertainOutcome)
        assertTrue(failure.message.contains("Insufficient available wallet balance"))
    }

    @Test
    fun scrubsAnyNubanAccidentallyEchoedInServerErrorMessage() = runBlocking {
        val body = """{"error":{"code":"ACCOUNT_NOT_RESOLVED","message":"No match for 0123457890 at bank"}}"""
        val repo = WithdrawalRepository(ThrowingApi(httpError(400, body)), gson)
        val failure = repo.resolveAccount("057", "0123457890") as WithdrawalResult.Failure
        assertFalse("0123457890" in failure.message)
        assertEquals("ACCOUNT_NOT_RESOLVED", failure.code)
        assertFalse(failure.uncertainOutcome)
    }

    @Test
    fun maps401AsUnauthorizedWithClearSessionCopyEvenWhenServerSendsMessage() = runBlocking {
        val body = """{"error":{"code":"UNAUTHORIZED","message":"jwt expired"}}"""
        val repo = WithdrawalRepository(ThrowingApi(httpError(401, body)), gson)
        val failure = repo.loadBeneficiaries() as WithdrawalResult.Failure
        assertTrue(failure.unauthorized)
        assertTrue(failure.message.contains("session has expired"))
    }

    @Test
    fun maps409CancelAndIdempotencyConflictsClearly() = runBlocking {
        val notCancellable = WithdrawalRepository(
            ThrowingApi(httpError(409, """{"error":{"code":"WITHDRAWAL_NOT_CANCELLABLE","message":"Withdrawal is PROCESSING."}}""")),
            gson
        ).cancelWithdrawal("WDR-1") as WithdrawalResult.Failure
        assertEquals("WITHDRAWAL_NOT_CANCELLABLE", notCancellable.code)
        assertFalse(notCancellable.uncertainOutcome)

        val idem = withdrawalFailureMessage("IDEMPOTENCY_CONFLICT", 409, "conflict")
        assertTrue(idem.contains("different details"))
    }

    @Test
    fun mapsIoAnd5xxAsUncertainSoKeyIsRetainedAndRethrowsCancellation() = runBlocking {
        val ioRepo = WithdrawalRepository(ThrowingApi(IOException("connection reset")), gson)
        val ioFailure = ioRepo.createWithdrawal(
            CreateWithdrawalRequest("500000", "NGN", "wdr-app-12345678", "ben-1")
        ) as WithdrawalResult.Failure
        assertTrue(ioFailure.network)
        assertTrue(ioFailure.uncertainOutcome)

        val serverRepo = WithdrawalRepository(ThrowingApi(httpError(500, """{"error":{"code":"INTERNAL","message":"oops"}}""")), gson)
        val serverFailure = serverRepo.createWithdrawal(
            CreateWithdrawalRequest("500000", "NGN", "wdr-app-12345678", "ben-1")
        ) as WithdrawalResult.Failure
        assertTrue(serverFailure.uncertainOutcome)
        assertFalse(serverFailure.unavailable)

        val cancelRepo = WithdrawalRepository(ThrowingApi(CancellationException("job cancelled")), gson)
        try {
            cancelRepo.loadWithdrawals()
            fail("CancellationException must propagate, not be converted to Failure")
        } catch (_: CancellationException) {
            // expected
        }
    }

    @Test
    fun mapsRateLimitAndPhoneVerificationErrors() {
        assertTrue(withdrawalFailureMessage("RATE_LIMITED", 429, null).contains("Too many attempts"))
        assertTrue(withdrawalFailureMessage("PHONE_NOT_VERIFIED", 403, null).contains("verify your phone"))
        assertNotNull(withdrawalFailureMessage("BENEFICIARY_VERIFICATION_EXPIRED", 409, null))
    }

    @Test
    fun postHoldPayoutErrorsNeverClaimBalanceUnchangedAndExposeReference() = runBlocking {
        val request = CreateWithdrawalRequest("500000", "NGN", "wdr-app-12345678", "ben-1")

        val rejectedBody = """{"error":{"code":"PAYOUT_PROVIDER_REJECTED","message":"Paystack rejected transfer 0123457890","details":{"withdrawalReference":"WDR-HOLD-1"}}}"""
        val rejected = WithdrawalRepository(ThrowingApi(httpError(502, rejectedBody)), gson)
            .createWithdrawal(request) as WithdrawalResult.Failure
        assertEquals("PAYOUT_PROVIDER_REJECTED", rejected.code)
        assertEquals("WDR-HOLD-1", rejected.withdrawalReference)
        assertTrue(rejected.holdMayBeCommitted)
        assertFalse("definitive 502 provider rejection must not be retried blindly", rejected.uncertainOutcome)
        assertFalse(rejected.message.contains("balance has not changed"))
        assertFalse("server NUBAN must never leak", rejected.message.contains("0123457890"))
        assertTrue(rejected.message.contains("on hold"))

        val unavailableBody = """{"error":{"code":"PAYOUT_PROVIDER_UNAVAILABLE","message":"timeout","details":{"withdrawalReference":"WDR-HOLD-2"}}}"""
        val unavailable = WithdrawalRepository(ThrowingApi(httpError(503, unavailableBody)), gson)
            .createWithdrawal(request) as WithdrawalResult.Failure
        assertEquals("WDR-HOLD-2", unavailable.withdrawalReference)
        assertTrue(unavailable.holdMayBeCommitted)
        assertTrue(unavailable.uncertainOutcome)
        assertFalse(unavailable.unavailable)
        assertFalse(unavailable.message.contains("balance has not changed"))
        assertTrue(unavailable.message.contains("held safely"))

        val quarantinedBody = """{"error":{"code":"PAYOUT_QUARANTINED","message":"quarantined","details":{"withdrawalReference":"WDR-HOLD-3","reasonCode":"AMOUNT_MISMATCH"}}}"""
        val quarantined = WithdrawalRepository(ThrowingApi(httpError(409, quarantinedBody)), gson)
            .createWithdrawal(request) as WithdrawalResult.Failure
        assertEquals("PAYOUT_QUARANTINED", quarantined.code)
        assertEquals("WDR-HOLD-3", quarantined.withdrawalReference)
        assertEquals("AMOUNT_MISMATCH", quarantined.reasonCode)
        assertTrue(quarantined.holdMayBeCommitted)
        assertFalse(quarantined.uncertainOutcome)
        assertTrue(quarantined.message.contains("WDR-HOLD-3"))
        assertFalse(quarantined.message.contains("balance has not changed"))
    }

    @Test
    fun preHoldProviderUnavailableKeepsBalanceUnchangedCopy() = runBlocking {
        val body = """{"error":{"code":"PAYOUT_PROVIDER_UNAVAILABLE","message":"timeout"}}"""
        val failure = WithdrawalRepository(ThrowingApi(httpError(503, body)), gson)
            .resolveAccount("058", "0123457890") as WithdrawalResult.Failure
        assertFalse(failure.holdMayBeCommitted)
        assertTrue(failure.uncertainOutcome)
        assertTrue(failure.message.contains("balance has not changed"))
    }

    @Test
    fun mapsDatabaseUnavailableAsUncertainButReadiness503OnCreateAsCertainPreWriteRejection() = runBlocking {
        val request = CreateWithdrawalRequest("500000", "NGN", "wdr-app-12345678", "ben-1")

        val dbDown = WithdrawalRepository(
            ThrowingApi(httpError(503, """{"error":{"code":"DATABASE_UNAVAILABLE","message":"db unreachable"}}""")),
            gson
        ).createWithdrawal(request) as WithdrawalResult.Failure
        assertEquals("DATABASE_UNAVAILABLE", dbDown.code)
        assertTrue(dbDown.uncertainOutcome)
        assertTrue(dbDown.holdMayBeCommitted)
        assertFalse(dbDown.unavailable)
        assertFalse(dbDown.message.contains("balance has not changed"))

        val notReady = WithdrawalRepository(
            ThrowingApi(httpError(503, """{"error":{"code":"WITHDRAWAL_STORAGE_NOT_READY","message":"not migrated"}}""")),
            gson
        ).createWithdrawal(request) as WithdrawalResult.Failure
        assertTrue(notReady.unavailable)
        assertFalse("pre-write readiness check is a certain rejection", notReady.uncertainOutcome)
        assertFalse(notReady.holdMayBeCommitted)
        assertTrue(notReady.message.contains("balance has not changed"))
    }

    @Test
    fun mapsBeneficiaryStateAndGlobalMiddlewareErrorsAsDefinitive4xx() = runBlocking {
        val request = CreateWithdrawalRequest("500000", "NGN", "wdr-app-12345678", "ben-1")
        val beneficiaryState = WithdrawalRepository(
            ThrowingApi(httpError(409, """{"error":{"code":"BENEFICIARY_STATE_ERROR","message":"Beneficiary verification has expired"}}""")),
            gson
        ).createWithdrawal(request) as WithdrawalResult.Failure
        assertEquals("BENEFICIARY_STATE_ERROR", beneficiaryState.code)
        assertFalse(beneficiaryState.uncertainOutcome)
        assertFalse(beneficiaryState.holdMayBeCommitted)

        for ((status, code) in listOf(400 to "INVALID_JSON", 400 to "INVALID_REQUEST_BODY", 413 to "PAYLOAD_TOO_LARGE", 415 to "UNSUPPORTED_MEDIA_TYPE")) {
            val failure = WithdrawalRepository(
                ThrowingApi(httpError(status, """{"error":{"code":"$code","message":"bad"}}""")),
                gson
            ).createWithdrawal(request) as WithdrawalResult.Failure
            assertEquals(code, failure.code)
            assertFalse(failure.uncertainOutcome)
            assertFalse(failure.holdMayBeCommitted)
        }
    }

    /** Minimal stub API that throws the configured throwable on every call. */
    private class ThrowingApi(private val throwable: Throwable) : WithdrawalApi {
        private suspend fun fail(): Nothing = throw throwable
        override suspend fun banks(search: String?) = fail()
        override suspend fun resolveAccount(request: ResolveAccountRequest) = fail()
        override suspend fun saveBeneficiary(request: SaveBeneficiaryRequest) = fail()
        override suspend fun beneficiaries(page: Int, limit: Int, includeInactive: Boolean) = fail()
        override suspend fun beneficiary(beneficiaryId: String) = fail()
        override suspend fun deleteBeneficiary(beneficiaryId: String) = fail()
        override suspend fun createWithdrawal(request: CreateWithdrawalRequest) = fail()
        override suspend fun withdrawals(page: Int, limit: Int) = fail()
        override suspend fun withdrawal(withdrawalReference: String) = fail()
        override suspend fun cancelWithdrawal(withdrawalReference: String) = fail()
        override suspend fun payoutStatus(withdrawalReference: String) = fail()
        override suspend fun initiatePayout(withdrawalReference: String, request: InitiatePayoutRequest) = fail()
    }
}
