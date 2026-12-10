package com.kobopay.app.ui.deposits

import com.kobopay.app.data.deposits.CreateDepositRequest
import com.kobopay.app.data.deposits.CreatedDeposit
import com.kobopay.app.data.deposits.DepositCheckoutStart
import com.kobopay.app.data.deposits.DepositDto
import com.kobopay.app.data.deposits.DepositResult
import com.kobopay.app.data.deposits.PaymentInitiationDto
import com.kobopay.app.data.wallet.formatNgn
import java.math.BigDecimal
import java.util.UUID

/**
 * Pure deposit-form logic: naira parsing, validation and state transitions.
 *
 * Kept free of Android and coroutine dependencies so it can be unit tested on
 * the JVM. Money is handled as integer kobo via BigDecimal string maths —
 * never as a Double.
 */
object DepositLimits {
    /** ₦1,000,000.00 in kobo — matches the backend ceiling. */
    const val MAX_KOBO = 100_000_000L
    const val MAX_NAIRA_LABEL = "₦1,000,000.00"
}

private val NAIRA_INPUT_REGEX = Regex("""^([0-9]{1,12})(?:\.([0-9]{1,2}))?$""")

const val DEPOSIT_AMOUNT_REQUIRED = "Enter an amount to deposit."
const val DEPOSIT_AMOUNT_MALFORMED = "Use digits only, with at most two decimal places."
const val DEPOSIT_AMOUNT_ZERO = "Amount must be greater than zero."
const val DEPOSIT_AMOUNT_TOO_LARGE = "Amount must not exceed ₦1,000,000.00."

const val PAYMENT_UNAVAILABLE_MESSAGE =
    "Payment initiation is not available yet. No payment provider is configured, " +
        "so nothing will be charged and your balance will not change."

/** Shown while the backend's payment availability has not been received yet. */
const val PAYMENT_CHECKING_MESSAGE =
    "Checking whether card checkout is switched on for this environment. " +
        "Nothing is charged while we check."

const val PAYMENT_AVAILABLE_MESSAGE =
    "Card checkout is available. Your balance changes only after KoboPay verifies the payment."

/**
 * Converts a naira string ("1500", "1500.5", "1500.50") to integer kobo.
 * Returns null for anything that is not a plain non-negative amount with at
 * most two decimal places.
 */
fun nairaInputToKobo(input: String): String? {
    val match = NAIRA_INPUT_REGEX.matchEntire(input.trim()) ?: return null
    val whole = match.groupValues[1]
    val fraction = match.groupValues[2].padEnd(2, '0')
    return runCatching {
        BigDecimal("$whole.$fraction").movePointRight(2).toBigIntegerExact().toString()
    }.getOrNull()
}

sealed interface DepositAmountValidation {
    data class Valid(val amountKobo: String, val display: String) : DepositAmountValidation
    data class Invalid(val message: String) : DepositAmountValidation
}

fun validateDepositAmount(input: String): DepositAmountValidation {
    if (input.isBlank()) return DepositAmountValidation.Invalid(DEPOSIT_AMOUNT_REQUIRED)
    val kobo = nairaInputToKobo(input)
        ?: return DepositAmountValidation.Invalid(DEPOSIT_AMOUNT_MALFORMED)
    val amount = kobo.toLongOrNull()
        ?: return DepositAmountValidation.Invalid(DEPOSIT_AMOUNT_TOO_LARGE)
    if (amount <= 0L) return DepositAmountValidation.Invalid(DEPOSIT_AMOUNT_ZERO)
    if (amount > DepositLimits.MAX_KOBO) return DepositAmountValidation.Invalid(DEPOSIT_AMOUNT_TOO_LARGE)
    return DepositAmountValidation.Valid(kobo, formatNgn(kobo))
}

/** Idempotency keys are generated once per submission attempt. */
fun newDepositIdempotencyKey(uuid: () -> String = { UUID.randomUUID().toString() }): String =
    "dep-${uuid()}"

// ---------------------------------------------------------------------------
// Idempotency attempt retention (uncertain outcomes)
// ---------------------------------------------------------------------------

