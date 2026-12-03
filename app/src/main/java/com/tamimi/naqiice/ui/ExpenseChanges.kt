package com.tamimi.naqiice.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tamimi.naqiice.core.CHANGE_STATUS_LABEL
import com.tamimi.naqiice.core.EXPENSE_CHANGE_KIND_LABEL
import com.tamimi.naqiice.core.FUEL
import com.tamimi.naqiice.core.formatDate
import com.tamimi.naqiice.core.formatMoney
import com.tamimi.naqiice.core.formatNum
import com.tamimi.naqiice.core.num
import com.tamimi.naqiice.core.numOrNull
import com.tamimi.naqiice.core.obj
import com.tamimi.naqiice.core.parseNumber
import com.tamimi.naqiice.core.str
import com.tamimi.naqiice.core.toJson
import com.tamimi.naqiice.core.validateExpenseEdit
import com.tamimi.naqiice.core.validateReason
import com.tamimi.naqiice.data.ApiError
import com.tamimi.naqiice.data.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import com.tamimi.naqiice.core.Row as DataRow

private const val EXPENSE_CHANGES = "pureice_expense_changes"
private const val EXPENSE_NOT_ENABLED = "طلبات تعديل وإلغاء المصروفات غير مفعّلة حالياً."

private fun plain(n: Double) = if (n == Math.rint(n)) n.toLong().toString() else n.toString()

// ---- manager banner -------------------------------------------------------------------

/** Number of expense requests waiting for a decision, shown to managers above every screen. */
@Composable
fun ExpenseChangeNotice() {
    val repo = LocalRepo.current
    val nav = LocalNav.current
    val supported by repo.expenseChangeSupport.collectAsState()
    val me by repo.me.collectAsState()
    val onList = nav.current == Screen.ExpenseChanges
    var waiting by remember(me?.id) { mutableIntStateOf(0) }
    LaunchedEffect(supported, me?.id, onList) {
        if (!supported || me == null) { waiting = 0; return@LaunchedEffect }
        while (true) {
            try {
                waiting = repo.api.count(EXPENSE_CHANGES, "select=id&status=eq.pending", repo.api.token())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep the last known count; the next round retries.
            }
            delay(60_000)
        }
    }
    if (waiting == 0 || onList) return
    ArrowText(
        "$waiting طلب تعديل أو إلغاء مصروف بانتظار الاعتماد", T.sm.medium.color(Ice.onWarning),
        Modifier.fillMaxWidth().background(Ice.warning).tap { nav.go(Screen.ExpenseChanges) }.padding(horizontal = 16.dp, vertical = 8.dp), center = true,
    )
}

// ---- list -----------------------------------------------------------------------------

