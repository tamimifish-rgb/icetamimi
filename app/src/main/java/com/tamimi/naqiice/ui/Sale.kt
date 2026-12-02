package com.tamimi.naqiice.ui

import android.content.Context
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tamimi.naqiice.R
import com.tamimi.naqiice.core.Row as DataRow
import com.tamimi.naqiice.core.SaleLine
import com.tamimi.naqiice.core.bool
import com.tamimi.naqiice.core.boxMoveRequest
import com.tamimi.naqiice.core.boxNumber
import com.tamimi.naqiice.core.depositTotals
import com.tamimi.naqiice.core.overDebtCeiling
import com.tamimi.naqiice.core.formatDate
import com.tamimi.naqiice.core.formatMoney
import com.tamimi.naqiice.core.formatNum
import com.tamimi.naqiice.core.isoNow
import com.tamimi.naqiice.core.jnum
import com.tamimi.naqiice.core.jstr
import com.tamimi.naqiice.core.lineTotal
import com.tamimi.naqiice.core.num
import com.tamimi.naqiice.core.numOrNull
import com.tamimi.naqiice.core.numericInput
import com.tamimi.naqiice.core.obj
import com.tamimi.naqiice.core.offerCustomerLocation
import com.tamimi.naqiice.core.parseNumber
import com.tamimi.naqiice.core.priceFor
import com.tamimi.naqiice.core.rows
import com.tamimi.naqiice.core.saleTotals
import com.tamimi.naqiice.core.str
import com.tamimi.naqiice.core.uniqueInvoiceNumber
import com.tamimi.naqiice.core.yemenPhone
import com.tamimi.naqiice.data.Backend
import com.tamimi.naqiice.data.enc
import com.tamimi.naqiice.data.userMessage
import com.tamimi.naqiice.data.withDeposit
import com.tamimi.naqiice.tracking.Locations
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

// ---- sale -----------------------------------------------------------------------------

