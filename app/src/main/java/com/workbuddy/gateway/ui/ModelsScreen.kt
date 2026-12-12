package com.workbuddy.gateway.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.workbuddy.gateway.Gw
import com.workbuddy.gateway.data.ModelCatalog
import com.workbuddy.gateway.data.ModelTier

@Composable
fun ModelsScreen() {
    val saved by Gw.settings.settings.collectAsStateWithLifecycle()
    val free = ModelCatalog.freeModels()
    val creative = ModelCatalog.creativeModels()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item {
            Column(Modifier.padding(bottom = 8.dp)) {
                Text("模型", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "当前默认：${saved.defaultModel}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            GroupHeader(
                title = "免费模型",
                tag = ModelTier.FREE.label,
                hint = "不扣积分，走各家轻量档",
            )
        }
        items(free) { model -> ModelRow(model, ModelTier.FREE, saved.defaultModel) }
        item {
            GroupHeader(
                title = "积分模型",
                tag = ModelTier.CREATIVE.label,
                hint = "按上游积分计费",
            )
        }
        items(creative) { model -> ModelRow(model, ModelTier.CREATIVE, saved.defaultModel) }
    }
}

@Composable
private fun GroupHeader(title: String, tag: String, hint: String) {
    Column(Modifier.padding(top = 14.dp, bottom = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.width(6.dp))
            Text(
                text = tag,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Text(
            text = hint,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ModelRow(model: String, tier: ModelTier, current: String) {
    val selected = current == model
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { Gw.settings.save(Gw.settings.current().copy(defaultModel = model)) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = tier.label + " · " + model,
                style = MaterialTheme.typography.bodyMedium,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            val ctx = ModelCatalog.contextLength(model)
            if (ctx != null) {
                Text(
                    text = "上下文 $ctx",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (selected) {
            Text(
                text = "默认",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
    Spacer(Modifier.height(1.dp))
}
