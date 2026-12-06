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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
    var customerSearchText by rememberSaveable { mutableStateOf("") }
    var customerMenuExpanded by rememberSaveable { mutableStateOf(false) }
    var showNewCustomerDialog by rememberSaveable { mutableStateOf(false) }
    var newCustomerNameFallback by remember { mutableStateOf<String?>(null) }

    var manualName by rememberSaveable { mutableStateOf("") }
    var manualPrice by rememberSaveable { mutableStateOf("") }
    var manualQuantity by rememberSaveable { mutableStateOf("1") }
    var productSearch by rememberSaveable { mutableStateOf("") }
    val cart = remember { mutableStateListOf<ManualCartLine>() }
    var discountText by rememberSaveable { mutableStateOf("0") }
    var paymentMethod by rememberSaveable { mutableStateOf("CASH") }
    var allowCreditOverride by rememberSaveable { mutableStateOf(false) }
    var saving by rememberSaveable { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var receiptPreview by remember { mutableStateOf<Bitmap?>(null) }
    var pdfInvoice by remember { mutableStateOf<InvoiceWithItems?>(null) }
    var pendingBarcode by remember { mutableStateOf<String?>(null) }
    var showQuickProductDialog by rememberSaveable { mutableStateOf(false) }
    var quickProductName by remember { mutableStateOf("") }
    var quickProductPrice by remember { mutableStateOf("") }
    var quickProductStock by remember { mutableStateOf("0") }
    var quickSelectedProduct by remember { mutableStateOf<ProductEntity?>(null) }
    var quickSaleQuantity by remember { mutableStateOf(TextFieldValue("1", selection = TextRange(0, 1))) }
    var quickSalePrice by remember { mutableStateOf("") }
    val quickQuantityFocus = remember { FocusRequester() }
    val quickPriceFocus = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun openQuickSale(product: ProductEntity) {
        val reserved = cart.filter { it.productId == product.productId }.sumOf { it.quantity.toInt() }
        if (product.stockQty - reserved <= 0) feedback = "الصنف ${product.name} غير متوفر بكمية إضافية في المخزون"
        else { quickSelectedProduct = product; quickSaleQuantity = TextFieldValue("1", selection = TextRange(0, 1)); quickSalePrice = product.price.toString() }
    }
    fun addQuickSaleToCart() {
        val product = quickSelectedProduct ?: return
        val quantity = quickSaleQuantity.text.toDoubleOrNull(); val price = quickSalePrice.toDoubleOrNull()
        val reserved = cart.filter { it.productId == product.productId }.sumOf { it.quantity.toInt() }
        if (quantity == null || !quantity.isFinite() || quantity <= 0.0 || price == null || !price.isFinite() || price < 0.0) { feedback = "أدخل كمية وسعراً صحيحين"; return }
        if (quantity > (product.stockQty - reserved).toDouble()) { feedback = "الكمية المطلوبة تتجاوز المتاح في المخزون (${product.stockQty - reserved})"; return }
        cart.add(ManualCartLine(name = product.name, unitPrice = price, quantity = quantity, productId = product.productId))
        productSearch = ""; viewModel.setProductSearchQuery(""); feedback = "تمت إضافة ${product.name} إلى السلة"
        quickSelectedProduct = null; keyboardController?.hide()
    }
    LaunchedEffect(quickSelectedProduct?.productId) { if (quickSelectedProduct != null) { quickQuantityFocus.requestFocus(); keyboardController?.show() } }
    fun addProductByBarcode(rawCode: String) {
        val code = rawCode.trim()
        if (code.isBlank()) return
        scope.launch {
            runCatching { viewModel.getProductByBarcode(code) }
                .onSuccess { product ->
                    if (product == null) {
                        pendingBarcode = code
                        feedback = "الباركود غير مسجل في المخزون"
                    } else {
                        val reserved = cart.filter { it.productId == product.productId }.sumOf { it.quantity.toInt() }
                        val available = product.stockQty - reserved
                        if (available <= 0) {
                            feedback = "الصنف ${product.name} غير متوفر بكمية إضافية في المخزون"
                        } else { openQuickSale(product) }
                    }
                }
                .onFailure { feedback = it.message ?: "تعذر البحث عن الباركود" }
        }
    }
    val barcodeLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val code = result.contents?.trim().orEmpty()
        if (code.isNotEmpty()) addProductByBarcode(code)
    }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            barcodeLauncher.launch(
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

    val selectedCustomer = customers.firstOrNull { it.customerId == selectedCustomerId }
    val filteredCustomers = customers.filter { customer ->
        customerSearchText.isBlank() || customer.name.contains(customerSearchText.trim(), ignoreCase = true) ||
            (customer.phone?.contains(customerSearchText.trim(), ignoreCase = true) == true)
    }
    val subtotal = cart.sumOf { it.lineTotal }
    val discountValue = discountText.toDoubleOrNull()
    val discountValid = discountValue != null && discountValue.isFinite() && discountValue >= 0.0 && discountValue <= subtotal + 0.000001
    val discount = if (discountValid) discountValue!! else 0.0
    val taxableAmount = (subtotal - discount).coerceAtLeast(0.0)
    val taxEnabled = settings?.isTaxEnabled == true
    val appliedTaxRate = if (taxEnabled) (settings?.taxRate ?: 0.0).coerceIn(0.0, 100.0) else 0.0
    val taxAmount = kotlin.math.round(taxableAmount * appliedTaxRate) / 100.0
    val total = taxableAmount + taxAmount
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
                OutlinedTextField(value = customerSearchText, onValueChange = { customerSearchText = it }, modifier = Modifier.fillMaxWidth(), label = { Text("ابحث عن العميل بالاسم أو الجوال") }, singleLine = true)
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
                        filteredCustomers.forEach { customer ->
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
                        if (filteredCustomers.isEmpty()) {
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
                    OutlinedTextField(
                        value = productSearch,
                        onValueChange = { productSearch = it; viewModel.setProductSearchQuery(it) },
                        modifier = Modifier.weight(1f).onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyUp && event.key == Key.Enter) {
                                addProductByBarcode(productSearch)
                                true
                            } else false
                        },
                        label = { Text("بحث بالاسم أو الباركود") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { addProductByBarcode(productSearch) })
                    )
                    OutlinedButton(onClick = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                            barcodeLauncher.launch(
                                ScanOptions()
                                    .setDesiredBarcodeFormats(ScanOptions.ALL_CODE_TYPES)
                                    .setPrompt("وجّه الكاميرا نحو الباركود")
                                    .setBeepEnabled(false)
                                    .setOrientationLocked(false)
                            )
                        } else {
                            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                        }
                    }) { Icon(Icons.Default.QrCodeScanner, contentDescription = "مسح باركود"); Text("مسح") }
                }
                if (pendingBarcode != null) OutlinedButton(onClick = { quickProductName = ""; quickProductPrice = ""; quickProductStock = "0"; showQuickProductDialog = true }) { Text("إضافة الباركود ${pendingBarcode} إلى المخزون") }
                if (products.isEmpty()) {
                    Text("لا توجد أصناف مطابقة", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = Modifier.fillMaxWidth().height(220.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(products, key = { it.productId }) { product ->
                            SavedProductTile(product) { openQuickSale(product) }
                        }
                    }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("سلة الفاتورة", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("${cart.size} صنف")
                }
                if (cart.isEmpty()) {
                    Text("السلة فارغة - أضف صنفاً يدوياً أو من الأصناف المحفوظة", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Surface(modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(8.dp)) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("الصنف والسعر", Modifier.weight(1.4f), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            Text("الكمية", Modifier.weight(0.8f), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            Text("الإجمالي", Modifier.weight(0.8f), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        }
                    }
                    cart.forEachIndexed { index, line ->
                        CartLineRow(
                            line = line,
                            onDecrease = {
                                if (line.quantity <= 1.0) cart.removeAt(index)
                                else cart[index] = line.copy(quantity = line.quantity - 1.0)
                            },
                            onIncrease = { cart[index] = line.copy(quantity = line.quantity + 1.0) },
                            onDelete = { cart.removeAt(index) }
                        )
                        if (index < cart.lastIndex) HorizontalDivider()
                    }
                }
                OutlinedTextField(
                    value = discountText,
                    onValueChange = { discountText = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("خصم إضافي (ر.س)") },
                    singleLine = true,
                    isError = !discountValid
                )
                if (!discountValid) Text("الخصم يجب أن يكون رقماً صحيحاً ولا يتجاوز المجموع الفرعي", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                HorizontalDivider()
                AmountRow("المجموع الفرعي", subtotal)
                AmountRow("الخصم", discount)
                if (taxEnabled) AmountRow("الضريبة (${appliedTaxRate}%)", taxAmount)
                AmountRow("الإجمالي النهائي شامل الضريبة", total, emphasized = true)
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("طريقة الدفع", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf("CASH" to "نقدي", "CARD" to "شبكة / تحويل", "CREDIT" to "آجل").forEach { (code, label) ->
                        FilterChip(
                            selected = paymentMethod == code,
                            onClick = {
                                paymentMethod = code
                                allowCreditOverride = false
                            },
                            label = { Text(label) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                if (creditLimitExceeded && selectedCustomer != null) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text("تحذير: تجاوز حد الائتمان", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                            Text(
                                "الرصيد بعد الفاتورة: ${posMoney(projectedCreditBalance)} - حد الائتمان: ${posMoney(selectedCustomer.creditLimit)}",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = allowCreditOverride, onCheckedChange = { allowCreditOverride = it })
                                Text("السماح بالتجاوز لهذه الفاتورة", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                Button(
                    onClick = {
                        val customerId = selectedCustomer?.customerId ?: return@Button
                        saving = true
                        val submittedCart = cart.toList()
                        viewModel.commitInvoice(
                            customerId = customerId,
                            lines = submittedCart.map { InvoiceLineInput(it.name, it.quantity, it.unitPrice, it.productId) },
                            discount = discount,
                            paymentMethod = paymentMethod,
                            allowCreditLimitOverride = allowCreditOverride
                        ) { result ->
                            saving = false
                            result.fold(
                                onSuccess = { invoice ->
                                    scope.launch { pdfInvoice = InvoiceWithItems(invoice, viewModel.getInvoiceItems(invoice.invoiceUuid)) }
                                    val receiptLines = submittedCart.map { line ->
                                        ReceiptLine(line.name, line.quantity, line.unitPrice, line.lineTotal)
                                    }
                                    receiptPreview = ReceiptBitmapRenderer.render(ReceiptData(
                                        storeName = settings?.storeName.orEmpty().ifBlank { "أرجوان الخير" },
                                        storePhone = settings?.storePhone.orEmpty(),
                                        invoiceNumber = invoice.invoiceNumber,
                                        pointCode = invoice.pointCode,
                                        customerName = invoice.customerName,
                                        customerPhone = invoice.customerPhone,
                                        paymentMethod = invoice.paymentMethod,
                                        createdAt = invoice.createdAt,
                                        items = receiptLines,
                                        discount = invoice.discount,
                                        subtotal = invoice.subtotal,
                                        total = invoice.total,
                                        taxRate = invoice.taxRate,
                                        taxAmount = invoice.taxAmount,
                                        footerText = settings?.footerText.orEmpty(),
                                        qrPayload = invoice.qrPayload ?: ("REF:INV-" + invoice.invoiceNumber + "|DATE:" + java.text.SimpleDateFormat("yyyy/MM/dd", java.util.Locale.US).format(java.util.Date(invoice.createdAt))),
                                        paperWidthMm = settings?.paperWidthMm ?: 58,
                                             storeAddress = settings?.storeAddress.orEmpty(),
                                             storeLogoPath = settings?.storeLogoPath.orEmpty()
                                    ))
                                    feedback = null
                                    cart.clear()
                                    discountText = "0"
                                    allowCreditOverride = false
                                },
                                onFailure = { feedback = it.message ?: "تعذر حفظ الفاتورة" }
                            )
                        }
                    },
                    enabled = canSave,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (saving) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("حفظ الفاتورة")
                }
                if (selectedCustomer == null) {
                    Text("اختيار العميل إلزامي لكل طرق الدفع؛ لن يتفعّل الحفظ بدونه.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }

    quickSelectedProduct?.let { selectedProduct ->
        AlertDialog(
            onDismissRequest = { quickSelectedProduct = null; keyboardController?.hide() },
            title = { Text(selectedProduct.name, fontWeight = FontWeight.Bold) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = quickSaleQuantity, onValueChange = { quickSaleQuantity = it }, modifier = Modifier.fillMaxWidth().focusRequester(quickQuantityFocus), label = { Text("الكمية") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next), keyboardActions = KeyboardActions(onNext = { quickPriceFocus.requestFocus() }))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { val v = ((quickSaleQuantity.text.toDoubleOrNull() ?: 1.0)-1.0).coerceAtLeast(1.0); val t=v.toString(); quickSaleQuantity=TextFieldValue(t, selection=TextRange(t.length)) }, modifier = Modifier.weight(1f)) { Text("−") }
                    OutlinedButton(onClick = { val t=((quickSaleQuantity.text.toDoubleOrNull() ?: 1.0)+1.0).toString(); quickSaleQuantity=TextFieldValue(t, selection=TextRange(t.length)) }, modifier = Modifier.weight(1f)) { Text("+") }
                }
                OutlinedTextField(value = quickSalePrice, onValueChange = { quickSalePrice = it }, modifier = Modifier.fillMaxWidth().focusRequester(quickPriceFocus), label = { Text("السعر (ر.س)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { addQuickSaleToCart() }))
                Text("المتاح في المخزون: ${selectedProduct.stockQty - cart.filter { it.productId == selectedProduct.productId }.sumOf { it.quantity.toInt() }}")
            } },
            confirmButton = { Button(onClick = { addQuickSaleToCart() }) { Text("إضافة إلى السلة") } },
            dismissButton = { TextButton(onClick = { quickSelectedProduct = null; keyboardController?.hide() }) { Text("إلغاء") } }
        )
    }

    if (showQuickProductDialog) {
        AlertDialog(onDismissRequest = { showQuickProductDialog = false }, title = { Text("إضافة باركود غير مسجل للمخزون") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("الباركود: ${pendingBarcode.orEmpty()}")
                OutlinedTextField(quickProductName, { quickProductName = it }, label = { Text("اسم الصنف") }, singleLine = true)
                OutlinedTextField(quickProductPrice, { quickProductPrice = it }, label = { Text("السعر") }, singleLine = true)
                OutlinedTextField(quickProductStock, { quickProductStock = it }, label = { Text("الكمية الافتتاحية") }, singleLine = true)
            }
        }, confirmButton = { Button(onClick = {
            val price = quickProductPrice.toDoubleOrNull(); val qty = quickProductStock.toIntOrNull()
            if (quickProductName.isBlank() || price == null || !price.isFinite() || price < 0 || qty == null || qty < 0) feedback = "أدخل اسم الصنف والسعر والكمية بشكل صحيح"
            else viewModel.saveProduct(ProductEntity(name = quickProductName.trim(), barcode = pendingBarcode, price = price, stockQty = qty)) { result ->
                result.fold({ feedback = "تمت إضافة الصنف إلى المخزون"; pendingBarcode = null; showQuickProductDialog = false }, { feedback = it.message ?: "تعذر حفظ الصنف" })
            }
        }) { Text("حفظ في المخزون") } }, dismissButton = { TextButton(onClick = { showQuickProductDialog = false }) { Text("إلغاء") } })
    }

    if (showNewCustomerDialog) {
        NewCustomerInlineDialog(
            onDismiss = { showNewCustomerDialog = false },
            onSave = { name, phone, creditLimit, openingBalance ->
                viewModel.saveCustomer(null, name, phone, creditLimit, openingBalance) { result ->
                    result.fold(
                        onSuccess = { id ->
                            selectedCustomerId = id
                            newCustomerNameFallback = name
                            allowCreditOverride = false
                            showNewCustomerDialog = false
                            feedback = "تم إنشاء العميل واختياره للفاتورة"
                        },
                        onFailure = { feedback = it.message ?: "تعذر إنشاء العميل" }
                    )
                }
            }
        )
    }

    feedback?.let { message ->
        AlertDialog(
            onDismissRequest = { feedback = null },
            title = { Text("البيع اليدوي") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { feedback = null }) { Text("حسناً") } }
        )
    }

    receiptPreview?.let { bitmap ->
        ReceiptPreviewDialog(
            bitmap = bitmap,
            printerMac = settings?.printerMac,
            printerType = settings?.printerType ?: "BLUETOOTH",
            printerIp = settings?.printerIp.orEmpty(),
            printerPort = settings?.printerPort ?: 9100,
            invoiceWithItems = pdfInvoice,
            settings = settings,
            onDismiss = {
                receiptPreview = null
            }
        )
    }
}

@Composable
private fun SavedProductTile(product: ProductEntity, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(104.dp),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Text(product.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2)
            Column {
                Text(posMoney(product.price), style = MaterialTheme.typography.bodySmall)
                Text(product.barcode ?: "بدون باركود", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

@Composable
private fun CartLineRow(line: ManualCartLine, onDecrease: () -> Unit, onIncrease: () -> Unit, onDelete: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.weight(1.4f)) {
            Text(line.name, fontWeight = FontWeight.SemiBold, maxLines = 2)
            Text(posMoney(line.unitPrice), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(Modifier.weight(0.8f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            IconButton(onClick = onDecrease, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.Remove, contentDescription = "تقليل الكمية") }
            Text(line.quantity.toString(), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
            IconButton(onClick = onIncrease, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.Add, contentDescription = "زيادة الكمية") }
        }
        Column(Modifier.weight(0.8f), horizontalAlignment = Alignment.End) {
            Text(posMoney(line.lineTotal), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.Delete, contentDescription = "حذف الصنف", tint = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun AmountRow(label: String, value: Double, emphasized: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontWeight = if (emphasized) FontWeight.Bold else FontWeight.Normal)
        Text(posMoney(value), fontWeight = if (emphasized) FontWeight.Bold else FontWeight.Medium, style = if (emphasized) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun NewCustomerInlineDialog(
    onDismiss: () -> Unit,
    onSave: (String, String?, Double, Double) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var limit by remember { mutableStateOf("0") }
    var opening by remember { mutableStateOf("0") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("إضافة عميل جديد") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("اسم العميل *") }, singleLine = true)
                OutlinedTextField(phone, { phone = it }, label = { Text("رقم الجوال") }, singleLine = true)
                OutlinedTextField(limit, { limit = it }, label = { Text("حد الائتمان") }, singleLine = true)
                OutlinedTextField(opening, { opening = it }, label = { Text("الرصيد الافتتاحي") }, singleLine = true)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(onClick = {
                val credit = limit.toDoubleOrNull()
                val initial = opening.toDoubleOrNull()
                if (name.isBlank() || credit == null || !credit.isFinite() || credit < 0.0 ||
                    initial == null || !initial.isFinite() || initial < 0.0) {
                    error = "أدخل اسماً ومبالغ صحيحة غير سالبة"
                } else onSave(name.trim(), phone.trim().takeIf { it.isNotEmpty() }, credit, initial)
            }) { Text("حفظ واختيار العميل") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}


@Composable
fun ReceiptPreviewDialog(
    bitmap: Bitmap,
    printerMac: String?,
    printerType: String = "BLUETOOTH",
    printerIp: String = "",
    printerPort: Int = 9100,
    invoiceWithItems: InvoiceWithItems? = null,
    settings: LocalSettingsEntity? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var printMessage by remember { mutableStateOf<String?>(null) }
    var printing by remember { mutableStateOf(false) }

    fun sendToPrinter() {
        val useSystemPrint = settings?.paperWidthMm == 210 ||
            printerType == "SYSTEM_PRINT" ||
            (printerType == "WIFI_DIRECT" && printerIp.isBlank())
        if (useSystemPrint) {
            val invoice = invoiceWithItems
            val config = settings
            if (invoice == null || config == null) {
                printMessage = "بيانات الفاتورة غير جاهزة للطباعة"
                return
            }
            printing = true
            scope.launch {
                val generated = withContext(Dispatchers.IO) {
                    runCatching { InvoicePdfHelper.createInvoicePdfFile(context, invoice, config) }
                }
                generated.onSuccess { pdf ->
                    runCatching { SystemPrintHelper.printPdf(context, pdf, config.paperWidthMm) }
                        .onSuccess { printMessage = "تم فتح شاشة الطباعة في أندرويد؛ اختر خدمة أو طابعة متاحة" }
                        .onFailure { printMessage = it.message ?: "تعذر فتح شاشة الطباعة" }
                }.onFailure {
                    printMessage = it.message ?: "تعذر إنشاء ملف PDF"
                }
                printing = false
            }
            return
        }
        if (printerType == "WIFI" || printerType == "WIFI_DIRECT") {
            if (printerIp.isBlank() || printerPort !in 1..65535) {
                printMessage = "أدخل عنوان IP ومنفذ الطابعة من الإعدادات."
                return
            }
            printing = true
            scope.launch {
                EscPosWifiPrinter(context).printBitmap(printerIp, printerPort, bitmap)
                    .onSuccess { printMessage = "تم إرسال الإيصال إلى طابعة الشبكة" }
                    .onFailure { printMessage = it.message ?: "تعذرت الطباعة" }
                printing = false
            }
            return
        }
        val mac = printerMac?.takeIf { it.isNotBlank() }
        if (mac == null) { printMessage = "لم يتم تحديد طابعة بلوتوث افتراضية."; return }
        printing = true
        scope.launch {
            runCatching { EscPosBluetoothPrinter.print(context, mac, bitmap) }
                .onSuccess { printMessage = "تم إرسال الإيصال إلى الطابعة" }
                .onFailure { printMessage = it.message ?: "تعذرت الطباعة" }
            printing = false
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.all { it }) sendToPrinter()
        else printMessage = "يجب منح صلاحيات البلوتوث لإتمام الطباعة"
    }

    AlertDialog(
        onDismissRequest = { if (!printing) onDismiss() },
        title = { Text("معاينة الإيصال") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (settings?.paperWidthMm == 210) {
                    Text("الفاتورة مضبوطة على قالب A4 الرسمي. استخدم الطباعة أو حفظ PDF لعرض الصفحة كاملة.")
                } else {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "معاينة فاتورة حرارية",
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                printMessage?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                if (invoiceWithItems != null && settings != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { scope.launch { InvoicePdfHelper.savePdfToDownloads(context, invoiceWithItems, settings).onSuccess { printMessage = "تم حفظ PDF في $it" }.onFailure { printMessage = it.message ?: "تعذر حفظ ملف PDF" } } }, modifier = Modifier.weight(1f)) { Text("حفظ PDF") }
                    OutlinedButton(onClick = { runCatching { InvoicePdfHelper.shareInvoiceAsPdf(context, invoiceWithItems, settings) }.onFailure { printMessage = it.message ?: "تعذرت مشاركة ملف PDF" } }, modifier = Modifier.weight(1f)) { Text("مشاركة PDF") }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !printing,
                onClick = {
                    if (printerType == "BLUETOOTH" && settings?.paperWidthMm != 210 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        !EscPosBluetoothPrinter.hasRuntimePermissions(context)
                    ) {
                        permissionLauncher.launch(arrayOf(
                            Manifest.permission.BLUETOOTH_CONNECT,
                            Manifest.permission.BLUETOOTH_SCAN
                        ))
                    } else sendToPrinter()
                }
            ) {
                if (printing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Text(
                    when {
                        settings?.paperWidthMm == 210 || printerType == "SYSTEM_PRINT" ||
                            (printerType == "WIFI_DIRECT" && printerIp.isBlank()) -> "طباعة عبر نظام أندرويد"
                        printerType == "WIFI" || printerType == "WIFI_DIRECT" -> "طباعة عبر الشبكة"
                        else -> "طباعة بلوتوث"
                    }
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !printing) { Text("إغلاق") } }
    )
}
