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
import java.util.UUID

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
        const val DEFAULT_CHAT_TITLE = "New chat"
    }
}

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
            You are MD3 Agent running on desktop (${DesktopPlatformInfo.osVersion()}).
            Be concise, practical, and accurate. Use local tools when they help verify facts or complete tasks.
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

    val secretBackendLabel: String get() = secrets.backendLabel

    fun load(): DesktopState {
        if (!stateFile.exists()) return DesktopState()
        val raw = runCatching {
            json.decodeFromString<DesktopState>(stateFile.readText(Charsets.UTF_8))
        }.getOrElse { return DesktopState() }

        // Migrate any legacy plaintext keys found in state.json into DesktopSecrets.
        val migrated = mutableMapOf<String, String>()
        var hadPlaintext = false
        raw.providers.forEach { p ->
            if (p.apiKey.isNotBlank()) {
                migrated[DesktopSecrets.providerKey(p.id)] = p.apiKey
                hadPlaintext = true
            }
        }
        raw.mcpServers.forEach { m ->
            if (m.apiKey.isNotBlank()) {
                migrated[DesktopSecrets.mcpKey(m.id)] = m.apiKey
                hadPlaintext = true
            }
        }
        if (migrated.isNotEmpty()) {
            secrets.putAll(migrated)
        }

        val hydrated = raw.copy(
            providers = raw.providers.map { p ->
                val storedKey = secrets.get(DesktopSecrets.providerKey(p.id))
                if (storedKey != null) p.copy(apiKey = storedKey) else p
            },
            mcpServers = raw.mcpServers.map { m ->
                val storedKey = secrets.get(DesktopSecrets.mcpKey(m.id))
                if (storedKey != null) m.copy(apiKey = storedKey) else m
            },
        )
        if (hadPlaintext) {
            save(hydrated)
        }
        return hydrated
    }

    fun save(state: DesktopState) {
        dataDir.mkdirs()
        val providerSecrets = state.providers.associate { DesktopSecrets.providerKey(it.id) to it.apiKey }
        val mcpSecrets = state.mcpServers.associate { DesktopSecrets.mcpKey(it.id) to it.apiKey }
        secrets.replaceNamespace(DesktopSecrets.PROVIDER_PREFIX, providerSecrets)
        secrets.replaceNamespace(DesktopSecrets.MCP_PREFIX, mcpSecrets)

        val redacted = state.copy(
            providers = state.providers.map { it.copy(apiKey = "") },
            mcpServers = state.mcpServers.map { it.copy(apiKey = "") },
        )
        val temp = File(dataDir, "state.json.tmp")
        temp.writeText(json.encodeToString(redacted), Charsets.UTF_8)
        try {
            Files.move(temp.toPath(), stateFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), stateFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun configPath(): String = stateFile.absolutePath

    companion object {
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
