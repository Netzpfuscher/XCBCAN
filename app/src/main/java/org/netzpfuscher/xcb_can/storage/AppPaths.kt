package org.netzpfuscher.xcb_can.storage

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class FileEntry(
    val name: String,
    val path: String,
    val sizeBytes: Long,
    val modifiedEpochSec: Long,
    val kind: Kind,
) {
    enum class Kind { TRACE, DBC, BACKUP, OTHER }
}

data class PathSummary(
    val root: String,
    val external: Boolean,
    val ecuZip: String,
    val ecuZipPresent: Boolean,
    val ecuZipBytes: Long,
    val expectedDbc: String,
    val expectedDbcPresent: Boolean,
    val workspace: String,
    val backupDir: String,
    val layoutsFile: String,
    val markerPresetsFile: String,
    val shortcutsFile: String,
)

/**
 * All user-serviceable data lives outside the APK under the app-specific
 * external files directory, which is reachable with adb without broad storage
 * permissions. No DBC or ECU archive is bundled.
 */
class AppPaths(context: Context) {
    private val context = context.applicationContext
    private val externalBase: File? = context.getExternalFilesDir(null)
    val root: File = File(externalBase ?: context.filesDir, "xcb")
    val workspace: File = File(root, "workspace")
    val backupDir: File = File(workspace, "ecu-backups")
    val layoutsFile: File = File(root, "xcb-layouts.json")
    val markerPresetsFile: File = File(root, "xcb-marker-presets.json")
    val shortcutsFile: File = File(root, "xcb-shortcuts.json")
    val ecuZip: File = File(root, "ecu.zip")
    val expectedDbc: File = File(root, "megane-etech-xcb.dbc")

    val isExternal: Boolean
        get() = externalBase != null && root.absolutePath.startsWith(externalBase.absolutePath)

    init {
        ensureDirectories()
    }

    fun ensureDirectories() {
        runCatching { root.mkdirs() }
        runCatching { workspace.mkdirs() }
        runCatching { backupDir.mkdirs() }
    }

    fun dbcFiles(): List<File> {
        val candidates = (root.listFiles()?.toList().orEmpty() + workspace.listFiles()?.toList().orEmpty())
            .filter { it.isFile && it.extension.equals("dbc", ignoreCase = true) }
            .distinctBy { it.absolutePath }
        return candidates.sortedWith(compareBy<File> { it.name != expectedDbc.name }.thenBy { it.name.lowercase() })
    }

    fun defaultDbc(): File? =
        expectedDbc.takeIf { it.isFile } ?: dbcFiles().firstOrNull()

    fun traceFiles(): List<File> =
        workspace.listFiles()
            ?.filter { it.isFile && it.extension.lowercase(Locale.US) in setOf("blf", "asc", "candump", "log", "trc") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()

    fun traceEntries(): List<FileEntry> = traceFiles().map { it.toEntry(FileEntry.Kind.TRACE) }

    fun backupFiles(): List<File> =
        backupDir.listFiles()
            ?.filter { it.isFile }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()

    fun backupEntries(): List<FileEntry> = backupFiles().map { it.toEntry(FileEntry.Kind.BACKUP) }

    fun dbcEntries(): List<FileEntry> = dbcFiles().map { it.toEntry(FileEntry.Kind.DBC) }

    fun summary(): PathSummary = PathSummary(
        root = root.absolutePath,
        external = isExternal,
        ecuZip = ecuZip.absolutePath,
        ecuZipPresent = ecuZip.isFile,
        ecuZipBytes = ecuZip.length(),
        expectedDbc = expectedDbc.absolutePath,
        expectedDbcPresent = expectedDbc.isFile,
        workspace = workspace.absolutePath,
        backupDir = backupDir.absolutePath,
        layoutsFile = layoutsFile.absolutePath,
        markerPresetsFile = markerPresetsFile.absolutePath,
        shortcutsFile = shortcutsFile.absolutePath,
    )

    fun adbCommands(): String = buildString {
        appendLine("adb shell mkdir -p ${shellQuote(root.absolutePath)}")
        appendLine("adb push ecu.zip ${shellQuote(ecuZip.absolutePath)}")
        appendLine("adb push megane-etech-xcb.dbc ${shellQuote(expectedDbc.absolutePath)}")
        appendLine("adb push my-log.candump ${shellQuote(workspace.absolutePath)}/")
    }

    private fun File.toEntry(kind: FileEntry.Kind) = FileEntry(
        name = name,
        path = absolutePath,
        sizeBytes = length(),
        modifiedEpochSec = lastModified() / 1000,
        kind = kind,
    )

    private fun shellQuote(path: String): String = "'" + path.replace("'", "'\\''") + "'"

    fun defaultRecordingName(extension: String): String =
        "live_${SimpleDateFormat("yyyy-MM-dd'T'HH-mm-ss", Locale.US).format(Date())}.$extension"
}
