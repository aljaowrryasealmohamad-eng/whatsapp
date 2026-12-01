package com.alaseelpro.amani

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Snackbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.alaseelpro.amani.printer.EscPosBluetoothPrinter
import com.alaseelpro.amani.printer.EscPosWifiPrinter
import com.alaseelpro.amani.printer.PairedThermalPrinter
import com.alaseelpro.amani.sync.EncryptedSyncWorker
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
fun BranchPrinterSettingsScreen(viewModel: PosViewModel) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val pendingCount by viewModel.pendingSyncCount.collectAsState()
    val devices = remember { androidx.compose.runtime.mutableStateListOf<PairedThermalPrinter>() }
    val found = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    var wifiScanResult by remember { mutableStateOf<com.alaseelpro.amani.printer.WifiScanResult?>(null) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var printerType by remember(settings?.id) { mutableStateOf(settings?.printerType ?: "BLUETOOTH") }
    var printerIp by remember(settings?.id) { mutableStateOf(settings?.printerIp.orEmpty()) }
    var printerPort by remember(settings?.id) { mutableStateOf((settings?.printerPort ?: 9100).toString()) }
    var printerMac by remember(settings?.id) { mutableStateOf(settings?.printerMac.orEmpty()) }
    var printerName by remember(settings?.id) { mutableStateOf(settings?.printerName.orEmpty()) }
    var paperWidth by remember(settings?.id) { mutableIntStateOf(settings?.paperWidthMm ?: 58) }
    var showPairing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.all { it }) {
            runCatching { EscPosBluetoothPrinter.getPairedPrinters(context) }
                .onSuccess { devices.clear(); devices.addAll(it) }
                .onFailure { message = it.message ?: "تعذر قراءة الطابعات" }
        } else message = "لم تُمنح صلاحيات البلوتوث"
    }

    if (showPairing) {
        Column(Modifier.fillMaxSize()) {
            TextButton(onClick = { showPairing = false }) { Text("العودة إلى إعدادات الفرع") }
            BranchPairingScreen(viewModel)
        }
        return
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("إعدادات الفرع", style = MaterialTheme.typography.headlineSmall)
        val current = settings
        if (current == null) {
            Text("جارٍ تحميل الإعدادات...")
        } else {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("حالة المزامنة", style = MaterialTheme.typography.titleMedium)
                    Text("رمز الفرع: ${current.pointCode}")
                    Text("الفواتير والسندات المعلقة: $pendingCount")
                    Text("عنوان الرئيسي: ${current.transportEndpoint.ifBlank { "غير مضبوط" }}")
                    if (current.lastSyncError.isNotBlank()) Text("آخر خطأ مزامنة: ${current.lastSyncError}", color = MaterialTheme.colorScheme.error)
                    Text(
                        if (current.lastSyncAt > 0L) "آخر مزامنة: " + java.text.SimpleDateFormat("yyyy/MM/dd HH:mm", Locale("ar")).format(java.util.Date(current.lastSyncAt))
                        else "لم تكتمل مزامنة ناجحة بعد"
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            viewModel.syncNowDirect { result ->
                                message = result.fold({ it }, { "فشلت المزامنة: ${it.localizedMessage ?: "خطأ غير معروف"}" })
                            }
                        }, modifier = Modifier.weight(1f)) { Text("مزامنة الآن") }
                        OutlinedButton(onClick = {
                            viewModel.testConnectionToMain { result ->
                                message = result.fold({ it }, { "فشل الاتصال: ${it.localizedMessage ?: "خطأ غير معروف"}" })
                            }
                        }, modifier = Modifier.weight(1f)) { Text("اختبار الاتصال بالرئيسي") }
                    }
                    OutlinedButton(onClick = { showPairing = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("إعادة مسح QR / تغيير ارتباط الفرع")
                    }
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("إعدادات الطابعة (واي فاي / راوتر 9100)", style = MaterialTheme.typography.titleMedium)
                    Text("نوع الاتصال")
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = printerType == "BLUETOOTH", onClick = { printerType = "BLUETOOTH" })
                            Text("بلوتوث (Bluetooth)")
                            Spacer(Modifier.width(10.dp))
                            RadioButton(selected = printerType == "WIFI", onClick = { printerType = "WIFI" })
                            Text("واي فاي / راوتر (9100)")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = printerType == "WIFI_DIRECT", onClick = { printerType = "WIFI_DIRECT" })
                            Text("واي فاي دايركت")
                            Spacer(Modifier.width(10.dp))
                            RadioButton(selected = printerType == "SYSTEM_PRINT", onClick = { printerType = "SYSTEM_PRINT" })
                            Text("الطباعة الشاملة (A4 / NFC / Cloud / 4G)")
                        }
                    }
                    if (printerType == "BLUETOOTH") {
                        Text(if (printerMac.isBlank()) "لم يتم اختيار طابعة" else "$printerName ($printerMac)")
                        OutlinedButton(
                            onClick = {
                                if (Build.VERSION.SDK_INT >= 31) {
                                    permissionLauncher.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN))
                                } else {
                                    runCatching { EscPosBluetoothPrinter.getPairedPrinters(context) }
                                        .onSuccess { devices.clear(); devices.addAll(it) }
                                        .onFailure { message = it.message ?: "تعذر قراءة الطابعات" }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("اكتشاف الطابعات المقترنة") }
                        devices.forEach { device ->
                            OutlinedButton(
                                onClick = { printerMac = device.address; printerName = device.name },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                RadioButton(selected = printerMac == device.address, onClick = null)
                                Text(device.name + " — " + device.address)
                            }
                        }
                    } else if (printerType == "WIFI" || printerType == "WIFI_DIRECT") {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = printerIp, onValueChange = { printerIp = it },
                                modifier = Modifier.weight(1f), label = { Text("عنوان IP للطابعة") },
                                placeholder = { Text("192.168.1.100") }, singleLine = true
                            )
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
                        OutlinedTextField(
                            value = printerPort, onValueChange = { printerPort = it },
                            modifier = Modifier.fillMaxWidth(), label = { Text("منفذ TCP (عادة 9100)") }, singleLine = true
                        )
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
                                    RadioButton(selected = printerIp == ip, onClick = null)
                                    Text("$ip:$printerPort")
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
                    Text("عرض الورق")
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = paperWidth == 58, onClick = { paperWidth = 58 }); Text("58mm")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = paperWidth == 80, onClick = { paperWidth = 80 }); Text("80mm")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = paperWidth == 210, onClick = { paperWidth = 210 }); Text("A4")
                        }
                    }
                    Button(onClick = {
                        val port = printerPort.toIntOrNull()
                        if ((printerType == "WIFI" || (printerType == "WIFI_DIRECT" && printerIp.isNotBlank())) && (printerIp.isBlank() || port == null || port !in 1..65535)) {
                            message = "أدخل عنوان IP ومنفذاً صحيحاً"
                        } else {
                            viewModel.savePrinterSettings(current.copy(
                                printerType = printerType,
                                printerIp = printerIp.trim(),
                                printerPort = port ?: 9100,
                                printerMac = printerMac.takeIf { it.isNotBlank() },
                                printerName = printerName.takeIf { it.isNotBlank() },
                                paperWidthMm = paperWidth
                            )) { result ->
                                message = result.fold({ "تم حفظ إعدادات الطابعة" }, { it.message ?: "تعذر حفظ الإعدادات" })
                            }
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("حفظ إعدادات الطابعة") }
                }
            }
            message?.let { Snackbar { Text(it) } }
        }
    }
}
