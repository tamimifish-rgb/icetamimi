package com.tamimi.naqiice

import com.tamimi.naqiice.core.ExpenseEdit
import com.tamimi.naqiice.core.parseObject
import com.tamimi.naqiice.core.validateExpenseEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ExpenseChangeTest {
    private val meal = parseObject("""{"id":"x1","category":"وجبات","amount":2000,"notes":"غداء","odometer":null,"odometer_photo_path":null}""")
    private val fuel = parseObject("""{"id":"x2","category":"وقود","amount":10000,"notes":null,"odometer":15000,"odometer_photo_path":"u/odo-x2.jpg"}""")

    private fun refused(message: String, block: () -> Unit) =
        assertEquals(message, assertThrows(IllegalStateException::class.java) { block() }.message)

    @Test fun editRules() {
        refused("لم يتغير شيء في المصروف") { validateExpenseEdit(meal, "وجبات", 2000.0, " غداء ", null) }
        refused("أدخل مبلغاً موجباً") { validateExpenseEdit(meal, "وجبات", 0.0, "غداء", null) }
        refused("أدخل مبلغاً موجباً") { validateExpenseEdit(meal, "وجبات", Double.NaN, "غداء", null) }
        refused("اختر نوع المصروف") { validateExpenseEdit(meal, " ", 2500.0, "غداء", null) }
        assertEquals(ExpenseEdit("وجبات", 2500.0, "غداء", null), validateExpenseEdit(meal, "وجبات", 2500.0, " غداء ", 123.0))
        assertEquals(ExpenseEdit("أخرى", 2000.0, null, null), validateExpenseEdit(meal, "أخرى", 2000.0, "  ", null))
    }

    @Test fun fuelNeedsReadingAndPhoto() {
        refused("أدخل قراءة عداد صحيحة") { validateExpenseEdit(fuel, "وقود", 10000.0, "", null) }
        refused("أدخل قراءة عداد صحيحة") { validateExpenseEdit(fuel, "وقود", 10000.0, "", -1.0) }
        assertEquals(ExpenseEdit("وقود", 10000.0, null, 15500.0), validateExpenseEdit(fuel, "وقود", 10000.0, "", 15500.0))
        // Fuel needs the odometer photo the expense was saved with.
        refused("صورة العداد مطلوبة للوقود؛ اطلب إلغاء المصروف وأدخله من جديد") { validateExpenseEdit(meal, "وقود", 2000.0, "غداء", 900.0) }
        // Leaving fuel drops the reading.
        assertEquals(ExpenseEdit("وجبات", 10000.0, null, null), validateExpenseEdit(fuel, "وجبات", 10000.0, "", 15000.0))
    }
}
