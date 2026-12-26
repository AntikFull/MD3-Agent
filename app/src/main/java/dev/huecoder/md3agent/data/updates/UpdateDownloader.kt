package dev.huecoder.md3agent.data.updates

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import dev.huecoder.md3agent.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

sealed interface UpdateDownload {
    data object Idle : UpdateDownload
    data class Running(val version: String, val percent: Int?) : UpdateDownload
    data class Failed(val version: String) : UpdateDownload
    data class Ready(val version: String, val file: File) : UpdateDownload
}

class UpdateDownloader(private val context: Context, private val scope: CoroutineScope, private val installedVersion: String) {
    private val manager = context.getSystemService(DownloadManager::class.java)
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow<UpdateDownload>(UpdateDownload.Idle)
    val state: StateFlow<UpdateDownload> = _state.asStateFlow()
    private var tracking: Job? = null

    init {
        resume()
    }

    fun start(offer: UpdateStatus.Available) {
        offer.apkUrl?.let { enqueue(offer.version, it, offer.apkSha256) }
    }

    fun retry() {
        val version = prefs.getString(KEY_VERSION, null) ?: return
        val url = prefs.getString(KEY_URL, null) ?: return
        val sha256 = prefs.getString(KEY_SHA256, null)
        enqueue(version, url, sha256)
    }

    fun close() {
        tracking?.cancel()
        forget()
        _state.value = UpdateDownload.Idle
    }

    fun install(file: File) {
        val intent = if (context.packageManager.canRequestPackageInstalls()) {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, APK_MIME).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
        }
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No activity available to install update", e)
        }
    }

    private fun enqueue(version: String, url: String, sha256: String?) {
        val uri = url.toUri()
        if (!isAllowedDownloadUrl(uri)) {
            Log.w(TAG, "Refusing untrusted update URL: $url")
            _state.value = UpdateDownload.Failed(version)
            return
        }
        tracking?.cancel()
        forget()
        fileFor(version).delete()
        val request = DownloadManager.Request(uri)
            .setTitle(context.getString(R.string.app_name))
            .setDescription(version)
            .setMimeType(APK_MIME)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(context, DIRECTORY, fileName(version))
        val id = manager.enqueue(request)
        prefs.edit().putLong(KEY_ID, id).putString(KEY_VERSION, version).putString(KEY_URL, url).apply {
            if (sha256 != null) putString(KEY_SHA256, sha256) else remove(KEY_SHA256)
        }.apply()
        track(id, version, sha256)
    }

    private fun resume() {
        val id = prefs.getLong(KEY_ID, NO_ID)
        val version = prefs.getString(KEY_VERSION, null)
        val sha256 = prefs.getString(KEY_SHA256, null)
        val stored = version?.let(AppVersion::parse)
        val installed = AppVersion.parse(installedVersion)
        if (id == NO_ID || version == null || stored == null || (installed != null && stored <= installed)) {
            forget()
            return
        }
        _state.value = UpdateDownload.Running(version, null)
        track(id, version, sha256)
    }

    private fun track(id: Long, version: String, expectedSha256: String?) {
        tracking?.cancel()
        tracking = scope.launch {
            while (true) {
                val next = query(id, version)
                if (next is UpdateDownload.Ready) {
                    val valid = withContext(Dispatchers.IO) { verifyFile(next.file, expectedSha256) }
                    if (!valid) {
                        Log.e(TAG, "Downloaded update failed integrity check, deleting file")
                        next.file.delete()
                        _state.value = UpdateDownload.Failed(version)
                    } else {
                        _state.value = next
                    }
                    break
                }
                _state.value = next
                if (next !is UpdateDownload.Running) break
                delay(POLL_MS)
            }
        }
    }

    private fun verifyFile(file: File, expectedSha256: String?): Boolean {
        if (!file.isFile || file.length() == 0L) return false
        if (expectedSha256.isNullOrBlank()) return true
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        return actual.equals(expectedSha256, ignoreCase = true)
    }

    private fun isAllowedDownloadUrl(uri: android.net.Uri): Boolean =
        uri.scheme.equals("https", ignoreCase = true) && uri.host?.let { host ->
            ALLOWED_HOSTS.any { host.equals(it, ignoreCase = true) || host.endsWith(".$it", ignoreCase = true) }
        } == true

    private fun query(id: Long, version: String): UpdateDownload {
        manager.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
            if (!cursor.moveToFirst()) return UpdateDownload.Failed(version)
            return when (cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                DownloadManager.STATUS_SUCCESSFUL -> UpdateDownload.Ready(version, fileFor(version))
                DownloadManager.STATUS_FAILED -> UpdateDownload.Failed(version)
                else -> {
                    val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    val done = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    UpdateDownload.Running(version, if (total > 0) (done * PERCENT / total).toInt() else null)
                }
            }
        }
        return UpdateDownload.Failed(version)
    }

    private fun forget() {
        prefs.getLong(KEY_ID, NO_ID).takeIf { it != NO_ID }?.let { manager.remove(it) }
        prefs.edit().clear().apply()
    }

    private fun fileName(version: String): String {
        val safe = version.replace(UNSAFE_FILE_CHARS, "_").take(MAX_VERSION_CHARS).ifEmpty { "update" }
        return "md3-agent-$safe.apk"
    }

    private fun fileFor(version: String) = File(context.getExternalFilesDir(DIRECTORY), fileName(version))

    private companion object {
        const val TAG = "UpdateDownloader"
        const val PREFS = "update_download"
        const val KEY_ID = "id"
        const val KEY_VERSION = "version"
        const val KEY_URL = "url"
        const val KEY_SHA256 = "sha256"
        const val NO_ID = -1L
        const val DIRECTORY = "updates"
        const val APK_MIME = "application/vnd.android.package-archive"
        const val POLL_MS = 1_000L
        const val PERCENT = 100
        const val MAX_VERSION_CHARS = 40
        val UNSAFE_FILE_CHARS = Regex("[^a-zA-Z0-9._-]+")
        val ALLOWED_HOSTS = listOf("github.com", "githubusercontent.com")
    }
}
