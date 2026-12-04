package com.alaseelpro.amani

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asImageBitmap
import com.alaseelpro.amani.printer.*
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.alaseelpro.amani.data.local.BranchEntity
import com.alaseelpro.amani.data.local.LocalSettingsEntity
import com.alaseelpro.amani.data.local.QrCodeGenerator
import com.alaseelpro.amani.sync.channel.AesGcmCrypto
import com.alaseelpro.amani.sync.channel.EncryptedChannelManager
import com.alaseelpro.amani.sync.direct.getDeviceIpv4Addresses
import com.alaseelpro.amani.sync.direct.MainPointSyncService
import com.alaseelpro.amani.sync.EncryptedSyncWorker
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import androidx.core.content.ContextCompat
import com.alaseelpro.amani.data.backup.DatabaseBackupManager
import android.net.Uri

@Composable
fun PrinterSettingsScreen(viewModel: PosViewModel) {
    if (BuildConfig.IS_BRANCH_APP) {
        BranchPrinterSettingsScreen(viewModel)
        return
    }
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val invoices by viewModel.invoices.collectAsState()
    val scope = rememberCoroutineScope()
    var persistentFolderLinked by remember { mutableStateOf(DatabaseBackupManager.hasPersistentTree(context)) }
    var persistentLastUpdated by remember { mutableLongStateOf(DatabaseBackupManager.getLastUpdatedAt(context)) }
    var restorePromptDismissed by remember {
        mutableStateOf(context.getSharedPreferences("amani_database_backup", android.content.Context.MODE_PRIVATE)
            .getBoolean("restore_prompt_dismissed", false))
    }
    var pendingRestoreUri by remember { mutableStateOf<Uri?>(null) }
    val devices = remember { mutableStateListOf<PairedThermalPrinter>() }
    val found = remember { mutableStateListOf<String>() }
    var wifiScanResult by remember { mutableStateOf<WifiScanResult?>(null) }
    var storeName by remember(settings?.id) { mutableStateOf(settings?.storeName.orEmpty()) }
    var storeAddress by remember(settings?.id) { mutableStateOf(settings?.storeAddress.orEmpty()) }
    var storePhone by remember(settings?.id) { mutableStateOf(settings?.storePhone.orEmpty()) }
    var departmentName by remember(settings?.id) { mutableStateOf(settings?.departmentName?.ifBlank { "إدارة الحسابات" } ?: "إدارة الحسابات") }
    var storeEmail by remember(settings?.id) { mutableStateOf(settings?.storeEmail.orEmpty()) }
    var storeWebsite by remember(settings?.id) { mutableStateOf(settings?.storeWebsite.orEmpty()) }
    var isTaxEnabled by remember(settings?.id) { mutableStateOf(settings?.isTaxEnabled ?: false) }
    var taxRate by remember(settings?.id) { mutableStateOf((settings?.taxRate ?: 15.0).toString()) }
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

    val persistentTreePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { DatabaseBackupManager.savePersistentTreeUri(context, uri) }
                .onSuccess {
                    persistentFolderLinked = true
                    message = "تم ربط مجلد الملف الدائم"
                    scope.launch {
                        DatabaseBackupManager.syncToPersistentMasterFile(context)
                            .onSuccess {
                                persistentLastUpdated = DatabaseBackupManager.getLastUpdatedAt(context)
                                message = "تم إنشاء/تحديث ملف ${DatabaseBackupManager.MASTER_FILE_NAME}"
                            }
                            .onFailure { message = it.localizedMessage ?: "تعذر تحديث الملف الدائم" }
                    }
                }
                .onFailure { message = it.localizedMessage ?: "تعذر حفظ صلاحية المجلد" }
        }
    }
    val restoreDocumentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pendingRestoreUri = uri
    }
    val legacyStoragePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            scope.launch {
                DatabaseBackupManager.exportBackupToDownloads(context)
                    .onSuccess { message = "تم تصدير النسخة إلى التنزيلات/AmaniBackups/${it.name}" }
                    .onFailure { message = it.localizedMessage ?: "تعذر تصدير النسخة الاحتياطية" }
            }
        } else message = "يلزم السماح بالوصول إلى التنزيلات على هذا الإصدار من أندرويد"
    }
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
            if (invoices.isEmpty() && !restorePromptDismissed) {
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("هل لديك ملف قاعدة بيانات سابق (arjwan_master.db)؟", style = MaterialTheme.typography.titleMedium)
                        Text("إذا كنت قد استخدمت أرجوان الخير سابقاً، يمكنك اختيار النسخة السابقة لاستعادة فواتيرك وعملائك ومخزونك وإعداداتك.")
                        Button(onClick = { restoreDocumentPicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
                            Text("استعادة بياناتي السابقة")
                        }
                        TextButton(onClick = {
                            restorePromptDismissed = true
                            context.getSharedPreferences("amani_database_backup", android.content.Context.MODE_PRIVATE)
                                .edit().putBoolean("restore_prompt_dismissed", true).apply()
                        }) { Text("ليس الآن") }
                    }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("قاعدة البيانات الدائمة والنسخ الاحتياطي", style = MaterialTheme.typography.titleMedium)
                    val formattedUpdate = if (persistentLastUpdated > 0L)
                        SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale("ar")).format(Date(persistentLastUpdated))
                    else "لم يحدث تحديث بعد"
                    Text(
                        if (persistentFolderLinked) "مرتبط بملف arjwan_master.db — آخر تحديث تلقائي: $formattedUpdate"
                        else "غير مرتبط بعد — اختر مجلداً لحفظ ملف arjwan_master.db بشكل دائم"
                    )
                    OutlinedButton(onClick = { persistentTreePicker.launch(null) }, modifier = Modifier.fillMaxWidth()) {
                        Text("ربط مجلد الملف الدائم (تحديث تلقائي في نفس الملف)")
                    }
                    OutlinedButton(onClick = {
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
                        ) {
                            legacyStoragePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        } else {
                            scope.launch {
                                DatabaseBackupManager.exportBackupToDownloads(context)
                                    .onSuccess { message = "تم تصدير النسخة إلى التنزيلات/AmaniBackups/${it.name}" }
                                    .onFailure { message = it.localizedMessage ?: "تعذر تصدير النسخة الاحتياطية" }
                            }
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("تصدير نسخة احتياطية إلى التنزيلات") }
                    OutlinedButton(onClick = {
                        scope.launch {
                            runCatching { DatabaseBackupManager.shareBackupFile(context) }
                                .onFailure { message = it.localizedMessage ?: "تعذرت مشاركة النسخة" }
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("مشاركة النسخة (Drive / واتساب)") }
                    OutlinedButton(onClick = { restoreDocumentPicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
                        Text("استعادة قاعدة بيانات (.db)")
                    }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("بيانات هوية المنشأة", style = MaterialTheme.typography.titleMedium)
                    HorizontalDivider()
                    Text("إعدادات ضريبة القيمة المضافة", style = MaterialTheme.typography.titleMedium)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("تفعيل ضريبة القيمة المضافة")
                            Text(if (isTaxEnabled) "سيتم احتساب الضريبة على الفواتير الجديدة" else "الضريبة متوقفة للفواتير الجديدة", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = isTaxEnabled, onCheckedChange = { isTaxEnabled = it })
                    }
                    OutlinedTextField(
                        value = taxRate,
                        onValueChange = { value -> if (value.isEmpty() || value.matches(Regex("^\\\\d{0,3}([.]\\\\d{0,2})?$"))) taxRate = value },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("نسبة الضريبة (%)") },
                        enabled = isTaxEnabled,
                        singleLine = true,
                        supportingText = { Text("النسبة الافتراضية 15%، ويمكن تعديلها من هنا") }
                    )
                    OutlinedTextField(storeName, { storeName = it }, Modifier.fillMaxWidth(), label = { Text("اسم المنشأة") }, singleLine = true)
                    OutlinedTextField(departmentName, { departmentName = it }, Modifier.fillMaxWidth(), label = { Text("اسم الإدارة / القسم") }, singleLine = true)
                    OutlinedTextField(storeAddress, { storeAddress = it }, Modifier.fillMaxWidth(), label = { Text("العنوان / المدينة") }, singleLine = true)
                    OutlinedTextField(storePhone, { storePhone = it }, Modifier.fillMaxWidth(), label = { Text("رقم الهاتف") }, singleLine = true)
                    OutlinedTextField(storeEmail, { storeEmail = it }, Modifier.fillMaxWidth(), label = { Text("البريد الإلكتروني (اختياري)") }, singleLine = true)
                    OutlinedTextField(storeWebsite, { storeWebsite = it }, Modifier.fillMaxWidth(), label = { Text("الموقع الإلكتروني (اختياري)") }, singleLine = true)
                    Text(if (logoPath.isBlank()) "لا يوجد شعار محدد" else "تم اختيار شعار محلي")
                    OutlinedButton(onClick = { logoPicker.launch("image/*") }, modifier = Modifier.fillMaxWidth()) { Text("اختيار شعار من المعرض") }
                    if (logoPath.isNotBlank()) TextButton(onClick = { logoPath = "" }) { Text("إزالة الشعار") }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("مقاس الورق")
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(paperWidth == 58, { paperWidth = 58 }); Text("58mm")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(paperWidth == 80, { paperWidth = 80 }); Text("80mm")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(paperWidth == 210, { paperWidth = 210 }); Text("A4")
                        }
                    }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("اتصال الطابعة")
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(printerType == "BLUETOOTH", { printerType = "BLUETOOTH" }); Text("بلوتوث (Bluetooth)")
                            Spacer(Modifier.width(12.dp))
                            RadioButton(printerType == "WIFI", { printerType = "WIFI" }); Text("واي فاي / راوتر (9100)")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(printerType == "WIFI_DIRECT", { printerType = "WIFI_DIRECT" }); Text("واي فاي دايركت")
                            Spacer(Modifier.width(12.dp))
                            RadioButton(printerType == "SYSTEM_PRINT", { printerType = "SYSTEM_PRINT" }); Text("الطباعة الشاملة (A4 / NFC / Cloud / 4G)")
                        }
                    }
                    if (printerType == "BLUETOOTH") {
                        Text(if (mac.isBlank()) "لم يتم اختيار طابعة" else "$printerName ($mac)")
                        OutlinedButton(onClick = { loadBluetooth() }, modifier = Modifier.fillMaxWidth()) { Text("اكتشاف الطابعات المقترنة") }
                        devices.forEach { device ->
                            OutlinedButton(onClick = { mac = device.address; printerName = device.name }, modifier = Modifier.fillMaxWidth()) {
                                RadioButton(mac == device.address, null); Text(device.name + " — " + device.address)
                            }
                        }
                    } else if (printerType == "WIFI" || printerType == "WIFI_DIRECT") {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(printerIp, { printerIp = it }, Modifier.weight(1f),
                                label = { Text("عنوان IP للطابعة") },
                                placeholder = { Text("192.168.1.100") }, singleLine = true)
                            OutlinedButton(enabled = !busy && printerIp.isNotBlank() && (printerPort.toIntOrNull()?.let { it in 1..65535 } == true), onClick = {
                                busy = true
                                scope.launch {
                                    viewModel.wifiPrinter.testPrinterConnection(printerIp, printerPort.toIntOrNull() ?: 9100)
                                        .onSuccess { message = "نجح الاتصال بالطابعة $printerIp:$printerPort" }
                                        .onFailure { message = "فشل اتصال الطابعة: ${it.localizedMessage ?: "تعذر الوصول"}" }
                                    busy = false
                                }
                            }) { Text(if (busy) "..." else "اختبار الاتصال") }
                        }
                        OutlinedTextField(printerPort, { printerPort = it }, Modifier.fillMaxWidth(),
                            label = { Text("منفذ TCP (عادة 9100)") }, singleLine = true)
                        if (printerType == "WIFI") {
                            OutlinedButton(enabled = !busy, onClick = {
                                busy = true
                                scope.launch {
                                    val result = viewModel.wifiPrinter.discoverRouterPrinters(printerPort.toIntOrNull() ?: 9100)
                                    wifiScanResult = result
                                    found.clear()
                                    found.addAll(result.printers.map { it.ipAddress })
                                    message = result.errorMessage ?: if (result.printers.isEmpty()) "اكتمل الفحص دون العثور على طابعات" else "تم العثور على ${result.printers.size} طابعة"
                                    busy = false
                                }
                            }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "جارٍ البحث..." else "البحث التلقائي في شبكة الواي فاي") }
                            wifiScanResult?.let { scan ->
                                Text(
                                    scan.errorMessage ?: if (scan.printers.isEmpty()) {
                                        "تم فحص شبكة الواي فاي ${scan.scannedSubnet} — لم يتم العثور على طابعات على المنفذ ${printerPort}"
                                    } else {
                                        "تم فحص شبكة الواي فاي ${scan.scannedSubnet} — تم العثور على ${scan.printers.size} طابعة"
                                    },
                                    color = if (scan.errorMessage != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                )
                            }
                            found.forEach { ip ->
                                OutlinedButton(onClick = { printerIp = ip }, modifier = Modifier.fillMaxWidth()) {
                                    RadioButton(printerIp == ip, null); Text(ip + ":" + printerPort)
                                }
                            }
                        } else {
                            WifiDirectDiscoveryCard { address ->
                                message = "اكتمل اتصال Wi-Fi Direct. عنوان مالك المجموعة: $address. أدخل عنوان الطابعة الفعلي إذا كان مختلفاً."
                            }
                            Text("بعد الاتصال، استخدم عنوان IP الخاص بالطابعة ومنفذ ESC/POS للطباعة المباشرة.")
                        }
                    } else {
                        Text("يفتح هذا الخيار شاشة الطباعة الأصلية في أندرويد وتعرض خدمات الطباعة المثبتة على الجهاز، بما فيها خدمات Mopria أو الشركات عند تثبيتها.")
                    }
                }
            }
            Button(onClick = {
                val port = printerPort.toIntOrNull()
                if ((printerType == "WIFI" || (printerType == "WIFI_DIRECT" && printerIp.isNotBlank())) && (printerIp.isBlank() || port == null || port !in 1..65535)) message = "أدخل عنوان IP ومنفذاً صحيحاً"
                else viewModel.savePrinterSettings(current.copy(
                    storeName = storeName.trim(), departmentName = departmentName.trim().ifBlank { "إدارة الحسابات" },
                    storeAddress = storeAddress.trim(), storePhone = storePhone.trim(),
                    storeEmail = storeEmail.trim(), storeWebsite = storeWebsite.trim(),
                    isTaxEnabled = isTaxEnabled,
                    taxRate = taxRate.toDoubleOrNull()?.takeIf { it in 0.0..100.0 } ?: 15.0,
                    footerText = footer.trim(), storeLogoPath = logoPath, printerType = printerType,
                    printerIp = printerIp.trim(), printerPort = port ?: 9100,
                    printerName = printerName.takeIf { it.isNotBlank() }, printerMac = mac.takeIf { it.isNotBlank() },
                    paperWidthMm = paperWidth
                )) { result -> result.onSuccess { message = "تم حفظ بيانات المؤسسة والطابعة" }.onFailure { message = it.message } }
            }, modifier = Modifier.fillMaxWidth()) { Text("حفظ بيانات المؤسسة والطابعة") }
            OutlinedButton(enabled = !busy && printerType != "SYSTEM_PRINT" && paperWidth != 210 && !(printerType == "WIFI_DIRECT" && printerIp.isBlank()), onClick = {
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
                        if (printerType == "WIFI" || printerType == "WIFI_DIRECT") { check(printerIp.isNotBlank()) { "أدخل IP الطابعة للطباعة الحرارية المباشرة" }; viewModel.wifiPrinter.printBitmap(printerIp, printerPort.toIntOrNull() ?: 9100, sample).getOrThrow() }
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
            DirectSyncSettingsCard(viewModel, current)
            message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            pendingRestoreUri?.let { uri ->
                AlertDialog(
                    onDismissRequest = { pendingRestoreUri = null },
                    title = { Text("تأكيد استعادة قاعدة البيانات") },
                    text = { Text("سيتم استبدال البيانات الحالية بمحتوى الملف المحدد، ثم سيُعاد تشغيل التطبيق. تأكد من تصدير نسخة احتياطية حالية قبل المتابعة.") },
                    confirmButton = {
                        TextButton(onClick = {
                            pendingRestoreUri = null
                            scope.launch {
                                DatabaseBackupManager.restoreFromUri(context, uri)
                                    .onFailure { message = it.localizedMessage ?: "تعذرت استعادة قاعدة البيانات" }
                            }
                        }) { Text("استعادة") }
                    },
                    dismissButton = { TextButton(onClick = { pendingRestoreUri = null }) { Text("إلغاء") } }
                )
            }
        }
    }
}

