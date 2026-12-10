package com.kobopay.app.ui.withdrawals

import com.kobopay.app.data.withdrawals.BankDto
import com.kobopay.app.data.withdrawals.BeneficiaryDto
import com.kobopay.app.data.withdrawals.PAYOUTS_DISABLED_CODE
import com.kobopay.app.data.withdrawals.PAYOUT_STORAGE_NOT_READY_CODE
import com.kobopay.app.data.withdrawals.SandboxPayoutSummaryDto
import com.kobopay.app.data.withdrawals.WITHDRAWAL_STORAGE_NOT_READY_CODE
import com.kobopay.app.data.withdrawals.WithdrawalDestinationDto
import com.kobopay.app.data.withdrawals.WithdrawalDto
import com.kobopay.app.data.withdrawals.WithdrawalResult
import com.kobopay.app.data.withdrawals.scrubNubans
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WithdrawalFormLogicTest {

    private fun withdrawal(
        status: String,
        isTerminal: Boolean = false,
        settledTx: String? = null,
        releasedTx: String? = null,
        failureCode: String? = null
    ) = WithdrawalDto(
        reference = "WDR-20261204-ABCDEF123456",
        amountKobo = "250000",
        status = status,
        isTerminal = isTerminal,
        destination = WithdrawalDestinationDto("057", "******7890", "ADA LOVELACE"),
        failureCode = failureCode,
        settlementLedgerTransactionId = settledTx,
        releaseLedgerTransactionId = releasedTx,
        createdAt = "2026-12-04T10:00:00.000Z",
        updatedAt = "2026-12-04T10:01:00.000Z"
    )

    // --- Amount conversion & limits ---

    @Test
    fun convertsNairaToKoboExactlyWithoutFloatingPoint() {
        assertEquals("10000", withdrawalNairaToKobo("100"))
        assertEquals("10000", withdrawalNairaToKobo("100.00"))
        assertEquals("10050", withdrawalNairaToKobo("100.5"))
        assertEquals("10005", withdrawalNairaToKobo("100.05"))
        assertEquals("50000000", withdrawalNairaToKobo(" 500000.00 "))
        assertEquals("100000000", withdrawalNairaToKobo("1000000.00"))
        assertEquals("123456789", withdrawalNairaToKobo("1234567.89"))
    }

    @Test
    fun rejectsMalformedOrUnsafeNairaInputs() {
        for (bad in listOf("", " ", "-100", "+100", "1,000", "100.005", "100.", ".50", "1e3", "₦100", "١٠٠", "0x64")) {
            assertNull("expected reject for '$bad'", withdrawalNairaToKobo(bad))
        }
    }

    @Test
    fun enforcesBackendMinAndMaxLimits() {
        assertEquals(
            WithdrawalAmountValidation.Invalid(WITHDRAWAL_AMOUNT_BELOW_MIN),
            validateWithdrawalAmount("99.99")
        )
        assertEquals(
            WithdrawalAmountValidation.Invalid(WITHDRAWAL_AMOUNT_BELOW_MIN),
            validateWithdrawalAmount("0")
        )
        assertEquals(
            WithdrawalAmountValidation.Valid("10000", "₦100.00"),
            validateWithdrawalAmount("100")
        )
        assertEquals(
            WithdrawalAmountValidation.Valid("50000000", "₦500,000.00"),
            validateWithdrawalAmount("500000.00")
        )
        assertEquals(
            WithdrawalAmountValidation.Valid("75000100", "₦750,001.00"),
            validateWithdrawalAmount("750001.00")
        )
        assertEquals(
            WithdrawalAmountValidation.Valid("100000000", "₦1,000,000.00"),
            validateWithdrawalAmount("1000000.00")
        )
        assertEquals(
            WithdrawalAmountValidation.Invalid(WITHDRAWAL_AMOUNT_ABOVE_MAX),
            validateWithdrawalAmount("1000000.01")
        )
        assertEquals(
            WithdrawalAmountValidation.Invalid(WITHDRAWAL_AMOUNT_ABOVE_MAX),
            validateWithdrawalAmount("1000001.00")
        )
        assertEquals(
            WithdrawalAmountValidation.Invalid(WITHDRAWAL_AMOUNT_ABOVE_MAX),
            validateWithdrawalAmount("999999999999")
        )
    }

    @Test
    fun earlyBalanceCheckUsesBackendAvailableBalanceOnly() {
        val valid = validateWithdrawalAmount("1000", availableBalanceKobo = "100000")
        assertEquals(WithdrawalAmountValidation.Valid("100000", "₦1,000.00"), valid)

        val tooHigh = validateWithdrawalAmount("1000.01", availableBalanceKobo = "100000")
        assertTrue(tooHigh is WithdrawalAmountValidation.Invalid)
        assertTrue((tooHigh as WithdrawalAmountValidation.Invalid).message.contains("₦1,000.00"))

        // Backend remains authoritative when no balance has loaded yet.
        assertTrue(validateWithdrawalAmount("5000", availableBalanceKobo = null) is WithdrawalAmountValidation.Valid)
        // Precision beyond Long range is still compared exactly with BigInteger.
        assertTrue(
            validateWithdrawalAmount("500000", availableBalanceKobo = "900719925474099300")
                is WithdrawalAmountValidation.Valid
        )
    }

    @Test
    fun quickAmountFormattingRoundTrips() {
        assertEquals("100.00", koboToNairaInput("10000"))
        assertEquals("5000.50", koboToNairaInput("500050"))
        assertNull(koboToNairaInput("-1"))
        assertNull(koboToNairaInput("abc"))
    }

    // --- NUBAN & masking ---

    @Test
    fun sanitizesNubanToTenAsciiDigits() {
        assertEquals("0123456789", sanitizeNubanInput(" 0123-456 7890 ext 99"))
        assertFalse(isValidNuban("١٢٣٤٥٦٧٨٩٠"))
        assertFalse(isValidNuban("012345678"))
        assertTrue(isValidNuban("0123456789"))
    }

    @Test
    fun masksFullNubansEvenIfUnexpectedRawDigitsAppear() {
        assertEquals("******7890", displayMaskedAccount("******7890"))
        assertEquals("******7890", displayMaskedAccount("0123457890"))
        assertEquals("Check ******7890 now", scrubNubans("Check 0123457890 now"))
        // UUIDs / references containing embedded digits inside alphanumerics are not mangled.
        assertEquals("WDR-20261204-ABCDEF123456", scrubNubans("WDR-20261204-ABCDEF123456"))
    }

    @Test
    fun bankSearchFiltersByNameCodeAndSlug() {
        val banks = listOf(
            BankDto(code = "058", name = "Guaranty Trust Bank", slug = "guaranty-trust-bank"),
            BankDto(code = "044", name = "Access Bank", slug = "access-bank"),
            BankDto(code = "999992", name = "OPay Digital Services Limited (OPay)", slug = "paycom")
        )
        assertEquals(listOf("058"), filterBanks(banks, "Guaranty").map { it.code })
        assertEquals(listOf("058"), filterBanks(banks, "058").map { it.code })
        assertEquals(listOf("999992"), filterBanks(banks, "paycom").map { it.code })
        assertEquals(3, filterBanks(banks, "  ").size)
        assertTrue(filterBanks(banks, "nonexistent").isEmpty())
    }

    // --- Idempotency ---

    @Test
    fun generatedIdempotencyKeysMatchBackendContract() {
        val key = newWithdrawalIdempotencyKey { "123e4567-e89b-12d3-a456-426614174000" }
        assertEquals("wdr-app-123e4567-e89b-12d3-a456-426614174000", key)
        assertTrue(isValidWithdrawalIdempotencyKey(key))
        assertTrue(key.length in 8..200)
        assertFalse(isValidWithdrawalIdempotencyKey("short"))
        assertFalse(isValidWithdrawalIdempotencyKey("key with spaces"))
    }

    @Test
    fun reusesRetainedKeyOnlyForIdenticalBeneficiaryAndAmount() {
        val prior = PendingWithdrawalAttempt("ben-1", "500000", "wdr-app-key-0001")
        var generated = 0
        val generator = {
            generated++
            "wdr-app-fresh-$generated"
        }

        assertEquals(prior, resolveWithdrawalAttempt(prior, "ben-1", "500000", generator))
        assertEquals(0, generated)

        val changedAmount = resolveWithdrawalAttempt(prior, "ben-1", "600000", generator)
        assertNotEquals(prior.idempotencyKey, changedAmount.idempotencyKey)

        val changedBeneficiary = resolveWithdrawalAttempt(prior, "ben-2", "500000", generator)
        assertNotEquals(prior.idempotencyKey, changedBeneficiary.idempotencyKey)
        assertEquals(2, generated)
    }

    @Test
    fun retainsKeyOnlyForUncertainOutcomesNeverForDefinitive4xxOr2xx() {
        val attempt = PendingWithdrawalAttempt("ben-1", "500000", "wdr-app-key-0001")
        val network = WithdrawalResult.Failure("offline", network = true, uncertainOutcome = true)
        val server500 = WithdrawalResult.Failure("500", httpCode = 500, uncertainOutcome = true)
        val insufficient = WithdrawalResult.Failure("insufficient", code = "INSUFFICIENT_FUNDS", httpCode = 422)
        val conflict = WithdrawalResult.Failure("conflict", code = "IDEMPOTENCY_CONFLICT", httpCode = 409)
        val disabled = WithdrawalResult.Failure("disabled", code = PAYOUTS_DISABLED_CODE, httpCode = 503)

        assertEquals(attempt, nextAttemptAfterResult(attempt, network))
        assertEquals(attempt, nextAttemptAfterResult(attempt, server500))
        assertNull(nextAttemptAfterResult(attempt, insufficient))
        assertNull(nextAttemptAfterResult(attempt, conflict))
        assertNull(nextAttemptAfterResult(attempt, WithdrawalResult.Success("ok")))
        // 503 is conservatively treated as uncertain in case a 5xx occurred mid-flight.
        assertEquals(attempt, nextAttemptAfterResult(attempt, disabled.copy(uncertainOutcome = true)))
    }

    // --- Status, cancellation & error mapping ---

    @Test
    fun cancellationAllowedOnlyForPendingOrReservedUnsettledNonTerminalRows() {
        assertTrue(isCancellableWithdrawal(withdrawal("PENDING")))
        assertTrue(isCancellableWithdrawal(withdrawal("reserved")))
        for (status in listOf("PROCESSING", "COMPLETED", "FAILED", "CANCELLED", "REJECTED", "RECONCILIATION_REQUIRED")) {
            assertFalse("must not cancel $status", isCancellableWithdrawal(withdrawal(status)))
        }
        assertFalse(isCancellableWithdrawal(withdrawal("RESERVED", isTerminal = true)))
        assertFalse(isCancellableWithdrawal(withdrawal("RESERVED", settledTx = "tx-settle")))
        assertFalse(isCancellableWithdrawal(null))
    }

    @Test
    fun statusLabelsTonesAndCompletionMirrorBackendExactly() {
        assertEquals(WithdrawalStatusTone.POSITIVE, withdrawalStatusTone("COMPLETED"))
        assertEquals(WithdrawalStatusTone.PENDING, withdrawalStatusTone("RESERVED"))
        assertEquals(WithdrawalStatusTone.PENDING, withdrawalStatusTone("PROCESSING"))
        assertEquals(WithdrawalStatusTone.WARNING, withdrawalStatusTone("RECONCILIATION_REQUIRED"))
        assertEquals(WithdrawalStatusTone.NEGATIVE, withdrawalStatusTone("FAILED"))
        assertEquals(WithdrawalStatusTone.NEGATIVE, withdrawalStatusTone("REJECTED"))
        assertEquals(WithdrawalStatusTone.NEUTRAL, withdrawalStatusTone("CANCELLED"))
        assertEquals("Under review", withdrawalStatusLabel("RECONCILIATION_REQUIRED"))

        assertFalse(isCompletedWithdrawal(withdrawal("RESERVED")))
        assertFalse(isCompletedWithdrawal(withdrawal("PROCESSING")))
        assertTrue(isCompletedWithdrawal(withdrawal("COMPLETED", isTerminal = true)))
    }

    @Test
    fun statusDetailNeverClaimsReleaseOrVerificationWithoutServerFields() {
        val failedUnreleased = withdrawalStatusDetail(withdrawal("FAILED", failureCode = "PAYOUT_FAILED"))
        assertFalse(failedUnreleased.contains("released back"))
        val failedReleased = withdrawalStatusDetail(
            withdrawal("FAILED", releasedTx = "tx-rel", failureCode = "PAYOUT_FAILED")
        )
        assertTrue(failedReleased.contains("released back"))

        val completedUnverified = withdrawalStatusDetail(withdrawal("COMPLETED", isTerminal = true))
        assertFalse(completedUnverified.contains("independently verified"))

        val verifiedPayout = SandboxPayoutSummaryDto(
            latestAttempt = com.kobopay.app.data.withdrawals.PayoutAttemptDto(
                state = "VERIFIED",
                independentlyVerified = true
            )
        )
        val completedVerified = withdrawalStatusDetail(
            withdrawal("COMPLETED", isTerminal = true),
            verifiedPayout
        )
        assertTrue(completedVerified.contains("independently verified"))
    }

    @Test
    fun beneficiarySelectabilityHonoursActiveAnd24hExpiryFlags() {
        val base = BeneficiaryDto(
            id = "ben-1",
            bankCode = "057",
            bankName = "Zenith Bank",
            accountNumberMasked = "******7890",
            accountName = "ADA LOVELACE"
        )
        assertTrue(isBeneficiarySelectable(base))
        assertFalse(isBeneficiarySelectable(base.copy(verificationExpired = true)))
        assertFalse(isBeneficiarySelectable(base.copy(isActive = false)))
    }

    @Test
    fun mapsReadinessDisabledAndDomainErrorsToUiKinds() {
        for (code in listOf(WITHDRAWAL_STORAGE_NOT_READY_CODE, PAYOUT_STORAGE_NOT_READY_CODE, PAYOUTS_DISABLED_CODE)) {
            val failure = WithdrawalResult.Failure("unavailable", code = code, httpCode = 503, unavailable = true)
            assertEquals(WithdrawalErrorKind.UNAVAILABLE, failure.toErrorKind())
        }
        assertEquals(
            WithdrawalErrorKind.UNAVAILABLE,
            WithdrawalResult.Failure("provider", code = "PAYOUT_PROVIDER_UNAVAILABLE", httpCode = 503).toErrorKind()
        )
        assertEquals(
            WithdrawalErrorKind.SESSION_EXPIRED,
            WithdrawalResult.Failure("401", httpCode = 401, unauthorized = true).toErrorKind()
        )
        assertEquals(
            WithdrawalErrorKind.INSUFFICIENT_FUNDS,
            WithdrawalResult.Failure("422", code = "INSUFFICIENT_FUNDS", httpCode = 422).toErrorKind()
        )
        assertEquals(
            WithdrawalErrorKind.CONFLICT,
            WithdrawalResult.Failure("409", httpCode = 409).toErrorKind()
        )
        assertEquals(
            WithdrawalErrorKind.NETWORK,
            WithdrawalResult.Failure("offline", network = true).toErrorKind()
        )
        assertNotNull(withdrawalFailureLabel("PAYOUT_MAX_AGE_EXCEEDED"))
    }

    @Test
    fun uncertain503IsNotMisclassifiedAsEnvironmentUnavailable() {
        val postHold503 = WithdrawalResult.Failure(
            message = "held safely",
            code = "PAYOUT_PROVIDER_UNAVAILABLE",
            httpCode = 503,
            uncertainOutcome = true,
            holdMayBeCommitted = true
        )
        assertEquals(WithdrawalErrorKind.SERVER, postHold503.toErrorKind())
    }

    @Test
    fun reverifyEligibilityRequiresActiveAndExpiredAndFailureLabelsCoverPhase6ECodes() {
        val activeExpired = BeneficiaryDto(
            id = "b1",
            bankCode = "058",
            bankName = "GTB",
            accountNumberMasked = "******7890",
            accountName = "ADA",
            isActive = true,
            verificationExpired = true
        )
        assertTrue(isBeneficiaryReverifyEligible(activeExpired))
        assertFalse(isBeneficiaryReverifyEligible(activeExpired.copy(isActive = false)))
        assertFalse(isBeneficiaryReverifyEligible(activeExpired.copy(verificationExpired = false)))

        assertNull(withdrawalFailureLabel("CUSTOMER_REQUESTED"))
        assertEquals("Reservation could not be completed", withdrawalFailureLabel("RESERVATION_INCOMPLETE"))
        assertEquals("Payout blocked before submission", withdrawalFailureLabel("PAYOUT_BLOCKED"))
        assertEquals("Provider environment could not be confirmed", withdrawalFailureLabel("MISSING_TEST_DOMAIN"))
        assertNotNull(withdrawalFailureLabel("REVERSED_AFTER_SETTLEMENT"))
        assertNotNull(withdrawalFailureLabel("REFERENCE_MISMATCH"))
    }

    @Test
    fun postSettlementQuarantineCopyDoesNotClaimFundsStillReserved() {
        val settledQuarantined = WithdrawalDto(
            reference = "WDR-REV-1",
            amountKobo = "500000",
            status = "RECONCILIATION_REQUIRED",
            isTerminal = false,
            destination = WithdrawalDestinationDto("058", "******7890", "ADA"),
            holdLedgerTransactionId = "tx-hold-1",
            settlementLedgerTransactionId = "tx-settle-1",
            createdAt = "2026-12-04T10:00:00Z",
            updatedAt = "2026-12-04T10:05:00Z"
        )
        val copy = withdrawalStatusDetail(settledQuarantined)
        assertFalse(copy.contains("funds remain reserved"))
        assertTrue(copy.contains("previously settled") || copy.contains("was settled"))
    }

    @Test
    fun holdAndReleaseRecordedFallbackStatusesAreNeverTreatedAsPostedOrCompleted() {
        assertEquals("Hold recorded", withdrawalStatusLabel(WITHDRAWAL_HOLD_RECORDED_STATUS))
        assertEquals("Release recorded", withdrawalStatusLabel(WITHDRAWAL_RELEASE_RECORDED_STATUS))
        assertEquals(WithdrawalStatusTone.PENDING, withdrawalStatusTone(WITHDRAWAL_HOLD_RECORDED_STATUS))
        assertNotEquals(WithdrawalStatusTone.POSITIVE, withdrawalStatusTone(WITHDRAWAL_RELEASE_RECORDED_STATUS))
    }

    @Test
    fun awaitingTransferApprovalReflectsPaystackOtpOnlyWhileProcessingAndNotQuarantined() {
        val processing = withdrawal("PROCESSING")
        val otpAttempt = SandboxPayoutSummaryDto(
            latestAttempt = com.kobopay.app.data.withdrawals.PayoutAttemptDto(
                state = "AWAITING_APPROVAL",
                verifiedStatus = "otp",
                independentlyVerified = false
            )
        )
        assertTrue(isAwaitingTransferApproval(processing, otpAttempt))
        assertTrue(
            isAwaitingTransferApproval(
                processing,
                otpAttempt.copy(latestAttempt = otpAttempt.latestAttempt!!.copy(state = "SUBMITTED", verifiedStatus = "otp"))
            )
        )
        assertFalse(isAwaitingTransferApproval(processing, null))
        assertFalse(isAwaitingTransferApproval(withdrawal("COMPLETED", isTerminal = true), otpAttempt))
        assertFalse(
            isAwaitingTransferApproval(
                processing,
                otpAttempt.copy(latestAttempt = otpAttempt.latestAttempt!!.copy(quarantineReason = "PAYOUT_MAX_AGE_EXCEEDED"))
            )
        )
        val processingCopy = withdrawalStatusDetail(processing, otpAttempt)
        assertTrue("OTP guidance must be explained to the customer", processingCopy.contains("OTP", ignoreCase = true))
        assertFalse(processingCopy.contains("independently verified"))
    }

    @Test
    fun shouldPollOnlyOpenUnsettledUnreleasedWithdrawals() {
        assertFalse(shouldPollWithdrawalDetail(null))
        assertTrue(shouldPollWithdrawalDetail(withdrawal("PENDING")))
        assertTrue(shouldPollWithdrawalDetail(withdrawal("RESERVED")))
        assertTrue(shouldPollWithdrawalDetail(withdrawal("PROCESSING")))
        assertFalse(shouldPollWithdrawalDetail(withdrawal("RECONCILIATION_REQUIRED")))
        assertFalse(shouldPollWithdrawalDetail(withdrawal("COMPLETED", isTerminal = true)))
        assertFalse(shouldPollWithdrawalDetail(withdrawal("FAILED", isTerminal = true)))
        assertFalse(shouldPollWithdrawalDetail(withdrawal("CANCELLED", isTerminal = true)))
        assertFalse(shouldPollWithdrawalDetail(withdrawal("PROCESSING", settledTx = "tx-settle")))
        assertFalse(shouldPollWithdrawalDetail(withdrawal("PROCESSING", releasedTx = "tx-release")))
    }

    @Test
    fun completionAlsoHonoursSettlementLedgerTransactionId() {
        assertTrue(isCompletedWithdrawal(withdrawal("COMPLETED", settledTx = "tx-settle-1")))
        assertFalse(isCompletedWithdrawal(withdrawal("PROCESSING")))
    }
}
