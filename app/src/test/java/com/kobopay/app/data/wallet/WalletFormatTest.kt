package com.kobopay.app.data.wallet

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneOffset

class WalletFormatTest {
    @Test
    fun formatsIntegerKoboWithoutFloatingPoint() {
        assertEquals("₦0.00", formatNgn("0"))
        assertEquals("₦0.01", formatNgn("1"))
        assertEquals("₦1,234.56", formatNgn("123456"))
        assertEquals("₦9,007,199,254,740.99", formatNgn("900719925474099"))
    }

    @Test
    fun invalidAmountFailsClosed() {
        assertEquals("₦0.00", formatNgn("not-kobo"))
    }

    @Test
    fun parsesUtcTimestampAndFormatsInRequestedLocalZone() {
        val utc = formatWalletTransactionDateTime("2026-04-05T14:07:00Z", ZoneOffset.UTC)
        assertEquals("5 Apr 2026", utc.date)
        assertEquals("2:07 PM", utc.time)

        // Verify the same instant is expressed in the requested local timezone, not as UTC.
        val lagos = formatWalletTransactionDateTime(
            "2026-04-05T14:07:00Z",
            java.time.ZoneId.of("Africa/Lagos")
        )
        assertEquals("5 Apr 2026", lagos.date)
        assertEquals("3:07 PM", lagos.time)
    }

    @Test
    fun parsesExplicitOffsetAndPreservesItsInstant() {
        val utc = formatWalletTransactionDateTime("2026-04-05T14:07:00Z", ZoneOffset.UTC)
        val explicitOffset = formatWalletTransactionDateTime(
            "2026-04-05T16:07:00+02:00",
            ZoneOffset.UTC
        )
        assertEquals(utc, explicitOffset)

        val local = formatWalletTransactionDateTime(
            "2026-04-05T16:07:00+02:00",
            java.time.ZoneId.of("Africa/Lagos")
        )
        assertEquals("5 Apr 2026", local.date)
        assertEquals("3:07 PM", local.time)
    }

    @Test
    fun malformedTimestampRemainsVisibleWithoutInventingTime() {
        val formatted = formatWalletTransactionDateTime("not-a-timestamp", ZoneOffset.UTC)
        assertEquals("not-a-timestamp", formatted.date)
        assertEquals("", formatted.time)
    }
}
