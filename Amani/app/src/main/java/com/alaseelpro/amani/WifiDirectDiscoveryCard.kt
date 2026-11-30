package com.alaseelpro.amani

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.alaseelpro.amani.printer.WifiDirectPrinterManager
import android.net.wifi.p2p.WifiP2pDevice
import kotlinx.coroutines.launch

@Composable
fun WifiDirectDiscoveryCard(onConnected: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val peers = remember { mutableStateListOf<WifiP2pDevice>() }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("ابدأ البحث لاكتشاف أجهزة Wi-Fi Direct القريبة") }

    fun discover() {
        busy = true
        scope.launch {
            runCatching { WifiDirectPrinterManager.discoverPeers(context) }
                .onSuccess {
                    peers.clear()
                    peers.addAll(it)
                    status = if (it.isEmpty()) "لم يعلن أي جهاز عن نفسه. تأكد من تشغيل Wi-Fi Direct في الطابعة ثم أعد البحث." else "الأجهزة المكتشفة: ${it.size}"
                }
                .onFailure { status = it.localizedMessage ?: "تعذر اكتشاف الأجهزة" }
            busy = false
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants.values.all { it }) discover()
        else status = "لم تُمنح صلاحية Wi-Fi Direct المطلوبة"
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("اكتشاف Wi-Fi Direct", style = MaterialTheme.typography.titleSmall)
            Button(enabled = !busy, onClick = {
                if (WifiDirectPrinterManager.hasRuntimePermissions(context)) discover()
                else permissionLauncher.launch(WifiDirectPrinterManager.requiredRuntimePermissions())
            }, modifier = Modifier.fillMaxWidth()) {
                if (busy) CircularProgressIndicator()
                else Text("البحث عن الأجهزة القريبة")
            }
            Text(status, style = MaterialTheme.typography.bodySmall)
            peers.forEach { peer ->
                OutlinedButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        runCatching { WifiDirectPrinterManager.connect(context, peer) }
                            .onSuccess { address ->
                                status = "تم الاتصال بـ ${peer.deviceName}. عنوان الطرف المقابل: $address"
                                onConnected(address)
                            }
                            .onFailure { status = it.localizedMessage ?: "فشل الاتصال" }
                        busy = false
                    }
                }, modifier = Modifier.fillMaxWidth()) {
                    Text("${peer.deviceName.ifBlank { "جهاز Wi-Fi Direct" }} — ${peer.deviceAddress}")
                }
            }
        }
    }
}
