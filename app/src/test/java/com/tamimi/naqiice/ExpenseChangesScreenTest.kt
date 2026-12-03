package com.tamimi.naqiice

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.tamimi.naqiice.ui.Screen
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Expense edit and cancel requests: the distributor asks, a supervisor approves or rejects. */
class ExpenseChangesScreenTest : ScreenHarness() {
    @Before fun on() { Fixture.expenseChanges = true }

    private fun waitFor(text: String) =
        compose.waitUntil(30_000) { pump(); compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    private fun sent(function: String): String {
        compose.waitUntil(30_000) { pump(); Fixture.writes.any { function in it } }
        return Fixture.writes.last { function in it }
    }

    @Test fun distributorAsksToCorrectAnAmount() {
        show(Screen.ExpenseChange("x1"))
        waitFor("المصروف الحالي")
        compose.onNodeWithText("2000").performTextReplacement("2500")
        compose.onAllNodes(hasSetTextAction()).onLast().performTextReplacement("المبلغ الصحيح 2500")
        compose.waitForIdle()
        shot("expense-change-edit")
        compose.onNodeWithText("إرسال طلب التعديل").performScrollTo().performClick()
        val call = sent("pureice_request_expense_change")
        assertTrue(call, "\"expense_id\":\"x1\"" in call && "\"kind\":\"edit\"" in call && "\"amount\":2500" in call && "\"notes\":\"غداء\"" in call)
        waitFor("طلبات تعديل وإلغاء المصروفات")
    }

    @Test fun cancelNeedsAReason() {
        show(Screen.ExpenseChange("x1"))
        waitFor("المصروف الحالي")
        compose.onNodeWithText("إلغاء المصروف").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("إرسال طلب الإلغاء").performScrollTo().assertIsNotEnabled()
        compose.onAllNodes(hasSetTextAction()).onLast().performTextReplacement("سُجل مرتين")
        compose.onNodeWithText("إرسال طلب الإلغاء").performScrollTo().assertIsEnabled().performClick()
        val call = sent("pureice_request_expense_change")
        assertTrue(call, "\"kind\":\"cancel\"" in call && "replacement" !in call)
    }

    @Test fun waitingRequestsAreMarked() {
        show(Screen.Expenses)
        waitFor("طلب بانتظار المشرف")
        shot("expenses-with-request")
        compose.onNodeWithText("فطور", substring = true).performScrollTo().performClick()
        waitFor("طلب إلغاء لهذا المصروف بانتظار المشرف")
    }

    @Test fun lastRejectionIsShown() {
        show(Screen.ExpenseChange("x2"))
        waitFor("رُفض الطلب السابق: القراءة صحيحة")
        // A fuel expense offers its odometer reading for correction.
        compose.onNodeWithText("15000").assertExists()
    }

    @Test fun closingWarnsAboutWaitingRequests() {
        show(Screen.Closing)
        waitFor("طلب تعديل أو إلغاء مصروف بانتظار المشرف")
    }

    @Test fun supervisorApproves() {
        show(Screen.ExpenseChanges, "supervisor")
        waitFor("سُجل مرتين")
        waitFor("رفضه")
        shot("expense-changes-supervisor")
        compose.onNodeWithText("اعتماد").performScrollTo().performClick()
        waitFor("يحذف المصروف نهائياً")
        compose.onNodeWithText("موافق").performClick()
        val approve = sent("pureice_review_expense_change")
        assertTrue(approve, "\"p_id\":\"ch1\"" in approve && "\"p_status\":\"approved\"" in approve)
    }

    @Test fun supervisorRejectionAsksForAReason() {
        show(Screen.ExpenseChanges, "supervisor")
        waitFor("سُجل مرتين")
        // The prompt's blinking cursor never lets Compose settle: step the clock by hand.
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("رفض").performScrollTo().performClick()
        repeat(6) { compose.mainClock.advanceTimeBy(32); pump() }
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue("the prompt did not open", dialog != null && dialog.isShowing)
        compose.runOnUiThread { (dialog as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        repeat(3) { compose.mainClock.advanceTimeBy(32); pump() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertTrue(Fixture.writes.none { "pureice_review_expense_change" in it })
    }

    @Test fun supervisorSeesTheBanner() {
        show(Screen.Trips, "supervisor")
        waitFor("طلب تعديل أو إلغاء مصروف بانتظار الاعتماد")
    }
}