/**
 * An in-flight create attempt. [idempotencyKey] MUST be reused on any retry
 * of the same amount until the outcome is known to be definitive — minting a
 * fresh key after a lost response can create a duplicate deposit intent.
 */
data class PendingDepositAttempt(
    val amountKobo: String,
    val idempotencyKey: String
)

/**
 * Reuses the prior attempt's key when the amount is unchanged; mints a new
 * key only when no attempt is in flight or the amount changed.
 */
fun resolveDepositAttempt(
    prior: PendingDepositAttempt?,
    amountKobo: String,
    generateKey: () -> String = { newDepositIdempotencyKey() }
): PendingDepositAttempt =
    if (prior != null && prior.amountKobo == amountKobo) prior
    else PendingDepositAttempt(amountKobo, generateKey())

/** Keeps the attempt only while the outcome may be unknown (network / 5xx). */
fun nextDepositAttemptAfterResult(
    attempt: PendingDepositAttempt,
    result: DepositResult<*>
): PendingDepositAttempt? = when (result) {
    is DepositResult.Success -> null
    is DepositResult.Failure -> if (result.uncertainOutcome) attempt else null
}

/** Human label for a backend deposit status. Unknown values are shown as-is. */
fun depositStatusLabel(status: String, isExpired: Boolean = false): String {
    if (isExpired && (status == "PENDING" || status == "AWAITING_PROVIDER")) return "Expired"
    return when (status.uppercase()) {
        "PENDING" -> "Pending"
        "AWAITING_PROVIDER" -> "Awaiting provider"
        "VERIFIED" -> "Verified"
        "POSTED" -> "Posted"
        "FAILED" -> "Failed"
        "EXPIRED" -> "Expired"
        "CANCELLED" -> "Cancelled"
        "RECONCILIATION_REQUIRED" -> "Reconciliation required"
        else -> status.replace('_', ' ')
            .lowercase()
            .replaceFirstChar { it.titlecase() }
    }
}

/** One-line explanation of what a status means for the customer right now. */
fun depositStatusDetail(status: String, isExpired: Boolean = false): String {
    if (isExpired && (status == "PENDING" || status == "AWAITING_PROVIDER")) {
        return "This intent expired before any payment could be made. Nothing was charged."
    }
    return when (status.uppercase()) {
        "PENDING", "AWAITING_PROVIDER" ->
            "Waiting for a payment provider. Nothing has been charged."
        "VERIFIED" -> "Payment details were verified. Your balance updates only after it is posted."
        "POSTED" -> "Credited to your wallet."
        "EXPIRED" -> "This intent expired. Nothing was charged."
        "CANCELLED" -> "This intent was cancelled. Nothing was charged."
        "FAILED" -> "This intent did not complete. Nothing was charged."
        "RECONCILIATION_REQUIRED" -> "KoboPay is checking this intent before anything changes."
        else -> "Status reported by KoboPay."
    }
}

enum class DepositErrorKind { SESSION_EXPIRED, NETWORK, VALIDATION, CONFLICT, DISABLED, SERVER }

/**
 * What the *backend* says about payment availability.
 *
 * [known] separates "the server told us payments are off" from "we have not
 * heard from the server yet". Reporting the second case as the first is what
 * makes the app claim "no payment provider is configured" while a configured
 * server is still answering — the state must stay [known] = false until a
 * response actually arrives.
 */
