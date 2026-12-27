package dev.huecoder.md3agent.desktop

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

interface SecretBackend {
    val label: String
    fun loadAll(): Map<String, String>
    fun saveAll(secrets: Map<String, String>)
}

class DesktopSecrets(
    private val dataDir: File = DesktopStore.defaultDataDir(),
    private val backend: SecretBackend = defaultBackend(dataDir),
) {
    private val lock = Any()
    private var cache: MutableMap<String, String>? = null

    val backendLabel: String get() = backend.label

    fun get(key: String): String? = synchronized(lock) {
        ensureLoaded()[key]
    }

    fun putAll(entries: Map<String, String>) = synchronized(lock) {
        val map = ensureLoaded()
        var changed = false
        for ((k, v) in entries) {
            if (v.isBlank()) {
                if (map.remove(k) != null) changed = true
            } else if (map[k] != v) {
                map[k] = v
                changed = true
            }
        }
        if (changed) {
            runCatching { backend.saveAll(map) }
        }
    }

    fun replaceNamespace(prefix: String, entries: Map<String, String>) = synchronized(lock) {
        val map = ensureLoaded()
        val removed = map.keys.filter { it.startsWith(prefix) && it !in entries.keys }
        var changed = removed.isNotEmpty()
        removed.forEach { map.remove(it) }
        for ((k, v) in entries) {
            if (v.isBlank()) {
                if (map.remove(k) != null) changed = true
            } else if (map[k] != v) {
                map[k] = v
                changed = true
            }
        }
        if (changed) {
            runCatching { backend.saveAll(map) }
        }
    }

    private fun ensureLoaded(): MutableMap<String, String> {
        cache?.let { return it }
        val loaded = runCatching { backend.loadAll() }.getOrDefault(emptyMap()).toMutableMap()
        cache = loaded
        return loaded
    }

    companion object {
        const val PROVIDER_PREFIX = "provider:"
        const val MCP_PREFIX = "mcp:"

        fun providerKey(id: String) = "$PROVIDER_PREFIX$id"
        fun mcpKey(id: String) = "$MCP_PREFIX$id"

        fun defaultBackend(dataDir: File): SecretBackend {
            if (DesktopPlatformInfo.isWindows) {
                return WindowsDpapiSecretBackend(File(dataDir, "secrets.dpapi"))
            }
            val hasSecretTool = runCatching {
                val p = ProcessBuilder("which", "secret-tool").redirectErrorStream(true).start()
                p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 0
            }.getOrDefault(false)
            return if (hasSecretTool) {
                LinuxSecretToolBackend()
            } else {
                LocalAesSecretBackend(File(dataDir, "secrets.enc"), File(dataDir, ".secrets.key"))
            }
        }
    }
}

internal val secretsJson = Json { ignoreUnknownKeys = true }

private fun atomicWriteBytes(target: File, bytes: ByteArray, ownerOnly: Boolean = false) {
    target.parentFile?.mkdirs()
    val tmp = File(target.parentFile, "${target.name}.tmp")
    tmp.writeBytes(bytes)
    if (ownerOnly) restrictPosixOwnerOnly(tmp)
    try {
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
    if (ownerOnly) restrictPosixOwnerOnly(target)
}

private fun restrictPosixOwnerOnly(file: File) {
    runCatching {
        Files.setPosixFilePermissions(
            file.toPath(),
            setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
        )
    }
}

class WindowsDpapiSecretBackend(private val file: File) : SecretBackend {
    override val label: String = "Windows DPAPI"

    override fun loadAll(): Map<String, String> {
        if (!file.exists()) return emptyMap()
        val encrypted = file.readText(Charsets.UTF_8).trim()
        if (encrypted.isEmpty()) return emptyMap()
        val script = """
            Add-Type -AssemblyName System.Security
            ${'$'}enc = [Convert]::FromBase64String([Console]::In.ReadToEnd().Trim())
            ${'$'}dec = [System.Security.Cryptography.ProtectedData]::Unprotect(${'$'}enc, ${'$'}null, [System.Security.Cryptography.DataProtectionScope]::CurrentUser)
            [Console]::Out.Write([Text.Encoding]::UTF8.GetString(${'$'}dec))
        """.trimIndent()
        val plain = runPowerShell(script, encrypted) ?: return emptyMap()
        return runCatching { secretsJson.decodeFromString<Map<String, String>>(plain) }.getOrDefault(emptyMap())
    }

    override fun saveAll(secrets: Map<String, String>) {
        if (secrets.isEmpty()) {
            file.delete()
            return
        }
        val plain = secretsJson.encodeToString(secrets)
        val script = """
            Add-Type -AssemblyName System.Security
            ${'$'}plain = [Text.Encoding]::UTF8.GetBytes([Console]::In.ReadToEnd())
            ${'$'}enc = [System.Security.Cryptography.ProtectedData]::Protect(${'$'}plain, ${'$'}null, [System.Security.Cryptography.DataProtectionScope]::CurrentUser)
            [Console]::Out.Write([Convert]::ToBase64String(${'$'}enc))
        """.trimIndent()
        val encoded = runPowerShell(script, plain) ?: error("Failed to protect secrets via Windows DPAPI")
        atomicWriteBytes(file, encoded.trim().toByteArray(Charsets.UTF_8))
    }

    private fun runPowerShell(script: String, stdin: String): String? = runCatching {
        val process = ProcessBuilder(
            "powershell.exe",
            "-NoProfile",
            "-NonInteractive",
            "-Command",
            script,
        ).redirectErrorStream(false).start()
        process.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(stdin) }
        val stdout = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val ok = process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0
        if (ok) stdout else null
    }.getOrNull()
}

