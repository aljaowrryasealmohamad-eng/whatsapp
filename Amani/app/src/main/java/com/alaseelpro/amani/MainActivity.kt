package com.alaseelpro.amani

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PointOfSale
import androidx.compose.material.icons.filled.Print
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.alaseelpro.amani.bot.BotActionTarget
import com.alaseelpro.amani.data.backup.DatabaseBackupManager
import com.alaseelpro.amani.data.local.PosDatabase
import com.alaseelpro.amani.sync.direct.MainPointSyncService
import com.alaseelpro.amani.sync.EncryptedSyncWorker
import com.alaseelpro.amani.ui.ErpBotSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val databaseReady = mutableStateOf(true)
    private val allFilesAccess = mutableStateOf(false)
    private val restoreNotice = mutableStateOf<String?>(null)
    private var restoreCheckRunning = false
    private var hasCheckedAutoRestore = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hasCheckedAutoRestore = savedInstanceState?.getBoolean(STATE_AUTO_RESTORE_CHECKED) ?: false
        if (!BuildConfig.IS_BRANCH_APP) {
            allFilesAccess.value = DatabaseBackupManager.hasAllFilesAccess()
            val localDb = getDatabasePath("arjwan_alkhair_pos.db")
            if (!localDb.isFile || localDb.length() == 0L) {
                if (allFilesAccess.value) {
                    if (!hasCheckedAutoRestore) {
                        hasCheckedAutoRestore = true
                        val restoreResult = runCatching {
                            runBlocking(Dispatchers.IO) {
                                DatabaseBackupManager.autoRestoreIfFreshInstall(applicationContext)
                            }
                        }
                        if (restoreResult.getOrDefault(false)) {
                            restoreNotice.value = "تم التعرّف على ملف قاعدة البيانات السابق واستعادة سجلاتك تلقائياً ✓"
                        } else if (restoreResult.isFailure) {
                            restoreNotice.value = "تعذرت الاستعادة التلقائية؛ لم يتم استبدال أي قاعدة بيانات موجودة."
                        }
                    }
                    databaseReady.value = true
                } else {
                    // Keep Room from creating a database until the first restore check can run.
                    databaseReady.value = false
                }
            }
        }
        if (intent.getBooleanExtra(EXTRA_RESTORE_NOTICE, false)) {
            restoreNotice.value = "تم التعرّف على ملف قاعدة البيانات السابق واستعادة سجلاتك تلقائياً ✓"
        }
        setContent {
            ArjwanAlkhairApp(
                databaseReady = databaseReady.value,
                hasAllFilesAccess = allFilesAccess.value,
                restoreNotice = restoreNotice.value,
                onRequestAllFilesAccess = { openAllFilesAccessSettings() }
            )
        }
    }

    override fun onResume() {
        super.onResume()
        if (BuildConfig.IS_BRANCH_APP) return
        val granted = DatabaseBackupManager.hasAllFilesAccess()
        allFilesAccess.value = granted
        if (granted && !databaseReady.value && !hasCheckedAutoRestore && !restoreCheckRunning) {
            hasCheckedAutoRestore = true
            restoreCheckRunning = true
            lifecycleScope.launch {
                val restoreResult = runCatching {
                    withContext(Dispatchers.IO) {
                        DatabaseBackupManager.autoRestoreIfFreshInstall(applicationContext)
                    }
                }
                if (restoreResult.getOrDefault(false)) {
                    restoreNotice.value = "تم التعرّف على ملف قاعدة البيانات السابق واستعادة سجلاتك تلقائياً ✓"
                } else if (restoreResult.isFailure) {
                    restoreNotice.value = "تعذرت الاستعادة التلقائية؛ لم يتم استبدال أي قاعدة بيانات موجودة."
                }
                databaseReady.value = true
                restoreCheckRunning = false
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_AUTO_RESTORE_CHECKED, hasCheckedAutoRestore && databaseReady.value)
        super.onSaveInstanceState(outState)
    }

    private fun openAllFilesAccessSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val appIntent = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:$packageName")
        )
        runCatching { startActivity(appIntent) }.onFailure {
            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }

    companion object {
        private const val EXTRA_RESTORE_NOTICE = "database_restore_notice"
        private const val STATE_AUTO_RESTORE_CHECKED = "auto_restore_checked_once"
    }
}

private data class TabItem(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)

@Composable
private fun ArjwanAlkhairApp(
    databaseReady: Boolean,
    hasAllFilesAccess: Boolean,
    restoreNotice: String?,
    onRequestAllFilesAccess: () -> Unit
) {
    MaterialTheme {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            if (!BuildConfig.IS_BRANCH_APP && !databaseReady) {
                Scaffold { padding ->
                    Column(
                        Modifier.fillMaxSize().padding(padding).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        BackupPermissionCard(onRequestAllFilesAccess)
                        Text(
                            "لضمان عدم إنشاء قاعدة جديدة قبل فحص ملفك السابق، أكمل تفعيل الإذن أولاً.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            } else {
                MainAppContent(
                    hasAllFilesAccess = hasAllFilesAccess,
                    restoreNotice = restoreNotice,
                    onRequestAllFilesAccess = onRequestAllFilesAccess
                )
            }
        }
    }
}

@Composable
private fun BackupPermissionCard(onRequestAllFilesAccess: () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("تفعيل الحفظ الدائم والتعرّف التلقائي على السجلات", style = MaterialTheme.typography.titleMedium)
            Text(
                "يسمح هذا الإذن بحفظ قاعدة البيانات في Documents/ArjwanAlkhair واستعادتها تلقائياً بعد إعادة تثبيت التطبيق.",
                style = MaterialTheme.typography.bodySmall
            )
            Button(onClick = onRequestAllFilesAccess, modifier = Modifier.fillMaxWidth()) {
                Text("تفعيل إذن الوصول إلى جميع الملفات")
            }
        }
    }
}