data class PaymentInitiationNotice(
    val available: Boolean,
    val reason: String?,
    val message: String,
    val known: Boolean = true
) {
    val title: String
        get() = when {
            !known -> "Payments: checking"
            available -> "Paystack sandbox ready"
            else -> "Payments are not live yet"
        }

    /** Body text, with the backend's machine reason surfaced for support. */
    val body: String
        get() = when {
            !known -> PAYMENT_CHECKING_MESSAGE
            available -> message
            reason.isNullOrBlank() -> message
            else -> "$message ($reason)"
        }

    companion object {
        /** Fail-safe default used before any server response arrives. */
        fun unknown(): PaymentInitiationNotice = PaymentInitiationNotice(
            available = false,
            reason = null,
            message = PAYMENT_CHECKING_MESSAGE,
            known = false
        )

        /** Explicitly disabled: only used when the backend said so. */
        fun unavailable(reason: String? = "NO_PROVIDER_CONFIGURED"): PaymentInitiationNotice =
            PaymentInitiationNotice(
                available = false,
                reason = reason,
                message = PAYMENT_UNAVAILABLE_MESSAGE,
                known = true
            )

        /**
         * Maps the backend payload. A missing payload stays [known] = false: the
         * app must not invent a reason the server never reported.
         */
        fun from(dto: PaymentInitiationDto?): PaymentInitiationNotice {
            if (dto == null) return unknown()
            val message = dto.message?.takeIf { it.isNotBlank() }
                ?: if (dto.available) PAYMENT_AVAILABLE_MESSAGE else PAYMENT_UNAVAILABLE_MESSAGE
            return PaymentInitiationNotice(
                available = dto.available,
                reason = dto.reason,
                message = message,
                known = true
            )
        }
    }
}

/**
 * What the payment banner should say.
 *
 * "Checking…" only belongs on screen while a request is genuinely in flight.
 * If the availability read failed because the server cannot serve deposits
 * (503), the banner says so instead of spinning forever — that was the
 * "Checking whether Paystack checkout is switched on…" state that never ended.
 */
fun depositPaymentBanner(state: DepositUiState): PaymentBanner = when {
    state.paymentNotice.known ->
        PaymentBanner(state.paymentNotice.title, state.paymentNotice.body)
    state.historyErrorKind == DepositErrorKind.DISABLED ->
        PaymentBanner(
            title = "Deposits are unavailable",
            body = state.historyError
                ?: "KoboPay could not confirm payment availability on this environment."
        )
    state.isHistoryLoading ->
        PaymentBanner(PaymentInitiationNotice.unknown().title, PaymentInitiationNotice.unknown().body)
    else ->
        PaymentBanner(PaymentInitiationNotice.unknown().title, PaymentInitiationNotice.unknown().body)
}

data class PaymentBanner(val title: String, val body: String)

/** Display projection of a deposit intent returned by the backend. */
data class DepositReceipt(
    val reference: String,
    val amountLabel: String,
    val statusLabel: String,
    val statusDetail: String,
    val createdLabel: String,
    val isDuplicate: Boolean = false
) {
    companion object {
        /**
         * Builds a receipt from a deposit payload. Tolerant of missing fields on
         * purpose: a payload without `createdAt` (a partial summary, or a future
         * shape) must degrade to a placeholder label instead of throwing a
         * NullPointerException from a non-null constructor parameter.
         */
        fun from(dto: DepositDto, duplicate: Boolean = false): DepositReceipt {
            val status = dto.status.orEmpty()
            return DepositReceipt(
                reference = dto.reference.orEmpty(),
                amountLabel = runCatching { formatNgn(dto.amountKobo) }.getOrDefault(""),
                statusLabel = if (status.isBlank()) "" else depositStatusLabel(status, dto.isExpired),
                statusDetail = if (status.isBlank()) "" else depositStatusDetail(status, dto.isExpired),
                createdLabel = createdLabel(dto.createdAt),
                isDuplicate = duplicate
            )
        }

        /** "" when the payload has no timestamp; never throws on a null value. */
        private fun createdLabel(raw: String?): String {
            val value = raw?.takeIf { it.isNotBlank() } ?: return ""
            return runCatching {
                java.time.OffsetDateTime.parse(value).toInstant()
                    .atZone(java.time.ZoneId.systemDefault())
                    .format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm"))
            }.getOrDefault(value)
        }
    }
}

/** A Paystack sandbox checkout, exactly as the backend returned it. */
data class DepositCheckout(
    val provider: String,
    val mode: String,
    val reference: String,
    val authorizationUrl: String
)

/**
 * Only Paystack's own HTTPS checkout hosts are opened. Anything else (http,
 * other hosts, credential-carrying URLs) is refused before an Intent is built.
 */
