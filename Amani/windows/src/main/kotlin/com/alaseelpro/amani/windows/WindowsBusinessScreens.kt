package com.alaseelpro.amani.windows

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.text.DecimalFormat
import java.util.Locale
import javax.swing.JFileChooser

private val businessMoneyFormat = DecimalFormat("#,##0.00")
private fun businessMoney(value: Double): String = businessMoneyFormat.format(value) + " ر.س"
private val navy = Color(0xFF162B49)
private val gold = Color(0xFFC5A059)
private val muted = Color(0xFF66758A)

@Composable
internal fun ManualPosScreen(
    business: WindowsBusinessRepository,
    onStatus: (String) -> Unit
) {
    var revision by remember { mutableIntStateOf(0) }
    val customers = remember(revision) { business.customers() }
    val products = remember(revision) { business.products() }
    val settings = remember(revision) { business.settings() }
    var selectedCustomer by remember { mutableStateOf("") }
    var customerMenu by remember { mutableStateOf(false) }
    var customerQuery by remember { mutableStateOf("") }
    var productQuery by remember { mutableStateOf("") }
    var quickProduct by remember { mutableStateOf<Map<String, Any?>?>(null) }
    var quickQuantity by remember { mutableStateOf("1") }
    var quickPrice by remember { mutableStateOf("") }
    val quickQuantityFocus = remember { FocusRequester() }
    var manualName by remember { mutableStateOf("") }
    var manualPrice by remember { mutableStateOf("") }
    var manualQuantity by remember { mutableStateOf("1") }
    var discount by remember { mutableStateOf("0") }
    var payment by remember { mutableStateOf("CASH") }
    var allowCreditOverride by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var lastInvoiceId by remember { mutableStateOf<String?>(null) }
    var lastInvoicePdf by remember { mutableStateOf<java.io.File?>(null) }
    var showCustomerDialog by remember { mutableStateOf(false) }
    val cart = remember { mutableStateListOf<WindowsSaleLine>() }
    val chosen = customers.firstOrNull { it["customerId"]?.toString() == selectedCustomer }
    val subtotal = cart.sumOf { it.quantity * it.unitPrice }
    val discountValue = discount.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 && it <= subtotal } ?: -1.0
    val taxEnabled = settings["isTaxEnabled"].toString().toIntOrNull() == 1
    val taxRate = if (taxEnabled) (settings["taxRate"] as? Number)?.toDouble() ?: 0.0 else 0.0
    val taxExtras = remember(revision) { business.taxExtras() }
    val taxable = (subtotal - discountValue.coerceAtLeast(0.0)).coerceAtLeast(0.0)
    val tax = if (taxExtras.isPriceTaxInclusive && taxRate > 0.0) kotlin.math.round(taxable * taxRate / (100.0 + taxRate) * 100.0) / 100.0 else kotlin.math.round(taxable * taxRate) / 100.0
    val total = if (taxExtras.isPriceTaxInclusive) taxable else taxable + tax
    val projected = ((chosen?.get("balance") as? Number)?.toDouble() ?: 0.0) + if (payment == "CREDIT") total else 0.0
    val limit = (chosen?.get("creditLimit") as? Number)?.toDouble() ?: 0.0
    val overLimit = payment == "CREDIT" && limit > 0 && projected > limit + 0.000001

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        lastInvoiceId?.let { invoiceId ->
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFEAF1FA)), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("الفاتورة محفوظة — $invoiceId", fontWeight = FontWeight.Bold, color = navy)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = { runCatching { business.printInvoiceThermal(invoiceId) }.onSuccess { onStatus("تم إرسال الإيصال للطابعة") }.onFailure { onStatus(it.message ?: "فشلت الطباعة") } }) { Text("طباعة حرارية") }
                        Button(onClick = { runCatching { business.createInvoicePdf(invoiceId) }.onSuccess { lastInvoicePdf=it; onStatus("تم حفظ PDF: ${it.absolutePath}") }.onFailure { onStatus(it.message ?: "تعذر إنشاء PDF") } }) { Text("حفظ PDF") }
                    }
                    lastInvoicePdf?.let { pdf ->
                        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            TextButton(onClick={runCatching{WindowsPrinterManager.printPdf(pdf)}.onSuccess{onStatus("تم إرسال PDF للطابعة الافتراضية")}.onFailure{onStatus(it.message?:"فشلت طباعة PDF")}}){Text("طباعة PDF")}
                            TextButton(onClick={runCatching{WindowsPrinterManager.openPdfFolder(pdf)}.onFailure{onStatus(it.message?:"تعذر فتح مجلد PDF")}}){Text("فتح مجلد PDF")}
                        }
                    }
                }
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("العميل — إلزامي لكل فاتورة", fontWeight = FontWeight.Bold, color = navy)
                OutlinedTextField(customerQuery, { customerQuery = it; customerMenu = true }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("ابحث عن العميل بالاسم أو الجوال") })
                Box {
                    OutlinedButton(onClick = { customerMenu = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(chosen?.get("name")?.toString() ?: "اختر العميل", modifier = Modifier.weight(1f))
                        Text("⌄")
                    }
                    DropdownMenu(customerMenu, { customerMenu = false }) {
                        customers.filter {
                            customerQuery.isBlank() || it["name"].toString().contains(customerQuery, true) ||
                                it["phone"].toString().contains(customerQuery, true)
                        }.forEach { row ->
                            DropdownMenuItem(text = { Text(row["name"].toString()) }, onClick = {
                                selectedCustomer = row["customerId"].toString(); customerMenu = false
                            })
                        }
                    }
                }
                OutlinedButton(onClick = { showCustomerDialog = true }, modifier = Modifier.fillMaxWidth()) { Text("+ عميل جديد") }
                if (chosen != null) Text("الرصيد الحالي: " + businessMoney((chosen["balance"] as? Number)?.toDouble() ?: 0.0), color = muted)
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("بيع يدوي سريع", fontWeight = FontWeight.Bold, color = navy)
                OutlinedTextField(manualName, { manualName = it }, Modifier.fillMaxWidth(), label = { Text("وصف الصنف") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(manualPrice, { manualPrice = it }, Modifier.weight(1f), label = { Text("السعر") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    OutlinedTextField(manualQuantity, { manualQuantity = it }, Modifier.weight(1f), label = { Text("الكمية") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                }
                Button(onClick = {
                    val price = manualPrice.toDoubleOrNull(); val qty = manualQuantity.toDoubleOrNull()
                    if (manualName.isNotBlank() && price != null && price.isFinite() && price >= 0 && qty != null && qty.isFinite() && qty > 0) {
                        cart.add(WindowsSaleLine(manualName.trim(), qty, price)); manualName = ""; manualPrice = ""; manualQuantity = "1"
                    } else onStatus("أدخل وصفاً وسعراً وكمية صحيحة")
                }, modifier = Modifier.fillMaxWidth()) { Text("إضافة إلى السلة") }
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("بحث موحد بالاسم أو الباركود", fontWeight = FontWeight.Bold, color = navy)
                OutlinedTextField(
                    productQuery, { productQuery = it }, Modifier.fillMaxWidth().onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyUp && event.key == Key.Enter) {
                            val found = products.firstOrNull { it["barcode"]?.toString() == productQuery.trim() }
                            if (found != null) {
                                quickProduct = found
                                quickQuantity = "1"
                                quickPrice = (found["price"] as Number).toDouble().toString()
                                productQuery = ""
                            } else onStatus("لم يتم العثور على باركود مطابق")
                            true
                        } else false
                    },
                    singleLine = true,
                    label = { Text("اكتب الاسم أو امسح الباركود ثم Enter") }
                )
                products.filter { productQuery.isBlank() || it["name"].toString().contains(productQuery, true) || it["barcode"]?.toString()?.contains(productQuery, true) == true }
                    .take(20).forEach { p ->
                        Row(Modifier.fillMaxWidth().clickable {
                            quickProduct = p
                            quickQuantity = "1"
                            quickPrice = (p["price"] as Number).toDouble().toString()
                        }.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(p["name"].toString(), fontWeight = FontWeight.SemiBold)
                                Text("المتاح: ${p["stockQty"]} • ${businessMoney((p["price"] as Number).toDouble())}", color = muted, fontSize = 12.sp)
                            }
                            Text("إضافة", color = navy, fontWeight = FontWeight.Bold)
                        }
                    }
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("سلة الفاتورة", fontWeight = FontWeight.Bold, color = navy)
                if (cart.isEmpty()) Text("السلة فارغة", color = muted)
                cart.forEachIndexed { index, line ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(line.name, fontWeight = FontWeight.SemiBold)
                            Text("${line.quantity} × ${businessMoney(line.unitPrice)}", color = muted, fontSize = 12.sp)
                        }
                        Text(businessMoney(line.quantity * line.unitPrice))
                        TextButton(onClick = { cart.removeAt(index) }) { Text("حذف") }
                    }
                }
                OutlinedTextField(discount, { discount = it }, Modifier.fillMaxWidth(), label = { Text("الخصم") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("CASH" to "نقدي", "CARD" to "شبكة", "CREDIT" to "آجل").forEach { (code,label) ->
                        FilterChip(payment == code, { payment = code; allowCreditOverride = false }, label = { Text(label) })
                    }
                }
                Text("المجموع: " + businessMoney(subtotal))
                Text("الخصم: " + businessMoney(discountValue.coerceAtLeast(0.0)))
                if (taxEnabled) Text("ضريبة القيمة المضافة (${taxRate}%): " + businessMoney(tax))
                Text("الإجمالي: " + businessMoney(total), fontWeight = FontWeight.Bold, color = navy, fontSize = 19.sp)
                if (overLimit) {
                    Text("تنبيه: الرصيد بعد الفاتورة سيتجاوز حد الائتمان (${businessMoney(projected)} / ${businessMoney(limit)})", color = Color(0xFFB42318))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(allowCreditOverride, { allowCreditOverride = !allowCreditOverride }, label = { Text("السماح بتجاوز الحد") })
                    }
                }
                Button(
                    onClick = {
                        if (saving) return@Button
                        saving = true
                        runCatching {
                            require(selectedCustomer.isNotBlank()) { "يجب اختيار العميل" }
                            require(discountValue >= 0) { "الخصم غير صحيح أو يتجاوز المجموع" }
                            business.saveInvoice(selectedCustomer, cart.toList(), discountValue, payment, allowCreditOverride)
                        }.onSuccess {
                            lastInvoiceId = it
                            cart.clear(); discount = "0"; allowCreditOverride = false; revision++
                            onStatus("تم حفظ الفاتورة بنجاح — $it")
                        }.onFailure { onStatus(it.message ?: "تعذر حفظ الفاتورة") }
                        saving = false
                    },
                    enabled = !saving && selectedCustomer.isNotBlank() && cart.isNotEmpty() && discountValue >= 0 && (!overLimit || allowCreditOverride),
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (saving) "جارٍ الحفظ..." else "حفظ الفاتورة") }
            }
        }
    }


    quickProduct?.let { product ->
        LaunchedEffect(product["productId"]) { quickQuantityFocus.requestFocus() }
        AlertDialog(
            onDismissRequest = { quickProduct = null },
            title = { Text(product["name"].toString()) },
            text = {
                Column(
                    Modifier.onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyUp && event.key == Key.Escape) {
                            quickProduct = null
                            true
                        } else false
                    },
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { quickQuantity = ((quickQuantity.toDoubleOrNull() ?: 1.0) - 1.0).coerceAtLeast(0.01).toString() }) { Text("−") }
                        OutlinedTextField(
                            value = quickQuantity, onValueChange = { quickQuantity = it },
                            modifier = Modifier.weight(1f).focusRequester(quickQuantityFocus).onPreviewKeyEvent { event ->
                                if (event.type == KeyEventType.KeyUp && event.key == Key.Enter) {
                                    val q = quickQuantity.toDoubleOrNull()
                                    val price = quickPrice.toDoubleOrNull()
                                    if (q != null && q.isFinite() && q > 0 && price != null && price.isFinite() && price >= 0) {
                                        cart.add(WindowsSaleLine(product["name"].toString(), q, price, product["productId"].toString()))
                                        quickProduct = null
                                    } else onStatus("أدخل كمية وسعراً صحيحين")
                                    true
                                } else false
                            },
                            singleLine = true, label = { Text("الكمية") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                        )
                        OutlinedButton(onClick = { quickQuantity = ((quickQuantity.toDoubleOrNull() ?: 1.0) + 1.0).toString() }) { Text("+") }
                    }
                    OutlinedTextField(
                        value = quickPrice, onValueChange = { quickPrice = it },
                        modifier = Modifier.fillMaxWidth().onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyUp && event.key == Key.Enter) {
                                val q = quickQuantity.toDoubleOrNull()
                                val price = quickPrice.toDoubleOrNull()
                                if (q != null && q.isFinite() && q > 0 && price != null && price.isFinite() && price >= 0) {
                                    cart.add(WindowsSaleLine(product["name"].toString(), q, price, product["productId"].toString()))
                                    quickProduct = null
                                } else onStatus("أدخل كمية وسعراً صحيحين")
                                true
                            } else false
                        },
                        singleLine = true, label = { Text("السعر (ر.س)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    )
                    Text("Enter للإضافة • Esc للإلغاء", color = muted, fontSize = 12.sp)
                }
            },
            confirmButton = {
                Button(onClick = {
                    val q = quickQuantity.toDoubleOrNull()
                    val price = quickPrice.toDoubleOrNull()
                    if (q != null && q.isFinite() && q > 0 && price != null && price.isFinite() && price >= 0) {
                        cart.add(WindowsSaleLine(product["name"].toString(), q, price, product["productId"].toString()))
                        quickProduct = null
                    } else onStatus("أدخل كمية وسعراً صحيحين")
                }) { Text("إضافة للسلة") }
            },
            dismissButton = { TextButton(onClick = { quickProduct = null }) { Text("إلغاء") } }
        )
    }

    if (showCustomerDialog) CustomerEditorDialog(
        title = "إضافة عميل جديد",
        onDismiss = { showCustomerDialog = false },
        onSave = { name, phone, credit, opening ->
            runCatching { business.saveCustomer(null, name, phone, credit, opening) }
                .onSuccess { selectedCustomer = it; revision++; showCustomerDialog = false }
                .onFailure { onStatus(it.message ?: "تعذر حفظ العميل") }
        }
    )
}

