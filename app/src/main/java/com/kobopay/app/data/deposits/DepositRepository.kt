package com.kobopay.app.data.deposits

import com.google.gson.Gson
import com.kobopay.app.data.auth.ErrorEnvelope
import retrofit2.HttpException
import java.io.IOException

const val DEPOSIT_STORAGE_NOT_READY_CODE = "DEPOSIT_STORAGE_NOT_READY"

/**
 * Turns a backend error into text a customer can act on. Known safe codes get a
 * precise explanation; otherwise the server's own message is used, because it is
 * more accurate than anything the app could invent.
 */
fun depositFailureMessage(
    serverCode: String?,
    httpCode: Int,
    serverMessage: String?
): String = when (serverCode) {
    // The deployment's deposit tables are not migrated. Nothing was charged and
    // retrying cannot help until the environment is fixed.
    DEPOSIT_STORAGE_NOT_READY_CODE ->
        "Deposits are temporarily unavailable: KoboPay's database is not migrated " +
            "yet on this environment. Nothing was charged and your balance did not " +
            "change. ($DEPOSIT_STORAGE_NOT_READY_CODE)"
    "DEPOSITS_DISABLED" ->
        "Deposits are switched off on this environment. Nothing was charged."
    "RECONCILIATION_REVIEW_REQUIRED" ->
        serverMessage
            ?: "This payment needs a manual review before anything can be credited."
    "PAYSTACK_NOT_CONFIGURED" ->
        "Card payments are not configured on this environment. Nothing was charged."
    else -> serverMessage ?: when (httpCode) {
        409 -> "That deposit request was already used for a different amount."
        429 -> "Too many deposit requests. Please try again in a few minutes."
        else -> "Deposit request failed ($httpCode)."
    }
}

/**
 * Talks to the authenticated deposit-intent endpoints. It never invents a
 * balance, a receipt, or a "paid" state: every field shown to the customer is
 * whatever the backend returned.
 */
class DepositRepository(
    private val api: DepositApi,
    private val gson: Gson
) : DepositDataSource {

    override suspend fun createDeposit(request: CreateDepositRequest): DepositResult<CreatedDeposit> =
        call {
            val response = api.create(request)
            CreatedDeposit(
                deposit = response.deposit,
                duplicate = response.duplicate,
                paymentInitiation = response.paymentInitiation
            )
        }

    override suspend fun depositHistory(limit: Int): DepositResult<DepositHistory> = call {
        val response = api.list(limit)
        DepositHistory(response.deposits, response.paymentInitiation)
    }

    override suspend fun startCheckout(depositReference: String): DepositResult<DepositCheckoutStart> = call {
        val response = api.startCheckout(depositReference)
        DepositCheckoutStart(
            checkout = response.checkout,
            alreadyPaid = response.alreadyPaid,
            resumed = response.resumed,
            deposit = response.deposit
        )
    }

    override suspend fun verifyDeposit(depositReference: String): DepositResult<DepositVerification> = call {
        val response = api.verify(depositReference)
        DepositVerification(
            deposit = response.deposit,
            credited = response.credited,
            providerStatus = response.providerStatus,
            verification = response.verification,
            reason = response.reason,
            paymentInitiation = response.paymentInitiation
        )
    }

    override suspend fun depositEvidence(depositReference: String): DepositResult<DepositEvidence> =
        when (val response = call { api.evidence(depositReference) }) {
            is DepositResult.Failure -> response
            is DepositResult.Success -> {
                val deposit = response.value.deposit
                if (deposit == null) {
                    DepositResult.Failure(
                        "KoboPay could not read this deposit. Nothing was changed."
                    )
                } else {
                    DepositResult.Success(
                        DepositEvidence(
                            deposit = deposit,
                            evidence = response.value.evidence
                                ?: DepositEvidenceDto(reference = depositReference),
                            paymentInitiation = response.value.paymentInitiation
                        )
                    )
                }
            }
        }

    override suspend fun recoverDeposit(
        depositReference: String
    ): DepositResult<DepositRecoveryResult> =
        when (val response = call { api.recover(depositReference) }) {
            is DepositResult.Failure -> response
            is DepositResult.Success -> {
                val deposit = response.value.deposit
                if (deposit == null) {
                    DepositResult.Failure(
                        "KoboPay could not read this deposit. Nothing was changed."
                    )
                } else {
                    DepositResult.Success(
                        DepositRecoveryResult(
                            deposit = deposit,
                            evidence = response.value.evidence
                                ?: DepositEvidenceDto(reference = depositReference),
                            settlement = response.value.settlement,
                            paymentInitiation = response.value.paymentInitiation
                        )
                    )
                }
            }
        }

    private suspend fun <T> call(block: suspend () -> T): DepositResult<T> = try {
        DepositResult.Success(block())
    } catch (exception: HttpException) {
        val code = exception.code()
        val envelope = exception.response()?.errorBody()?.string()?.let {
            runCatching { gson.fromJson(it, ErrorEnvelope::class.java) }.getOrNull()
        }
        val serverCode = envelope?.error?.code
        val message = depositFailureMessage(serverCode, code, envelope?.error?.message)
        // 503 + a known fail-closed code means the backend refused BEFORE any
        // insert (storage guard), so nothing was persisted. Any other 5xx may
        // have committed server-side — keep the attempt for a safe retry.
        val refusedBeforeInsert = code == 503 &&
            serverCode in setOf(DEPOSIT_STORAGE_NOT_READY_CODE, "DEPOSITS_DISABLED")
        DepositResult.Failure(
            message = message,
            unauthorized = code == 401,
            conflict = code == 409,
            disabled = code == 503,
            code = serverCode,
            uncertainOutcome = code >= 500 && !refusedBeforeInsert
        )
    } catch (exception: IOException) {
        DepositResult.Failure(
            "Unable to reach KoboPay. Check your connection and try again.",
            network = true,
            uncertainOutcome = true
        )
    } catch (exception: Exception) {
        DepositResult.Failure(
            exception.message ?: "Unable to create the deposit request.",
            uncertainOutcome = true
        )
    }
}
