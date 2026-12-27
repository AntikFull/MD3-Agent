package dev.huecoder.md3agent.desktop

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.awt.Dimension

fun main() = application {
    val controller = remember { DesktopAgentController() }
    DisposableEffect(Unit) {
        onDispose { controller.close() }
    }
    val windowState = rememberWindowState(width = 1160.dp, height = 780.dp)
    Window(
        onCloseRequest = ::exitApplication,
        title = "MD3 Agent Desktop",
        state = windowState,
    ) {
        window.minimumSize = Dimension(820, 560)
        DesktopApp(controller)
    }
}
