package com.alaseelpro.amani

// Local-only accounting screens; intentionally excluded from branchPos navigation.

import android.app.DatePickerDialog
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.alaseelpro.amani.data.backup.DatabaseBackupManager
import com.alaseelpro.amani.data.local.*\nimport com.alaseelpro.amani.util.InvoicePdfHelper\nimport com.alaseelpro.amani.util.InvoiceWithItems
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private data class AccountingArchiveRow(val type: String, val reference: String, val title: String,
    val method: String, val amount: Double, val date: Long, val reportRef: String? = null, val details: List<String> = emptyList(), val attachmentPath: String? = null, val invoiceEntity: InvoiceEntity? = null, val invoiceItems: List<InvoiceItemEntity> = emptyList(), val reportEntity: IssuedReportEntity? = null)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountingScreen() {
    val context = LocalContext.current
    val dao = remember { PosDatabase.getInstance(context).posDao() }
    val scope = rememberCoroutineScope()
    val settings by dao.observeSettings().collectAsState(initial = null)
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var rangeName by rememberSaveable { mutableStateOf("الشهر") }
    var fromMs by rememberSaveable { mutableLongStateOf(AccountingAnalyticsEngine.monthRange().first) }
    var toMs by rememberSaveable { mutableLongStateOf(AccountingAnalyticsEngine.monthRange().second) }
    var branch by rememberSaveable { mutableStateOf("ALL") }
    var branchCodes by remember { mutableStateOf(listOf<String>()) }
    var snapshot by remember { mutableStateOf<AccountingSnapshot?>(null) }
    var weeklySales by remember { mutableStateOf(List(4) { 0.0 }) }
    var archive by remember { mutableStateOf(listOf<AccountingArchiveRow>()) }
    var expenseDialog by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var archiveType by rememberSaveable { mutableStateOf("ALL") }
    var archivePayment by rememberSaveable { mutableStateOf("ALL") }
    var archiveSearch by rememberSaveable { mutableStateOf("") }
    var previewPdf by remember { mutableStateOf<File?>(null) }

    LaunchedEffect(Unit) { branchCodes = withContext(Dispatchers.IO) { dao.getAllBranchesOnce().map { it.pointCode }.distinct().sorted() } }
    LaunchedEffect(fromMs, toMs, branch) {
        snapshot = runCatching { withContext(Dispatchers.IO) { AccountingAnalyticsEngine.calculate(dao, fromMs, toMs, branch) } }.getOrNull()
        val trendInvoices = withContext(Dispatchers.IO) { dao.getInvoicesBetween(fromMs, toMs).filter { branch == "ALL" || it.pointCode == branch } }
        val span = (toMs - fromMs).coerceAtLeast(1L)
        val weeklyTotals = MutableList(4) { 0.0 }
        trendInvoices.forEach { invoice ->
            val bucket = (((invoice.createdAt - fromMs).coerceAtLeast(0L) * 4L) / span).toInt().coerceIn(0, 3)
            weeklyTotals[bucket] += invoice.total
        }
        var cumulative = 0.0
        weeklySales = weeklyTotals.map { cumulative += it; cumulative }
        archive = withContext(Dispatchers.IO) {
            val invoices = dao.getInvoicesBetween(fromMs, toMs).filter { branch == "ALL" || it.pointCode == branch }
            val purchases = dao.getPurchasesBetween(fromMs, toMs, branch)
            val expenses = dao.getExpensesBetween(fromMs, toMs, branch)
            val customers = dao.getAllCustomerLedgerOnce().filter { it.createdAt >= fromMs && it.createdAt < toMs }
            val suppliers = dao.getAllSupplierLedgerOnce().filter { it.createdAt >= fromMs && it.createdAt < toMs }
            val issued = dao.getAllIssuedReportsOnce().filter { it.issuedAt >= fromMs && it.issuedAt < toMs }
            val invoiceItems = dao.getAllInvoiceItemsOnce().groupBy { it.invoiceUuid }
            buildList {
                invoices.forEach { invoice ->
                    val lines = invoiceItems[invoice.invoiceUuid].orEmpty().map { "الصنف: ${it.itemName} | الكمية: ${it.quantity} | السعر: ${it.unitPrice} | الإجمالي: ${it.lineTotal}" }
                    add(AccountingArchiveRow("SALES", "INV-" + invoice.invoiceNumber, invoice.customerName, invoice.paymentMethod,
                        invoice.total, invoice.createdAt, details = listOf("العميل: ${invoice.customerName}", "الجوال: ${invoice.customerPhone.orEmpty()}",
                            "الفرع: ${invoice.pointCode}", "الخصم: ${invoice.discount}", "الضريبة: ${invoice.taxAmount}") + lines, invoiceEntity = invoice, invoiceItems = invoiceItems[invoice.invoiceUuid].orEmpty()))
                }
                purchases.forEach { purchase ->
                    val lines = dao.getPurchaseItems(purchase.purchaseUuid).map { "الصنف: ${it.itemName} | الكمية: ${it.quantity} | التكلفة: ${it.unitCost} | الإجمالي: ${it.lineTotal}" }
                    add(AccountingArchiveRow("PURCHASES", purchase.purchaseNumber, purchase.supplierName, purchase.paymentMethod,
                        purchase.total, purchase.createdAt, details = listOf("المورد: ${purchase.supplierName}", "مرجع المورد: ${purchase.supplierInvoiceRef}",
                            "الخصم: ${purchase.discount}") + lines, attachmentPath = purchase.invoiceImagePath))
                }
                customers.forEach { add(AccountingArchiveRow("RECEIPT", "RCV-" + it.ledgerId, it.description, it.paymentMethod ?: "ALL",
                    it.credit, it.createdAt, details = listOf("البيان: ${it.description}", "مدين: ${it.debit}", "دائن: ${it.credit}",
                        "الرصيد بعد الحركة: ${it.balanceAfter}", "ملاحظات: ${it.note.orEmpty()}"))) }
                suppliers.forEach { add(AccountingArchiveRow("PAYMENT", "PAY-" + it.ledgerId, it.description, "ALL", it.paidToSupplier,
                    it.createdAt, details = listOf("البيان: ${it.description}", "المدفوع للمورد: ${it.paidToSupplier}",
                        "الرصيد بعد الحركة: ${it.balanceAfter}"))) }
                expenses.forEach { add(AccountingArchiveRow("EXPENSES", it.expenseRef, it.category + " - " + it.note, it.paymentMethod,
                    it.amount, it.createdAt, details = listOf("التصنيف: ${it.category}", "البيان: ${it.note}", "طريقة الدفع: ${it.paymentMethod}"))) }
                issued.forEach { add(AccountingArchiveRow("REPORT", it.reportRef, it.title, "ALL", it.summaryAmount, it.issuedAt, it.reportRef,
                    listOf("نوع التقرير: ${it.reportType}", "الفرع: ${it.branchFilter}",
                        "الفترة: " + SimpleDateFormat("yyyy/MM/dd", Locale.US).format(Date(it.dateFromMs)) + " - " +
                            SimpleDateFormat("yyyy/MM/dd", Locale.US).format(Date(it.dateToMs))))) }
            }.sortedByDescending { it.date }
        }
    }

    fun pickDate(initial: Long, callback: (Long) -> Unit) {
        val cal = Calendar.getInstance().apply { timeInMillis = initial }
        DatePickerDialog(context, { _, y, m, d ->
            val selected = Calendar.getInstance().apply { set(y, m, d, 0, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
            callback(selected)
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
    }

    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let { raw ->
            val ref = Regex("REF:([^|]+)").find(raw)?.groupValues?.getOrNull(1) ?: raw
            archiveSearch = ref
            val found = archive.firstOrNull { it.reference.equals(ref, true) }
            message = if (found == null) "لم يُعثر على سجل مطابق" else "تم العثور على " + found.title + " — " + found.reference
            if (found?.reportRef != null) {
                val pdf = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AmaniReports/" + found.reportRef + ".pdf")
                if (pdf.exists()) runCatching { AccountingReportPdfHelper.preview(context, pdf) }
            }
        }
    }

    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("المحاسبة والتقارير والأرشيف المرجعي", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("اليوم", "الأسبوع", "الشهر").forEach { label ->
                FilterChip(rangeName == label, {
                    rangeName = label
                    val r = when (label) {
                        "اليوم" -> AccountingAnalyticsEngine.dayRange()
                        "الأسبوع" -> AccountingAnalyticsEngine.weekRange()
                        else -> AccountingAnalyticsEngine.monthRange()
                    }
                    fromMs = r.first; toMs = r.second
                }, label = { Text(label) })
            }
            FilterChip(rangeName == "مخصصة", { rangeName = "مخصصة" }, label = { Text("مخصصة") })
        }
        if (rangeName == "مخصصة") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { pickDate(fromMs) { fromMs = it } }) { Text("من: " + SimpleDateFormat("yyyy/MM/dd", Locale.US).format(Date(fromMs))) }
                OutlinedButton(onClick = { pickDate(toMs) { toMs = it + 86_400_000L } }) { Text("إلى: " + SimpleDateFormat("yyyy/MM/dd", Locale.US).format(Date(toMs - 1))) }
            }
        }
        var branchMenu by remember { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box {
                OutlinedButton(onClick = { branchMenu = true }) { Text(if (branch == "ALL") "كل الفروع" else branch) }
                DropdownMenu(branchMenu, { branchMenu = false }) {
                    (listOf("ALL") + branchCodes).distinct().forEach { code ->
                        DropdownMenuItem(text = { Text(if (code == "ALL") "كل الفروع" else code) }, onClick = { branch = code; branchMenu = false })
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            Button(onClick = { expenseDialog = true }) { Text("+ تسجيل مصروف") }
        }
        ScrollableTabRow(selectedTabIndex = tab) {
            listOf("المتابعة", "الميزانية", "تقارير PDF", "التنبؤ والركود", "السجلات").forEachIndexed { i, title ->
                Tab(tab == i, { tab = i }, text = { Text(title, maxLines = 1) })
            }
        }
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color.White),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFE5E9EF))
        ) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
        when (tab) {
            0 -> snapshot?.let { AccountingDashboard(it) } ?: AccountingLoading()
            1 -> snapshot?.let { AccountingBalance(it, settings?.openingCapital ?: 0.0) } ?: AccountingLoading()
            2 -> AccountingReports(fromMs, toMs, branch, busy, { busy = it }, { message = it }, { previewPdf = it })
            3 -> snapshot?.let { AccountingForecast(it, weeklySales) } ?: AccountingLoading()
            else -> AccountingArchive(archive, archiveType, { archiveType = it }, archivePayment, { archivePayment = it },
                archiveSearch, { archiveSearch = it }, { scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("امسح الرمز المرجعي").setBeepEnabled(false)) },
                { row ->
                    if (row.type == "REPORT" && row.reportRef != null) {
                        val pdf = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AmaniReports/" + row.reportRef + ".pdf")
                        if (pdf.exists()) previewPdf = pdf
                        else row.reportEntity?.let { report ->
                            scope.launch {
                                runCatching { AccountingReportPdfHelper.save(context, dao, report.reportType, report.dateFromMs,
                                    report.dateToMs, report.branchFilter, previewOnly = true) }
                                    .onSuccess { previewPdf = it }.onFailure { message = it.localizedMessage ?: "تعذرت إعادة إنشاء التقرير" }
                            }
                        } ?: run { message = "تعذر العثور على بيانات التقرير لإعادة إنشائه" }
                    } else if (row.type == "SALES" && row.invoiceEntity != null) {
                        val currentSettings = settings
                        if (currentSettings == null) message = "إعدادات المتجر غير جاهزة"
                        else runCatching {
                            InvoicePdfHelper.createInvoicePdfFile(context, InvoiceWithItems(row.invoiceEntity, row.invoiceItems), currentSettings)
                        }.onSuccess { previewPdf = it }.onFailure { message = it.localizedMessage ?: "تعذرت معاينة فاتورة المبيعات" }
                    } else {
                        runCatching { ArchiveRecordPdfHelper.create(context, archiveTypeLabel(row.type), row.reference, row.date,
                            row.details.ifEmpty { listOf(row.title, "طريقة الدفع: ${row.method}") }, row.amount, row.attachmentPath) }
                            .onSuccess { previewPdf = it }.onFailure { message = it.localizedMessage ?: "تعذرت معاينة السجل" }
                    }
                })
        }
        }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) }
        }
        }
    }
    previewPdf?.let { file -> PdfPreviewDialog(file) { previewPdf = null } }
    if (expenseDialog) AccountingExpenseDialog({ expenseDialog = false }) { category, note, amount, method ->
        scope.launch {
            busy = true
            runCatching {
                withContext(Dispatchers.IO) {
                    val now = System.currentTimeMillis()
                    val ref = "EXP-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))
                    dao.insertExpense(ExpenseEntity(expenseRef = ref, pointCode = settings?.pointCode ?: "P01",
                        category = category, note = note, amount = amount, paymentMethod = method, createdAt = now))
                    runCatching { DatabaseBackupManager.autoSyncToFixedFile(context.applicationContext).getOrThrow() }
                }
            }.onSuccess { message = "تم حفظ المصروف" }.onFailure { message = it.message ?: "تعذر حفظ المصروف" }
            busy = false; expenseDialog = false
        }
    }
}

