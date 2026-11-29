package com.alaseelpro.amani

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.alaseelpro.amani.data.local.CustomerEntity
import com.alaseelpro.amani.data.local.CustomerLedgerEntity
import com.alaseelpro.amani.util.StatementFilter
import com.alaseelpro.amani.util.StatementPdfHelper
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.platform.LocalContext
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val customerMoneyFormat = DecimalFormat("#,##0.00")
private fun customerMoney(value: Double) = "${customerMoneyFormat.format(value)} ر.س"

@Composable
fun CustomerAccountsScreen(viewModel: PosViewModel) {
    val customers by viewModel.customers.collectAsState()
    val summary by viewModel.customerSummary.collectAsState()
    var search by rememberSaveable { mutableStateOf("") }
    var editorCustomer by remember { mutableStateOf<CustomerEntity?>(null) }
    var editorOpen by rememberSaveable { mutableStateOf(false) }
    var receiptCustomer by remember { mutableStateOf<CustomerEntity?>(null) }
    var statementCustomer by remember { mutableStateOf<CustomerEntity?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text("حسابات العملاء", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("الأرصدة والائتمان وسندات القبض", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(onClick = { editorCustomer = null; editorOpen = true }) {
                Icon(Icons.Default.Add, contentDescription = null)
                Text("إضافة")
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            SummaryTile("المستحقات", customerMoney(summary.totalReceivables), Modifier.weight(1f))
            SummaryTile("العملاء", summary.customerCount.toString(), Modifier.weight(1f))
            SummaryTile("بلغوا الحد", summary.creditLimitReachedCount.toString(), Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = search,
            onValueChange = { search = it; viewModel.setSearchQuery(it) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("بحث بالاسم أو رقم الجوال") },
            singleLine = true
        )
        Spacer(Modifier.height(8.dp))
        if (customers.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text("لا توجد نتائج مطابقة", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(customers, key = { it.customerId }) { customer ->
                    CustomerAccountCard(
                        customer,
                        onEdit = { editorCustomer = customer; editorOpen = true },
                        onReceipt = { receiptCustomer = customer },
                        onStatement = { statementCustomer = customer }
                    )
                }
            }
        }
    }

    if (editorOpen) {
        CustomerEditDialog(editorCustomer, onDismiss = { editorOpen = false }) { name, phone, limit, opening ->
            viewModel.saveCustomer(editorCustomer?.customerId, name, phone, limit, opening) { result ->
                feedback = result.fold({ "تم حفظ العميل بنجاح" }, { it.message ?: "تعذر حفظ العميل" })
                if (result.isSuccess) editorOpen = false
            }
        }
    }
    receiptCustomer?.let { customer ->
        CustomerReceiptDialog(customer, onDismiss = { receiptCustomer = null }) { amount, method, note ->
            viewModel.receivePayment(customer.customerId, amount, method, note) { result ->
                feedback = result.fold({ "تم تسجيل سند القبض وتحديث الرصيد" }, { it.message ?: "تعذر تسجيل السند" })
                if (result.isSuccess) receiptCustomer = null
            }
        }
    }
    statementCustomer?.let { customer ->
        CustomerStatementDialog(customer, viewModel) { statementCustomer = null }
    }
    feedback?.let { message ->
        AlertDialog(
            onDismissRequest = { feedback = null },
            confirmButton = { TextButton(onClick = { feedback = null }) { Text("حسناً") } },
            title = { Text("حسابات العملاء") },
            text = { Text(message) }
        )
    }
}

@Composable
private fun SummaryTile(title: String, value: String, modifier: Modifier) {
    Card(modifier, shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(9.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun CustomerAccountCard(
    customer: CustomerEntity,
    onEdit: () -> Unit,
    onReceipt: () -> Unit,
    onStatement: () -> Unit
) {
    val hasLimit = customer.creditLimit > 0.0
    val reached = hasLimit && customer.balance >= customer.creditLimit
    val ratio = if (hasLimit) (customer.balance / customer.creditLimit).toFloat().coerceIn(0f, 1f) else 0f
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(15.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(customer.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(customer.phone ?: "لا يوجد رقم جوال", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(customerMoney(customer.balance), fontWeight = FontWeight.Bold, color = if (reached) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                    Text("الرصيد المستحق", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (hasLimit) {
                LinearProgressIndicator(
                    progress = { ratio },
                    modifier = Modifier.fillMaxWidth(),
                    color = if (reached) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
                Text(
                    "استهلاك حد الائتمان: ${(customer.balance / customer.creditLimit * 100).toInt()}% من ${customerMoney(customer.creditLimit)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (reached) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text("حد الائتمان غير محدد", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                FilledTonalButton(onClick = onReceipt, enabled = customer.balance > 0.0, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.Payments, contentDescription = null)
                    Text("سند قبض")
                }
                OutlinedButton(onClick = onStatement, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.History, contentDescription = null)
                    Text("الكشف")
                }
                OutlinedButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = "تعديل")
                }
            }
        }
    }
}

@Composable
private fun CustomerEditDialog(
    customer: CustomerEntity?,
    onDismiss: () -> Unit,
    onSave: (String, String, Double, Double) -> Unit
) {
    var name by remember(customer?.customerId) { mutableStateOf(customer?.name.orEmpty()) }
    var phone by remember(customer?.customerId) { mutableStateOf(customer?.phone.orEmpty()) }
    var limit by remember(customer?.customerId) { mutableStateOf(customer?.creditLimit?.takeIf { it > 0 }?.toString().orEmpty()) }
    var opening by remember(customer?.customerId) { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (customer == null) "إضافة عميل" else "تعديل عميل") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("اسم العميل") }, singleLine = true)
                OutlinedTextField(phone, { phone = it }, label = { Text("رقم الجوال") }, singleLine = true)
                OutlinedTextField(limit, { limit = it }, label = { Text("حد الائتمان (ر.س)") }, singleLine = true)
                if (customer == null) OutlinedTextField(opening, { opening = it }, label = { Text("الرصيد الافتتاحي (ر.س)") }, singleLine = true)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(onClick = {
                val credit = if (limit.isBlank()) 0.0 else limit.toDoubleOrNull() ?: -1.0
                val initial = if (opening.isBlank()) 0.0 else opening.toDoubleOrNull() ?: -1.0
                if (name.isBlank() || credit < 0.0 || initial < 0.0) error = "تحقق من الاسم والمبالغ المدخلة"
                else onSave(name.trim(), phone, credit, initial)
            }) { Text("حفظ") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}

@Composable
private fun CustomerReceiptDialog(
    customer: CustomerEntity,
    onDismiss: () -> Unit,
    onSave: (Double, String, String) -> Unit
) {
    var amount by remember { mutableStateOf("") }
    var method by remember { mutableStateOf("CASH") }
    var note by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("سند قبض - ${customer.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("الرصيد الحالي: ${customerMoney(customer.balance)}", fontWeight = FontWeight.Medium)
                OutlinedTextField(amount, { amount = it }, label = { Text("المبلغ المستلم (ر.س)") }, singleLine = true)
                Text("طريقة الاستلام", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("CASH" to "نقدي", "BANK_TRANSFER" to "تحويل", "MADA" to "مدى").forEach { (code, label) ->
                        if (method == code) Button(onClick = { method = code }, contentPadding = PaddingValues(horizontal = 9.dp, vertical = 8.dp)) { Text(label) }
                        else OutlinedButton(onClick = { method = code }, contentPadding = PaddingValues(horizontal = 9.dp, vertical = 8.dp)) { Text(label) }
                    }
                }
                OutlinedTextField(note, { note = it }, label = { Text("ملاحظة اختيارية") }, minLines = 2)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(onClick = {
                val value = amount.toDoubleOrNull()
                if (value == null || value <= 0.0 || value > customer.balance + 0.000001) error = "أدخل مبلغاً صحيحاً لا يتجاوز الرصيد"
                else onSave(value, method, note)
            }) { Text("تأكيد القبض") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}

@Composable
private fun CustomerStatementDialog(customer: CustomerEntity, viewModel: PosViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val entries by viewModel.observeLedger(customer.customerId).collectAsState(initial = emptyList())
    val invoices by viewModel.observeCustomerInvoices(customer.customerId).collectAsState(initial = emptyList())
    val settings by viewModel.settings.collectAsState()
    var selectedName by rememberSaveable(customer.customerId) { mutableStateOf(StatementFilter.ALL.name) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val selectedFilter = StatementFilter.valueOf(selectedName)
    val rows = remember(invoices, entries, selectedFilter) {
        StatementPdfHelper.buildStatementRows(invoices, entries, selectedFilter)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("كشف حساب: " + customer.name) },
        text = {
            Column(Modifier.heightIn(max = 560.dp)) {
                Text("الرصيد الحالي: " + customerMoney(customer.balance), fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf(
                        StatementFilter.ALL to "الكل",
                        StatementFilter.CREDIT to "الآجل فقط",
                        StatementFilter.CARD to "الشبكة فقط",
                        StatementFilter.CASH to "النقد فقط"
                    ).forEach { (filter, label) ->
                        FilterChip(
                            selected = selectedFilter == filter,
                            onClick = { selectedName = filter.name },
                            label = { Text(label) }
                        )
                    }
                }
                Spacer(Modifier.height(7.dp))
                if (rows.isEmpty()) {
                    Text("لا توجد حركات مطابقة لهذا الفلتر")
                } else {
                    LazyColumn(Modifier.heightIn(max = 365.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        items(rows) { row ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(row.dayAndDate, style = MaterialTheme.typography.labelSmall)
                                    Text(row.reference, fontWeight = FontWeight.SemiBold)
                                }
                                Text(row.details, style = MaterialTheme.typography.bodySmall)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(
                                        (if (row.debit > 0.0) "مدين: " else "سداد: ") + customerMoney(row.amount),
                                        color = if (row.debit > 0.0) MaterialTheme.colorScheme.error else Color(0xFF16834A)
                                    )
                                    Text("الرصيد: " + customerMoney(row.runningBalance), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
                feedback?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(
                    enabled = settings != null,
                    onClick = {
                        val current = settings
                        if (current != null) StatementPdfHelper.saveStatementPdfToDownloads(
                            context, customer, invoices, entries, current, selectedFilter
                        ).onSuccess { feedback = "تم حفظ PDF في " + it }
                            .onFailure { feedback = it.message ?: "تعذر حفظ كشف الحساب" }
                    }
                ) { Text("حفظ PDF") }
                Button(
                    enabled = settings != null,
                    onClick = {
                        val current = settings
                        if (current != null) runCatching {
                            StatementPdfHelper.shareStatementAsPdf(context, customer, invoices, entries, current, selectedFilter)
                        }.onFailure { feedback = it.message ?: "تعذرت مشاركة ملف PDF" }
                    }
                ) { Text("مشاركة PDF") }
                TextButton(onClick = onDismiss) { Text("إغلاق") }
            }
        }
    )
}

@Composable
private fun LedgerEntryRow(entry: CustomerLedgerEntity, dateFormat: SimpleDateFormat) {
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(entry.description, fontWeight = FontWeight.SemiBold)
            Text(
                if (entry.debit > 0.0) "مدين ${customerMoney(entry.debit)}" else "دائن ${customerMoney(entry.credit)}",
                color = if (entry.debit > 0.0) MaterialTheme.colorScheme.error else Color(0xFF16834A)
            )
        }
        Text(dateFormat.format(Date(entry.createdAt)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        entry.paymentMethod?.let { method ->
            val label = when (method) {
                "CASH" -> "نقدي"
                "BANK_TRANSFER" -> "تحويل بنكي"
                "MADA" -> "شبكة مدى"
                else -> method
            }
            Text("طريقة الاستلام: $label", style = MaterialTheme.typography.bodySmall)
        }
        entry.note?.takeIf { it.isNotBlank() }?.let { Text("ملاحظة: $it", style = MaterialTheme.typography.bodySmall) }
        Text("الرصيد بعد الحركة: ${customerMoney(entry.balanceAfter)}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
    }
}
