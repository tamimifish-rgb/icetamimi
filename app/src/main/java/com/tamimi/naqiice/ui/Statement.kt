package com.tamimi.naqiice.ui

import android.content.Intent
import android.content.ClipData
import android.content.ActivityNotFoundException
import android.os.ParcelFileDescriptor
import android.graphics.BitmapFactory
import java.io.File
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
import androidx.compose.foundation.background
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

private suspend fun Api.statement(id: String, from: String, to: String, manager: Boolean): Statement {
    val bearer = token()
    if (!manager) {
        val args = JsonObject(mapOf("p_customer" to JsonPrimitive(id), "p_from" to JsonPrimitive(from), "p_to" to JsonPrimitive(to)))
        try {
            return directoryStatement(rpc("pureice_customer_statement", args, bearer) as JsonObject)
        } catch (e: ApiError) {
            if (e.code !in listOf("PGRST202", "42883")) throw e
            // Own-only transaction rows cannot reconstruct a customer's full balance.
            val row = maybeSingle("customer_balances", "select=balance&customer_id=eq.${enc(id)}", bearer)
            return Statement(requireNotNull(row?.numOrNull("balance")), emptyList(), currentOnly = true)
        }
    }
    val end = enc(adenBounds(from, to).second)
    val filter = "customer_id=eq.${enc(id)}&created_at=lt.$end&order=created_at,id"
    val sales = selectAll("sales", "select=id,created_at,created_by,credit_amount,cash_paid,sale_items(variant_id,qty)&$filter", bearer)
    val payments = selectAll("payments", "select=id,created_at,created_by,amount&$filter", bearer)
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
    val people = selectAll("profiles", "select=id,full_name&order=id", bearer)
        .associate { requireNotNull(it.str("id")) to (it.str("full_name") ?: "—") }
    val variants = selectAll("product_variants", "select=id,name&order=id", bearer)
        .associate { requireNotNull(it.str("id")) to (it.str("name") ?: "—") }
    return customerStatement(sales, payments, deposits, from, to, people, variants)
}

@Composable
fun CustomerStatement(customer: DataRow) {
    val repo = LocalRepo.current
    val me by repo.me.collectAsState()
    val user = me?.takeIf { it.isManager || it.isDistributor } ?: return
    val owner = user.id
    val id = customer.str("id") ?: return
    val name = customer.str("name").orEmpty()
    key(owner, id, user.isAdmin, user.isManager) {
        var expanded by remember { mutableStateOf(false) }
        MidButton("كشف حساب", Modifier.fillMaxWidth(), outlined = true) { expanded = !expanded }
        if (expanded) StatementForm(owner, id, name, customer.str("phone"), user.isAdmin, user.isManager)
    }
}

