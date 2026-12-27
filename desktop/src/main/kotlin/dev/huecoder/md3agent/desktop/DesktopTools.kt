package dev.huecoder.md3agent.desktop

import dev.huecoder.md3agent.llm.ToolSpec
import dev.huecoder.md3agent.tools.web.HtmlText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.InetAddress
import java.util.concurrent.TimeUnit

data class ToolExecutionResult(
    val output: String,
    val isError: Boolean,
)

object DesktopTools {
    private val json = Json { ignoreUnknownKeys = true }
    private const val MAX_OUTPUT_CHARS = 64 * 1024
    private const val MAX_READ_BYTES = 128 * 1024
    private const val MAX_FETCH_BYTES = 256 * 1024
    private const val MAX_DIR_ENTRIES = 200
    private const val DEFAULT_TIMEOUT_SEC = 60
    private const val MAX_TIMEOUT_SEC = 300
    private const val HTML_SNIFF_CHARS = 1024

    val specs: List<ToolSpec> = listOf(
        ToolSpec(
            name = "run_command",
            description = if (DesktopPlatformInfo.isWindows) {
                "Execute a PowerShell command on Windows and return combined stdout/stderr."
            } else {
                "Execute a shell command (/bin/sh -c) on Linux and return combined stdout/stderr."
            },
            parameters = schema("""{"type":"object","properties":{"command":{"type":"string","description":"Command to run"},"timeout_seconds":{"type":"integer","description":"Timeout in seconds (default 60, max 300)"}},"required":["command"]}"""),
        ),
        ToolSpec(
            name = "run_python",
            description = "Execute Python code using the local python3/python interpreter in an isolated subprocess.",
            parameters = schema("""{"type":"object","properties":{"code":{"type":"string","description":"Python source code"},"timeout_seconds":{"type":"integer","description":"Timeout in seconds (default 60, max 300)"}},"required":["code"]}"""),
        ),
        ToolSpec(
            name = "list_files",
            description = "List files and directories inside the given path (defaults to current working directory).",
            parameters = schema("""{"type":"object","properties":{"path":{"type":"string","description":"Directory path"}}}"""),
        ),
        ToolSpec(
            name = "read_file",
            description = "Read a UTF-8 text file (up to 128 KB).",
            parameters = schema("""{"type":"object","properties":{"path":{"type":"string","description":"File path"}},"required":["path"]}"""),
        ),
        ToolSpec(
            name = "write_file",
            description = "Create or overwrite a UTF-8 text file, creating parent directories if needed.",
            parameters = schema("""{"type":"object","properties":{"path":{"type":"string","description":"File path"},"content":{"type":"string","description":"UTF-8 text content"}},"required":["path","content"]}"""),
        ),
        ToolSpec(
            name = "fetch_url",
            description = "Fetch a public HTTP/HTTPS web page and return extracted text (HTML stripped, max 64 KB). Blocks localhost and private IPs.",
            parameters = schema("""{"type":"object","properties":{"url":{"type":"string","description":"Public http:// or https:// URL"}},"required":["url"]}"""),
        ),
    )

    private fun schema(raw: String): JsonObject = json.parseToJsonElement(raw).jsonObject

    val readOnlyNames: Set<String> = setOf("list_files", "read_file", "fetch_url")