@Composable
internal fun CustomersScreen(business: WindowsBusinessRepository, onStatus: (String) -> Unit) {
    var revision by remember { mutableIntStateOf(0) }
    val customers = remember(revision) { business.customers() }
    var selected by remember { mutableStateOf<Map<String,Any?>?>(null) }
    var editor by remember { mutableStateOf(false) }
    var receipt by remember { mutableStateOf(false) }
    var ledgerFilter by remember { mutableStateOf("ALL") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("العملاء والأرصدة وكشوف الحساب", Modifier.weight(1f), fontWeight = FontWeight.Bold, color = navy)
            Button(onClick = { selected = null; editor = true }) { Text("+ عميل") }
        }
        customers.forEach { c ->
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(c["name"].toString(), fontWeight = FontWeight.Bold)
                            Text(c["phone"]?.toString().orEmpty(), color = muted, fontSize = 12.sp)
                        }
                        Text(businessMoney((c["balance"] as? Number)?.toDouble() ?: 0.0), fontWeight = FontWeight.Bold)
                    }
                    val limit = (c["creditLimit"] as? Number)?.toDouble() ?: 0.0
                    val balance = (c["balance"] as? Number)?.toDouble() ?: 0.0
                    if (limit > 0) Text("استهلاك حد الائتمان: ${((balance / limit) * 100).coerceIn(0.0,100.0).toInt()}%")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { selected = c; editor = true }) { Text("تعديل") }
                        TextButton(onClick = { selected = c; receipt = true }) { Text("سند قبض") }
                        TextButton(onClick = { selected = c }) { Text("كشف الحساب") }
                    }
                    if (selected?.get("customerId") == c["customerId"]) {
                        val ledger = remember(revision, selected) { business.customerStatementRows(c["customerId"].toString()) }
                        Text("كشف الحساب التفصيلي", fontWeight = FontWeight.Bold, color = navy)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("ALL" to "الكل","CREDIT" to "الآجل فقط","CARD" to "الشبكة فقط","CASH" to "النقد فقط").forEach { (code,label) ->
                                FilterChip(ledgerFilter==code,{ledgerFilter=code},label={Text(label,fontSize=10.sp)})
                            }
                        }
                        ledger.filter { row ->
                            val method=row["method"]?.toString().orEmpty()
                            when(ledgerFilter) {
                                "CREDIT" -> method=="CREDIT"
                                "CARD" -> method=="CARD" || method=="MADA"
                                "CASH" -> method=="CASH" || method=="BANK_TRANSFER"
                                else -> true
                            }
                        }.forEach { row ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Column(Modifier.weight(1f)) {
                                    Text(row["description"].toString(), fontSize = 12.sp)
                                    Text(java.text.SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US).format(java.util.Date((row["date"] as Number).toLong())), fontSize = 10.sp, color = muted)
                                }
                                Text("مدين ${businessMoney((row["debit"] as Number).toDouble())} / دائن ${businessMoney((row["credit"] as Number).toDouble())}", fontSize = 11.sp)
                            }
                        }
                        TextButton(onClick = {
                            runCatching { business.createCustomerStatementPdf(c["customerId"].toString(),ledgerFilter) }
                                .onSuccess { onStatus("تم حفظ كشف الحساب A4: ${it.absolutePath}") }
                                .onFailure { onStatus(it.message ?: "تعذر إنشاء كشف الحساب") }
                        }) { Text("تصدير كشف الحساب A4 PDF") }
                    }
                }
            }
        }
    }
    if (editor) {
        val c = selected
        CustomerEditorDialog(
            title = if (c == null) "إضافة عميل" else "تعديل العميل",
            initialName = c?.get("name")?.toString().orEmpty(),
            initialPhone = c?.get("phone")?.toString().orEmpty(),
            initialCredit = (c?.get("creditLimit") as? Number)?.toDouble()?.toString() ?: "0",
            initialOpening = "0",
            onDismiss = { editor = false },
            onSave = { name, phone, credit, opening ->
                runCatching { business.saveCustomer(c?.get("customerId")?.toString(), name, phone, credit, opening) }
                    .onSuccess { revision++; editor = false }
                    .onFailure { onStatus(it.message ?: "تعذر حفظ العميل") }
            }
        )
    }
    if (receipt && selected != null) ReceiptDialog(
        customerName = selected?.get("name").toString(),
        onDismiss = { receipt = false },
        onSave = { amount, method, note ->
            runCatching { business.saveReceipt(selected!!.get("customerId").toString(), amount, method, note) }
                .onSuccess { onStatus("تم تسجيل سند القبض $it"); revision++; receipt = false }
                .onFailure { onStatus(it.message ?: "تعذر تسجيل سند القبض") }
        }
    )
}