@Composable
private fun StatementForm(owner: String, id: String, name: String, phone: String?, admin: Boolean, manager: Boolean) {
    val repo = LocalRepo.current
    val today = adenDay()
    var from by remember { mutableStateOf(today.take(8) + "01") }
    var to by remember { mutableStateOf(today) }

    var report by remember(from, to) { mutableStateOf<Statement?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val folder = remember(owner) { File(context.noBackupFilesDir, "statement-$owner") }
    val template = File(folder, "letterhead.pdf")
    val signature = File(folder, "signature.png")
    var ready by remember { mutableStateOf(template.isFile) }
    var signed by remember { mutableStateOf(signature.isFile) }
    var settings by remember { mutableStateOf(false) }
    fun importFile(uri: Uri?, target: File) {
        if (uri == null || !admin || repo.me.value?.let { it.id == owner && it.isAdmin } != true) return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    folder.mkdirs()
                    val temp = File.createTempFile("import", ".tmp", folder)
                    try {
                        requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                            temp.outputStream().use { out ->
                                val buffer = ByteArray(32768)
                                var size = 0
                                while (true) {
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    size += n
                                    require(size <= 20 * 1024 * 1024)
                                    out.write(buffer, 0, n)
                                }
                            }
                        }
                        if (target == template) openTemplate(temp) { require(it.width < it.height) }
                        else readSignature(temp).recycle()
                        check(temp.renameTo(target))
                    } finally { temp.delete() }
                }
                ready = template.isFile
                signed = signature.isFile
                status = if (target == template) "تم اعتماد الكليشة على هذا الجهاز" else "تم اعتماد التوقيع على هذا الجهاز"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status = "تعذّر اعتماد الملف. اختر ملفًا صالحًا بحجم لا يتجاوز ٢٠ ميجابايت." }
            finally { busy = false }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { importFile(it, template) }
    val pickSign = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { importFile(it, signature) }
    fun share(result: Statement, number: String?) {
        busy = true
        status = "جارٍ تجهيز الكشف…"
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val dir = File(context.cacheDir, "shared/statements").apply { mkdirs() }
                    dir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86400000L }?.forEach { it.delete() }
                    val output = File.createTempFile("PureIce-$to-", ".pdf", dir)
                    try {
                        writeStatement(template.takeIf { admin && ready }, signature.takeIf { admin && signed }, output, name, from, to, result)
                        output
                    } catch (e: Exception) { output.delete(); throw e }
                }
                check(repo.me.value?.let { it.id == owner && it.isAdmin == admin && it.isManager == manager && (it.isManager || it.isDistributor) } == true)
                val uri = Photos.uriFor(context, file)
                val intent = Intent(Intent.ACTION_SEND).setType("application/pdf")
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                intent.clipData = ClipData.newRawUri(file.name, uri)
                if (number == null) context.startActivity(Intent.createChooser(intent, "مشاركة كشف الحساب"))
                else {
                    intent.putExtra("jid", "$number@s.whatsapp.net")
                    try { context.startActivity(intent.setPackage("com.whatsapp")) }
                    catch (_: ActivityNotFoundException) { context.startActivity(intent.setPackage("com.whatsapp.w4b")) }
                }
                status = ""
            } catch (e: CancellationException) { throw e }
            catch (_: ActivityNotFoundException) { status = "تعذّر فتح واتساب. استخدم زر المشاركة." }
            catch (_: Exception) { status = "تعذّر تجهيز الكشف. تحقق من الكليشة والتوقيع." }
            finally { busy = false }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("يشمل الحركات المرفوعة بتوقيت اليمن.")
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
                        val result = withContext(Dispatchers.IO) { repo.api.statement(id, from, to, manager) }
                        check(repo.me.value?.let { it.id == owner && it.isAdmin == admin && it.isManager == manager && (it.isManager || it.isDistributor) } == true)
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
                if (it.currentOnly) Text("ملخص الرصيد الحالي فقط. تفاصيل الفترة تتطلب تفعيل كشف الحساب على الخادم.")
                else Text("عدد الحركات: ${it.lines.size} · الرصيد الافتتاحي: ${formatNum(it.opening)} ر.ي")
                val title = if (it.currentOnly) "إجمالي المديونية الحالية" else "إجمالي المديونية بنهاية الفترة"
                Text("$title: ${formatNum(it.closing)} ر.ي", style = T.sm.bold.color(DebtYellow),
                    modifier = Modifier.fillMaxWidth().background(DebtBackground).padding(10.dp))
                Text(riyalWords(it.closing))
                if (admin && (!ready || settings)) MidButton(if (ready) "تغيير الكليشة" else "اعتماد الكليشة PDF مرة واحدة", outlined = true) {
                    pick.launch(arrayOf("application/pdf"))
                }
                if (admin && (!signed || settings)) MidButton(if (signed) "تغيير التوقيع" else "اعتماد صورة توقيعي", outlined = true) {
                    pickSign.launch(arrayOf("image/*"))
                }
                if (admin && settings && signed) MidButton("إزالة التوقيع", outlined = true) {
                    signed = !signature.delete() && signature.exists()
                    status = if (signed) "تعذّر حذف التوقيع" else "تم حذف التوقيع"
                }
                if (admin && ready) {
                    MidButton(if (settings) "إغلاق الإعدادات" else "إعدادات الكليشة والتوقيع", outlined = true) { settings = !settings }
                    if (!signed) Text("سيظهر مكان توقيع المدير فارغًا حتى تعتمد صورة توقيعك.")
                }
                val number = yemenPhone(phone)
                MidButton(if (it.currentOnly) "مشاركة ملخص الرصيد" else "مشاركة كشف الحساب") { share(it, null) }
                if (number != null) {
                    Text("تأكد من رقم العميل في واتساب قبل الإرسال")
                    MidButton("واتساب · +$number") { share(it, number) }
                } else Text("أضف رقم هاتف يمني صحيحًا للعميل للإرسال عبر واتساب.")
            }
        }
        if (status.isNotBlank()) Text(status)
    }
}

private fun openTemplate(file: File, usePage: (PdfRenderer.Page) -> Unit) {
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRenderer(fd).use { renderer -> renderer.openPage(0).use(usePage) }
    }
}

private fun readSignature(file: File): Bitmap {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, opts)
    require(opts.outWidth > 0 && opts.outHeight > 0)
    opts.inJustDecodeBounds = false
    while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize > 1200) opts.inSampleSize *= 2
    return requireNotNull(BitmapFactory.decodeFile(file.path, opts))
}

