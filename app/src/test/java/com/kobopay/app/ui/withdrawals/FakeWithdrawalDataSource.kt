package com.kobopay.app.ui.withdrawals

import com.kobopay.app.data.withdrawals.AccountVerificationDto
import com.kobopay.app.data.withdrawals.BankDirectoryResponse
import com.kobopay.app.data.withdrawals.BankDto
import com.kobopay.app.data.withdrawals.BeneficiaryDto
import com.kobopay.app.data.withdrawals.BeneficiaryListResponse
import com.kobopay.app.data.withdrawals.BeneficiaryMutationResponse
import com.kobopay.app.data.withdrawals.CreateWithdrawalRequest
import com.kobopay.app.data.withdrawals.PayoutExecutionDto
import com.kobopay.app.data.withdrawals.PayoutStatusResponse
import com.kobopay.app.data.withdrawals.ResolveAccountResponse
import com.kobopay.app.data.withdrawals.SaveBeneficiaryResponse
import com.kobopay.app.data.withdrawals.WithdrawalAuditEventDto
import com.kobopay.app.data.withdrawals.WithdrawalDataSource
import com.kobopay.app.data.withdrawals.WithdrawalDestinationDto
import com.kobopay.app.data.withdrawals.WithdrawalDetailResponse
import com.kobopay.app.data.withdrawals.WithdrawalDto
import com.kobopay.app.data.withdrawals.WithdrawalListResponse
import com.kobopay.app.data.withdrawals.WithdrawalMutationResponse
import com.kobopay.app.data.withdrawals.WithdrawalResult
import com.kobopay.app.data.withdrawals.WithdrawalSummaryDto

object WithdrawalFixtures {
    val gtb = BankDto(code = "058", name = "Guaranty Trust Bank", slug = "guaranty-trust-bank")
    val zenith = BankDto(code = "057", name = "Zenith Bank", slug = "zenith-bank")
    val opay = BankDto(code = "999992", name = "OPay Digital Services Limited (OPay)", slug = "paycom")

    val enabledExecution = PayoutExecutionDto(
        enabled = true,
        mode = "sandbox",
        provider = "paystack_test",
        realMoneyTransfers = false,
        confirmationBasis = "INDEPENDENT_PROVIDER_VERIFICATION"
    )
    val disabledExecution = PayoutExecutionDto(
        enabled = false,
        mode = "disabled",
        provider = "disabled",
        realMoneyTransfers = false,
        confirmationBasis = "NONE",
        reason = "PAYOUTS_ENABLED is false"
    )

    val summary = WithdrawalSummaryDto(
        currency = "NGN",
        availableBalanceKobo = "1000000",
        reservedBalanceKobo = "0",
        openWithdrawals = 0
    )

    fun beneficiary(
        id: String = "ben-1",
        expired: Boolean = false,
        active: Boolean = true,
        bankCode: String = "058",
        bankName: String = "Guaranty Trust Bank"
    ) = BeneficiaryDto(
        id = id,
        bankCode = bankCode,
        bankName = bankName,
        accountNumberMasked = "******7890",
        accountName = "ADA LOVELACE",
        recipientRegistered = true,
        verifiedAt = "2026-12-04T09:00:00Z",
        verificationExpiresAt = "2026-12-05T09:00:00Z",
        verificationExpired = expired,
        isActive = active
    )

    fun withdrawal(
        reference: String = "WDR-20261204-ABCDEF123456",
        status: String = "RESERVED",
        amountKobo: String = "500000",
        isTerminal: Boolean = false,
        releaseTx: String? = null,
        settlementTx: String? = null,
        failureCode: String? = null,
        createdAt: String = "2026-12-04T10:00:00Z",
        updatedAt: String = "2026-12-04T10:01:00Z"
    ) = WithdrawalDto(
        reference = reference,
        amountKobo = amountKobo,
        currency = "NGN",
        status = status,
        isTerminal = isTerminal,
        failureCode = failureCode,
        destination = WithdrawalDestinationDto("058", "******7890", "ADA LOVELACE"),
        holdLedgerTransactionId = if (status in listOf("RESERVED", "PROCESSING", "COMPLETED", "RECONCILIATION_REQUIRED")) "tx-hold-1" else null,
        releaseLedgerTransactionId = releaseTx,
        settlementLedgerTransactionId = settlementTx,
        createdAt = createdAt,
        updatedAt = updatedAt,
        reservedAt = if (status == "RESERVED") "2026-12-04T10:01:00Z" else null
    )

