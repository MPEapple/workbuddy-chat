package com.workbuddy.gateway

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import com.workbuddy.gateway.service.GwService
import com.workbuddy.gateway.ui.AccountsScreen
import com.workbuddy.gateway.ui.DashboardScreen
import com.workbuddy.gateway.ui.LogsScreen
import com.workbuddy.gateway.ui.ModelsScreen
import com.workbuddy.gateway.ui.SettingsScreen
import com.workbuddy.gateway.ui.WorkBuddyTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7001)
        }
        setContent {
            WorkBuddyTheme { AppScaffold() }
        }
    }
}

private data class TabItem(val title: String, val icon: ImageVector)

private val TABS = listOf(
    TabItem("总览", Icons.Filled.Home),
    TabItem("账号", Icons.Filled.Person),
    TabItem("模型", Icons.Filled.Build),
    TabItem("日志", Icons.Filled.List),
    TabItem("设置", Icons.Filled.Settings),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppScaffold() {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val context = LocalContext.current

    fun toggleGateway(start: Boolean) {
        val action = if (start) GwService.ACTION_START else GwService.ACTION_STOP
        context.startForegroundService(Intent(context, GwService::class.java).setAction(action))
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (tab == 0) "W2API" else TABS[tab].title,
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                TABS.forEachIndexed { index, item ->
                    NavigationBarItem(
                        selected = index == tab,
                        onClick = { tab = index },
                        icon = { Icon(item.icon, contentDescription = item.title) },
                        label = { Text(item.title) },
                    )
                }
            }
        },
    ) { inner ->
        Box(Modifier.padding(inner)) {
            when (tab) {
                0 -> DashboardScreen(onToggleGateway = { start -> toggleGateway(start) })
                1 -> AccountsScreen()
                2 -> ModelsScreen()
                3 -> LogsScreen()
                else -> SettingsScreen()
            }
        }
    }
}
