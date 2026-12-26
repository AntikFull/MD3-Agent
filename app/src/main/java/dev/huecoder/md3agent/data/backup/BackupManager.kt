package dev.huecoder.md3agent.data.backup

import android.content.Context
import android.net.Uri
import dev.huecoder.md3agent.data.attachments.Attachment
import dev.huecoder.md3agent.data.attachments.AttachmentStore
import androidx.room.withTransaction
import dev.huecoder.md3agent.data.db.AppDatabase
import dev.huecoder.md3agent.data.db.ChatDao
import dev.huecoder.md3agent.data.db.ChatEntity
import dev.huecoder.md3agent.data.db.FolderDao
import dev.huecoder.md3agent.data.db.FolderEntity
import dev.huecoder.md3agent.data.db.MemoryDao
import dev.huecoder.md3agent.data.db.MemoryEntity
import dev.huecoder.md3agent.data.db.MessageDao
import dev.huecoder.md3agent.data.db.MessageEntity
import dev.huecoder.md3agent.data.settings.SettingsRepository
import dev.huecoder.md3agent.skills.SkillBundle
import dev.huecoder.md3agent.skills.SkillFrontmatter
import dev.huecoder.md3agent.skills.SkillStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable
data class ChatBundle(val chat: ChatEntity, val messages: List<MessageEntity>)

@Serializable
data class BackupFile(
    val app: String = APP,
    val format: Int = FORMAT,
    val secrets: Boolean = true,
    val folders: List<FolderEntity> = emptyList(),
    val chats: List<ChatBundle> = emptyList(),
    val memories: List<MemoryEntity> = emptyList(),
    val settings: Map<String, String>? = null,
) {
    companion object {
        const val APP = "md3-assistant"
        const val FORMAT = 1
    }
}

data class ExportOptions(
    val chats: Boolean = false,
    val memory: Boolean = false,
    val settings: Boolean = false,
    val skills: Boolean = false,
    val attachments: Boolean = false,
    val secrets: Boolean = false,
) {
    val archive: Boolean get() = (chats && attachments) || skills
}

data class Change(val added: Int = 0, val replaced: Int = 0, val same: Int = 0) {
    val total: Int get() = added + replaced
}

class BackupPlan internal constructor(
    val chats: Change,
    val memories: Change,
    val settings: Boolean,
    val attachments: Int,
    val skills: Int,
    val unreadable: Int,
    internal val content: BackupFile,
    internal val archives: List<Uri>,
) {
    val isEmpty: Boolean get() = chats.total == 0 && memories.total == 0 && !settings && attachments == 0 && skills == 0
}

class BackupException(message: String) : IOException(message)