@Composable
fun ExpenseChangesScreen() {
    val repo = LocalRepo.current
    val operation = rememberOperation()
    val toast = rememberToast()
    val me by repo.me.collectAsState()
    val supported by repo.expenseChangeSupport.collectAsState()
    var approving by remember { mutableStateOf<DataRow?>(null) }
    var rejecting by remember { mutableStateOf<String?>(null) }

    val user = me
    if (user == null || user.primaryRole == null) { NotAllowed(); return }
    if (!supported) { Empty(EXPENSE_NOT_ENABLED); return }
    val manager = user.isManager

    // Own requests for a distributor, all for a manager (the server decides which).
    val load = rememberLoaded(user.id, every = 60_000) { bearer -> repo.api.select(EXPENSE_CHANGES, "select=*&order=created_at.desc&limit=200", bearer) }
    val names = rememberLoaded(user.id) { bearer ->
        try {
            repo.api.select("profiles", "select=id,full_name", bearer).mapNotNull { r -> r.str("id")?.let { it to (r.str("full_name") ?: "") } }.toMap()
        } catch (e: ApiError) { emptyMap() } catch (e: IOException) { emptyMap() }
    }
    fun who(id: String?) = id?.let { names.data?.get(it) } ?: ""

    fun review(id: String, status: String, note: String?) = operation.run {
        repo.api.rpc(
            "pureice_review_expense_change",
            buildJsonObject { put("p_id", id); put("p_status", status); put("p_note", note?.let { JsonPrimitive(it) } ?: JsonNull) },
            repo.api.token(),
        )
        toast(if (status == "approved") "تم اعتماد الطلب" else "تم رفض الطلب")
        load.reload()
        repo.scope.launch { repo.syncNow() }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PageTitle("طلبات تعديل وإلغاء المصروفات", spacing = 12.dp)
        val data = load.data
        val rows = data.orEmpty().sortedWith(compareByDescending<DataRow> { it.str("status") == "pending" }.thenByDescending { it.str("created_at") ?: "" })
        if (load.error != null) LoadError("تعذّر تحميل الطلبات: ${load.error}", load.reload)
        else if (data == null) Empty("جارٍ التحميل…")
        else if (rows.isEmpty()) Empty(if (manager) "لا توجد طلبات." else "لم ترسل أي طلب. اضغط على المصروف في شاشة «المصروفات» لطلب تعديله أو إلغائه.")
        else rows.forEach { c ->
            val changeId = c.str("id") ?: return@forEach
            val old = c.obj("snapshot")
            val status = c.str("status")
            val edit = c.obj("replacement")?.takeIf { c.str("kind") == "edit" }
            Column(Modifier.fillMaxWidth().box(Radius.xl2, shadow = true).padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("${old?.str("category") ?: "مصروف"} · ${formatMoney(old?.num("amount"))}", style = T.base.bold)
                        Text(who(c.str("requested_by")).let { if (it.isNotEmpty()) "$it · " else "" } + formatDate(c.str("created_at")), style = T.xs.muted)
                    }
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (c.str("kind") == "cancel") Chip(EXPENSE_CHANGE_KIND_LABEL["cancel"]!!, Ice.destructive.copy(alpha = 0.1f), Ice.destructive)
                        else Chip(EXPENSE_CHANGE_KIND_LABEL["edit"]!!, Ice.secondary)
                        StatusChip(status)
                    }
                }
                Banner(Ice.muted, Modifier.padding(top = 8.dp), radius = Radius.lg, padding = 8.dp) { Text("السبب: ${c.str("reason") ?: ""}") }
                Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ExpenseBox(if (status == "approved") (if (edit == null) "المصروف الملغى" else "قبل التعديل") else "المصروف الحالي", Ice.border, old)
                    if (edit != null) ExpenseBox(if (status == "approved") "بعد التعديل" else "التعديل المطلوب", Ice.primary.copy(alpha = 0.4f), edit)
                }
                if (status != "pending") {
                    val tone = if (status == "rejected") Ice.destructive else Ice.foreground
                    Text("${if (status == "approved") "اعتمده" else "رفضه"} ${who(c.str("reviewed_by"))} · ${formatDate(c.str("reviewed_at"))}", Modifier.padding(top = 8.dp), style = T.sm.color(tone))
                    c.str("review_note")?.takeIf { it.isNotEmpty() }?.let { Text("ملاحظة: $it", style = T.sm.color(tone)) }
                }
                if (manager && status == "pending") Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn("اعتماد", { approving = c }, Modifier.weight(1f), enabled = !operation.busy, height = 48.dp)
                    Btn("رفض", { rejecting = changeId }, Modifier.weight(1f), Variant.Destructive, enabled = !operation.busy, height = 48.dp)
                }
            }
        }
    }

    approving?.let { c ->
        AlertDialog(
            onDismissRequest = { approving = null },
            text = { Text(if (c.str("kind") == "cancel") "اعتماد الطلب يحذف المصروف نهائياً. متابعة؟" else "اعتماد الطلب يعدّل المصروف بالقيم المطلوبة. متابعة؟") },
            confirmButton = { TextButton({ approving = null; c.str("id")?.let { review(it, "approved", null) } }) { Text("موافق") } },
            dismissButton = { TextButton({ approving = null }) { Text("إلغاء") } },
        )
    }
    rejecting?.let { changeId ->
        ReasonDialog("سبب الرفض (يظهر للموزع)", "موافق", { rejecting = null }) { note -> rejecting = null; review(changeId, "rejected", note) }
    }
}