    fun detail(
        w: WithdrawalDto,
        execution: PayoutExecutionDto? = enabledExecution,
        payout: com.kobopay.app.data.withdrawals.SandboxPayoutSummaryDto? = null
    ) =
        WithdrawalDetailResponse(
            withdrawal = w,
            payout = payout,
            auditTrail = listOf(
                WithdrawalAuditEventDto(
                    sequenceNo = 1,
                    eventType = "REQUEST_CREATED",
                    fromStatus = null,
                    toStatus = "PENDING",
                    createdAt = w.createdAt
                )
            ),
            auditChainIntact = true,
            summary = summary,
            payoutExecution = execution
        )
}

/**
 * Deterministic in-memory [WithdrawalDataSource] with call capture and optional
 * per-call handlers so tests can suspend mid-flight.
 */
class FakeWithdrawalDataSource : WithdrawalDataSource {
    var banksResult: WithdrawalResult<BankDirectoryResponse> = WithdrawalResult.Success(
        BankDirectoryResponse(
            banks = listOf(WithdrawalFixtures.gtb, WithdrawalFixtures.zenith, WithdrawalFixtures.opay),
            total = 3,
            payoutExecution = WithdrawalFixtures.enabledExecution
        )
    )
    var beneficiariesResult: WithdrawalResult<BeneficiaryListResponse> = WithdrawalResult.Success(
        BeneficiaryListResponse(
            beneficiaries = listOf(WithdrawalFixtures.beneficiary()),
            total = 1,
            payoutExecution = WithdrawalFixtures.enabledExecution
        )
    )
    var withdrawalsResult: WithdrawalResult<WithdrawalListResponse> = WithdrawalResult.Success(
        WithdrawalListResponse(
            withdrawals = emptyList(),
            total = 0,
            summary = WithdrawalFixtures.summary,
            payoutExecution = WithdrawalFixtures.enabledExecution
        )
    )

    var resolveHandler: suspend (String, String) -> WithdrawalResult<ResolveAccountResponse> = { bankCode, _ ->
        WithdrawalResult.Success(
            ResolveAccountResponse(
                verification = AccountVerificationDto(
                    bankCode = bankCode,
                    bankName = "Guaranty Trust Bank",
                    accountNumberMasked = "******7890",
                    accountName = "ADA LOVELACE",
                    provider = "paystack_test",
                    mode = "sandbox"
                ),
                payoutExecution = WithdrawalFixtures.enabledExecution
            )
        )
    }
    var saveHandler: suspend (String, String) -> WithdrawalResult<SaveBeneficiaryResponse> = { _, _ ->
        WithdrawalResult.Success(
            SaveBeneficiaryResponse(
                beneficiary = WithdrawalFixtures.beneficiary(),
                payoutExecution = WithdrawalFixtures.enabledExecution
            )
        )
    }
    var deleteHandler: suspend (String) -> WithdrawalResult<BeneficiaryMutationResponse> = { id ->
        WithdrawalResult.Success(
            BeneficiaryMutationResponse(beneficiary = WithdrawalFixtures.beneficiary(id = id, active = false))
        )
    }
    var createHandler: suspend (CreateWithdrawalRequest) -> WithdrawalResult<WithdrawalMutationResponse> = { req ->
        WithdrawalResult.Success(
            WithdrawalMutationResponse(
                withdrawal = WithdrawalFixtures.withdrawal(amountKobo = req.amountKobo),
                summary = WithdrawalFixtures.summary.copy(
                    availableBalanceKobo = "500000",
                    reservedBalanceKobo = req.amountKobo,
                    openWithdrawals = 1
                ),
                independentlyVerified = false,
                payoutExecution = WithdrawalFixtures.enabledExecution
            )
        )
    }
    var detailHandler: suspend (String) -> WithdrawalResult<WithdrawalDetailResponse> = { ref ->
        WithdrawalResult.Success(WithdrawalFixtures.detail(WithdrawalFixtures.withdrawal(reference = ref)))
    }
    var cancelHandler: suspend (String) -> WithdrawalResult<WithdrawalMutationResponse> = { ref ->
        WithdrawalResult.Success(
            WithdrawalMutationResponse(
                withdrawal = WithdrawalFixtures.withdrawal(
                    reference = ref,
                    status = "CANCELLED",
                    isTerminal = true,
                    releaseTx = "tx-release-1"
                ),
                summary = WithdrawalFixtures.summary,
                payoutExecution = WithdrawalFixtures.enabledExecution
            )
        )
    }
    var lastDetailWithdrawal: WithdrawalDto = WithdrawalFixtures.withdrawal()
    var payoutStatusHandler: suspend (String) -> WithdrawalResult<PayoutStatusResponse> = { ref ->
        WithdrawalResult.Success(
            PayoutStatusResponse(
                withdrawal = lastDetailWithdrawal.copy(reference = ref),
                payoutExecution = WithdrawalFixtures.enabledExecution
            )
        )
    }

