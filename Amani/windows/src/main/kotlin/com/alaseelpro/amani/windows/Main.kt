package com.alaseelpro.amani.windows

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.google.gson.JsonParser
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.prefs.Preferences

private enum class DesktopSection(val title: String, val subtitle: String) {
    HOME("الرئيسية", "ملخص حالة النظام"),
    POS("نقطة البيع", "المبيعات والفواتير"),
    CUSTOMERS("العملاء", "حسابات العملاء والتحصيل"),
    INVOICES("الفواتير", "سجل الفواتير والمرتجعات"),
    INVENTORY("المخزون", "الأصناف والكميات"),
    PURCHASES("المشتريات والموردون", "فواتير الشراء وحسابات الموردين"),
    REPORTS("التقارير", "التقارير المالية والتشغيلية"),
    SETTINGS("الإعدادات والربط", "الاتصال بالنظام الرئيسي")
}

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "أرجوان الخير",
        state = rememberWindowState(width = 1440.dp, height = 900.dp)
    ) {
        DesktopApp()
    }
}

@Composable
private fun DesktopApp() {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        MaterialTheme(colorScheme = lightColorScheme()) {
            val preferences = remember {
                Preferences.userRoot().node("com/alaseelpro/amani/windows")
            }
            var selected by remember { mutableStateOf(DesktopSection.HOME) }
            var endpoint by remember {
                mutableStateOf(preferences.get("endpoint", "http://127.0.0.1:8765/"))
            }
            var channelId by remember { mutableStateOf(preferences.get("channelId", "")) }
            var transportToken by remember { mutableStateOf("") }
            var connectionMessage by remember { mutableStateOf("لم يتم اختبار الاتصال بعد") }
            var connectionOk by remember { mutableStateOf<Boolean?>(null) }
            var checking by remember { mutableStateOf(false) }
            val scope = rememberCoroutineScope()

            Row(Modifier.fillMaxSize().background(Color(0xFFF4F6FA))) {
                Column(
                    modifier = Modifier.width(250.dp).fillMaxHeight()
                        .background(Color(0xFF17243A)).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("أرجوان الخير", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                    Text("نظام إدارة ونقاط بيع", color = Color(0xFFB9C7DA), fontSize = 13.sp)
                    Spacer(Modifier.height(18.dp))
                    Divider(color = Color(0xFF34445D))
                    Spacer(Modifier.height(8.dp))
                    DesktopSection.entries.forEach { item ->
                        val active = selected == item
                        Surface(
                            onClick = { selected = item },
                            color = if (active) Color(0xFF315B91) else Color.Transparent,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                item.title,
                                color = Color.White,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.padding(horizontal = 13.dp, vertical = 12.dp)
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Text("إصدار Windows التأسيسي 1.0.0", color = Color(0xFFB9C7DA), fontSize = 11.sp)
                }

                Column(Modifier.fillMaxSize().padding(26.dp)) {
                    Text(selected.title, fontSize = 27.sp, fontWeight = FontWeight.Bold, color = Color(0xFF17243A))
                    Text(selected.subtitle, color = Color(0xFF68758A), fontSize = 14.sp)
                    Spacer(Modifier.height(22.dp))

                    when (selected) {
                        DesktopSection.HOME -> HomeDashboard(
                            connectionMessage = connectionMessage,
                            connectionOk = connectionOk,
                            onOpenSettings = { selected = DesktopSection.SETTINGS }
                        )
                        DesktopSection.SETTINGS -> ConnectionSettings(
                            endpoint = endpoint,
                            onEndpointChange = {
                                endpoint = it
                                preferences.put("endpoint", it)
                            },
                            channelId = channelId,
                            onChannelIdChange = {
                                channelId = it
                                preferences.put("channelId", it)
                            },
                            transportToken = transportToken,
                            onTokenChange = { transportToken = it },
                            connectionMessage = connectionMessage,
                            connectionOk = connectionOk,
                            checking = checking,
                            onTest = {
                                if (channelId.isBlank() || transportToken.isBlank()) {
                                    connectionOk = false
                                    connectionMessage = "أدخل معرّف القناة ورمز النقل أولاً"
                                } else {
                                    checking = true
                                    connectionMessage = "جارٍ اختبار الاتصال..."
                                    scope.launch {
                                        val result = withContext(Dispatchers.IO) {
                                            runCatching { pingMainPoint(endpoint, channelId, transportToken) }
                                        }
                                        checking = false
                                        connectionOk = result.isSuccess
                                        connectionMessage = result.fold(
                                            { "الاتصال بالنقطة الرئيسية ناجح ✓ — ${it}" },
                                            { "فشل الاتصال: ${it.message ?: "تعذر الوصول إلى الخادم"}" }
                                        )
                                    }
                                }
                            }
                        )
                        else -> FeatureNotReady(selected)
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeDashboard(
    connectionMessage: String,
    connectionOk: Boolean?,
    onOpenSettings: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            SummaryCard("المبيعات اليوم", "—", "تظهر بعد ربط قاعدة البيانات", Modifier.weight(1f))
            SummaryCard("فواتير اليوم", "—", "تظهر بعد ربط قاعدة البيانات", Modifier.weight(1f))
            SummaryCard("الأصناف المسجلة", "—", "تظهر بعد ربط قاعدة البيانات", Modifier.weight(1f))
        }
        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White)) {
            Column(Modifier.fillMaxWidth().padding(22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("حالة الاتصال", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text(
                    connectionMessage,
                    color = when (connectionOk) {
                        true -> Color(0xFF167447)
                        false -> Color(0xFFB42318)
                        null -> Color(0xFF68758A)
                    }
                )
                Button(onClick = onOpenSettings) { Text("إعداد الاتصال بالنظام الرئيسي") }
            }
        }
        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFFEAF1FA))) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("مرحلة التأسيس", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text(
                    "تم إنشاء تطبيق Windows مستقلاً عن Android. الوحدات المحاسبية والبيع والمخزون والمزامنة المشفرة الكاملة ستُنفذ وتُختبر على مراحل قبل اعتماد النسخة للاستخدام الفعلي.",
                    color = Color(0xFF3F5068)
                )
            }
        }
    }
}

@Composable
private fun SummaryCard(title: String, value: String, note: String, modifier: Modifier) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, color = Color(0xFF68758A), fontSize = 14.sp)
            Text(value, fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color(0xFF17243A))
            Text(note, fontSize = 11.sp, color = Color(0xFF8792A3))
        }
    }
}