class LinuxSecretToolBackend : SecretBackend {
    override val label: String = "libsecret (secret-tool)"

    override fun loadAll(): Map<String, String> = runCatching {
        val process = ProcessBuilder("secret-tool", "lookup", "service", SERVICE, "account", ACCOUNT)
            .redirectErrorStream(false)
            .start()
        val stdout = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
        if (process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0 && stdout.isNotEmpty()) {
            secretsJson.decodeFromString<Map<String, String>>(stdout)
        } else {
            emptyMap()
        }
    }.getOrDefault(emptyMap())

    override fun saveAll(secrets: Map<String, String>) {
        if (secrets.isEmpty()) {
            runCatching {
                val p = ProcessBuilder("secret-tool", "clear", "service", SERVICE, "account", ACCOUNT).start()
                p.waitFor(5, TimeUnit.SECONDS)
            }
            return
        }
        val payload = secretsJson.encodeToString(secrets)
        val process = ProcessBuilder(
            "secret-tool",
            "store",
            "--label=MD3 Agent API Keys",
            "service",
            SERVICE,
            "account",
            ACCOUNT,
        ).start()
        process.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(payload) }
        if (!process.waitFor(5, TimeUnit.SECONDS) || process.exitValue() != 0) {
            error("secret-tool store failed")
        }
    }

    private companion object {
        const val SERVICE = "dev.huecoder.md3agent.desktop"
        const val ACCOUNT = "secrets"
    }
}

class LocalAesSecretBackend(
    private val dataFile: File,
    private val keyFile: File,
) : SecretBackend {
    override val label: String = "AES-256-GCM (0600 keyfile)"

    override fun loadAll(): Map<String, String> {
        if (!dataFile.exists() || !keyFile.exists()) return emptyMap()
        val key = Base64.getDecoder().decode(keyFile.readText(Charsets.UTF_8).trim())
        val raw = Base64.getDecoder().decode(dataFile.readText(Charsets.UTF_8).trim())
        if (raw.size <= IV_BYTES) return emptyMap()
        val iv = raw.copyOfRange(0, IV_BYTES)
        val ct = raw.copyOfRange(IV_BYTES, raw.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        val plain = String(cipher.doFinal(ct), Charsets.UTF_8)
        return runCatching { secretsJson.decodeFromString<Map<String, String>>(plain) }.getOrDefault(emptyMap())
    }

    override fun saveAll(secrets: Map<String, String>) {
        if (secrets.isEmpty()) {
            dataFile.delete()
            return
        }
        val key = getOrCreateKey()
        val iv = ByteArray(IV_BYTES).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        val ct = cipher.doFinal(secretsJson.encodeToString(secrets).toByteArray(Charsets.UTF_8))
        val combined = iv + ct
        atomicWriteBytes(dataFile, Base64.getEncoder().encodeToString(combined).toByteArray(Charsets.UTF_8), ownerOnly = true)
    }

    private fun getOrCreateKey(): ByteArray {
        if (keyFile.exists()) {
            val decoded = runCatching { Base64.getDecoder().decode(keyFile.readText(Charsets.UTF_8).trim()) }.getOrNull()
            if (decoded != null && decoded.size == KEY_BYTES) return decoded
        }
        val key = ByteArray(KEY_BYTES).also { SecureRandom().nextBytes(it) }
        atomicWriteBytes(keyFile, Base64.getEncoder().encodeToString(key).toByteArray(Charsets.UTF_8), ownerOnly = true)
        return key
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_BYTES = 32
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
