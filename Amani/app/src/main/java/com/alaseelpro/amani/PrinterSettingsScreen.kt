package com.alaseelpro.amani

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.alaseelpro.amani.printer.*
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun PrinterSettingsScreen(viewModel: PosViewModel) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val scope = rememberCoroutineScope()
    val devices = remember { mutableStateListOf<PairedThermalPrinter>() }
    val found = remember { mutableStateListOf<String>() }
    var storeName by remember(settings?.id) { mutableStateOf(settings?.storeName.orEmpty()) }
    var storeAddress by remember(settings?.id) { mutableStateOf(settings?.storeAddress.orEmpty()) }
    var storePhone by remember(settings?.id) { mutableStateOf(settings?.storePhone.orEmpty()) }
    var footer by remember(settings?.id) { mutableStateOf(settings?.footerText.orEmpty()) }
    var logoPath by remember(settings?.id) { mutableStateOf(settings?.storeLogoPath.orEmpty()) }
    var printerType by remember(settings?.id) { mutableStateOf(settings?.printerType ?: "BLUETOOTH") }
    var printerIp by remember(settings?.id) { mutableStateOf(settings?.printerIp.orEmpty()) }
    var printerPort by remember(settings?.id) { mutableStateOf((settings?.printerPort ?: 9100).toString()) }
    var mac by remember(settings?.id) { mutableStateOf(settings?.printerMac.orEmpty()) }
    var printerName by remember(settings?.id) { mutableStateOf(settings?.printerName.orEmpty()) }
    var paperWidth by remember(settings?.id) { mutableIntStateOf(settings?.paperWidthMm ?: 58) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    val btPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants.values.all { it }) runCatching { EscPosBluetoothPrinter.getPairedPrinters(context) }
            .onSuccess { devices.clear(); devices.addAll(it) }.onFailure { message = it.message }
        else message = "لم تُمنح صلاحيات البلوتوث"
    }
    val logoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) runCatching {
            val file = File(context.filesDir, "store_logo_" + System.currentTimeMillis() + ".img")
            context.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            } ?: error("تعذر قراءة الصورة")
            logoPath = file.absolutePath
            message = "تم حفظ الشعار محلياً"
        }.onFailure { message = it.message }
    }
    fun loadBluetooth() {
        if (Build.VERSION.SDK_INT >= 31 && !EscPosBluetoothPrinter.hasRuntimePermissions(context))
            btPermission.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN))
        else runCatching { EscPosBluetoothPrinter.getPairedPrinters(context) }
            .onSuccess { devices.clear(); devices.addAll(it) }.onFailure { message = it.message }
    }

    val current = settings
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("الإعدادات", style = MaterialTheme.typography.headlineSmall)
        if (current == null) CircularProgressIndicator() else {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("بيانات المؤسسة", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(storeName, { storeName = it }, Modifier.fillMaxWidth(), label = { Text("اسم المؤسسة") }, singleLine = true)
                    OutlinedTextField(storeAddress, { storeAddress = it }, Modifier.fillMaxWidth(), label = { Text("العنوان / الفرع") }, singleLine = true)
                    OutlinedTextField(storePhone, { storePhone = it }, Modifier.fillMaxWidth(), label = { Text("رقم الهاتف") }, singleLine = true)
                    OutlinedTextField(footer, { footer = it }, Modifier.fillMaxWidth(), label = { Text("نص التذييل") }, minLines = 2)
                    Text(if (logoPath.isBlank()) "لا يوجد شعار محدد" else "تم اختيار شعار محلي")
                    OutlinedButton(onClick = { logoPicker.launch("image/*") }, modifier = Modifier.fillMaxWidth()) { Text("اختيار شعار من المعرض") }
                    if (logoPath.isNotBlank()) TextButton(onClick = { logoPath = "" }) { Text("إزالة الشعار") }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("مقاس الورق")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(paperWidth == 58, { paperWidth = 58 }); Text("58mm")
                        Spacer(Modifier.weight(1f))
                        RadioButton(paperWidth == 80, { paperWidth = 80 }); Text("80mm")
                    }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("اتصال الطابعة")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(printerType == "BLUETOOTH", { printerType = "BLUETOOTH" }); Text("بلوتوث")
                        Spacer(Modifier.width(12.dp))
                        RadioButton(printerType == "WIFI", { printerType = "WIFI" }); Text("واي فاي / شبكة")
                    }
                    if (printerType == "BLUETOOTH") {
                        Text(if (mac.isBlank()) "لم يتم اختيار طابعة" else "$printerName ($mac)")
                        OutlinedButton(onClick = { loadBluetooth() }, modifier = Modifier.fillMaxWidth()) { Text("اكتشاف الطابعات المقترنة") }
                        devices.forEach { device ->
                            OutlinedButton(onClick = { mac = device.address; printerName = device.name }, modifier = Modifier.fillMaxWidth()) {
                                RadioButton(mac == device.address, null); Text(device.name + " — " + device.address)
                            }
                        }
                    } else {
                        OutlinedTextField(printerIp, { printerIp = it }, Modifier.fillMaxWidth(), label = { Text("عنوان IP") }, placeholder = { Text("192.168.1.100") }, singleLine = true)
                        OutlinedTextField(printerPort, { printerPort = it }, Modifier.fillMaxWidth(), label = { Text("منفذ TCP") }, singleLine = true)
                        OutlinedButton(enabled = !busy, onClick = {
                            busy = true
                            scope.launch {
                                runCatching { EscPosWifiPrinter(context).discoverRouterPrinters(printerPort.toIntOrNull() ?: 9100) }
                                    .onSuccess { list ->
                                        found.clear(); found.addAll(list.map { it.ipAddress })
                                        message = if (list.isEmpty()) "لم يتم العثور على أجهزة تستجيب على المنفذ" else "تم العثور على " + list.size + " جهاز"
                                    }.onFailure { message = it.message }
                                busy = false
                            }
                        }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "جارٍ البحث..." else "البحث التلقائي في الشبكة") }
                        found.forEach { ip ->
                            OutlinedButton(onClick = { printerIp = ip }, modifier = Modifier.fillMaxWidth()) {
                                RadioButton(printerIp == ip, null); Text(ip + ":" + printerPort)
                            }
                        }
                    }
                }
            }
            Button(onClick = {
                val port = printerPort.toIntOrNull()
                if (printerType == "WIFI" && (printerIp.isBlank() || port == null || port !in 1..65535)) message = "أدخل عنوان IP ومنفذاً صحيحاً"
                else viewModel.savePrinterSettings(current.copy(
                    storeName = storeName.trim(), storeAddress = storeAddress.trim(), storePhone = storePhone.trim(),
                    footerText = footer.trim(), storeLogoPath = logoPath, printerType = printerType,
                    printerIp = printerIp.trim(), printerPort = port ?: 9100,
                    printerName = printerName.takeIf { it.isNotBlank() }, printerMac = mac.takeIf { it.isNotBlank() },
                    paperWidthMm = paperWidth
                )) { result -> result.onSuccess { message = "تم حفظ بيانات المؤسسة والطابعة" }.onFailure { message = it.message } }
            }, modifier = Modifier.fillMaxWidth()) { Text("حفظ بيانات المؤسسة والطابعة") }
            OutlinedButton(enabled = !busy, onClick = {
                val sample = ReceiptBitmapRenderer.render(ReceiptData(
                    storeName = storeName.ifBlank { "أرجوان الخير" }, storePhone = storePhone,
                    invoiceNumber = "P01-0001", pointCode = current.pointCode, customerName = "عميل تجريبي",
                    customerPhone = "0500000000", paymentMethod = "CASH", createdAt = System.currentTimeMillis(),
                    items = listOf(ReceiptLine("صنف تجريبي", 1.0, 10.0, 10.0)), discount = 0.0,
                    subtotal = 10.0, total = 10.0, footerText = footer, qrPayload = "P01-0001|10.00",
                    paperWidthMm = paperWidth, storeAddress = storeAddress, storeLogoPath = logoPath
                ))
                busy = true
                scope.launch {
                    runCatching {
                        if (printerType == "WIFI") EscPosWifiPrinter(context).printBitmap(printerIp, printerPort.toIntOrNull() ?: 9100, sample).getOrThrow()
                        else {
                            check(mac.isNotBlank()) { "اختر طابعة البلوتوث أولاً" }
                            check(EscPosBluetoothPrinter.hasRuntimePermissions(context)) { "امنح صلاحيات البلوتوث أولاً" }
                            EscPosBluetoothPrinter.print(context, mac, sample)
                        }
                    }.onSuccess { message = "تم إرسال الإيصال التجريبي" }.onFailure { message = it.message }
                    sample.recycle()
                    busy = false
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("طباعة تجريبية") }
            message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        }
    }
}
