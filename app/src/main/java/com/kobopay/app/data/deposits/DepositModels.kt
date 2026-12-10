package com.kobopay.app.data.deposits

import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * Wire models for the Phase 5B deposit-intent API.
 *
 * Everything here is a *statement of intent*: the backend records a pending
 * deposit reference but no payment provider is configured, so nothing is
 * charged and the wallet balance is never touched by these calls.
 */

data class CreateDepositRequest(
    /** Integer kobo encoded as a decimal string to keep 64-bit precision. */
    val amountKobo: String,
    val currency: String = "NGN",
    val idempotencyKey: String
)

data class DepositDto(
    val reference: String,
    val amountKobo: String,
    val currency: String,
    val status: String,
    val isExpired: Boolean = false,
    val createdAt: String,
    val expiresAt: String,
    val verifiedAt: String? = null,
    val postedAt: String? = null,
    val ledgerTransactionId: String? = null
)

/** Backend-declared availability of real payment initiation. */
data class PaymentInitiationDto(
    val available: Boolean = false,
    val reason: String? = null,
    val message: String? = null
)

data class CreateDepositResponse(
    val deposit: DepositDto,
    val duplicate: Boolean = false,
    val paymentInitiation: PaymentInitiationDto? = null
)

data class DepositListResponse(
    val deposits: List<DepositDto> = emptyList(),
    val limit: Int? = null,
    val paymentInitiation: PaymentInitiationDto? = null
)

/** Paystack sandbox checkout returned by the backend (never built on device). */
data class DepositCheckoutDto(
    val provider: String,
    val mode: String,
    val reference: String,
    /** Nullable so a response without a link degrades to an error, not a crash. */
    val authorizationUrl: String? = null,
    /** Inline (popup) handle; the hosted URL is what KoboPay opens. */
    val accessCode: String? = null
)

/**
 * The deposit summary returned by the checkout endpoint.
 *
 * This payload is deliberately partial: it carries the reference, amount,
 * currency, status and provider reference, but **no timestamps**. Deserializing
 * it into the full [DepositDto] left `createdAt`/`expiresAt` null and crashed
 * the app while building a receipt. Every field is nullable here so a partial
 * summary can never become a null in a non-null Kotlin field.
 */
data class DepositSummaryDto(
    val reference: String? = null,
    val amountKobo: String? = null,
    val currency: String? = null,
    val status: String? = null,
    val providerReference: String? = null
)

data class DepositCheckoutResponse(
    val checkout: DepositCheckoutDto? = null,
    val alreadyPaid: Boolean = false,
    val resumed: Boolean = false,
    val deposit: DepositSummaryDto? = null,
    val paymentInitiation: PaymentInitiationDto? = null
)

/**
 * What the backend said when a checkout was requested: a link to open, the
 * server's own deposit row, and whether an existing checkout was re-issued.
 */
data class DepositCheckoutStart(
    val checkout: DepositCheckoutDto?,
    val alreadyPaid: Boolean,
    val resumed: Boolean,
    val deposit: DepositSummaryDto?
)

/**
 * What the backend's own check with Paystack concluded.
 *
 * [verification] is the settlement verdict (POSTED / ALREADY_POSTED / VERIFIED /
 * AWAITING_CONFIRMATION / RECONCILIATION_REQUIRED / NOT_SUCCESSFUL / ...) and
 * [reason] names the exact refusal (AMOUNT_MISMATCH, CUSTOMER_MISMATCH, ...).
 * [providerStatus] is verbatim what Paystack reported. They are carried so the
 * screen can say why nothing was credited instead of a blanket "not confirmed".
 */
data class DepositVerificationResponse(
    val deposit: DepositDto,
    val credited: Boolean = false,
    val providerStatus: String? = null,
    val verification: String? = null,
    val reason: String? = null,
    val paymentInitiation: PaymentInitiationDto? = null
)

data class DepositVerification(
    val deposit: DepositDto,
    val credited: Boolean,
    val providerStatus: String?,
    val verification: String?,
    val reason: String?,
    val paymentInitiation: PaymentInitiationDto?
)

/**
 * Payment evidence for one deposit (Phase 5E).
 *
 * Everything the backend already knows about a deposit, so a history item can
 * be opened and explained instead of showing a bare status word. Amounts stay
 * integer kobo strings; timestamps stay ISO-8601 server strings.
 */
data class DepositReconciliationDto(
    val at: String? = null,
    val source: String? = null,
    val status: String? = null,
    val discrepancyCode: String? = null,
    val discrepancyDetails: String? = null,
    val providerStatus: String? = null,
    val providerAmountKobo: String? = null,
    val expectedAmountKobo: String? = null,
    val providerCurrency: String? = null,
    val amountMatches: Boolean = false,
    /** provider - expected in kobo (negative for an underpayment). */
    val amountDifferenceKobo: String? = null,
    /** MATCH / UNDERPAYMENT / OVERPAYMENT / ROUNDING_1_KOBO / CHECKOUT_AMOUNT_DIFFERS / UNKNOWN. */
    val amountVerdict: String? = null,
    /** X0.01 or X100 when the amounts differ by exactly a unit conversion. */
    val unitFactor: String? = null,
    /** The amount Paystack recorded for the checkout, when it reports one. */
    val requestedAmountKobo: String? = null,
    /** One server-written sentence naming both amounts. */
    val amountExplanation: String? = null
)

data class DepositWebhookReceiptDto(
    val at: String? = null,
    val eventType: String? = null,
    val providerStatus: String? = null,
    val signatureVerified: Boolean = false,
    val processingStatus: String? = null,
    val lastErrorCode: String? = null,
    val attempts: Int = 0
)

