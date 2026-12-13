package com.tamimi.naqiice.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.tamimi.naqiice.core.*
import com.tamimi.naqiice.core.Row as DataRow
import com.tamimi.naqiice.data.Api
import com.tamimi.naqiice.data.ApiError
import com.tamimi.naqiice.data.enc
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private suspend fun Api.statement(id: String, from: String, to: String): Statement {
    val bearer = token()
    val end = enc(adenBounds(from, to).second)
    val filter = "customer_id=eq.${enc(id)}&created_at=lt.$end&order=created_at,id"
    val sales = selectAll("sales", "select=id,created_at,invoice_no,credit_amount,cash_paid&$filter", bearer)
    val payments = selectAll("payments", "select=id,created_at,amount&$filter", bearer)
    val supported = try {
        (rpc("pureice_deposit_support", JsonObject(emptyMap()), bearer) as? JsonPrimitive)?.content == "1"
    } catch (e: ApiError) {
        if (e.code !in listOf("PGRST202", "42883")) throw e
        false
    }
    val deposits = mutableListOf<DataRow>()
    if (supported) {
        val ids = (sales + payments).filter { adenDayOf(it.str("created_at")) >= from }.mapNotNull { it.str("id") }
        for (batch in ids.chunked(75)) {
            deposits += selectAll("pureice_deposits", "select=id,kind,amount&id=in.(${batch.joinToString(",")})&order=id", bearer)
        }
    }
    return customerStatement(sales, payments, deposits, from, to)
}

@Composable
fun CustomerStatement(customer: DataRow) {
    val repo = LocalRepo.current
    val me by repo.me.collectAsState()
    val owner = me?.takeIf { it.isManager }?.id ?: return
    val id = customer.str("id") ?: return
    val name = customer.str("name").orEmpty()
    key(owner, id) {
        var expanded by remember { mutableStateOf(false) }
        MidButton("كشف حساب", Modifier.fillMaxWidth(), outlined = true) { expanded = !expanded }
        if (!expanded) return@key
        val today = adenDay()
        var from by remember { mutableStateOf(today.take(8) + "01") }
        var to by remember { mutableStateOf(today) }
        var template by remember { mutableStateOf<Uri?>(null) }
        var report by remember(from, to) { mutableStateOf<Statement?>(null) }
        var busy by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf("") }
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
            if (it != null) { template = it; status = "" }
        }
        val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { output ->
            val source = template
            val result = report
            if (output != null && source != null && result != null) {
                val start = from
                val end = to
                busy = true
                status = "جارٍ حفظ الملف…"
                scope.launch {
                    try {
                        check(repo.me.value?.id == owner && repo.me.value?.isManager == true)
                        withContext(Dispatchers.IO) {
                            writeStatement(context, source, output, name, start, end, result)
                        }
                        status = "تم حفظ الكشف"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        status = "تعذّر قراءة الكليشة أو حفظ الملف. اختر ملف PDF صالحًا."
                    } finally { busy = false }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("يشمل الحركات المرفوعة بتوقيت اليمن. اختر كليشة A4 من جهازك.")
            if (!busy) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) { Text("من تاريخ"); DateField(from) { from = it; status = "" } }
                    Column(Modifier.weight(1f)) { Text("إلى تاريخ"); DateField(to) { to = it; status = "" } }
                }
                if (from > to) Text("تاريخ البداية بعد تاريخ النهاية")
                MidButton(if (report == null) "عرض الملخص" else "تحديث الملخص", enabled = from <= to && to <= today) {
                    busy = true
                    status = "جارٍ تحميل الحركات…"
                    report = null
                    scope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) { repo.api.statement(id, from, to) }
                            check(repo.me.value?.id == owner && repo.me.value?.isManager == true)
                            report = result
                            status = ""
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            status = "تعذّر تحميل الحركات. تحقق من الاتصال وأعد المحاولة."
                        } finally { busy = false }
                    }
                }
                report?.let {
                    Text("عدد الحركات: ${it.lines.size} · الرصيد الافتتاحي: ${formatNum(it.opening)} ر.ي")
                    Text("رصيد نهاية الفترة: ${formatNum(it.closing)} ر.ي")
                    MidButton(if (template == null) "اختيار الكليشة PDF" else "تغيير الكليشة المحددة", outlined = true) {
                        pick.launch(arrayOf("application/pdf"))
                    }
                    MidButton("حفظ كشف الحساب PDF", enabled = template != null) {
                        save.launch("PureIce-$from-$to.pdf")
                    }
                }
            }
            if (status.isNotBlank()) Text(status)
        }
    }
}