@Composable
internal fun InventoryAndPurchasesScreen(business: WindowsBusinessRepository, onStatus: (String) -> Unit) {
    var revision by remember { mutableIntStateOf(0) }
    var tab by remember { mutableStateOf("المخزون والأصناف") }
    val canSeeCost = business.canSeeCost()
    val products = remember(revision, canSeeCost) { business.products() }
    val suppliers = remember(revision, canSeeCost) { business.suppliers() }
    var showProductDialog by remember { mutableStateOf(false) }
    var editingProduct by remember { mutableStateOf<Map<String,Any?>?>(null) }
    var showSupplierDialog by remember { mutableStateOf(false) }
    var showPurchaseDialog by remember { mutableStateOf(false) }
    var editingPurchase by remember { mutableStateOf<Map<String,Any?>?>(null) }
    var paymentSupplier by remember { mutableStateOf<Map<String,Any?>?>(null) }
    var statementSupplier by remember { mutableStateOf<Map<String,Any?>?>(null) }
    LaunchedEffect(canSeeCost) {
        if (!canSeeCost) {
            paymentSupplier = null
            statementSupplier = null
            showPurchaseDialog = false
            editingPurchase = null
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(tab == "المخزون والأصناف", { tab = "المخزون والأصناف" }, label = { Text("المخزون والأصناف") })
            if (canSeeCost) FilterChip(tab == "المشتريات والموردين", { tab = "المشتريات والموردين" }, label = { Text("المشتريات والموردين") })
        }
        if (tab == "المخزون والأصناف") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("الأصناف والمخزون", Modifier.weight(1f), fontWeight = FontWeight.Bold, color = navy)
                if (!RoleConfig.IS_BRANCH_APP) Button(onClick = { editingProduct = null; showProductDialog = true }) { Text("+ صنف") }
            }
            products.forEach { p ->
                val selling = (p["price"] as Number).toDouble()
                val cost = (p["costPrice"] as Number).toDouble()
                Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(p["name"].toString(), fontWeight = FontWeight.Bold)
                        Text("الباركود: ${p["barcode"] ?: "—"} • الكمية: ${p["stockQty"]}", color = muted)
                        Text("سعر البيع للعميل: ${businessMoney(selling)}")
                        if (canSeeCost) {
                            Text("سعر التكلفة: ${businessMoney(cost)}")
                            Text("ربح الوحدة: ${businessMoney(selling-cost)}", color = if (selling < cost) Color(0xFFB42318) else Color(0xFF167447))
                            if (selling < cost) Text("تنبيه خسارة: سعر البيع أقل من التكلفة", color = Color(0xFFB42318), fontWeight = FontWeight.Bold)
                        }
                        if (!RoleConfig.IS_BRANCH_APP) TextButton(onClick = { editingProduct = p; showProductDialog = true }) { Text("✎ تعديل بيانات الصنف") }
                    }
                }
            }
        } else if (canSeeCost) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("المشتريات والموردون", Modifier.weight(1f), fontWeight = FontWeight.Bold, color = navy)
                Button(onClick = { showSupplierDialog = true }) { Text("+ مورد") }
                Spacer(Modifier.width(6.dp))
                Button(onClick = { showPurchaseDialog = true }) { Text("+ فاتورة شراء") }
            }
            suppliers.forEach { s ->
                Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(s["name"].toString(), fontWeight = FontWeight.Bold)
                        Text("الرصيد المستحق: ${businessMoney((s["balanceOwed"] as Number).toDouble())}", color = muted)
                        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            TextButton(onClick={ paymentSupplier=s }) { Text("سند صرف") }
                            TextButton(onClick={ statementSupplier=s }) { Text("كشف حساب PDF") }
                        }
                    }
                }
            }
            business.purchases().forEach { p ->
                Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(p["purchaseNumber"].toString(), fontWeight = FontWeight.Bold)
                        Text("${p["supplierName"]} • ${businessMoney((p["total"] as Number).toDouble())}")
                        Text("تاريخ الفاتورة: ${java.text.SimpleDateFormat("yyyy/MM/dd", Locale.US).format(java.util.Date((p["invoiceDate"] as Number).toLong()))}", color = muted)
                        TextButton(onClick={editingPurchase=p}) { Text("✎ تعديل فاتورة المشتريات") }
                    }
                }
            }
        } else {
            Text("هذا القسم غير متاح؛ لم يمنح الرئيسي صلاحية المشتريات والموردين لهذا الفرع.", color = muted)
        }
    }
    if (showProductDialog) ProductEditorDialog(
        canSeeCost = canSeeCost,
        initialProduct = editingProduct,
        onDismiss = { showProductDialog = false; editingProduct = null },
        onSave = { productId, name, barcode, price, cost, stock, min ->
            runCatching { business.saveProduct(productId,name,barcode,price,cost,stock,min) }
                .onSuccess { revision++; showProductDialog = false; editingProduct = null }
                .onFailure { onStatus(it.message ?: "تعذر حفظ الصنف") }
        }
    )
    if (showSupplierDialog) SupplierEditorDialog(
        onDismiss = { showSupplierDialog = false },
        onSave = { name, phone, notes ->
            runCatching { business.saveSupplier(null,name,phone,notes) }
                .onSuccess { revision++; showSupplierDialog = false }
                .onFailure { onStatus(it.message ?: "تعذر حفظ المورد") }
        }
    )
    if (canSeeCost) statementSupplier?.let { supplier -> SupplierStatementDialog(
        supplierName=supplier["name"].toString(),
        onDismiss={statementSupplier=null},
        onExport={filter->
            runCatching { business.createSupplierStatementPdf(supplier["supplierId"].toString(),filter) }
                .onSuccess { statementSupplier=null; onStatus("تم حفظ كشف المورد A4: ${it.absolutePath}") }
                .onFailure { onStatus(it.message ?: "تعذر إنشاء كشف المورد") }
        }
    ) }
    if (canSeeCost) paymentSupplier?.let { supplier -> SupplierPaymentDialog(
        supplierName=supplier["name"].toString(),
        onDismiss={paymentSupplier=null},
        onSave={amount,method,note->
            runCatching { business.paySupplier(supplier["supplierId"].toString(),amount,method,note) }
                .onSuccess { revision++; paymentSupplier=null; onStatus("تم تسجيل سند الصرف $it") }
                .onFailure { onStatus(it.message ?: "تعذر تسجيل سند الصرف") }
        }
    ) }
    if (canSeeCost && (showPurchaseDialog || editingPurchase != null)) {
        val current = editingPurchase
        PurchaseEditorDialog(
            products = products,
            suppliers = suppliers,
            initialPurchase = current,
            initialItems = current?.get("purchaseUuid")?.toString()?.let { business.purchaseItems(it) } ?: emptyList(),
            onDismiss = { showPurchaseDialog = false; editingPurchase = null },
            onSave = { purchaseId, supplierId, invoiceRef, method, discount, lines, date, image ->
                runCatching { business.savePurchase(purchaseId,supplierId,invoiceRef,method,discount,lines,date,image) }
                    .onSuccess { revision++; showPurchaseDialog = false; editingPurchase = null; onStatus("تم حفظ فاتورة المشتريات وتحديث المخزون ورصيد المورد") }
                    .onFailure { onStatus(it.message ?: "تعذر حفظ فاتورة المشتريات") }
            }
        )
    }
}

