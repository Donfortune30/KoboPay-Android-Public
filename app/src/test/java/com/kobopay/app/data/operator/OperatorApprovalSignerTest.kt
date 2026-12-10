package com.kobopay.app.data.operator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OperatorApprovalSignerTest {

    private val secret = "9f8e7d6c5b4a39281706f5e4d3c2b1a09876543210fedcba9876543210abcdef"
    private val operatorId = "ops.reviewer@kobopay.test"

    @Test
    fun matchesBackendTypeScriptSignerByteForByte() {
        val rawBody = "{\"otp\":\"654321\",\"approvalRequestId\":\"apr-android-00000001\"}"
            .toByteArray(Charsets.UTF_8)
        assertEquals(
            "b62ca66adad00e2ad476eb66eb8c42ba8efd9b17286e91650a8472a8efb00678",
            sha256Hex(rawBody)
        )
        val signer = OperatorApprovalSigner(
            credentials = OperatorCredentials(operatorId, secret),
            clockMs = { 1_799_000_000_123L },
            nonceGenerator = { "android-nonce-000001" }
        )
        val signed = signer.sign(
            method = "post",
            pathWithQuery = "/v1/operator/payouts/WDR-20261204-ABCDEF123456/approve",
            rawBody = rawBody
        )
        assertEquals(
            mapOf(
                OPERATOR_ID_HEADER to operatorId,
                OPERATOR_TIMESTAMP_HEADER to "1799000000123",
                OPERATOR_NONCE_HEADER to "android-nonce-000001",
                // Computed by backend/src/payout-operator-auth.ts signOperatorRequest().
                OPERATOR_SIGNATURE_HEADER to "1880fd6dff02b61fd7a4f358f0368b179cfd2e3c3f69048b2257801ebc123eff"
            ),
            signed.headers
        )
    }

    @Test
    fun emptyBodyDigestMatchesSha256OfEmptyString() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            sha256Hex(ByteArray(0))
        )
    }

    @Test
    fun signatureBindsMethodPathQueryTimestampNonceAndExactBodyBytes() {
        val signer = OperatorApprovalSigner(
            credentials = OperatorCredentials(operatorId, secret),
            clockMs = { 1_800_000_000_000L },
            nonceGenerator = { "fixed-nonce-000001" }
        )
        val path = "/v1/operator/payouts/wdr_0123456789abcdef0123456789abcdef/approve"
        val bodyA = "{\"otp\":\"654321\",\"approvalRequestId\":\"apr-00000001\"}".toByteArray(Charsets.UTF_8)
        val bodyWhitespace =
            "{ \"otp\": \"654321\", \"approvalRequestId\": \"apr-00000001\" }".toByteArray(Charsets.UTF_8)
        val base = signer.sign("POST", path, bodyA).headers.getValue(OPERATOR_SIGNATURE_HEADER)

        assertNotEquals(base, signer.sign("POST", path, bodyWhitespace).headers.getValue(OPERATOR_SIGNATURE_HEADER))
        assertNotEquals(base, signer.sign("GET", path, bodyA).headers.getValue(OPERATOR_SIGNATURE_HEADER))
        assertNotEquals(
            base,
            signer.sign("POST", "$path?x=1", bodyA).headers.getValue(OPERATOR_SIGNATURE_HEADER)
        )
        val later = OperatorApprovalSigner(
            credentials = OperatorCredentials(operatorId, secret),
            clockMs = { 1_800_000_000_001L },
            nonceGenerator = { "fixed-nonce-000001" }
        ).sign("POST", path, bodyA).headers.getValue(OPERATOR_SIGNATURE_HEADER)
        assertNotEquals(base, later)
    }

    @Test
    fun generatedNoncesAreFreshSingleUseTokens() {
        val signer = OperatorApprovalSigner(OperatorCredentials(operatorId, secret))
        val first = signer.sign("GET", "/v1/operator/payouts")
        val second = signer.sign("GET", "/v1/operator/payouts")
        assertNotEquals(first.nonce, second.nonce)
        val nonceRegex = Regex("^[A-Za-z0-9_-]{16,80}$")
        assertTrue(nonceRegex.matches(first.nonce))
        assertTrue(nonceRegex.matches(second.nonce))
        assertTrue(newApprovalRequestId().matches(Regex("^[A-Za-z0-9][A-Za-z0-9._:-]{7,127}$")))
    }

    @Test
    fun credentialsAndApproveRequestToStringNeverExposeSecretOrOtp() {
        val credentials = OperatorCredentials(operatorId, secret)
        assertFalse(credentials.toString().contains(secret))
        assertTrue(credentials.toString().contains("***"))

        val request = OperatorApproveRequest(otp = "654321", approvalRequestId = "apr-00000001")
        assertFalse(request.toString().contains("654321"))
        assertTrue(request.toString().contains("apr-00000001"))
    }

    @Test
    fun rejectsWeakSecretsAndMalformedOperatorIds() {
        val invalidSecrets = listOf(
            "short",
            "a".repeat(64),
            "sk_test_0123456789abcdef0123456789abcdef",
            "sk_test_" + "0123456789abcdef".repeat(3),
            "contains space 0123456789abcdef0123456789abcdef"
        )
        invalidSecrets.forEach { weak ->
            val thrown = runCatching { OperatorCredentials(operatorId, weak) }.exceptionOrNull()
            assertTrue("expected rejection for $weak", thrown is IllegalArgumentException)
        }
        listOf("", "a", "ops alice", "-leading").forEach { badId ->
            assertTrue(runCatching { OperatorCredentials(badId, secret) }.isFailure)
        }
    }
}
