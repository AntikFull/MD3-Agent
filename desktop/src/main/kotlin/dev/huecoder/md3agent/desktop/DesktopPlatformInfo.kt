package dev.huecoder.md3agent.desktop

import dev.huecoder.md3agent.core.PlatformInfo
import java.net.InetAddress

object DesktopPlatformInfo : PlatformInfo {
    override fun deviceName(): String = runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("desktop")

    override fun osVersion(): String =
        "${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")})"

    override fun batteryDescription(): String = "AC / Desktop"

    val isWindows: Boolean
        get() = System.getProperty("os.name").orEmpty().lowercase().contains("win")
}