@Composable
internal fun InvoicesScreen(business:WindowsBusinessRepository,onStatus:(String)->Unit) {
    var query by remember { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    val invoices=remember(revision){business.invoices()}
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(query,{query=it},Modifier.fillMaxWidth(),label={Text("بحث برقم الفاتورة أو العميل")},singleLine=true)
        invoices.filter{query.isBlank()||it["invoiceNumber"].toString().contains(query,true)||it["customerName"].toString().contains(query,true)}.forEach{invoice->
            Card(colors=CardDefaults.cardColors(containerColor=Color.White),modifier=Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                    Text(invoice["invoiceNumber"].toString(),fontWeight=FontWeight.Bold,color=navy)
                    Text(invoice["customerName"].toString())
                    Text("${businessMoney((invoice["total"] as Number).toDouble())} • ${invoice["paymentMethod"]} • ${invoice["syncStatus"]}",color=muted)
                    Text(java.text.SimpleDateFormat("yyyy/MM/dd HH:mm",Locale.US).format(java.util.Date((invoice["createdAt"] as Number).toLong())),fontSize=11.sp,color=muted)
                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick={runCatching{business.printInvoiceThermal(invoice["invoiceUuid"].toString())}.onSuccess{onStatus("تم إرسال الإيصال للطابعة")}.onFailure{onStatus(it.message?:"فشلت الطباعة")}}){Text("طباعة حرارية")}
                        TextButton(onClick={runCatching{business.createInvoicePdf(invoice["invoiceUuid"].toString())}.onSuccess{onStatus("تم حفظ الفاتورة PDF: ${it.absolutePath}")}.onFailure{onStatus(it.message?:"تعذر إنشاء PDF")}}){Text("حفظ A4 PDF")}
                    }
                }
            }
        }
    }
}