fun isTrustedCheckoutUrl(raw: String): Boolean = runCatching {
    val uri = java.net.URI(raw.trim())
    val scheme = uri.scheme?.lowercase()
    val host = uri.host?.lowercase() ?: return false
    val trustedHost = host == "paystack.com" || host.endsWith(".paystack.com")
    scheme == "https" && trustedHost && uri.userInfo == null && uri.port in setOf(-1, 443)
}.getOrDefault(false)

data class DepositUiState(
    val amountInput: String = "",
    val amountError: String? = null,
    val isSubmitting: Boolean = false,
    val receipt: DepositReceipt? = null,
    val submitError: String? = null,
    val submitErrorKind: DepositErrorKind? = null,
    val history: List<DepositReceipt> = emptyList(),
    val isHistoryLoading: Boolean = false,
    val historyError: String? = null,
    val historyErrorKind: DepositErrorKind? = null,
    val paymentNotice: PaymentInitiationNotice = PaymentInitiationNotice.unknown(),
    val isStartingCheckout: Boolean = false,
    val checkout: DepositCheckout? = null,
    val checkoutError: String? = null,
    /** True while the customer is at Paystack; returning triggers verification. */
    val awaitingCheckoutReturn: Boolean = false,
    val isVerifying: Boolean = false,
    val verificationError: String? = null,
    val verificationMessage: String? = null,
    /** True while a create attempt survived an uncertain outcome and its key will be reused on retry. */
    val hasRetainedAttempt: Boolean = false
) {
    val sessionExpired: Boolean get() = submitErrorKind == DepositErrorKind.SESSION_EXPIRED

    val canSubmit: Boolean get() = !isSubmitting && amountInput.isNotBlank()

    /** Success is only ever claimed when the backend returned an intent. */
    val hasIntent: Boolean get() = receipt != null

    /**
     * Checkout is offered only when the backend reports a configured provider
     * and the intent on screen is still payable.
     */
    val canStartCheckout: Boolean
        get() = paymentNotice.available && !isStartingCheckout && !awaitingCheckoutReturn &&
            receipt != null &&
            (receipt.statusLabel == "Pending" || receipt.statusLabel == "Awaiting provider")

    /** Status text always comes from the server-reported status. */
    val isPaid: Boolean get() = receipt?.statusLabel == "Posted"
}

fun DepositUiState.beginCheckout(): DepositUiState = copy(
    isStartingCheckout = true,
    checkoutError = null,
    verificationError = null,
    verificationMessage = null
)

fun DepositUiState.applyCheckout(checkout: DepositCheckout?): DepositUiState =
    applyCheckout(
        DepositCheckoutStart(
            checkout = checkout?.let {
                com.kobopay.app.data.deposits.DepositCheckoutDto(
                    provider = it.provider,
                    mode = it.mode,
                    reference = it.reference,
                    authorizationUrl = it.authorizationUrl
                )
            },
            alreadyPaid = false,
            resumed = false,
            deposit = null
        )
    )

/**
 * Applies the backend's checkout answer.
 *
 * The three outcomes are deliberately distinct, because they need different
 * next actions from the customer:
 *  - a trusted link: open it, and wait for server verification;
 *  - no link at all: nothing was charged, retrying is safe;
 *  - an untrusted link: never opened.
 *
 * Nothing here is a payment, and nothing here can mark a deposit paid: the
 * receipt only mirrors the server's own deposit status.
 */
