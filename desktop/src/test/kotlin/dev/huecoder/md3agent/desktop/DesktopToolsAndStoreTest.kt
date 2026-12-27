package dev.huecoder.md3agent.desktop

import dev.huecoder.md3agent.data.settings.McpServer
import dev.huecoder.md3agent.data.settings.ProviderProfile
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DesktopToolsAndStoreTest {
    @Test
    fun storePersistsPerChatFilesAndRedactsSecretsOutOfStateJson() {
        val dir = Files.createTempDirectory("md3agent-store-").toFile()
        try {
            val secretBackend = LocalAesSecretBackend(File(dir, "secrets.enc"), File(dir, ".secrets.key"))
            val secrets = DesktopSecrets(dir, secretBackend)
            val store = DesktopStore(dir, secrets)
            val chat1 = DesktopChat(id = "c1", title = "Smoke test", messages = listOf(DesktopMessage(role = "user", content = "UniqueMessageBody")))
            val chat2 = DesktopChat(id = "c2", title = "Second", messages = listOf(DesktopMessage(role = "user", content = "SecondBody")))
            val initial = DesktopState(
                providers = listOf(ProviderProfile(id = "p1", name = "Test", baseUrl = "https://example.com/v1", apiKey = "sk-super-secret-123")),
                mcpServers = listOf(McpServer(id = "m1", name = "MCP", url = "https://example.com/mcp", apiKey = "mcp-secret-456")),
                chats = listOf(chat1, chat2),
                darkTheme = false,
            )
            store.save(initial)

            val rawStateJson = File(dir, "state.json").readText(Charsets.UTF_8)
            assertFalse("state.json must not contain provider API key", rawStateJson.contains("sk-super-secret-123"))
            assertFalse("state.json must not contain MCP API key", rawStateJson.contains("mcp-secret-456"))
            assertFalse("state.json must only hold chatIndex, not full message bodies", rawStateJson.contains("UniqueMessageBody"))
            assertTrue("chat file c1.json should exist", File(dir, "chats/c1.json").exists())
            assertTrue("chat file c2.json should exist", File(dir, "chats/c2.json").exists())

            val rawEncrypted = File(dir, "secrets.enc").readText(Charsets.UTF_8)
            assertFalse("secrets.enc must not contain plaintext key", rawEncrypted.contains("sk-super-secret-123"))

            val reloadedStore = DesktopStore(dir, DesktopSecrets(dir, secretBackend))
            val loaded = reloadedStore.load()
            assertEquals("sk-super-secret-123", loaded.providers.single().apiKey)
            assertEquals("mcp-secret-456", loaded.mcpServers.single().apiKey)
            assertEquals(2, loaded.chats.size)
            assertEquals("UniqueMessageBody", loaded.chats.first { it.id == "c1" }.messages.single().content)
            assertFalse(loaded.darkTheme)

            // Deleting chat2 removes chats/c2.json.
            reloadedStore.save(loaded.copy(chats = listOf(chat1)))
            assertTrue(File(dir, "chats/c1.json").exists())
            assertFalse(File(dir, "chats/c2.json").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun storeMigratesLegacyMonolithicStateAndPlaintextKeys() {
        val dir = Files.createTempDirectory("md3agent-migrate-").toFile()
        try {
            File(dir, "state.json").writeText(
                """{"providers":[{"id":"legacy","name":"Legacy","baseUrl":"https://api.openai.com/v1","apiKey":"sk-legacy-999","format":"OPENAI"}],"chats":[{"id":"leg1","title":"Old","messages":[{"id":"m1","role":"user","content":"LegacyMsg"}]}]}""",
                Charsets.UTF_8,
            )
            val secretBackend = LocalAesSecretBackend(File(dir, "secrets.enc"), File(dir, ".secrets.key"))
            val store = DesktopStore(dir, DesktopSecrets(dir, secretBackend))
            val loaded = store.load()
            assertEquals("sk-legacy-999", loaded.providers.single().apiKey)
            assertEquals("LegacyMsg", loaded.chats.single().messages.single().content)

            val rewrittenJson = File(dir, "state.json").readText(Charsets.UTF_8)
            assertFalse("migrated state.json must redact legacy key", rewrittenJson.contains("sk-legacy-999"))
            assertFalse("migrated state.json must move messages to chats/", rewrittenJson.contains("LegacyMsg"))
            assertTrue("encrypted secrets file should be created", File(dir, "secrets.enc").exists())
            assertTrue("per-chat file should be created", File(dir, "chats/leg1.json").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun attachmentsEncodeImageAndTextFiles() {
        val dir = Files.createTempDirectory("md3agent-att-").toFile()
        try {
            val txt = File(dir, "note.txt").apply { writeText("hello attachment", Charsets.UTF_8) }
            val txtAtt = DesktopAttachment.fromFile(txt)
            assertFalse(txtAtt.isImage)
            val snippet = txtAtt.readTextSnippet()
            assertNotNull(snippet)
            assertTrue(snippet!!.contains("hello attachment"))
            assertTrue(snippet.contains("note.txt"))

            val png = File(dir, "pixel.png").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)) }
            val imgAtt = DesktopAttachment.fromFile(png)
            assertTrue(imgAtt.isImage)
            val dataUrl = imgAtt.toDataUrl()
            assertNotNull(dataUrl)
            assertTrue(dataUrl!!.startsWith("data:image/png;base64,"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fetchUrlBlocksLocalAndPrivateHosts() = runTest {
        val localhost = DesktopTools.execute("fetch_url", """{"url":"http://localhost:8080/secret"}""")
        assertTrue(localhost.isError)
        val loopback = DesktopTools.execute("fetch_url", """{"url":"http://127.0.0.1/admin"}""")
        assertTrue(loopback.isError)
        val privateIp = DesktopTools.execute("fetch_url", """{"url":"http://192.168.1.1/"}""")
        assertTrue(privateIp.isError)
        val badScheme = DesktopTools.execute("fetch_url", """{"url":"file:///etc/passwd"}""")
        assertTrue(badScheme.isError)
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
