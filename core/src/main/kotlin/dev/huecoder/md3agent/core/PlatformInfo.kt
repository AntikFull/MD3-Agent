package dev.huecoder.md3agent.core

interface PlatformInfo {
    fun deviceName(): String
    fun osVersion(): String
    fun batteryDescription(): String
}
