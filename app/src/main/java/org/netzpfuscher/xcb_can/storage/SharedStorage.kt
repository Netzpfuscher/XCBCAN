package org.netzpfuscher.xcb_can.storage

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.annotation.RequiresApi
import java.io.File
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.zip.ZipFile

/**
 * File-picker and shared-storage helpers. Imports normally come from a SAF
 * URI, so no broad storage permission is needed. Optional direct storage
 * access enables the fallback for head-unit providers that report large
 * Download/USB files as 0 B. Direct exports use MediaStore Downloads on
 * Android 10+; "Save as…" uses CreateDocument with a direct fallback.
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

    fun hasAllFilesAccess(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            Environment.isExternalStorageManager()

    fun hasDirectStorageAccess(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // "All files access" is the strong grant. On some AAOS builds the
            // Settings UI only exposes Files and media (READ_EXTERNAL_STORAGE);
            // accept that as well and additionally try MediaStore paths.
            val read = context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
            return Environment.isExternalStorageManager() || read
        }
        val read = context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
        val write = Build.VERSION.SDK_INT > Build.VERSION_CODES.Q ||
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
        return read && write
    }

    /** Settings page for Android 11+'s "All files access" grant. */
    fun allFilesAccessSettingsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        )

    /**
     * Copy a SAF document into a local temp file. Some head-unit
     * DocumentsUI providers report a large Download/USB file as 0 B and
     * return an empty stream even though the file manager sees the real
     * content. When that happens, and the user has granted direct storage
     * access, resolve the document id back to its filesystem path and copy
     * the bytes directly.
     */
    fun copyUriToFile(context: Context, uri: Uri, target: File) {
        target.parentFile?.mkdirs()
        val resolver = context.contentResolver
        var failure: Throwable? = null
        val safCopied = runCatching {
            val input = openUriInput(resolver, uri)
                ?: error("The selected file cannot be opened")
            input.use { source ->
                target.outputStream().use { output -> source.copyTo(output) }
            }
        }.onFailure { failure = it }.isSuccess
        if (safCopied && target.length() > 0L) return
        target.delete()
        val direct = resolveDirectFile(context, uri)
        if (direct != null) {
            val directCopied = runCatching {
                direct.inputStream().use { source ->
                    target.outputStream().use { output -> source.copyTo(output) }
                }
            }.onFailure { failure = it }.isSuccess
            if (directCopied && target.length() > 0L) return
        }
        target.delete()
        val name = displayName(resolver, uri)
        if (!name.isNullOrBlank()) {
            val mediaCopied = runCatching {
                val input = openMediaStoreInput(context, name)
                    ?: error("The file was not found in MediaStore")
                input.use { source ->
                    target.outputStream().use { output -> source.copyTo(output) }
                }
            }.onFailure { failure = it }.isSuccess
            if (mediaCopied && target.length() > 0L) return
        }
        target.delete()
        val detail = failure?.message?.takeIf { it.isNotBlank() }
        error(
            "The selected file could not be read" +
                (detail?.let { ": $it" } ?: "") +
                ". If the system picker shows 0 B for a large Download/USB file, " +
                "grant All files access in Files & data and try again."
        )
    }

    fun copyLocalFile(source: File, target: File) {
        if (!source.isFile) error("The selected file no longer exists")
        target.parentFile?.mkdirs()
        source.inputStream().use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
    }

    fun copyFileToUri(context: Context, source: File, uri: Uri) {
        val resolver = context.contentResolver
        var failure: Throwable? = null
        val safCopied = runCatching {
            val output = resolver.openOutputStream(uri)
                ?: error("The selected destination cannot be opened")
            output.use { destination ->
                source.inputStream().use { input -> input.copyTo(destination) }
            }
        }.onFailure { failure = it }.isSuccess
        if (safCopied) {
            val direct = runCatching { resolveDirectPath(context, uri) }.getOrNull()
            if (direct == null || direct.length() >= source.length()) return
        }
        val direct = runCatching { resolveDirectPath(context, uri) }.getOrNull()
        if (direct != null) {
            val directCopied = runCatching {
                direct.parentFile?.mkdirs()
                direct.outputStream().use { destination ->
                    source.inputStream().use { input -> input.copyTo(destination) }
                }
            }.onFailure { failure = it }.isSuccess
            if (directCopied) return
        }
        val detail = failure?.message?.takeIf { it.isNotBlank() }
        error(
            "The selected destination could not be written" +
                (detail?.let { ": $it" } ?: "") +
                ". Grant All files access for direct USB/Download writes, or choose another folder."
        )
    }

    private fun openUriInput(resolver: ContentResolver, uri: Uri): InputStream? {
        runCatching { resolver.openInputStream(uri) }.getOrNull()?.let { return it }
        return runCatching {
            resolver.openAssetFileDescriptor(uri, "r")?.createInputStream()
        }.getOrNull()
    }

    private fun openMediaStoreInput(context: Context, name: String): InputStream? {
        val collections = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Downloads.EXTERNAL_CONTENT_URI)
                add(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL))
            } else {
                add(MediaStore.Files.getContentUri("external"))
            }
        }
        for (collection in collections) {
            val cursor = runCatching {
                context.contentResolver.query(
                    collection,
                    arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns.DISPLAY_NAME}=?",
                    arrayOf(name),
                    null,
                )
            }.getOrNull() ?: continue
            cursor.use {
                while (it.moveToNext()) {
                    val uri = ContentUris.withAppendedId(collection, it.getLong(0))
                    val input = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
                    if (input != null) return input
                }
            }
        }
        return null
    }

    private fun resolveDirectFile(context: Context, uri: Uri): File? {
        val direct = runCatching { resolveDirectPath(context, uri) }.getOrNull()
        if (direct != null && direct.isFile && direct.canRead() && direct.length() > 0L) return direct
        val name = displayName(context.contentResolver, uri)
        if (name.isNullOrBlank()) return null
        return findDirectFile(context, name)
    }

    private fun resolveDirectPath(context: Context, uri: Uri): File? {
        if (uri.scheme == ContentResolver.SCHEME_FILE) {
            return uri.path?.takeIf { it.isNotBlank() }?.let(::File)
        }
        val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
        return when (uri.authority) {
            "com.android.externalstorage.documents" -> externalStorageDocumentFile(context, id)
            "com.android.providers.downloads.documents" -> downloadsDocumentFile(context, id)
            "com.android.providers.media.documents" -> mediaDocumentFile(context, id)
            else -> null
        }
    }

    private fun externalStorageDocumentFile(context: Context, id: String): File? {
        val target = parseExternalStorageDocumentId(id) ?: return null
        target.absolute?.let { return File(it) }
        val volume = target.volume ?: return null
        val relative = target.relative ?: return null
        val root = storageRoot(context, volume) ?: return null
        val rootPath = runCatching { root.canonicalFile }.getOrNull() ?: return null
        val candidate = runCatching { File(root, relative).canonicalFile }.getOrNull() ?: return null
        if (candidate.path != rootPath.path && !candidate.path.startsWith(rootPath.path + File.separator)) return null
        return candidate
    }

    private fun downloadsDocumentFile(context: Context, id: String): File? {
        val target = parseDownloadDocumentId(id) ?: return null
        target.absolute?.let { return File(it) }
        val mediaId = target.mediaId ?: return null
        return mediaStoreDocumentFile(context, mediaId)
    }

    private fun mediaDocumentFile(context: Context, id: String): File? {
        if (!id.startsWith("msf:")) return null
        val target = parseDownloadDocumentId(id) ?: return null
        val mediaId = target.mediaId ?: return null
        return mediaStoreDocumentFile(context, mediaId)
    }

    internal data class DirectStorageTarget(
        val absolute: String? = null,
        val volume: String? = null,
        val relative: String? = null,
        val mediaId: Long? = null,
    )

    internal fun parseExternalStorageDocumentId(id: String): DirectStorageTarget? {
        if (id.startsWith("raw:")) {
            val path = id.removePrefix("raw:").takeIf { it.isNotBlank() } ?: return null
            return DirectStorageTarget(absolute = path)
        }
        val volume = id.substringBefore(":", "")
        val relative = id.substringAfter(":", "")
        if (volume.isBlank() || relative.isBlank()) return null
        return DirectStorageTarget(volume = volume, relative = relative)
    }

    internal fun parseDownloadDocumentId(id: String): DirectStorageTarget? {
        if (id.startsWith("raw:")) {
            val path = id.removePrefix("raw:").takeIf { it.isNotBlank() } ?: return null
            return DirectStorageTarget(absolute = path)
        }
        if (!id.startsWith("msf:")) return null
        val mediaId = id.removePrefix("msf:").toLongOrNull() ?: return null
        return DirectStorageTarget(mediaId = mediaId)
    }

    private fun mediaStoreDocumentFile(context: Context, mediaId: Long): File? {
        val columns = mutableListOf(
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.DISPLAY_NAME,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            columns.add(MediaStore.MediaColumns.RELATIVE_PATH)
        }
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Files.getContentUri("external")
        }
        var resolved: File? = null
        context.contentResolver.query(
            collection,
            columns.toTypedArray(),
            "${MediaStore.MediaColumns._ID}=?",
            arrayOf(mediaId.toString()),
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val data = cursor.getString(0)
                if (!data.isNullOrBlank()) {
                    resolved = File(data)
                } else {
                    val name = cursor.getString(1)
                    val relative = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) cursor.getString(2) else null
                    if (!name.isNullOrBlank() && relative != null) {
                        resolved = File(Environment.getExternalStorageDirectory(), relative + name)
                    }
                }
            }
        }
        return resolved
    }

    private fun storageRoot(context: Context, volume: String): File? {
        if (volume.equals("primary", ignoreCase = true)) return Environment.getExternalStorageDirectory()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val manager = context.getSystemService(StorageManager::class.java)
            manager.storageVolumes.forEach { storage ->
                val directory = storage.directory ?: return@forEach
                if (storage.uuid.equals(volume, ignoreCase = true) ||
                    directory.name.equals(volume, ignoreCase = true)
                ) {
                    return directory
                }
            }
        }
        return File("/storage", volume).takeIf { it.isDirectory }
    }

    private fun findDirectFile(context: Context, name: String): File? {
        val roots = mutableListOf(Environment.getExternalStorageDirectory())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.getSystemService(StorageManager::class.java).storageVolumes.forEach { volume ->
                volume.directory?.let { roots.add(it) }
            }
        }
        val seen = mutableSetOf<String>()
        for (root in roots) {
            val canonicalRoot = runCatching { root.canonicalPath }.getOrNull() ?: continue
            if (!seen.add(canonicalRoot) || !root.isDirectory) continue
            val queue = ArrayDeque<Pair<File, Int>>()
            queue.add(root to 0)
            while (queue.isNotEmpty()) {
                val (directory, depth) = queue.removeFirst()
                val candidate = File(directory, name)
                if (candidate.isFile && candidate.canRead() && candidate.length() > 0L) return candidate
                if (depth >= 3) continue
                directory.listFiles()?.forEach { child ->
                    if (child.isDirectory && !child.isHidden &&
                        !child.name.equals("Android", ignoreCase = true) &&
                        child.canRead()
                    ) {
                        queue.add(child to depth + 1)
                    }
                }
            }
        }
        return null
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
