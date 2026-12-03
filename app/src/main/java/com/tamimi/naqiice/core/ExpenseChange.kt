package com.tamimi.naqiice.core

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Pure rules for expense edit / cancel requests, covered by ExpenseChangeTest. The server
// (pureice_request_expense_change, backend/98-expense-changes.sql) is authoritative; these checks
// only stop requests it would refuse before they are sent.

const val FUEL = "وقود"
val EXPENSE_CHANGE_KIND_LABEL = mapOf("edit" to "طلب تعديل", "cancel" to "طلب إلغاء")

/** The corrected values of an expense edit request. */
data class ExpenseEdit(val category: String, val amount: Double, val notes: String?, val odometer: Double?)

/**
 * Checks an edit of [current] and returns it normalised (trimmed notes, no reading unless fuel),
 * or throws with the reason in Arabic.
 */
fun validateExpenseEdit(current: Row, category: String, amount: Double, notes: String, odometer: Double?): ExpenseEdit {
    val type = category.trim()
    if (type.isEmpty()) throw IllegalStateException("اختر نوع المصروف")
    if (!amount.isFinite() || amount <= 0) throw IllegalStateException("أدخل مبلغاً موجباً")
    val text = notes.trim().ifEmpty { null }
    if ((text?.length ?: 0) > 500) throw IllegalStateException("الملاحظات طويلة؛ اختصرها")
    val fuel = type == FUEL
    if (fuel) {
        if (odometer == null || !odometer.isFinite() || odometer < 0) throw IllegalStateException("أدخل قراءة عداد صحيحة")
        if (current.str("odometer_photo_path").isNullOrEmpty()) throw IllegalStateException("صورة العداد مطلوبة للوقود؛ اطلب إلغاء المصروف وأدخله من جديد")
    }
    val edit = ExpenseEdit(type, amount, text, if (fuel) odometer else null)
    val unchanged = edit.category == current.str("category") && edit.amount == current.num("amount") &&
        edit.notes == current.str("notes")?.trim()?.ifEmpty { null } && edit.odometer == current.numOrNull("odometer")
    if (unchanged) throw IllegalStateException("لم يتغير شيء في المصروف")
    return edit
}

fun ExpenseEdit.toJson(): JsonObject = buildJsonObject {
    put("category", category); put("amount", amount)
    put("notes", notes?.let { JsonPrimitive(it) } ?: JsonNull)
    put("odometer", odometer?.let { JsonPrimitive(it) } ?: JsonNull)
}