@Composable
private fun StatusChip(status: String?) = when (status) {
    "approved" -> Chip(CHANGE_STATUS_LABEL[status] ?: "", Ice.success.copy(alpha = 0.15f), Ice.success)
    "rejected" -> Chip(CHANGE_STATUS_LABEL[status] ?: "", Ice.destructive.copy(alpha = 0.1f), Ice.destructive)
    else -> Chip(CHANGE_STATUS_LABEL[status] ?: "", Ice.warning.copy(alpha = 0.3f))
}

/** An expense's type, amount, odometer reading and notes in a titled box. */
@Composable
private fun ExpenseBox(title: String, border: Color, e: DataRow?) {
    Column(Modifier.fillMaxWidth().box(Radius.lg, null, border).padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, Modifier.padding(bottom = 2.dp), style = T.sm.bold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(e?.str("category") ?: "", style = T.sm)
            Text(formatMoney(e?.num("amount")), style = T.sm.bold)
        }
        e?.numOrNull("odometer")?.let { Text("قراءة العداد: ${formatNum(it)} كم", style = T.xs) }
        e?.str("notes")?.takeIf { it.isNotBlank() }?.let { Text("ملاحظات: $it", style = T.xs.muted) }
    }
}

// ---- request form ---------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExpenseChangeScreen(id: String) {
    val repo = LocalRepo.current
    val nav = LocalNav.current
    val operation = rememberOperation()
    val toast = rememberToast()
    val snap by repo.snapshot.collectAsState()
    val me by repo.me.collectAsState()
    val online by repo.online.collectAsState()
    val supported by repo.expenseChangeSupport.collectAsState()

    val waitingOnPhone = snap.pending.any { it.kind == "expense" && it.id == id }
    val local = snap.day.expenses.firstOrNull { it.str("id") == id }
    var remote by remember(id) { mutableStateOf<DataRow?>(null) }
    var requests by remember(id) { mutableStateOf<List<DataRow>?>(null) }
    var loadError by remember(id) { mutableStateOf<String?>(null) }
    LaunchedEffect(id, supported, local == null) {
        if (!supported) return@LaunchedEffect
        try {
            val bearer = repo.api.token()
            if (local == null) remote = repo.api.maybeSingle("expenses", "select=*&id=eq.$id", bearer)
            requests = repo.api.select(EXPENSE_CHANGES, "select=*&expense_id=eq.$id&order=created_at.desc", bearer)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = e.userMessage("تعذّر التحميل")
        }
    }
    val expense = local ?: remote

    var cancel by remember { mutableStateOf(false) }
    var category by remember { mutableStateOf<String?>(null) }
    var amount by remember { mutableStateOf("") }
    var odometer by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    // The form starts as a copy of the expense, once.
    LaunchedEffect(expense != null) {
        if (expense == null || category != null) return@LaunchedEffect
        category = expense.str("category") ?: EXPENSE_CATEGORIES.first()
        amount = plain(expense.num("amount"))
        odometer = expense.numOrNull("odometer")?.let(::plain) ?: ""
        notes = expense.str("notes") ?: ""
    }

    val user = me
    if (!supported) { Empty(EXPENSE_NOT_ENABLED); return }
    if (waitingOnPhone) { Empty("هذا المصروف لم يُرفع بعد. انتظر المزامنة ثم اطلب تعديله."); return }
    if (expense == null) { Empty(loadError ?: "جارٍ تحميل المصروف…"); return }
    val tripId = expense.str("trip_id")
    when {
        expense.str("created_by") != user?.id && user?.isManager != true -> { Empty("المصروف يخص حساباً آخر."); return }
        tripId == null || tripId != snap.tripId || snap.trip?.str("status") != "open" || snap.closingSent ->
            { Empty("الحملة مغلقة أو أُرسل إغلاقها؛ لا يمكن طلب تعديل أو إلغاء المصروف."); return }
    }
    val waiting = requests?.firstOrNull { it.str("status") == "pending" }
    val lastRejected = requests?.firstOrNull()?.takeIf { it.str("status") == "rejected" }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageTitle("طلب تعديل أو إلغاء مصروف")
        IceCard { ExpenseBox("المصروف الحالي · ${formatDate(expense.str("created_at"))}", Color.Transparent, expense) }
        if (waiting != null) {
            Banner(Ice.warning.copy(alpha = 0.3f), Modifier.tap { nav.go(Screen.ExpenseChanges) }) {
                Text("${EXPENSE_CHANGE_KIND_LABEL[waiting.str("kind")] ?: "طلب"} لهذا المصروف بانتظار المشرف.")
            }
            return@Column
        }
        lastRejected?.let { r ->
            Banner(Ice.destructive.copy(alpha = 0.1f), radius = Radius.lg, padding = 8.dp) {
                Text("رُفض الطلب السابق" + (r.str("review_note")?.let { ": $it" } ?: ""), style = T.sm.color(Ice.destructive))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("تعديل المصروف", { cancel = false }, Modifier.weight(1f), if (!cancel) Variant.Default else Variant.Outline, height = 44.dp)
            Btn("إلغاء المصروف", { cancel = true }, Modifier.weight(1f), if (cancel) Variant.Destructive else Variant.Outline, height = 44.dp)
        }
        if (!cancel) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                EXPENSE_CATEGORIES.forEach { c ->
                    val on = category == c
                    Box(Modifier.box(100.dp, if (on) Ice.primary else Ice.card, if (on) Ice.primary else Ice.border).tap { category = c }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text(c, style = T.sm.color(if (on) Ice.onPrimary else Ice.foreground))
                    }
                }
            }
            Field(amount, { amount = it }, "المبلغ", numeric = true, large = true)
            if (category == FUEL) Field(odometer, { odometer = it }, "قراءة عداد الشاحنة (كم)", numeric = true)
            Field(notes, { notes = it }, "ملاحظات")
            Text("الصور لا تتغير بالتعديل. إن كانت الصورة خطأ فاطلب إلغاء المصروف وأدخله من جديد.", style = T.xs.muted)
        }
        Column {
            Text("سبب الطلب (يظهر للمشرف)", style = T.sm.muted.copy(lineHeight = 24.sp))
            TextArea(reason, { reason = it.take(500) }, placeholder = if (cancel) "مثال: سُجل المصروف مرتين" else "مثال: المبلغ الصحيح ٥٬٠٠٠", height = 96.dp)
        }
        Text(
            (if (cancel) "يبقى المصروف محسوباً حتى يعتمد المشرف الطلب، ثم يُحذف." else "يبقى المصروف كما هو حتى يعتمد المشرف الطلب، ثم يُعدَّل.") +
                " لا يمكن إرسال إغلاق الحملة قبل مراجعة الطلب.",
            style = T.xs.muted,
        )
        if (!online) Banner(Ice.warning.copy(alpha = 0.3f), radius = Radius.lg, padding = 8.dp) {
            Text("إرسال الطلب يحتاج اتصالاً بالإنترنت.", Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        }
        Btn(
            if (cancel) "إرسال طلب الإلغاء" else "إرسال طلب التعديل",
            {
                operation.run { requestId ->
                    if (user == null) throw Notice("سجّل الدخول أولاً")
                    if (!online) throw Notice("إرسال الطلب يحتاج اتصالاً بالإنترنت")
                    val why = validateReason(reason)
                    val request = buildJsonObject {
                        put("id", requestId); put("expense_id", id); put("kind", if (cancel) "cancel" else "edit"); put("reason", why)
                        if (!cancel) {
                            val reading = odometer.takeIf { it.isNotBlank() }?.let(::parseNumber)
                            put("replacement", validateExpenseEdit(expense, category ?: "", parseNumber(amount), notes, reading).toJson())
                        }
                    }
                    if (repo.api.currentUserId() != user.id) throw Notice("تغير الحساب؛ أعد المحاولة")
                    repo.api.rpc("pureice_request_expense_change", buildJsonObject { put("p_request", request) }, repo.api.token())
                    toast("أُرسل الطلب للمشرف")
                    repo.scope.launch { repo.syncNow() }
                    nav.replace(Screen.ExpenseChanges)
                }
            },
            Modifier.fillMaxWidth(), if (cancel) Variant.Destructive else Variant.Default,
            !operation.busy && online && reason.isNotBlank(), height = 56.dp, style = T.lg.medium,
        )
    }
}
