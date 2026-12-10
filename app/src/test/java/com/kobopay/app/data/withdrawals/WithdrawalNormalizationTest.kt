package com.kobopay.app.data.withdrawals

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies Gson `Unsafe` allocation can never bypass Kotlin DTO defaults, leak
 * raw NUBANs through masked projections, or leave null collections/strings.
 */
class WithdrawalNormalizationTest {

    private val gson = createWithdrawalGson()

    @Test
    fun restoresTrueDefaultsForOmittedPrimitiveFlagsDespiteUnsafeAllocation() {
        val banks = gson.fromJson(
            """{"banks":[{"code":"058","name":"GTBank"},{"code":"057","name":"Zenith","active":false}]}""",
            BankDirectoryResponse::class.java
        )
        assertEquals("NGN", banks.currency)
        assertEquals("NG", banks.country)
        assertTrue("omitted active must default to true, not Unsafe false", banks.banks[0].active)
        assertFalse("explicit active=false must be honoured", banks.banks[1].active)

        val beneficiaries = gson.fromJson(
            """{"beneficiaries":[
                {"id":"b1","bankCode":"058","bankName":"GTB","accountNumberMasked":"******7890","accountName":"ADA"},
                {"id":"b2","bankCode":"057","bankName":"Zenith","accountNumberMasked":"******1234","accountName":"GRACE","isActive":false}
            ]}""",
            BeneficiaryListResponse::class.java
        )
        assertTrue("omitted isActive must default to true", beneficiaries.beneficiaries[0].isActive)
        assertFalse("explicit isActive=false must be honoured", beneficiaries.beneficiaries[1].isActive)
        assertTrue(beneficiaries.page >= 1)
        assertTrue(beneficiaries.limit >= 1)
    }

    @Test
    fun normalizesNullCollectionsCurrenciesAndPayoutDefaults() {
        val list = gson.fromJson(
            """{
              "withdrawals":[{
                "reference":" WDR-1 ",
                "amountKobo":"00500000",
                "currency":null,
                "destination":{"bankCode":"044","accountNumberMasked":"0123457890","accountName":"GRACE"}
              }],
              "summary":{"availableBalanceKobo":"0001000000","reservedBalanceKobo":null}
            }""",
            WithdrawalListResponse::class.java
        )
        val row = list.withdrawals.single()
        assertEquals("WDR-1", row.reference)
        assertEquals("500000", row.amountKobo)
        assertEquals("NGN", row.currency)
        assertEquals("PENDING", row.status)
        assertEquals("******7890", row.destination.accountNumberMasked)
        assertNotNull(row.createdAt)
        assertNotNull(row.updatedAt)
        assertEquals("NGN", list.summary?.currency)
        assertEquals("1000000", list.summary?.availableBalanceKobo)
        assertEquals("0", list.summary?.reservedBalanceKobo)

        val mutation = gson.fromJson(
            """{
              "withdrawal":{"reference":"WDR-2","amountKobo":"9007199254740993","destination":null},
              "payout":{"latestAttempt":{"state":null,"attemptNo":0},"attempts":null}
            }""",
            WithdrawalMutationResponse::class.java
        )
        assertNotNull("null attempts must normalize to emptyList", mutation.payout?.attempts)
        assertTrue(mutation.payout?.attempts?.isEmpty() == true)
        assertTrue("omitted sandbox payout enabled defaults to true", mutation.payout?.enabled == true)
        assertEquals("sandbox", mutation.payout?.mode)
        assertEquals("paystack_test", mutation.payout?.provider)
        assertEquals(1, mutation.payout?.latestAttempt?.attemptNo)
        assertEquals("9007199254740993", mutation.withdrawal.amountKobo)
        assertNotNull(mutation.withdrawal.destination)

        val detail = gson.fromJson(
            """{"withdrawal":{"reference":"WDR-3","amountKobo":"10000"},"auditTrail":null}""",
            WithdrawalDetailResponse::class.java
        )
        assertNotNull(detail.auditTrail)
        assertTrue(detail.auditTrail.isEmpty())
    }

