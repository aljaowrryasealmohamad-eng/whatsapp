package com.alaseelpro.amani

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PointOfSale
import androidx.compose.material.icons.filled.Print
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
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
        TabItem("الطابعة", Icons.Default.Print)
    )
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val posViewModel: PosViewModel = viewModel()
    MaterialTheme {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Scaffold(bottomBar = {
                NavigationBar {
                    tabs.forEachIndexed { index, tab ->
                        NavigationBarItem(
                            selected = selectedTab == index,
                            onClick = { selectedTab = index },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) }
                        )
                    }
                }
            }) { padding ->
                Surface(Modifier.fillMaxSize().padding(padding)) {
                    when (selectedTab) {
                        0 -> ManualPosScreen(posViewModel)
                        1 -> CustomerAccountsScreen(posViewModel)
                        2 -> Column(
                            Modifier.fillMaxSize().padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text("أرجوان الخير", style = MaterialTheme.typography.headlineMedium)
                            Text(tabs[selectedTab].label, style = MaterialTheme.typography.titleLarge)
                            Text(
                                if (selectedTab == 2) "الفواتير المحفوظة على الجهاز" else "إعدادات الطابعة الحرارية",
                                Modifier.padding(top = 12.dp)
                            )
                        }
                        3 -> PrinterSettingsScreen(posViewModel)
                    }
                }
            }
        }
    }
}
