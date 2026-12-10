package com.kobopay.app.data.operator

import com.google.gson.JsonObject
import com.kobopay.app.data.withdrawals.normalizeKoboString
import com.kobopay.app.data.withdrawals.scrubNubans
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import okio.Buffer

/**
 * Operator-only client for `/v1/operator/payouts/...` (Paystack sandbox transfer OTP approval).
 *
 * SECURITY BOUNDARIES:
 *  - Built on a FRESH [OkHttpClient.Builder] — never derived from the customer's
 *    `AppContainer` client, so it can NEVER inherit customer Bearer injection or
 *    `CustomerSessionInterceptor`'s 401 session clearing.
 *  - Explicitly strips any `Authorization` header: customer JWTs are never sent here.
 *  - Signs every request with `OperatorApprovalSigner` over exact method, path+query,
 *    epoch-ms timestamp, single-use nonce, and SHA-256 of exact raw body bytes.
 *  - HTTPS-only (loopback HTTP allowed only behind an explicit test-only flag).
 *  - Debug logging (when explicitly enabled by an operator build) is BASIC-only and
 *    redacts all operator signature headers — request/response bodies (which carry
 *    the OTP on approve) are NEVER logged.
 *  - [approve] NEVER accepts a transfer code: the backend always loads the stored
 *    `provider_transfer_code` from the persisted payout attempt.
 *  - Finalize acknowledgement never marks a withdrawal complete locally: callers
 *    check [OperatorApprovalResultDto.isVerifiedComplete] (status COMPLETED AND
 *    `independentlyVerified == true`).
 *
 * Not instantiated in `AppContainer` or any customer screen/navigation graph.
 */
