package com.tamimi.naqiice

import com.tamimi.naqiice.core.*
import org.junit.Assert.assertEquals
import org.junit.Test

class StatementTest {
    @Test fun openingAndTenderAcrossAdenMidnight() {
        val sales = listOf(
            parseObject("""{"id":"s","invoice_no":"T1","created_at":"2026-12-01T21:00:00Z","cash_paid":50,"credit_amount":30}"""),
            parseObject("""{"id":"b","created_at":"2026-12-01T20:59:59Z","cash_paid":0,"credit_amount":100}"""),
            parseObject("""{"id":"a","created_at":"2026-12-02T21:00:00Z","cash_paid":0,"credit_amount":60}""")
        )
        val payments = listOf(parseObject("""{"id":"p","created_at":"2026-12-02T20:59:59Z","amount":75}"""))
        val deposits = listOf(parseObject("""{"kind":"sale","id":"s","amount":20}"""),
            parseObject("""{"kind":"payment","id":"p","amount":75}"""))
        val result = customerStatement(sales, payments, deposits, "2026-12-02", "2026-12-02")
        assertEquals(100.0, result.opening, 0.0)
        assertEquals(listOf("T1", "تحصيل"), result.lines.map { it.invoice })
        assertEquals(listOf("نقدي + إيداع + آجل", "إيداع"), result.lines.map { it.method })
        assertEquals(listOf(130.0, 55.0), result.lines.map { it.balance })
        assertEquals(55.0, result.closing, 0.0)
    }

    @Test fun emptyPeriodKeepsCredit() {
        val payment = parseObject("""{"id":"p","created_at":"2026-12-01T10:00:00Z","amount":22.75}""")
        val result = customerStatement(emptyList(), listOf(payment), emptyList(), "2026-12-02", "2026-12-03")
        assertEquals(-22.75, result.closing, 0.0)
        assertEquals(0, result.lines.size)
    }
}