@Composable
private fun MainAppContent(
    hasAllFilesAccess: Boolean,
    restoreNotice: String?,
    onRequestAllFilesAccess: () -> Unit
) {
    val tabs = listOf(
        TabItem("البيع اليدوي", Icons.Default.PointOfSale),
        TabItem("العملاء", Icons.Default.People),
        TabItem("السجل المحلي", Icons.Default.History),
        TabItem("المخزون", Icons.Default.Inventory2),
        TabItem("الإعدادات", Icons.Default.Print)
    )
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var inventoryInitialSection by rememberSaveable { mutableIntStateOf(0) }
    var botOpen by rememberSaveable { mutableStateOf(false) }
    val vm: PosViewModel = viewModel()
    val settings by vm.settings.collectAsState()
    val pendingInvoiceSyncCount by vm.pendingInvoiceSyncCount.collectAsState()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(restoreNotice) {
        if (!restoreNotice.isNullOrBlank()) snackbarHostState.showSnackbar(restoreNotice)
    }

    LaunchedEffect(settings?.id, hasAllFilesAccess) {
        if (!BuildConfig.IS_BRANCH_APP && hasAllFilesAccess && settings != null) {
            withContext(Dispatchers.IO) {
                DatabaseBackupManager.autoSyncToFixedFile(context.applicationContext)
            }
        }
    }

    LaunchedEffect(BuildConfig.IS_BRANCH_APP, settings?.isMainPoint, settings?.directServerEnabled) {
        if (!BuildConfig.IS_BRANCH_APP && settings?.isMainPoint == true && settings?.directServerEnabled == true) {
            MainPointSyncService.start(context)
        }
    }

    val branchPaired = settings?.let {
        !it.isMainPoint &&
            it.pointCode.isNotBlank() &&
            it.channelId.isNotBlank() &&
            it.channelMasterKey.isNotBlank() &&
            it.transportEndpoint.isNotBlank() &&
            it.transportToken.isNotBlank()
    } == true

    val purchaseAllowed = !BuildConfig.IS_BRANCH_APP || settings?.canAccessPurchases == true
    val isMainPoint = !BuildConfig.IS_BRANCH_APP && settings?.isMainPoint == true

    if (BuildConfig.IS_BRANCH_APP && settings == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
    } else if (BuildConfig.IS_BRANCH_APP && !branchPaired) {
        Scaffold(
            topBar = {
                Surface(tonalElevation = 2.dp) {
                    Row(
                        Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("إعداد وربط الفرع", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        IconButton(onClick = { botOpen = true }) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = "المساعد الذكي", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) { BranchPairingScreen(vm) }
        }
    } else {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                Column {
                    Surface(tonalElevation = 2.dp) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (BuildConfig.IS_BRANCH_APP) {
                                Text("فرع ${settings?.pointCode.orEmpty()}", style = MaterialTheme.typography.titleLarge)
                                Spacer(Modifier.weight(1f))
                                Text(
                                    "فواتير معلقة: $pendingInvoiceSyncCount",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (pendingInvoiceSyncCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.width(8.dp))
                                Button(
                                    onClick = { EncryptedSyncWorker.enqueueImmediateSync(context) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) { Text("مزامنة الآن") }
                            } else {
                                Text(settings?.storeName?.takeIf { it.isNotBlank() } ?: "أرجوان الخير",
                                    style = MaterialTheme.typography.titleLarge)
                                Spacer(Modifier.weight(1f))
                                Text("نقاط البيع والفواتير", style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { botOpen = true }) {
                                Icon(Icons.Default.AutoAwesome, contentDescription = "المساعد الذكي", tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                    if (!BuildConfig.IS_BRANCH_APP && !hasAllFilesAccess) {
                        BackupPermissionCard(onRequestAllFilesAccess)
                    }
                }
            },
            bottomBar = {
                NavigationBar {
                    tabs.forEachIndexed { i, tab ->
                        NavigationBarItem(
                            selected = selectedTab == i,
                            onClick = { selectedTab = i },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) }
                        )
                    }
                }
            }
        ) { padding ->
            Surface(Modifier.fillMaxSize().padding(padding)) {
                when (selectedTab) {
                    0 -> ManualPosScreen(vm)
                    1 -> CustomerAccountsScreen(vm)
                    2 -> LocalInvoiceHistoryScreen(vm)
                    3 -> InventoryScreen(vm, inventoryInitialSection)
                    else -> PrinterSettingsScreen(vm)
                }
            }
        }
    }

    if (botOpen) {
        ErpBotSheet(
            viewModel = vm,
            canAccessPurchases = purchaseAllowed,
            isMainPoint = isMainPoint,
            onDismiss = { botOpen = false },
            onAction = { target ->
                when (target) {
                    BotActionTarget.OPEN_POS -> selectedTab = 0
                    BotActionTarget.OPEN_CUSTOMERS -> selectedTab = 1
                    BotActionTarget.OPEN_INVOICES -> selectedTab = 2
                    BotActionTarget.OPEN_INVENTORY -> {
                        inventoryInitialSection = 0
                        selectedTab = 3
                    }
                    BotActionTarget.OPEN_PURCHASES -> if (purchaseAllowed) {
                        inventoryInitialSection = 1
                        selectedTab = 3
                    }
                    BotActionTarget.OPEN_SETTINGS -> selectedTab = 4
                    BotActionTarget.NONE -> Unit
                }
                botOpen = false
            }
        )
    }
}
