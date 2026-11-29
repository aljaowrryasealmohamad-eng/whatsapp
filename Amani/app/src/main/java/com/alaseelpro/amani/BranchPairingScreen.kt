package com.alaseelpro.amani

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.alaseelpro.amani.sync.EncryptedSyncWorker
import com.alaseelpro.amani.sync.channel.EncryptedChannelManager
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

@Composable
fun BranchPairingScreen(viewModel: PosViewModel) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    var pairingCode by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun applyPairing(rawValue: String) {
        val config = EncryptedChannelManager.parsePairingQr(rawValue.trim())?.takeIf { parsed ->
            runCatching {
                parsed.channelId.isNotBlank() &&
                    parsed.assignedPointCode.startsWith("P") &&
                    parsed.assignedPointCode != "P01" &&
                    parsed.masterKeyBase64.isNotBlank() &&
                    parsed.transportEndpoint.isNotBlank() &&
                    parsed.transportToken.isNotBlank()
            }.getOrDefault(false)
        }
        if (config == null) {
            message = "كود الإقران غير صالح أو بيانات القناة غير مكتملة"
            busy = false
            return
        }
        val current = settings
        if (current == null) {
            message = "انتظر تحميل الإعدادات المحلية ثم أعد المحاولة"
            busy = false
            return
        }
        val paired = current.copy(
            pointCode = config.assignedPointCode,
            isMainPoint = false,
            channelId = config.channelId,
            channelMasterKey = config.masterKeyBase64,
            transportEndpoint = config.transportEndpoint,
            transportToken = config.transportToken,
            directServerEnabled = false
        )
        viewModel.saveLocalSettings(paired) { result ->
            result.onSuccess {
                EncryptedSyncWorker.schedulePeriodicSync(context)
                EncryptedSyncWorker.enqueueImmediateSync(context)
                pairingCode = ""
                message = "تم ربط الجهاز بنجاح كـ ${config.assignedPointCode}. بدأت المزامنة المشفّرة."
            }.onFailure {
                message = it.message ?: "تعذر حفظ بيانات الإقران"
            }
            busy = false
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("ربط نقطة البيع الفرعية", style = MaterialTheme.typography.headlineSmall)
        Text(
            "اربط هذا الهاتف بالجوال الرئيسي مرة واحدة لاستقبال كتالوج الأصناف والعملاء وإرسال الفواتير وسندات القبض عبر قناة مشفّرة.",
            style = MaterialTheme.typography.bodyMedium
        )
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("الإقران باستخدام QR", style = MaterialTheme.typography.titleMedium)
                Button(
                    enabled = !busy && settings != null,
                    onClick = {
                        busy = true
                        message = null
                        GmsBarcodeScanning.getClient(context).startScan()
                            .addOnSuccessListener { result ->
                                val raw = result.rawValue
                                if (raw.isNullOrBlank()) {
                                    message = "لم يتم العثور على بيانات داخل رمز QR"
                                    busy = false
                                } else applyPairing(raw)
                            }
                            .addOnCanceledListener {
                                busy = false
                                message = "تم إلغاء مسح رمز QR"
                            }
                            .addOnFailureListener { error ->
                                busy = false
                                message = error.localizedMessage ?: "تعذر تشغيل ماسح QR"
                            }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("مسح رمز QR من الجوال الرئيسي") }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("الإقران اليدوي", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = pairingCode,
                    onValueChange = { pairingCode = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("الصق كود الإقران POSLINK") },
                    minLines = 3
                )
                OutlinedButton(
                    enabled = !busy && pairingCode.isNotBlank() && settings != null,
                    onClick = {
                        busy = true
                        message = null
                        applyPairing(pairingCode)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("تأكيد كود الإقران") }
            }
        }
        if (settings == null || busy) CircularProgressIndicator()
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) }
    }
}