@Composable
private fun CustomerEditorDialog(
    title: String,
    initialName: String = "",
    initialPhone: String = "",
    initialCredit: String = "0",
    initialOpening: String = "0",
    onDismiss: () -> Unit,
    onSave: (String,String,Double,Double) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }; var phone by remember { mutableStateOf(initialPhone) }
    var credit by remember { mutableStateOf(initialCredit) }; var opening by remember { mutableStateOf(initialOpening) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            OutlinedTextField(name,{name=it},label={Text("اسم العميل")},singleLine=true)
            OutlinedTextField(phone,{phone=it},label={Text("الجوال")},singleLine=true)
            OutlinedTextField(credit,{credit=it},label={Text("حد الائتمان")},singleLine=true)
            OutlinedTextField(opening,{opening=it},label={Text("الرصيد الافتتاحي")},singleLine=true)
        }
    }, confirmButton = { Button(onClick = {
        val c=credit.toDoubleOrNull(); val o=opening.toDoubleOrNull()
        if(c!=null && o!=null && c>=0 && o>=0 && c.isFinite() && o.isFinite() && name.isNotBlank()) onSave(name,phone,c,o)
    }) { Text("حفظ") } }, dismissButton = { TextButton(onClick=onDismiss) { Text("إلغاء") } })
}

