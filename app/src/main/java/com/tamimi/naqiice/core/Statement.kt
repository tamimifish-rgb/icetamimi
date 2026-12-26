package com.tamimi.naqiice.core

import kotlin.math.roundToLong

data class StatementItem(val name: String, val quantity: Double?)
data class StatementLine(val distributor: String, val items: List<StatementItem>, val date: String, val time: String, val method: String, val balance: Double, val collectionAmount: Double? = null)
data class Statement(val opening: Double, val lines: List<StatementLine>, val currentOnly: Boolean = false) {
    val closing get() = lines.lastOrNull()?.balance ?: opening
}

fun customerStatement(sales: List<Row>, payments: List<Row>, deposits: List<Row>, from: String, to: String,
                      people: Map<String, String> = emptyMap(), variants: Map<String, String> = emptyMap()): Statement {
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
        val items = if (sale) row.rows("sale_items").map {
            StatementItem(variants[it.str("variant_id")] ?: "صنف غير معروف", it.numOrNull("qty"))
        }.ifEmpty { listOf(StatementItem("—", null)) } else listOf(StatementItem("تحصيل", null))
        lines += StatementLine(people[row.str("created_by")] ?: "—", items, day, adenTime(ts), method, balance / 100.0,
            collectionAmount = if (sale) null else paid)
    }
    return Statement(opening / 100.0, lines)
}

private val units = listOf("", "واحد", "اثنان", "ثلاثة", "أربعة", "خمسة", "ستة", "سبعة", "ثمانية", "تسعة")
private val tens = listOf("", "عشرة", "عشرون", "ثلاثون", "أربعون", "خمسون", "ستون", "سبعون", "ثمانون", "تسعون")
private val hundreds = listOf("", "مائة", "مائتان", "ثلاثمائة", "أربعمائة", "خمسمائة", "ستمائة", "سبعمائة", "ثمانمائة", "تسعمائة")
private val scales = listOf("", "ألف", "مليون", "مليار", "تريليون", "كوادريليون")
private val plurals = listOf("", "آلاف", "ملايين", "مليارات", "تريليونات", "كوادريليونات")

private fun underThousand(n: Int): String {
    val r = n % 100
    val tail = when (r) {
        in 0..9 -> units[r]
        10 -> "عشرة"
        11 -> "أحد عشر"
        12 -> "اثنا عشر"
        in 13..19 -> units[r % 10] + " عشر"
        else -> listOf(units[r % 10], tens[r / 10]).filter { it.isNotEmpty() }.joinToString(" و")
    }
    return listOf(hundreds[n / 100], tail).filter { it.isNotEmpty() }.joinToString(" و")
}

private fun countWords(value: Long): String {
    if (value == 0L) return "صفر"
    val groups = mutableListOf<String>()
    var rest = value
    var i = 0
    while (rest > 0) {
        val n = (rest % 1000).toInt()
        if (n > 0) groups += when {
            i == 0 -> underThousand(n)
            n == 1 -> scales[i]
            n == 2 -> scales[i] + "ان"
            n == 200 -> "مائتا " + scales[i]
            n % 100 in 3..10 -> underThousand(n) + " " + plurals[i]
            else -> underThousand(n) + " " + scales[i]
        }
        rest /= 1000
        i++
    }
    return groups.asReversed().joinToString(" و")
}

fun riyalWords(amount: Double): String {
    val cents = (kotlin.math.abs(amount) * 100).roundToLong()
    val whole = cents / 100
    val part = cents % 100
    val main = when (whole) {
        1L -> "ريال يمني واحد"
        2L -> "ريالان يمنيان"
        in 3L..10L -> countWords(whole) + " ريالات يمنية"
        else -> countWords(whole) + " ريال يمني"
    }
    val fraction = when (part) {
        0L -> ""
        1L -> " وفلس واحد"
        2L -> " وفلسان"
        in 3L..10L -> " و" + countWords(part) + " فلوس"
        else -> " و" + countWords(part) + " فلسًا"
    }
    return (if (amount < 0) "لصالح العميل " else "") + main + fraction + " فقط لا غير"
}

data class StatementRow(val line: StatementLine, val item: StatementItem, val last: Boolean)

// Keep each sale together where possible, posting its balance only after its last item.
fun Statement.pages(): List<List<StatementRow>> {
    val result = mutableListOf<MutableList<StatementRow>>(mutableListOf())
    for (line in lines) {
        if (result.last().isNotEmpty() && result.last().size + line.items.size > 18) result.add(mutableListOf())
        line.items.forEachIndexed { i, item ->
            if (result.last().size == 18) result.add(mutableListOf())
            result.last().add(StatementRow(line, item, i == line.items.lastIndex))
        }
    }
    return result
}

fun directoryStatement(data: Row): Statement {
    require(data["lines"] is kotlinx.serialization.json.JsonArray)
    return Statement(requireNotNull(data.numOrNull("opening")), data.rows("lines").map { row ->
        val ts = row.str("created_at")
        val payment = row.str("kind") == "payment"
        val items = if (payment) listOf(StatementItem("تحصيل", null))
            else row.rows("items").map { StatementItem(it.str("name") ?: "—", it.numOrNull("qty")) }
                .ifEmpty { listOf(StatementItem("—", null)) }
        val method = buildList {
            if (row.num("cash") > 0) add("نقدي")
            if (row.num("deposit") > 0) add("إيداع")
            if (row.num("credit") > 0) add("آجل")
        }.joinToString(" + ").ifEmpty { "—" }
        StatementLine(row.str("distributor") ?: "—", items, adenDayOf(ts), adenTime(ts), method,
            requireNotNull(row.numOrNull("balance")),
            collectionAmount = if (payment) row.num("cash") + row.num("deposit") else null)
    })
}
