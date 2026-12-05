package com.alaseelpro.amani.windows

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Divider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.nio.file.Path
import javax.swing.JFileChooser
import javax.swing.JOptionPane
import javax.swing.filechooser.FileNameExtensionFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class DesktopSection(val title: String, val subtitle: String) {
    HOME("الرئيسية", "ملخص حالة النظام"),
    POS("نقطة البيع", "المبيعات والفواتير"),
    CUSTOMERS("العملاء", "حسابات العملاء والتحصيل"),
    INVOICES("الفواتير", "سجل الفواتير والمرتجعات"),
    INVENTORY("المخزون", "الأصناف والكميات"),
    PURCHASES("المشتريات والموردون", "فواتير الشراء وحسابات الموردين"),
    REPORTS("التقارير", "التقارير المالية والتشغيلية"),
    SETTINGS("الإعدادات والربط", "القناة المشفرة وقاعدة البيانات")
}

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = RoleConfig.APP_NAME,
        state = rememberWindowState(width = 1440.dp, height = 900.dp)
    ) {
        DesktopRoot()
    }
}

@Composable
private fun DesktopRoot() {
    val databaseResult = remember { runCatching { WindowsPosDatabase.open() } }
    val database = databaseResult.getOrNull()
    if (database == null) {
        MaterialTheme(colorScheme = lightColorScheme()) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("تعذر فتح قاعدة البيانات المتوافقة", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text(databaseResult.exceptionOrNull()?.message ?: "خطأ غير معروف", color = Color(0xFFB42318))
                    Text(
                        "يجب بناء التطبيق من Workflow الذي يستخرج بصمة Room v16 مباشرة من كود Android. لم يتم إنشاء قاعدة بديلة غير متوافقة.",
                        color = Color(0xFF526078)
                    )
                }
            }
        }
    } else {
        val repository = remember(database) { WindowsPosRepository(database) }
        val scope = rememberCoroutineScope()
        val server = remember(repository) { WindowsDirectMainPointServer(repository, scope) }
        val branchSync = remember(repository) { WindowsBranchSyncService(repository, scope) }
        DisposableEffect(database, server, branchSync) {
            onDispose {
                server.stop()
                branchSync.stop()
                database.close()
            }
        }
        DesktopApp(repository, database, server, branchSync)
    }
}