fun DepositUiState.applyCheckout(start: DepositCheckoutStart): DepositUiState {
    val dto = start.checkout
    val url = dto?.authorizationUrl?.trim().orEmpty()
    val trusted = dto != null && url.isNotEmpty() && isTrustedCheckoutUrl(url)
    val checkout = if (trusted && dto != null) {
        DepositCheckout(
            provider = dto.provider,
            mode = dto.mode,
            reference = dto.reference,
            authorizationUrl = url
        )
    } else {
        null
    }
    val error = when {
        trusted -> null
        start.alreadyPaid -> null
        url.isEmpty() -> MISSING_CHECKOUT_URL
        else -> UNSAFE_CHECKOUT_URL
    }
    return copy(
        isStartingCheckout = false,
        checkout = checkout,
        // Only a checkout we can open puts us in "waiting for the customer".
        awaitingCheckoutReturn = trusted,
        checkoutError = error,
        verificationMessage = when {
            start.alreadyPaid -> DEPOSIT_ALREADY_PAID_MESSAGE
            else -> verificationMessage
        },
        // The checkout payload is a summary without timestamps, so it is never
        // turned into a receipt. Only the server-reported status is applied to
        // the receipt already on screen (and "Posted" still has to come from the
        // server, never from the client).
        receipt = receipt?.let { existing ->
            val serverStatus = start.deposit?.status?.takeIf { it.isNotBlank() }
            when {
                serverStatus != null -> existing.copy(
                    statusLabel = depositStatusLabel(serverStatus, false),
                    statusDetail = depositStatusDetail(serverStatus, false)
                )
                trusted -> existing.copy(
                    statusLabel = "Awaiting provider",
                    statusDetail = depositStatusDetail("AWAITING_PROVIDER")
                )
                else -> existing
            }
        }
    )
}

/**
 * The checkout URL that should be opened automatically right now, or null.
 * Opening is attempted once per URL so recomposition or rotation cannot spawn a
 * second browser tab; the manual "Reopen" button still works afterwards.
 */
fun DepositUiState.checkoutToLaunch(alreadyOpenedUrl: String?): String? {
    val url = checkout?.authorizationUrl ?: return null
    if (url == alreadyOpenedUrl) return null
    return url.takeIf { isTrustedCheckoutUrl(it) }
}

fun DepositUiState.applyCheckoutFailure(message: String): DepositUiState = copy(
    isStartingCheckout = false,
    checkoutError = message
)

/**
 * The device could not hand the (trusted) checkout URL to a browser. The link is
 * kept so the customer can reopen it deliberately; nothing was charged.
 */
fun DepositUiState.applyCheckoutLaunchFailure(): DepositUiState = copy(
    isStartingCheckout = false,
    awaitingCheckoutReturn = false,
    checkoutError = CHECKOUT_LAUNCH_FAILED
)

fun DepositUiState.beginVerification(): DepositUiState = copy(
    isVerifying = true,
    awaitingCheckoutReturn = false,
    verificationError = null,
    verificationMessage = null
)

/** Applies the server's answer after checkout. Only the server can say "paid". */
fun DepositUiState.applyVerification(verification: DepositVerificationResult): DepositUiState {
    val receipt = DepositReceipt.from(verification.deposit)
    return copy(
        isVerifying = false,
        verificationError = null,
        verificationMessage = verificationMessageFor(verification),
        receipt = receipt,
        checkout = null,
        awaitingCheckoutReturn = false,
        paymentNotice = verification.paymentNotice,
        history = (listOf(receipt) + history.filterNot { it.reference == receipt.reference })
            .take(HISTORY_LIMIT)
    )
}

fun DepositUiState.applyVerificationFailure(message: String): DepositUiState = copy(
    isVerifying = false,
    verificationError = message
)

/** Neutral, non-committal wording used until Paystack verification completes. */
const val CHECKOUT_RETURN_MESSAGE =
    "Welcome back. KoboPay is checking with Paystack — returning from checkout is not a payment confirmation."

const val UNSAFE_CHECKOUT_URL = "KoboPay refused to open an untrusted checkout link."

const val MISSING_CHECKOUT_URL =
    "KoboPay did not receive a Paystack checkout link. Nothing was charged — tap " +
        "\"Pay with Paystack\" to try again."

const val CHECKOUT_LAUNCH_FAILED =
    "KoboPay could not open a browser for the Paystack checkout. Nothing was charged — " +
        "tap \"Reopen Paystack checkout\" to try again."

const val DEPOSIT_ALREADY_PAID_MESSAGE =
    "This deposit is already recorded as paid. Nothing more is owed."

const val CHECKOUT_RESPONSE_UNREADABLE =
    "KoboPay could not read the checkout response. Nothing was charged — tap " +
        "\"Pay with Paystack\" to try again."

