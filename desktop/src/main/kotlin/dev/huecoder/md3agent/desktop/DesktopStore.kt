package dev.huecoder.md3agent.desktop

import dev.huecoder.md3agent.data.settings.ApiFormat
import dev.huecoder.md3agent.data.settings.McpServer
import dev.huecoder.md3agent.data.settings.ModelSelection
import dev.huecoder.md3agent.data.settings.NetworkSettings
import dev.huecoder.md3agent.data.settings.ProviderProfile
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.UUID

@Serializable
data class DesktopAttachment(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val path: String,
    val mimeType: String,
    val isImage: Boolean,
    val sizeBytes: Long = 0L,
) {
    fun toDataUrl(): String? {
        if (!isImage) return null
        val file = File(path)
        if (!file.exists() || !file.isFile || file.length() > MAX_IMAGE_BYTES) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        return "data:$mimeType;base64,${Base64.getEncoder().encodeToString(bytes)}"
    }

    fun readTextSnippet(): String? {
        if (isImage) return null
        val file = File(path)
        if (!file.exists() || !file.isFile) return null
        val bytes = runCatching {
            file.inputStream().use { input ->
                val out = ByteArray(minOf(file.length(), MAX_TEXT_BYTES.toLong()).toInt())
                var read = 0
                while (read < out.size) {
                    val n = input.read(out, read, out.size - read)
                    if (n <= 0) break
                    read += n
                }
                out.copyOf(read)
            }
        }.getOrNull() ?: return null
        val suffix = if (file.length() > MAX_TEXT_BYTES) "\n... [truncated at $MAX_TEXT_BYTES bytes]" else ""
        return "Attached file: $name\n```\n${String(bytes, Charsets.UTF_8)}$suffix\n```"
    }

    companion object {
        const val MAX_IMAGE_BYTES = 10L * 1024 * 1024
        const val MAX_TEXT_BYTES = 128 * 1024

        private val IMAGE_MIME = mapOf(
            "png" to "image/png",
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "webp" to "image/webp",
            "gif" to "image/gif",
        )

        fun fromFile(file: File): DesktopAttachment {
            val ext = file.extension.lowercase()
            val imageMime = IMAGE_MIME[ext]
            return DesktopAttachment(
                name = file.name,
                path = file.absolutePath,
                mimeType = imageMime ?: "text/plain",
                isImage = imageMime != null,
                sizeBytes = file.length(),
            )
        }
    }
}

@Serializable
data class DesktopToolRecord(
    val id: String,
    val name: String,
    val arguments: String,
    val output: String = "",
    val isError: Boolean = false,
)

@Serializable
data class DesktopMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: String,
    val content: String,
    val thinking: String = "",
    val attachments: List<DesktopAttachment> = emptyList(),
    val tools: List<DesktopToolRecord> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
data class DesktopChat(
    val id: String = UUID.randomUUID().toString(),
    val title: String = DEFAULT_CHAT_TITLE,
    val messages: List<DesktopMessage> = emptyList(),
    val summary: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
) {
    companion object {
        const val DEFAULT_CHAT_TITLE = "Новый чат"
    }
}

@Serializable
private data class ChatIndexEntry(
    val id: String,
    val title: String,
    val updatedAt: Long,
)

@Serializable
private data class PersistedState(
    val providers: List<ProviderProfile> = emptyList(),
    val mcpServers: List<McpServer> = emptyList(),
    val activeSelection: ModelSelection? = null,
    val utilitySelection: ModelSelection? = null,
    val chatIndex: List<ChatIndexEntry> = emptyList(),
    val activeChatId: String? = null,
    val systemPrompt: String = DesktopState.DEFAULT_SYSTEM_PROMPT,
    val toolsEnabled: Boolean = true,
    val autoApproveTools: Boolean = false,
    val network: NetworkSettings = NetworkSettings(),
    val darkTheme: Boolean = true,
)