@Composable
private fun DesktopApp(
    repository: WindowsPosRepository,
    database: WindowsPosDatabase,
    server: WindowsDirectMainPointServer,
    branchSync: WindowsBranchSyncService
) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        MaterialTheme(colorScheme = lightColorScheme()) {
            val scope = rememberCoroutineScope()
            val business = remember(database) { WindowsBusinessRepository(database) }
            var selected by remember { mutableStateOf(DesktopSection.HOME) }
            var showLocalBot by remember { mutableStateOf(false) }
            var status by remember { mutableStateOf("جاهز") }
            var serverRunning by remember { mutableStateOf(false) }
            var isPaired by remember {
                mutableStateOf(
                    !repository.isMainPoint() &&
                        repository.pointCode() != "P00" &&
                        repository.currentChannelId().isNotBlank()
                )
            }
            var permissionRevision by remember { mutableIntStateOf(0) }
            DisposableEffect(branchSync) {
                branchSync.onSnapshotApplied = {
                    scope.launch(Dispatchers.Main) { permissionRevision += 1 }
                }
                onDispose { branchSync.onSnapshotApplied = null }
            }
            LaunchedEffect(permissionRevision) {
                if (RoleConfig.IS_BRANCH_APP &&
                    selected == DesktopSection.PURCHASES &&
                    repository.settings()["canAccessPurchases"].asIntValue() != 1
                ) {
                    selected = DesktopSection.INVENTORY
                }
            }

            LaunchedEffect(Unit) {
                if (!RoleConfig.IS_BRANCH_APP &&
                    repository.currentChannelId().isNotBlank() &&
                    repository.settings()["directServerEnabled"].asIntValue() == 1
                ) {
                    runCatching { server.start() }
                        .onSuccess { status = it; serverRunning = true }
                        .onFailure { status = "تعذر تشغيل الخادم تلقائياً: ${it.message}" }
                }
            }

            LaunchedEffect(isPaired) {
                if (RoleConfig.IS_BRANCH_APP && isPaired) {
                    branchSync.start()
                    status = "بدأت المزامنة التلقائية كل 30 ثانية"
                }
            }

            Row(Modifier.fillMaxSize().background(Color(0xFFF4F6FA))) {
                Column(
                    modifier = Modifier.width(250.dp).fillMaxHeight()
                        .background(Color(0xFF17243A)).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(RoleConfig.APP_NAME, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (RoleConfig.IS_BRANCH_APP) "نسخة الفرع — Windows" else "النسخة الرئيسية — Windows",
                        color = Color(0xFFB9C7DA), fontSize = 12.sp
                    )
                    Spacer(Modifier.height(18.dp))
                    Divider(color = Color(0xFF34445D))
                    Spacer(Modifier.height(8.dp))
                    DesktopSection.entries.forEach { item ->
                        val visible = when (item) {
                            DesktopSection.PURCHASES -> false // unified inside InventoryAndPurchasesScreen
                            DesktopSection.REPORTS -> !RoleConfig.IS_BRANCH_APP
                            else -> true
                        }
                        if (visible) {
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
                    }
                    Spacer(Modifier.weight(1f))
                    Text("المنفذ: 8765", color = Color(0xFFB9C7DA), fontSize = 11.sp)
                    Text("إصدار Windows 1.0.0", color = Color(0xFFB9C7DA), fontSize = 11.sp)
                }

                Column(
                    Modifier.fillMaxSize().padding(26.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(selected.title, fontSize = 27.sp, fontWeight = FontWeight.Bold, color = Color(0xFF17243A))
                            Text(selected.subtitle, color = Color(0xFF68758A), fontSize = 14.sp)
                        }
                        Button(onClick = { showLocalBot = true }) { Text("المساعد المحلي") }
                    }
                    if (showLocalBot) LocalErpBotDialog(business) { showLocalBot = false }
                    when (selected) {
                        DesktopSection.HOME -> HomeDashboard(
                            repository = repository,
                            status = status,
                            serverRunning = serverRunning,
                            onSettings = { selected = DesktopSection.SETTINGS },
                            onStartServer = {
                                runCatching { server.start() }
                                    .onSuccess { status = it; serverRunning = true }
                                    .onFailure { status = "تعذر تشغيل الخادم: ${it.message}" }
                            },
                            onSync = {
                                status = "جارٍ تنفيذ المزامنة..."
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) { runCatching { branchSync.syncOnce() } }
                                    status = result.fold(
                                        { "اكتملت المزامنة بنجاح" },
                                        { "فشلت المزامنة: ${it.message}" }
                                    )
                                }
                            },
                            isPaired = isPaired
                        )
                        DesktopSection.POS -> ManualPosScreen(business) { status = it }
                        DesktopSection.CUSTOMERS -> CustomersScreen(business) { status = it }
                        DesktopSection.INVOICES -> InvoicesScreen(business) { status = it }
                        DesktopSection.INVENTORY -> InventoryAndPurchasesScreen(business) { status = it }
                        DesktopSection.REPORTS -> AccountingScreen(business) { status = it }
                        DesktopSection.SETTINGS -> SettingsScreen(
                            repository = repository,
                            business = business,
                            database = database,
                            server = server,
                            serverRunning = serverRunning,
                            onServerRunning = { serverRunning = it },
                            isPaired = isPaired,
                            onPaired = {
                                isPaired = true
                                status = "تم حفظ الإقران — بدأت المزامنة التلقائية"
                            },
                            onStatus = { status = it }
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
    repository: WindowsPosRepository,
    status: String,
    serverRunning: Boolean,
    onSettings: () -> Unit,
    onStartServer: () -> Unit,
    onSync: () -> Unit,
    isPaired: Boolean
) {
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            SummaryCard("النقطة الحالية", repository.pointCode(), "رمز نقطة البيع", Modifier.weight(1f))
            SummaryCard("حالة القناة", if (repository.currentChannelId().isBlank()) "غير مهيأة" else "مهيأة", "AES-256-GCM", Modifier.weight(1f))
            SummaryCard("حالة الاتصال", if (serverRunning) "الخادم نشط" else if (isPaired) "فرع متصل" else "غير متصل", "منفذ 8765", Modifier.weight(1f))
        }
        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White)) {
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("حالة المزامنة", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text(status, color = Color(0xFF315B91))
                if (RoleConfig.IS_BRANCH_APP) {
                    Button(onClick = onSync, enabled = isPaired) { Text("مزامنة الآن") }
                    Text("بعد الإقران، تتم المزامنة تلقائياً كل 30 ثانية.", color = Color(0xFF68758A))
                } else {
                    Button(onClick = onStartServer, enabled = !serverRunning && repository.currentChannelId().isNotBlank()) {
                        Text(if (serverRunning) "الخادم نشط" else "تشغيل خادم القناة على 0.0.0.0:8765")
                    }
                    Text("أنشئ القناة وأصدر رمز إقران للفروع من الإعدادات.", color = Color(0xFF68758A))
                }
                Button(onClick = onSettings) { Text("إعدادات القناة وقاعدة البيانات") }
            }
        }
        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFFEAF1FA))) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("قاعدة البيانات المحلية", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text(
                    repository.settings()["pointCode"].toString() + " — " +
                        (if (RoleConfig.IS_BRANCH_APP) "arjwan_branch.db" else "arjwan_master.db"),
                    color = Color(0xFF3F5068)
                )
                Text("المسار: Documents/ArjwanAlkhair/", color = Color(0xFF3F5068))
                Text("استيراد وتصدير ملف SQLite المتوافق مع Room v16 متاحان في الإعدادات.", color = Color(0xFF3F5068))
            }
        }
    }
}

