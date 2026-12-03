package com.alaseelpro.amani

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.alaseelpro.amani.data.local.InvoiceEntity
import com.alaseelpro.amani.printer.ReceiptBitmapRenderer
import com.alaseelpro.amani.printer.ReceiptData
import com.alaseelpro.amani.printer.ReceiptLine
import com.alaseelpro.amani.printer.EscPosWifiPrinter
import com.alaseelpro.amani.util.InvoiceWithItems
import com.alaseelpro.amani.util.InvoicePdfHelper
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val historyDateFormat = SimpleDateFormat("yyyy/MM/dd  HH:mm", Locale("ar", "SA"))

@Composable
fun LocalInvoiceHistoryScreen(viewModel: PosViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val invoices by viewModel.invoices.collectAsState()
    val settings by viewModel.settings.collectAsState()
    var search by rememberSaveable { mutableStateOf("") }
    var paymentFilter by rememberSaveable { mutableStateOf("ALL") }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var previewInvoiceWithItems by remember { mutableStateOf<InvoiceWithItems?>(null) }
    var loadingInvoice by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var localSection by rememberSaveable { mutableIntStateOf(0) }

    val filtered = invoices.filter { invoice ->
        val matchesSearch = search.isBlank() ||
            invoice.invoiceNumber.contains(search.trim(), ignoreCase = true) ||
            invoice.customerName.contains(search.trim(), ignoreCase = true)
        val matchesPayment = paymentFilter == "ALL" || invoice.paymentMethod == paymentFilter
        matchesSearch && matchesPayment
    }

    Column(Modifier.fillMaxSize()) {
        if (!BuildConfig.IS_BRANCH_APP) {
            TabRow(selectedTabIndex = localSection) {
                Tab(selected = localSection == 0, onClick = { localSection = 0 }, text = { Text("سجل الفواتير") })
                Tab(selected = localSection == 1, onClick = { localSection = 1 }, text = { Text("المحاسبة والتقارير") })
            }
        }
        if (BuildConfig.IS_BRANCH_APP || localSection == 0) {
            Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.History, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text("السجل المحلي", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }
        Text("الفواتير المحفوظة على هذا الجهاز", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("بحث برقم الفاتورة أو اسم العميل") }
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            listOf("ALL" to "الكل", "CASH" to "نقدي", "CARD" to "شبكة", "CREDIT" to "آجل").forEach { (code, label) ->
                FilterChip(
                    selected = paymentFilter == code,
                    onClick = { paymentFilter = code },
                    label = { Text(label) }
                )
            }
        }
        Text("عدد الفواتير: ${filtered.size}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (filtered.isEmpty()) {
            Column(Modifier.fillMaxWidth().weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text(if (invoices.isEmpty()) "لا توجد فواتير محفوظة محلياً بعد" else "لا توجد فواتير مطابقة للبحث")
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filtered, key = { it.invoiceUuid }) { invoice ->
                    LocalInvoiceCard(
                        invoice = invoice,
                        busy = loadingInvoice == invoice.invoiceUuid,
                        onSavePdf = {
                            loadingInvoice = invoice.invoiceUuid
                            scope.launch {
                                runCatching {
                                    val savedItems = viewModel.getInvoiceItems(invoice.invoiceUuid)
                                    InvoicePdfHelper.savePdfToDownloads(context, InvoiceWithItems(invoice, savedItems), settings ?: error("إعدادات المتجر غير جاهزة"))
                                }.onSuccess { result -> result.onSuccess { message = "تم حفظ PDF في $it" }.onFailure { message = it.message ?: "تعذر حفظ PDF" } }
                                    .onFailure { message = it.message ?: "تعذر حفظ PDF" }
                                loadingInvoice = null
                            }
                        },
                        onPreview = {
                            loadingInvoice = invoice.invoiceUuid
                            scope.launch {
                                runCatching {
                                    val items = viewModel.getInvoiceItems(invoice.invoiceUuid)
                                    previewInvoiceWithItems = InvoiceWithItems(invoice, items)
                                    val bitmap = ReceiptBitmapRenderer.render(
                                        ReceiptData(
                                            storeName = settings?.storeName.orEmpty().ifBlank { "أرجوان الخير" },
                                            storePhone = settings?.storePhone.orEmpty(),
                                            invoiceNumber = invoice.invoiceNumber,
                                            pointCode = invoice.pointCode,
                                            customerName = invoice.customerName,
                                            customerPhone = invoice.customerPhone,
                                            paymentMethod = invoice.paymentMethod,
                                            createdAt = invoice.createdAt,
                                            items = items.map { ReceiptLine(it.itemName, it.quantity, it.unitPrice, it.lineTotal) },
                                            discount = invoice.discount,
                                            subtotal = invoice.subtotal,
                                            total = invoice.total,
                                            footerText = settings?.footerText.orEmpty(),
                                            qrPayload = invoice.qrPayload ?: ("REF:INV-" + invoice.invoiceNumber + "|DATE:" + java.text.SimpleDateFormat("yyyy/MM/dd", java.util.Locale.US).format(java.util.Date(invoice.createdAt))),
                                            paperWidthMm = settings?.paperWidthMm ?: 58,
                                             storeAddress = settings?.storeAddress.orEmpty(),
                                             storeLogoPath = settings?.storeLogoPath.orEmpty()
                                        )
                                    )
                                    preview = bitmap
                                }.onFailure { message = it.message ?: "تعذرت قراءة الفاتورة" }
                                loadingInvoice = null
                            }
                        },
                        onShare = {
                            loadingInvoice = invoice.invoiceUuid
                            scope.launch {
                                runCatching {
                                    val items = viewModel.getInvoiceItems(invoice.invoiceUuid)
                                    InvoicePdfHelper.shareInvoiceAsPdf(
                                        context = context,
                                        invoiceWithItems = InvoiceWithItems(invoice, items),
                                        settings = settings ?: error("إعدادات المتجر غير جاهزة")
                                    )
                                }.onFailure { message = it.message ?: "تعذرت مشاركة الفاتورة" }
                                loadingInvoice = null
                            }
                        }
                    )
                }
            }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        } else {
            AccountingScreen()
        }
    }

    preview?.let { bitmap ->
        ReceiptPreviewDialog(
            bitmap = bitmap,
            printerMac = settings?.printerMac,
            printerType = settings?.printerType ?: "BLUETOOTH",
            printerIp = settings?.printerIp.orEmpty(),
            printerPort = settings?.printerPort ?: 9100,
            invoiceWithItems = previewInvoiceWithItems,
            settings = settings,
            onDismiss = { preview = null; previewInvoiceWithItems = null }
        )
    }
}

