package com.tamimi.naqiice

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.tamimi.naqiice.core.formatMoney
import com.tamimi.naqiice.ui.Screen
import org.junit.Before
import org.junit.Test

/** Debt ceilings: 100,000, or 30,000 for block-ice buyers; over it, no sale of any kind. */
class DebtLimitsScreenTest : ScreenHarness() {
    @Before fun on() { Fixture.debtLimits = true }

    private fun waitFor(text: String) =
        compose.waitUntil(30_000) { pump(); compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    private fun add(variant: Int, times: Int) {
        repeat(times) { compose.onAllNodesWithContentDescription("زيادة")[variant].performScrollTo().performClick() }
        compose.waitForIdle()
    }

    @Test fun cashSaleBlockedWhenDebtIsOverTheCeiling() {
        // d1 owes 150,000: even a cash invoice is refused.
        show(Screen.Sale("d1"))
        waitFor("سقف الدين")
        compose.onNodeWithText(formatMoney(100_000.0)).assertExists()
        add(0, 1)
        waitFor("البيع ممنوع")
        compose.onNodeWithText("حفظ الفاتورة").performScrollTo().assertIsNotEnabled()
        shot("sale-over-ceiling")
    }

    @Test fun blockIceBuyerHasTheLowerCeiling() {
        // d2 bought block ice and owes 25,000: 10,500 more on credit is over 30,000, 4,500 is not.
        show(Screen.Sale("d2"))
        waitFor("(يشتري قالب ثلج)")
        compose.onNodeWithText(formatMoney(30_000.0), substring = true).assertExists()
        add(1, 3)
        compose.onNodeWithText("آجل بالكامل").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("البيع ممنوع", substring = true).fetchSemanticsNodes().isEmpty().let { assert(it) }
        compose.onNodeWithText("حفظ الفاتورة").performScrollTo().assertIsEnabled()
        add(1, 4)
        waitFor("يتجاوز السقف ${formatMoney(30_000.0)}")
        compose.onNodeWithText("حفظ الفاتورة").performScrollTo().assertIsNotEnabled()
        shot("sale-block-ice-ceiling")
    }

    @Test fun pickerMarksCustomersOverTheCeiling() {
        show(Screen.Sale())
        waitFor("بقالة الدين")
        compose.onAllNodesWithText("! تجاوز السقف", substring = true).fetchSemanticsNodes().size.let { assert(it == 1) { "expected one, got $it" } }
        shot("sale-picker-debt")
    }

    @Test fun mapShowsDebtAndOverCeilingCounts() {
        show(Screen.CustomerMap)
        waitFor("عليه دين (2)")
        compose.onNodeWithText("تجاوز السقف (1)").assertExists()
        shot("customer-map-debt")
    }
}
