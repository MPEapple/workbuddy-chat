package com.workbuddy.gateway.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.workbuddy.gateway.data.LogLevel
import com.workbuddy.gateway.data.LogStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LogsScreen() {
    val logs by LogStore.logs.collectAsStateWithLifecycle()
    val stamp = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    var filter by remember { mutableStateOf<LogLevel?>(null) }

    val shown = remember(logs, filter) {
        logs.asReversed().filter { filter == null || it.level == filter }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = filter == null,
                    onClick = { filter = null },
                    label = { Text("全部") },
                )
                FilterChip(
                    selected = filter == LogLevel.INFO,
                    onClick = { filter = LogLevel.INFO },
                    label = { Text("信息") },
                )
                FilterChip(
                    selected = filter == LogLevel.WARN,
                    onClick = { filter = LogLevel.WARN },
                    label = { Text("警告") },
                )
                FilterChip(
                    selected = filter == LogLevel.ERROR,
                    onClick = { filter = LogLevel.ERROR },
                    label = { Text("错误") },
                )
            }
            TextButton(onClick = { LogStore.clear() }) { Text("清空") }
        }

        if (shown.isEmpty()) {
            Text(
                text = "暂无日志。启动网关后，这里会记录请求、换号与风控事件，最多保留 300 条。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            ) {
                items(shown) { entry ->
                    val color = when (entry.level) {
                        LogLevel.INFO -> MaterialTheme.colorScheme.onSurface
                        LogLevel.WARN -> MaterialTheme.colorScheme.tertiary
                        LogLevel.ERROR -> MaterialTheme.colorScheme.error
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp),
                    ) {
                        Text(
                            text = stamp.format(Date(entry.at)),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = entry.text,
                            style = MaterialTheme.typography.bodySmall,
                            color = color,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}