class BackupManager(
    private val context: Context,
    private val chatDao: ChatDao,
    private val messageDao: MessageDao,
    private val folderDao: FolderDao,
    private val memoryDao: MemoryDao,
    private val settings: SettingsRepository,
    private val attachments: AttachmentStore,
    private val skills: SkillStore,
    private val database: AppDatabase? = null,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    suspend fun export(options: ExportOptions, output: OutputStream) = withContext(Dispatchers.IO) {
        val bundles = if (options.chats) chatDao.all().map { ChatBundle(it, messageDao.all(it.id)) } else emptyList()
        val file = BackupFile(
            secrets = options.secrets,
            folders = if (options.chats) folderDao.all() else emptyList(),
            chats = bundles,
            memories = if (options.memory) memoryDao.all().map { it.copy(embedding = null, embeddingModel = null) } else emptyList(),
            settings = if (options.settings) settings.snapshot().mapValues { (_, value) -> if (options.secrets) value else SecretFields.strip(value) } else null,
        )
        val text = json.encodeToString(BackupFile.serializer(), file).toByteArray()
        if (!options.archive) {
            output.write(text)
            return@withContext
        }
        val files = if (options.chats && options.attachments) attachmentFiles(bundles) else emptyList()
        val skillFiles = if (options.skills) skillFiles() else emptyList()
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry(BACKUP_JSON))
            zip.write(text)
            (files + skillFiles).forEach { (name, source) ->
                zip.putNextEntry(ZipEntry(name))
                source.inputStream().use { it.copyTo(zip) }
            }
        }
    }

    suspend fun inspect(uris: List<Uri>): BackupPlan = withContext(Dispatchers.IO) {
        val parsed = uris.map { runCatching { read(it) } }
        val readable = parsed.mapNotNull { it.getOrNull() }
        val chats = readable.flatMap { it.file.chats }.groupBy { it.chat.id }.map { (_, versions) -> versions.maxBy { it.chat.updatedAt } }
        val memories = readable.flatMap { it.file.memories }.groupBy { it.id }.map { (_, versions) -> versions.maxBy { it.updatedAt } }
        val folders = readable.flatMap { it.file.folders }.associateBy { it.id }.values.toList()
        val settingsFile = readable.lastOrNull { it.file.settings != null }?.file
        val existingChats = chatDao.all().associateBy { it.id }
        val existingMemories = memoryDao.all().associateBy { it.id }
        val freshChats = chats.filter { bundle -> existingChats[bundle.chat.id].let { it == null || it.updatedAt < bundle.chat.updatedAt } }
        val freshMemories = memories.filter { memory -> existingMemories[memory.id].let { it == null || it.updatedAt < memory.updatedAt } }
        BackupPlan(
            chats = change(chats.size, freshChats) { it.chat.id in existingChats },
            memories = change(memories.size, freshMemories) { it.id in existingMemories },
            settings = settingsFile != null,
            attachments = readable.sumOf { it.attachments },
            skills = readable.flatMap { it.skills }.toSet().size,
            unreadable = parsed.count { it.isFailure },
            content = BackupFile(
                secrets = settingsFile?.secrets ?: true,
                folders = folders,
                chats = freshChats,
                memories = freshMemories,
                settings = settingsFile?.settings,
            ),
            archives = uris.zip(parsed).filter { (_, result) -> result.getOrNull()?.archive == true }.map { it.first },
        )
    }

    suspend fun apply(plan: BackupPlan) = withContext(Dispatchers.IO) {
        suspend fun writeDb() {
            plan.content.folders.forEach { folderDao.upsert(it) }
            plan.content.chats.forEach { messageDao.replace(it.chat, it.messages) }
            plan.content.memories.forEach { memoryDao.upsert(it) }
        }
        if (database != null) database.withTransaction { writeDb() } else writeDb()
        plan.content.settings?.let { settings.restore(it, fillSecrets = !plan.content.secrets) }
        plan.archives.forEach(::copyFiles)
    }

    private suspend fun <T> change(total: Int, fresh: List<T>, existed: suspend (T) -> Boolean): Change {
        val replaced = fresh.count { existed(it) }
        return Change(added = fresh.size - replaced, replaced = replaced, same = total - fresh.size)
    }

    private fun attachmentFiles(bundles: List<ChatBundle>): List<Pair<String, File>> =
        bundles.flatMap { it.messages }.flatMap { Attachment.decode(it.attachmentsJson) }
            .distinctBy { it.id }
            .map { attachments.file(it) }
            .filter { it.isFile }
            .map { "$ATTACHMENTS_DIR${it.name}" to it }

    private fun skillFiles(): List<Pair<String, File>> =
        skills.skills.value.flatMap { skill -> skills.filesOf(skill.name).map { (path, file) -> "$SKILLS_DIR${skill.name}/$path" to file } }

    private fun read(uri: Uri): Parsed {
        val stream = context.contentResolver.openInputStream(uri) ?: throw BackupException("Could not open the file")
        return stream.use { raw ->
            val input = BufferedInputStream(raw)
            input.mark(ZIP_MAGIC.size)
            val head = ByteArray(ZIP_MAGIC.size).also { input.read(it) }
            input.reset()
            if (head.contentEquals(ZIP_MAGIC)) readZip(input) else Parsed(decode(readBounded(input, MAX_BACKUP_JSON_BYTES)), archive = false)
        }
    }

    private fun readZip(input: InputStream): Parsed {
        var file: BackupFile? = null
        var attachmentCount = 0
        val skillNames = mutableSetOf<String>()
        var totalBytes = 0L
        val zip = ZipInputStream(input)
        generateSequence { zip.nextEntry }.filterNot { it.isDirectory }.forEach { entry ->
            when {
                entry.name == BACKUP_JSON -> {
                    val bytes = readBounded(zip, MAX_BACKUP_JSON_BYTES)
                    totalBytes += bytes.size
                    check(totalBytes <= MAX_TOTAL_BACKUP_BYTES) { throw BackupException("Backup archive exceeds size limit") }
                    file = decode(bytes)
                }
                entry.name.startsWith(ATTACHMENTS_DIR) -> attachmentCount++
                entry.name.startsWith(SKILLS_DIR) -> skillNames += entry.name.removePrefix(SKILLS_DIR).substringBefore('/')
            }
        }
        return Parsed(file ?: throw BackupException("No backup data in the archive"), archive = true, attachments = attachmentCount, skills = skillNames)
    }

    private fun decode(bytes: ByteArray): BackupFile {
        val file = try {
            json.decodeFromString(BackupFile.serializer(), bytes.decodeToString())
        } catch (e: IllegalArgumentException) {
            throw BackupException("Not a backup file")
        }
        if (file.app != BackupFile.APP || file.format > BackupFile.FORMAT) throw BackupException("Not a backup file of this version")
        return file
    }

    private fun copyFiles(uri: Uri) {
        val stream = context.contentResolver.openInputStream(uri) ?: return
        val bundles = mutableMapOf<String, MutableMap<String, ByteArray>>()
        var totalBytes = 0L
        ZipInputStream(stream.buffered()).use { zip ->
            generateSequence { zip.nextEntry }.filterNot { it.isDirectory }.forEach { entry ->
                when {
                    entry.name.startsWith(ATTACHMENTS_DIR) -> totalBytes += copyAttachment(entry.name.removePrefix(ATTACHMENTS_DIR), zip, MAX_TOTAL_BACKUP_BYTES - totalBytes)
                    entry.name.startsWith(SKILLS_DIR) -> {
                        val relative = entry.name.removePrefix(SKILLS_DIR)
                        val name = relative.substringBefore('/')
                        if (SkillFrontmatter.isValidName(name) && relative.contains('/')) {
                            val bytes = readBounded(zip, MAX_SKILL_FILE_BYTES)
                            totalBytes += bytes.size
                            if (totalBytes > MAX_TOTAL_BACKUP_BYTES) throw BackupException("Backup archive exceeds size limit")
                            bundles.getOrPut(name) { mutableMapOf() }[relative.substringAfter('/')] = bytes
                        }
                    }
                }
            }
        }
        bundles.forEach { (name, files) -> skills.install(SkillBundle(name, name, "", files)) }
    }

    private fun copyAttachment(name: String, source: InputStream, remainingBytes: Long): Long {
        if (name.isEmpty() || '/' in name || '\\' in name || name == "." || name == "..") return 0L
        val target = File(attachments.directory, name)
        if (target.exists()) return 0L
        val limit = minOf(MAX_ATTACHMENT_BYTES, remainingBytes)
        if (limit <= 0L) throw BackupException("Backup archive exceeds size limit")
        var written = 0L
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        try {
            target.outputStream().use { out ->
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    written += read
                    if (written > limit) throw BackupException("Backup attachment exceeds size limit")
                    out.write(buffer, 0, read)
                }
            }
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
        return written
    }

    private fun readBounded(source: InputStream, limitBytes: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = source.read(buffer)
            if (read < 0) break
            total += read
            if (total > limitBytes) throw BackupException("Backup entry exceeds size limit")
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private class Parsed(
        val file: BackupFile,
        val archive: Boolean,
        val attachments: Int = 0,
        val skills: Set<String> = emptySet(),
    )

    private companion object {
        const val BACKUP_JSON = "backup.json"
        const val ATTACHMENTS_DIR = "attachments/"
        const val SKILLS_DIR = "skills/"
        const val MAX_BACKUP_JSON_BYTES = 64L * 1024L * 1024L
        const val MAX_SKILL_FILE_BYTES = 8L * 1024L * 1024L
        const val MAX_ATTACHMENT_BYTES = 64L * 1024L * 1024L
        const val MAX_TOTAL_BACKUP_BYTES = 512L * 1024L * 1024L
        val ZIP_MAGIC = byteArrayOf('P'.code.toByte(), 'K'.code.toByte())
    }
}