@Composable
private fun ReceiptDialog(
    customerName: String,
    onDismiss: () -> Unit,
    onSave: (Double, String, String?) -> Unit
) {
    var amount by remember { mutableStateOf("") }
    var method by remember { mutableStateOf("CASH") }
    var note by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("سند قبض — $customerName") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                OutlinedTextField(amount, { amount = it }, label = { Text("المبلغ") })
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(method == "CASH", { method = "CASH" }, label = { Text("نقدي") })
                    FilterChip(method == "BANK_TRANSFER", { method = "BANK_TRANSFER" }, label = { Text("تحويل") })
                    FilterChip(method == "MADA", { method = "MADA" }, label = { Text("شبكة") })
                }
                OutlinedTextField(note, { note = it }, label = { Text("ملاحظات") })
            }
        },
        confirmButton = {
            Button(onClick = {
                val value = amount.toDoubleOrNull()
                if (value != null && value > 0.0 && value.isFinite()) onSave(value, method, note)
            }) { Text("تسجيل السند") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}

@Composable
private fun ProductEditorDialog(
    canSeeCost: Boolean,
    initialProduct: Map<String, Any?>? = null,
    onDismiss: () -> Unit,
    onSave: (String?, String, String?, Double, Double, Int, Int) -> Unit
) {
    var name by remember(initialProduct?.get("productId")) { mutableStateOf(initialProduct?.get("name")?.toString().orEmpty()) }
    var barcode by remember(initialProduct?.get("productId")) { mutableStateOf(initialProduct?.get("barcode")?.toString().orEmpty()) }
    var price by remember(initialProduct?.get("productId")) { mutableStateOf(initialProduct?.get("price")?.toString().orEmpty()) }
    var cost by remember(initialProduct?.get("productId")) { mutableStateOf(initialProduct?.get("costPrice")?.toString() ?: "0") }
    var stock by remember(initialProduct?.get("productId")) { mutableStateOf(initialProduct?.get("stockQty")?.toString() ?: "0") }
    var min by remember(initialProduct?.get("productId")) { mutableStateOf(initialProduct?.get("minStockAlert")?.toString() ?: "5") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initialProduct == null) "إضافة صنف" else "تعديل الصنف") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("اسم الصنف") })
                OutlinedTextField(barcode, { barcode = it }, label = { Text("الباركود") })
                OutlinedTextField(price, { price = it }, label = { Text("سعر البيع للعميل") })
                if (canSeeCost) OutlinedTextField(cost, { cost = it }, label = { Text("سعر التكلفة") })
                OutlinedTextField(stock, { stock = it }, label = { Text("الكمية المتاحة") })
                OutlinedTextField(min, { min = it }, label = { Text("حد التنبيه") })
            }
        },
        confirmButton = {
            Button(onClick = {
                val p = price.toDoubleOrNull()
                val c = cost.toDoubleOrNull() ?: 0.0
                val q = stock.toIntOrNull()
                val m = min.toIntOrNull()
                if (name.isNotBlank() && p != null && p.isFinite() && q != null && m != null) {
                    onSave(initialProduct?.get("productId")?.toString(), name, barcode.ifBlank { null }, p, c, q, m)
                }
            }) { Text("حفظ") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}

@Composable
private fun SupplierStatementDialog(
    supplierName: String,
    onDismiss: () -> Unit,
    onExport: (String) -> Unit
) {
    var filter by remember { mutableStateOf("ALL") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("كشف حساب المورد — $supplierName") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("تصفية حركة المورد حسب طريقة الدفع")
                listOf("ALL" to "الكل", "CREDIT" to "الآجل فقط", "CARD" to "الشبكة فقط", "CASH" to "النقد فقط").forEach { (code, label) ->
                    FilterChip(filter == code, { filter = code }, label = { Text(label) })
                }
            }
        },
        confirmButton = { Button(onClick = { onExport(filter) }) { Text("تصدير A4 PDF") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}

@Composable
private fun SupplierPaymentDialog(
    supplierName: String,
    onDismiss: () -> Unit,
    onSave: (Double, String, String?) -> Unit
) {
    var amount by remember { mutableStateOf("") }
    var method by remember { mutableStateOf("CASH") }
    var note by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("سند صرف — $supplierName") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(amount, { amount = it }, label = { Text("المبلغ") })
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(method == "CASH", { method = "CASH" }, label = { Text("نقدي") })
                    FilterChip(method == "CARD", { method = "CARD" }, label = { Text("شبكة") })
                    FilterChip(method == "BANK_TRANSFER", { method = "BANK_TRANSFER" }, label = { Text("تحويل") })
                }
                OutlinedTextField(note, { note = it }, label = { Text("ملاحظات") })
            }
        },
        confirmButton = {
            Button(onClick = {
                val value = amount.toDoubleOrNull()
                if (value != null && value > 0.0 && value.isFinite()) onSave(value, method, note)
            }) { Text("تسجيل سند الصرف") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}

@Composable
private fun SupplierEditorDialog(
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("إضافة مورد") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("اسم المورد") })
                OutlinedTextField(phone, { phone = it }, label = { Text("الجوال") })
                OutlinedTextField(notes, { notes = it }, label = { Text("ملاحظات") })
            }
        },
        confirmButton = {
            Button(onClick = { if (name.isNotBlank()) onSave(name, phone, notes) }) { Text("حفظ") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}

@Composable
private fun PurchaseEditorDialog(
    products: List<Map<String, Any?>>,
    suppliers: List<Map<String, Any?>>,
    initialPurchase: Map<String, Any?>? = null,
    initialItems: List<Map<String, Any?>> = emptyList(),
    onDismiss: () -> Unit,
    onSave: (String?, String, String, String, Double, List<WindowsPurchaseLine>, Long, String) -> Unit
) {
    var supplierId by remember(initialPurchase?.get("purchaseUuid")) {
        mutableStateOf(initialPurchase?.get("supplierId")?.toString() ?: suppliers.firstOrNull()?.get("supplierId")?.toString().orEmpty())
    }
    var method by remember(initialPurchase?.get("purchaseUuid")) { mutableStateOf(initialPurchase?.get("paymentMethod")?.toString() ?: "CASH") }
    var invoiceRef by remember(initialPurchase?.get("purchaseUuid")) { mutableStateOf(initialPurchase?.get("supplierInvoiceRef")?.toString().orEmpty()) }
    var discount by remember(initialPurchase?.get("purchaseUuid")) { mutableStateOf(initialPurchase?.get("discount")?.toString() ?: "0") }
    var dateText by remember(initialPurchase?.get("purchaseUuid")) {
        mutableStateOf(initialPurchase?.get("invoiceDate")?.let {
            java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(java.util.Date((it as Number).toLong()))
        } ?: java.time.LocalDate.now().toString())
    }
    var image by remember(initialPurchase?.get("purchaseUuid")) { mutableStateOf(initialPurchase?.get("invoiceImagePath")?.toString().orEmpty()) }
    var productId by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var qty by remember { mutableStateOf("1") }
    var cost by remember { mutableStateOf("") }
    var selling by remember { mutableStateOf("") }
    var updateSelling by remember { mutableStateOf(true) }
    val purchaseQtyFocus = remember { FocusRequester() }
    val purchaseCostFocus = remember { FocusRequester() }
    val purchaseSellingFocus = remember { FocusRequester() }
    LaunchedEffect(productId) {
        if (productId.isNotBlank()) purchaseQtyFocus.requestFocus()
    }
    var supplierMenu by remember { mutableStateOf(false) }
    var productMenu by remember { mutableStateOf(false) }
    val lines = remember(initialPurchase?.get("purchaseUuid")) {
        mutableStateListOf<WindowsPurchaseLine>().apply {
            initialItems.forEach { item ->
                add(
                    WindowsPurchaseLine(
                        item["itemName"]?.toString().orEmpty(),
                        (item["quantity"] as? Number)?.toInt() ?: 1,
                        (item["unitCost"] as? Number)?.toDouble() ?: 0.0,
                        item["productId"]?.toString(),
                        (item["updateSellingPrice"] as? Number)?.toInt() == 1,
                        (item["sellingPrice"] as? Number)?.toDouble() ?: 0.0
                    )
                )
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initialPurchase == null) "فاتورة مشتريات جديدة" else "تعديل فاتورة المشتريات") },
        text = {
            Column(Modifier.height(510.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box {
                    OutlinedButton(onClick = { supplierMenu = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(suppliers.firstOrNull { it["supplierId"] == supplierId }?.get("name")?.toString() ?: "اختر المورد")
                    }
                    DropdownMenu(supplierMenu, { supplierMenu = false }) {
                        suppliers.forEach { supplier ->
                            DropdownMenuItem(
                                text = { Text(supplier["name"].toString()) },
                                onClick = { supplierId = supplier["supplierId"].toString(); supplierMenu = false }
                            )
                        }
                    }
                }
                OutlinedTextField(invoiceRef, { invoiceRef = it }, label = { Text("مرجع فاتورة المورد") })
                OutlinedTextField(dateText, { dateText = it }, label = { Text("تاريخ الفاتورة YYYY-MM-DD") })
                Box {
                    OutlinedButton(onClick = { productMenu = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(products.firstOrNull { it["productId"] == productId }?.get("name")?.toString() ?: "اختر صنفاً من المخزون (اختياري)")
                    }
                    DropdownMenu(productMenu, { productMenu = false }) {
                        products.forEach { product ->
                            DropdownMenuItem(
                                text = { Text(product["name"].toString()) },
                                onClick = {
                                    productId = product["productId"].toString()
                                    name = product["name"].toString()
                                    cost = product["costPrice"].toString()
                                    selling = product["price"].toString()
                                    productMenu = false
                                }
                            )
                        }
                    }
                }
                OutlinedTextField(name, { name = it }, label = { Text("وصف الصنف") })
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        qty, { qty = it }, Modifier.weight(1f).focusRequester(purchaseQtyFocus).onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyUp && event.key == Key.Enter) { purchaseCostFocus.requestFocus(); true } else false
                        }, label = { Text("الكمية") }, singleLine = true
                    )
                    OutlinedTextField(
                        cost, { cost = it }, Modifier.weight(1f).focusRequester(purchaseCostFocus).onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyUp && event.key == Key.Enter) { purchaseSellingFocus.requestFocus(); true } else false
                        }, label = { Text("سعر التكلفة") }, singleLine = true
                    )
                    OutlinedTextField(
                        selling, { selling = it }, Modifier.weight(1f).focusRequester(purchaseSellingFocus),
                        label = { Text("سعر البيع للعميل") }, singleLine = true
                    )
                }
                FilterChip(updateSelling, { updateSelling = !updateSelling }, label = { Text("تحديث سعر البيع من الفاتورة") })
                Button(onClick = {
                    val q = qty.toIntOrNull()
                    val c = cost.toDoubleOrNull()
                    val s = selling.toDoubleOrNull()
                    if (name.isNotBlank() && q != null && q > 0 && c != null && c >= 0.0 && s != null && s >= 0.0) {
                        lines.add(WindowsPurchaseLine(name.trim(), q, c, productId.ifBlank { null }, updateSelling, s))
                        productId = ""; name = ""; qty = "1"; cost = ""; selling = ""
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("إضافة الصنف إلى الفاتورة") }
                lines.forEachIndexed { index, line ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("${line.itemName} — ${line.quantity} × ${businessMoney(line.unitCost)}", Modifier.weight(1f), fontSize = 12.sp)
                        TextButton(onClick = { lines.removeAt(index) }) { Text("حذف") }
                    }
                }
                OutlinedTextField(discount, { discount = it }, label = { Text("خصم الفاتورة") })
                Row {
                    FilterChip(method == "CASH", { method = "CASH" }, label = { Text("نقدي") })
                    FilterChip(method == "CARD", { method = "CARD" }, label = { Text("شبكة") })
                    FilterChip(method == "CREDIT", { method = "CREDIT" }, label = { Text("آجل") })
                }
                OutlinedButton(
                    onClick = {
                        val chooser = JFileChooser()
                        if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) image = chooser.selectedFile.absolutePath
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (image.isBlank()) "إرفاق صورة الفاتورة من ملفات الكمبيوتر" else File(image).name) }
            }
        },
        confirmButton = {
            Button(onClick = {
                val d = discount.toDoubleOrNull()
                val date = runCatching {
                    java.time.LocalDate.parse(dateText).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                }.getOrNull()
                if (supplierId.isNotBlank() && lines.isNotEmpty() && d != null && d >= 0.0 && date != null) {
                    onSave(initialPurchase?.get("purchaseUuid")?.toString(), supplierId, invoiceRef, method, d, lines.toList(), date, image)
                }
            }) { Text(if (initialPurchase == null) "حفظ فاتورة المشتريات" else "حفظ التعديلات") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}
