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
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContent { ArjwanAlkhairApp() } }
}
private data class TabItem(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)
@Composable
private fun ArjwanAlkhairApp() {
    val tabs = listOf(TabItem("البيع اليدوي", Icons.Default.PointOfSale), TabItem("العملاء", Icons.Default.People),
        TabItem("السجل المحلي", Icons.Default.History), TabItem("المخزون", Icons.Default.Inventory2), TabItem("الإعدادات", Icons.Default.Print))
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val vm: PosViewModel = viewModel()
    val settings by vm.settings.collectAsState()
    val context = LocalContext.current
    LaunchedEffect(settings?.isMainPoint, settings?.directServerEnabled) {
        if (settings?.isMainPoint == true && settings?.directServerEnabled == true) MainPointSyncService.start(context)
    }
    MaterialTheme {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Scaffold(topBar = {
                Surface(tonalElevation = 2.dp) {
                    Row(Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(settings?.storeName?.takeIf { it.isNotBlank() } ?: "أرجوان الخير", style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.weight(1f))
                        Text("نقاط البيع والفواتير", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }, bottomBar = {
                NavigationBar {
                    tabs.forEachIndexed { i, tab ->
                        NavigationBarItem(selected = selectedTab == i, onClick = { selectedTab = i },
                            icon = { Icon(tab.icon, contentDescription = tab.label) }, label = { Text(tab.label) })
                    }
                }
            }) { padding ->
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