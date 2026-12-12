package com.workbuddy.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.workbuddy.chat.ChatViewModel
import com.workbuddy.chat.data.ChatMessage
import com.workbuddy.chat.data.Conversation
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ChatScreen(vm: ChatViewModel, onOpenSettings: () -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val conversations by vm.conversations.collectAsStateWithLifecycle()
    val activeId by vm.activeId.collectAsStateWithLifecycle()
    val streaming by vm.streaming.collectAsStateWithLifecycle()
    val models by vm.models.collectAsStateWithLifecycle()

    val active = conversations.firstOrNull { it.id == activeId }
    val messages = active?.messages.orEmpty()

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var input by rememberSaveable { mutableStateOf("") }
    var modelMenu by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current

    LaunchedEffect(messages.size, messages.lastOrNull()?.content?.length) {
        if (messages.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(messages.lastIndex) }
        }
    }

    fun submit() {
        val text = input.trim()
        if (text.isEmpty() || streaming) return
        input = ""
        focus.clearFocus()
        vm.send(text)
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = MaterialTheme.colorScheme.surface,
                drawerShape = RoundedCornerShape(0.dp),
                modifier = Modifier.width(296.dp),
            ) {
                Ledger(
                    conversations = conversations,
                    activeId = activeId,
                    onSelect = { id ->
                        vm.selectConversation(id)
                        scope.launch { drawerState.close() }
                    },
                    onDelete = { vm.deleteConversation(it) },
                    onNew = {
                        vm.newConversation()
                        scope.launch { drawerState.close() }
                    },
                )
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .statusBarsPadding()
                .imePadding(),
        ) {
            Header(
                title = active?.title?.takeIf { it.isNotBlank() } ?: "新对话",
                model = settings.model,
                models = models,
                menuOpen = modelMenu,
                onMenuOpenChange = { modelMenu = it },
                onPickModel = { picked -> vm.saveSettings(settings.copy(model = picked)) },
                onOpenDrawer = { scope.launch { drawerState.open() } },
                onNew = { vm.newConversation() },
                onOpenSettings = onOpenSettings,
            )
            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outline)

            Box(Modifier.weight(1f)) {
                if (messages.isEmpty()) {
                    EmptyState()
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp,
                        ),
                    ) {
                        itemsIndexed(messages) { index, message ->
                            MessageBlock(
                                message = message,
                                streaming = streaming && index == messages.lastIndex,
                            )
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outline)
            Composer(
                value = input,
                onValueChange = { input = it },
                streaming = streaming,
                onSend = { submit() },
                onStop = { vm.stop() },
            )
        }
    }
}

@Composable
private fun Header(
    title: String,
    model: String,
    models: List<String>,
    menuOpen: Boolean,
    onMenuOpenChange: (Boolean) -> Unit,
    onPickModel: (String) -> Unit,
    onOpenDrawer: () -> Unit,
    onNew: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .padding(start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onOpenDrawer) {
            Icon(Icons.Outlined.Menu, contentDescription = "会话列表", tint = MaterialTheme.colorScheme.onBackground)
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = "workbuddy",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box {
            Column(
                modifier = Modifier
                    .clickable { onMenuOpenChange(true) }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.End,
            ) {
                Text(
                    text = "model",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = model.ifBlank { "未选择" },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (model.isBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { onMenuOpenChange(false) }) {
                if (models.isEmpty()) {
                    DropdownMenuItem(
                        text = { Text("去设置里拉取模型", style = MaterialTheme.typography.bodyMedium) },
                        onClick = { onMenuOpenChange(false) },
                    )
                } else {
                    models.forEach { item ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = item,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (item == model) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                )
                            },
                            onClick = {
                                onPickModel(item)
                                onMenuOpenChange(false)
                            },
                        )
                    }
                }
            }
        }
        IconButton(onClick = onNew) {
            Icon(Icons.Outlined.Add, contentDescription = "新对话", tint = MaterialTheme.colorScheme.onBackground)
        }
        IconButton(onClick = onOpenSettings) {
            Icon(Icons.Outlined.Settings, contentDescription = "设置", tint = MaterialTheme.colorScheme.onBackground)
        }
    }
}

@Composable
private fun MessageBlock(message: ChatMessage, streaming: Boolean) {
    val isUser = message.role == "user"
    val accent = MaterialTheme.colorScheme.primary
    val body = MaterialTheme.colorScheme.onBackground

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        Text(
            text = if (isUser) "you" else "assistant",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 4.dp),
        )

        if (!isUser && message.reasoning.isNotBlank()) {
            Text(
                text = message.reasoning.trim(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
            )
        }

        if (isUser) {
            Text(
                text = message.content,
                style = MaterialTheme.typography.bodyLarge,
                color = Ink.InkText,
                modifier = Modifier
                    .widthIn(max = 300.dp)
                    .background(Ink.Paper, RoundedCornerShape(2.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            )
        } else {
            Row(Modifier.fillMaxWidth()) {
                Box(
                    Modifier
                        .width(2.dp)
                        .heightIn(min = 18.dp)
                        .background(if (message.error) accent else accent.copy(alpha = 0.35f)),
                )
                Text(
                    text = when {
                        message.content.isNotEmpty() -> message.content + if (streaming) "  ▍" else ""
                        streaming -> "▍"
                        message.error -> "请求失败"
                        else -> ""
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (message.error) accent else body,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun Composer(
    value: String,
    onValueChange: (String) -> Unit,
    streaming: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(2.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (value.isEmpty()) {
                Text(
                    text = "说点什么",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                maxLines = 6,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSend() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.width(8.dp))

        Box(
            modifier = Modifier
                .size(44.dp)
                .background(
                    if (streaming) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.primary,
                    RoundedCornerShape(2.dp),
                )
                .clickable { if (streaming) onStop() else onSend() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (streaming) Icons.Outlined.Stop else Icons.Outlined.ArrowUpward,
                contentDescription = if (streaming) "停止" else "发送",
                tint = if (streaming) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun EmptyState() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "空白的纸",
            style = MaterialTheme.typography.displaySmall,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "输入内容后回车发送。模型与接口地址在右上角设置里改。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Ledger(
    conversations: List<Conversation>,
    activeId: String?,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
    onNew: () -> Unit,
) {
    val stamp = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "记录",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onNew) {
                Icon(Icons.Outlined.Add, contentDescription = "新对话", tint = MaterialTheme.colorScheme.primary)
            }
        }
        HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outline)

        if (conversations.isEmpty()) {
            Text(
                text = "还没有对话",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(conversations, key = { it.id }) { conversation ->
                    val selected = conversation.id == activeId
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(conversation.id) }
                            .background(
                                if (selected) MaterialTheme.colorScheme.background
                                else MaterialTheme.colorScheme.surface,
                            )
                            .padding(start = 0.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .width(2.dp)
                                .height(34.dp)
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.surface,
                                ),
                        )
                        Column(Modifier.weight(1f).padding(start = 14.dp)) {
                            Text(
                                text = conversation.title.ifBlank { "未命名" },
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${stamp.format(Date(conversation.updatedAt))} · ${conversation.messages.size} 条 · ${conversation.model.ifBlank { "—" }}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { onDelete(conversation.id) }) {
                            Icon(
                                Icons.Outlined.Close,
                                contentDescription = "删除",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                }
            }
        }
    }
}
