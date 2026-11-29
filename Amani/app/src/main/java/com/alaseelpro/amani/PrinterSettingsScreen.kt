package com.alaseelpro.amani

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.alaseelpro.amani.data.local.LocalSettingsEntity
import com.alaseelpro.amani.printer.EscPosBluetoothPrinter
import com.alaseelpro.amani.printer.PairedThermalPrinter
import com.alaseelpro.amani.printer.ReceiptBitmapRenderer
import com.alaseelpro.amani.printer.ReceiptData
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun PrinterSettingsScreen(viewModel: PosViewModel) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val scope = rememberCoroutineScope()
    val devices = remember { mutableStateListOf<PairedThermalPrinter>() }
    var storeName by remember(settings?.id) { mutableStateOf(settings?.storeName.orEmpty()) }
    var storePhone by remember(settings?.id) { mutableStateOf(settings?.storePhone.orEmpty()) }
    var footer by remember(settings?.id) { mutableStateOf(settings?.footerText.orEmpty()) }
    var selectedMac by remember(settings?.id) { mutableStateOf(settings?.printerMac.orEmpty()) }
    var selectedName by remember(settings?.id) { mutableStateOf(settings?.printerName.orEmpty()) }
    var paperWidth by remember(settings?.id) { mutableStateOf(settings?.paperWidthMm ?: 58) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) {
            runCatching { EscPosBluetoothPrinter.getPairedPrinters(context) }
                .onSuccess { devices.clear(); devices.addAll(it) }
                .onFailure { message = it.message }
        } else message = "لم تُمنح صلاحيات البلوتوث المطلوبة"
    }

    fun loadPrinters() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !EscPosBluetoothPrinter.hasRuntimePermissions(context)) {
            permissionLauncher.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN))
        } else {
            runCatching { EscPosBluetoothPrinter.getPairedPrinters(context) }
                .onSuccess { devices.clear(); devices.addAll(it); message = "تم تحديث قائمة الأجهزة المقترنة" }
                .onFailure { message = it.message }
        }
    }

    val current = settings
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("الطابعة والإعدادات", style = MaterialTheme.typography.headlineSmall)
        if (current == null) {
            CircularProgressIndicator()
        } else {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("بيانات المتجر", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(storeName, { storeName = it }, Modifier.fillMaxWidth(), label = { Text("اسم المتجر") }, singleLine = true)
                    OutlinedTextField(storePhone, { storePhone = it }, Modifier.fillMaxWidth(), label = { Text("هاتف المتجر") }, singleLine = true)
                    OutlinedTextField(footer, { footer = it }, Modifier.fillMaxWidth(), label = { Text("تذييل الإيصال") }, minLines = 2)
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("مقاس الورق", style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = paperWidth == 58, onClick = { paperWidth = 58 })
                        Text("58mm (384px)")
                        Spacer(Modifier.weight(1f))
                        RadioButton(selected = paperWidth == 80, onClick = { paperWidth = 80 })
                        Text("80mm (576px)")
                    }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("الطابعة الافتراضية", style = MaterialTheme.typography.titleMedium)
                    Text(if (selectedName.isBlank()) "لم يتم اختيار طابعة" else "$selectedName ($selectedMac)")
                    OutlinedButton(onClick = { loadPrinters() }, modifier = Modifier.fillMaxWidth()) { Text("عرض الطابعات المقترنة") }
                    if (devices.isEmpty()) Text("لا توجد أجهزة معروضة. تأكد من اقتران الطابعة ثم حدّث القائمة.", style = MaterialTheme.typography.bodySmall)
                    devices.forEach { device ->
                        OutlinedButton(
                            onClick = { selectedMac = device.address; selectedName = device.name },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            RadioButton(selected = selectedMac == device.address, onClick = null)
                            Text(device.name + " — " + device.address)
                        }
                    }
                }
            }
            Button(
                onClick = {
                    viewModel.savePrinterSettings(current.copy(
                        storeName = storeName.trim(),
                        storePhone = storePhone.trim(),
                        footerText = footer.trim(),
                        printerName = selectedName.takeIf { it.isNotBlank() },
                        printerMac = selectedMac.takeIf { it.isNotBlank() },
                        paperWidthMm = paperWidth
                    )) { result ->
                        result.onSuccess { message = "تم حفظ إعدادات الطابعة محلياً" }
                            .onFailure { message = it.message ?: "تعذر حفظ الإعدادات" }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("حفظ الإعدادات") }

            OutlinedButton(
                onClick = {
                    val mac = selectedMac
                    if (mac.isBlank()) message = "اختر الطابعة الافتراضية أولاً"
                    else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !EscPosBluetoothPrinter.hasRuntimePermissions(context)) {
                        permissionLauncher.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN))
                    } else {
                        busy = true
                        val sample = ReceiptBitmapRenderer.render(ReceiptData(
                            storeName = storeName.ifBlank { "أرجوان الخير" },
                            storePhone = storePhone,
                            invoiceNumber = "P01-0001",
                            pointCode = "P01",
                            customerName = "عميل تجريبي",
                            customerPhone = "0500000000",
                            paymentMethod = "CASH",
                            createdAt = System.currentTimeMillis(),
                            items = listOf(ReceiptBitmapRendererSample.line()),
                            discount = 0.0,
                            subtotal = 10.0,
                            total = 10.0,
                            footerText = footer,
                            qrPayload = "P01-0001|10.00",
                            paperWidthMm = paperWidth
                        ))
                        scope.launch {
                            runCatching { EscPosBluetoothPrinter.print(context, mac, sample) }
                                .onSuccess { message = "تم إرسال الإيصال التجريبي إلى الطابعة" }
                                .onFailure { message = it.message ?: "فشلت الطباعة" }
                            sample.recycle()
                            busy = false
                        }
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (busy) CircularProgressIndicator()
                else Text("طباعة تجريبية")
            }
            message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        }
    }
}

private object ReceiptBitmapRendererSample {
    fun line() = com.alaseelpro.amani.printer.ReceiptLine("صنف تجريبي", 1.0, 10.0, 10.0)
}