@Composable
private fun SummaryCard(title: String, value: String, note: String, modifier: Modifier) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, color = Color(0xFF68758A), fontSize = 14.sp)
            Text(value, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color(0xFF17243A))
            Text(note, fontSize = 11.sp, color = Color(0xFF8792A3))
        }
    }
}

@Composable
private fun SettingsScreen(
    repository: WindowsPosRepository,
    business: WindowsBusinessRepository,
    database: WindowsPosDatabase,
    server: WindowsDirectMainPointServer,
    serverRunning: Boolean,
    onServerRunning: (Boolean) -> Unit,
    isPaired: Boolean,
    onPaired: () -> Unit,
    onStatus: (String) -> Unit
) {
    val settingsScope = rememberCoroutineScope()
    val branches = remember { mutableStateListOf<Map<String, Any?>>() }
    fun refreshBranches() {
        branches.clear()
        if (!RoleConfig.IS_BRANCH_APP) branches.addAll(repository.branches())
    }
    LaunchedEffect(repository.currentChannelId()) {
        refreshBranches()
    }
    var endpoint by remember {
        mutableStateOf(repository.transportEndpoint().ifBlank { defaultLanEndpoint() })
    }
    var channelId by remember { mutableStateOf(repository.currentChannelId()) }
    var pairingCode by remember { mutableStateOf("") }
    var branchName by remember { mutableStateOf("فرع جديد") }
    var branchCode by remember { mutableStateOf(repository.nextBranchCode()) }
    var allowPurchases by remember { mutableStateOf(false) }
    var pastedCode by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var localMessage by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        IdentityTaxSettingsCard(business) { localMessage = it }
        WindowsPrinterSettingsCard(business) { localMessage = it }
        if (!RoleConfig.IS_BRANCH_APP) {
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("إعداد القناة الرئيسية", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text("تستخدم القناة نفسها مفتاح AES-256-GCM وبيانات POSLINK:// الموجودة في Android.", color = Color(0xFF68758A))
                    OutlinedTextField(
                        value = endpoint,
                        onValueChange = { endpoint = it },
                        label = { Text("عنوان الكمبيوتر على الشبكة — المنفذ 8765") },
                        placeholder = { Text("http://192.168.1.20:8765/") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (channelId.isBlank()) {
                        Button(onClick = {
                            runCatching {
                                require(endpoint.startsWith("http://") || endpoint.startsWith("https://"))
                                repository.configureMainChannel(endpoint)
                                channelId = repository.currentChannelId()
                                runCatching { server.start() }
                                    .onSuccess { onServerRunning(true); localMessage = "تم إنشاء القناة وتشغيل الخادم — $it" }
                                    .onFailure { localMessage = "تم إنشاء القناة، لكن تعذر تشغيل الخادم: ${it.message}" }
                            }.onFailure { localMessage = "تعذر إنشاء القناة: ${it.message}" }
                        }) { Text("إنشاء قناة رئيسية جديدة") }
                    } else {
                        Text("معرّف القناة: $channelId", fontWeight = FontWeight.SemiBold)
                        Button(onClick = {
                            runCatching {
                                repository.setMainEndpoint(endpoint)
                                localMessage = "تم حفظ عنوان الاتصال للفروع"
                            }.onFailure { localMessage = "تعذر حفظ العنوان: ${it.message}" }
                        }) { Text("حفظ عنوان الاتصال") }
                    }
                    Button(
                        onClick = {
                            runCatching { server.start() }
                                .onSuccess { onServerRunning(true); localMessage = it }
                                .onFailure { localMessage = "تعذر تشغيل الخادم: ${it.message}" }
                        },
                        enabled = !serverRunning && channelId.isNotBlank()
                    ) { Text(if (serverRunning) "الخادم يعمل على المنفذ 8765" else "تشغيل خادم Windows الرئيسي") }
                    if (serverRunning) {
                        Text("الاستماع على 0.0.0.0:8765 — اسمح للتطبيق عبر جدار حماية Windows.", color = Color(0xFF167447))
                    }
                }
            }

            Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("إصدار رمز إقران للفرع", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    OutlinedTextField(value = branchCode, onValueChange = { branchCode = it }, label = { Text("رمز الفرع") }, singleLine = true)
                    OutlinedTextField(value = branchName, onValueChange = { branchName = it }, label = { Text("اسم الفرع") }, singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = allowPurchases, onCheckedChange = { allowPurchases = it })
                        Text("السماح للمشتريات والموردين لهذا الفرع")
                    }
                    Button(onClick = {
                        runCatching {
                            repository.setMainEndpoint(endpoint)
                            pairingCode = repository.createPairingCode(branchCode.trim(), branchName.trim(), allowPurchases)
                            refreshBranches()
                            branchCode = repository.nextBranchCode()
                            localMessage = "تم إنشاء رمز الإقران وتسجيل الفرع"
                        }.onFailure { localMessage = "تعذر إنشاء رمز الإقران: ${it.message}" }
                    }, enabled = channelId.isNotBlank() && branchName.isNotBlank() && !busy) {
                        Text("إنشاء QR وكود POSLINK://")
                    }
                    if (pairingCode.isNotBlank()) {
                        QrCodeCanvas(pairingCode, Modifier.size(230.dp).align(Alignment.CenterHorizontally))
                        Text("امسح رمز QR من تطبيق Android الفرعي أو الصق الكود في Windows الفرعي.", color = Color(0xFF68758A))
                        OutlinedTextField(
                            value = pairingCode,
                            onValueChange = {},
                            readOnly = true,
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 3
                        )
                        Button(onClick = {
                            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(pairingCode), null)
                            localMessage = "تم نسخ كود الإقران"
                        }) { Text("نسخ كود الإقران") }
                    }
                }
            }

            Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("إدارة صلاحيات الفروع", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    if (branches.isEmpty()) {
                        Text("لا توجد فروع مسجلة حتى الآن.", color = Color(0xFF68758A))
                    } else {
                        branches.forEach { branch ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("${branch["pointCode"]} — ${branch["branchName"]}", fontWeight = FontWeight.SemiBold)
                                    Text("صلاحية المشتريات والموردين", color = Color(0xFF68758A), fontSize = 12.sp)
                                }
                                Checkbox(
                                    checked = branch["allowPurchases"].asIntValue() == 1,
                                    onCheckedChange = { allowed ->
                                        runCatching {
                                            repository.setBranchPurchasesPermission(branch["pointCode"].toString(), allowed)
                                            refreshBranches()
                                            localMessage = "تم تحديث صلاحية الفرع ${branch["pointCode"]}"
                                        }.onFailure { localMessage = "تعذر تحديث الصلاحية: ${it.message}" }
                                    }
                                )
                            }
                            Divider(color = Color(0xFFE5E9F0))
                        }
                    }
                }
            }
        } else {
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("إقران Windows الفرعي", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text("الصق كود POSLINK:// الذي أصدره الكمبيوتر أو الجوال الرئيسي.", color = Color(0xFF68758A))
                    OutlinedTextField(
                        value = pastedCode,
                        onValueChange = { pastedCode = it },
                        label = { Text("كود الإقران POSLINK://") },
                        minLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(onClick = {
                        runCatching {
                            val config = PairingCode.parse(pastedCode.trim())
                                ?: error("كود الإقران غير صالح")
                            repository.applyPairingConfig(config)
                            onPaired()
                            localMessage = "تم إقران هذا الكمبيوتر بالفرع ${config.assignedPointCode}"
                        }.onFailure { localMessage = "تعذر الإقران: ${it.message}" }
                    }, enabled = !isPaired && pastedCode.startsWith("POSLINK://")) {
                        Text("حفظ الإقران والبدء بالمزامنة")
                    }
                    if (isPaired) {
                        Text("النقطة: ${repository.pointCode()} — القناة: ${repository.currentChannelId()}", color = Color(0xFF167447))
                        Text("المزامنة التلقائية كل 30 ثانية.", color = Color(0xFF68758A))
                        Button(onClick = {
                            busy = true
                            settingsScope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    runCatching {
                                        HttpRelayTransport(
                                            repository.transportEndpoint(),
                                            repository.currentTransportToken(),
                                            repository.currentChannelId()
                                        ).testConnection()
                                    }
                                }
                                busy = false
                                localMessage = result.fold(
                                    { "PING ناجح — النقطة الرئيسية $it" },
                                    { "فشل PING: ${it.message}" }
                                )
                            }
                        }, enabled = !busy) {
                            Text(if (busy) "جارٍ اختبار PING..." else "اختبار PING مع الرئيسي")
                        }
                    }
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("نسخ قاعدة البيانات واستعادتها", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text(
                    "يتم تصدير ملف SQLite مع بصمة Room v16. يجب أن يكون ملف الاستعادة من نفس دور التطبيق (رئيسي إلى رئيسي أو فرع إلى فرع).",
                    color = Color(0xFF68758A)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = {
                        chooseSaveDatabaseFile()?.let { target ->
                            runCatching { database.exportTo(target.toPath()) }
                                .onSuccess { localMessage = "تم تصدير قاعدة البيانات: ${target.absolutePath}" }
                                .onFailure { localMessage = "فشل التصدير: ${it.message}" }
                        }
                    }) { Text("تصدير ملف DB") }
                    Button(onClick = {
                        chooseOpenDatabaseFile()?.let { source ->
                            val confirmed = JOptionPane.showConfirmDialog(
                                null, "سيتم استبدال قاعدة البيانات المحلية الحالية. هل تريد المتابعة؟",
                                "تأكيد استعادة قاعدة البيانات", JOptionPane.YES_NO_OPTION
                            ) == JOptionPane.YES_OPTION
                            if (confirmed) {
                                runCatching { database.importFrom(source.toPath()) }
                                    .onSuccess { localMessage = "تمت استعادة قاعدة البيانات بنجاح" }
                                    .onFailure { localMessage = "فشلت الاستعادة: ${it.message}" }
                            }
                        }
                    }) { Text("استعادة ملف DB") }
                }
            }
        }
        if (localMessage.isNotBlank()) Text(localMessage, color = Color(0xFF315B91))
    }
}

