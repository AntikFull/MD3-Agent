package dev.huecoder.md3agent.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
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
import dev.huecoder.md3agent.data.settings.ModelSelection
import dev.huecoder.md3agent.data.settings.NetworkSettings
import dev.huecoder.md3agent.data.settings.ProviderProfile
import java.util.UUID

@Composable
fun DesktopApp(controller: DesktopAgentController) {
    val state by controller.state.collectAsState()
    val isStreaming by controller.isStreaming.collectAsState()
    val errorMessage by controller.errorMessage.collectAsState()
    val pendingApproval by controller.pendingApproval.collectAsState()
    val modelsByProvider by controller.modelsByProvider.collectAsState()
    val loadingModels by controller.loadingModels.collectAsState()

    var showSettings by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf("") }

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
                    TopHeader(
                        state = state,
                        onOpenSettings = { showSettings = true },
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
                                    Icon(Icons.Default.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }

                    val activeChat = state.chats.firstOrNull { it.id == state.activeChatId }
                    ChatTimeline(
                        messages = activeChat?.messages.orEmpty(),
                        isStreaming = isStreaming,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )

                    ComposerBar(
                        draft = draft,
                        isStreaming = isStreaming,
                        onDraftChange = { draft = it },
                        onSend = {
                            val text = draft
                            draft = ""
                            controller.sendMessage(text)
                        },
                        onStop = controller::stopStreaming,
                    )
                }
            }
        }

        pendingApproval?.let { approval ->
            AlertDialog(
                onDismissRequest = { controller.resolveApproval(false) },
                title = { Text("Allow tool: ${approval.call.name}?") },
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
                            Text("Always allow")
                        }
                        Button(onClick = { controller.resolveApproval(true) }) {
                            Text("Allow")
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { controller.resolveApproval(false) }) {
                        Text("Deny")
                    }
                },
            )
        }

        if (showSettings) {
            SettingsDialog(
                state = state,
                configPath = controller.configPath(),
                modelsByProvider = modelsByProvider,
                loadingModels = loadingModels,
                onDismiss = { showSettings = false },
                onUpsertProvider = controller::upsertProvider,
                onDeleteProvider = controller::deleteProvider,
                onRefreshModels = controller::refreshModels,
                onSelectModel = controller::selectModel,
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
                Icon(Icons.Default.Settings, contentDescription = "Settings")
            }
        }

        Button(onClick = onNewChat, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("New chat")
        }

        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchChange,
            placeholder = { Text("Search chats...") },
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
                            Icon(Icons.Default.Delete, contentDescription = "Delete chat", modifier = Modifier.size(16.dp))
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
    onOpenSettings: () -> Unit,
    onToggleTools: () -> Unit,
) {
    val selection = state.activeSelection
    val providerName = state.provider(selection?.providerId)?.name
    val modelLabel = if (selection != null && providerName != null) {
        "$providerName · ${selection.modelId}"
    } else {
        "No model selected — open Settings"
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
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                Text("Local tools", style = MaterialTheme.typography.labelMedium)
                Switch(checked = state.toolsEnabled, onCheckedChange = { onToggleTools() })
            }
        }
    }
}