@Composable
fun SaleScreen(initialCustomer: String?) {
    val repo = LocalRepo.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val snap by repo.snapshot.collectAsState()
    val me by repo.me.collectAsState()
    val supportsDeposit by repo.depositSupport.collectAsState()
    val operation = rememberOperation()
    val toast = rememberToast()
    val location = rememberLocationGate(allowNoFix = true)
    val debtRules = rememberDebtRules()
    var customerId by remember { mutableStateOf(initialCustomer) }
    var method by remember { mutableStateOf("cash") }
    var deposit by remember { mutableStateOf("") }
    var slip by remember { mutableStateOf<String?>(null) }
    var cash by remember { mutableStateOf("") }
    val qty = remember { mutableStateMapOf<String, Double>() }
    // Returnable boxes: the ones staying with the customer and the empties taken back.
    var kept by remember { mutableStateOf(listOf<ScannedBox>()) }
    var collected by remember { mutableStateOf(listOf<ScannedBox>()) }
    var scanning by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf<SavedSale?>(null) }
    val locationOperation = rememberOperation()

    val user = me
    val trip = snap.trip
    // The invoice is already saved here; only the customer's location is being confirmed.
    saved?.let { s ->
        Empty("تم حفظ الفاتورة")
        AlertDialog(
            onDismissRequest = {},
            title = { Text("موقع العميل", style = T.lg.bold) },
            text = { Text("هل أنت الآن عند موقع العميل «${s.name}» بالضبط؟\nسيُحفظ موقعك الحالي (الدقة ± ${formatNum(Math.ceil(s.accuracy.toDouble()))} م) موقعاً لهذا العميل.") },
            confirmButton = {
                TextButton({
                    locationOperation.run { opId ->
                        runCatching {
                            repo.enqueue("customer_location", buildJsonObject {
                                put("id", opId); put("customer_id", s.customerId); put("sale_id", s.saleId)
                                put("lat", JsonPrimitive(s.lat)); put("lng", JsonPrimitive(s.lng)); put("accuracy", JsonPrimitive(s.accuracy))
                                put("created_by", s.userId); put("created_at", isoNow())
                            })
                        }.onSuccess { toast("تم حفظ موقع العميل") }.onFailure { toast("تعذّر حفظ الموقع") }
                        nav.replace(Screen.Invoice(s.saleId))
                    }
                }, enabled = !locationOperation.busy) { Text("نعم، احفظ الموقع") }
            },
            dismissButton = { TextButton({ nav.replace(Screen.Invoice(s.saleId)) }, enabled = !locationOperation.busy) { Text("لا، لست عنده") } },
        )
        return
    }
    if (snap.ref == null) { Empty("جارٍ تحميل البيانات…"); return }
    if (trip == null || user == null || !snap.ownOpenTrip(user.id) || trip.str("loading_approved_at") == null) {
        Empty("تحتاج حملة معينة لك وتحميلاً معتمداً قبل البيع."); return
    }
    if (snap.closingSent) { Empty("تم إغلاق الحملة — البيع متوقف."); return }
    val chosen = customerId
    if (chosen == null) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { PageTitle("اختر العميل"); CustomerPicker { customerId = it } }
        return
    }

    val customer = snap.customer(chosen)
    val prices = remember(snap.ref, chosen) { snap.pricesFor(chosen) }
    val lines = snap.variants.mapNotNull { v ->
        val id = v.str("id") ?: return@mapNotNull null
        val n = qty[id] ?: 0.0
        if (n > 0) SaleLine(id, n, priceFor(id, v.num("price"), prices)) else null
    }
    val cashNum = if (cash.isEmpty()) Double.NaN else parseNumber(cash)
    val base = saleTotals(lines, if (cashNum.isNaN()) Double.POSITIVE_INFINITY else cashNum)
    val depositAmount = if (method == "deposit") (if (deposit.isEmpty()) base.total else parseNumber(deposit)) else 0.0
    val cashPaid = if (method == "deposit") (if (cash.isEmpty()) 0.0 else cashNum) else base.cashPaid
    val credit = if (method == "deposit") base.total - depositAmount - cashPaid else base.creditAmount
    val debt = snap.balanceOf(chosen)
    // No sale, cash or credit, when the customer's debt after it would be above his ceiling.
    val rule = debtRules(chosen)
    val overLimit = customer != null && overDebtCeiling(rule.ceiling, debt, maxOf(0.0, credit))
    val truck = snap.truck(trip.str("truck_id") ?: user.truckId)
    fun plain(n: Double) = if (n == Math.rint(n)) n.toLong().toString() else n.toString()
    val boxQty = lines.filter { snap.isBoxVariant(it.variantId) }.sumOf { it.qty }.toInt()
    val withCustomer = snap.boxesWith(chosen)
    val showBoxes = snap.boxSupport && (boxQty > 0 || withCustomer.isNotEmpty() || kept.isNotEmpty() || collected.isNotEmpty())

    scanning?.let { action ->
        val deliver = action == "deliver"
        BoxScanDialog(
            if (deliver) "صناديق تبقى عند العميل" else "صناديق مستلمة من العميل", action, trip.str("truck_id"), chosen,
            initial = if (deliver) kept else collected, limit = if (deliver) boxQty else null, allowEmpty = true, onClose = { scanning = null },
        ) { list -> if (deliver) kept = list else collected = list; scanning = null }
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        location.prompt()
        Row(Modifier.tap { customerId = null; kept = emptyList(); collected = emptyList() }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(Lucide.ArrowRight, null, Modifier.size(16.dp), tint = Ice.primary)
            Text("تغيير العميل", style = T.sm.color(Ice.primary))
        }
        IceCard {
            Column {
                Text(customer?.str("name") ?: "", style = T.lg.bold)
                Row {
                    Text("الدين الحالي: ", style = T.sm.muted)
                    Text(formatMoney(debt), style = T.sm.bold.color(if (debt > 0) Ice.destructive else Ice.mutedText))
                }
                Row {
                    Text("سقف الدين: ", style = T.sm.muted)
                    Text(formatMoney(rule.ceiling) + if (rule.blockIce) " (يشتري قالب ثلج)" else "", style = T.sm.bold)
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            snap.variants.forEach { v ->
                val id = v.str("id") ?: return@forEach
                val n = qty[id] ?: 0.0
                // flex items-center gap-3 rounded-xl border bg-card p-3
                Row(Modifier.fillMaxWidth().box(Radius.xl).padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(v.str("name") ?: "", style = T.base.medium)
                        Text("${formatMoney(priceFor(id, v.num("price"), prices))} / ${v.str("unit") ?: ""} · المتوفر ${plain(snap.stockOf(id))}", style = T.xs.muted)
                    }
                    RoundButton(Lucide.Minus, "إنقاص", Ice.secondary, Ice.foreground) { qty[id] = maxOf(0.0, n - 1) }
                    Input(
                        if (n == 0.0) "" else plain(n), { qty[id] = maxOf(0.0, numericInput(it).toDoubleOrNull() ?: 0.0) }, Modifier.width(56.dp),
                        placeholder = "0", height = 44.dp, style = T.lg.bold, numeric = true, center = true, background = Ice.background,
                    )
                    RoundButton(Lucide.Plus, "زيادة", Ice.primary, Ice.onPrimary) { qty[id] = n + 1 }
                }
            }
        }

        if (showBoxes) IceCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Lucide.Package, null, Modifier.size(20.dp), tint = Ice.primary)
                    Text("الصناديق", style = T.base.bold)
                }
                Text("امسح فقط الصناديق التي ستبقى عند العميل. الصندوق الذي يُفرَّغ ويعود معك لا يُمسح.", style = T.xs.muted)
                if (boxQty > 0 || kept.isNotEmpty()) BoxLine("تبقى عند العميل", "${kept.size} من $boxQty", kept, kept.size > boxQty) { scanning = "deliver" }
                BoxLine("مستلمة من العميل (فارغة)", "${collected.size}", collected, false) { scanning = "collect" }
                if (withCustomer.isNotEmpty()) Text(
                    "صناديق مسجلة عند العميل الآن: " + withCustomer.mapNotNull { boxNumber(it.str("serial")) }.sorted().joinToString("، "), style = T.xs.muted,
                )
            }
        }

        IceCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("الإجمالي", style = T.lg.bold)
                    Text(formatMoney(base.total), style = T.lg.bold)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn("نقداً بالكامل", { method = "cash"; cash = "" }, Modifier.weight(1f), if (method == "cash") Variant.Default else Variant.Outline, height = 44.dp)
                    Btn("آجل بالكامل", { method = "credit"; cash = "0" }, Modifier.weight(1f), if (method == "credit") Variant.Default else Variant.Outline, height = 44.dp)
                    if (supportsDeposit) Btn("إيداع", { method = "deposit"; cash = "" }, variant = if (method == "deposit") Variant.Default else Variant.Outline)
                }
                if (method == "deposit") {
                    Column {
                        Text("مبلغ الإيداع", style = T.sm.copy(lineHeight = 24.sp))
                        Input(deposit, { deposit = it }, placeholder = plain(base.total), numeric = true)
                    }
                    DepositPhoto(slip) { slip = it }
                }
                Column {
                    Text("المبلغ المدفوع نقداً (للدفع الجزئي)", style = T.sm.muted.copy(lineHeight = 24.sp))
                    Input(cash, { cash = it }, placeholder = if (method == "deposit") "0" else plain(base.total), height = 48.dp, style = T.lg, numeric = true)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Row { Text("نقداً: ", style = T.sm); Text(formatMoney(cashPaid), style = T.sm.bold) }
                    Row { Text("آجل: ", style = T.sm); Text(formatMoney(credit), style = T.sm.bold.color(Ice.destructive)) }
                }
                if (overLimit) Banner(Ice.destructive.copy(alpha = 0.1f), radius = Radius.lg, padding = 8.dp) {
                    Text("دين العميل بعد هذه الفاتورة ${formatMoney(debt + maxOf(0.0, credit))} يتجاوز السقف ${formatMoney(rule.ceiling)} — البيع ممنوع", style = T.sm.color(Ice.destructive))
                }
                BigButton("حفظ الفاتورة", enabled = !operation.busy && !location.blocked && lines.isNotEmpty() && !overLimit && (method != "deposit" || (slip != null && supportsDeposit))) {
                    operation.run { id ->
                        if (lines.isEmpty()) throw Notice("أضف صنفاً واحداً على الأقل")
                        if (method == "deposit") {
                            if (!supportsDeposit) throw Notice("الإيداع غير مفعل حالياً")
                            depositTotals(base.total, depositAmount, cashPaid, slip != null)
                        }
                        if (customer == null || customer.bool("active") == false || snap.tripId == null) throw Notice("العميل غير متاح أو لا توجد حملة مفتوحة")
                        if (overLimit) throw Notice("دين العميل يتجاوز السقف ${formatMoney(rule.ceiling)}؛ البيع ممنوع")
                        if (cash.isNotEmpty() && (!cashNum.isFinite() || cashNum < 0 || cashNum > base.total)) throw Notice("النقد يجب أن يكون بين صفر والإجمالي")
                        if (lines.any { !it.qty.isFinite() || it.qty <= 0 || !it.unitPrice.isFinite() || it.unitPrice <= 0 || it.qty > snap.stockOf(it.variantId) }) {
                            throw Notice("الكمية أو السعر غير صحيح أو المخزون غير كاف")
                        }
                        if (kept.size > boxQty) throw Notice("الصناديق المتروكة عند العميل أكثر من الكمية المباعة")
                        if (kept.any { k -> collected.any { it.serial == k.serial } }) throw Notice("صندوق واحد لا يكون متروكاً ومستلماً في الفاتورة نفسها")
                        val pos = if (location.required) location.check() ?: throw Notice("فعّل الموقع واسمح للتطبيق باستخدامه ثم أعد المحاولة")
                        else Locations.current(context, 4_000, 60_000).toPosition()
                        val sale = buildJsonObject {
                            put("id", id)
                            put("invoice_no", uniqueInvoiceNumber(truck?.str("code") ?: "X", id))
                            put("trip_id", snap.tripId); put("truck_id", jstr(trip.str("truck_id"))); put("customer_id", chosen)
                            put("total", jnum(base.total)); put("cash_paid", jnum(cashPaid)); put("credit_amount", jnum(credit))
                            if (method == "deposit" && slip != null) {
                                put("payment_method", "deposit"); put("deposit_amount", jnum(depositAmount))
                                put("deposit_slip_path", "${user.id}/deposit-$id.jpg"); put("deposit_slip_blob", slip)
                            }
                            put("lat", pos.lat?.let { JsonPrimitive(it) } ?: JsonNull); put("lng", pos.lng?.let { JsonPrimitive(it) } ?: JsonNull)
                            put("created_by", user.id); put("created_at", isoNow())
                            put("items", JsonArray(lines.map { l ->
                                buildJsonObject {
                                    put("id", UUID.randomUUID().toString()); put("sale_id", id); put("variant_id", l.variantId)
                                    put("qty", jnum(l.qty)); put("unit_price", jnum(l.unitPrice)); put("line_total", jnum(lineTotal(l)))
                                }
                            }))
                        }
                        repo.enqueue("sale", sale)
                        // Every invoice also marks the route, when a position is known.
                        if (pos.lat != null && pos.lng != null) runCatching { repo.recordPoint(user.id, snap.tripId!!, trip.str("truck_id"), pos.lat, pos.lng, isoNow()) }
                        // The invoice is saved; nothing after this point may fail the save.
                        runCatching {
                            val at = isoNow()
                            for ((action, list) in listOf("deliver" to kept, "collect" to collected)) {
                                if (list.isEmpty()) continue
                                repo.enqueue("box_move", boxMoveRequest(
                                    user.id, action, list.map { it.id to it.serial }, at, truckId = trip.str("truck_id"), customerId = chosen,
                                    tripId = snap.tripId, saleId = if (action == "deliver") id else null, lat = pos.lat, lng = pos.lng,
                                ))
                            }
                        }.onFailure { toast("تعذّر حفظ حركة الصناديق؛ سجّلها من صفحة العميل") }
                        toast("تم حفظ الفاتورة")
                        val ask = runCatching {
                            offerCustomerLocation(
                                customer, pos.lat, pos.lng, pos.accuracy, pos.time, System.currentTimeMillis(),
                                customerUnsent = snap.pending.any { it.kind == "customer" && it.id == chosen }, supported = snap.boxSupport,
                            )
                        }.getOrDefault(false)
                        if (ask) saved = SavedSale(id, chosen, customer.str("name") ?: "", user.id, pos.lat!!, pos.lng!!, pos.accuracy!!)
                        else nav.replace(Screen.Invoice(id))
                    }
                }
            }
        }
    }
}