class OperatorApprovalClient internal constructor(
    private val baseUrl: HttpUrl,
    private val signer: OperatorApprovalSigner,
    internal val httpClient: OkHttpClient
) {
    constructor(
        baseUrl: String,
        signer: OperatorApprovalSigner,
        debugLogging: Boolean = false,
        logger: HttpLoggingInterceptor.Logger = HttpLoggingInterceptor.Logger.DEFAULT,
        connectTimeoutMs: Long = 10_000L,
        readTimeoutMs: Long = 25_000L,
        allowLoopbackHttpForTests: Boolean = false
    ) : this(
        baseUrl = validatedBaseUrl(baseUrl, allowLoopbackHttpForTests),
        signer = signer,
        httpClient = buildIsolatedClient(
            signer = signer,
            debugLogging = debugLogging,
            logger = logger,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs
        )
    )

    private val gson = createOperatorGson()

    /** Test-only hook: appends a short-circuiting interceptor AFTER HMAC signing. */
    internal fun withAppendedInterceptorForTests(interceptor: Interceptor): OperatorApprovalClient =
        OperatorApprovalClient(
            baseUrl = baseUrl,
            signer = signer,
            httpClient = httpClient.newBuilder().addInterceptor(interceptor).build()
        )

    suspend fun listAwaitingApprovals(limit: Int = 25): OperatorResult<OperatorQueueResponse> {
        val safeLimit = limit.coerceIn(1, 50)
        return execute("GET", "v1/operator/payouts/?limit=$safeLimit") { raw, code ->
            decodeOperatorQueue(raw) to code
        }
    }

    suspend fun getDetail(reference: String): OperatorResult<OperatorApprovalStateDto> {
        val ref = reference.trim()
        if (!OPERATOR_WITHDRAWAL_REF_REGEX.matches(ref)) {
            return invalidReference()
        }
        return execute("GET", "v1/operator/payouts/${encodePathSegment(ref)}") { raw, code ->
            normalizeState(gson.fromJson(raw, OperatorApprovalStateDto::class.java)) to code
        }
    }

    /** Read-only independent verification — never sends an OTP. */
    suspend fun verify(reference: String): OperatorResult<OperatorApprovalResultDto> {
        val ref = reference.trim()
        if (!OPERATOR_WITHDRAWAL_REF_REGEX.matches(ref)) {
            return invalidReference()
        }
        return execute("POST", "v1/operator/payouts/${encodePathSegment(ref)}/verify") { raw, code ->
            normalizeResult(gson.fromJson(raw, OperatorApprovalResultDto::class.java)) to code
        }
    }

    /**
     * Submits the Paystack transfer OTP with a durable [approvalRequestId].
     * On `uncertainOutcome == true`, retry with the SAME [approvalRequestId] — the
     * signer automatically mints a fresh HMAC nonce for the new HTTP attempt.
     */
    suspend fun approve(
        reference: String,
        otp: String,
        approvalRequestId: String = newApprovalRequestId()
    ): OperatorResult<OperatorApprovalResultDto> {
        val ref = reference.trim()
        if (!OPERATOR_WITHDRAWAL_REF_REGEX.matches(ref)) {
            return invalidReference()
        }
        if (!OTP_REGEX.matches(otp)) {
            return OperatorResult.Failure(
                message = "Transfer OTP must be 4 to 8 digits.",
                code = "VALIDATION_ERROR",
                httpCode = null
            )
        }
        val key = approvalRequestId.trim()
        if (!APPROVAL_KEY_REGEX.matches(key)) {
            return OperatorResult.Failure(
                message = "approvalRequestId must be 8-128 ASCII letters, digits, '.', '_', ':' or '-'.",
                code = "VALIDATION_ERROR",
                httpCode = null
            )
        }
        // Build compact JSON deterministically; toString on the DTO redacts the OTP.
        val requestDto = OperatorApproveRequest(otp = otp, approvalRequestId = key)
        val json = JsonObject().apply {
            addProperty("otp", requestDto.otp)
            addProperty("approvalRequestId", requestDto.approvalRequestId)
        }.toString()
        val bodyBytes = json.toByteArray(Charsets.UTF_8)
        return try {
            execute(
                method = "POST",
                relativePath = "v1/operator/payouts/${encodePathSegment(ref)}/approve",
                rawBody = bodyBytes,
                extraHeaders = mapOf("Idempotency-Key" to key)
            ) { raw, code ->
                normalizeResult(gson.fromJson(raw, OperatorApprovalResultDto::class.java)) to code
            }
        } finally {
            // Best-effort scrub of temporary plaintext body buffer.
            bodyBytes.fill(0)
        }
    }

    /**
     * Phase 6H one-tap operator authorization for a pre-initiation hold.
     * NEVER sends an OTP. Depending on Paystack's response, the withdrawal either
     * settles after independent verification, awaits a second approver, or transitions
     * to `AWAITING_OTP` (after which [approve] submits the Paystack TEST OTP).
     */
    suspend fun authorize(
        reference: String,
        approvalRequestId: String = newApprovalRequestId()
    ): OperatorResult<OperatorDecisionResultDto> {
        val ref = reference.trim()
        if (!OPERATOR_WITHDRAWAL_REF_REGEX.matches(ref)) {
            return invalidReference()
        }
        val key = approvalRequestId.trim()
        if (!APPROVAL_KEY_REGEX.matches(key)) {
            return invalidDecisionKey("approvalRequestId")
        }
        val bodyBytes = JsonObject().apply {
            addProperty("approvalRequestId", key)
        }.toString().toByteArray(Charsets.UTF_8)
        return execute(
            method = "POST",
            relativePath = "v1/operator/payouts/${encodePathSegment(ref)}/authorize",
            rawBody = bodyBytes,
            extraHeaders = mapOf("Idempotency-Key" to key)
        ) { raw, code ->
            normalizeDecision(gson.fromJson(raw, OperatorDecisionResultDto::class.java)) to code
        }
    }

    /**
     * Phase 6H operator rejection of an uninitiated hold (releases the hold via a
     * balanced WITHDRAWAL_RELEASE journal). Fails with 409 once submitted to Paystack.
     */
    suspend fun reject(
        reference: String,
        decisionRequestId: String = newApprovalRequestId(),
        reasonCode: String? = null
    ): OperatorResult<OperatorDecisionResultDto> {
        val ref = reference.trim()
        if (!OPERATOR_WITHDRAWAL_REF_REGEX.matches(ref)) {
            return invalidReference()
        }
        val key = decisionRequestId.trim()
        if (!APPROVAL_KEY_REGEX.matches(key)) {
            return invalidDecisionKey("decisionRequestId")
        }
        val normalizedReason = reasonCode?.trim()?.uppercase()
        if (normalizedReason != null && !REASON_CODE_REGEX.matches(normalizedReason)) {
            return invalidReasonCode()
        }
        val bodyBytes = JsonObject().apply {
            addProperty("decisionRequestId", key)
            if (normalizedReason != null) addProperty("reasonCode", normalizedReason)
        }.toString().toByteArray(Charsets.UTF_8)
        return execute(
            method = "POST",
            relativePath = "v1/operator/payouts/${encodePathSegment(ref)}/reject",
            rawBody = bodyBytes,
            extraHeaders = mapOf("Idempotency-Key" to key)
        ) { raw, code ->
            normalizeDecision(gson.fromJson(raw, OperatorDecisionResultDto::class.java)) to code
        }
    }

    /**
     * Phase 6H risk review: `NOTE` records a verification note (`verify` permission);
     * `CLEAR_MANUAL_REVIEW` clears an owner risk gate (`manage_operators` required).
     */
    suspend fun review(
        reference: String,
        decision: String,
        reviewRequestId: String = newApprovalRequestId(),
        reasonCode: String? = null
    ): OperatorResult<OperatorDecisionResultDto> {
        val ref = reference.trim()
        if (!OPERATOR_WITHDRAWAL_REF_REGEX.matches(ref)) {
            return invalidReference()
        }
        val normalizedDecision = decision.trim().uppercase()
        if (normalizedDecision != "NOTE" && normalizedDecision != "CLEAR_MANUAL_REVIEW") {
            return OperatorResult.Failure(
                message = "Review decision must be NOTE or CLEAR_MANUAL_REVIEW.",
                code = "VALIDATION_ERROR",
                httpCode = null
            )
        }
        val key = reviewRequestId.trim()
        if (!APPROVAL_KEY_REGEX.matches(key)) {
            return invalidDecisionKey("reviewRequestId")
        }
        val normalizedReason = reasonCode?.trim()?.uppercase()
        if (normalizedReason != null && !REASON_CODE_REGEX.matches(normalizedReason)) {
            return invalidReasonCode()
        }
        val bodyBytes = JsonObject().apply {
            addProperty("reviewRequestId", key)
            addProperty("decision", normalizedDecision)
            if (normalizedReason != null) addProperty("reasonCode", normalizedReason)
        }.toString().toByteArray(Charsets.UTF_8)
        return execute(
            method = "POST",
            relativePath = "v1/operator/payouts/${encodePathSegment(ref)}/review",
            rawBody = bodyBytes,
            extraHeaders = mapOf("Idempotency-Key" to key)
        ) { raw, code ->
            normalizeDecision(gson.fromJson(raw, OperatorDecisionResultDto::class.java)) to code
        }
    }

    private fun <T> invalidDecisionKey(field: String): OperatorResult<T> = OperatorResult.Failure(
        message = "$field must be 8-128 ASCII letters, digits, '.', '_', ':' or '-'.",
        code = "VALIDATION_ERROR",
        httpCode = null
    )

    private fun <T> invalidReasonCode(): OperatorResult<T> = OperatorResult.Failure(
        message = "reasonCode must be 2-64 uppercase letters, digits or underscores starting with a letter.",
        code = "VALIDATION_ERROR",
        httpCode = null
    )

    private fun <T> invalidReference(): OperatorResult<T> = OperatorResult.Failure(
        message = "Invalid withdrawal reference.",
        code = "VALIDATION_ERROR",
        httpCode = null
    )

    private suspend fun <T : Any> execute(
        method: String,
        relativePath: String,
        rawBody: ByteArray? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        decode: (String, Int) -> Pair<T, Int>
    ): OperatorResult<T> {
        val url = baseUrl.resolve(relativePath)
            ?: return OperatorResult.Failure(message = "Invalid operator endpoint URL.", code = "INVALID_URL")
        if (!url.isHttps && !isLoopbackHost(url.host)) {
            return OperatorResult.Failure(
                message = "Operator approval requires an HTTPS endpoint.",
                code = "HTTPS_REQUIRED",
                operatorForbidden = true
            )
        }
        val builder = Request.Builder().url(url)
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }
        val mediaType = "application/json; charset=utf-8".toMediaType()
        when (method.uppercase()) {
            "GET" -> builder.get()
            "POST" -> builder.post((rawBody ?: ByteArray(0)).toRequestBody(mediaType))
            else -> return OperatorResult.Failure(message = "Unsupported method.", code = "INVALID_METHOD")
        }
        if (rawBody != null) builder.header("Content-Type", "application/json; charset=utf-8")
        val request = builder.build()

        val response: Response = try {
            httpClient.await(request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            return OperatorResult.Failure(
                message = "Connection interrupted before KoboPay confirmed the operator request. " +
                    "Retry with the same approvalRequestId (a fresh signature is generated automatically).",
                code = "NETWORK_INTERRUPTED",
                network = true,
                uncertainOutcome = method.equals("POST", ignoreCase = true)
            )
        }

        return response.use { resp ->
            val raw = runCatching { resp.body?.string().orEmpty() }.getOrElse {
                return OperatorResult.Failure(
                    message = "Operator response was interrupted or unreadable.",
                    code = "UNREADABLE_RESPONSE",
                    httpCode = resp.code,
                    uncertainOutcome = method.equals("POST", ignoreCase = true)
                )
            }
            if (resp.code !in 200..299) {
                return parseError(resp.code, raw, method)
            }
            try {
                val (value, code) = decode(raw, resp.code)
                OperatorResult.Success(value = value, httpCode = code)
            } catch (_: Exception) {
                OperatorResult.Failure(
                    message = "KoboPay returned an unreadable operator payload; status was not assumed.",
                    code = "MALFORMED_RESPONSE",
                    httpCode = resp.code,
                    uncertainOutcome = method.equals("POST", ignoreCase = true)
                )
            }
        }
    }

    // Gson Unsafe allocation bypasses Kotlin null checks/defaults when JSON omits fields.
    // Never call `.copy()` on an unverified Unsafe-allocated DTO: its generated null-check
    // intrinsics NPE on any omitted non-null String. Rebuild via constructors with fallbacks.
    private fun requirePresent(value: Any?, field: String) {
        if (value == null) throw IOException("Missing $field in operator payload.")
    }

    private fun normalizeState(dto: OperatorApprovalStateDto): OperatorApprovalStateDto {
        requirePresent(dto.withdrawal, "withdrawal")
        requirePresent(dto.payout, "payout")
        return OperatorApprovalStateDto(
            withdrawal = dto.withdrawal,
            payout = dto.payout,
            independentlyVerified = dto.independentlyVerified,
            holdRetained = dto.holdRetained,
            awaitingApproval = dto.awaitingApproval,
            readyForOtp = dto.readyForOtp,
            finalizeAttemptsUsed = dto.finalizeAttemptsUsed,
            maxFinalizeAttempts = dto.maxFinalizeAttempts,
            attemptsRemaining = dto.attemptsRemaining,
            finalizeHistory = normalizeFinalizeHistory(dto.finalizeHistory)
        )
    }

    private fun normalizeResult(dto: OperatorApprovalResultDto): OperatorApprovalResultDto {
        requirePresent(dto.withdrawal, "withdrawal")
        requirePresent(dto.payout, "payout")
        return OperatorApprovalResultDto(
            withdrawal = dto.withdrawal,
            payout = dto.payout,
            independentlyVerified = dto.independentlyVerified,
            holdRetained = dto.holdRetained,
            awaitingApproval = dto.awaitingApproval,
            readyForOtp = dto.readyForOtp,
            finalizeAttemptsUsed = dto.finalizeAttemptsUsed,
            maxFinalizeAttempts = dto.maxFinalizeAttempts,
            attemptsRemaining = dto.attemptsRemaining,
            finalizeHistory = normalizeFinalizeHistory(dto.finalizeHistory),
            outcome = dto.outcome.orEmpty(),
            actionTaken = dto.actionTaken.orEmpty(),
            duplicate = dto.duplicate,
            finalized = dto.finalized,
            uncertainOutcome = dto.uncertainOutcome,
            confirmationBasis = dto.confirmationBasis
        )
    }

    private fun normalizeDecision(dto: OperatorDecisionResultDto?): OperatorDecisionResultDto {
        requireNotNull(dto) { "Empty operator decision payload." }
        val state = normalizeState(dto.state)
        return OperatorDecisionResultDto(
            state = state,
            duplicate = dto.duplicate,
            executed = dto.executed,
            awaitingSecondApproval = dto.awaitingSecondApproval,
            realMoneyTransferred = false,
            confirmationBasis = dto.confirmationBasis
        )
    }

    private fun <T> parseError(httpCode: Int, raw: String, method: String): OperatorResult<T> {
        val root = runCatching { gson.fromJson(raw, JsonObject::class.java) }.getOrNull()
        val err = runCatching { root?.getAsJsonObject("error") }.getOrNull()
        val code = err?.stringOrNull("code")
        val rawMessage = err?.stringOrNull("message")
        val details = runCatching { err?.getAsJsonObject("details") }.getOrNull()
        val reasonCode = details?.stringOrNull("reasonCode")?.let(::scrubNubans)
        val state = runCatching { details?.getAsJsonObject("state") }.getOrNull()?.let { node ->
            runCatching { normalizeState(gson.fromJson(node, OperatorApprovalStateDto::class.java)) }.getOrNull()
        }
        val message = when (code) {
            "OPERATOR_UNAUTHENTICATED", "OPERATOR_TIMESTAMP_EXPIRED" ->
                "Operator request authentication failed. Check the operator ID, signing key, " +
                    "and device clock, then retry with a fresh request."
            "OPERATOR_FORBIDDEN" ->
                "This operator identity is not authorized to approve sandbox payouts."
            "HTTPS_REQUIRED" ->
                "Operator approval requires HTTPS."
            "OPERATOR_REPLAY_REJECTED" ->
                "Duplicate signed request rejected. Retry with a fresh signature."
            "OPERATOR_APPROVAL_DISABLED", "PAYOUTS_DISABLED" ->
                "Sandbox payout approval is currently disabled by the server kill switch. " +
                    "Wallet holds remain untouched."
            else -> rawMessage?.takeIf { it.isNotBlank() }?.let(::scrubNubans)
                ?: "Operator request failed (HTTP $httpCode)."
        }
        val unavailable = httpCode == 503 || httpCode == 429
        return OperatorResult.Failure(
            message = message,
            code = code,
            httpCode = httpCode,
            reasonCode = reasonCode,
            operatorUnauthorized = httpCode == 401,
            operatorForbidden = httpCode == 403,
            unavailable = unavailable,
            // 5xx / unreadable 5xx on POST may have committed finalize server-side;
            // 422 / 409 carry an authoritative post-verify `state` from the server.
            uncertainOutcome = method.equals("POST", ignoreCase = true) && httpCode >= 500 && !unavailable,
            state = state
        )
    }

    companion object {
        private val OTP_REGEX = Regex("^[0-9]{4,8}$")
        private val APPROVAL_KEY_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._:-]{7,127}$")
        private val REASON_CODE_REGEX = Regex("^[A-Z][A-Z0-9_]{1,63}$")

        private fun JsonObject.stringOrNull(key: String): String? =
            get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                ?.asString?.trim()?.takeIf { it.isNotEmpty() }

        private fun encodePathSegment(value: String): String =
            java.net.URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

        private fun validatedBaseUrl(raw: String, allowLoopbackHttpForTests: Boolean): HttpUrl {
            val trimmed = raw.trim().let { if (it.endsWith("/")) it else "$it/" }
            val parsed = trimmed.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Invalid operator base URL.")
            val loopback = isLoopbackHost(parsed.host)
            require(parsed.isHttps || (allowLoopbackHttpForTests && loopback)) {
                "Operator approval base URL must use HTTPS."
            }
            require(
                parsed.encodedPath == "/" &&
                    parsed.query == null &&
                    parsed.fragment == null &&
                    parsed.username.isEmpty() &&
                    parsed.password.isEmpty()
            ) {
                "Operator approval base URL must be the bare service origin without path, query, or credentials."
            }
            return parsed
        }

        /**
         * FRESH builder — deliberately does NOT accept or copy a customer OkHttpClient,
         * so customer interceptors/authenticators can never leak into operator calls.
         */
        private fun buildIsolatedClient(
            signer: OperatorApprovalSigner,
            debugLogging: Boolean,
            logger: HttpLoggingInterceptor.Logger,
            connectTimeoutMs: Long,
            readTimeoutMs: Long
        ): OkHttpClient {
            val builder = OkHttpClient.Builder()
                .connectTimeout(connectTimeoutMs.coerceIn(1_000L, 30_000L), TimeUnit.MILLISECONDS)
                .readTimeout(readTimeoutMs.coerceIn(1_000L, 35_000L), TimeUnit.MILLISECONDS)
                .writeTimeout(10_000L, TimeUnit.MILLISECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .addInterceptor(OperatorSigningInterceptor(signer))
            if (debugLogging) {
                builder.addInterceptor(
                    HttpLoggingInterceptor(logger).apply {
                        // BASIC only: NEVER log bodies (approve body contains the OTP).
                        level = HttpLoggingInterceptor.Level.BASIC
                        OPERATOR_SENSITIVE_HEADERS.forEach(::redactHeader)
                    }
                )
            }
            return builder.build()
        }
    }
}

