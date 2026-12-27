package com.tamimi.naqiice.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.tamimi.naqiice.core.*
import kotlinx.serialization.json.*
import com.tamimi.naqiice.data.Backend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private data class Task(val key: String, val title: String, val km: Int?, val days: Int?)
private val fuelOptions = listOf("diesel" to "ديزل", "petrol" to "بترول")
private val defaults = listOf(
    Task("wash", "غسيل السيارة", null, 5),
    Task("oil", "زيت المحرك", 5000, 90),
    Task("oil_filter", "فلتر الزيت", 5000, 90),
    Task("air", "فلتر الهواء", 10000, 180),
    Task("fuel", "فلتر الوقود", 10000, 180),
    Task("brakes", "فحص الفرامل", 10000, 180),
    Task("tyres", "فحص الإطارات", 5000, 90),
    Task("gear", "زيت الجير", 40000, 365),
    Task("cooling", "فحص التبريد", null, 90),
    Task("battery", "فحص البطارية", null, 180),
    Task("grease", "التشحيم", 5000, 90),
    Task("box", "صندوق الثلج والعزل", null, 30)
)

private fun JsonObject.taskKeys() = getValue("tasks").jsonArray.map { it.jsonPrimitive.content }

private fun periodicArgs(truck: String, op: String, fields: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
    put("p_truck", truck)
    put("p_request", buildJsonObject { put("op", op); fields() })
}

@Composable
fun PeriodicCare(truck: String, manager: Boolean, compact: Boolean = false) {
    key(truck) { PeriodicPanel(truck, manager, compact) }
}

