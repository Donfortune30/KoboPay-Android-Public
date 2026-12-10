package com.kobopay.app.data.wallet

import com.google.gson.Gson
import com.kobopay.app.ui.wallet.authoritativeStatus
import com.kobopay.app.ui.wallet.displayReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class WalletParsingTest {
    @Test
    fun parsesBackendTransactionFieldsWithoutLosingKoboPrecision() {
        val json = """{
            "transaction": {
                "id": "tx-123",
                "reference": "tx-123",
                "type": "WALLET_CREDIT",
                "description": "Authorized ledger credit",
                "createdAt": "2026-04-05T14:07:00.000Z",
                "amountKobo": "900719925474099",
                "direction": "CREDIT",
                "status": "POSTED"
            }
        }""".trimIndent()

        val parsed = Gson().fromJson(json, WalletTransactionResponse::class.java).transaction
        assertEquals("tx-123", parsed.id)
        assertEquals("tx-123", parsed.reference)
        assertEquals("WALLET_CREDIT", parsed.type)
        assertEquals("Authorized ledger credit", parsed.description)
        assertEquals("900719925474099", parsed.amountKobo)
        assertEquals("CREDIT", parsed.direction)
        assertEquals("POSTED", parsed.status)
        // Legacy payloads omit every projection field -> all nullable fields stay null.
        assertNull(parsed.displayStatus)
        assertNull(parsed.withdrawalReference)
        assertNull(parsed.withdrawalStatus)
        assertNull(parsed.withdrawalIsTerminal)
        assertNull(parsed.journalRole)
        assertNull(parsed.depositReference)
    }

    @Test
    fun parsesAuthoritativeWithdrawalProjectionAlongsidePostedDebitLedgerFields() {
        val json = """{
            "transactions": [
                {
                    "id": "7d9e2b10-1111-4111-8111-111111111111",
                    "reference": "7d9e2b10-1111-4111-8111-111111111111",
                    "status": "POSTED",
                    "type": "WITHDRAWAL_HOLD",
                    "description": "Withdrawal hold",
                    "createdAt": "2026-12-04T10:00:00.000Z",
                    "amountKobo": "100000",
                    "direction": "DEBIT",
                    "ledgerStatus": "POSTED",
                    "withdrawalReference": "wdr_9f8e7d6c5b4a39281706f5e4d3c2b1a0",
                    "withdrawalStatus": "PROCESSING",
                    "withdrawalFailureCode": null,
                    "withdrawalIsTerminal": false,
                    "journalRole": "HOLD",
                    "withdrawalUpdatedAt": "2026-12-04T10:00:01.000Z",
                    "depositReference": null,
                    "depositStatus": null,
                    "displayStatus": "PROCESSING",
                    "businessReference": "wdr_9f8e7d6c5b4a39281706f5e4d3c2b1a0"
                }
            ],
            "page": 1,
            "limit": 30,
            "total": "1"
        }""".trimIndent()

        val parsed = Gson().fromJson(json, WalletTransactionsResponse::class.java)
        val tx = parsed.transactions.single()
        assertEquals("1", parsed.total)
        assertEquals("100000", tx.amountKobo)
        assertEquals("POSTED", tx.status)
        assertEquals("DEBIT", tx.direction)
        assertEquals("PROCESSING", tx.displayStatus)
        assertEquals("PROCESSING", tx.withdrawalStatus)
        assertEquals("HOLD", tx.journalRole)
        assertFalse(tx.withdrawalIsTerminal!!)
        assertEquals("PROCESSING", tx.authoritativeStatus())
        assertEquals("wdr_9f8e7d6c5b4a39281706f5e4d3c2b1a0", tx.displayReference())
    }
}