@Composable private fun AccountingLoading() { Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }

@Composable private fun AccountingKpi(label: String, value: Double, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    Card(modifier) { Column(Modifier.padding(9.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall)
        Text(String.format(Locale.US, "%,.2f", value), color = color, fontWeight = FontWeight.Bold, maxLines = 1)
    } }
}

@Composable private fun AccountingDashboard(s: AccountingSnapshot) {
    val colors = listOf(Color(0xFF23395B), Color(0xFFF28C28), Color(0xFFE05252), Color(0xFF15966B))
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AccountingKpi("المبيعات", s.sales, Modifier.weight(1f))
            AccountingKpi("صافي الربح", s.netProfit, Modifier.weight(1f), if (s.netProfit < 0) MaterialTheme.colorScheme.error else colors[3])
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AccountingKpi("المصروفات", s.expenses, Modifier.weight(1f))
            AccountingKpi("تكلفة البضاعة", s.costOfGoods, Modifier.weight(1f))
        }
        Text("مقارنة الأداء المالي", fontWeight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            listOf(s.sales, s.costOfGoods, s.expenses, s.netProfit).forEachIndexed { index, value ->
                Text(String.format(Locale.US, "%.0f", value), color = colors[index], fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
            }
        }
        Canvas(Modifier.fillMaxWidth().height(200.dp)) {
            val values = listOf(s.sales, s.costOfGoods, s.expenses, s.netProfit).map { it.coerceAtLeast(0.0) }
            val maxValue = (values.maxOrNull() ?: 0.0).coerceAtLeast(1.0)
            val left = 26.dp.toPx(); val right = 8.dp.toPx(); val top = 26.dp.toPx(); val bottom = 12.dp.toPx()
            val chartHeight = size.height - top - bottom
            for (i in 0..4) {
                val y = top + chartHeight * i / 4f
                drawLine(Color(0xFFE5EAF0), androidx.compose.ui.geometry.Offset(left, y), androidx.compose.ui.geometry.Offset(size.width - right, y), 1.dp.toPx())
            }
            val slot = (size.width - left - right) / 4f
            values.forEachIndexed { index, value ->
                val h = (value / maxValue).toFloat() * chartHeight
                val x = left + slot * index + slot * 0.25f
                val w = slot * 0.5f
                drawRoundRect(colors[index], androidx.compose.ui.geometry.Offset(x, top + chartHeight - h),
                    androidx.compose.ui.geometry.Size(w, h.coerceAtLeast(2.dp.toPx())),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(7.dp.toPx()))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            listOf("المبيعات", "التكلفة", "المصروفات", "صافي الربح").forEachIndexed { i, label ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("●", color = colors[i])
                    Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        }
        Divider(color = Color(0xFFE5E9EF))
        Text("توزيع الأرصدة والسيولة", fontWeight = FontWeight.Bold)
        val values = listOf(s.cash, s.bank, s.customerReceivables, s.inventoryAtCost, s.supplierPayables).map { it.coerceAtLeast(0.0) }
        val labels = listOf("الصندوق", "البنك", "العملاء", "المخزون", "الموردين")
        val donutColors = listOf(Color(0xFF168577), Color(0xFF4A78B8), Color(0xFFD18B32), Color(0xFF9B6BB0), Color(0xFFE05252))
        val total = values.sum()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize().padding(8.dp)) {
                    var startAngle = -90f
                    values.forEachIndexed { index, value ->
                        val sweep = if (total > 0.0) (value / total * 360.0).toFloat() else 0f
                        drawArc(donutColors[index], startAngle, sweep, false, style = Stroke(width = 24.dp.toPx()))
                        startAngle += sweep
                    }
                    if (total <= 0.0) drawArc(Color(0xFFE5E9EF), 0f, 360f, false, style = Stroke(width = 24.dp.toPx()))
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("الإجمالي", style = MaterialTheme.typography.labelSmall)
                    Text(String.format(Locale.US, "%.0f", total), fontWeight = FontWeight.Bold)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                labels.forEachIndexed { index, label ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("●", color = donutColors[index])
                        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        Text(String.format(Locale.US, "%.0f", values[index]), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        Text("ضريبة المخرجات: " + String.format(Locale.US, "%.2f", s.vatCollected) + " ر.س", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable private fun AccountingBalance(s: AccountingSnapshot, capital: Double) {
    val cashBank = (s.cash + s.bank).coerceAtLeast(0.0)
    val customers = s.customerReceivables.coerceAtLeast(0.0)
    val inventory = s.inventoryAtCost.coerceAtLeast(0.0)
    val liabilities = (s.supplierPayables + s.vatCollected).coerceAtLeast(0.0)
    val equity = s.equity.coerceAtLeast(0.0)
    val segmentColors = listOf(Color(0xFF168577), Color(0xFF4A78B8), Color(0xFFD18B32), Color(0xFFE05252), Color(0xFF23395B))
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("الأصول والالتزامات وحقوق الملكية", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Text(String.format(Locale.US, "%.0f", s.assets), color = Color(0xFF168577), fontWeight = FontWeight.Bold)
            Text(String.format(Locale.US, "%.0f", liabilities + equity), color = Color(0xFF23395B), fontWeight = FontWeight.Bold)
        }
        Canvas(Modifier.fillMaxWidth().height(200.dp)) {
            val bars = listOf(listOf(cashBank, customers, inventory), listOf(liabilities, equity))
            val maxTotal = bars.maxOf { it.sum() }.coerceAtLeast(1.0)
            val top = 20.dp.toPx()
            val bottom = 20.dp.toPx()
            val chartHeight = size.height - top - bottom
            for (i in 0..4) {
                val y = top + chartHeight * i / 4f
                drawLine(Color(0xFFE5E9EF), androidx.compose.ui.geometry.Offset(12.dp.toPx(), y), androidx.compose.ui.geometry.Offset(size.width - 12.dp.toPx(), y), 1.dp.toPx())
            }
            bars.forEachIndexed { barIndex, segments ->
                val x = if (barIndex == 0) size.width * 0.27f else size.width * 0.65f
                val barWidth = size.width * 0.18f
                var yBottom = top + chartHeight
                segments.forEachIndexed { segmentIndex, amount ->
                    val height = (amount / maxTotal).toFloat() * chartHeight
                    yBottom -= height
                    drawRoundRect(
                        segmentColors[if (barIndex == 0) segmentIndex else segmentIndex + 3],
                        androidx.compose.ui.geometry.Offset(x, yBottom),
                        androidx.compose.ui.geometry.Size(barWidth, height.coerceAtLeast(if (amount > 0.0) 2.dp.toPx() else 0f)),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx())
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Text("الأصول", fontWeight = FontWeight.Bold)
            Text("الالتزامات وحقوق الملكية", fontWeight = FontWeight.Bold)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Card(Modifier.weight(1f), border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFE5E9EF))) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("الأصول", fontWeight = FontWeight.Bold)
                    Text("الصندوق والبنك: " + String.format(Locale.US, "%.2f", cashBank))
                    Text("العملاء: " + String.format(Locale.US, "%.2f", customers))
                    Text("المخزون: " + String.format(Locale.US, "%.2f", inventory))
                    Text("الإجمالي: " + String.format(Locale.US, "%.2f", s.assets), fontWeight = FontWeight.Bold)
                }
            }
            Card(Modifier.weight(1f), border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFE5E9EF))) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("الالتزامات وحقوق الملكية", fontWeight = FontWeight.Bold)
                    Text("الالتزامات: " + String.format(Locale.US, "%.2f", liabilities))
                    Text("حقوق الملكية: " + String.format(Locale.US, "%.2f", equity))
                    Text("الإجمالي: " + String.format(Locale.US, "%.2f", liabilities + equity), fontWeight = FontWeight.Bold)
                }
            }
        }
        Text("رأس المال: " + String.format(Locale.US, "%.2f", capital) + " ر.س")
        Text("فرق التوازن: " + String.format(Locale.US, "%.2f", s.balanceGap) + " ر.س",
            color = if (kotlin.math.abs(s.balanceGap) < 0.01) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
    }
}

