package com.alaseelpro.amani

import android.app.DatePickerDialog
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.result.IntentSenderRequest
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.alaseelpro.amani.data.local.*
import com.alaseelpro.amani.util.SupplierStatementFilter
import com.alaseelpro.amani.util.SupplierStatementPdfHelper
import java.util.Locale
import java.util.Calendar
import java.text.SimpleDateFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Date
import java.util.UUID
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult

@Composable
fun PurchasesSuppliersScreen(viewModel: PosViewModel) {
    val suppliers by viewModel.suppliers.collectAsState()
    val purchases by viewModel.purchases.collectAsState()
    val products by viewModel.inventoryProducts.collectAsState()
    var addingSupplier by remember { mutableStateOf(false) }
    var selectedForPurchase by remember { mutableStateOf<SupplierEntity?>(null) }
    var selectedForEdit by remember { mutableStateOf<PurchaseWithItems?>(null) }
    var selectedForPayment by remember { mutableStateOf<SupplierEntity?>(null) }
    var selectedForStatement by remember { mutableStateOf<SupplierEntity?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var previewInvoiceImagePath by remember { mutableStateOf<String?>(null) }
    var previewPdf by remember { mutableStateOf<File?>(null) }
    val context = LocalContext.current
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
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(relation.purchase.purchaseNumber + " — " + relation.purchase.supplierName,
                                    modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                IconButton(onClick = {
                                    runCatching {
                                        ArchiveRecordPdfHelper.create(context, "فاتورة مشتريات", relation.purchase.purchaseNumber,
                                            relation.purchase.invoiceDate,
                                            listOf("المورد: ${relation.purchase.supplierName}",
                                                "مرجع المورد: ${relation.purchase.supplierInvoiceRef}",
                                                "طريقة الدفع: ${paymentLabel(relation.purchase.paymentMethod)}",
                                                "الخصم: ${fmt(relation.purchase.discount)}") +
                                                relation.items.map { "الصنف: ${it.itemName} | الكمية: ${it.quantity} | التكلفة: ${fmt(it.unitCost)} | الإجمالي: ${fmt(it.lineTotal)}" },
                                            relation.purchase.total, relation.purchase.invoiceImagePath)
                                    }.onSuccess { previewPdf = it }
                                        .onFailure { feedback = it.localizedMessage ?: "تعذرت معاينة الفاتورة" }
                                }) {
                                    Icon(Icons.Default.Visibility, contentDescription = "معاينة فاتورة المشتريات")
                                }
                                IconButton(onClick = { selectedForEdit = relation }) {
                                    Icon(Icons.Default.Edit, contentDescription = "تعديل فاتورة المشتريات")
                                }
                                if (relation.purchase.invoiceImagePath.isNotBlank()) {
                                    IconButton(onClick = { previewInvoiceImagePath = relation.purchase.invoiceImagePath }) {
                                        Icon(Icons.Default.Image, contentDescription = "عرض المرفق")
                                    }
                                }
                            }
                            Text("مرجع المورد: " + relation.purchase.supplierInvoiceRef.ifBlank { "—" } +
                                " | " + paymentLabel(relation.purchase.paymentMethod))
                            Text("تاريخ الفاتورة: " + SimpleDateFormat("yyyy/MM/dd", Locale("ar")).format(Date(relation.purchase.invoiceDate)))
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

    previewPdf?.let { file -> PdfPreviewDialog(file) { previewPdf = null } }

    previewInvoiceImagePath?.let { imagePath ->
        val imageFile = remember(imagePath) { File(context.filesDir, imagePath) }
        val bitmap = remember(imagePath) { BitmapFactory.decodeFile(imageFile.absolutePath) }
        AlertDialog(onDismissRequest = { previewInvoiceImagePath = null }, title = { Text("صورة فاتورة المورد") },
            text = { bitmap?.let { Image(it.asImageBitmap(), contentDescription = "صورة فاتورة المورد", modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp)) } },
            confirmButton = {
                Row {
                    TextButton(onClick = {
                        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", imageFile)
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "image/jpeg"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(share, "مشاركة صورة فاتورة المورد"))
                    }) { Text("مشاركة") }
                    TextButton(onClick = { previewInvoiceImagePath = null }) { Text("إغلاق") }
                }
            })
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
        PurchaseInvoiceDialog(supplier, products, onDismiss = { selectedForPurchase = null }, onSave = { ref, lines, discount, method, invoiceDate, imagePath ->
            viewModel.commitPurchase(supplier.supplierId, ref, lines, discount, method, invoiceDate, imagePath) { result ->
                feedback = result.fold({ "تم حفظ فاتورة المشتريات وتحديث المخزون" }, { it.localizedMessage ?: "تعذر حفظ فاتورة المشتريات" })
                if (result.isSuccess) selectedForPurchase = null
            }
        })
    }
    selectedForEdit?.let { relation ->
        val supplier = suppliers.firstOrNull { it.supplierId == relation.purchase.supplierId }
        if (supplier != null) PurchaseInvoiceDialog(
            supplier = supplier, products = products, initialPurchase = relation,
            onDismiss = { selectedForEdit = null },
            onSave = { ref, lines, discount, method, invoiceDate, imagePath ->
                viewModel.updatePurchase(relation.purchase, lines, discount, method, ref, invoiceDate, imagePath) { result ->
                    feedback = result.fold({ "تم تعديل فاتورة المشتريات وتحديث المخزون ورصيد المورد" }, { it.localizedMessage ?: "تعذر تعديل فاتورة المشتريات" })
                    if (result.isSuccess) selectedForEdit = null
                }
            }
        )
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
    initialPurchase: PurchaseWithItems? = null,
    onDismiss: () -> Unit,
    onSave: (String, List<PurchaseItemEntity>, Double, String, Long, String) -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    var reference by remember(initialPurchase?.purchase?.purchaseUuid) { mutableStateOf(initialPurchase?.purchase?.supplierInvoiceRef.orEmpty()) }
    var invoiceDate by remember(initialPurchase?.purchase?.purchaseUuid) { mutableLongStateOf(initialPurchase?.purchase?.invoiceDate ?: System.currentTimeMillis()) }
    var invoiceImagePath by remember(initialPurchase?.purchase?.purchaseUuid) { mutableStateOf(initialPurchase?.purchase?.invoiceImagePath.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var itemName by remember { mutableStateOf("") }
    var productId by remember { mutableStateOf<String?>(null) }
    var productMenu by remember { mutableStateOf(false) }
    var quantity by remember { mutableStateOf("1") }
    var unitCost by remember { mutableStateOf("") }
    var sellingPrice by remember { mutableStateOf("") }
    var selectedProductSalePrice by remember { mutableStateOf<Double?>(null) }
    val quantityFocusRequester = remember { FocusRequester() }; val costFocusRequester = remember { FocusRequester() }; val sellingPriceFocusRequester = remember { FocusRequester() }
    var discount by remember(initialPurchase?.purchase?.purchaseUuid) { mutableStateOf(initialPurchase?.purchase?.discount?.toString() ?: "0") }
    var payment by remember(initialPurchase?.purchase?.purchaseUuid) { mutableStateOf(initialPurchase?.purchase?.paymentMethod ?: "CASH") }
    var lines by remember(initialPurchase?.purchase?.purchaseUuid) { mutableStateOf(initialPurchase?.items ?: emptyList()) }
    val subtotal = lines.sumOf { it.lineTotal }

    LaunchedEffect(productId) { if (productId != null) quantityFocusRequester.requestFocus() }

    fun saveScannedImage(uri: Uri) {
        runCatching {
            val folder = File(context.filesDir, "purchase_invoices")
            check(folder.exists() || folder.mkdirs()) { "تعذر إنشاء مجلد صور الفواتير" }
            val fileName = "pur_${UUID.randomUUID()}.jpg"
            val target = File(folder, fileName)
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output); output.fd.sync() }
            } ?: error("تعذر قراءة صورة الفاتورة")
            check(target.length() in 1..6_000_000) { "حجم صورة الفاتورة غير مناسب" }
            invoiceImagePath = "purchase_invoices/$fileName"
            error = null
        }.onFailure { error = it.localizedMessage ?: "تعذر حفظ صورة الفاتورة" }
    }

    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let(::saveScannedImage)
    }
    val scannerOptions = remember {
        GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(1)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
    }
    val scanner = remember { GmsDocumentScanning.getClient(scannerOptions) }
    val scannerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val scan = GmsDocumentScanningResult.fromActivityResultIntent(result.data)
            val pageUri = scan?.pages?.firstOrNull()?.imageUri
            if (pageUri != null) saveScannedImage(pageUri)
            else error = "لم يتم التقاط صفحة الفاتورة"
        }
    }

    fun launchDocumentScanner() {
        if (activity == null) {
            error = "تعذر فتح الماسح؛ سيتم فتح المعرض"
            galleryLauncher.launch("image/*")
            return
        }
        scanner.getStartScanIntent(activity)
            .addOnSuccessListener { sender -> scannerLauncher.launch(IntentSenderRequest.Builder(sender).build()) }
            .addOnFailureListener {
                error = "الماسح غير متاح على هذا الجهاز؛ اختر صورة الفاتورة من المعرض"
                galleryLauncher.launch("image/*")
            }
    }

    val previewBitmap = remember(invoiceImagePath) {
        invoiceImagePath.takeIf { it.isNotBlank() }?.let { BitmapFactory.decodeFile(File(context.filesDir, it).absolutePath) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("فاتورة مشتريات — " + supplier.name) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 540.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(reference, { reference = it }, label = { Text("مرجع فاتورة المورد") }, singleLine = true)
                val selectedDate = Calendar.getInstance().apply { timeInMillis = invoiceDate }
                OutlinedButton(onClick = {
                    DatePickerDialog(context, { _, year, month, day ->
                        invoiceDate = Calendar.getInstance().apply {
                            set(year, month, day, 12, 0, 0); set(Calendar.MILLISECOND, 0)
                        }.timeInMillis
                    }, selectedDate.get(Calendar.YEAR), selectedDate.get(Calendar.MONTH), selectedDate.get(Calendar.DAY_OF_MONTH)).show()
                }, modifier = Modifier.fillMaxWidth()) {
                    Text("تاريخ الفاتورة: " + SimpleDateFormat("yyyy/MM/dd", Locale("ar")).format(Date(invoiceDate)))
                }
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
                                sellingPrice = product.price.takeIf { it > 0.0 }?.toString().orEmpty()
                                selectedProductSalePrice = product.price
                                productMenu = false
                            })
                        }
                    }
                }
                productId?.let { id ->
                    products.firstOrNull { it.productId == id }?.let { selected ->
                        Text(
                            "التكلفة الحالية: ${fmt(selected.costPrice)} | سعر البيع الحالي: ${fmt(selected.price)} ر.س",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(quantity, { quantity = it }, modifier = Modifier.weight(1f).focusRequester(quantityFocusRequester), label = { Text("الكمية") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next), keyboardActions = KeyboardActions(onNext = { costFocusRequester.requestFocus() }))
                    OutlinedTextField(unitCost, { unitCost = it }, modifier = Modifier.weight(1f).focusRequester(costFocusRequester), label = { Text("سعر التكلفة") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next), keyboardActions = KeyboardActions(onNext = { sellingPriceFocusRequester.requestFocus() }))
                }
                OutlinedTextField(sellingPrice, { sellingPrice = it }, modifier = Modifier.fillMaxWidth().focusRequester(sellingPriceFocusRequester), label = { Text("سعر البيع للعميل") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    supportingText = { Text("يُحدّث سعر البيع فقط عند إدخال قيمة مختلفة عن السعر الحالي؛ اتركه فارغاً للإبقاء على السعر السابق") })
                OutlinedButton(onClick = {
                    val q = quantity.toIntOrNull()
                    val cost = unitCost.toDoubleOrNull()
                    if (itemName.isBlank() || q == null || q <= 0 || cost == null || !cost.isFinite() || cost < 0.0) {
                        error = "أدخل اسم الصنف والكمية وسعر التكلفة بشكل صحيح"
                    } else {
                        val sale = sellingPrice.toDoubleOrNull()
                        val updateSale = sale != null && sale.isFinite() && sale > 0.0 &&
                            selectedProductSalePrice != null && kotlin.math.abs(sale - selectedProductSalePrice!!) > 0.000001
                        lines = lines + PurchaseItemEntity(
                            purchaseUuid = "pending",
                            productId = productId,
                            itemName = itemName.trim(),
                            quantity = q,
                            unitCost = cost,
                            lineTotal = q * cost,
                            updateSellingPrice = updateSale,
                            sellingPrice = if (updateSale) sale!! else 0.0
                        )
                        itemName = ""; productId = null; quantity = "1"; unitCost = ""; sellingPrice = ""; selectedProductSalePrice = null; error = null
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
                Divider()
                if (previewBitmap != null) {
                    Image(previewBitmap.asImageBitmap(), contentDescription = "معاينة الفاتورة الممسوحة",
                        modifier = Modifier.fillMaxWidth().heightIn(max = 120.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("تم إرفاق الفاتورة ✓", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { launchDocumentScanner() }) { Text("تغيير") }
                        TextButton(onClick = { invoiceImagePath = "" }) { Text("حذف") }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { launchDocumentScanner() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Icon(Icons.Default.DocumentScanner, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (invoiceImagePath.isBlank()) "إرفاق صورة الفاتورة (ماسح ضوئي)" else "تم إرفاق الفاتورة ✓ (تغيير / عرض)")
                }
                Button(enabled = lines.isNotEmpty(), onClick = {
                val d = discount.toDoubleOrNull()
                if (d == null || !d.isFinite() || d < 0.0 || d > subtotal) error = "قيمة الخصم غير صحيحة"
                else onSave(reference, lines, d, payment, invoiceDate, invoiceImagePath)
                }) { Text("حفظ الفاتورة") }
            }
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
