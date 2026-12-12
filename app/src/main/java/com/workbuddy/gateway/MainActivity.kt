package com.workbuddy.gateway

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.workbuddy.gateway.service.GwService
import com.workbuddy.gateway.ui.AccountsScreen
import com.workbuddy.gateway.ui.DashboardScreen
import com.workbuddy.gateway.ui.LogsScreen
import com.workbuddy.gateway.ui.SettingsScreen
import com.workbuddy.gateway.ui.ThinDivider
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
            WorkBuddyTheme { Shell() }
        }
    }
}

private val TABS = listOf("总览", "账号", "日志", "设置")

@Composable
private fun Shell() {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val context = LocalContext.current

    fun toggleGateway(start: Boolean) {
        val action = if (start) GwService.ACTION_START else GwService.ACTION_STOP
        val intent = Intent(context, GwService::class.java).setAction(action)
        context.startForegroundService(intent)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        Box(Modifier.weight(1f)) {
            when (tab) {
                0 -> DashboardScreen(onToggleGateway = { start -> toggleGateway(start) })
                1 -> AccountsScreen()
                2 -> LogsScreen()
                else -> SettingsScreen()
            }
        }
        ThinDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(52.dp),
        ) {
            TABS.forEachIndexed { index, label ->
                val picked = index == tab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clickable { tab = index },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
            }
        }
    }
}