@Composable
private fun QrCodeCanvas(value: String, modifier: Modifier = Modifier) {
    val matrix = remember(value) {
        QRCodeWriter().encode(
            value, BarcodeFormat.QR_CODE, 320, 320,
            mapOf(EncodeHintType.MARGIN to 1)
        )
    }
    Canvas(modifier.background(Color.White).padding(8.dp)) {
        val cellWidth = size.width / matrix.width
        val cellHeight = size.height / matrix.height
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                if (matrix[x, y]) {
                    drawRect(
                        color = Color.Black,
                        topLeft = Offset(x * cellWidth, y * cellHeight),
                        size = Size(cellWidth, cellHeight)
                    )
                }
            }
        }
    }
}

@Composable
private fun FeatureNotReady(section: DesktopSection) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(section.title, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                "هذه الوحدة ستُربط بوظائف Android وقاعدة البيانات المتوافقة في المرحلة التالية. لا يتم عرض بيانات تجريبية على أنها بيانات حقيقية.",
                color = Color(0xFF68758A)
            )
        }
    }
}

private fun defaultLanEndpoint(): String {
    val candidates = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress }
            .filter { ip ->
                val p = ip.split(".").mapNotNull(String::toIntOrNull)
                p.size == 4 && (
                    p[0] == 192 && p[1] == 168 ||
                    p[0] == 10 ||
                    p[0] == 172 && p[1] in 16..31
                )
            }
    }.getOrDefault(emptyList())
    return "http://${candidates.firstOrNull() ?: "127.0.0.1"}:8765/"
}

private fun chooseSaveDatabaseFile(): File? {
    val chooser = JFileChooser().apply {
        dialogTitle = "تصدير قاعدة بيانات أرجوان الخير"
        selectedFile = File(if (RoleConfig.IS_BRANCH_APP) "arjwan_branch.db" else "arjwan_master.db")
        fileFilter = FileNameExtensionFilter("SQLite database (*.db)", "db")
    }
    return if (chooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
}

private fun chooseOpenDatabaseFile(): File? {
    val chooser = JFileChooser().apply {
        dialogTitle = "استعادة قاعدة بيانات أرجوان الخير"
        fileFilter = FileNameExtensionFilter("SQLite database (*.db)", "db")
    }
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
}

private fun Any?.asIntValue(): Int = (this as? Number)?.toInt() ?: this?.toString()?.toIntOrNull() ?: 0