// Render only the first sheet locally. Never send the manager's letterhead to the backend.
private fun writeStatement(context: Context, source: Uri, output: Uri, name: String, from: String, to: String, report: Statement) {
    require(source != output)
    val resolver = context.contentResolver
    val paper = Bitmap.createBitmap(1785, 2526, Bitmap.Config.ARGB_8888)
    try {
        paper.eraseColor(Color.WHITE)
        requireNotNull(resolver.openFileDescriptor(source, "r")).use { fd ->
            PdfRenderer(fd).use { renderer ->
                renderer.openPage(0).use { it.render(paper, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT) }
            }
        }
        val pages = report.lines.chunked(18).ifEmpty { listOf(emptyList()) }
        val today = adenDay()
        val pdf = PdfDocument()
        try {
            var opening = report.opening
            pages.forEachIndexed { i, rows ->
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, i + 1).create())
                try {
                    val canvas = page.canvas
                    canvas.drawBitmap(paper, null, Rect(0, 0, 595, 842), null)
                    canvas.drawStatement(name, today, from, to, opening, rows, i + 1, pages.size)
                    opening = rows.lastOrNull()?.balance ?: opening
                } finally { pdf.finishPage(page) }
            }
            requireNotNull(resolver.openOutputStream(output, "wt")).use { pdf.writeTo(it) }
        } finally { pdf.close() }
    } finally { paper.recycle() }
}

private fun Canvas.drawStatement(name: String, today: String, from: String, to: String, opening: Double,
                                 rows: List<StatementLine>, page: Int, count: Int) {
    val blue = Color.rgb(13, 57, 116)
    val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    fun label(value: String, x: Int, y: Int, width: Int, size: Float = 11f, bold: Boolean = false, white: Boolean = false) {
        ink.color = if (white) Color.WHITE else blue
        ink.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        ink.textAlign = Paint.Align.CENTER
        ink.textSize = size
        val measured = ink.measureText(value)
        if (measured > width) ink.textSize = size * width / measured
        drawText(value, x.toFloat(), y - (ink.ascent() + ink.descent()) / 2, ink)
    }
    label("كشف حساب عميل", 298, 180, 360, 18f, true)
    label("اسم العميل: $name", 395, 205, 314, 13f, true)
    label("تاريخ اليوم: $today", 133, 205, 180)
    label("فترة الكشف من $from إلى $to", 395, 226, 314)
    label((if (page == 1) "الرصيد الافتتاحي" else "الرصيد المرحّل") + ": ${formatNum(opening)} ر.ي", 133, 226, 180)
    val edges = listOf(40, 132, 240, 310, 393, 555)
    fun tableRow(index: Int, cells: List<String>) {
        val top = 243 + index * 22
        val header = index == 0
        cells.forEachIndexed { col, text ->
            val left = edges[col]
            val right = edges[col+1]
            ink.color = if (header) blue else if (index % 2 == 0) Color.rgb(233,243,251) else Color.WHITE
            drawRect(left.toFloat(), top.toFloat(), right - 0.6f, top + 21.5f, ink)
            label(text, (left + right) / 2, top + 11, right - left - 6, 10f, header, header)
        }
    }
    tableRow(0, listOf("الرصيد (ر.ي)", "طريقة الدفع", "الوقت", "التاريخ", "رقم الفاتورة"))
    rows.forEachIndexed { i, r -> tableRow(i+1, listOf(formatNum(r.balance), r.method, r.time, r.date, r.invoice)) }
    if (rows.isEmpty()) label("لا توجد حركات خلال هذه الفترة", 298, 288, 450)
    val balance = formatNum(rows.lastOrNull()?.balance ?: opening)
    label((if (page == count) "رصيد نهاية الفترة" else "الرصيد المنقول") + ": $balance ر.ي", 410, 679, 280, 13f, true)
    label("صفحة $page من $count", 103, 679, 120)
    if (page == count) {
        label("توقيع المدير", 433, 708, 180, 13f, true)
        label("توقيع المحاسب", 162, 708, 180, 13f, true)
        for (x in listOf(162, 433)) drawLine(x-74f, 756f, x+74f, 756f, ink)
    }
}