@Composable private fun AccountingReports(from: Long, to: Long, branch: String, busy: Boolean, setBusy: (Boolean) -> Unit, message: (String) -> Unit, onPreview: (File) -> Unit) {
    val context = LocalContext.current; val dao = remember { PosDatabase.getInstance(context).posDao() }; val scope = rememberCoroutineScope()
    val types = listOf("SALES" to "المبيعات", "PURCHASES" to "المشتريات", "DEBTS" to "مديونية العملاء والموردين",
        "EXPENSES" to "المصروفات والأرباح", "BALANCE" to "الميزانية العمومية", "VAT" to "ضريبة القيمة المضافة")
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text("الفترة والفرع المحددان يطبّقان على التقارير الستة.", style = MaterialTheme.typography.bodySmall)
        types.forEach { item ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(item.second, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    Button(enabled = !busy, onClick = {
                        scope.launch {
                            setBusy(true)
                            runCatching { AccountingReportPdfHelper.save(context, dao, item.first, from, to, branch, previewOnly = true) }
                                .onSuccess { file -> message("تم تجهيز التقرير للمعاينة"); onPreview(file) }
                                .onFailure { message(it.message ?: "تعذر إنشاء التقرير") }
                            setBusy(false)
                        }
                    }) { Icon(Icons.Default.Visibility, contentDescription = null); Spacer(Modifier.width(5.dp)); Text("معاينة التقرير") }
                    TextButton(enabled = !busy, onClick = {
                        scope.launch {
                            setBusy(true)
                            runCatching { AccountingReportPdfHelper.save(context, dao, item.first, from, to, branch) }
                                .onSuccess { AccountingReportPdfHelper.share(context, it); message("تم تجهيز التقرير للمشاركة") }
                                .onFailure { message(it.message ?: "تعذرت المشاركة") }
                            setBusy(false)
                        }
                    }) { Text("مشاركة") }
                }
            }
        }
    }
}

