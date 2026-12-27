package dev.huecoder.md3agent.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.huecoder.md3agent.data.settings.ApiFormat
import dev.huecoder.md3agent.data.settings.McpServer
import dev.huecoder.md3agent.data.settings.ModelSelection
import dev.huecoder.md3agent.data.settings.NetworkSettings
import dev.huecoder.md3agent.data.settings.ProviderProfile
import dev.huecoder.md3agent.llm.models.ModelInfo
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.UUID

@Composable
fun DesktopApp(controller: DesktopAgentController) {
    val state by controller.state.collectAsState()
    val isStreaming by controller.isStreaming.collectAsState()
    val isCompacting by controller.isCompacting.collectAsState()
    val errorMessage by controller.errorMessage.collectAsState()
    val pendingApproval by controller.pendingApproval.collectAsState()
    val modelsByProvider by controller.modelsByProvider.collectAsState()
    val loadingModels by controller.loadingModels.collectAsState()
    val mcpTools by controller.mcpTools.collectAsState()
    val mcpStatuses by controller.mcpStatuses.collectAsState()

    var showSettings by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf("") }
    var pendingAttachments by remember { mutableStateOf<List<DesktopAttachment>>(emptyList()) }

    MaterialTheme(colorScheme = if (state.darkTheme) darkColorScheme() else lightColorScheme()) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Row(modifier = Modifier.fillMaxSize()) {
                Sidebar(
                    chats = state.chats.filter {
                        searchQuery.isBlank() || it.title.contains(searchQuery, ignoreCase = true)
                    },
                    activeChatId = state.activeChatId,
                    searchQuery = searchQuery,
                    onSearchChange = { searchQuery = it },
                    onNewChat = controller::createChat,
                    onSelectChat = controller::selectChat,
                    onDeleteChat = controller::deleteChat,
                    onOpenSettings = { showSettings = true },
                )

                HorizontalDivider(modifier = Modifier.fillMaxHeight().width(1.dp))

                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    val activeChat = state.chats.firstOrNull { it.id == state.activeChatId }
                    TopHeader(
                        state = state,
                        mcpToolCount = mcpTools.size,
                        canCompact = (activeChat?.messages?.size ?: 0) >= 6 && !isStreaming && !isCompacting,
                        isCompacting = isCompacting,
                        onOpenSettings = { showSettings = true },
                        onCompact = controller::compactActiveChat,
                        onToggleTools = { controller.updateToolsEnabled(!state.toolsEnabled) },
                    )

                    if (errorMessage != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = errorMessage.orEmpty(),
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = controller::clearError, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Default.Close, contentDescription = "Закрыть", modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }

                    ChatTimeline(
                        messages = activeChat?.messages.orEmpty(),
                        summary = activeChat?.summary.orEmpty(),
                        isStreaming = isStreaming,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )

                    ComposerBar(
                        draft = draft,
                        attachments = pendingAttachments,
                        isStreaming = isStreaming,
                        onDraftChange = { draft = it },
                        onPickFiles = {
                            val dialog = FileDialog(null as Frame?, "Прикрепить файлы или изображения", FileDialog.LOAD).apply {
                                isMultipleMode = true
                                isVisible = true
                            }
                            val picked = dialog.files.orEmpty().map(DesktopAttachment::fromFile)
                            if (picked.isNotEmpty()) {
                                pendingAttachments = pendingAttachments + picked
                            }
                        },
                        onRemoveAttachment = { id ->
                            pendingAttachments = pendingAttachments.filterNot { it.id == id }
                        },
                        onSend = {
                            val text = draft
                            val attached = pendingAttachments
                            draft = ""
                            pendingAttachments = emptyList()
                            controller.sendMessage(text, attached)
                        },
                        onStop = controller::stopStreaming,
                    )
                }
            }
        }

        pendingApproval?.let { approval ->
            AlertDialog(
                onDismissRequest = { controller.resolveApproval(false) },
                title = { Text("Разрешить инструмент: ${approval.call.name}?") },
                text = {
                    SelectionContainer {
                        Text(
                            text = approval.call.arguments,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                },
                confirmButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { controller.resolveApproval(true, alwaysAllow = true) }) {
                            Text("Всегда разрешать")
                        }
                        Button(onClick = { controller.resolveApproval(true) }) {
                            Text("Разрешить")
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { controller.resolveApproval(false) }) {
                        Text("Отклонить")
                    }
                },
            )
        }

        if (showSettings) {
            SettingsDialog(
                state = state,
                configPath = controller.configPath(),
                secretBackendLabel = controller.secretBackendLabel(),
                modelsByProvider = modelsByProvider,
                loadingModels = loadingModels,
                mcpStatuses = mcpStatuses,
                onDismiss = { showSettings = false },
                onUpsertProvider = controller::upsertProvider,
                onDeleteProvider = controller::deleteProvider,
                onRefreshModels = controller::refreshModels,
                onSelectModel = controller::selectModel,
                onSelectUtilityModel = controller::selectUtilityModel,
                onUpsertMcp = controller::upsertMcpServer,
                onDeleteMcp = controller::deleteMcpServer,
                onRefreshMcp = controller::refreshMcpServer,
                onUpdateSystemPrompt = controller::updateSystemPrompt,
                onUpdateAutoApprove = controller::updateAutoApprove,
                onUpdateDarkTheme = controller::updateDarkTheme,
                onUpdateNetwork = controller::updateNetwork,
            )
        }
    }
}

