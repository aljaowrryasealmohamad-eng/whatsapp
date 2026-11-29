package com.alaseelpro.amani

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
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
import com.alaseelpro.amani.sync.direct.MainPointSyncService
import com.alaseelpro.amani.sync.EncryptedSyncWorker
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ArjwanAlkhairApp() }
    }
}

private data class TabItem(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)

@Composable
private fun ArjwanAlkhairApp() {
    val tabs = listOf(
        TabItem("البيع اليدوي", Icons.Default.PointOfSale),
        TabItem("العملاء", Icons.Default.People),
        TabItem("السجل المحلي", Icons.Default.History),
        TabItem("المخزون", Icons.Default.Inventory2),
        TabItem("الإعدادات", Icons.Default.Print)
    )
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val vm: PosViewModel = viewModel()
    val settings by vm.settings.collectAsState()
    val pendingSyncCount by vm.pendingSyncCount.collectAsState()
    val pendingInvoiceSyncCount by vm.pendingInvoiceSyncCount.collectAsState()
    val context = LocalContext.current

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

    MaterialTheme {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            if (BuildConfig.IS_BRANCH_APP && settings == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (BuildConfig.IS_BRANCH_APP && !branchPaired) {
                BranchPairingScreen(vm)
            } else {
                Scaffold(
                    topBar = {
                        Surface(tonalElevation = 2.dp) {
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (BuildConfig.IS_BRANCH_APP) {
                                    Text("فرع ${settings?.pointCode.orEmpty()}", style = MaterialTheme.typography.titleLarge)
                                    Spacer(Modifier.weight(1f))
                                    Text("فواتير معلقة: $pendingInvoiceSyncCount", style = MaterialTheme.typography.labelMedium,
                                        color = if (pendingInvoiceSyncCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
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
                            3 -> InventoryScreen(vm)
                            else -> PrinterSettingsScreen(vm)
                        }
                    }
                }
            }
        }
    }
}
