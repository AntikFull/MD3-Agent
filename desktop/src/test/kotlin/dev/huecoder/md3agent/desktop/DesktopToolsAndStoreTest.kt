package dev.huecoder.md3agent.desktop

import dev.huecoder.md3agent.data.settings.McpServer
import dev.huecoder.md3agent.data.settings.ProviderProfile
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DesktopToolsAndStoreTest {
    @Test
    fun storePersistsAndRedactsSecretsOutOfStateJson() {
        val dir = Files.createTempDirectory("md3agent-store-").toFile()
        try {
            val secretBackend = LocalAesSecretBackend(File(dir, "secrets.enc"), File(dir, ".secrets.key"))
            val secrets = DesktopSecrets(dir, secretBackend)
            val store = DesktopStore(dir, secrets)
            val initial = DesktopState(
                providers = listOf(ProviderProfile(id = "p1", name = "Test", baseUrl = "https://example.com/v1", apiKey = "sk-super-secret-123")),
                mcpServers = listOf(McpServer(id = "m1", name = "MCP", url = "https://example.com/mcp", apiKey = "mcp-secret-456")),
                chats = listOf(DesktopChat(title = "Smoke test", messages = listOf(DesktopMessage(role = "user", content = "Hello")))),
                darkTheme = false,
            )
            store.save(initial)

            val rawStateJson = File(dir, "state.json").readText(Charsets.UTF_8)
            assertFalse("state.json must not contain provider API key", rawStateJson.contains("sk-super-secret-123"))
            assertFalse("state.json must not contain MCP API key", rawStateJson.contains("mcp-secret-456"))

            val rawEncrypted = File(dir, "secrets.enc").readText(Charsets.UTF_8)
            assertFalse("secrets.enc must not contain plaintext key", rawEncrypted.contains("sk-super-secret-123"))

            val reloadedStore = DesktopStore(dir, DesktopSecrets(dir, secretBackend))
            val loaded = reloadedStore.load()
            assertEquals("sk-super-secret-123", loaded.providers.single().apiKey)
            assertEquals("mcp-secret-456", loaded.mcpServers.single().apiKey)
            assertEquals("Smoke test", loaded.chats.single().title)
            assertEquals("Hello", loaded.chats.single().messages.single().content)
            assertFalse(loaded.darkTheme)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun storeMigratesLegacyPlaintextKeysFromStateJson() {
        val dir = Files.createTempDirectory("md3agent-migrate-").toFile()
        try {
            File(dir, "state.json").writeText(
                """{"providers":[{"id":"legacy","name":"Legacy","baseUrl":"https://api.openai.com/v1","apiKey":"sk-legacy-999","format":"OPENAI"}]}""",
                Charsets.UTF_8,
            )
            val secretBackend = LocalAesSecretBackend(File(dir, "secrets.enc"), File(dir, ".secrets.key"))
            val store = DesktopStore(dir, DesktopSecrets(dir, secretBackend))
            val loaded = store.load()
            assertEquals("sk-legacy-999", loaded.providers.single().apiKey)

            val rewrittenJson = File(dir, "state.json").readText(Charsets.UTF_8)
            assertFalse("migrated state.json must redact legacy key", rewrittenJson.contains("sk-legacy-999"))
            assertTrue("encrypted secrets file should be created", File(dir, "secrets.enc").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fileAndCommandToolsWorkEndToEnd() = runTest {
        val dir = Files.createTempDirectory("md3agent-tools-").toFile()
        try {
            val target = dir.resolve("hello.txt")
            val writeRes = DesktopTools.execute(
                "write_file",
                """{"path":"${target.absolutePath.replace("\\", "\\\\")}","content":"md3-ok"}""",
            )
            assertFalse(writeRes.isError)

            val readRes = DesktopTools.execute(
                "read_file",
                """{"path":"${target.absolutePath.replace("\\", "\\\\")}"}""",
            )
            assertFalse(readRes.isError)
            assertEquals("md3-ok", readRes.output)

            val listRes = DesktopTools.execute(
                "list_files",
                """{"path":"${dir.absolutePath.replace("\\", "\\\\")}"}""",
            )
            assertFalse(listRes.isError)
            assertTrue(listRes.output.contains("hello.txt"))

            val cmdRes = DesktopTools.execute(
                "run_command",
                """{"command":"echo desktop-tool-ok"}""",
            )
            assertFalse(cmdRes.isError)
            assertTrue(cmdRes.output.contains("desktop-tool-ok"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
