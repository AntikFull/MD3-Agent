package dev.huecoder.md3agent.desktop

import dev.huecoder.md3agent.conversation.ReplyRetry
import dev.huecoder.md3agent.conversation.retryWhileSilent
import dev.huecoder.md3agent.core.CoreLogger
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
import dev.huecoder.md3agent.llm.models.ModelInfo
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PendingToolApproval(
    val call: ToolCall,
    val decision: CompletableDeferred<Boolean>,
)

class DesktopAgentController(
    private val store: DesktopStore = DesktopStore(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(store.load())
    val state: StateFlow<DesktopState> = _state.asStateFlow()

    private val networkFlow = MutableStateFlow(_state.value.network)
    private val httpClients = HttpClientProvider(networkFlow, scope, CoreLogger.Stderr)
    private val chatClient = ChatCompletionClient(httpClients)
    private val catalogClient = ModelCatalogClient(httpClients)

    private val _isStreaming = MutableStateFlow(false)
    val isStreaming: StateFlow<Boolean> = _isStreaming.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _modelsByProvider = MutableStateFlow<Map<String, List<ModelInfo>>>(emptyMap())
    val modelsByProvider: StateFlow<Map<String, List<ModelInfo>>> = _modelsByProvider.asStateFlow()

    private val _loadingModels = MutableStateFlow<Set<String>>(emptySet())
    val loadingModels: StateFlow<Set<String>> = _loadingModels.asStateFlow()

    private val _pendingApproval = MutableStateFlow<PendingToolApproval?>(null)
    val pendingApproval: StateFlow<PendingToolApproval?> = _pendingApproval.asStateFlow()

    private var activeJob: Job? = null

    init {
        if (_state.value.chats.isEmpty()) {
            createChat()
        } else if (_state.value.activeChatId == null || _state.value.chats.none { it.id == _state.value.activeChatId }) {
            selectChat(_state.value.chats.first().id)
        }
    }

    fun activeChat(): DesktopChat? {
        val current = _state.value
        return current.chats.firstOrNull { it.id == current.activeChatId }
    }

    fun configPath(): String = store.configPath()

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
            s.copy(providers = nextProviders, activeSelection = nextSelection)
        }
    }

    fun selectModel(selection: ModelSelection) {
        updateAndSave { it.copy(activeSelection = selection) }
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
                _errorMessage.value = "Failed to load models from ${provider.name}: ${e.message ?: e.javaClass.simpleName}"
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

    fun sendMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty() || _isStreaming.value) return
        val snapshot = _state.value
        val selection = snapshot.activeSelection ?: run {
            _errorMessage.value = "Select a provider and model in Settings first."
            return
        }
        val provider = snapshot.provider(selection.providerId) ?: run {
            _errorMessage.value = "Selected provider no longer exists."
            return
        }
        val chatId = snapshot.activeChatId ?: return
        _errorMessage.value = null

        val userMsg = DesktopMessage(role = "user", content = text)
        updateChat(chatId) { chat ->
            val newTitle = if (chat.messages.isEmpty()) text.lineSequence().first().take(48) else chat.title
            chat.copy(
                title = newTitle,
                messages = chat.messages + userMsg,
                updatedAt = System.currentTimeMillis(),
            )
        }

        _isStreaming.value = true
        activeJob = scope.launch {
            try {
                runAgentLoop(chatId, provider, selection)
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

    private suspend fun runAgentLoop(chatId: String, provider: ProviderProfile, selection: ModelSelection) {
        val initialChat = _state.value.chats.firstOrNull { it.id == chatId } ?: return
        val turns = buildInitialTurns(_state.value.systemPrompt, initialChat.messages).toMutableList()
        val toolSpecs = if (_state.value.toolsEnabled) DesktopTools.specs else emptyList()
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
                return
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
    }

    private suspend fun executeWithApproval(call: ToolCall): ToolExecutionResult {
        if (call.name !in DesktopTools.readOnlyNames && !_state.value.autoApproveTools) {
            val deferred = CompletableDeferred<Boolean>()
            _pendingApproval.value = PendingToolApproval(call, deferred)
            val approved = deferred.await()
            if (!approved) {
                return ToolExecutionResult("User denied tool execution.", isError = true)
            }
        }
        return DesktopTools.execute(call.name, call.arguments)
    }

    private fun buildInitialTurns(systemPrompt: String, messages: List<DesktopMessage>): List<ChatTurn> = buildList {
        if (systemPrompt.isNotBlank()) {
            add(ChatTurn(ChatTurn.Role.SYSTEM, systemPrompt))
        }
        for (msg in messages) {
            when (msg.role) {
                "user" -> add(ChatTurn(ChatTurn.Role.USER, msg.content))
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
    }
}