/** An invoice that was just saved for a customer whose location is still unknown. */
private data class SavedSale(val saleId: String, val customerId: String, val name: String, val userId: String, val lat: Double, val lng: Double, val accuracy: Float)

/** One row of the invoice's box card: a count, the scanned numbers and a scan button. */
@Composable
private fun BoxLine(label: String, count: String, boxes: List<ScannedBox>, over: Boolean, scan: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(label, style = T.sm.medium)
                Text(count, style = T.sm.bold.color(if (over) Ice.destructive else Ice.foreground))
            }
            Btn("مسح", scan, variant = Variant.Outline, height = 44.dp, icon = Lucide.QrCode)
        }
        if (boxes.isNotEmpty()) Text(boxes.mapNotNull { boxNumber(it.serial) }.joinToString("، "), style = T.xs.muted)
        if (over) Text("أكثر من الكمية المباعة", style = T.xs.color(Ice.destructive))
    }
}

/** flex size-11 items-center justify-center rounded-full with a size-5 icon */
@Composable
private fun RoundButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, background: androidx.compose.ui.graphics.Color, content: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    Box(Modifier.size(44.dp).clip(CircleShape).background(background).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(20.dp), tint = content)
    }
}

// ---- payment --------------------------------------------------------------------------

@Composable
fun PaymentScreen(initialCustomer: String?) {
    val repo = LocalRepo.current
    val nav = LocalNav.current
    val snap by repo.snapshot.collectAsState()
    val me by repo.me.collectAsState()
    val supportsDeposit by repo.depositSupport.collectAsState()
    val operation = rememberOperation()
    val toast = rememberToast()
    val location = rememberLocationGate()
    var customerId by remember { mutableStateOf(initialCustomer) }
    var deposit by remember { mutableStateOf(false) }
    var slip by remember { mutableStateOf<String?>(null) }
    var amount by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }

    if (snap.ref == null) { Empty("جارٍ التحميل…"); return }
    val chosen = customerId
    if (chosen == null) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { PageTitle("تحصيل دين — اختر العميل"); CustomerPicker { customerId = it } }
        return
    }
    val debt = snap.balanceOf(chosen)
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageTitle("تحصيل دين")
        location.prompt()
        if (supportsDeposit) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("نقد", { deposit = false }, variant = if (!deposit) Variant.Default else Variant.Outline)
            Btn("إيداع", { deposit = true }, variant = if (deposit) Variant.Default else Variant.Outline)
        }
        if (deposit) DepositPhoto(slip) { slip = it }
        IceCard {
            Column {
                Text(snap.customer(chosen)?.str("name") ?: "", style = T.lg.bold)
                Row { Text("الدين الحالي: ", style = T.sm); Text(formatMoney(debt), style = T.sm.bold.color(Ice.destructive)) }
            }
        }
        Field(amount, { amount = it }, "المبلغ المحصّل", numeric = true, large = true)
        if (debt > 0) Btn("تحصيل كامل الدين (${formatMoney(debt)})", {
            amount = if (debt == Math.rint(debt)) debt.toLong().toString() else debt.toString()
        }, Modifier.fillMaxWidth(), Variant.Outline, height = 44.dp)
        Field(notes, { notes = it }, "ملاحظات (اختياري)")
        BigButton("حفظ التحصيل", enabled = !operation.busy && !location.blocked) {
            operation.run { id ->
                val user = me
                if (user == null || !snap.ownOpenTrip(user.id)) throw Notice("تحتاج حملة مفتوحة معينة لك")
                if (snap.closingSent) throw Notice("تم إرسال إغلاق الحملة؛ الحفظ متوقف")
                val a = parseNumber(amount)
                if (!a.isFinite() || a <= 0 || a > debt) throw Notice("أدخل مبلغاً صحيحاً")
                if (deposit && (!supportsDeposit || slip == null)) throw Notice("الإيداع يتطلب صورة إيصال وتفعيل الخدمة")
                if (location.required && location.check() == null) throw Notice("الموقع مطلوب قبل التحصيل")
                repo.enqueue("payment", buildJsonObject {
                    put("id", id); put("customer_id", chosen); put("truck_id", jstr(snap.trip?.str("truck_id"))); put("trip_id", snap.tripId)
                    put("amount", jnum(a)); put("notes", jstr(notes.ifEmpty { null }))
                    if (deposit && slip != null) {
                        put("payment_method", "deposit"); put("deposit_amount", jnum(a))
                        put("deposit_slip_path", "${user.id}/deposit-$id.jpg"); put("deposit_slip_blob", slip)
                    }
                    put("created_by", user.id); put("created_at", isoNow())
                })
                toast("تم تسجيل تحصيل ${formatMoney(a)}")
                nav.replace(Screen.Customer(chosen))
            }
        }
    }
}