/**
 * Hands a validated checkout URL to the platform opener.
 *
 * Returns false — never throws — when the URL is untrusted or when opening fails
 * for any reason: no browser, no activity for the intent, a SecurityException,
 * an intent the platform refuses. A checkout must not be able to take the app
 * down.
 */
fun attemptCheckoutLaunch(url: String, opener: (String) -> Unit): Boolean {
    if (!isTrustedCheckoutUrl(url)) return false
    return try {
        opener(url)
        true
    } catch (error: Throwable) {
        false
    }
}

data class DepositVerificationResult(
    val deposit: DepositDto,
    val credited: Boolean,
    val paymentNotice: PaymentInitiationNotice,
    /** The backend's settlement verdict. Null only from an older backend. */
    val verification: String? = null,
    /** Verbatim Paystack status ("success", "ongoing"...). */
    val providerStatus: String? = null,
    /** Machine-readable refusal code from the backend. */
    val reason: String? = null
)

/**
 * Turns a machine-readable refusal code into something a customer can act on.
 * The codes are the backend's own reconciliation vocabulary.
 */
fun verificationReasonLabel(reason: String?): String? = when (reason) {
    null -> null
    "AMOUNT_MISMATCH" -> "the amount Paystack charged does not match this deposit"
    "CURRENCY_MISMATCH" -> "the payment was not in NGN"
    "CUSTOMER_MISMATCH" -> "the payment was made with a different customer e-mail"
    "PROVIDER_REFERENCE_MISMATCH" -> "the reference Paystack returned is not this deposit"
    "LIVE_TRANSACTION_REJECTED" -> "the charge came from Paystack live mode, not sandbox"
    "UNEXPECTED_PROVIDER_REFERENCE" -> "the notification references a different checkout"
    "PROVIDER_ERROR" -> "Paystack rejected the verification request"
    "INTENT_VERIFICATION_MISMATCH" -> "the confirmed payment did not match the deposit on record"
    "POSTING_FAILED" -> "crediting your wallet has not completed yet"
    "PROVIDER_NOT_SETTLED_YET" -> "Paystack has not received the payment yet"
    "PROVIDER_REPORTED_NOT_SUCCESSFUL" -> "Paystack has no completed charge for this reference"
    else -> reason.replace('_', ' ').lowercase()
}

/**
 * What the customer is told after the backend re-checked with Paystack.
 *
 * The verdict comes from the server; the device still decides nothing. Every
 * branch names the actual state so "successful on Paystack, uncredited here"
 * is explainable instead of a dead end.
 */
fun verificationMessageFor(result: DepositVerificationResult): String {
    val receipt = DepositReceipt.from(result.deposit)
    val reason = verificationReasonLabel(result.reason)
    val providerStatus = result.providerStatus?.takeIf { it.isNotBlank() }
    return when {
        result.credited ->
            "Payment verified by Paystack. ${receipt.amountLabel} was credited to your wallet."
        result.verification == "ALREADY_POSTED" || receipt.statusLabel == "Posted" ->
            "This deposit was already credited to your wallet."
        result.verification == "AWAITING_CONFIRMATION" ->
            "Paystack has this payment but has not settled it yet" +
                (providerStatus?.let { " (status: $it)" } ?: "") +
                ". KoboPay keeps checking and credits your wallet as soon as it confirms."
        result.verification == "VERIFIED" ->
            "Paystack confirmed this payment. Crediting your wallet is still in progress and " +
                "will be retried automatically — nothing is owed from you."
        result.verification == "RECONCILIATION_REQUIRED" ->
            "Paystack confirmed a payment that KoboPay could not match to this deposit yet" +
                (reason?.let { " ($it)" } ?: "") +
                ". Nothing was credited; it needs a manual review before it can be."
        result.verification == "NOT_SUCCESSFUL" ->
            "Paystack reports no completed charge for this deposit" +
                (providerStatus?.let { " (status: $it)" } ?: "") +
                ". Nothing was credited."
        receipt.statusLabel == "Pending" || receipt.statusLabel == "Awaiting provider" ->
            "Paystack has not confirmed this payment yet. Nothing has been credited."
        else -> "Paystack did not confirm this payment. Nothing was credited."
    }
}

