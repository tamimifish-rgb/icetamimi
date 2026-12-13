package com.tamimi.naqiice.core

import kotlin.math.roundToLong

data class StatementLine(val invoice: String, val date: String, val time: String, val method: String, val balance: Double)
data class Statement(val opening: Double, val lines: List<StatementLine>) {
    val closing get() = lines.lastOrNull()?.balance ?: opening
}

fun customerStatement(sales: List<Row>, payments: List<Row>, deposits: List<Row>, from: String, to: String): Statement {
    require(from <= to)
    val tender = deposits.associate { (it.str("kind") to it.str("id")) to it.num("amount") }
    val lines = mutableListOf<StatementLine>()
    var balance = 0L
    var opening = 0L
    val events = sales.map { it to "sale" } + payments.map { it to "payment" }
    for ((row, kind) in events.sortedWith(compareBy({ requireNotNull(parseIso(it.first.str("created_at"))) }, { it.first.str("id") }))) {
        val ts = row.str("created_at")
        val day = adenDayOf(ts)
        require(day.isNotEmpty())
        if (day > to) break
        val sale = kind == "sale"
        val paid = requireNotNull(row.numOrNull(if (sale) "cash_paid" else "amount"))
        val credit = if (sale) requireNotNull(row.numOrNull("credit_amount")) else 0.0
        balance += ((if (sale) credit else -paid) * 100).roundToLong()
        if (day < from) {
            opening = balance
            continue
        }
        val deposit = tender[kind to row.str("id")] ?: 0.0
        val method = buildList {
            if (paid > deposit) add("نقدي")
            if (deposit > 0) add("إيداع")
            if (credit > 0) add("آجل")
        }.joinToString(" + ").ifEmpty { "—" }
        lines += StatementLine(if (sale) row.str("invoice_no") ?: "—" else "تحصيل", day, adenTime(ts), method, balance / 100.0)
    }
    return Statement(opening / 100.0, lines)
}
