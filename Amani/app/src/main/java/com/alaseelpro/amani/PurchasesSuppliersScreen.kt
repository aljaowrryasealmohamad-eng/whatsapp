package com.alaseelpro.amani

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.alaseelpro.amani.data.local.*
import com.alaseelpro.amani.util.SupplierStatementFilter
import com.alaseelpro.amani.util.SupplierStatementPdfHelper
import java.util.Locale

@Composable
fun PurchasesSuppliersScreen(viewModel: PosViewModel) {
    val suppliers by viewModel.suppliers.collectAsState()
    val purchases by viewModel.purchases.collectAsState()
    val products by viewModel.inventoryProducts.collectAsState()
    var addingSupplier by remember { mutableStateOf(false) }
    var selectedForPurchase by remember { mutableStateOf<SupplierEntity?>(null) }
    var selectedForPayment by remember { mutableStateOf<SupplierEntity?>(null) }
    var selectedForStatement by remember { mutableStateOf<SupplierEntity?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val owed = suppliers.sumOf { it.balanceOwed }
    val totalPurchases = purchases.sumOf { it.purchase.total }

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("ملخص المشتريات والموردين", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        Text("إجمالي المستحقات", style = MaterialTheme.typography.bodySmall)
                        Text(fmt(owed) + " ر.س", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("إجمالي المشتريات", style = MaterialTheme.typography.bodySmall)
                        Text(fmt(totalPurchases) + " ر.س", fontWeight = FontWeight.Bold)
                    }
                }
                Button(onClick = { addingSupplier = true }, modifier = Modifier.fillMaxWidth()) { Text("+ إضافة مورد") }
            }
        }
        Text("الموردون", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (suppliers.isEmpty()) {
            Text("لا يوجد موردون مسجلون بعد", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(suppliers, key = { it.supplierId }) { supplier ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(supplier.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text("الجوال: " + supplier.phone.ifBlank { "—" }, style = MaterialTheme.typography.bodySmall)
                            Text("الرصيد المستحق: " + fmt(supplier.balanceOwed) + " ر.س",
                                color = if (supplier.balanceOwed > 0.0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = { selectedForPurchase = supplier }, modifier = Modifier.weight(1f)) { Text("+ فاتورة مشتريات") }
                                OutlinedButton(onClick = { selectedForPayment = supplier }, modifier = Modifier.weight(1f)) { Text("سند صرف") }
                            }
                            OutlinedButton(onClick = { selectedForStatement = supplier }, modifier = Modifier.fillMaxWidth()) { Text("كشف حساب") }
                        }
                    }
                }
                item {
                    Text("سجل فواتير المشتريات", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                items(purchases, key = { it.purchase.purchaseUuid }) { relation ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(relation.purchase.purchaseNumber + " — " + relation.purchase.supplierName, fontWeight = FontWeight.SemiBold)
                            Text("مرجع المورد: " + relation.purchase.supplierInvoiceRef.ifBlank { "—" } +
                                " | " + paymentLabel(relation.purchase.paymentMethod))
                            Text("الإجمالي: " + fmt(relation.purchase.total) + " ر.س")
                            relation.items.forEach { line ->
                                Text("• " + line.itemName + " × " + line.quantity + " — " + fmt(line.unitCost) + " ر.س",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
        feedback?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) }
    }

    if (addingSupplier) AddSupplierDialog(
        onDismiss = { addingSupplier = false },
        onSave = { name, phone, notes ->
            viewModel.saveSupplier(name, phone, notes) { result ->
                feedback = result.fold({ "تمت إضافة المورد" }, { it.localizedMessage ?: "تعذرت إضافة المورد" })
                if (result.isSuccess) addingSupplier = false
            }
        }
    )
    selectedForPurchase?.let { supplier ->
        PurchaseInvoiceDialog(supplier, products, onDismiss = { selectedForPurchase = null }, onSave = { ref, lines, discount, method ->
            viewModel.commitPurchase(supplier.supplierId, ref, lines, discount, method) { result ->
                feedback = result.fold({ "تم حفظ فاتورة المشتريات وتحديث المخزون" }, { it.localizedMessage ?: "تعذر حفظ فاتورة المشتريات" })
                if (result.isSuccess) selectedForPurchase = null
            }
        })
    }
    selectedForPayment?.let { supplier ->
        SupplierPaymentDialog(supplier, onDismiss = { selectedForPayment = null }, onSave = { amount, method, note ->
            viewModel.commitSupplierPayment(supplier.supplierId, amount, method, note) { result ->
                feedback = result.fold({ "تم تسجيل سند الصرف وتحديث رصيد المورد" }, { it.localizedMessage ?: "تعذر تسجيل سند الصرف" })
                if (result.isSuccess) selectedForPayment = null
            }
        })
    }
    selectedForStatement?.let { supplier ->
        SupplierStatementDialog(supplier, viewModel, onDismiss = { selectedForStatement = null }, onFeedback = { feedback = it })
    }
}

@Composable
private fun AddSupplierDialog(onDismiss: () -> Unit, onSave: (String, String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("إضافة مورد") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("اسم المورد *") }, singleLine = true)
                OutlinedTextField(phone, { phone = it }, label = { Text("رقم الجوال") }, singleLine = true)
                OutlinedTextField(notes, { notes = it }, label = { Text("ملاحظات") }, minLines = 2)
            }
        },
        confirmButton = { Button(enabled = name.isNotBlank(), onClick = { onSave(name, phone, notes) }) { Text("حفظ المورد") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}

@Composable
private fun PurchaseInvoiceDialog(
    supplier: SupplierEntity,
    products: List<ProductEntity>,
    onDismiss: () -> Unit,
    onSave: (String, List<PurchaseItemEntity>, Double, String) -> Unit
) {
    var reference by remember { mutableStateOf("") }
    var itemName by remember { mutableStateOf("") }
    var productId by remember { mutableStateOf<String?>(null) }
    var productMenu by remember { mutableStateOf(false) }
    var quantity by remember { mutableStateOf("1") }
    var unitCost by remember { mutableStateOf("") }
    var discount by remember { mutableStateOf("0") }
    var payment by remember { mutableStateOf("CASH") }
    var lines by remember { mutableStateOf(listOf<PurchaseItemEntity>()) }
    var error by remember { mutableStateOf<String?>(null) }
    val subtotal = lines.sumOf { it.lineTotal }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("فاتورة مشتريات — " + supplier.name) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 540.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(reference, { reference = it }, label = { Text("مرجع فاتورة المورد") }, singleLine = true)
                Box {
                    OutlinedTextField(itemName, { itemName = it; productId = null }, modifier = Modifier.fillMaxWidth(),
                        label = { Text("اسم الصنف أو اختر من المخزون") }, singleLine = true,
                        trailingIcon = { TextButton(onClick = { productMenu = true }) { Text("المخزون") } })
                    DropdownMenu(expanded = productMenu, onDismissRequest = { productMenu = false }) {
                        products.forEach { product ->
                            DropdownMenuItem(text = { Text(product.name + " (متوفر: " + product.stockQty + ")") }, onClick = {
                                itemName = product.name
                                productId = product.productId
                                unitCost = if (product.costPrice > 0.0) product.costPrice.toString() else ""
                                productMenu = false
                            })
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(quantity, { quantity = it }, modifier = Modifier.weight(1f), label = { Text("الكمية") }, singleLine = true)
                    OutlinedTextField(unitCost, { unitCost = it }, modifier = Modifier.weight(1f), label = { Text("سعر التكلفة") }, singleLine = true)
                }
                OutlinedButton(onClick = {
                    val q = quantity.toIntOrNull()
                    val cost = unitCost.toDoubleOrNull()
                    if (itemName.isBlank() || q == null || q <= 0 || cost == null || !cost.isFinite() || cost < 0.0) {
                        error = "أدخل اسم الصنف والكمية وسعر التكلفة بشكل صحيح"
                    } else {
                        lines = lines + PurchaseItemEntity(
                            purchaseUuid = "pending", productId = productId, itemName = itemName.trim(),
                            quantity = q, unitCost = cost, lineTotal = q * cost
                        )
                        itemName = ""; productId = null; quantity = "1"; unitCost = ""; error = null
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("إضافة بند للفاتورة") }
                if (lines.isNotEmpty()) {
                    lines.forEachIndexed { index, line ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text((index + 1).toString() + ". " + line.itemName + " × " + line.quantity + " = " + fmt(line.lineTotal),
                                modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { lines = lines.toMutableList().also { it.removeAt(index) } }) { Text("حذف") }
                        }
                    }
                }
                Text("المجموع: " + fmt(subtotal) + " ر.س", fontWeight = FontWeight.SemiBold)
                OutlinedTextField(discount, { discount = it }, label = { Text("الخصم") }, singleLine = true)
                Text("طريقة الدفع", fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    listOf("CASH" to "نقدي", "CARD" to "الشبكة", "CREDIT" to "آجل").forEach { (value, label) ->
                        Row(Modifier.weight(1f).clickable { payment = value }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = payment == value, onClick = { payment = value })
                            Text(label, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Text("الصافي: " + fmt(subtotal - (discount.toDoubleOrNull() ?: 0.0)) + " ر.س", fontWeight = FontWeight.Bold)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(enabled = lines.isNotEmpty(), onClick = {
                val d = discount.toDoubleOrNull()
                if (d == null || !d.isFinite() || d < 0.0 || d > subtotal) error = "قيمة الخصم غير صحيحة"
                else onSave(reference, lines, d, payment)
            }) { Text("حفظ الفاتورة") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}

@Composable
private fun SupplierPaymentDialog(
    supplier: SupplierEntity, onDismiss: () -> Unit, onSave: (Double, String, String) -> Unit
) {
    var amount by remember { mutableStateOf("") }
    var method by remember { mutableStateOf("CASH") }
    var note by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("سند صرف — " + supplier.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("الرصيد المستحق: " + fmt(supplier.balanceOwed) + " ر.س")
                OutlinedTextField(amount, { amount = it }, label = { Text("مبلغ السداد") }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(method == "CASH", { method = "CASH" }); Text("نقدي")
                    Spacer(Modifier.width(14.dp))
                    RadioButton(method == "CARD", { method = "CARD" }); Text("الشبكة")
                }
                OutlinedTextField(note, { note = it }, label = { Text("ملاحظات") })
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { Button(onClick = {
            val value = amount.toDoubleOrNull()
            if (value == null || !value.isFinite() || value <= 0.0 || value > supplier.balanceOwed) error = "أدخل مبلغاً صحيحاً لا يتجاوز الرصيد المستحق"
            else onSave(value, method, note)
        }) { Text("تسجيل السداد") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}

@Composable
private fun SupplierStatementDialog(
    supplier: SupplierEntity, viewModel: PosViewModel, onDismiss: () -> Unit, onFeedback: (String) -> Unit
) {
    val context = LocalContext.current
    val purchases by viewModel.observeSupplierPurchases(supplier.supplierId).collectAsState(initial = emptyList())
    val ledger by viewModel.observeSupplierLedger(supplier.supplierId).collectAsState(initial = emptyList())
    val settings by viewModel.settings.collectAsState()
    var filter by remember { mutableStateOf(SupplierStatementFilter.ALL) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("كشف حساب — " + supplier.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SupplierStatementFilter.values().forEach { option ->
                    Row(Modifier.fillMaxWidth().clickable { filter = option }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = filter == option, onClick = { filter = option })
                        Text(option.arabicLabel)
                    }
                }
                val rows = SupplierStatementPdfHelper.buildRows(purchases, ledger, filter)
                Text("عدد العمليات: " + rows.size)
                Text("الرصيد الحالي: " + fmt(supplier.balanceOwed) + " ر.س", fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val current = settings
                        if (current == null) onFeedback("إعدادات المؤسسة غير جاهزة")
                        else SupplierStatementPdfHelper.saveSupplierStatementPdfToDownloads(context, supplier, purchases, ledger, current, filter)
                            .onSuccess { onFeedback("تم حفظ الكشف في " + it) }
                            .onFailure { onFeedback(it.localizedMessage ?: "تعذر حفظ PDF") }
                    }, modifier = Modifier.weight(1f)) { Text("حفظ PDF") }
                    Button(onClick = {
                        val current = settings
                        if (current == null) onFeedback("إعدادات المؤسسة غير جاهزة")
                        else runCatching { SupplierStatementPdfHelper.shareSupplierStatementAsPdf(context, supplier, purchases, ledger, current, filter) }
                            .onFailure { onFeedback(it.localizedMessage ?: "تعذرت مشاركة PDF") }
                    }, modifier = Modifier.weight(1f)) { Text("مشاركة PDF") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } }
    )
}

private fun fmt(value: Double): String = String.format(Locale.US, "%,.2f", value)
private fun paymentLabel(method: String): String = when (method) { "CREDIT" -> "آجل"; "CARD" -> "الشبكة"; else -> "نقدي" }