@Composable private fun AccountingForecast(s: AccountingSnapshot, weeklySales: List<Double>) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text("المبيعات الفعلية والتوقع حتى نهاية الفترة", fontWeight = FontWeight.Bold)
        Text("المبيعات المتوقعة: " + String.format(Locale.US, "%,.2f", s.projectedMonthSales) + " ر.س")
        Text("صافي الربح المتوقع: " + String.format(Locale.US, "%,.2f", s.projectedMonthProfit) + " ر.س")
        Canvas(Modifier.fillMaxWidth().height(200.dp)) {
            val actual = if (weeklySales.size == 4) weeklySales else List(4) { 0.0 }
            val forecast = actual.toMutableList()
            forecast[3] = maxOf(s.projectedMonthSales, actual[2])
            val maxValue = (forecast.maxOrNull() ?: 0.0).coerceAtLeast(1.0)
            val left = 26.dp.toPx()
            val right = 12.dp.toPx()
            val top = 18.dp.toPx()
            val bottom = 28.dp.toPx()
            val chartHeight = size.height - top - bottom
            val chartWidth = size.width - left - right
            for (i in 0..4) {
                val y = top + chartHeight * i / 4f
                drawLine(Color(0xFFE5E9EF), androidx.compose.ui.geometry.Offset(left, y), androidx.compose.ui.geometry.Offset(size.width - right, y), 1.dp.toPx())
            }
            val actualPoints = actual.mapIndexed { i, value ->
                androidx.compose.ui.geometry.Offset(left + chartWidth * i / 3f, top + chartHeight - (value / maxValue).toFloat() * chartHeight)
            }
            val forecastPoints = forecast.mapIndexed { i, value ->
                androidx.compose.ui.geometry.Offset(left + chartWidth * i / 3f, top + chartHeight - (value / maxValue).toFloat() * chartHeight)
            }
            for (i in 0 until 3) drawLine(Color(0xFF23395B), actualPoints[i], actualPoints[i + 1], 3.dp.toPx())
            for (i in 0 until 3) {
                val a = forecastPoints[i]
                val b = forecastPoints[i + 1]
                val dx = b.x - a.x
                val dy = b.y - a.y
                val length = kotlin.math.sqrt(dx * dx + dy * dy)
                val count = (length / (7.dp.toPx())).toInt().coerceAtLeast(1)
                for (j in 0 until count step 2) {
                    val t1 = j.toFloat() / count
                    val t2 = (j + 1).coerceAtMost(count).toFloat() / count
                    drawLine(Color(0xFF15966B),
                        androidx.compose.ui.geometry.Offset(a.x + dx * t1, a.y + dy * t1),
                        androidx.compose.ui.geometry.Offset(a.x + dx * t2, a.y + dy * t2), 2.dp.toPx())
                }
            }
            actualPoints.forEach { drawCircle(Color(0xFF23395B), 4.dp.toPx(), it) }
            forecastPoints.forEach { drawCircle(Color(0xFF15966B), 4.dp.toPx(), it) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            listOf("الأسبوع 1", "الأسبوع 2", "الأسبوع 3", "الأسبوع 4").forEach { Text(it, style = MaterialTheme.typography.labelSmall) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("● المبيعات الفعلية", color = Color(0xFF23395B), style = MaterialTheme.typography.labelSmall)
            Text("┄ توقع نهاية الفترة", color = Color(0xFF15966B), style = MaterialTheme.typography.labelSmall)
        }
        Text("تقدير أيام نفاد المخزون حسب معدل البيع خلال الشهر", fontWeight = FontWeight.Bold)
        s.stockoutForecasts.take(20).forEach { Text("• " + it.first + ": نحو " + it.second + " يوم", style = MaterialTheme.typography.bodySmall) }
        Text("أصناف تحتاج إعادة طلب (" + s.lowStockProducts.size + ")", fontWeight = FontWeight.Bold)
        s.lowStockProducts.take(30).forEach { Text("• " + it, style = MaterialTheme.typography.bodySmall) }
        Text("أصناف راكدة لأكثر من 14 يوماً وقيمة مخزونها بالتكلفة", fontWeight = FontWeight.Bold)
        s.staleProducts.take(30).forEach { Text("• " + it.first + " — " + String.format(Locale.US, "%,.2f", it.second) + " ر.س", style = MaterialTheme.typography.bodySmall) }
        Text("عملاء متأخرون في السداد (آخر حركة مدينة أقدم من 30 يوماً)", fontWeight = FontWeight.Bold)
        s.overdueCustomers.take(20).forEach { Text("• " + it.first + " — " + String.format(Locale.US, "%,.2f", it.second) + " ر.س", style = MaterialTheme.typography.bodySmall) }
        Text("مقترحات التحسين: تحصيل الذمم المتأخرة أولاً، ثم معالجة الأصناف الراكدة، ثم طلب الأصناف التي اقترب نفادها.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable private fun AccountingArchive(rows: List<AccountingArchiveRow>, type: String, setType: (String) -> Unit,
    payment: String, setPayment: (String) -> Unit, search: String, setSearch: (String) -> Unit,
    scan: () -> Unit, onPreview: (AccountingArchiveRow) -> Unit) {
    val types = listOf("ALL" to "الكل", "SALES" to "مبيعات", "PURCHASES" to "مشتريات", "RECEIPT" to "قبض", "PAYMENT" to "صرف", "EXPENSES" to "مصروفات", "REPORT" to "تقارير")
    val filtered = rows.filter { (type == "ALL" || it.type == type) && (payment == "ALL" || it.method == payment) &&
        (search.isBlank() || it.reference.contains(search, true) || it.title.contains(search, true)) }
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(search, setSearch, Modifier.fillMaxWidth(), singleLine = true, label = { Text("بحث بالرقم المرجعي") },
            trailingIcon = { IconButton(onClick = scan) { Icon(Icons.Default.QrCodeScanner, contentDescription = "مسح QR مرجعي") } })
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) { types.forEach { FilterChip(type == it.first, { setType(it.first) }, label = { Text(it.second) }) } }
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            listOf("ALL" to "الكل", "CASH" to "نقدي", "CARD" to "شبكة", "CREDIT" to "آجل").forEach { FilterChip(payment == it.first, { setPayment(it.first) }, label = { Text(it.second) }) }
        }
        Text("عدد السجلات: " + filtered.size, style = MaterialTheme.typography.labelSmall)
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            filtered.forEach { row ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(row.reference, fontWeight = FontWeight.Bold)
                            Text(row.title, style = MaterialTheme.typography.bodySmall)
                            Text(row.type + " • " + SimpleDateFormat("yyyy/MM/dd", Locale.US).format(Date(row.date)) + " • " + row.method, style = MaterialTheme.typography.labelSmall)
                        }
                        Text(String.format(Locale.US, "%,.2f", row.amount), fontWeight = FontWeight.Bold)
                        OutlinedButton(onClick = { onPreview(row) }) { Icon(Icons.Default.Visibility, contentDescription = null); Spacer(Modifier.width(4.dp)); Text("معاينة") }
                    }
                }
            }
        }
    }
}