// ---- invoice --------------------------------------------------------------------------

@Composable
fun InvoiceScreen(id: String) {
    val repo = LocalRepo.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val toast = rememberToast()
    val snap by repo.snapshot.collectAsState()
    val me by repo.me.collectAsState()
    val company by repo.company.collectAsState()
    val changeSupport by repo.changeSupport.collectAsState()
    val local = snap.day.sales.firstOrNull { it.str("id") == id } ?: snap.pending.firstOrNull { it.kind == "sale" && it.id == id }?.payload
    var remote by remember(id) { mutableStateOf<DataRow?>(null) }
    var changes by remember(id) { mutableStateOf<List<DataRow>>(emptyList()) }

    LaunchedEffect(id, local == null) {
        if (local != null) return@LaunchedEffect
        repo.archivedOperation(id)?.obj("payload")?.let { remote = it }
        runCatching {
            val bearer = repo.api.token()
            val sale = repo.api.maybeSingle("sales", "select=*,sale_items(*),customers(name,phone)&id=eq.$id", bearer) ?: return@runCatching
            val entry = runCatching { repo.api.maybeSingle("pureice_deposits", "select=*&id=eq.$id", bearer) }.getOrNull()
            remote = withDeposit(sale, entry)
        }
    }
    LaunchedEffect(id, changeSupport) {
        if (!changeSupport) return@LaunchedEffect
        runCatching { changes = repo.api.select("pureice_invoice_changes", "select=*&sale_id=eq.$id&order=created_at.desc", repo.api.token()) }
    }

    val sale = local ?: remote
    if (sale == null) { Empty("جارٍ تحميل الفاتورة…"); return }
    val user = me
    val pendingChange = changes.firstOrNull { it.str("status") == "pending" }
    val cancelled = changes.firstOrNull { it.str("status") == "approved" }
    val lastRejected = if (pendingChange == null && cancelled == null) changes.firstOrNull { it.str("status") == "rejected" } else null
    val blocker = changeBlocker(sale, snap.trip, snap.closingSent, user?.id, user?.isManager == true)
    val canRequest = changeSupport && pendingChange == null && cancelled == null && blocker == null
    val canEdit = canRequest && canReplace(sale) && sale.str("created_by") == user?.id && snap.tripId == sale.str("trip_id")
    val customer = snap.customer(sale.str("customer_id")) ?: sale.obj("customers")
    val items = sale.rows("sale_items").ifEmpty { sale.rows("items") }
    fun variantName(variantId: String?) = snap.variant(variantId)?.str("name") ?: "صنف"
    val debt = snap.balanceOf(sale.str("customer_id") ?: "")
    val methodLabel = if (sale.str("payment_method") == "deposit") "إيداع" else if (sale.num("cash_paid") > 0) "نقد" else "آجل"
    val depositAmount = sale.numOrNull("deposit_amount")?.takeIf { it > 0 }
    val text = buildList {
        add("*${company.name}* — فاتورة ${sale.str("invoice_no")}")
        add(company.address)
        if (company.phone.isNotEmpty()) add("الهاتف: ${company.phone}")
        add("العميل: ${customer?.str("name") ?: ""}")
        add(formatDate(sale.str("created_at")))
        add("")
        items.forEach { add("${variantName(it.str("variant_id"))} × ${formatNum(it.num("qty"))} = ${formatMoney(it.num("line_total"))}") }
        add("")
        add("الإجمالي: ${formatMoney(sale.num("total"))}")
        add("المدفوع: ${formatMoney(sale.num("cash_paid"))}")
        add("طريقة الدفع: $methodLabel")
        depositAmount?.let { add("إيداع: ${formatMoney(it)}") }
        add("آجل: ${formatMoney(sale.num("credit_amount"))}")
        add("إجمالي الدين: ${formatMoney(debt)}")
        if (company.footerNote.isNotEmpty()) add(company.footerNote)
    }.joinToString("\n")

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        cancelled?.let { change ->
            Banner(Ice.destructive.copy(alpha = 0.1f)) {
                Row {
                    Text("هذه الفاتورة ملغاة", style = T.sm.bold.color(Ice.destructive))
                    Text(" باعتماد المشرف.", style = T.sm.color(Ice.destructive))
                    change.obj("replacement")?.str("id")?.takeIf { change.str("kind") == "replace" }?.let { replacement ->
                        Text("فتح الفاتورة البديلة", Modifier.padding(start = 4.dp).tap { nav.go(Screen.Invoice(replacement)) }, style = T.sm.color(Ice.destructive).copy(textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline))
                    }
                }
            }
        }
        pendingChange?.let { change ->
            Banner(Ice.warning.copy(alpha = 0.3f), Modifier.tap { nav.go(Screen.InvoiceChanges) }) {
                Row { Text(changeKindLabel(change.str("kind")), style = T.sm.bold); Text(" بانتظار اعتماد المشرف. الفاتورة سارية حتى الاعتماد.") }
            }
        }
        lastRejected?.let { change ->
            Banner(Ice.muted) { Text("رُفض ${changeKindLabel(change.str("kind"))}" + (change.str("review_note")?.let { ": $it" } ?: "")) }
        }
        // rounded-2xl bg-card p-5 shadow-soft
        IceCard(padding = 20.dp) {
            Column {
                Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(painterResource(R.drawable.logo), "ثلج نقي", Modifier.padding(bottom = 8.dp).size(80.dp))
                    Text(company.name, style = T.lg.bold, textAlign = TextAlign.Center)
                    Text(company.address, style = T.xs.muted)
                    if (company.phone.isNotEmpty()) Text(company.phone, style = T.sm.ltr)
                }
                Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Row(Modifier.weight(1f, fill = false)) { Text("رقم: ", style = T.sm); Text(sale.str("invoice_no") ?: "", style = T.sm.bold.ltr) }
                    Text(formatDate(sale.str("created_at")), style = T.sm, modifier = Modifier.padding(start = 8.dp))
                }
                Row(Modifier.padding(bottom = 12.dp)) { Text("العميل: ", style = T.sm); Text(customer?.str("name") ?: "", style = T.sm.bold) }
                if (sale["lat"] == null || sale["lat"] is JsonNull || sale["lng"] == null || sale["lng"] is JsonNull) {
                    Text("بدون موقع", style = T.sm.color(Ice.onWarning), modifier = Modifier.padding(bottom = 12.dp))
                }
                // table.w-full.text-sm: header muted + bold, rows py-2, border-b
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Text("الصنف", Modifier.weight(2.2f), style = T.sm.bold.muted)
                    Text("الكمية", Modifier.weight(1f), style = T.sm.bold.muted, textAlign = TextAlign.Center)
                    Text("السعر", Modifier.weight(1f), style = T.sm.bold.muted, textAlign = TextAlign.Center)
                    Text("المجموع", Modifier.weight(1.1f), style = T.sm.bold.muted, textAlign = TextAlign.End)
                }
                Divider()
                items.forEach { item ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Text(variantName(item.str("variant_id")), Modifier.weight(2.2f), style = T.sm)
                        Text(formatNum(item.num("qty")), Modifier.weight(1f), style = T.sm, textAlign = TextAlign.Center)
                        Text(formatNum(item.num("unit_price")), Modifier.weight(1f), style = T.sm, textAlign = TextAlign.Center)
                        Text(formatNum(item.num("line_total")), Modifier.weight(1.1f), style = T.sm, textAlign = TextAlign.End)
                    }
                    Divider()
                }
                Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LineItem("الإجمالي", formatMoney(sale.num("total")), vertical = 0.dp, style = T.base.bold)
                    LineItem("المدفوع نقداً", formatMoney(sale.num("cash_paid")), bold = false, style = T.sm, vertical = 0.dp)
                    Text("طريقة الدفع: $methodLabel", style = T.sm)
                    depositAmount?.let { LineItem("إيداع", formatMoney(it), bold = false, style = T.sm, vertical = 0.dp) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("آجل", style = T.sm.color(Ice.destructive)); Text(formatMoney(sale.num("credit_amount")), style = T.sm.color(Ice.destructive))
                    }
                    Divider()
                    LineItem("إجمالي دين العميل", formatMoney(debt), bold = false, style = T.sm, vertical = 0.dp)
                }
                if (sale.bool("_pending") == true) Banner(Ice.warning.copy(alpha = 0.3f), Modifier.padding(top = 12.dp), radius = Radius.lg, padding = 8.dp) {
                    Text("محفوظة على الهاتف — سترفع عند توفر الإنترنت", Modifier.fillMaxWidth(), style = T.xs, textAlign = TextAlign.Center)
                }
                if (company.footerNote.isNotEmpty()) Text(company.footerNote, Modifier.fillMaxWidth().padding(top = 16.dp), style = T.sm, textAlign = TextAlign.Center)
            }
        }
        val slipPath = sale.str("deposit_slip_path")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (user?.isManager == true && slipPath != null) Btn("عرض إيصال الإيداع", {
                scope.launch {
                    try { openUrl(context, repo.api.signedUrl(Backend.RECEIPT_BUCKET, slipPath, 300, repo.api.token())) } catch (e: Exception) { toast(e.userMessage("تعذّر فتح الصورة")) }
                }
            }, variant = Variant.Outline)
            Btn("واتساب", {
                val phone = yemenPhone(customer?.str("phone")) ?: ""
                if (!openUrl(context, "https://wa.me/$phone?text=${enc(text).replace("+", "%20")}")) toast("تعذّر فتح واتساب")
            }, Modifier.weight(1f), height = 48.dp, icon = Lucide.Share2)
            Btn("طباعة", { printText(context, "فاتورة ${sale.str("invoice_no")}", text) }, Modifier.weight(1f), Variant.Outline, height = 48.dp, icon = Lucide.Printer)
        }
        if (canRequest) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (canEdit) Btn("طلب تعديل", { nav.go(Screen.InvoiceChange(id, "replace")) }, Modifier.weight(1f), Variant.Outline, height = 48.dp)
            Btn({ nav.go(Screen.InvoiceChange(id, "cancel")) }, Modifier.weight(1f), Variant.Outline, height = 48.dp) { Text("طلب إلغاء", color = Ice.destructive) }
        }
        Btn("فاتورة جديدة", { nav.replace(Screen.Sale()) }, Modifier.fillMaxWidth(), Variant.Secondary, height = 48.dp)
    }
}