@Composable
private fun LocalInvoiceCard(
    invoice: InvoiceEntity,
    busy: Boolean,
    onPreview: () -> Unit,
    onSavePdf: () -> Unit,
    onShare: () -> Unit
) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("فاتورة ${invoice.invoiceNumber}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text(
                    if (invoice.syncStatus.equals("SYNCED", true)) "تمت المزامنة" else "محلي بانتظار المزامنة",
                    color = if (invoice.syncStatus.equals("SYNCED", true)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                    style = MaterialTheme.typography.labelSmall
                )
            }
            Text("العميل: ${invoice.customerName}")
            Text("التاريخ: ${historyDateFormat.format(Date(invoice.createdAt))}", style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("الدفع: ${when (invoice.paymentMethod) { "CASH" -> "نقدي"; "CARD" -> "شبكة"; "CREDIT" -> "آجل"; else -> invoice.paymentMethod }}")
                Text("${historyMoney(invoice.total)} ر.س", fontWeight = FontWeight.Bold)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = onPreview, enabled = !busy, modifier = Modifier.weight(1f)) {
                    if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Default.Print, contentDescription = null)
                    Text("معاينة وطباعة")
                }
                OutlinedButton(onClick = onSavePdf, enabled = !busy, modifier = Modifier.weight(1f)) {
                    Text("حفظ PDF")
                }
                OutlinedButton(onClick = onShare, enabled = !busy, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.Share, contentDescription = null)
                    Text("مشاركة واتساب")
                }
            }
        }
    }
}

private fun historyMoney(value: Double): String = String.format(Locale.US, "%,.2f", value)
