package com.alaseelpro.amani

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.alaseelpro.amani.data.local.ProductEntity
import java.util.UUID
import java.util.Locale

@Composable
fun InventoryScreen(viewModel: PosViewModel, initialSection: Int = 0) {
    val settings by viewModel.settings.collectAsState()
    val showPurchasesTab = !BuildConfig.IS_BRANCH_APP || settings?.canAccessPurchases == true
    var selectedSection by rememberSaveable { mutableIntStateOf(initialSection) }
    LaunchedEffect(initialSection) { selectedSection = initialSection }
    LaunchedEffect(showPurchasesTab) { if (!showPurchasesTab) selectedSection = 0 }
    Column(Modifier.fillMaxSize()) {
        if (showPurchasesTab) {
            TabRow(selectedTabIndex = selectedSection) {
                Tab(selected = selectedSection == 0, onClick = { selectedSection = 0 }, text = { Text("المخزون والأصناف") })
                Tab(selected = selectedSection == 1, onClick = { selectedSection = 1 }, text = { Text("المشتريات والموردين") })
            }
        }
        if (showPurchasesTab && selectedSection == 1) PurchasesSuppliersScreen(viewModel)
        else InventoryProductsScreen(viewModel)
    }
}

@Composable
private fun InventoryProductsScreen(viewModel: PosViewModel) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val canSeeCost = !BuildConfig.IS_BRANCH_APP || settings?.canAccessPurchases == true
    val mainProducts by viewModel.inventoryProducts.collectAsState()
    val branchProducts by viewModel.products.collectAsState()
    val products = if (BuildConfig.IS_BRANCH_APP) branchProducts else mainProducts
    var editing by remember { mutableStateOf<ProductEntity?>(null) }
    var showEditor by rememberSaveable { mutableStateOf(false) }
    var restockProduct by remember { mutableStateOf<ProductEntity?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var scannedBarcode by remember { mutableStateOf<String?>(null) }
    var inventoryQuery by remember { mutableStateOf("") }

    val pendingScanAction = remember { mutableStateOf<(String) -> Unit>({}) }
    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.trim()?.takeIf { it.isNotEmpty() }?.let { code ->
            pendingScanAction.value.invoke(code)
        }
    }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            scanLauncher.launch(
                ScanOptions()
                    .setDesiredBarcodeFormats(ScanOptions.ALL_CODE_TYPES)
                    .setPrompt("وجّه الكاميرا نحو الباركود")
                    .setBeepEnabled(false)
                    .setOrientationLocked(false)
            )
        } else {
            feedback = "يجب السماح باستخدام الكاميرا لمسح الباركود"
        }
    }

    fun scanBarcode(onScanned: (String) -> Unit) {
        pendingScanAction.value = onScanned
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            scanLauncher.launch(
                ScanOptions()
                    .setDesiredBarcodeFormats(ScanOptions.ALL_CODE_TYPES)
                    .setPrompt("وجّه الكاميرا نحو الباركود")
                    .setBeepEnabled(false)
                    .setOrientationLocked(false)
            )
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (BuildConfig.IS_BRANCH_APP) {
            OutlinedTextField(
                value = inventoryQuery,
                onValueChange = {
                    inventoryQuery = it
                    viewModel.setProductSearchQuery(it)
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("بحث باسم الصنف أو الباركود") },
                singleLine = true
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Inventory2, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text("المخزون", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            IconButton(onClick = {
                scanBarcode { code ->
                    if (BuildConfig.IS_BRANCH_APP) {
                        inventoryQuery = code
                        viewModel.setProductSearchQuery(code)
                    } else {
                        scannedBarcode = code
                        editing = null
                        showEditor = true
                    }
                }
            }) {
                Icon(Icons.Default.QrCodeScanner, contentDescription = "مسح باركود")
            }
            if (!BuildConfig.IS_BRANCH_APP) {
                Button(onClick = { editing = null; scannedBarcode = null; showEditor = true }) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Text("إضافة صنف")
                }
            }
        }
        Text("عدد الأصناف المسجلة: ${products.size}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (products.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("لا توجد أصناف في المخزون") }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(products, key = { it.productId }) { product ->
                    val low = product.stockQty < product.minStockAlert
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(product.name, Modifier.weight(1f), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "المتوفر: ${product.stockQty}",
                                    color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Text("الباركود: ${product.barcode ?: "غير مسجل"}", style = MaterialTheme.typography.bodySmall)
                            Text("سعر البيع: ${String.format(Locale.US, "%,.2f ر.س", product.price)}", style = MaterialTheme.typography.bodySmall)
                            if (canSeeCost) {
                                val unitProfit = product.price - product.costPrice
                                val marginPercent = if (product.price > 0.0) unitProfit / product.price * 100.0 else 0.0
                                Text("سعر الشراء (التكلفة): ${String.format(Locale.US, "%,.2f ر.س", product.costPrice)}", style = MaterialTheme.typography.bodySmall)
                                Text("ربح الوحدة: ${String.format(Locale.US, "%,.2f ر.س", unitProfit)} (${String.format(Locale.US, "%.1f", marginPercent)}%)",
                                    color = if (unitProfit < 0.0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            if (low) Text("تنبيه: الكمية عند حد التنبيه أو أقل (${product.minStockAlert})", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                            if (!BuildConfig.IS_BRANCH_APP) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(onClick = { restockProduct = product }, modifier = Modifier.weight(1f)) {
                                        Icon(Icons.Default.Restore, contentDescription = null)
                                        Text("+ توريد كمية")
                                    }
                                    OutlinedButton(onClick = { editing = product; scannedBarcode = null; showEditor = true }, modifier = Modifier.weight(1f)) {
                                        Icon(Icons.Default.Edit, contentDescription = null)
                                        Text("تعديل")
                                    }
                                    IconButton(onClick = { viewModel.deleteProduct(product.productId) { result -> feedback = result.fold({ "تم تعطيل الصنف" }, { it.message ?: "تعذر حذف الصنف" }) } }) {
                                        Icon(Icons.Default.Delete, contentDescription = "تعطيل الصنف", tint = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        feedback?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) }
    }

    if (!BuildConfig.IS_BRANCH_APP && showEditor) {
        ProductEditorDialog(
            initial = editing,
            initialBarcode = scannedBarcode,
            onScan = { scanBarcode { scannedBarcode = it } },
            onDismiss = { showEditor = false },
            onSave = { name, barcode, costPrice, price, qty, alert ->
                val product = ProductEntity(
                    productId = editing?.productId ?: UUID.randomUUID().toString(),
                    name = name,
                    barcode = barcode,
                    price = price,
                    isActive = true,
                    updatedAt = System.currentTimeMillis(),
                    stockQty = qty,
                    minStockAlert = alert,
                    costPrice = costPrice
                )
                viewModel.saveProduct(product) { result ->
                    feedback = result.fold({ "تم حفظ الصنف" }, { it.message ?: "تعذر حفظ الصنف" })
                    if (result.isSuccess) showEditor = false
                }
            }
        )
    }

    if (!BuildConfig.IS_BRANCH_APP) restockProduct?.let { product ->
        var quantity by remember(product.productId) { mutableStateOf("1") }
        AlertDialog(
            onDismissRequest = { restockProduct = null },
            title = { Text("توريد كمية — ${product.name}") },
            text = { OutlinedTextField(quantity, { quantity = it }, label = { Text("الكمية الموردة") }, singleLine = true) },
            confirmButton = {
                Button(onClick = {
                    val amount = quantity.toIntOrNull()
                    if (amount == null || amount <= 0) feedback = "أدخل كمية صحيحة أكبر من صفر"
                    else viewModel.adjustStock(product.productId, amount) { result ->
                        feedback = result.fold({ "تم توريد $amount وحدة" }, { it.message ?: "تعذر التوريد" })
                        if (result.isSuccess) restockProduct = null
                    }
                }) { Text("تأكيد التوريد") }
            },
            dismissButton = { TextButton(onClick = { restockProduct = null }) { Text("إلغاء") } }
        )
    }
}

@Composable
private fun ProductEditorDialog(
    initial: ProductEntity?,
    initialBarcode: String?,
    onScan: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (String, String?, Double, Double, Int, Int) -> Unit
) {
    var name by remember(initial?.productId) { mutableStateOf(initial?.name.orEmpty()) }
    var barcode by remember(initial?.productId, initialBarcode) { mutableStateOf(initialBarcode ?: initial?.barcode.orEmpty()) }
    var costPrice by remember(initial?.productId) { mutableStateOf(initial?.costPrice?.takeIf { it > 0.0 }?.toString() ?: "") }
    var price by remember(initial?.productId) { mutableStateOf(initial?.price?.toString() ?: "") }
    var qty by remember(initial?.productId) { mutableStateOf(initial?.stockQty?.toString() ?: "0") }
    var alert by remember(initial?.productId) { mutableStateOf(initial?.minStockAlert?.toString() ?: "5") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "إضافة صنف" else "تعديل صنف") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("اسم الصنف *") }, singleLine = true)
                OutlinedTextField(barcode, { barcode = it }, label = { Text("الباركود") }, singleLine = true)
                OutlinedButton(onClick = onScan, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.QrCodeScanner, contentDescription = null)
                    Text("مسح باركود بالكاميرا")
                }
                OutlinedTextField(costPrice, { costPrice = it }, label = { Text("سعر الشراء (التكلفة)") }, singleLine = true)
                OutlinedTextField(price, { price = it }, label = { Text("سعر البيع للعميل") }, singleLine = true)
                val parsedCost = costPrice.toDoubleOrNull() ?: 0.0
                val parsedSale = price.toDoubleOrNull() ?: 0.0
                Text("ربح الوحدة: ${String.format(Locale.US, "%,.2f", parsedSale - parsedCost)} ر.س",
                    color = if (parsedSale < parsedCost) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                if (price.isNotBlank() && costPrice.isNotBlank() && parsedSale < parsedCost) {
                    Text("تنبيه: سعر البيع أقل من سعر الشراء؛ راجع القيم قبل الحفظ.", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                }
                OutlinedTextField(qty, { qty = it }, label = { Text("الكمية الحالية") }, singleLine = true)
                OutlinedTextField(alert, { alert = it }, label = { Text("حد تنبيه انخفاض المخزون") }, singleLine = true)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(onClick = {
                val p = price.toDoubleOrNull()
                val cost = costPrice.toDoubleOrNull() ?: 0.0
                val q = qty.toIntOrNull()
                val a = alert.toIntOrNull()
                if (name.isBlank() || p == null || !p.isFinite() || p < 0 || !cost.isFinite() || cost < 0.0 || q == null || q < 0 || a == null || a < 0) {
                    error = "أدخل اسماً وسعراً وكمية وحد تنبيه صحيحة"
                } else onSave(name.trim(), barcode.trim().takeIf { it.isNotBlank() }, cost, p, q, a)
            }) { Text("حفظ") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}