    @Test
    fun parsesBeneficiaryDetailEndpointWithoutDeactivatedFlag() {
        val detail = gson.fromJson(
            """{
              "beneficiary":{"id":"b9","bankCode":"058","bankName":"GTB","accountNumberMasked":"******7890","accountName":"ADA"},
              "payoutExecution":{"enabled":true,"mode":"sandbox"}
            }""",
            BeneficiaryDetailResponse::class.java
        )
        assertEquals("b9", detail.beneficiary.id)
        assertTrue(detail.beneficiary.isActive)
        assertTrue(detail.payoutExecution?.enabled == true)
    }

    @Test
    fun normalizeKoboStringRejectsNegativeMalformedAndOverflowLengths() {
        assertEquals("0", normalizeKoboString(null))
        assertEquals("0", normalizeKoboString(""))
        assertEquals("0", normalizeKoboString("-500"))
        assertEquals("0", normalizeKoboString("10.50"))
        assertEquals("0", normalizeKoboString("1e5"))
        assertEquals("0", normalizeKoboString("99999999999999999999"))
        assertEquals("0", normalizeKoboString("0000"))
        assertEquals("10000", normalizeKoboString(" 0010000 "))
        assertEquals("9223372036854775807", normalizeKoboString("9223372036854775807"))
    }

    @Test
    fun scrubsTenOrMoreDigitRunsWithoutManglingAlphanumericReferences() {
        assertEquals("******7890", scrubNubans("0123457890"))
        assertEquals("acct ******7890 end", scrubNubans("acct 01234567890 end"))
        assertEquals("******3456", scrubNubans("1234567890123456"))
        assertEquals("wdr_0123456789abcdef", scrubNubans("wdr_0123456789abcdef"))
        assertEquals("WDR-20261204-ABCDEF123456", scrubNubans("WDR-20261204-ABCDEF123456"))
        assertEquals("123456789", scrubNubans("123456789"))
    }

    @Test
    fun normalizeWithdrawalPayloadRepairsUnsafeAllocatedInstancesFromPlainGson() {
        val plain = com.google.gson.Gson().fromJson(
            """{"beneficiaries":[{"id":"b1","bankCode":"058","bankName":"GTB","accountNumberMasked":"0123457890","accountName":"ADA"}]}""",
            BeneficiaryListResponse::class.java
        )
        val repaired = normalizeWithdrawalPayload(plain)
        assertEquals("******7890", repaired.beneficiaries.single().accountNumberMasked)
    }

    @Test
    fun parsesEmbeddedPayoutOnWithdrawalDetailWithDefaultsAndNullSafety() {
        val withPayout = gson.fromJson(
            """{
                "withdrawal": {
                    "reference": "wdr_abc123",
                    "amountKobo": "100000",
                    "status": "PROCESSING",
                    "settlementLedgerTransactionId": null,
                    "settledAt": null,
                    "createdAt": "2026-12-04T10:00:00Z",
                    "updatedAt": "2026-12-04T10:00:01Z"
                },
                "payout": {
                    "enabled": true,
                    "settlementLedgerTransactionId": null,
                    "settledAt": null,
                    "latestAttempt": {"attemptNo": 1, "state": "AWAITING_APPROVAL", "verifiedStatus": "otp"},
                    "attempts": [{"attemptNo": 1, "state": "AWAITING_APPROVAL", "verifiedStatus": "otp"}]
                },
                "auditTrail": [],
                "auditChainIntact": true
            }""",
            WithdrawalDetailResponse::class.java
        )
        assertEquals("PROCESSING", withPayout.withdrawal.status)
        assertNotNull(withPayout.payout)
        assertEquals("AWAITING_APPROVAL", withPayout.payout!!.latestAttempt?.state)
        assertEquals(1, withPayout.payout!!.attempts.size)
        assertTrue(withPayout.payout!!.enabled)
        assertEquals("sandbox", withPayout.payout!!.mode)
        assertFalse(withPayout.payout!!.realMoneyTransferred)

        val withoutPayout = gson.fromJson(
            """{
                "withdrawal": {
                    "reference": "wdr_legacy",
                    "amountKobo": "100000",
                    "status": "RESERVED",
                    "createdAt": "2026-12-04T10:00:00Z",
                    "updatedAt": "2026-12-04T10:00:00Z"
                },
                "payout": null,
                "auditChainIntact": true
            }""",
            WithdrawalDetailResponse::class.java
        )
        assertEquals(null, withoutPayout.payout)
        assertTrue(withoutPayout.auditTrail.isEmpty())
    }
}
