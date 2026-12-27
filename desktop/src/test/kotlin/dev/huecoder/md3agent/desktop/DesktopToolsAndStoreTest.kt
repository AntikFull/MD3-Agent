package dev.huecoder.md3agent.desktop

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class DesktopToolsAndStoreTest {
    @Test
    fun storePersistsAndReloadsStateAtomically() {
        val dir = Files.createTempDirectory("md3agent-store-").toFile()
        try {
            val store = DesktopStore(dir)
            val initial = DesktopState(
                chats = listOf(DesktopChat(title = "Smoke test", messages = listOf(DesktopMessage(role = "user", content = "Hello")))),
                darkTheme = false,
            )
            store.save(initial)
            val loaded = store.load()
            assertEquals("Smoke test", loaded.chats.single().title)
            assertEquals("Hello", loaded.chats.single().messages.single().content)
            assertFalse(loaded.darkTheme)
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