private fun writeStatement(source: File?, signature: File?, output: File, name: String, from: String, to: String, report: Statement) {
    val paper = Bitmap.createBitmap(1785, 2526, Bitmap.Config.ARGB_8888)
    var sign: Bitmap? = null
    val pdf = PdfDocument()
    try {
        paper.eraseColor(Color.WHITE)
        if (source != null) openTemplate(source) { it.render(paper, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT) }
        sign = signature?.let { readSignature(it) }
        val pages = report.pages()
        val today = adenDay()
        var opening = report.opening
        pages.forEachIndexed { i, rows ->
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, i + 1).create())
            try {
                val canvas = page.canvas
                canvas.drawBitmap(paper, null, Rect(0, 0, 595, 842), null)
                if (source == null) {
                    val heading = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        textAlign = Paint.Align.CENTER
                        color = Color.rgb(13, 57, 116)
                        textSize = 23f
                    }
                    canvas.drawText("ثلج نقي", 298f, 108f, heading)
                    canvas.drawLine(34f, 138f, 561f, 138f, heading)
                }
                canvas.drawStatement(name, today, from, to, opening, rows, i + 1, pages.size, sign, report.currentOnly)
                opening = rows.lastOrNull { it.last }?.line?.balance ?: opening
            } finally { pdf.finishPage(page) }
        }
        output.outputStream().use { pdf.writeTo(it) }
    } finally { pdf.close(); paper.recycle(); sign?.recycle() }
}

private fun Canvas.drawStatement(name: String, today: String, from: String, to: String, opening: Double,
                                 rows: List<StatementRow>, page: Int, count: Int, sign: Bitmap?, currentOnly: Boolean) {
    val blue = Color.rgb(13, 57, 116)
    val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    fun label(value: String, x: Int, y: Int, width: Int, size: Float = 11f, bold: Boolean = false, white: Boolean = false, yellow: Boolean = false) {
        ink.color = if (yellow) Color.YELLOW else if (white) Color.WHITE else blue
        ink.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        ink.textAlign = Paint.Align.CENTER
        ink.textSize = size
        val measured = ink.measureText(value)
        if (measured > width) ink.textSize = size * width / measured
        drawText(value, x.toFloat(), y - (ink.ascent() + ink.descent()) / 2, ink)
    }
    label(if (currentOnly) "ملخص رصيد العميل" else "كشف حساب عميل", 298, 180, 360, 18f, true)
    label("اسم العميل: $name", 395, 205, 314, 13f, true)
    label("تاريخ اليوم: $today", 133, 205, 180)
    if (currentOnly) {
        ink.color = blue
        drawRect(34f, 254f, 561f, 310f, ink)
        ink.color = Color.YELLOW
        ink.textSize = 16f
        drawText("إجمالي المديونية الحالية: ${formatNum(opening)} ر.ي", 298f, 288f, ink)
        label(riyalWords(opening), 298, 340, 510, 13f, true)
        return
    }
    label("فترة الكشف من $from إلى $to", 395, 226, 314)
    label((if (page == 1) "الرصيد الافتتاحي" else "الرصيد المرحّل") + ": ${formatNum(opening)} ر.ي", 133, 226, 180)
    val edges = listOf(34, 116, 191, 247, 284, 357, 407, 474, 561)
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
    tableRow(0, listOf("الرصيد (ر.ي)", "التحصيل (ر.ي)", "طريقة الدفع", "الكمية", "المنتج", "الوقت", "التاريخ", "اسم الموزع"))
    rows.forEachIndexed { i, r ->
        val line = r.line
        tableRow(i+1, listOf(if (r.last) formatNum(line.balance) else "",
            if (r.last) line.collectionAmount?.let { formatNum(it) } ?: "—" else "", line.method,
            r.item.quantity?.let { formatNum(it) } ?: "—", r.item.name, line.time, line.date, line.distributor))
    }
    if (rows.isEmpty()) label("لا توجد حركات خلال هذه الفترة", 298, 276, 450)
    val balance = rows.lastOrNull { it.last }?.line?.balance ?: opening
    val top = 265 + maxOf(1, rows.size) * 22
    ink.color = blue
    drawRect(34f, top.toFloat(), 116f, top + 25f, ink)
    label(formatNum(balance), 75, top + 12, 76, 11f, true, yellow = page == count, white = page != count)
    label(if (page == count) "إجمالي المديونية" else "المنقول", 529, top + 12, 62, 11f, true)
    label(riyalWords(balance), 306, top + 12, 370, 11f, true)
    label("صفحة $page من $count", 298, 766, 120, 9f)
    if (page == count) {
        label("توقيع المدير", 433, 703, 180, 13f, true)
        label("توقيع المحاسب", 162, 703, 180, 13f, true)
        for (x in listOf(162, 433)) drawLine(x-74f, 756f, x+74f, 756f, ink)
        if (sign != null) {
            val scale = minOf(146f / sign.width, 42f / sign.height)
            val w = sign.width * scale / 2
            val h = sign.height * scale / 2
            drawBitmap(sign, null, android.graphics.RectF(433-w, 734-h, 433+w, 734+h), Paint(Paint.FILTER_BITMAP_FLAG))
        }
    }
}
