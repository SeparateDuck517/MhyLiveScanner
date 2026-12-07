package com.separ.mhyscanner

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.separ.mhyscanner.model.LivePlatform
import com.separ.mhyscanner.ui.AccountsScreen
import com.separ.mhyscanner.ui.HomeMonitorScreen
import com.separ.mhyscanner.ui.MhyScannerTheme
import com.separ.mhyscanner.ui.SettingsScreen

class MainActivity : ComponentActivity() {
    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* ignore result; foreground service still works */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        val app = application as MhyScannerApp
        setContent {
            MhyScannerTheme {
                MhyScannerRoot(app)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MhyScannerRoot(app: MhyScannerApp) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val initialSettings = app.accountStore.settings.value
    var selectedPlatform by rememberSaveable { mutableStateOf(initialSettings.lastPlatform) }
    var roomInput by rememberSaveable { mutableStateOf(initialSettings.lastRoomId) }
    val titles = listOf("MHY 直播抢码", "官服账号管理", "性能与平台设置")

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(titles[selectedTab]) })
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.LiveTv, contentDescription = "抢码") },
                    label = { Text("直播抢码") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.ManageAccounts, contentDescription = "账号") },
                    label = { Text("账号") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = "设置") },
                    label = { Text("设置") }
                )
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (selectedTab) {
                0 -> HomeMonitorScreen(
                    accountStore = app.accountStore,
                    controller = app.scannerController,
                    selectedPlatform = selectedPlatform,
                    onPlatformChange = { selectedPlatform = it },
                    roomInput = roomInput,
                    onRoomInputChange = { roomInput = it },
                    onGoToAccounts = { selectedTab = 1 }
                )
                1 -> AccountsScreen(
                    accountStore = app.accountStore,
                    mhyApi = app.mhyApiClient
                )
                2 -> SettingsScreen(accountStore = app.accountStore)
            }
        }
    }
}
