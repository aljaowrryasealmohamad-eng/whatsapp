package com.alaseelpro.amani

import android.Manifest
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.alaseelpro.amani.printer.EscPosBluetoothPrinter
import com.alaseelpro.amani.printer.EscPosWifiPrinter
import com.alaseelpro.amani.printer.SystemPrintHelper
import com.alaseelpro.amani.printer.ReceiptBitmapRenderer
import com.alaseelpro.amani.printer.ReceiptData
import com.alaseelpro.amani.printer.ReceiptLine
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.alaseelpro.amani.data.local.CustomerEntity
import com.alaseelpro.amani.data.local.InvoiceLineInput
import com.alaseelpro.amani.data.local.ProductEntity
import com.alaseelpro.amani.data.local.LocalSettingsEntity
import com.alaseelpro.amani.util.InvoiceWithItems
import com.alaseelpro.amani.util.InvoicePdfHelper
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import java.text.DecimalFormat
import java.util.UUID

private data class ManualCartLine(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val unitPrice: Double,
    val quantity: Double,
    val productId: String? = null
) {
    val lineTotal: Double get() = unitPrice * quantity
}

private val posMoneyFormat = DecimalFormat("#,##0.00")
private fun posMoney(value: Double) = "${posMoneyFormat.format(value)} ر.س"

