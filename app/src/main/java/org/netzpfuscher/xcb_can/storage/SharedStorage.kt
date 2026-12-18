package org.netzpfuscher.xcb_can.storage

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.annotation.RequiresApi
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.zip.ZipFile

/**
 * File-picker and shared-storage helpers. Imports come from a SAF URI, so no
 * broad storage permission is needed. Direct exports use MediaStore Downloads
 * on Android 10+; the "Save as…" path uses the system CreateDocument picker.
 */
object SharedStorage {
    const val DOWNLOAD_SUBFOLDER = "XCB CAN Studio"

    fun mimeType(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
        "json" -> "application/json"
        "txt" -> "text/plain"
        "zip" -> "application/zip"
        "log" -> "text/x-log"
        "asc" -> "text/x-asc"
        "candump" -> "text/x-candump"
        "blf" -> "application/x-blf"
        "trc" -> "application/x-trc"
        "dbc" -> "text/x-dbc"
        else -> "application/octet-stream"
    }

    fun safeFileName(raw: String?, fallback: String, requiredExtension: String? = null): String {
        val base = raw.orEmpty().replace('\\', '/').substringAfterLast('/').trim()
        val cleaned = buildString {
            for (char in base) {
                if (char.isISOControl() || char == '/' || char == '\\') append('_') else append(char)
            }
        }.trim().trimEnd('.').take(180)
        var name = cleaned.ifBlank { fallback }
        if (name == "." || name == "..") name = fallback
        if (requiredExtension != null && !name.endsWith(requiredExtension, ignoreCase = true)) {
            name += requiredExtension
        }
        return name
    }

    fun displayName(resolver: ContentResolver, uri: Uri): String? {
        return runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    fun copyUriToFile(resolver: ContentResolver, uri: Uri, target: File) {
        target.parentFile?.mkdirs()
        val input = resolver.openInputStream(uri) ?: error("The selected file cannot be opened")
        input.use { source ->
            target.outputStream().use { output -> source.copyTo(output) }
        }
    }

    fun copyFileToUri(resolver: ContentResolver, source: File, uri: Uri) {
        val output = resolver.openOutputStream(uri) ?: error("The selected destination cannot be opened")
        output.use { destination ->
            source.inputStream().use { input -> input.copyTo(destination) }
        }
    }

    fun validateDdt4allArchive(file: File) {
        if (!file.isFile || file.length() == 0L) error("The selected ECU archive is empty or unreadable")
        val entry = runCatching { ZipFile(file).use { zip -> zip.getEntry("db.json") } }
            .getOrElse { error("Not a valid ZIP archive: ${it.message}") }
        if (entry == null) error("Not a DDT4all archive: db.json is missing")
    }

    fun replaceFile(temp: File, target: File) {
        if (!temp.isFile) error("Temporary file is missing: ${temp.name}")
        target.parentFile?.mkdirs()
        try {
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun downloadsRelativePath(): String = Environment.DIRECTORY_DOWNLOADS + "/" + DOWNLOAD_SUBFOLDER

    /**
     * MediaStore Downloads is available from Android 10. The UI uses the SAF
     * "Save as…" chooser instead on older releases.
     */
    fun copyToDownloads(resolver: ContentResolver, source: File): Uri {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            error("Direct Download copy requires Android 10 or newer; use Save as…")
        }
        if (!source.isFile) error("File not found: ${source.name}")
        return copyToDownloadsQ(resolver, source)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun copyToDownloadsQ(resolver: ContentResolver, source: File): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, source.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType(source.name))
            put(MediaStore.MediaColumns.RELATIVE_PATH, downloadsRelativePath())
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val uri = resolver.insert(collection, values) ?: error("Android did not create a Downloads entry")
        try {
            val output = resolver.openOutputStream(uri) ?: error("Cannot open the new Downloads file")
            output.use { destination ->
                source.inputStream().use { input -> input.copyTo(destination) }
            }
            val complete = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, complete, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return uri
    }
}