@Composable
private fun ChatTimeline(
    messages: List<DesktopMessage>,
    isStreaming: Boolean,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(messages.size, messages.lastOrNull()?.content?.length) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    if (messages.isEmpty()) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("MD3 Agent Desktop", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Configure a provider in Settings and start chatting.",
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
            modifier = Modifier.widthIn(max = 780.dp),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (isUser) "You" else "Assistant",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (msg.thinking.isNotBlank()) {
                    Text(
                        text = if (showThinking) "Hide reasoning" else "Show reasoning (${msg.thinking.length} chars)",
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

                if (msg.content.isNotBlank()) {
                    SelectionContainer {
                        Text(text = msg.content, style = MaterialTheme.typography.bodyMedium)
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
                                text = "Tool: ${tool.name}",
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
    isStreaming: Boolean,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = onDraftChange,
                placeholder = { Text("Type a message... (Ctrl+Enter to send)") },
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
                    Icon(Icons.Default.Stop, contentDescription = "Stop", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Stop")
                }
            } else {
                Button(onClick = onSend, enabled = draft.isNotBlank()) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Send")
                }
            }
        }
    }
}

@Composable
private fun SettingsDialog(
    state: DesktopState,
    configPath: String,
    modelsByProvider: Map<String, List<dev.huecoder.md3agent.llm.models.ModelInfo>>,
    loadingModels: Set<String>,
    onDismiss: () -> Unit,
    onUpsertProvider: (ProviderProfile) -> Unit,
    onDeleteProvider: (String) -> Unit,
    onRefreshModels: (ProviderProfile) -> Unit,
    onSelectModel: (ModelSelection) -> Unit,
    onUpdateSystemPrompt: (String) -> Unit,
    onUpdateAutoApprove: (Boolean) -> Unit,
    onUpdateDarkTheme: (Boolean) -> Unit,
    onUpdateNetwork: (NetworkSettings) -> Unit,
) {
    var selectedProviderId by remember { mutableStateOf(state.activeSelection?.providerId ?: state.providers.firstOrNull()?.id) }
    val selectedProvider = state.providers.firstOrNull { it.id == selectedProviderId }

    var editName by remember(selectedProvider?.id) { mutableStateOf(selectedProvider?.name.orEmpty()) }
    var editBaseUrl by remember(selectedProvider?.id) { mutableStateOf(selectedProvider?.baseUrl.orEmpty()) }
    var editApiKey by remember(selectedProvider?.id) { mutableStateOf(selectedProvider?.apiKey.orEmpty()) }
    var editFormat by remember(selectedProvider?.id) { mutableStateOf(selectedProvider?.format ?: ApiFormat.OPENAI) }
    var formatMenuOpen by remember { mutableStateOf(false) }
    var manualModelId by remember(state.activeSelection) { mutableStateOf(state.activeSelection?.modelId.orEmpty()) }
    var systemPrompt by remember(state.systemPrompt) { mutableStateOf(state.systemPrompt) }
    var dohUrl by remember(state.network.dohUrl) { mutableStateOf(state.network.dohUrl) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column(
                modifier = Modifier.width(640.dp).height(480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Providers", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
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
                        val newP = ProviderProfile(id = id, name = "Custom", baseUrl = ApiFormat.OPENAI.defaultBaseUrl)
                        onUpsertProvider(newP)
                        selectedProviderId = id
                    }) {
                        Icon(Icons.Default.Add, contentDescription = "Add provider", modifier = Modifier.size(16.dp))
                    }
                }

                if (selectedProvider != null) {
                    OutlinedTextField(
                        value = editName,
                        onValueChange = { editName = it },
                        label = { Text("Provider name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = editBaseUrl,
                        onValueChange = { editBaseUrl = it },
                        label = { Text("Base URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = editApiKey,
                        onValueChange = { editApiKey = it },
                        label = { Text("API Key") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box {
                            OutlinedButton(onClick = { formatMenuOpen = true }) {
                                Text("Format: ${editFormat.name}")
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
                            Text("Save provider")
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
                            Text("Load models")
                        }
                        if (state.providers.size > 1) {
                            TextButton(onClick = {
                                onDeleteProvider(selectedProvider.id)
                                selectedProviderId = state.providers.firstOrNull { it.id != selectedProvider.id }?.id
                            }) {
                                Text("Delete")
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = manualModelId,
                            onValueChange = { manualModelId = it },
                            label = { Text("Active model ID") },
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
                            Text("Use model")
                        }
                    }

                    val fetched = modelsByProvider[selectedProvider.id].orEmpty()
                    if (fetched.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Fetched models (${fetched.size}):", style = MaterialTheme.typography.labelMedium)
                            fetched.take(25).forEach { model ->
                                TextButton(onClick = {
                                    manualModelId = model.id
                                    onSelectModel(ModelSelection(selectedProvider.id, model.id))
                                }) {
                                    Text(model.id)
                                }
                            }
                        }
                    }
                }

                HorizontalDivider()
                Text("System prompt", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(
                    value = systemPrompt,
                    onValueChange = {
                        systemPrompt = it
                        onUpdateSystemPrompt(it)
                    },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )

                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = state.autoApproveTools, onCheckedChange = onUpdateAutoApprove)
                    Text("Auto-approve local shell/file/python tools")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = state.darkTheme, onCheckedChange = onUpdateDarkTheme)
                    Text("Dark theme")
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
                        label = { Text("DoH URL (e.g. https://cloudflare-dns.com/dns-query)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Text(
                    text = "Config stored at: $configPath",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Done") }
        },
    )
}
