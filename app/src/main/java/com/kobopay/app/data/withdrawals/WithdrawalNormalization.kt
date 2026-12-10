package com.kobopay.app.data.withdrawals

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.TypeAdapter
import com.google.gson.TypeAdapterFactory
import com.google.gson.reflect.TypeToken
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonWriter

/**
 * Gson allocates Kotlin data classes without no-arg constructors via
 * `sun.misc.Unsafe` / `ObjectConstructor`, completely bypassing Kotlin default
 * parameter values. An omitted or explicit-null JSON field therefore lands as
 * `null` on a non-null `String`/`List` property and `false`/`0` on primitives
 * whose Kotlin default is `true` (e.g. `BankDto.active`, `BeneficiaryDto.isActive`).
 *
 * [createWithdrawalGson] restores those defaults from the raw JSON tree and
 * normalizes every withdrawal DTO after reflective parsing. [normalizeWithdrawalPayload]
 * applies the same rules to values returned by Retrofit/fakes as defense in depth.
 */
fun createWithdrawalGson(): Gson = GsonBuilder()
    .registerTypeAdapterFactory(WithdrawalNormalizationAdapterFactory)
    .create()

private val NORMALIZED_TYPES: Set<Class<*>> = setOf(
    PayoutExecutionDto::class.java,
    BankDto::class.java,
    BankDirectoryResponse::class.java,
    AccountVerificationDto::class.java,
    ResolveAccountResponse::class.java,
    BeneficiaryDto::class.java,
    SaveBeneficiaryResponse::class.java,
    BeneficiaryListResponse::class.java,
    BeneficiaryDetailResponse::class.java,
    BeneficiaryMutationResponse::class.java,
    WithdrawalDestinationDto::class.java,
    WithdrawalDto::class.java,
    WithdrawalSummaryDto::class.java,
    PayoutBeneficiaryDto::class.java,
    PayoutAttemptDto::class.java,
    SandboxPayoutSummaryDto::class.java,
    WithdrawalMutationResponse::class.java,
    WithdrawalListResponse::class.java,
    WithdrawalAuditEventDto::class.java,
    WithdrawalDetailResponse::class.java,
    PayoutStatusResponse::class.java
)

internal object WithdrawalNormalizationAdapterFactory : TypeAdapterFactory {
    override fun <T : Any?> create(gson: Gson, type: TypeToken<T>): TypeAdapter<T>? {
        if (type.rawType !in NORMALIZED_TYPES) return null
        val delegate = gson.getDelegateAdapter(this, type)
        return object : TypeAdapter<T>() {
            override fun write(out: JsonWriter, value: T?) {
                delegate.write(out, value)
            }

            override fun read(`in`: JsonReader): T? {
                val element = gson.getAdapter(JsonElement::class.java).read(`in`) ?: return null
                if (element.isJsonNull) return null
                val parsed = delegate.fromJsonTree(element) ?: return null
                val obj = element as? JsonObject
                @Suppress("UNCHECKED_CAST")
                return (normalizeDto(parsed, obj) ?: parsed) as T
            }
        }
    }
}

private val KOBO_DECIMAL_REGEX = Regex("^[0-9]{1,19}$")

/** Canonical non-negative integer kobo string that always fits `Long`. */
fun normalizeKoboString(raw: String?): String {
    val trimmed = raw?.trim().orEmpty()
    if (!KOBO_DECIMAL_REGEX.matches(trimmed)) return "0"
    return trimmed.trimStart('0').ifEmpty { "0" }
}

private fun String?.nonBlankOr(fallback: String): String =
    this?.trim()?.takeIf { it.isNotEmpty() } ?: fallback

private fun maskedAccountOrFallback(raw: String?): String =
    scrubNubans(raw?.trim().orEmpty()).ifEmpty { "******" }

private fun JsonObject?.hasExplicitBoolean(field: String): Boolean {
    val value = this?.get(field) ?: return false
    return value.isJsonPrimitive && value.asJsonPrimitive.isBoolean
}