@Serializable
data class DesktopState(
    val providers: List<ProviderProfile> = listOf(
        ProviderProfile(
            id = "openai",
            name = "OpenAI",
            baseUrl = ApiFormat.OPENAI.defaultBaseUrl,
            format = ApiFormat.OPENAI,
        ),
        ProviderProfile(
            id = "anthropic",
            name = "Anthropic",
            baseUrl = ApiFormat.ANTHROPIC.defaultBaseUrl,
            format = ApiFormat.ANTHROPIC,
        ),
        ProviderProfile(
            id = "gemini",
            name = "Gemini",
            baseUrl = ApiFormat.GEMINI.defaultBaseUrl,
            format = ApiFormat.GEMINI,
        ),
        ProviderProfile(
            id = "ollama",
            name = "Ollama (Local)",
            baseUrl = "http://localhost:11434/v1",
            format = ApiFormat.OPENAI,
        ),
    ),
    val mcpServers: List<McpServer> = emptyList(),
    val activeSelection: ModelSelection? = null,
    val utilitySelection: ModelSelection? = null,
    val chats: List<DesktopChat> = emptyList(),
    val activeChatId: String? = null,
    val systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
    val toolsEnabled: Boolean = true,
    val autoApproveTools: Boolean = false,
    val network: NetworkSettings = NetworkSettings(),
    val darkTheme: Boolean = true,
) {
    fun provider(id: String?): ProviderProfile? = providers.firstOrNull { it.id == id }

    fun effectiveUtilitySelection(): ModelSelection? = utilitySelection ?: activeSelection

    companion object {
        val DEFAULT_SYSTEM_PROMPT = """
            Ты — MD3 Agent, работающий на компьютере (${DesktopPlatformInfo.osVersion()}).
            Отвечай на русском языке, кратко, по делу и точно. Используй локальные инструменты, когда они помогают проверить факты или выполнить задачу.
        """.trimIndent()
    }
}