fun changeKindLabel(kind: String?) = if (kind == "replace") "طلب تعديل" else "طلب إلغاء"

/** Why a cancel/edit request cannot be made right now, or null when it can. */
fun changeBlocker(sale: DataRow?, trip: DataRow?, closingSent: Boolean, userId: String?, manager: Boolean): String? {
    if (sale == null || userId == null) return "الفاتورة غير متاحة"
    if (sale.bool("_pending") == true) return "الفاتورة لم تُرفع بعد؛ زامن أولاً ثم اطلب الإلغاء أو التعديل"
    if (manager) return null // the server checks the campaign state for managers
    if (sale.str("created_by") != userId) return "الفاتورة تخص حساباً آخر"
    if (trip == null || trip.str("status") != "open" || trip.str("id") != sale.str("trip_id")) return "الحملة مغلقة؛ لا يمكن طلب إلغاء أو تعديل الفاتورة"
    if (closingSent) return "أُرسل إغلاق الحملة؛ لا يمكن طلب إلغاء أو تعديل الفاتورة"
    return null
}

/** Deposit invoices can be cancelled, not edited: the slip belongs to the original amount. */
fun canReplace(sale: DataRow?): Boolean = sale != null && sale.str("payment_method") != "deposit" && sale.num("deposit_amount") == 0.0

/** Prints (or saves as PDF) plain right-to-left text through Android's print dialog. */
fun printText(context: Context, title: String, text: String) {
    val escaped = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("*", "")
    val html = "<html dir=\"rtl\"><body style=\"font-size:16px;font-family:sans-serif;white-space:pre-wrap\">$escaped</body></html>"
    val view = WebView(context)
    view.webViewClient = object : WebViewClient() {
        override fun onPageFinished(webView: WebView, url: String?) {
            runCatching {
                (context.getSystemService(Context.PRINT_SERVICE) as PrintManager).print(title, webView.createPrintDocumentAdapter(title), PrintAttributes.Builder().build())
            }
        }
    }
    view.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
}