    suspend fun execute(
        name: String,
        rawArguments: String,
        httpClientProvider: () -> OkHttpClient = { defaultHttpClient },
    ): ToolExecutionResult = withContext(Dispatchers.IO) {
        val args = runCatching { json.parseToJsonElement(rawArguments) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())
        runCatching {
            when (name) {
                "run_command" -> runCommand(
                    command = args.str("command") ?: return@withContext err("Missing required parameter: command"),
                    timeoutSec = (args.int("timeout_seconds") ?: DEFAULT_TIMEOUT_SEC).coerceIn(1, MAX_TIMEOUT_SEC),
                )
                "run_python" -> runPython(
                    code = args.str("code") ?: return@withContext err("Missing required parameter: code"),
                    timeoutSec = (args.int("timeout_seconds") ?: DEFAULT_TIMEOUT_SEC).coerceIn(1, MAX_TIMEOUT_SEC),
                )
                "list_files" -> listFiles(args.str("path").orEmpty().ifBlank { "." })
                "read_file" -> readFile(args.str("path") ?: return@withContext err("Missing required parameter: path"))
                "write_file" -> writeFile(
                    path = args.str("path") ?: return@withContext err("Missing required parameter: path"),
                    content = args.str("content") ?: return@withContext err("Missing required parameter: content"),
                )
                "fetch_url" -> fetchUrl(
                    rawUrl = args.str("url") ?: return@withContext err("Missing required parameter: url"),
                    client = httpClientProvider(),
                )
                else -> err("Unknown tool: $name")
            }
        }.getOrElse { ex ->
            err("${ex.javaClass.simpleName}: ${ex.message}")
        }
    }

    private fun fetchUrl(rawUrl: String, client: OkHttpClient): ToolExecutionResult {
        val url = rawUrl.trim().toHttpUrlOrNull()
            ?: return err("Invalid URL: $rawUrl")
        if (url.scheme != "http" && url.scheme != "https") {
            return err("Only http:// and https:// URLs are allowed")
        }
        val blockReason = checkPublicHost(url)
        if (blockReason != null) return err(blockReason)

        val request = Request.Builder()
            .url(url)
            .header("Accept", "text/html,text/plain;q=0.9,*/*;q=0.5")
            .header("User-Agent", "MD3-Agent-Desktop/0.9.11")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                return err("HTTP ${response.code}: ${response.message}")
            }
            val finalBlock = checkPublicHost(response.request.url)
            if (finalBlock != null) return err(finalBlock)

