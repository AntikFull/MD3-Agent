package dev.huecoder.md3agent.desktop

import dev.huecoder.md3agent.conversation.ReplyRetry
import dev.huecoder.md3agent.conversation.retryWhileSilent
import dev.huecoder.md3agent.core.CoreLogger
import dev.huecoder.md3agent.data.settings.McpServer
import dev.huecoder.md3agent.data.settings.ModelSelection
import dev.huecoder.md3agent.data.settings.NetworkSettings
import dev.huecoder.md3agent.data.settings.ProviderProfile
import dev.huecoder.md3agent.llm.ChatCompletionClient
import dev.huecoder.md3agent.llm.ChatTurn
import dev.huecoder.md3agent.llm.CompletionEvent
import dev.huecoder.md3agent.llm.CompletionOptions
import dev.huecoder.md3agent.llm.ModelCatalogClient
import dev.huecoder.md3agent.llm.ProviderException
import dev.huecoder.md3agent.llm.ToolCall
import dev.huecoder.md3agent.llm.ToolCallAccumulator
import dev.huecoder.md3agent.llm.ToolSpec
import dev.huecoder.md3agent.llm.models.ModelInfo
import dev.huecoder.md3agent.mcp.McpClient
import dev.huecoder.md3agent.mcp.McpContent
import dev.huecoder.md3agent.net.HttpClientProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

data class PendingToolApproval(
    val call: ToolCall,
    val decision: CompletableDeferred<Boolean>,
)

data class DiscoveredMcpTool(
    val qualifiedName: String,
    val serverId: String,
    val serverName: String,
    val remoteName: String,
    val spec: ToolSpec,
)

data class McpServerStatus(
    val toolCount: Int = 0,
    val loading: Boolean = false,
    val error: String? = null,
)