    val resolveCalls = mutableListOf<Pair<String, String>>()
    val saveCalls = mutableListOf<Pair<String, String>>()
    val deleteCalls = mutableListOf<String>()
    val createCalls = mutableListOf<CreateWithdrawalRequest>()
    val detailCalls = mutableListOf<String>()
    val cancelCalls = mutableListOf<String>()
    val payoutStatusCalls = mutableListOf<String>()
    var initiatePayoutCalls = 0
    var withdrawalsCalls = 0
    var beneficiariesCalls = 0
    var withdrawalsHandler: (suspend (page: Int, limit: Int) -> WithdrawalResult<WithdrawalListResponse>)? = null
    val withdrawalPageCalls = mutableListOf<Int>()

    override suspend fun loadBanks(search: String?): WithdrawalResult<BankDirectoryResponse> = banksResult
    override suspend fun loadBeneficiaries(): WithdrawalResult<BeneficiaryListResponse> {
        beneficiariesCalls++
        return beneficiariesResult
    }
    override suspend fun loadWithdrawals(page: Int, limit: Int): WithdrawalResult<WithdrawalListResponse> {
        withdrawalsCalls++
        withdrawalPageCalls += page
        return withdrawalsHandler?.invoke(page, limit) ?: withdrawalsResult
    }
    override suspend fun resolveAccount(bankCode: String, accountNumber: String): WithdrawalResult<ResolveAccountResponse> {
        resolveCalls += bankCode to accountNumber
        return resolveHandler(bankCode, accountNumber)
    }
    override suspend fun saveBeneficiary(bankCode: String, accountNumber: String): WithdrawalResult<SaveBeneficiaryResponse> {
        saveCalls += bankCode to accountNumber
        return saveHandler(bankCode, accountNumber)
    }
    override suspend fun deleteBeneficiary(beneficiaryId: String): WithdrawalResult<BeneficiaryMutationResponse> {
        deleteCalls += beneficiaryId
        return deleteHandler(beneficiaryId)
    }
    override suspend fun createWithdrawal(request: CreateWithdrawalRequest): WithdrawalResult<WithdrawalMutationResponse> {
        createCalls += request
        return createHandler(request)
    }
    override suspend fun loadWithdrawalDetail(reference: String): WithdrawalResult<WithdrawalDetailResponse> {
        detailCalls += reference
        return detailHandler(reference).also { result ->
            if (result is WithdrawalResult.Success) lastDetailWithdrawal = result.value.withdrawal
        }
    }
    override suspend fun cancelWithdrawal(reference: String): WithdrawalResult<WithdrawalMutationResponse> {
        cancelCalls += reference
        return cancelHandler(reference)
    }
    override suspend fun loadPayoutStatus(reference: String): WithdrawalResult<PayoutStatusResponse> {
        payoutStatusCalls += reference
        return payoutStatusHandler(reference)
    }
    override suspend fun initiatePayout(
        reference: String,
        beneficiaryId: String
    ): WithdrawalResult<WithdrawalMutationResponse> {
        initiatePayoutCalls++
        throw AssertionError("Android UI must never auto-initiate a payout")
    }
}