@Composable
fun ManualPosScreen(viewModel: PosViewModel) {
    val customers by viewModel.allCustomers.collectAsState()
    val products by viewModel.products.collectAsState()
    val settings by viewModel.settings.collectAsState()
    var selectedCustomerId by rememberSaveable { mutableStateOf<String?>(null) }
    var customerMenuExpanded by remember { mutableStateOf(false) }
    var showNewCustomerDialog by remember { mutableStateOf(false) }
    var newCustomerNameFallback by remember { mutableStateOf<String?>(null) }

    var manualName by rememberSaveable { mutableStateOf("") }
    var manualPrice by rememberSaveable { mutableStateOf("") }
    var manualQuantity by rememberSaveable { mutableStateOf("1") }
    var productSearch by rememberSaveable { mutableStateOf("") }
    val cart = remember { mutableStateListOf<ManualCartLine>() }
    var discountText by rememberSaveable { mutableStateOf("0") }
    var paymentMethod by rememberSaveable { mutableStateOf("CASH") }
    var allowCreditOverride by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var receiptPreview by remember { mutableStateOf<Bitmap?>(null) }
    var pdfInvoice by remember { mutableStateOf<InvoiceWithItems?>(null) }
    var pendingBarcode by remember { mutableStateOf<String?>(null) }
    var showQuickProductDialog by remember { mutableStateOf(false) }
    var quickProductName by remember { mutableStateOf("") }
    var quickProductPrice by remember { mutableStateOf("") }
    var quickProductStock by remember { mutableStateOf("0") }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val barcodeLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val code = result.contents?.trim().orEmpty()
        if (code.isNotEmpty()) scope.launch {
            runCatching { viewModel.getProductByBarcode(code) }
                .onSuccess { product ->
                    if (product == null) { pendingBarcode = code; feedback = "الباركود غير مسجل في المخزون" }
                    else {
                        val reserved = cart.filter { it.productId == product.productId }.sumOf { it.quantity.toInt() }
                        val available = product.stockQty - reserved
                        if (available <= 0) feedback = "الصنف ${product.name} غير متوفر بكمية إضافية في المخزون"
                        else {
                            cart.add(ManualCartLine(name = product.name, unitPrice = product.price, quantity = 1.0, productId = product.productId))
                            feedback = "تمت إضافة ${product.name} (المتبقي: ${available - 1})"
                        }
                    }
                }
                .onFailure { feedback = it.message ?: "تعذر البحث عن الباركود" }
        }
    }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) barcodeLauncher.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.ALL_CODE_TYPES).setPrompt("وجّه الكاميرا نحو الباركود").setBeepEnabled(false).setOrientationLocked(false))
        else feedback = "يجب السماح باستخدام الكاميرا لمسح الباركود"
    }

    val selectedCustomer = customers.firstOrNull { it.customerId == selectedCustomerId }
    val subtotal = cart.sumOf { it.lineTotal }
    val discountValue = discountText.toDoubleOrNull()
    val discountValid = discountValue != null && discountValue.isFinite() && discountValue >= 0.0 && discountValue <= subtotal + 0.000001
    val discount = if (discountValid) discountValue!! else 0.0
    val total = (subtotal - discount).coerceAtLeast(0.0)
    val projectedCreditBalance = (selectedCustomer?.balance ?: 0.0) + if (paymentMethod == "CREDIT") total else 0.0
    val creditLimitExceeded = paymentMethod == "CREDIT" &&
        selectedCustomer != null && selectedCustomer.creditLimit > 0.0 &&
        projectedCreditBalance > selectedCustomer.creditLimit + 0.000001
    val canSave = !saving && selectedCustomer != null && cart.isNotEmpty() &&
        discountValid && (!creditLimitExceeded || allowCreditOverride)

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text("البيع اليدوي", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("أنشئ فاتورة واربطها بعميل قبل الحفظ", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("العميل *", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Box(Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { customerMenuExpanded = true },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(
                            selectedCustomer?.name ?: if (selectedCustomerId != null) newCustomerNameFallback ?: "جارٍ تحميل العميل..." else "اختر العميل - مطلوب",
                            modifier = Modifier.weight(1f)
                        )
                        Text("⌄")
                    }
                    DropdownMenu(expanded = customerMenuExpanded, onDismissRequest = { customerMenuExpanded = false }) {
                        customers.forEach { customer ->
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(customer.name)
                                        Text(customer.phone ?: "بدون رقم جوال", style = MaterialTheme.typography.labelSmall)
                                    }
                                },
                                onClick = {
                                    selectedCustomerId = customer.customerId
                                    newCustomerNameFallback = null
                                    allowCreditOverride = false
                                    customerMenuExpanded = false
                                }
                            )
                        }
                        if (customers.isEmpty()) {
                            DropdownMenuItem(text = { Text("لا يوجد عملاء بعد") }, onClick = { customerMenuExpanded = false })
                        }
                    }
                }
                OutlinedButton(onClick = { showNewCustomerDialog = true }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Text("+ عميل جديد")
                }
                selectedCustomer?.let {
                    Text("الرصيد الحالي: ${posMoney(it.balance)}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("إدخال بيع يدوي سريع", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(manualName, { manualName = it }, modifier = Modifier.fillMaxWidth(), label = { Text("وصف الصنف") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(manualPrice, { manualPrice = it }, modifier = Modifier.weight(1f), label = { Text("السعر") }, singleLine = true)
                    OutlinedTextField(manualQuantity, { manualQuantity = it }, modifier = Modifier.weight(1f), label = { Text("الكمية") }, singleLine = true)
                }
                Button(
                    onClick = {
                        val price = manualPrice.toDoubleOrNull()
                        val quantity = manualQuantity.toDoubleOrNull()
                        if (manualName.isNotBlank() && price != null && price.isFinite() && price >= 0.0 &&
                            quantity != null && quantity.isFinite() && quantity > 0.0) {
                            cart.add(ManualCartLine(name = manualName.trim(), unitPrice = price, quantity = quantity))
                            manualName = ""
                            manualPrice = ""
                            manualQuantity = "1"
                        } else feedback = "أدخل وصف الصنف وسعراً وكمية صحيحة"
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Text("إضافة إلى السلة")
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("الأصناف المحفوظة", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = productSearch, onValueChange = { productSearch = it; viewModel.setProductSearchQuery(it) }, modifier = Modifier.weight(1f), label = { Text("بحث بالاسم أو الباركود") }, singleLine = true)
                    OutlinedButton(onClick = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                            barcodeLauncher.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.ALL_CODE_TYPES).setPrompt("وجّه الكاميرا نحو الباركود").setBeepEnabled(false).setOrientationLocked(false))
                        } else cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    }) { Icon(Icons.Default.QrCodeScanner, contentDescription = "مسح باركود"); Text("مسح") }