@Composable
private fun ConnectionSettings(
    endpoint: String,
    onEndpointChange: (String) -> Unit,
    channelId: String,
    onChannelIdChange: (String) -> Unit,
    transportToken: String,
    onTokenChange: (String) -> Unit,
    connectionMessage: String,
    connectionOk: Boolean?,
    checking: Boolean,
    onTest: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("ربط Windows بالنقطة الرئيسية", fontWeight = FontWeight.Bold, fontSize = 19.sp)
            Text(
                "أدخل عنوان الاتصال وبيانات القناة الموجودة في إعدادات تطبيق Android الرئيسي. يجب أن يكون الكمبيوتر قادراً على الوصول إلى الجهاز عبر الشبكة.",
                color = Color(0xFF68758A)
            )
            OutlinedTextField(
                value = endpoint,
                onValueChange = onEndpointChange,
                label = { Text("عنوان الخادم") },
                placeholder = { Text("http://192.168.1.10:8765/") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = channelId,
                onValueChange = onChannelIdChange,
                label = { Text("معرّف القناة (channelId)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = transportToken,
                onValueChange = onTokenChange,
                label = { Text("رمز النقل السري (transportToken)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth()
            )
            Text("لا يُحفظ رمز النقل السري على القرص؛ يُمسح عند إغلاق التطبيق.", color = Color(0xFF68758A), fontSize = 12.sp)
            Button(onClick = onTest, enabled = !checking) {
                Text(if (checking) "جارٍ الاختبار..." else "اختبار الاتصال")
            }
            Text(
                connectionMessage,
                color = when (connectionOk) {
                    true -> Color(0xFF167447)
                    false -> Color(0xFFB42318)
                    null -> Color(0xFF68758A)
                }
            )
        }
    }
}

@Composable
private fun FeatureNotReady(section: DesktopSection) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(section.title, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                "هذه الوحدة ظاهرة ضمن هيكل Windows، لكن وظائفها لم تُربط بعد بقاعدة البيانات والمزامنة. لن يتم عرض بيانات تجريبية على أنها بيانات حقيقية.",
                color = Color(0xFF68758A)
            )
            Text("سيتم تنفيذ هذه الوحدة بعد تثبيت توافق البيانات والاتصال مع Android.", color = Color(0xFF315B91))
        }
    }
}

private fun pingMainPoint(endpoint: String, channelId: String, token: String): String {
    require(endpoint.startsWith("http://") || endpoint.startsWith("https://")) {
        "عنوان الخادم يجب أن يبدأ بـ http:// أو https://"
    }
    val connection = URL(endpoint).openConnection() as HttpURLConnection
    try {
        connection.requestMethod = "POST"
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        val request = Gson().toJson(
            mapOf("token" to token, "channelId" to channelId, "action" to "PING")
        )
        connection.outputStream.use { output ->
            output.write(request.toByteArray(StandardCharsets.UTF_8))
        }
        val status = connection.responseCode
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        val response = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
        require(status in 200..299) { "استجاب الخادم برمز HTTP $status" }
        val json = JsonParser.parseString(response).asJsonObject
        require(json.get("ok")?.asBoolean == true) {
            json.get("error")?.asString ?: "رفض الخادم طلب اختبار الاتصال"
        }
        return json.get("pointCode")?.asString ?: "P01"
    } finally {
        connection.disconnect()
    }
}