            val source = response.body.source()
            source.request(MAX_FETCH_BYTES.toLong())
            val bytes = source.buffer.readByteArray(minOf(source.buffer.size, MAX_FETCH_BYTES.toLong()))
            val body = String(bytes, Charsets.UTF_8)
            val head = body.trimStart().take(HTML_SNIFF_CHARS).lowercase()
            val isHtml = head.startsWith("<!doctype html") || head.startsWith("<html") || "<body" in head
            val text = if (isHtml) {
                val title = HtmlText.title(body)
                val doc = HtmlText.document(body)
                if (!title.isNullOrBlank()) "# $title\n\n$doc" else doc
            } else {
                body.trim()
            }
            val clipped = if (text.length > MAX_OUTPUT_CHARS) {
                text.take(MAX_OUTPUT_CHARS) + "\n... [truncated at $MAX_OUTPUT_CHARS chars]"
            } else {
                text
            }
            return ToolExecutionResult(clipped.ifBlank { "(empty page)" }, isError = false)
        }
    }

    internal fun checkPublicHost(url: HttpUrl): String? {
        val host = url.host
        if (host.equals("localhost", ignoreCase = true) || host.endsWith(".local", ignoreCase = true)) {
            return "Refusing to fetch local address: $host"
        }
        val addresses = runCatching { InetAddress.getAllByName(host) }.getOrNull().orEmpty()
        if (addresses.isEmpty()) return null
        for (addr in addresses) {
            if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress || addr.isAnyLocalAddress || addr.isMulticastAddress) {
                return "Refusing to fetch private or local address: $host (${addr.hostAddress})"
            }
        }
        return null
    }

    private fun runCommand(command: String, timeoutSec: Int): ToolExecutionResult {
        val cmd = if (DesktopPlatformInfo.isWindows) {
            listOf("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", command)
        } else {
            listOf("/bin/sh", "-c", command)
        }
        return runProcess(cmd, timeoutSec)
    }

    private fun runPython(code: String, timeoutSec: Int): ToolExecutionResult {
        val python = findPython() ?: return err("Python interpreter (python3/python) not found on PATH")
        val script = File.createTempFile("md3agent_", ".py")
        return try {
            script.writeText(code, Charsets.UTF_8)
            runProcess(listOf(python, script.absolutePath), timeoutSec)
        } finally {
            script.delete()
        }
    }

    private fun findPython(): String? {
        val candidates = if (DesktopPlatformInfo.isWindows) listOf("python", "python3", "py") else listOf("python3", "python")
        for (bin in candidates) {
            val ok = runCatching {
                val p = ProcessBuilder(bin, "--version").redirectErrorStream(true).start()
                p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0
            }.getOrDefault(false)
            if (ok) return bin
        }
        return null
    }

    private fun runProcess(command: List<String>, timeoutSec: Int): ToolExecutionResult {
        val process = ProcessBuilder(command)
            .redirectErrorStream(true)
            .start()
        val buffer = StringBuilder()
        var truncated = false
        val reader = Thread {
            process.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                val chunk = CharArray(4096)
                while (true) {
                    val n = r.read(chunk)
                    if (n <= 0) break
                    synchronized(buffer) {
                        val remaining = MAX_OUTPUT_CHARS - buffer.length
                        if (remaining > 0) {
                            buffer.append(chunk, 0, minOf(n, remaining))
                        } else {
                            truncated = true
                        }
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        val finished = process.waitFor(timeoutSec.toLong(), TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            reader.join(2000)
            return err(formatOutput(buffer, truncated) + "\n[Timed out after ${timeoutSec}s]")
        }
        reader.join(2000)
        val exitCode = process.exitValue()
        val body = formatOutput(buffer, truncated)
        val text = if (body.isBlank()) "(no output, exit code $exitCode)" else "$body\n[exit code $exitCode]"
        return ToolExecutionResult(text, isError = exitCode != 0)
    }

    private fun formatOutput(buffer: StringBuilder, truncated: Boolean): String = synchronized(buffer) {
        if (truncated) "${buffer}\n... [output truncated at $MAX_OUTPUT_CHARS chars]" else buffer.toString()
    }

    private fun listFiles(path: String): ToolExecutionResult {
        val dir = File(path)
        if (!dir.exists()) return err("Directory does not exist: ${dir.path}")
        if (!dir.isDirectory) return err("Not a directory: ${dir.path}")
        val entries = dir.listFiles()?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })).orEmpty()
        val shown = entries.take(MAX_DIR_ENTRIES).joinToString("\n") { f ->
            if (f.isDirectory) "[DIR]  ${f.name}" else "[FILE] ${f.name} (${f.length()} B)"
        }
        val extra = if (entries.size > MAX_DIR_ENTRIES) "\n... (${entries.size - MAX_DIR_ENTRIES} more)" else ""
        return ToolExecutionResult(if (shown.isEmpty()) "(empty directory)" else shown + extra, isError = false)
    }

    private fun readFile(path: String): ToolExecutionResult {
        val file = File(path)
        if (!file.exists()) return err("File does not exist: ${file.path}")
        if (!file.isFile) return err("Not a regular file: ${file.path}")
        val bytes = file.inputStream().use { input ->
            val out = ByteArray(minOf(file.length(), MAX_READ_BYTES.toLong()).toInt())
            var read = 0
            while (read < out.size) {
                val n = input.read(out, read, out.size - read)
                if (n <= 0) break
                read += n
            }
            out.copyOf(read)
        }
        val text = String(bytes, Charsets.UTF_8)
        val suffix = if (file.length() > MAX_READ_BYTES) "\n... [truncated at $MAX_READ_BYTES bytes]" else ""
        return ToolExecutionResult(text + suffix, isError = false)
    }

    private fun writeFile(path: String, content: String): ToolExecutionResult {
        val file = File(path)
        file.parentFile?.mkdirs()
        file.writeText(content, Charsets.UTF_8)
        return ToolExecutionResult("Wrote ${content.toByteArray(Charsets.UTF_8).size} bytes to ${file.path}", isError = false)
    }

    private fun err(message: String) = ToolExecutionResult(message, isError = true)

    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.intOrNull

    private val defaultHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
