package com.kobopay.app.data.operator

import com.kobopay.app.data.auth.AuthSession
import com.kobopay.app.data.auth.CustomerSessionInterceptor
import com.kobopay.app.data.auth.User
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.logging.HttpLoggingInterceptor
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OperatorApprovalClientTest {

    private val secret = "9f8e7d6c5b4a39281706f5e4d3c2b1a09876543210fedcba9876543210abcdef"
    private val operatorId = "ops.reviewer@kobopay.test"
    private val reference = "wdr_0123456789abcdef0123456789abcdef"
    private val baseUrl = "https://kobopay-ops.example.test/"

    private fun signer() = OperatorApprovalSigner(OperatorCredentials(operatorId, secret))

    private fun synthetic(request: Request, code: Int, body: String): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("Test")
        .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
        .build()

    private class RecordedCall(val request: Request, val bodyText: String)

    private fun clientResponding(
        debugLogging: Boolean = false,
        logs: MutableList<String> = mutableListOf(),
        handler: (RecordedCall) -> Response
    ): Pair<OperatorApprovalClient, MutableList<RecordedCall>> {
        val calls = mutableListOf<RecordedCall>()
        val base = OperatorApprovalClient(
            baseUrl = baseUrl,
            signer = signer(),
            debugLogging = debugLogging,
            logger = HttpLoggingInterceptor.Logger { line -> logs += line }
        )
        val recording = Interceptor { chain ->
            val req = chain.request()
            val buf = Buffer()
            req.body?.writeTo(buf)
            val recorded = RecordedCall(req, buf.readUtf8())
            calls += recorded
            handler(recorded)
        }
        return base.withAppendedInterceptorForTests(recording) to calls
    }

    private fun withdrawalJson(status: String = "PROCESSING", isTerminal: Boolean = false): String =
        """
        {
          "reference": "$reference",
          "amountKobo": 100000,
          "currency": "NGN",
          "status": "$status",
          "isTerminal": $isTerminal,
          "destination": {"bankCode": "058", "accountNumberMasked": "0123456789", "accountName": "Ada Okafor"},
          "holdLedgerTransactionId": "hold-1",
          "releaseLedgerTransactionId": null,
          "settlementLedgerTransactionId": ${if (status == "COMPLETED") "\"settle-1\"" else "null"},
          "createdAt": "2026-12-04T10:00:00.000Z",
          "updatedAt": "2026-12-04T10:01:00.000Z"
        }
        """.trimIndent()

    private fun stateFields(
        awaiting: Boolean = true,
        verified: Boolean = false,
        used: Int = 1
    ): String =
        """
          "independentlyVerified": $verified,
          "holdRetained": true,
          "awaitingApproval": $awaiting,
          "readyForOtp": ${awaiting && used < 3},
          "finalizeAttemptsUsed": $used,
          "maxFinalizeAttempts": 3,
          "attemptsRemaining": ${3 - used},
          "payout": {
            "enabled": true,
            "mode": "sandbox",
            "provider": "paystack_test",
            "realMoneyTransferred": false,
            "transferCode": "TRF_storedcode123",
            "latestAttempt": {
              "attemptNo": 1,
              "state": "${if (verified) "VERIFIED_SUCCESS" else "AWAITING_APPROVAL"}",
              "verifiedStatus": "${if (verified) "success" else "otp"}",
              "independentlyVerified": $verified,
              "transferCode": "TRF_storedcode123"
            }
          }
        """.trimIndent()

    @Test
    fun approveSendsOnlyOtpAndApprovalRequestIdWithHmacHeadersAndNeverBearerOrTransferCode() = runBlocking {
        val (client, calls) = clientResponding { req ->
            synthetic(
                req.request,
                200,
                """{
                  "withdrawal": ${withdrawalJson("COMPLETED", true)},
                  ${stateFields(awaiting = false, verified = true)},
                  "outcome": "SETTLED_COMPLETED",
                  "actionTaken": "SETTLED_COMPLETED",
                  "finalized": true,
                  "duplicate": false
                }"""
            )
        }

        val result = client.approve(reference, otp = "654321", approvalRequestId = "apr-android-00000001")
        assertTrue(result is OperatorResult.Success)
        val value = (result as OperatorResult.Success<OperatorApprovalResultDto>).value
        assertTrue(value.isVerifiedComplete)
        assertEquals("100000", value.withdrawal.amountKobo)
        assertEquals("******6789", value.withdrawal.destination.accountNumberMasked)
        assertTrue(value.finalizeHistory.isEmpty())

        assertEquals(1, calls.size)
        val sent = calls.single()
        assertEquals("POST", sent.request.method)
        assertEquals("/v1/operator/payouts/$reference/approve", sent.request.url.encodedPath)
        assertNull("customer Bearer must never be attached", sent.request.header("Authorization"))
        assertEquals(operatorId, sent.request.header(OPERATOR_ID_HEADER))
        assertEquals("apr-android-00000001", sent.request.header("Idempotency-Key"))
        assertTrue(sent.request.header(OPERATOR_SIGNATURE_HEADER)!!.matches(Regex("^[0-9a-f]{64}$")))
        assertTrue(sent.request.header(OPERATOR_NONCE_HEADER)!!.matches(Regex("^[A-Za-z0-9_-]{16,80}$")))

        assertEquals(
            """{"otp":"654321","approvalRequestId":"apr-android-00000001"}""",
            sent.bodyText
        )
        assertFalse(sent.bodyText.contains("transferCode"))
        assertFalse(sent.bodyText.contains("transfer_code"))
        assertFalse(sent.bodyText.contains("TRF_storedcode123"))
    }


    @Test
    fun queueDetailAndReadOnlyVerifyDeserializeMaskedPayloadsAndSignExactPathQuery() = runBlocking {
        // Pure decode check first so any DTO/normalization fault surfaces with its full stack trace.
        val direct = decodeOperatorQueue(
            """{"mode":"sandbox","realMoneyTransferred":false,"count":1,"items":[{
              "reference":"$reference","amountKobo":100000,"currency":"NGN",
              "beneficiary":{"bankCode":"058","bankName":"Bank 058","accountNumberMasked":"0123456789","accountName":"Ada Okafor"},
              "transferCode":"TRF_storedcode123","attemptState":"AWAITING_APPROVAL","verifiedStatus":"otp",
              "finalizeAttemptsUsed":1,"maxFinalizeAttempts":3,"attemptsRemaining":2,"readyForOtp":true
            }]}"""
        )
        assertEquals("100000", direct.items.single().amountKobo)
        val paths = mutableListOf<String>()
        val (client, calls) = clientResponding { recorded ->
            val url = recorded.request.url
            paths += url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
            when {
                url.encodedQuery != null -> synthetic(
                    recorded.request,
                    200,
                    """{
                      "mode": "sandbox",
                      "realMoneyTransferred": false,
                      "count": 1,
                      "items": [{
                        "reference": "$reference",
                        "amountKobo": 100000,
                        "currency": "NGN",
                        "beneficiary": {
                          "bankCode": "058",
                          "bankName": "Bank 058",
                          "accountNumberMasked": "0123456789",
                          "accountName": "Ada Okafor"
                        },
                        "transferCode": "TRF_storedcode123",
                        "attemptState": "AWAITING_APPROVAL",
                        "verifiedStatus": "otp",
                        "finalizeAttemptsUsed": 1,
                        "maxFinalizeAttempts": 3,
                        "attemptsRemaining": 2,
                        "readyForOtp": true
                      }]
                    }"""
                )
                url.encodedPath.endsWith("/verify") -> synthetic(
                    recorded.request,
                    200,
                    """{
                      "withdrawal": ${withdrawalJson()},
                      ${stateFields(awaiting = true, verified = false, used = 1)},
                      "outcome": "VERIFIED_STATE",
                      "actionTaken": "AWAITING_APPROVAL",
                      "finalized": false
                    }"""
                )
                else -> synthetic(
                    recorded.request,
                    200,
                    """{
                      "withdrawal": ${withdrawalJson()},
                      ${stateFields(awaiting = true, verified = false, used = 1)}
                    }"""
                )
            }
        }

        val queue = client.listAwaitingApprovals(limit = 10)
        assertTrue("queue failed: $queue", queue is OperatorResult.Success)
        val item = (queue as OperatorResult.Success<OperatorQueueResponse>).value.items.single()
        assertEquals("100000", item.amountKobo)
        assertEquals("******6789", item.beneficiary?.accountNumberMasked)
        assertEquals(2, item.attemptsRemaining)

        val detail = client.getDetail(reference)
        assertTrue("detail failed: $detail", detail is OperatorResult.Success)
        assertTrue(
            "detail must be readyForOtp",
            (detail as OperatorResult.Success<OperatorApprovalStateDto>).value.readyForOtp
        )

        val verified = client.verify(reference)
        assertTrue("verify failed: $verified", verified is OperatorResult.Success)
        val verifyValue = (verified as OperatorResult.Success<OperatorApprovalResultDto>).value
        assertEquals("VERIFIED_STATE", verifyValue.outcome)
        assertFalse(verifyValue.finalized)
        assertFalse(verifyValue.isVerifiedComplete)

        assertEquals(
            listOf(
                "/v1/operator/payouts/?limit=10",
                "/v1/operator/payouts/$reference",
                "/v1/operator/payouts/$reference/verify"
            ),
            paths
        )
        // verify sends an empty body (zero bytes hashed), never an OTP payload.
        assertEquals("", calls[2].bodyText)
        assertTrue(
            "no operator call may carry Authorization",
            calls.all { it.request.header("Authorization") == null }
        )
    }

    @Test
    fun signingInterceptorStripsAnyInjectedAuthorizationHeader() {
        val interceptor = OperatorSigningInterceptor(signer())
        var seenAuth: String? = "unset"
        val terminal = Interceptor { chain ->
            seenAuth = chain.request().header("Authorization")
            synthetic(chain.request(), 200, "{}")
        }
        val client = OkHttpClient.Builder()
            .addInterceptor(interceptor)
            .addInterceptor(terminal)
            .build()
        val req = Request.Builder()
            .url("$baseUrl/v1/operator/payouts/")
            .header("Authorization", "Bearer customer-jwt-must-be-stripped")
            .post(ByteArray(0).toRequestBody(null))
            .build()
        client.newCall(req).execute().close()
        assertNull(seenAuth)
    }

    @Test
    fun rejectsInvalidOtpReferenceAndApprovalKeyLocallyWithoutNetwork() = runBlocking {
        val (client, calls) = clientResponding { req -> synthetic(req.request, 200, "{}") }
        listOf("", "12", "123456789", "abcdef", "1234.5", " 654321").forEach { badOtp ->
            val res = client.approve(reference, badOtp, "apr-valid-key-0001")
            assertTrue(res is OperatorResult.Failure)
            assertEquals("VALIDATION_ERROR", (res as OperatorResult.Failure).code)
            if (badOtp.isNotBlank()) {
                assertFalse(res.message.contains(badOtp.trim()))
            }
        }
        assertTrue(client.approve("WDR-INVALID", "654321", "apr-valid-key-0001") is OperatorResult.Failure)
        assertTrue(client.approve(reference, "654321", "short") is OperatorResult.Failure)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun incorrectOtpReturnsAuthoritativeHeldStateAndNeverClaimsCustomerSessionExpired() = runBlocking {
        val (client, _) = clientResponding { req ->
            synthetic(
                req.request,
                422,
                """{
                  "error": {
                    "code": "OTP_INCORRECT",
                    "message": "Paystack rejected the transfer OTP as incorrect.",
                    "details": {
                      "state": {
                        "withdrawal": ${withdrawalJson()},
                        ${stateFields(awaiting = true, verified = false, used = 1)}
                      }
                    }
                  }
                }"""
            )
        }
        val res = client.approve(reference, "998877", "apr-wrong-0001")
        assertTrue(res is OperatorResult.Failure)
        val failure = res as OperatorResult.Failure
        assertEquals(422, failure.httpCode)
        assertEquals("OTP_INCORRECT", failure.code)
        assertFalse(failure.operatorUnauthorized)
        assertFalse(failure.uncertainOutcome)
        assertNotNull(failure.state)
        assertTrue(failure.state!!.holdRetained)
        assertTrue(failure.state!!.awaitingApproval)
        assertEquals(2, failure.state!!.attemptsRemaining)
        assertEquals("PROCESSING", failure.state!!.withdrawal.status)
        assertFalse(failure.message.contains("998877"))
    }

    @Test
    fun finalizeAckPendingVerificationIsSuccessButNeverMarkedVerifiedComplete() = runBlocking {
        val (client, _) = clientResponding { req ->
            synthetic(
                req.request,
                202,
                """{
                  "withdrawal": ${withdrawalJson("PROCESSING", false)},
                  ${stateFields(awaiting = false, verified = false, used = 1)},
                  "outcome": "FINALIZED_PENDING_VERIFICATION",
                  "actionTaken": "STILL_PENDING",
                  "finalized": true
                }"""
            )
        }
        val res = client.approve(reference, "654321", "apr-pending-0001")
        assertTrue(res is OperatorResult.Success)
        val value = (res as OperatorResult.Success<OperatorApprovalResultDto>).value
        assertTrue(value.finalized)
        assertFalse("finalize ack alone must never be treated as completed", value.isVerifiedComplete)
        assertTrue(value.holdRetained)
        assertEquals("PROCESSING", value.withdrawal.status)
    }

    @Test
    fun killSwitchesAndOperatorAuthFailuresMapDistinctlyFromCustomerSessionExpiry() = runBlocking {
        for ((httpCode, code) in listOf(
            401 to "OPERATOR_UNAUTHENTICATED",
            403 to "OPERATOR_FORBIDDEN",
            409 to "OPERATOR_REPLAY_REJECTED",
            503 to "PAYOUTS_DISABLED",
            503 to "OPERATOR_APPROVAL_DISABLED",
            409 to "OTP_ATTEMPTS_EXHAUSTED"
        )) {
            val (client, _) = clientResponding { req ->
                synthetic(req.request, httpCode, """{"error":{"code":"$code","message":"detail"}}""")
            }
            val res = client.approve(reference, "654321", "apr-case-$httpCode-$code")
            assertTrue(res is OperatorResult.Failure)
            val failure = res as OperatorResult.Failure
            assertEquals(code, failure.code)
            assertEquals(httpCode == 401, failure.operatorUnauthorized)
            assertEquals(httpCode == 403, failure.operatorForbidden)
            assertFalse("4xx/503 domain answers are definitive, not unknown commit outcomes", failure.uncertainOutcome)
        }
    }

    @Test
    fun connectionDropOnApproveIsUncertainAndRetryGeneratesFreshNonce() = runBlocking {
        var attempt = 0
        val nonces = mutableListOf<String?>()
        val base = OperatorApprovalClient(baseUrl, signer())
        val flaky = Interceptor { chain ->
            attempt += 1
            nonces += chain.request().header(OPERATOR_NONCE_HEADER)
            if (attempt == 1) throw IOException("simulated commit-then-drop")
            synthetic(
                chain.request(),
                200,
                """{
                  "withdrawal": ${withdrawalJson("COMPLETED", true)},
                  ${stateFields(awaiting = false, verified = true)},
                  "outcome": "SETTLED_COMPLETED",
                  "actionTaken": "SETTLED_COMPLETED"
                }"""
            )
        }
        val client = base.withAppendedInterceptorForTests(flaky)
        val key = "apr-retry-same-key-0001"

        val first = client.approve(reference, "654321", key)
        assertTrue(first is OperatorResult.Failure)
        assertTrue((first as OperatorResult.Failure).network)
        assertTrue(first.uncertainOutcome)

        val second = client.approve(reference, "654321", key)
        assertTrue(second is OperatorResult.Success)
        assertEquals(2, nonces.size)
        assertNotEquals("HMAC replay protection requires a fresh nonce per HTTP attempt", nonces[0], nonces[1])
    }

    @Test
    fun debugLoggingIsBasicOnlyAndNeverLogsOtpSignatureOrSecret() = runBlocking {
        val logs = mutableListOf<String>()
        val (client, _) = clientResponding(
            handler = { req ->
                synthetic(
                    req.request,
                    200,
                    """{
                      "withdrawal": ${withdrawalJson("COMPLETED", true)},
                      ${stateFields(awaiting = false, verified = true)},
                      "outcome": "SETTLED_COMPLETED"
                    }"""
                )
            },
            debugLogging = true,
            logs = logs
        )
        val logging = client.httpClient.interceptors.filterIsInstance<HttpLoggingInterceptor>().single()
        assertEquals(HttpLoggingInterceptor.Level.BASIC, logging.level)
        client.approve(reference, "654321", "apr-log-check-0001")

        assertTrue(logs.isNotEmpty())
        val joined = logs.joinToString("\n")
        assertFalse(joined.contains("654321"))
        assertFalse(joined.contains(secret))
        assertFalse(Regex("[0-9a-f]{64}").containsMatchIn(joined))
    }

    @Test
    fun enforcesHttpsAndBuildsFreshClientWithoutCustomerSessionInterceptor() {
        assertTrue(runCatching { OperatorApprovalClient("http://insecure.example.test/", signer()) }.isFailure)
        assertTrue(runCatching { OperatorApprovalClient("https://example.test/api", signer()) }.isFailure)
        assertTrue(runCatching { OperatorApprovalClient("https://user:pass@example.test/", signer()) }.isFailure)
        assertTrue(runCatching { OperatorApprovalClient("https://example.test/?x=1", signer()) }.isFailure)
        assertTrue(runCatching { OperatorApprovalClient("http://127.0.0.1:8080/", signer()) }.isFailure)
        OperatorApprovalClient("http://127.0.0.1:8080/", signer(), allowLoopbackHttpForTests = true)
        val client = OperatorApprovalClient(baseUrl, signer())
        assertEquals(1, client.httpClient.interceptors.size)
        assertTrue(client.httpClient.interceptors.single() is OperatorSigningInterceptor)
        assertFalse(client.httpClient.followRedirects)
        assertFalse(client.httpClient.retryOnConnectionFailure)
    }

    @Test
    fun operator401NeverTriggersCustomerSessionClearWhileCustomer401Does() {
        val session = AuthSession(
            token = "customer-jwt",
            expiresAtEpochMs = System.currentTimeMillis() + 60_000L,
            user = User(
                id = "user-1",
                fullName = "Ada Okafor",
                phone = "+2348030000000",
                email = "ada@example.com",
                phoneVerified = true,
                kycStatus = "VERIFIED"
            )
        )
        var customerCleared = false
        val customerInterceptor = CustomerSessionInterceptor.create(
            sessionProvider = { session },
            onUnauthorized = { customerCleared = true }
        )
        val unauthorizedTerminal = Interceptor { chain -> synthetic(chain.request(), 401, """{"error":{"code":"UNAUTHENTICATED"}}""") }

        // Customer stack: Bearer attached -> 401 clears the session.
        val customerClient = OkHttpClient.Builder()
            .addInterceptor(customerInterceptor)
            .addInterceptor(unauthorizedTerminal)
            .build()
        customerClient.newCall(Request.Builder().url("$baseUrl/v1/withdrawals").build()).execute().close()
        assertTrue("customer 401 with Bearer must clear session", customerCleared)

        // Operator stack: 401 has NO Bearer and NO CustomerSessionInterceptor -> callback never runs.
        customerCleared = false
        val operatorClient = OperatorApprovalClient(baseUrl, signer())
            .withAppendedInterceptorForTests(unauthorizedTerminal)
        runBlocking {
            val res = operatorClient.listAwaitingApprovals()
            assertTrue(res is OperatorResult.Failure)
            assertTrue((res as OperatorResult.Failure).operatorUnauthorized)
        }
        assertFalse("operator 401 must never clear the customer session", customerCleared)
    }

    @Test
    fun phase6HAuthorizeSendsOnlyApprovalRequestIdNeverOtpAndReadsNestedState() = runBlocking {
        val (client, calls) = clientResponding { req ->
            synthetic(
                req.request,
                202,
                """{
                  "mode": "sandbox",
                  "realMoneyTransferred": false,
                  "confirmationBasis": "INDEPENDENT_PROVIDER_VERIFICATION",
                  "duplicate": false,
                  "executed": true,
                  "awaitingSecondApproval": false,
                  "state": {
                    "withdrawal": ${withdrawalJson("PROCESSING", false)},
                    ${stateFields(awaiting = true, verified = false, used = 0)},
                    "authorization": {"stage": "AWAITING_OTP", "providerAuthorization": "OTP_REQUIRED"}
                  }
                }"""
            )
        }

        val result = client.authorize(reference, approvalRequestId = "auth-android-00000001")
        assertTrue(result is OperatorResult.Success)
        val value = (result as OperatorResult.Success<OperatorDecisionResultDto>).value
        assertFalse("202 AWAITING_OTP must NEVER report verified completion", value.isVerifiedComplete)
        assertTrue(value.executed)
        assertFalse(value.awaitingSecondApproval)
        assertFalse(value.realMoneyTransferred)
        assertEquals("PROCESSING", value.state.withdrawal.status)

        val sent = calls.single()
        assertEquals("POST", sent.request.method)
        assertEquals("/v1/operator/payouts/$reference/authorize", sent.request.url.encodedPath)
        assertEquals("auth-android-00000001", sent.request.header("Idempotency-Key"))
        assertNull(sent.request.header("Authorization"))
        assertEquals("""{"approvalRequestId":"auth-android-00000001"}""", sent.bodyText)
        assertFalse(sent.bodyText.contains("otp"))
    }

    @Test
    fun phase6HRejectAndReviewValidateLocallyAndSignExactBodies() = runBlocking {
        val (client, calls) = clientResponding { req ->
            val isReject = req.request.url.encodedPath.endsWith("/reject")
            synthetic(
                req.request,
                200,
                """{
                  "mode": "sandbox",
                  "realMoneyTransferred": false,
                  "duplicate": false,
                  "state": {
                    "withdrawal": ${withdrawalJson(if (isReject) "FAILED" else "PROCESSING", isReject)},
                    ${stateFields(awaiting = false, verified = false, used = 0)}
                  }
                }"""
            )
        }

        // Local validation failures must make ZERO network calls.
        assertTrue(client.authorize("bad-ref") is OperatorResult.Failure)
        assertTrue(client.authorize(reference, approvalRequestId = "short") is OperatorResult.Failure)
        assertTrue(client.reject(reference, reasonCode = "free text!") is OperatorResult.Failure)
        assertTrue(client.review(reference, decision = "APPROVE") is OperatorResult.Failure)
        assertEquals(0, calls.size)

        val rejected = client.reject(
            reference,
            decisionRequestId = "rej-android-00000001",
            reasonCode = "operator_review_declined"
        )
        assertTrue(rejected is OperatorResult.Success)
        assertEquals("FAILED", (rejected as OperatorResult.Success<OperatorDecisionResultDto>).value.state.withdrawal.status)
        assertEquals(
            """{"decisionRequestId":"rej-android-00000001","reasonCode":"OPERATOR_REVIEW_DECLINED"}""",
            calls[0].bodyText
        )
        assertEquals("rej-android-00000001", calls[0].request.header("Idempotency-Key"))

        val reviewed = client.review(
            reference,
            decision = "clear_manual_review",
            reviewRequestId = "rev-android-00000001",
            reasonCode = "VERIFIED_WITH_CUSTOMER"
        )
        assertTrue(reviewed is OperatorResult.Success)
        assertEquals(
            """{"reviewRequestId":"rev-android-00000001","decision":"CLEAR_MANUAL_REVIEW","reasonCode":"VERIFIED_WITH_CUSTOMER"}""",
            calls[1].bodyText
        )
        for (call in calls) {
            assertEquals("POST", call.request.method)
            assertNull(call.request.header("Authorization"))
            assertEquals(operatorId, call.request.header(OPERATOR_ID_HEADER))
        }
    }

    @Test
    fun phase6HFlatQueueDecodesStageRiskAndCanApproveWithMaskedNuban() {
        val decoded = decodeOperatorQueue(
            """{"mode":"sandbox","realMoneyTransferred":false,"count":1,"items":[{
              "reference":"$reference","amountKobo":15000000,"currency":"NGN","status":"PROCESSING",
              "stage":"AWAITING_SECOND_APPROVAL","attentionReason":"Two-person approval required (1/2).",
              "providerAuthorization":"NOT_SUBMITTED","riskLevel":"MEDIUM",
              "riskCodes":["ABOVE_DUAL_APPROVAL_THRESHOLD","NEW_BENEFICIARY_HIGH_AMOUNT"],
              "requiredApprovals":2,"validApprovalCount":1,"canApprove":true,"readyForOtp":false,
              "beneficiary":{"bankCode":"058","bankName":"GTBank","accountNumberMasked":"0123456789","accountName":"Ada Okafor"}
            }]}"""
        )
        val item = decoded.items.single()
        assertEquals("15000000", item.amountKobo)
        assertEquals("AWAITING_SECOND_APPROVAL", item.stage)
        assertEquals(2, item.requiredApprovals)
        assertEquals(1, item.validApprovalCount)
        assertTrue(item.canApprove)
        assertFalse(item.readyForOtp)
        assertEquals(listOf("ABOVE_DUAL_APPROVAL_THRESHOLD", "NEW_BENEFICIARY_HIGH_AMOUNT"), item.riskCodes)
        assertEquals("******6789", item.beneficiary?.accountNumberMasked)
    }
}