/** Compatibility wrapper for callers that only have a receipt and a credit flag. */
fun verificationMessageFor(receipt: DepositReceipt, credited: Boolean): String = when {
    credited -> "Payment verified by Paystack. ${receipt.amountLabel} was credited to your wallet."
    receipt.statusLabel == "Posted" -> "This deposit was already credited to your wallet."
    receipt.statusLabel == "Pending" || receipt.statusLabel == "Awaiting provider" ->
        "Paystack has not confirmed this payment yet. Nothing has been credited."
    else -> "Paystack did not confirm this payment. Nothing was credited."
}

sealed interface DepositSubmission {
    /** The form is valid: [request] may be sent and [state] reflects "submitting". */
    data class Ready(val request: CreateDepositRequest, val state: DepositUiState) : DepositSubmission

    /** The form is invalid: nothing is sent and [state] carries the field error. */
    data class Rejected(val state: DepositUiState) : DepositSubmission
}

/**
 * Validates the current input and, if valid, produces the authenticated create
 * request. The caller supplies [idempotencyKey]: pass the key from
 * [resolveDepositAttempt] so a retry after an uncertain outcome reuses the same
 * request instead of creating a duplicate intent. The backend also rejects a
 * reused key with a different amount.
 */
fun DepositUiState.beginSubmit(idempotencyKey: String = newDepositIdempotencyKey()): DepositSubmission =
    when (val validation = validateDepositAmount(amountInput)) {
        is DepositAmountValidation.Invalid -> DepositSubmission.Rejected(
            copy(amountError = validation.message, submitError = null, submitErrorKind = null)
        )
        is DepositAmountValidation.Valid -> DepositSubmission.Ready(
            request = CreateDepositRequest(
                amountKobo = validation.amountKobo,
                currency = "NGN",
                idempotencyKey = idempotencyKey
            ),
            state = copy(
                amountError = null,
                isSubmitting = true,
                submitError = null,
                submitErrorKind = null,
                receipt = null
            )
        )
    }

fun DepositUiState.applyCreated(created: CreatedDeposit): DepositUiState {
    val receipt = DepositReceipt.from(created.deposit, created.duplicate)
    return copy(
        isSubmitting = false,
        amountError = null,
        submitError = null,
        submitErrorKind = null,
        receipt = receipt,
        paymentNotice = PaymentInitiationNotice.from(created.paymentInitiation),
        hasRetainedAttempt = false,
        history = (listOf(receipt) + history.filterNot { it.reference == receipt.reference })
            .take(HISTORY_LIMIT)
    )
}

fun DepositUiState.applyFailure(
    message: String,
    kind: DepositErrorKind = DepositErrorKind.SERVER,
    hasRetainedAttempt: Boolean = false
): DepositUiState = copy(
    isSubmitting = false,
    submitError = message,
    submitErrorKind = kind,
    hasRetainedAttempt = hasRetainedAttempt
)

fun DepositUiState.applyHistory(
    deposits: List<DepositDto>,
    paymentInitiation: PaymentInitiationDto?
): DepositUiState = copy(
    isHistoryLoading = false,
    historyError = null,
    history = deposits.map { DepositReceipt.from(it) },
    historyErrorKind = null,
    paymentNotice = PaymentInitiationNotice.from(paymentInitiation)
)

fun DepositUiState.applyHistoryFailure(
    message: String,
    kind: DepositErrorKind = DepositErrorKind.SERVER
): DepositUiState =
    // A failed history call tells us nothing about payment availability, so the
    // notice must fall back to "unknown" instead of claiming a cause. The kind is
    // kept so the banner can say "unavailable" when the server itself refused.
    copy(
        isHistoryLoading = false,
        historyError = message,
        historyErrorKind = kind,
        paymentNotice = PaymentInitiationNotice.unknown()
    )

private const val HISTORY_LIMIT = 20