@Composable
private fun DirectSyncSettingsCard(viewModel: PosViewModel, current: LocalSettingsEntity) {
    val context = LocalContext.current
    LaunchedEffect(current.directServerEnabled, current.isMainPoint) { if (current.isMainPoint && current.directServerEnabled) MainPointSyncService.start(context) }
    val branches by viewModel.observeBranches().collectAsState(initial = emptyList())
    var ips by remember { mutableStateOf(getDeviceIpv4Addresses()) }
    var endpoint by remember(current.id) {
        mutableStateOf(current.transportEndpoint.ifBlank { ips.firstOrNull()?.ip?.let { "http://" + it + ":8765" }.orEmpty() })
    }
    var branchName by remember { mutableStateOf("") }
    var pairingQr by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var showRotateConfirmation by remember { mutableStateOf(false) }
    var clearExistingBranches by remember { mutableStateOf(false) }
    var branchPendingDeletion by remember { mutableStateOf<BranchEntity?>(null) }

    val pairingScanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val config = result.contents?.trim()?.takeIf { it.isNotBlank() }
            ?.let { EncryptedChannelManager.parsePairingQr(it) }
        if (config == null) {
            message = "رمز QR غير صالح أو لا يحتوي بيانات إقران أرجوان الخير"
            busy = false
        } else {
            val paired = current.copy(
                pointCode = config.assignedPointCode,
                isMainPoint = false,
                channelId = config.channelId,
                channelMasterKey = config.masterKeyBase64,
                transportEndpoint = config.transportEndpoint,
                transportToken = config.transportToken,
                directServerEnabled = false
            )
            viewModel.saveLocalSettings(paired) { saved ->
                saved.onSuccess {
                    EncryptedSyncWorker.schedulePeriodicSync(context)
                    EncryptedSyncWorker.enqueueImmediateSync(context)
                    message = "تم إقران الجهاز كفرع " + config.assignedPointCode + " وبدأت المزامنة المباشرة"
                }.onFailure { message = it.message }
                busy = false
            }
        }
    }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            pairingScanLauncher.launch(
                ScanOptions()
                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    .setPrompt("وجّه الكاميرا نحو رمز QR")
                    .setBeepEnabled(false)
                    .setOrientationLocked(false)
            )
        } else {
            message = "يجب السماح باستخدام الكاميرا لمسح رمز الإقران"
            busy = false
        }
    }

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val updated = current.copy(directServerEnabled = true, transportEndpoint = endpoint.trim())
        viewModel.saveLocalSettings(updated) { result ->
            result.onSuccess {
                MainPointSyncService.start(context)
                message = if (granted || Build.VERSION.SDK_INT < 33) "تم تشغيل خادم الاستقبال على المنفذ 8765"
                    else "تم تشغيل الخادم؛ إذن الإشعارات مرفوض وقد لا يظهر الإشعار في درج الإشعارات"
            }.onFailure { message = it.message }
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text("إدارة الفروع والقناة المشفّرة المباشرة", style = MaterialTheme.typography.titleMedium)
            if (current.isMainPoint) {
                Text("عناوين IPv4 المكتشفة — اختر عنوان الاتصال بلمسة واحدة:", style = MaterialTheme.typography.bodySmall)
                if (ips.isEmpty()) {
                    Text("لم يتم اكتشاف عنوان شبكة حالياً", style = MaterialTheme.typography.bodySmall)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ips.forEach { detected ->
                            val ip = detected.ip
                            val selectedIp = endpoint.trim().removePrefix("http://").substringBefore(":")
                            FilterChip(
                                selected = selectedIp == ip,
                                onClick = { endpoint = "http://$ip:8765" },
                                label = { Text(detected.label + " — " + ip) }
                            )
                        }
                    }
                }
                TextButton(onClick = { ips = getDeviceIpv4Addresses() }) {
                    Text("تحديث عناوين IP المكتشفة")
                }
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("عنوان الاتصال المباشر للهاتف الرئيسي") },
                    placeholder = { Text("http://192.168.1.10:8765 أو http://100.x.x.x:8765") },
                    singleLine = true
                )
                OutlinedButton(onClick = {
                    if (!endpoint.trim().startsWith("http://") || !endpoint.trim().contains(":8765")) {
                        message = "أدخل عنواناً مباشراً صحيحاً ينتهي بالمنفذ 8765"
                    } else viewModel.saveLocalSettings(current.copy(transportEndpoint = endpoint.trim())) {
                        it.onSuccess { message = "تم حفظ عنوان الاتصال" }.onFailure { message = it.message }
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("حفظ عنوان الاتصال") }

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("تفعيل استقبال الفروع (القناة المباشرة)", fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                        Text(if (current.directServerEnabled) "الخادم مفعّل" else "الخادم متوقف", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(
                        checked = current.directServerEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled) {
                                if (current.channelId.isBlank() || current.channelMasterKey.isBlank() || current.transportToken.isBlank()) {
                                    message = "أنشئ قناة مشفّرة أولاً"
                                } else if (!endpoint.trim().startsWith("http://") || !endpoint.trim().contains(":8765")) {
                                    message = "أدخل عنوان اتصال صحيحاً أولاً"
                                } else if (Build.VERSION.SDK_INT >= 33 &&
                                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    viewModel.saveLocalSettings(current.copy(directServerEnabled = true, transportEndpoint = endpoint.trim())) { result ->
                                        result.onSuccess { MainPointSyncService.start(context); message = "تم تشغيل القناة المباشرة" }
                                            .onFailure { message = it.message }
                                    }
                                }
                            } else {
                                MainPointSyncService.stop(context)
                                viewModel.saveLocalSettings(current.copy(directServerEnabled = false)) {
                                    it.onSuccess { message = "تم إيقاف استقبال الفروع" }.onFailure { message = it.message }
                                }
                            }
                        }
                    )
                }
                if (current.channelId.isBlank()) {
                    Button(onClick = {
                        if (!endpoint.trim().startsWith("http://") || !endpoint.trim().contains(":8765")) {
                            message = "أدخل عنوان اتصال مباشر صحيحاً قبل إنشاء القناة"
                        } else {
                            val next = current.copy(
                                channelId = EncryptedChannelManager.createNewChannelId(),
                                channelMasterKey = AesGcmCrypto.generateChannelKeyBase64(),
                                transportToken = EncryptedChannelManager.generateTransportToken(),
                                transportEndpoint = endpoint.trim()
                            )
                            viewModel.saveLocalSettings(next) {
                                it.onSuccess { message = "تم إنشاء قناة AES-256 جديدة وحفظها محلياً" }
                                    .onFailure { message = it.message }
                            }
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("إنشاء قناة مشفّرة جديدة") }
                } else {
                    Text("القناة: " + current.channelId, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = {
                        clearExistingBranches = false
                        showRotateConfirmation = true
                    }, modifier = Modifier.fillMaxWidth()) { Text("تدوير القناة وإنشاء مفتاح جديد") }
                    OutlinedTextField(branchName, { branchName = it }, modifier = Modifier.fillMaxWidth(), label = { Text("اسم الفرع الجديد") }, singleLine = true)
                    Button(enabled = !busy, onClick = {
                        if (branchName.isBlank()) message = "أدخل اسم الفرع"
                        else if (!current.directServerEnabled) message = "شغّل استقبال الفروع قبل إنشاء رمز الإقران"
                        else if (endpoint.isBlank() || current.channelId.isBlank()) message = "أكمل إعداد القناة والعنوان أولاً"
                        else {
                            val code = viewModel.nextBranchPointCode(branches)
                            val qr = EncryptedChannelManager.createBranchPairingQr(
                                current.channelId, code, branchName.trim(), current.channelMasterKey,
                                endpoint.trim(), current.transportToken
                            )
                            busy = true
                            viewModel.saveBranch(BranchEntity(pointCode = code, branchName = branchName.trim())) { saved ->
                                saved.onSuccess {
                                    pairingQr = qr
                                    branchName = ""
                                    message = "تم تسجيل الفرع " + code + " ويمكن الآن مسح رمز الإقران"
                                }.onFailure { message = it.message ?: "تعذر تسجيل الفرع" }
                                busy = false
                            }
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("+ إنشاء فرع جديد وعرض QR للإقران") }
                }
                if (branches.isNotEmpty()) {
                    HorizontalDivider()
                    Text("الفروع المرتبطة", style = MaterialTheme.typography.titleSmall)
                    branches.forEach { branch ->
                        val sales by viewModel.observeBranchSalesTotal(branch.pointCode).collectAsState(initial = 0.0)
                        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Text(branch.pointCode + " — " + branch.branchName, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("صلاحية المشتريات والموردين", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                Switch(
                                    checked = branch.allowPurchases,
                                    onCheckedChange = { allow ->
                                        viewModel.setBranchPurchasesPermission(branch.pointCode, allow) { result ->
                                            message = result.fold(
                                                { if (allow) "تم منح صلاحية المشتريات للفرع " + branch.pointCode else "تم سحب صلاحية المشتريات من الفرع " + branch.pointCode },
                                                { it.localizedMessage ?: "تعذر تحديث صلاحية المشتريات" }
                                            )
                                        }
                                    }
                                )
                            }
                            Text("إجمالي المبيعات: " + String.format(Locale.US, "%.2f ر.س", sales), style = MaterialTheme.typography.bodySmall)
                            Text(
                                if (branch.lastSyncAt > 0L) "آخر اتصال: " + SimpleDateFormat("yyyy/MM/dd HH:mm", Locale("ar")).format(Date(branch.lastSyncAt))
                                else "لم يتصل بعد",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    runCatching { viewModel.getPairingQrForBranch(branch) }
                                        .onSuccess { pairingQr = it }
                                        .onFailure { message = it.localizedMessage }
                                }) { Text("عرض QR") }
                                TextButton(onClick = { branchPendingDeletion = branch }) {
                                    Text("حذف", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }
            } else {
                Text("هذا الجهاز مضبوط كنقطة فرعية: " + current.pointCode)
                Button(enabled = !busy, onClick = {
                    busy = true
                    message = null
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        pairingScanLauncher.launch(
                            ScanOptions()
                                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                .setPrompt("وجّه الكاميرا نحو رمز QR")
                                .setBeepEnabled(false)
                                .setOrientationLocked(false)
                        )
                    } else {
                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("ربط هذا الجهاز كفرع عبر مسح QR") }
                OutlinedButton(onClick = { EncryptedSyncWorker.enqueueImmediateSync(context); message = "تم طلب المزامنة الآن" },
                    modifier = Modifier.fillMaxWidth()) { Text("مزامنة الآن") }
            }
            message?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) }
        }
    }

    if (showRotateConfirmation) {
        AlertDialog(
            onDismissRequest = { showRotateConfirmation = false },
            title = { Text("تأكيد تدوير القناة") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("سيتم إنشاء قناة ومفتاح جديدين، ويجب إعادة إقران الأجهزة الفرعية.")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = clearExistingBranches, onCheckedChange = { clearExistingBranches = it })
                        Text("حذف قائمة الفروع القديمة غير المتصلة أيضاً")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showRotateConfirmation = false
                    viewModel.rotateChannel(clearExistingBranches) { result ->
                        result.onSuccess { message = "تم تدوير القناة بنجاح" }
                            .onFailure { message = it.localizedMessage ?: "تعذر تدوير القناة" }
                    }
                }) { Text("تأكيد التدوير") }
            },
            dismissButton = { TextButton(onClick = { showRotateConfirmation = false }) { Text("إلغاء") } }
        )
    }

    branchPendingDeletion?.let { branch ->
        AlertDialog(
            onDismissRequest = { branchPendingDeletion = null },
            title = { Text("حذف الفرع ${branch.pointCode}؟") },
            text = { Text("سيُحذف سجل الفرع من القائمة فقط، وستبقى فواتيره التاريخية محفوظة.") },
            confirmButton = {
                TextButton(onClick = {
                    branchPendingDeletion = null
                    viewModel.deleteBranch(branch.pointCode) { result ->
                        result.onSuccess { message = "تم حذف سجل الفرع ${branch.pointCode}" }
                            .onFailure { message = it.localizedMessage ?: "تعذر حذف الفرع" }
                    }
                }) { Text("حذف", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { branchPendingDeletion = null }) { Text("إلغاء") } }
        )
    }

    pairingQr?.let { qr ->
        val bitmap = remember(qr) { QrCodeGenerator.createBitmap(qr, 640).asImageBitmap() }
        AlertDialog(
            onDismissRequest = { pairingQr = null },
            title = { Text("رمز إقران الفرع") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Image(bitmap, contentDescription = "رمز QR لإقران الفرع", modifier = Modifier.size(250.dp))
                    Text("امسح الرمز من الهاتف الفرعي. يحتوي على عنوان P01 ومفتاح القناة ورمز التحقق.")
                }
            },
            confirmButton = { TextButton(onClick = { pairingQr = null }) { Text("تم") } }
        )
    }
}