data class DepositRecoveryDto(
    val action: String? = null,
    val allowed: Boolean = false,
    val reason: String? = null
)

data class DepositEvidenceDto(
    val reference: String? = null,
    val status: String? = null,
    val expiredByTime: Boolean = false,
    val terminal: Boolean = false,
    val amountKobo: String? = null,
    val currency: String? = null,
    val provider: String? = null,
    val providerReference: String? = null,
    val createdAt: String? = null,
    val expiresAt: String? = null,
    val verifiedAt: String? = null,
    val postedAt: String? = null,
    val ledgerTransactionId: String? = null,
    val reconciliation: List<DepositReconciliationDto> = emptyList(),
    val webhooks: List<DepositWebhookReceiptDto> = emptyList(),
    val webhooksReadable: Boolean = true,
    val successfulChargeEvidence: Boolean = false,
    val classification: String? = null,
    val recovery: DepositRecoveryDto? = null,
    val message: String? = null
)

data class DepositEvidenceResponse(
    val deposit: DepositDto? = null,
    val evidence: DepositEvidenceDto? = null,
    val paymentInitiation: PaymentInitiationDto? = null
)

data class DepositRecoverySettlementDto(
    val verification: String? = null,
    val credited: Boolean = false,
    val providerStatus: String? = null,
    val reason: String? = null
)

data class DepositRecoveryResponse(
    val deposit: DepositDto? = null,
    val evidence: DepositEvidenceDto? = null,
    val settlement: DepositRecoverySettlementDto? = null,
    val paymentInitiation: PaymentInitiationDto? = null
)

/** Normalised domain result: the screen never sees wire shapes. */
data class DepositEvidence(
    val deposit: DepositDto,
    val evidence: DepositEvidenceDto,
    val paymentInitiation: PaymentInitiationDto?
)

data class DepositRecoveryResult(
    val deposit: DepositDto,
    val evidence: DepositEvidenceDto,
    val settlement: DepositRecoverySettlementDto?,
    val paymentInitiation: PaymentInitiationDto?
)

interface DepositApi {
    @POST("v1/deposits")
    suspend fun create(@Body request: CreateDepositRequest): CreateDepositResponse

    @GET("v1/deposits")
    suspend fun list(@Query("limit") limit: Int = 20): DepositListResponse

    @POST("v1/deposits/{depositReference}/checkout")
    suspend fun startCheckout(@Path("depositReference") depositReference: String): DepositCheckoutResponse

    @POST("v1/deposits/{depositReference}/verify")
    suspend fun verify(@Path("depositReference") depositReference: String): DepositVerificationResponse

    /** Read-only payment evidence for one deposit (owner scoped). */
    @GET("v1/deposits/{depositReference}/evidence")
    suspend fun evidence(@Path("depositReference") depositReference: String): DepositEvidenceResponse

    /** Safe recovery: re-checks Paystack, never forces a mismatch through. */
    @POST("v1/deposits/{depositReference}/recover")
    suspend fun recover(@Path("depositReference") depositReference: String): DepositRecoveryResponse
}

sealed interface DepositResult<out T> {
    data class Success<T>(val value: T) : DepositResult<T>

    /**
     * [unauthorized] marks an expired or revoked session (HTTP 401).
     * [network] marks a transport failure: no connection, DNS, timeout.
     * [conflict] marks a reused idempotency key for a different amount (HTTP 409).
     * [disabled] marks deposits being switched off server-side (HTTP 503).
     * [uncertainOutcome] marks an outcome the device cannot distinguish from
     * "the deposit may have been created": a transport failure, an unreadable
     * response, or any HTTP 5xx. The same idempotency key MUST be reused on
     * retry so the backend can return the existing intent instead of creating
     * a duplicate. 4xx responses are definitive and clear it.
     * [code] is the backend's safe error code (e.g. DEPOSIT_STORAGE_NOT_READY),
     * carried so screens can explain the failure precisely.
     */
    data class Failure(
        val message: String,
        val unauthorized: Boolean = false,
        val network: Boolean = false,
        val conflict: Boolean = false,
        val disabled: Boolean = false,
        val code: String? = null,
        val uncertainOutcome: Boolean = false
    ) : DepositResult<Nothing>
}

/** Abstraction so the ViewModel can be exercised without the network. */
interface DepositDataSource {
    suspend fun createDeposit(request: CreateDepositRequest): DepositResult<CreatedDeposit>

    suspend fun depositHistory(limit: Int = 20): DepositResult<DepositHistory>

    /** Asks the backend to open a Paystack sandbox checkout for one intent. */
    suspend fun startCheckout(depositReference: String): DepositResult<DepositCheckoutStart>

    /** Asks the backend to re-verify with Paystack. Never asserts payment. */
    suspend fun verifyDeposit(depositReference: String): DepositResult<DepositVerification>

    /** Reads the recorded payment evidence for one deposit. */
    suspend fun depositEvidence(depositReference: String): DepositResult<DepositEvidence>

    /** Asks the backend to re-check one deposit through the safe recovery path. */
    suspend fun recoverDeposit(depositReference: String): DepositResult<DepositRecoveryResult>
}

data class CreatedDeposit(
    val deposit: DepositDto,
    val duplicate: Boolean,
    val paymentInitiation: PaymentInitiationDto?
)

data class DepositHistory(
    val deposits: List<DepositDto>,
    val paymentInitiation: PaymentInitiationDto?
)