@Suppress("UNCHECKED_CAST")
private fun <T : Any> normalizeList(items: List<T?>?): List<T> =
    items?.mapNotNull { item -> item?.let { normalizeDto(it, null) as? T } } ?: emptyList()

@Suppress("UNCHECKED_CAST")
internal fun <T> normalizeWithdrawalPayload(value: T): T =
    if (value == null) value else (normalizeDto(value, null) as T)

private fun emptyWithdrawal(): WithdrawalDto = WithdrawalDto(
    reference = "",
    amountKobo = "0",
    status = "PENDING",
    destination = WithdrawalDestinationDto(bankCode = "", accountNumberMasked = "******", accountName = ""),
    createdAt = "",
    updatedAt = ""
)

private fun emptyBeneficiary(): BeneficiaryDto = BeneficiaryDto(
    id = "",
    bankCode = "",
    bankName = "",
    accountNumberMasked = "******",
    accountName = ""
)

private fun normalizeDto(value: Any?, json: JsonObject?): Any? = when (value) {
    is PayoutExecutionDto -> value

    is BankDto -> value.copy(
        code = value.code?.trim().orEmpty(),
        name = value.name?.trim().orEmpty(),
        currency = value.currency.nonBlankOr("NGN"),
        country = value.country.nonBlankOr("NG"),
        type = value.type.nonBlankOr("nuban"),
        active = if (json == null || json.hasExplicitBoolean("active")) value.active else true
    )

    is BankDirectoryResponse -> value.copy(
        banks = normalizeList(value.banks).filter { it.code.isNotEmpty() && it.name.isNotEmpty() },
        total = value.total.coerceAtLeast(0),
        currency = value.currency.nonBlankOr("NGN"),
        country = value.country.nonBlankOr("NG"),
        payoutExecution = value.payoutExecution?.let { normalizeDto(it, null) as PayoutExecutionDto }
    )

    is AccountVerificationDto -> value.copy(
        bankCode = value.bankCode?.trim().orEmpty(),
        bankName = value.bankName?.trim().orEmpty(),
        accountNumberMasked = maskedAccountOrFallback(value.accountNumberMasked),
        accountName = value.accountName?.trim().orEmpty()
    )

    is ResolveAccountResponse -> value.copy(
        verification = (normalizeDto(value.verification, null) as? AccountVerificationDto) ?: value.verification
    )

    is BeneficiaryDto -> value.copy(
        id = value.id?.trim().orEmpty(),
        bankCode = value.bankCode?.trim().orEmpty(),
        bankName = value.bankName?.trim().orEmpty(),
        accountNumberMasked = maskedAccountOrFallback(value.accountNumberMasked),
        accountName = value.accountName?.trim().orEmpty(),
        isActive = if (json == null || json.hasExplicitBoolean("isActive")) value.isActive else true
    )

    is SaveBeneficiaryResponse -> value.copy(
        beneficiary = (normalizeDto(value.beneficiary, null) as? BeneficiaryDto) ?: emptyBeneficiary()
    )

    is BeneficiaryListResponse -> value.copy(
        beneficiaries = normalizeList(value.beneficiaries).filter { it.id.isNotEmpty() },
        page = value.page.coerceAtLeast(1),
        limit = value.limit.coerceAtLeast(1),
        total = value.total.coerceAtLeast(0)
    )

    is BeneficiaryDetailResponse -> value.copy(
        beneficiary = (normalizeDto(value.beneficiary, null) as? BeneficiaryDto) ?: emptyBeneficiary()
    )

    is BeneficiaryMutationResponse -> value.copy(
        beneficiary = (normalizeDto(value.beneficiary, null) as? BeneficiaryDto) ?: emptyBeneficiary()
    )

    is WithdrawalDestinationDto -> value.copy(
        bankCode = value.bankCode?.trim().orEmpty(),
        accountNumberMasked = maskedAccountOrFallback(value.accountNumberMasked),
        accountName = value.accountName?.trim().orEmpty()
    )

    is WithdrawalDto -> value.copy(
        reference = value.reference?.trim().orEmpty(),
        amountKobo = normalizeKoboString(value.amountKobo),
        currency = value.currency.nonBlankOr("NGN"),
        status = value.status.nonBlankOr("PENDING"),
        destination = value.destination?.let { normalizeDto(it, null) as WithdrawalDestinationDto }
            ?: WithdrawalDestinationDto(bankCode = "", accountNumberMasked = "******", accountName = ""),
        createdAt = value.createdAt?.trim().orEmpty(),
        updatedAt = value.updatedAt?.trim().orEmpty()
    )

    is WithdrawalSummaryDto -> value.copy(
        currency = value.currency.nonBlankOr("NGN"),
        availableBalanceKobo = normalizeKoboString(value.availableBalanceKobo),
        reservedBalanceKobo = normalizeKoboString(value.reservedBalanceKobo),
        openWithdrawals = value.openWithdrawals.coerceAtLeast(0)
    )

    is PayoutBeneficiaryDto -> value.copy(
        bankCode = value.bankCode?.trim().orEmpty(),
        accountNumberMasked = maskedAccountOrFallback(value.accountNumberMasked),
        accountName = value.accountName?.trim().orEmpty()
    )

    is PayoutAttemptDto -> value.copy(
        attemptNo = value.attemptNo.coerceAtLeast(1),
        state = value.state.nonBlankOr("PENDING_PROVIDER")
    )

    is SandboxPayoutSummaryDto -> value.copy(
        enabled = if (json == null || json.hasExplicitBoolean("enabled")) value.enabled else true,
        mode = value.mode.nonBlankOr("sandbox"),
        provider = value.provider.nonBlankOr("paystack_test"),
        beneficiary = value.beneficiary?.let { normalizeDto(it, null) as PayoutBeneficiaryDto },
        latestAttempt = value.latestAttempt?.let { normalizeDto(it, null) as PayoutAttemptDto },
        attempts = normalizeList(value.attempts)
    )

    is WithdrawalMutationResponse -> value.copy(
        withdrawal = (normalizeDto(value.withdrawal, null) as? WithdrawalDto) ?: emptyWithdrawal(),
        summary = value.summary?.let { normalizeDto(it, null) as WithdrawalSummaryDto },
        payout = value.payout?.let { normalizeDto(it, null) as SandboxPayoutSummaryDto }
    )

    is WithdrawalListResponse -> value.copy(
        withdrawals = normalizeList(value.withdrawals).filter { it.reference.isNotEmpty() },
        page = value.page.coerceAtLeast(1),
        limit = value.limit.coerceAtLeast(1),
        total = value.total.coerceAtLeast(0),
        summary = value.summary?.let { normalizeDto(it, null) as WithdrawalSummaryDto }
    )

    is WithdrawalAuditEventDto -> value.copy(
        eventType = value.eventType?.trim().orEmpty(),
        toStatus = value.toStatus.nonBlankOr("PENDING"),
        actorType = value.actorType.nonBlankOr("SYSTEM"),
        createdAt = value.createdAt?.trim().orEmpty()
    )

    is WithdrawalDetailResponse -> value.copy(
        withdrawal = (normalizeDto(value.withdrawal, null) as? WithdrawalDto) ?: emptyWithdrawal(),
        payout = value.payout?.let { normalizeDto(it, null) as SandboxPayoutSummaryDto },
        auditTrail = normalizeList(value.auditTrail),
        summary = value.summary?.let { normalizeDto(it, null) as WithdrawalSummaryDto }
    )

    is PayoutStatusResponse -> value.copy(
        withdrawal = (normalizeDto(value.withdrawal, null) as? WithdrawalDto) ?: emptyWithdrawal(),
        payout = value.payout?.let { normalizeDto(it, null) as SandboxPayoutSummaryDto }
    )

    else -> value
}