@Composable
private fun PeriodicPanel(truck: String, manager: Boolean, compact: Boolean) {
    val repo = LocalRepo.current
    val operation = rememberOperation()
    val toast = rememberToast()
    val load = rememberLoaded(truck, every = 120000L) { bearer ->
        repo.api.rpc("pureice_periodic", periodicArgs(truck, "read"), bearer).jsonObject
    }
    val data = load.data
    if (load.error != null) {
        Text("تعذّر تحديث الصيانة الدورية", style = T.sm.muted)
        SmallBtn("إعادة المحاولة", load.reload)
        return
    }
    if (data == null) return
    val settings = data.obj("settings")
    val fuel = settings?.str("fuel")
    val blocked = settings?.bool("blocked") == true
    val work = data.rows("work")
    val approved = work.filter { it.str("status") == "approved" }
    val tasks = defaults.map { task ->
        val plan = settings?.obj("intervals")?.obj(task.key)
        val title = if (task.key == "fuel" && fuel == "diesel") "فلتر الديزل" else task.title
        if (plan == null) task.copy(title = title)
        else Task(task.key, title, plan.numOrNull("km")?.toInt(), plan.numOrNull("days")?.toInt())
    }
    val km = data.numOrNull("km")
    val today = adenDay()
    val alerts = tasks.map { task ->
        val last = approved.firstOrNull { task.key in it.taskKeys() }
        val date = last?.str("done")
        val distance = last?.numOrNull("km")
        val leftDays = if (date != null && task.days != null) daysBetween(today, shiftDay(date, task.days)) else null
        val leftKm = if (distance != null && task.km != null && km != null) distance + task.km - km else null
        val state = when {
            last == null -> "يلزم تسجيل آخر تنفيذ"
            (leftDays ?: 1) < 0 || (leftKm ?: 1.0) < 0 -> "متأخر"
            leftDays == 0L || leftKm == 0.0 -> "مستحق"
            serviceState(task.km, task.days, distance, date, km, today) == ServiceState.Soon -> "قريب"
            else -> "ضمن الخطة"
        }
        val due = listOfNotNull(
            task.km?.let { if (distance == null) "كل $it كم" else "عند ${formatNum(distance + it)} كم" },
            task.days?.let { if (date == null) if (it == 5) "كل 5 أيام" else "كل $it يوم" else shiftDay(date, it) }
        ).joinToString(" أو ")
        Triple(task, state, due)
    }
    val warnings = alerts.filter { it.second in listOf("متأخر", "مستحق", "قريب") }
    val pending = work.filter { it.str("status") == "pending" }
    var expanded by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    fun save(op: String, photo: String? = null, fields: JsonObjectBuilder.() -> Unit) = operation.run {
        val bearer = repo.api.token()
        val path = photo?.let {
            val uid = repo.me.value?.id ?: throw Notice("سجّل الدخول")
            val remote = "$uid/care-${java.util.UUID.nameUUIDFromBytes(it.toByteArray())}.jpg"
            val bytes = withContext(Dispatchers.IO) { File(it).readBytes() }
            repo.api.upload(Backend.RECEIPT_BUCKET, remote, bytes, "image/jpeg", bearer)
            remote
        }
        repo.api.rpc("pureice_periodic", periodicArgs(truck, op) {
            fields()
            if (path != null) put("receipt", path)
        }, bearer)
        toast(if (op == "record" && !manager) "أُرسل العمل للاعتماد" else "تم الحفظ")
        dialog = ""
        load.reload()
    }
    if (blocked) Text("السيارة موقوفة للصيانة", style = T.base.bold.color(Ice.destructive))
    warnings.forEach { (task, state, due) ->
        Text("${task.title} · $state · $due", style = T.sm.bold.color(if (state == "قريب") Ice.onWarning else Ice.destructive))
    }
    data.numOrNull("start_km")?.let { Text("عداد بداية الرحلة · ${formatNum(it)} كم", style = T.sm.muted) }
    if (compact) {
        if (warnings.isNotEmpty() || approved.isEmpty()) {
            val nav = LocalNav.current
            SmallBtn("الصيانة الدورية والغسيل", { nav.go(Screen.Maintenance) })
        }
        return
    }
    if (pending.isNotEmpty()) Text("بانتظار الاعتماد · ${pending.size}", style = T.sm.bold)
    SmallBtn(if (expanded) "إخفاء الصيانة الدورية" else "الصيانة الدورية والغسيل", { expanded = !expanded }, Modifier.fillMaxWidth())
    if (!expanded) return
    if (manager) {
        Select(fuelOptions, fuel, placeholder = "حدّد نوع الوقود") { value ->
            save("fuel") { put("fuel", value) }
        }
        SmallBtn(if (blocked) "السماح باعتماد التحميل" else "إيقاف اعتماد التحميل للصيانة", { dialog = "block" }, variant = Variant.Outline)
    }
    Text("العداد الحالي · ${km?.let { formatNum(it) } ?: "غير مسجل"} كم", style = T.sm)
    SmallBtn("تسجيل أعمال الصيانة", { dialog = "record" }, Modifier.fillMaxWidth())
    alerts.forEach { (task, state, due) ->
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${task.title} · $state", style = T.sm.bold)
            Text(due, style = T.sm.muted)
            if (manager && task.key != "wash") SmallBtn("تعديل الفترة", { dialog = task.key }, variant = Variant.Outline)
        }
    }
    Text("التكلفة المعتمدة · ${formatMoney(approved.sumOf { it.num("cost") })}", style = T.base.bold)
    var all by remember { mutableStateOf(false) }
    val history = work.filter { it.str("status") != "pending" }
    for (job in pending + if (all) history else history.take(5)) {
        val titles = tasks.filter { it.key in job.taskKeys() }.joinToString("، ") { it.title }
        val status = when (job.str("status")) { "approved" -> "معتمد"; "pending" -> "بانتظار الاعتماد"; else -> "مرفوض" }
        Text("$titles · $status", style = T.sm.bold)
        Text("${job.str("done")} · ${formatNum(job.num("km"))} كم · ${formatMoney(job.num("cost"))}", style = T.sm)
        job.str("note")?.let { Text(it, style = T.sm.muted) }
        if (manager || job.str("author") == repo.me.value?.id) DepositSlipButton(job.str("receipt"), "صورة فاتورة الصيانة")
        if (manager && job.str("status") == "pending") Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallBtn("اعتماد", { save("approved") { put("id", job.str("id")) } }, enabled = !operation.busy)
            SmallBtn("رفض", { save("rejected") { put("id", job.str("id")) } }, variant = Variant.Outline, enabled = !operation.busy)
        }
    }
    if (history.size > 5) SmallBtn(if (all) "اختصار السجل" else "كل السجل", { all = !all })
    val close = { if (!operation.busy) dialog = "" }
    when (dialog) {
        "block" -> FormDialog(if (blocked) "السماح بالتحميل مجددًا؟" else "إيقاف اعتماد التحميل لهذه السيارة؟", close) {
            SmallBtn("تأكيد", { save("block") { put("blocked", !blocked) } }, enabled = !operation.busy)
        }
        "record" -> FormDialog("تسجيل أعمال الصيانة", close) {
            val id = remember { java.util.UUID.randomUUID().toString() }
            var selected by remember { mutableStateOf(setOf<String>()) }
            var reading by remember { mutableStateOf("") }
            var date by remember { mutableStateOf(today) }
            var cost by remember { mutableStateOf("") }
            var photo by remember { mutableStateOf<String?>(null) }
            var note by remember { mutableStateOf("") }
            tasks.forEach { task ->
                val on = task.key in selected
                SmallBtn((if (on) "✓ " else "") + task.title, {
                    selected = if (on) selected - task.key else selected + task.key
                }, Modifier.fillMaxWidth(), if (on) Variant.Default else Variant.Outline)
            }
            if (manager) DateField(date) { date = it }
            Field(reading, { reading = it }, "العداد عند التنفيذ (كم)", numeric = true)
            Field(cost, { cost = it }, "التكلفة الإجمالية (صفر إن كانت مجانية)", numeric = true)
            Field(note, { note = it }, "الورشة وقطع الغيار والملاحظات")
            PhotoPick("صورة الفاتورة (اختياري)", photo) { photo = it }
            SmallBtn(if (manager) "حفظ واعتماد" else "إرسال للاعتماد", {
                val meter = meterReading(reading)
                val amount = parseNumber(cost.map { it.digitToIntOrNull()?.toString() ?: it.toString() }.joinToString("").replace('٫', '.'))
                if (meter == null || !amount.isFinite() || amount < 0) toast("تحقق من العداد والتكلفة")
                else save("record", photo) {
                    put("id", id)
                    put("tasks", JsonArray(selected.map { JsonPrimitive(it) }))
                    put("done", date)
                    put("km", meter)
                    put("cost", amount)
                    put("note", note.trim())
                }
            }, Modifier.fillMaxWidth(), enabled = selected.isNotEmpty() && !operation.busy)
        }
        else -> tasks.find { it.key == dialog }?.let { task ->
            FormDialog(task.title, close) {
                var distance by remember { mutableStateOf(task.km?.toString().orEmpty()) }
                var days by remember { mutableStateOf(task.days?.toString().orEmpty()) }
                Field(distance, { distance = it }, "كل كم كيلومتر", numeric = true)
                Field(days, { days = it }, "أو كل كم يوم", numeric = true)
                SmallBtn("حفظ", {
                    val k = distance.toIntOrNull()
                    val d = days.toIntOrNull()
                    if ((distance.isNotBlank() && (k ?: 0) !in 1..1000000) || (days.isNotBlank() && (d ?: 0) !in 1..3650) || (d == null && k == null)) toast("أدخل فترة صحيحة")
                    else save("plan") { put("task", task.key); put("km", k); put("days", d) }
                }, enabled = !operation.busy)
            }
        }
    }
}