@Composable
private fun Sidebar(
    chats: List<DesktopChat>,
    activeChatId: String?,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    onNewChat: () -> Unit,
    onSelectChat: (String) -> Unit,
    onDeleteChat: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(260.dp)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("MD3 Agent", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Default.Settings, contentDescription = "Настройки")
            }
        }

        Button(onClick = onNewChat, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Новый чат")
        }

        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchChange,
            placeholder = { Text("Поиск чатов...") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(chats, key = { it.id }) { chat ->
                val selected = chat.id == activeChatId
                Surface(
                    color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().clickable { onSelectChat(chat.id) },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = chat.title,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { onDeleteChat(chat.id) }, modifier = Modifier.size(24.dp)) {
                            Icon(Icons.Default.Delete, contentDescription = "Удалить чат", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }

        Text(
            text = DesktopPlatformInfo.osVersion(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TopHeader(
    state: DesktopState,
    mcpToolCount: Int,
    canCompact: Boolean,
    isCompacting: Boolean,
    onOpenSettings: () -> Unit,
    onCompact: () -> Unit,
    onToggleTools: () -> Unit,
) {
    val selection = state.activeSelection
    val providerName = state.provider(selection?.providerId)?.name
    val modelLabel = if (selection != null && providerName != null) {
        "$providerName · ${selection.modelId}"
    } else {
        "Модель не выбрана — откройте настройки"
    }

    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = modelLabel,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.clickable(onClick = onOpenSettings),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (mcpToolCount > 0) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.clickable(onClick = onOpenSettings),
                    ) {
                        Text(
                            text = "MCP: $mcpToolCount",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                if (isCompacting) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    OutlinedButton(onClick = onCompact, enabled = canCompact) {
                        Icon(Icons.Default.Compress, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Сжать")
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("Инструменты", style = MaterialTheme.typography.labelMedium)
                    Switch(checked = state.toolsEnabled, onCheckedChange = { onToggleTools() })
                }
            }
        }
    }
}

@Composable
private fun ChatTimeline(
    messages: List<DesktopMessage>,
    summary: String,
    isStreaming: Boolean,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(messages.size, messages.lastOrNull()?.content?.length) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex + if (summary.isNotBlank()) 1 else 0)
        }
    }

    if (messages.isEmpty() && summary.isBlank()) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("MD3 Agent Desktop", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Настройте провайдера в меню «Настройки» и начните диалог.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    LazyColumn(
        state = listState,
        modifier = modifier.padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (summary.isNotBlank()) {
            item(key = "summary") {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Сжатая сводка предыдущего контекста",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                        SelectionContainer {
                            Text(
                                text = summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        items(messages, key = { it.id }) { msg ->
            MessageCard(msg, isLastStreaming = isStreaming && msg.id == messages.lastOrNull()?.id)
        }
    }
}

@Composable
private fun MessageCard(msg: DesktopMessage, isLastStreaming: Boolean) {
    val isUser = msg.role == "user"
    var showThinking by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Card(
            colors = CardDefaults.cardColors(
                containerColor = if (isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
            modifier = Modifier.widthIn(max = 820.dp),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (isUser) "Вы" else "Ассистент",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (msg.thinking.isNotBlank()) {
                    Text(
                        text = if (showThinking) "Скрыть рассуждения" else "Показать рассуждения (${msg.thinking.length} симв.)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { showThinking = !showThinking },
                    )
                    if (showThinking) {
                        SelectionContainer {
                            Text(
                                text = msg.thinking,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (msg.attachments.isNotEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                    ) {
                        msg.attachments.forEach { att ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Text(
                                    text = "${if (att.isImage) "ФОТО" else "ФАЙЛ"}: ${att.name}",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }

                if (msg.content.isNotBlank()) {
                    if (isUser) {
                        SelectionContainer {
                            Text(text = msg.content, style = MaterialTheme.typography.bodyMedium)
                        }
                    } else {
                        DesktopMarkdown(msg.content)
                    }
                } else if (isLastStreaming && msg.tools.isEmpty()) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                }

                msg.tools.forEach { tool ->
                    Surface(
                        color = if (tool.isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerLowest,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Инструмент: ${tool.name}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            SelectionContainer {
                                Text(
                                    text = tool.arguments,
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (tool.output.isNotBlank()) {
                                HorizontalDivider()
                                SelectionContainer {
                                    Text(
                                        text = tool.output.take(4000),
                                        fontFamily = FontFamily.Monospace,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ComposerBar(
    draft: String,
    attachments: List<DesktopAttachment>,
    isStreaming: Boolean,
    onDraftChange: (String) -> Unit,
    onPickFiles: () -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (attachments.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                ) {
                    attachments.forEach { att ->
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "${if (att.isImage) "ФОТО" else "ФАЙЛ"}: ${att.name}",
                                    style = MaterialTheme.typography.labelSmall,
                                )
                                IconButton(onClick = { onRemoveAttachment(att.id) }, modifier = Modifier.size(18.dp)) {
                                    Icon(Icons.Default.Close, contentDescription = "Убрать вложение", modifier = Modifier.size(12.dp))
                                }
                            }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                IconButton(onClick = onPickFiles, enabled = !isStreaming) {
                    Icon(Icons.Default.AttachFile, contentDescription = "Прикрепить файлы или изображения")
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    placeholder = { Text("Введите сообщение... (Ctrl+Enter — отправить)") },
                    maxLines = 6,
                    modifier = Modifier
                        .weight(1f)
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.key == Key.Enter && event.isCtrlPressed && !event.isShiftPressed) {
                                onSend()
                                true
                            } else {
                                false
                            }
                        },
                )
                if (isStreaming) {
                    Button(onClick = onStop) {
                        Icon(Icons.Default.Stop, contentDescription = "Остановить", modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Стоп")
                    }
                } else {
                    Button(onClick = onSend, enabled = draft.isNotBlank() || attachments.isNotEmpty()) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Отправить", modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Отправить")
                    }
                }
            }
        }
    }
}

private enum class SettingsTab(val label: String) {
    PROVIDERS("Провайдеры"),
    MCP("MCP-серверы"),
    GENERAL("Общие"),
}

@Composable
private fun SettingsDialog(
    state: DesktopState,
    configPath: String,
    secretBackendLabel: String,
    modelsByProvider: Map<String, List<ModelInfo>>,
    loadingModels: Set<String>,
    mcpStatuses: Map<String, McpServerStatus>,
    onDismiss: () -> Unit,
    onUpsertProvider: (ProviderProfile) -> Unit,
    onDeleteProvider: (String) -> Unit,
    onRefreshModels: (ProviderProfile) -> Unit,
    onSelectModel: (ModelSelection) -> Unit,
    onSelectUtilityModel: (ModelSelection?) -> Unit,
    onUpsertMcp: (McpServer) -> Unit,
    onDeleteMcp: (String) -> Unit,
    onRefreshMcp: (McpServer) -> Unit,
    onUpdateSystemPrompt: (String) -> Unit,
    onUpdateAutoApprove: (Boolean) -> Unit,
    onUpdateDarkTheme: (Boolean) -> Unit,
    onUpdateNetwork: (NetworkSettings) -> Unit,
) {
    var tab by remember { mutableStateOf(SettingsTab.PROVIDERS) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Настройки", modifier = Modifier.padding(end = 12.dp))
                SettingsTab.entries.forEach { item ->
                    if (tab == item) {
                        Button(onClick = { tab = item }) { Text(item.label) }
                    } else {
                        OutlinedButton(onClick = { tab = item }) { Text(item.label) }
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.width(680.dp).height(500.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (tab) {
                    SettingsTab.PROVIDERS -> ProvidersSettingsTab(
                        state = state,
                        modelsByProvider = modelsByProvider,
                        loadingModels = loadingModels,
                        onUpsertProvider = onUpsertProvider,
                        onDeleteProvider = onDeleteProvider,
                        onRefreshModels = onRefreshModels,
                        onSelectModel = onSelectModel,
                        onSelectUtilityModel = onSelectUtilityModel,
                    )
                    SettingsTab.MCP -> McpSettingsTab(
                        servers = state.mcpServers,
                        statuses = mcpStatuses,
                        onUpsert = onUpsertMcp,
                        onDelete = onDeleteMcp,
                        onRefresh = onRefreshMcp,
                    )
                    SettingsTab.GENERAL -> GeneralSettingsTab(
                        state = state,
                        configPath = configPath,
                        secretBackendLabel = secretBackendLabel,
                        onUpdateSystemPrompt = onUpdateSystemPrompt,
                        onUpdateAutoApprove = onUpdateAutoApprove,
                        onUpdateDarkTheme = onUpdateDarkTheme,
                        onUpdateNetwork = onUpdateNetwork,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Готово") }
        },
    )
}

@Composable
private fun ProvidersSettingsTab(
    state: DesktopState,
    modelsByProvider: Map<String, List<ModelInfo>>,
    loadingModels: Set<String>,
    onUpsertProvider: (ProviderProfile) -> Unit,
    onDeleteProvider: (String) -> Unit,
    onRefreshModels: (ProviderProfile) -> Unit,
    onSelectModel: (ModelSelection) -> Unit,
    onSelectUtilityModel: (ModelSelection?) -> Unit,
) {
    var selectedProviderId by remember { mutableStateOf(state.activeSelection?.providerId ?: state.providers.firstOrNull()?.id) }
    val selectedProvider = state.providers.firstOrNull { it.id == selectedProviderId }

    var editName by remember(selectedProvider?.id) { mutableStateOf(selectedProvider?.name.orEmpty()) }
    var editBaseUrl by remember(selectedProvider?.id) { mutableStateOf(selectedProvider?.baseUrl.orEmpty()) }
    var editApiKey by remember(selectedProvider?.id) { mutableStateOf(selectedProvider?.apiKey.orEmpty()) }
    var editFormat by remember(selectedProvider?.id) { mutableStateOf(selectedProvider?.format ?: ApiFormat.OPENAI) }
    var formatMenuOpen by remember { mutableStateOf(false) }
    var manualModelId by remember(state.activeSelection) { mutableStateOf(state.activeSelection?.modelId.orEmpty()) }

    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        state.providers.forEach { provider ->
            val active = provider.id == selectedProviderId
            if (active) {
                Button(onClick = { selectedProviderId = provider.id }) { Text(provider.name) }
            } else {
                OutlinedButton(onClick = { selectedProviderId = provider.id }) { Text(provider.name) }
            }
        }
        OutlinedButton(onClick = {
            val id = "custom-${UUID.randomUUID().toString().take(6)}"
            val newP = ProviderProfile(id = id, name = "Свой", baseUrl = ApiFormat.OPENAI.defaultBaseUrl)
            onUpsertProvider(newP)
            selectedProviderId = id
        }) {
            Icon(Icons.Default.Add, contentDescription = "Добавить провайдера", modifier = Modifier.size(16.dp))
        }
    }

    if (selectedProvider != null) {
        OutlinedTextField(
            value = editName,
            onValueChange = { editName = it },
            label = { Text("Название провайдера") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = editBaseUrl,
            onValueChange = { editBaseUrl = it },
            label = { Text("Базовый URL") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = editApiKey,
            onValueChange = { editApiKey = it },
            label = { Text("API-ключ (хранится зашифрованно отдельно от state.json)") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                OutlinedButton(onClick = { formatMenuOpen = true }) {
                    Text("Формат: ${editFormat.name}")
                }
                DropdownMenu(expanded = formatMenuOpen, onDismissRequest = { formatMenuOpen = false }) {
                    ApiFormat.CHAT.forEach { fmt ->
                        DropdownMenuItem(
                            text = { Text(fmt.name) },
                            onClick = {
                                editFormat = fmt
                                editBaseUrl = fmt.adoptBaseUrl(editBaseUrl)
                                formatMenuOpen = false
                            },
                        )
                    }
                }
            }
            Button(onClick = {
                onUpsertProvider(
                    selectedProvider.copy(
                        name = editName.trim().ifBlank { selectedProvider.name },
                        baseUrl = editBaseUrl.trim(),
                        apiKey = editApiKey.trim(),
                        format = editFormat,
                    ),
                )
            }) {
                Text("Сохранить")
            }
            OutlinedButton(onClick = {
                val updated = selectedProvider.copy(
                    name = editName.trim().ifBlank { selectedProvider.name },
                    baseUrl = editBaseUrl.trim(),
                    apiKey = editApiKey.trim(),
                    format = editFormat,
                )
                onUpsertProvider(updated)
                onRefreshModels(updated)
            }) {
                if (loadingModels.contains(selectedProvider.id)) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(4.dp))
                Text("Загрузить модели")
            }
            if (state.providers.size > 1) {
                TextButton(onClick = {
                    onDeleteProvider(selectedProvider.id)
                    selectedProviderId = state.providers.firstOrNull { it.id != selectedProvider.id }?.id
                }) {
                    Text("Удалить")
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = manualModelId,
                onValueChange = { manualModelId = it },
                label = { Text("ID модели") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = {
                    if (manualModelId.isNotBlank()) {
                        onSelectModel(ModelSelection(selectedProvider.id, manualModelId.trim()))
                    }
                },
            ) {
                Text("Для чата")
            }
            OutlinedButton(
                onClick = {
                    if (manualModelId.isNotBlank()) {
                        onSelectUtilityModel(ModelSelection(selectedProvider.id, manualModelId.trim()))
                    }
                },
            ) {
                Text("Вспомог.")
            }
        }

        val utilityLabel = state.utilitySelection?.let { "${state.provider(it.providerId)?.name ?: it.providerId} · ${it.modelId}" }
            ?: "Как в чате"
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Вспомогательная модель (заголовки и сжатие): $utilityLabel", style = MaterialTheme.typography.bodySmall)
            if (state.utilitySelection != null) {
                TextButton(onClick = { onSelectUtilityModel(null) }) { Text("Сбросить") }
            }
        }

        val fetched = modelsByProvider[selectedProvider.id].orEmpty()
        if (fetched.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Загруженные модели (${fetched.size}):", style = MaterialTheme.typography.labelMedium)
                fetched.take(30).forEach { model ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            manualModelId = model.id
                            onSelectModel(ModelSelection(selectedProvider.id, model.id))
                        }) {
                            Text(model.id)
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = {
                            onSelectUtilityModel(ModelSelection(selectedProvider.id, model.id))
                        }) {
                            Text("Вспомог.")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun McpSettingsTab(
    servers: List<McpServer>,
    statuses: Map<String, McpServerStatus>,
    onUpsert: (McpServer) -> Unit,
    onDelete: (String) -> Unit,
    onRefresh: (McpServer) -> Unit,
) {
    var newName by remember { mutableStateOf("") }
    var newUrl by remember { mutableStateOf("") }
    var newApiKey by remember { mutableStateOf("") }

    Text("Удалённые HTTP / SSE MCP-серверы", style = MaterialTheme.typography.titleSmall)
    OutlinedTextField(value = newName, onValueChange = { newName = it }, label = { Text("Название сервера") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(value = newUrl, onValueChange = { newUrl = it }, label = { Text("URL эндпоинта (например https://example.com/mcp)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(
        value = newApiKey,
        onValueChange = { newApiKey = it },
        label = { Text("Bearer-токен / API-ключ (необязательно)") },
        visualTransformation = PasswordVisualTransformation(),
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Button(
        onClick = {
            if (newUrl.isNotBlank()) {
                val id = "mcp-${UUID.randomUUID().toString().take(6)}"
                onUpsert(
                    McpServer(
                        id = id,
                        name = newName.trim().ifBlank { newUrl.trim().take(24) },
                        url = newUrl.trim(),
                        apiKey = newApiKey.trim(),
                        enabled = true,
                    ),
                )
                newName = ""
                newUrl = ""
                newApiKey = ""
            }
        },
        enabled = newUrl.isNotBlank(),
    ) {
        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text("Добавить MCP-сервер")
    }

    HorizontalDivider()

    if (servers.isEmpty()) {
        Text("MCP-серверы пока не добавлены.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
        servers.forEach { server ->
            val status = statuses[server.id]
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(
                        checked = server.enabled,
                        onCheckedChange = { onUpsert(server.copy(enabled = it)) },
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(server.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text(server.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val statusText = when {
                            status == null -> "Не синхронизирован"
                            status.loading -> "Подключение..."
                            status.error != null -> "Ошибка: ${status.error}"
                            else -> "Загружено инструментов: ${status.toolCount}"
                        }
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (status?.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        )
                    }
                    IconButton(onClick = { onRefresh(server) }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Обновить инструменты")
                    }
                    IconButton(onClick = { onDelete(server.id) }) {
                        Icon(Icons.Default.Delete, contentDescription = "Удалить сервер")
                    }
                }
            }
        }
    }
}

@Composable
private fun GeneralSettingsTab(
    state: DesktopState,
    configPath: String,
    secretBackendLabel: String,
    onUpdateSystemPrompt: (String) -> Unit,
    onUpdateAutoApprove: (Boolean) -> Unit,
    onUpdateDarkTheme: (Boolean) -> Unit,
    onUpdateNetwork: (NetworkSettings) -> Unit,
) {
    var systemPrompt by remember(state.systemPrompt) { mutableStateOf(state.systemPrompt) }
    var dohUrl by remember(state.network.dohUrl) { mutableStateOf(state.network.dohUrl) }

    Text("Системный промпт", style = MaterialTheme.typography.titleSmall)
    OutlinedTextField(
        value = systemPrompt,
        onValueChange = {
            systemPrompt = it
            onUpdateSystemPrompt(it)
        },
        minLines = 4,
        modifier = Modifier.fillMaxWidth(),
    )

    HorizontalDivider()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = state.autoApproveTools, onCheckedChange = onUpdateAutoApprove)
        Text("Автоподтверждение локальных (shell/файлы/python) и MCP-инструментов")
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = state.darkTheme, onCheckedChange = onUpdateDarkTheme)
        Text("Тёмная тема")
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = state.network.dohEnabled,
            onCheckedChange = { onUpdateNetwork(state.network.copy(dohEnabled = it, dohUrl = dohUrl)) },
        )
        Text("DNS-over-HTTPS (DoH)")
    }
    if (state.network.dohEnabled) {
        OutlinedTextField(
            value = dohUrl,
            onValueChange = {
                dohUrl = it
                onUpdateNetwork(state.network.copy(dohUrl = it))
            },
            label = { Text("URL DoH (например https://cloudflare-dns.com/dns-query)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    HorizontalDivider()
    Text("Файл настроек: $configPath", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text("Хранилище ключей: $secretBackendLabel", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
    OutlinedButton(
        onClick = {
            runCatching {
                val dir = File(configPath).parentFile
                if (dir != null && Desktop.isDesktopSupported()) {
                    Desktop.getDesktop().open(dir)
                }
            }
        },
    ) {
        Text("Открыть папку данных")
    }
}