/**
 * Reads the exact outbound body bytes once, signs them, strips any `Authorization`
 * header, and attaches the four operator HMAC headers.
 */
private val OPERATOR_WITHDRAWAL_REF_REGEX = Regex("^wdr_[0-9a-f]{32}$")

private fun String?.nonBlankOr(fallback: String): String =
    this?.trim()?.takeIf { it.isNotEmpty() } ?: fallback

private fun normalizeFinalizeHistory(
    history: List<FinalizeAuditEntryDto?>?
): List<FinalizeAuditEntryDto> = history.orEmpty().filterNotNull().map { entry ->
    FinalizeAuditEntryDto(
        approvalRequestId = entry.approvalRequestId,
        operatorId = entry.operatorId,
        status = entry.status.orEmpty(),
        reasonCode = entry.reasonCode?.let(::scrubNubans),
        finalizeAttempt = entry.finalizeAttempt,
        createdAt = entry.createdAt.orEmpty()
    )
}

@Suppress("UNCHECKED_CAST")
internal fun decodeOperatorQueue(raw: String): OperatorQueueResponse {
    val parsed = createOperatorGson().fromJson(raw, OperatorQueueResponse::class.java)
        ?: throw IOException("Empty operator queue payload.")
    val items = (parsed.items as? List<OperatorQueueItemDto?>).orEmpty()
        .filterNotNull()
        .map { item ->
            OperatorQueueItemDto(
                reference = item.reference.orEmpty().trim(),
                amountKobo = normalizeKoboString(item.amountKobo),
                currency = item.currency.nonBlankOr("NGN"),
                mode = item.mode.nonBlankOr("sandbox"),
                realMoneyTransferred = false,
                beneficiary = item.beneficiary?.let { b ->
                    OperatorBeneficiaryDto(
                        bankCode = b.bankCode.orEmpty(),
                        bankName = b.bankName.orEmpty(),
                        accountNumberMasked = scrubNubans(b.accountNumberMasked.orEmpty())
                            .ifEmpty { "******" },
                        accountName = b.accountName.orEmpty()
                    )
                },
                transferCode = item.transferCode,
                attemptState = item.attemptState.nonBlankOr("AWAITING_APPROVAL"),
                verifiedStatus = item.verifiedStatus,
                independentlyVerified = item.independentlyVerified,
                holdRetained = item.holdRetained,
                initiatedAt = item.initiatedAt,
                lastCheckedAt = item.lastCheckedAt,
                finalizeAttemptsUsed = item.finalizeAttemptsUsed.coerceAtLeast(0),
                maxFinalizeAttempts = item.maxFinalizeAttempts.coerceAtLeast(1),
                attemptsRemaining = item.attemptsRemaining.coerceAtLeast(0),
                readyForOtp = item.readyForOtp,
                stage = item.stage?.trim()?.takeIf { it.isNotEmpty() },
                attentionReason = item.attentionReason?.let(::scrubNubans),
                providerAuthorization = item.providerAuthorization,
                riskLevel = item.riskLevel,
                riskCodes = item.riskCodes.orEmpty().map { it.trim() }.filter { it.isNotEmpty() },
                requiredApprovals = item.requiredApprovals.coerceAtLeast(1),
                validApprovalCount = item.validApprovalCount.coerceAtLeast(0),
                canApprove = item.canApprove
            )
        }
        .filter { OPERATOR_WITHDRAWAL_REF_REGEX.matches(it.reference) }
    return OperatorQueueResponse(
        mode = parsed.mode.nonBlankOr("sandbox"),
        realMoneyTransferred = false,
        count = items.size,
        items = items
    )
}

private fun isLoopbackHost(host: String): Boolean =
    host == "127.0.0.1" || host == "localhost" || host == "::1"

internal class OperatorSigningInterceptor(
    private val signer: OperatorApprovalSigner
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (!original.url.isHttps && !isLoopbackHost(original.url.host)) {
            throw IOException("Operator requests require HTTPS.")
        }
        val bodyBytes = original.body?.let { body ->
            val buffer = Buffer()
            body.writeTo(buffer)
            buffer.readByteArray()
        } ?: ByteArray(0)
        try {
            val pathWithQuery = original.url.encodedPath +
                (original.url.encodedQuery?.let { "?$it" } ?: "")
            val signed = signer.sign(original.method, pathWithQuery, bodyBytes)
            val builder = original.newBuilder()
                .removeHeader("Authorization")
            signed.headers.forEach { (name, value) -> builder.header(name, value) }
            return chain.proceed(builder.build())
        } finally {
            // Best-effort scrub of the temporary plaintext copy (approve body holds the OTP).
            bodyBytes.fill(0)
        }
    }
}

private suspend fun OkHttpClient.await(request: Request): Response =
    suspendCancellableCoroutine { continuation ->
        val call = newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isCancelled) return
                continuation.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(Result.success(response))
            }
        })
    }
