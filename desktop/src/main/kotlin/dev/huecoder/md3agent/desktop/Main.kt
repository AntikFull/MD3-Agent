package dev.huecoder.md3agent.desktop

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.awt.Dimension
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant

private fun logCrash(thread: Thread, error: Throwable) {
    runCatching {
        val dir = DesktopStore.defaultDataDir().apply { mkdirs() }
        val log = File(dir, "desktop.log")
        val sw = StringWriter()
        error.printStackTrace(PrintWriter(sw))
        log.appendText("[${Instant.now()}] Uncaught on ${thread.name}:\n$sw\n")
    }
}

fun main() {
    Thread.setDefaultUncaughtExceptionHandler(::logCrash)
    application {
        val controller = remember { DesktopAgentController() }
        DisposableEffect(Unit) {
            onDispose { controller.close() }
        }
        val windowState = rememberWindowState(width = 1160.dp, height = 780.dp)
        Window(
            onCloseRequest = ::exitApplication,
            title = "MD3 Agent Desktop 0.9.13",
            state = windowState,
        ) {
            window.minimumSize = Dimension(820, 560)
            DesktopApp(controller)
        }
    }
}