@Composable private fun AccountingExpenseDialog(onDismiss: () -> Unit, onSave: (String, String, Double, String) -> Unit) {
    var category by remember { mutableStateOf("إيجار المحل") }; var note by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }; var method by remember { mutableStateOf("CASH") }; var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("تسجيل مصروف تشغيلي") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                var expanded by remember { mutableStateOf(false) }
                Box {
                    OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) { Text(category) }
                    DropdownMenu(expanded, { expanded = false }) {
                        listOf("إيجار المحل", "كهرباء ومياه", "رواتب", "نقل وتوصيل", "صيانة ونثريات").forEach {
                            DropdownMenuItem(text = { Text(it) }, onClick = { category = it; expanded = false })
                        }
                    }
                }
                OutlinedTextField(note, { note = it }, label = { Text("البيان") })
                OutlinedTextField(amount, { amount = it }, label = { Text("المبلغ") })
                Row { FilterChip(method == "CASH", { method = "CASH" }, label = { Text("نقدي") }); FilterChip(method == "CARD", { method = "CARD" }, label = { Text("شبكة") }) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { Button(onClick = {
            val n = amount.toDoubleOrNull()
            if (note.isBlank() || n == null || !n.isFinite() || n <= 0.0) error = "أدخل البيان والمبلغ بشكل صحيح"
            else onSave(category, note.trim(), n, method)
        }) { Text("حفظ المصروف") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}

private fun archiveTypeLabel(type: String): String = when (type) { "SALES" -> "فاتورة مبيعات"; "PURCHASES" -> "فاتورة مشتريات"; "RECEIPT" -> "سند قبض"; "PAYMENT" -> "سند صرف"; "EXPENSES" -> "سند مصروف"; else -> "تقرير PDF" }
