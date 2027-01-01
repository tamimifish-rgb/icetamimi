package com.tamimi.naqiice

import com.tamimi.naqiice.core.*
import org.junit.Assert.assertEquals
import org.junit.Test

class StatementTest {
    @Test fun openingAndTenderAcrossAdenMidnight() {
        val sales = listOf(
            parseObject("""{"id":"s","created_by":"worker","sale_items":[{"variant_id":"v","qty":3},{"variant_id":"w","qty":4}],"created_at":"2026-12-01T21:00:00Z","cash_paid":50,"credit_amount":30}"""),
            parseObject("""{"id":"b","created_at":"2026-12-01T20:59:59Z","cash_paid":0,"credit_amount":100}"""),
            parseObject("""{"id":"a","created_at":"2026-12-02T21:00:00Z","cash_paid":0,"credit_amount":60}""")
        )
        val payments = listOf(parseObject("""{"id":"p","created_at":"2026-12-02T20:59:59Z","amount":75}"""))
        val deposits = listOf(parseObject("""{"kind":"sale","id":"s","amount":20}"""),
            parseObject("""{"kind":"payment","id":"p","amount":75}"""))
        val result = customerStatement(sales, payments, deposits, "2026-12-02", "2026-12-02", mapOf("worker" to "محمد"), mapOf("v" to "ثلج", "w" to "ماء"))
        assertEquals(100.0, result.opening, 0.0)
        assertEquals("محمد", result.lines.first().distributor)
        val rows = result.pages().single()
        assertEquals(listOf("ثلج","ماء","تحصيل"), rows.map { it.item.name })
        assertEquals(listOf(3.0,4.0,null), rows.map { it.item.quantity })
        assertEquals(listOf(false,true,true), rows.map { it.last })
        assertEquals(listOf("نقدي + إيداع + آجل", "إيداع"), result.lines.map { it.method })
        assertEquals(listOf(130.0, 55.0), result.lines.map { it.balance })
        assertEquals(listOf(null, 75.0), result.lines.map { it.collectionAmount })
        assertEquals(55.0, result.closing, 0.0)
    }

    @Test fun emptyPeriodKeepsCredit() {
        val payment = parseObject("""{"id":"p","created_at":"2026-12-01T10:00:00Z","amount":22.75}""")
        val result = customerStatement(emptyList(), listOf(payment), emptyList(), "2026-12-02", "2026-12-03")
        assertEquals(-22.75, result.closing, 0.0)
        assertEquals(0, result.lines.size)
    }
    @Test fun amountInWords() {
        assertEquals("صفر ريال يمني فقط لا غير", riyalWords(0.0))
        assertEquals("لصالح العميل ألفان وثلاثمائة وخمسة وعشرون ريال يمني وخمسون فلسًا فقط لا غير", riyalWords(-2325.50))
        assertEquals("خمسة آلاف ريال يمني فقط لا غير", riyalWords(5000.0))
    }

    @Test fun longSalePostsBalanceOnce() {
        val line = StatementLine("أحمد", List(20) { StatementItem("ثلج", 1.0) }, "", "", "آجل", 200.0)
        val pages = Statement(0.0, listOf(line)).pages()
        assertEquals(listOf(18, 2), pages.map { it.size })
        assertEquals(1, pages.flatten().count { it.last })
    }
    @Test fun directoryIncludesOtherDistributorsAndCollections() {
        val statement = directoryStatement(parseObject("""{"opening":20,"lines":[
          {"kind":"sale","distributor":"علي","created_at":"2026-12-02T10:00:00Z","items":[{"name":"ثلج","qty":4}],"credit":60,"balance":80},
          {"kind":"payment","distributor":"محمد","created_at":"2026-12-02T11:00:00Z","cash":10,"balance":70},
          {"kind":"payment","created_at":"2026-12-02T12:00:00Z","cash":0,"deposit":25,"balance":45}]}"""))
        assertEquals(listOf("علي", "محمد", "—"), statement.lines.map { it.distributor })
        assertEquals(listOf(null, 10.0, 25.0), statement.lines.map { it.collectionAmount })
        assertEquals("إيداع", statement.lines.last().method)
        assertEquals(45.0, statement.closing, 0.0)
        assertEquals("تحصيل", statement.lines.last().items.single().name)
    }
}