class DesktopAgentController(
    private val store: DesktopStore = DesktopStore(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val json = Json { ignoreUnknownKeys = true }

    private val _state = MutableStateFlow(store.load())
    val state: StateFlow<DesktopState> = _state.asStateFlow()

    private val networkFlow = MutableStateFlow(_state.value.network)
    private val httpClients = HttpClientProvider(networkFlow, scope, CoreLogger.Stderr)
    private val chatClient = ChatCompletionClient(httpClients)
    private val catalogClient = ModelCatalogClient(httpClients)

    private val _isStreaming = MutableStateFlow(false)
    val isStreaming: StateFlow<Boolean> = _isStreaming.asStateFlow()

    private val _isCompacting = MutableStateFlow(false)
    val isCompacting: StateFlow<Boolean> = _isCompacting.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _modelsByProvider = MutableStateFlow<Map<String, List<ModelInfo>>>(emptyMap())
    val modelsByProvider: StateFlow<Map<String, List<ModelInfo>>> = _modelsByProvider.asStateFlow()

    private val _loadingModels = MutableStateFlow<Set<String>>(emptySet())
    val loadingModels: StateFlow<Set<String>> = _loadingModels.asStateFlow()

    private val _pendingApproval = MutableStateFlow<PendingToolApproval?>(null)
    val pendingApproval: StateFlow<PendingToolApproval?> = _pendingApproval.asStateFlow()

    private val _mcpTools = MutableStateFlow<List<DiscoveredMcpTool>>(emptyList())
    val mcpTools: StateFlow<List<DiscoveredMcpTool>> = _mcpTools.asStateFlow()

    private val _mcpStatuses = MutableStateFlow<Map<String, McpServerStatus>>(emptyMap())
    val mcpStatuses: StateFlow<Map<String, McpServerStatus>> = _mcpStatuses.asStateFlow()

    private val mcpClients = mutableMapOf<String, Pair<McpServer, McpClient>>()
    private var activeJob: Job? = null

    init {
        if (_state.value.chats.isEmpty()) {
            createChat()
        } else if (_state.value.activeChatId == null || _state.value.chats.none { it.id == _state.value.activeChatId }) {
            selectChat(_state.value.chats.first().id)
        }
        if (_state.value.mcpServers.any { it.enabled && it.url.isNotBlank() }) {
            refreshAllMcpServers()
        }
    }

    fun activeChat(): DesktopChat? {
        val current = _state.value
        return current.chats.firstOrNull { it.id == current.activeChatId }
    }

    fun configPath(): String = store.configPath()

    fun secretBackendLabel(): String = store.secretBackendLabel

    fun clearError() {
        _errorMessage.value = null
    }

    fun createChat() {
        val chat = DesktopChat()
        updateAndSave { s ->
            s.copy(
                chats = listOf(chat) + s.chats,
                activeChatId = chat.id,
            )
        }
    }

    fun selectChat(chatId: String) {
        updateAndSave { it.copy(activeChatId = chatId) }
    }

    fun deleteChat(chatId: String) {
        updateAndSave { s ->
            val remaining = s.chats.filterNot { it.id == chatId }
            val nextActive = if (s.activeChatId == chatId) remaining.firstOrNull()?.id else s.activeChatId
            s.copy(chats = remaining, activeChatId = nextActive)
        }
        if (_state.value.chats.isEmpty()) createChat()
    }

    fun upsertProvider(profile: ProviderProfile) {
        updateAndSave { s ->
            val exists = s.providers.any { it.id == profile.id }
            val updated = if (exists) s.providers.map { if (it.id == profile.id) profile else it } else s.providers + profile
            s.copy(providers = updated)
        }
    }

    fun deleteProvider(providerId: String) {
        updateAndSave { s ->
            val nextProviders = s.providers.filterNot { it.id == providerId }
            val nextSelection = if (s.activeSelection?.providerId == providerId) null else s.activeSelection
            val nextUtility = if (s.utilitySelection?.providerId == providerId) null else s.utilitySelection
            s.copy(providers = nextProviders, activeSelection = nextSelection, utilitySelection = nextUtility)
        }
    }

    fun selectModel(selection: ModelSelection) {
        updateAndSave { it.copy(activeSelection = selection) }
    }

    fun selectUtilityModel(selection: ModelSelection?) {
        updateAndSave { it.copy(utilitySelection = selection) }
    }

    fun upsertMcpServer(server: McpServer) {
        updateAndSave { s ->
            val exists = s.mcpServers.any { it.id == server.id }
            val updated = if (exists) s.mcpServers.map { if (it.id == server.id) server else it } else s.mcpServers + server
            s.copy(mcpServers = updated)
        }
        mcpClients.remove(server.id)
        if (server.enabled && server.url.isNotBlank()) {
            refreshMcpServer(server)
        } else {
            _mcpTools.update { list -> list.filterNot { it.serverId == server.id } }
            _mcpStatuses.update { it - server.id }
        }
    }

    fun deleteMcpServer(serverId: String) {
        updateAndSave { s -> s.copy(mcpServers = s.mcpServers.filterNot { it.id == serverId }) }
        mcpClients.remove(serverId)
        _mcpTools.update { list -> list.filterNot { it.serverId == serverId } }
        _mcpStatuses.update { it - serverId }
    }

    fun refreshAllMcpServers() {
        _state.value.mcpServers.filter { it.enabled && it.url.isNotBlank() }.forEach(::refreshMcpServer)
    }

    fun refreshMcpServer(server: McpServer) {
        scope.launch {
            _mcpStatuses.update { it + (server.id to McpServerStatus(loading = true)) }
            try {
                val client = mcpClientFor(server)
                val remoteTools = client.listTools()
                val discovered = remoteTools.map { remote ->
                    val qualified = qualifyMcpToolName(server.id, remote.name)
                    DiscoveredMcpTool(
                        qualifiedName = qualified,
                        serverId = server.id,
                        serverName = server.name,
                        remoteName = remote.name,
                        spec = ToolSpec(
                            name = qualified,
                            description = "[MCP: ${server.name}] ${remote.description}".trim(),
                            parameters = remote.inputSchema,
                        ),
                    )
                }
                _mcpTools.update { list -> list.filterNot { it.serverId == server.id } + discovered }
                _mcpStatuses.update { it + (server.id to McpServerStatus(toolCount = discovered.size)) }
            } catch (e: Exception) {
                _mcpTools.update { list -> list.filterNot { it.serverId == server.id } }
                _mcpStatuses.update {
                    it + (server.id to McpServerStatus(error = e.message ?: e.javaClass.simpleName))
                }
            }
        }
    }

    private fun mcpClientFor(server: McpServer): McpClient {
        val existing = mcpClients[server.id]
        if (existing != null && existing.first == server) return existing.second
        val created = McpClient(server, authorizer = null, client = httpClients::current)
        mcpClients[server.id] = server to created
        return created
    }

    fun updateSystemPrompt(prompt: String) {
        updateAndSave { it.copy(systemPrompt = prompt) }
    }

    fun updateToolsEnabled(enabled: Boolean) {
        updateAndSave { it.copy(toolsEnabled = enabled) }
    }

    fun updateAutoApprove(autoApprove: Boolean) {
        updateAndSave { it.copy(autoApproveTools = autoApprove) }
    }

    fun updateDarkTheme(dark: Boolean) {
        updateAndSave { it.copy(darkTheme = dark) }
    }

    fun updateNetwork(network: NetworkSettings) {
        updateAndSave { it.copy(network = network) }
        networkFlow.value = network
    }

    fun refreshModels(provider: ProviderProfile) {
        if (_loadingModels.value.contains(provider.id)) return
        scope.launch {
            _loadingModels.update { it + provider.id }
            try {
                val models = catalogClient.listModelInfo(provider, withDetails = true)
                _modelsByProvider.update { it + (provider.id to models) }
                if (_state.value.activeSelection == null && models.isNotEmpty()) {
                    selectModel(ModelSelection(provider.id, models.first().id))
                }
            } catch (e: Exception) {
                _errorMessage.value = "Не удалось загрузить модели у ${provider.name}: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                _loadingModels.update { it - provider.id }
            }
        }
    }

    fun resolveApproval(approved: Boolean, alwaysAllow: Boolean = false) {
        if (alwaysAllow && approved) {
            updateAutoApprove(true)
        }
        _pendingApproval.value?.decision?.complete(approved)
        _pendingApproval.value = null
    }

    fun stopStreaming() {
        activeJob?.cancel()
        activeJob = null
        _pendingApproval.value?.decision?.complete(false)
        _pendingApproval.value = null
        _isStreaming.value = false
    }

    fun compactActiveChat() {
        val chat = activeChat() ?: return
        if (_isStreaming.value || _isCompacting.value || chat.messages.size < MIN_MESSAGES_TO_COMPACT) return
        val utilitySelection = _state.value.effectiveUtilitySelection() ?: run {
            _errorMessage.value = "Сначала выберите модель в настройках."
            return
        }
        val provider = _state.value.provider(utilitySelection.providerId) ?: run {
            _errorMessage.value = "Провайдер вспомогательной модели не найден."
            return
        }
        scope.launch {
            _isCompacting.value = true
            try {
                compactChat(chat.id, provider, utilitySelection.modelId)
            } catch (e: Exception) {
                _errorMessage.value = "Ошибка сжатия контекста: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                _isCompacting.value = false
            }
        }
    }

    private suspend fun compactChat(chatId: String, provider: ProviderProfile, modelId: String) {
        val chat = _state.value.chats.firstOrNull { it.id == chatId } ?: return
        if (chat.messages.size <= KEEP_RECENT_MESSAGES) return
        val toSummarize = chat.messages.dropLast(KEEP_RECENT_MESSAGES)
        val kept = chat.messages.takeLast(KEEP_RECENT_MESSAGES)

        val transcript = buildString {
            if (chat.summary.isNotBlank()) {
                append("Previous summary:\n")
                append(chat.summary)
                append("\n\n")
            }
            append("Earlier conversation to condense:\n")
            toSummarize.forEach { msg ->
                append(msg.role.uppercase())
                append(": ")
                append(msg.content.take(4000))
                append('\n')
            }
        }
        val summary = runSimpleCompletion(
            provider = provider,
            modelId = modelId,
            systemPrompt = "Кратко сожми переписку, сохранив все ключевые решения, факты, пути к файлам, имена в коде и открытые задачи. Пиши на языке переписки.",
            userPrompt = transcript,
        ).trim()
        if (summary.isNotEmpty()) {
            updateChat(chatId) {
                it.copy(summary = summary, messages = kept, updatedAt = System.currentTimeMillis())
            }
            persistState()
        }
    }

    private suspend fun maybeGenerateTitle(chatId: String, firstUserText: String, firstAssistantText: String) {
        val chat = _state.value.chats.firstOrNull { it.id == chatId } ?: return
        if (chat.title != DesktopChat.DEFAULT_CHAT_TITLE && !chat.title.startsWith(firstUserText.lineSequence().first().take(20))) return
        val utility = _state.value.effectiveUtilitySelection() ?: return
        val provider = _state.value.provider(utility.providerId) ?: return
        runCatching {
            val generated = runSimpleCompletion(
                provider = provider,
                modelId = utility.modelId,
                systemPrompt = "Верни короткое название чата из 3–6 слов без кавычек, markdown и точки в конце. Используй язык пользователя.",
                userPrompt = "User: ${firstUserText.take(600)}\nAssistant: ${firstAssistantText.take(600)}",
            ).lineSequence().firstOrNull().orEmpty().trim().trim('"', '\'', '.', '!', '?').take(60)
            if (generated.isNotBlank()) {
                updateChat(chatId) { it.copy(title = generated) }
                persistState()
            }
        }
    }

    private suspend fun runSimpleCompletion(
        provider: ProviderProfile,
        modelId: String,
        systemPrompt: String,
        userPrompt: String,
    ): String {
        val turns = listOf(
            ChatTurn(ChatTurn.Role.SYSTEM, systemPrompt),
            ChatTurn(ChatTurn.Role.USER, userPrompt),
        )
        val out = StringBuilder()
        chatClient.stream(provider, modelId, turns, tools = emptyList(), options = CompletionOptions(maxOutputTokens = 1024))
            .collect { event ->
                if (event is CompletionEvent.ContentDelta) out.append(event.text)
            }
        return out.toString()
    }

    fun sendMessage(rawText: String, attachments: List<DesktopAttachment> = emptyList()) {
        val text = rawText.trim()
        if ((text.isEmpty() && attachments.isEmpty()) || _isStreaming.value) return
        val snapshot = _state.value
        val selection = snapshot.activeSelection ?: run {
            _errorMessage.value = "Сначала выберите провайдера и модель в настройках."
            return
        }
        val provider = snapshot.provider(selection.providerId) ?: run {
            _errorMessage.value = "Выбранный провайдер больше не существует."
            return
        }
        val chatId = snapshot.activeChatId ?: return
        _errorMessage.value = null

        val wasFirstMessage = (snapshot.chats.firstOrNull { it.id == chatId }?.messages?.isEmpty() == true)
        val userMsg = DesktopMessage(role = "user", content = text, attachments = attachments)
        val titleSeed = text.ifBlank { attachments.firstOrNull()?.name.orEmpty() }
        updateChat(chatId) { chat ->
            val newTitle = if (chat.messages.isEmpty()) titleSeed.lineSequence().first().take(48) else chat.title
            chat.copy(
                title = newTitle,
                messages = chat.messages + userMsg,
                updatedAt = System.currentTimeMillis(),
            )
        }

        _isStreaming.value = true
        activeJob = scope.launch {
            try {
                val finalAssistantText = runAgentLoop(chatId, provider, selection)
                if (wasFirstMessage && !finalAssistantText.isNullOrBlank()) {
                    launch { maybeGenerateTitle(chatId, titleSeed, finalAssistantText) }
                }
            } catch (_: CancellationException) {
                // User stopped generation.
            } catch (e: ProviderException) {
                _errorMessage.value = e.message ?: e.javaClass.simpleName
            } catch (e: Exception) {
                _errorMessage.value = e.message ?: e.javaClass.simpleName
            } finally {
                _isStreaming.value = false
                _pendingApproval.value = null
                activeJob = null
            }
        }
    }

    private suspend fun runAgentLoop(chatId: String, provider: ProviderProfile, selection: ModelSelection): String? {
        val initialChat = _state.value.chats.firstOrNull { it.id == chatId } ?: return null
        val turns = buildInitialTurns(_state.value.systemPrompt, initialChat.summary, initialChat.messages).toMutableList()
        val toolSpecs = if (_state.value.toolsEnabled) {
            DesktopTools.specs + _mcpTools.value.map { it.spec }
        } else {
            emptyList()
        }
        val options = CompletionOptions(reasoningEffort = selection.reasoningEffort)

        repeat(MAX_TOOL_ROUNDS) {
            val assistantMsg = DesktopMessage(role = "assistant", content = "")
            updateChat(chatId) { it.copy(messages = it.messages + assistantMsg, updatedAt = System.currentTimeMillis()) }

            val contentBuf = StringBuilder()
            val thinkingBuf = StringBuilder()
            val toolAcc = ToolCallAccumulator()
            var lastFlushMs = 0L

            fun flushDraft(force: Boolean = false) {
                val now = System.currentTimeMillis()
                if (!force && now - lastFlushMs < DRAFT_THROTTLE_MS) return
                lastFlushMs = now
                val c = contentBuf.toString()
                val t = thinkingBuf.toString()
                updateMessage(chatId, assistantMsg.id) { it.copy(content = c, thinking = t) }
            }

            var attempt = 0
            while (true) {
                try {
                    chatClient.stream(provider, selection.modelId, turns, toolSpecs, options)
                        .retryWhileSilent(onRetry = { _, _, _ -> })
                        .collect { event ->
                            when (event) {
                                is CompletionEvent.ContentDelta -> {
                                    contentBuf.append(event.text)
                                    flushDraft()
                                }
                                is CompletionEvent.ReasoningDelta -> {
                                    thinkingBuf.append(event.text)
                                    flushDraft()
                                }
                                is CompletionEvent.ToolCallDelta -> toolAcc.add(event)
                                is CompletionEvent.Finished,
                                is CompletionEvent.Usage,
                                is CompletionEvent.ImageOutput,
                                is CompletionEvent.ReasoningBlockDone,
                                -> Unit
                            }
                        }
                    break
                } catch (e: ProviderException) {
                    val plan = ReplyRetry.planWithJitter(e, attempt + 1)
                    if (plan != null && contentBuf.isEmpty() && toolAcc.calls().isEmpty()) {
                        attempt++
                        delay(plan.delayMs)
                        continue
                    }
                    throw e
                }
            }
            flushDraft(force = true)

            val calls = toolAcc.calls()
            val finalContent = contentBuf.toString()
            if (calls.isEmpty()) {
                persistState()
                return finalContent
            }

            val initialRecords = calls.map { DesktopToolRecord(it.id, it.name, it.arguments) }
            updateMessage(chatId, assistantMsg.id) { it.copy(content = finalContent, tools = initialRecords) }
            turns += ChatTurn(role = ChatTurn.Role.ASSISTANT, content = finalContent, toolCalls = calls)

            val results: List<Pair<ToolCall, ToolExecutionResult>> = if (
                calls.size > 1 && calls.all { it.name in DesktopTools.readOnlyNames }
            ) {
                coroutineScope {
                    calls.map { call ->
                        async { call to executeWithApproval(call) }
                    }.awaitAll()
                }
            } else {
                calls.map { call -> call to executeWithApproval(call) }
            }

            val completedRecords = results.map { (call, res) ->
                DesktopToolRecord(call.id, call.name, call.arguments, res.output, res.isError)
            }
            updateMessage(chatId, assistantMsg.id) { it.copy(tools = completedRecords) }
            results.forEach { (call, res) ->
                turns += ChatTurn(
                    role = ChatTurn.Role.TOOL,
                    content = res.output,
                    toolCallId = call.id,
                    isError = res.isError,
                )
            }
            persistState()
        }
        return null
    }

    private suspend fun executeWithApproval(call: ToolCall): ToolExecutionResult {
        if (call.name !in DesktopTools.readOnlyNames && !_state.value.autoApproveTools) {
            val deferred = CompletableDeferred<Boolean>()
            _pendingApproval.value = PendingToolApproval(call, deferred)
            val approved = deferred.await()
            if (!approved) {
                return ToolExecutionResult("Пользователь отклонил выполнение инструмента.", isError = true)
            }
        }
        val mcpTool = _mcpTools.value.firstOrNull { it.qualifiedName == call.name }
        if (mcpTool != null) {
            val server = _state.value.mcpServers.firstOrNull { it.id == mcpTool.serverId }
                ?: return ToolExecutionResult("MCP server '${mcpTool.serverName}' is no longer configured.", isError = true)
            return runCatching {
                val argsObj = runCatching { json.parseToJsonElement(call.arguments).jsonObject }
                    .getOrElse { JsonObject(emptyMap()) }
                val res = mcpClientFor(server).callTool(mcpTool.remoteName, argsObj)
                val text = res.content.joinToString("\n") { item ->
                    when (item) {
                        is McpContent.Text -> item.text
                        is McpContent.Image -> "[image: ${item.mimeType}, ${item.base64.length} base64 chars]"
                    }
                }.ifBlank { "(empty MCP result)" }
                ToolExecutionResult(text, isError = res.isError)
            }.getOrElse { e ->
                ToolExecutionResult("MCP error: ${e.message ?: e.javaClass.simpleName}", isError = true)
            }
        }
        return DesktopTools.execute(call.name, call.arguments, httpClients::current)
    }

    private fun buildInitialTurns(systemPrompt: String, summary: String, messages: List<DesktopMessage>): List<ChatTurn> = buildList {
        val fullSystem = buildString {
            if (systemPrompt.isNotBlank()) append(systemPrompt)
            if (summary.isNotBlank()) {
                if (isNotEmpty()) append("\n\n")
                append("Summary of earlier conversation:\n")
                append(summary)
            }
        }
        if (fullSystem.isNotBlank()) {
            add(ChatTurn(ChatTurn.Role.SYSTEM, fullSystem))
        }
        for (msg in messages) {
            when (msg.role) {
                "user" -> {
                    val imageUrls = msg.attachments.mapNotNull { it.toDataUrl() }
                    val fileBlocks = msg.attachments.mapNotNull { it.readTextSnippet() }
                    val combinedContent = buildString {
                        if (msg.content.isNotBlank()) append(msg.content)
                        fileBlocks.forEach { block ->
                            if (isNotEmpty()) append("\n\n")
                            append(block)
                        }
                    }
                    add(ChatTurn(ChatTurn.Role.USER, combinedContent, imageUrls = imageUrls))
                }
                "assistant" -> {
                    val calls = msg.tools.map { ToolCall(it.id, it.name, it.arguments) }
                    add(ChatTurn(ChatTurn.Role.ASSISTANT, msg.content, toolCalls = calls))
                    msg.tools.forEach { t ->
                        add(ChatTurn(ChatTurn.Role.TOOL, t.output, toolCallId = t.id, isError = t.isError))
                    }
                }
            }
        }
    }

    private fun qualifyMcpToolName(serverId: String, remoteName: String): String {
        val safeServer = serverId.replace(INVALID_TOOL_CHARS, "_").take(20)
        val safeTool = remoteName.replace(INVALID_TOOL_CHARS, "_").take(36)
        return "mcp__${safeServer}__${safeTool}"
    }

    private fun updateChat(chatId: String, transform: (DesktopChat) -> DesktopChat) {
        _state.update { s ->
            s.copy(chats = s.chats.map { if (it.id == chatId) transform(it) else it })
        }
    }

    private fun updateMessage(chatId: String, messageId: String, transform: (DesktopMessage) -> DesktopMessage) {
        updateChat(chatId) { chat ->
            chat.copy(messages = chat.messages.map { if (it.id == messageId) transform(it) else it })
        }
    }

    private fun updateAndSave(transform: (DesktopState) -> DesktopState) {
        _state.update(transform)
        persistState()
    }

    private fun persistState() {
        runCatching { store.save(_state.value) }
    }

    fun close() {
        stopStreaming()
        scope.cancel()
    }

    private companion object {
        const val MAX_TOOL_ROUNDS = 20
        const val DRAFT_THROTTLE_MS = 40L
        const val MIN_MESSAGES_TO_COMPACT = 6
        const val KEEP_RECENT_MESSAGES = 4
        val INVALID_TOOL_CHARS = Regex("[^A-Za-z0-9_-]")
    }
}
