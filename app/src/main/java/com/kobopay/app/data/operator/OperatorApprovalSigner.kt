package com.kobopay.app.data.operator

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Operator-only HMAC-SHA256 request signer for `/v1/operator/payouts/...`.
 *
 * Mirrors `backend/src/payout-operator-auth.ts` byte-for-byte. Completely
 * independent of customer JWT sessions: an operator secret is NEVER derivable
 * from, or interchangeable with, a customer `Bearer` token.
 *
 * Pure JVM (no Android imports) so signing vectors are unit-tested on the JVM
 * against the backend's own TypeScript implementation.
 */
const val OPERATOR_AUTH_VERSION = "kobopay-operator-approval-v1"
const val OPERATOR_ID_HEADER = "X-KoboPay-Operator-Id"
const val OPERATOR_TIMESTAMP_HEADER = "X-KoboPay-Operator-Timestamp"
const val OPERATOR_NONCE_HEADER = "X-KoboPay-Operator-Nonce"
const val OPERATOR_SIGNATURE_HEADER = "X-KoboPay-Operator-Signature"

val OPERATOR_SENSITIVE_HEADERS: Set<String> = setOf(
    OPERATOR_ID_HEADER,
    OPERATOR_TIMESTAMP_HEADER,
    OPERATOR_NONCE_HEADER,
    OPERATOR_SIGNATURE_HEADER,
    "Authorization"
)

private val OPERATOR_ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._@-]{1,119}$")
private val OPERATOR_SECRET_REGEX = Regex("^[A-Za-z0-9_-]{43,128}$")
private val SECRET_PLACEHOLDER_PREFIX =
    Regex("^(replace-with|change-?me|your-|todo|example|placeholder)", RegexOption.IGNORE_CASE)
private val PAYSTACK_KEY_PREFIX = Regex("^(sk|pk)_(live|test)_", RegexOption.IGNORE_CASE)
private val REPEATED_BLOCK_SECRET = Regex("^(.{1,8})\\1+$")
private val HEX_CHARS = "0123456789abcdef".toCharArray()

/** Operator credentials. [toString] NEVER exposes the HMAC secret. */
class OperatorCredentials(
    operatorId: String,
    secretKey: String
) {
    val operatorId: String = operatorId.trim()
    private val keyBytes: ByteArray

    init {
        val id = this.operatorId
        val key = secretKey.trim()
        require(OPERATOR_ID_REGEX.matches(id)) { "Invalid operator ID format." }
        require(
            OPERATOR_SECRET_REGEX.matches(key) &&
                key.toSet().size >= 16 &&
                !SECRET_PLACEHOLDER_PREFIX.containsMatchIn(key) &&
                !PAYSTACK_KEY_PREFIX.containsMatchIn(key) &&
                !REPEATED_BLOCK_SECRET.matches(key)
        ) {
            "Operator HMAC secret must be a 43-128 char high-entropy token."
        }
        keyBytes = key.toByteArray(Charsets.UTF_8)
    }

    internal fun hmacSha256Hex(canonical: ByteArray): String {
        val keyCopy = keyBytes.copyOf()
        return try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(keyCopy, "HmacSHA256"))
            mac.doFinal(canonical).toHexLowercase()
        } finally {
            // Best-effort scrub of the temporary key copy after use.
            keyCopy.fill(0)
        }
    }

    override fun toString(): String = "OperatorCredentials(operatorId=$operatorId, secretKey=***)"
}

internal fun ByteArray.toHexLowercase(): String {
    val out = CharArray(size * 2)
    for (i in indices) {
        val v = this[i].toInt() and 0xff
        out[i * 2] = HEX_CHARS[v ushr 4]
        out[i * 2 + 1] = HEX_CHARS[v and 0x0f]
    }
    return String(out)
}

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).toHexLowercase()

fun buildOperatorCanonicalString(
    operatorId: String,
    method: String,
    pathWithQuery: String,
    timestampMs: String,
    nonce: String,
    bodySha256Hex: String
): String = listOf(
    OPERATOR_AUTH_VERSION,
    operatorId,
    method.uppercase(),
    pathWithQuery,
    timestampMs,
    nonce,
    bodySha256Hex.lowercase()
).joinToString("\n")

data class OperatorSignedHeaders(
    val headers: Map<String, String>,
    val nonce: String,
    val timestampMs: String
)

class OperatorApprovalSigner(
    private val credentials: OperatorCredentials,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val nonceGenerator: () -> String = ::randomOperatorNonce
) {
    /**
     * Signs the EXACT raw request bytes that will be transmitted (empty array for
     * bodyless GET/POST-verify). Each call mints a fresh timestamp + nonce.
     */
    fun sign(
        method: String,
        pathWithQuery: String,
        rawBody: ByteArray = ByteArray(0)
    ): OperatorSignedHeaders {
        val timestampMs = clockMs().toString()
        val nonce = nonceGenerator()
        val bodyDigest = sha256Hex(rawBody)
        val canonical = buildOperatorCanonicalString(
            operatorId = credentials.operatorId,
            method = method,
            pathWithQuery = pathWithQuery,
            timestampMs = timestampMs,
            nonce = nonce,
            bodySha256Hex = bodyDigest
        )
        val signature = credentials.hmacSha256Hex(canonical.toByteArray(Charsets.UTF_8))
        return OperatorSignedHeaders(
            headers = mapOf(
                OPERATOR_ID_HEADER to credentials.operatorId,
                OPERATOR_TIMESTAMP_HEADER to timestampMs,
                OPERATOR_NONCE_HEADER to nonce,
                OPERATOR_SIGNATURE_HEADER to signature
            ),
            nonce = nonce,
            timestampMs = timestampMs
        )
    }
}

fun randomOperatorNonce(): String {
    val bytes = ByteArray(16)
    SecureRandom().nextBytes(bytes)
    val buffer = ByteBuffer.wrap(bytes)
    val mostSig = buffer.getLong()
    val leastSig = buffer.getLong()
    // UUID string without dashes = 32 lowercase hex chars, matches backend 16..80 [A-Za-z0-9_-].
    return UUID(mostSig, leastSig).toString().replace("-", "")
}

fun newApprovalRequestId(): String = "apr-${UUID.randomUUID()}"