class DesktopStore(
    private val dataDir: File = defaultDataDir(),
    private val secrets: DesktopSecrets = DesktopSecrets(dataDir),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val stateFile: File get() = File(dataDir, "state.json")
    private val chatsDir: File get() = File(dataDir, "chats")
    private val savedChatHashes = mutableMapOf<String, Int>()

    val secretBackendLabel: String get() = secrets.backendLabel

    fun load(): DesktopState {
        if (!stateFile.exists()) return DesktopState()
        val rawText = stateFile.readText(Charsets.UTF_8)

        // Check if this is a legacy monolithic state.json containing full inline "chats" arrays.
        val legacy = if (rawText.contains("\"chats\"") && !rawText.contains("\"chatIndex\"")) {
            runCatching { json.decodeFromString<DesktopState>(rawText) }.getOrNull()
        } else {
            null
        }

        val state: DesktopState = if (legacy != null) {
            legacy
        } else {
            val persisted = runCatching { json.decodeFromString<PersistedState>(rawText) }
                .getOrElse { return DesktopState() }
            val loadedChats = persisted.chatIndex.mapNotNull { entry ->
                loadChat(entry.id) ?: DesktopChat(id = entry.id, title = entry.title, updatedAt = entry.updatedAt)
            }
            DesktopState(
                providers = persisted.providers.ifEmpty { DesktopState().providers },
                mcpServers = persisted.mcpServers,
                activeSelection = persisted.activeSelection,
                utilitySelection = persisted.utilitySelection,
                chats = loadedChats,
                activeChatId = persisted.activeChatId,
                systemPrompt = persisted.systemPrompt,
                toolsEnabled = persisted.toolsEnabled,
                autoApproveTools = persisted.autoApproveTools,
                network = persisted.network,
                darkTheme = persisted.darkTheme,
            )
        }

        // Migrate any legacy plaintext keys found in state.json into DesktopSecrets.
        val migrated = mutableMapOf<String, String>()
        var hadPlaintext = false
        state.providers.forEach { p ->
            if (p.apiKey.isNotBlank()) {
                migrated[DesktopSecrets.providerKey(p.id)] = p.apiKey
                hadPlaintext = true
            }
        }
        state.mcpServers.forEach { m ->
            if (m.apiKey.isNotBlank()) {
                migrated[DesktopSecrets.mcpKey(m.id)] = m.apiKey
                hadPlaintext = true
            }
        }
        if (migrated.isNotEmpty()) {
            secrets.putAll(migrated)
        }

        val hydrated = state.copy(
            providers = state.providers.map { p ->
                val storedKey = secrets.get(DesktopSecrets.providerKey(p.id))
                if (storedKey != null) p.copy(apiKey = storedKey) else p
            },
            mcpServers = state.mcpServers.map { m ->
                val storedKey = secrets.get(DesktopSecrets.mcpKey(m.id))
                if (storedKey != null) m.copy(apiKey = storedKey) else m
            },
        )

        savedChatHashes.clear()
        if (legacy == null) {
            hydrated.chats.forEach { chat -> savedChatHashes[chat.id] = chat.hashCode() }
        }
        if (hadPlaintext || legacy != null) {
            save(hydrated)
        }
        return hydrated
    }

    fun save(state: DesktopState) {
        dataDir.mkdirs()
        chatsDir.mkdirs()

        val providerSecrets = state.providers.associate { DesktopSecrets.providerKey(it.id) to it.apiKey }
        val mcpSecrets = state.mcpServers.associate { DesktopSecrets.mcpKey(it.id) to it.apiKey }
        secrets.replaceNamespace(DesktopSecrets.PROVIDER_PREFIX, providerSecrets)
        secrets.replaceNamespace(DesktopSecrets.MCP_PREFIX, mcpSecrets)

        val liveIds = state.chats.map { it.id }.toSet()
        for (chat in state.chats) {
            val hash = chat.hashCode()
            if (savedChatHashes[chat.id] != hash || !chatFile(chat.id).exists()) {
                atomicWriteText(chatFile(chat.id), json.encodeToString(chat))
                savedChatHashes[chat.id] = hash
            }
        }
        val removedIds = savedChatHashes.keys.filter { it !in liveIds }
        removedIds.forEach { id ->
            chatFile(id).delete()
            savedChatHashes.remove(id)
        }

        val persisted = PersistedState(
            providers = state.providers.map { it.copy(apiKey = "") },
            mcpServers = state.mcpServers.map { it.copy(apiKey = "") },
            activeSelection = state.activeSelection,
            utilitySelection = state.utilitySelection,
            chatIndex = state.chats.map { ChatIndexEntry(it.id, it.title, it.updatedAt) },
            activeChatId = state.activeChatId,
            systemPrompt = state.systemPrompt,
            toolsEnabled = state.toolsEnabled,
            autoApproveTools = state.autoApproveTools,
            network = state.network,
            darkTheme = state.darkTheme,
        )
        atomicWriteText(stateFile, json.encodeToString(persisted))
    }

    private fun loadChat(chatId: String): DesktopChat? {
        val file = chatFile(chatId)
        if (!file.exists()) return null
        return runCatching { json.decodeFromString<DesktopChat>(file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    private fun chatFile(chatId: String): File {
        val safe = chatId.replace(SAFE_ID_REGEX, "_")
        return File(chatsDir, "$safe.json")
    }

    private fun atomicWriteText(target: File, content: String) {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        temp.writeText(content, Charsets.UTF_8)
        try {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun configPath(): String = stateFile.absolutePath

    companion object {
        private val SAFE_ID_REGEX = Regex("[^A-Za-z0-9_-]")

        fun defaultDataDir(): File {
            val home = System.getProperty("user.home").orEmpty()
            return if (DesktopPlatformInfo.isWindows) {
                val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
                if (appData != null) File(appData, "MD3Agent") else File(home, ".md3agent")
            } else {
                val xdg = System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }
                if (xdg != null) File(xdg, "md3agent") else File(home, ".config/md3agent")
            }
        }
    }
}
