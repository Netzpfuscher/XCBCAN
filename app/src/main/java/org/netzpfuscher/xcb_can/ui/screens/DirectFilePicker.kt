package org.netzpfuscher.xcb_can.ui.screens

import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import org.netzpfuscher.xcb_can.ui.components.XcbActionButton
import org.netzpfuscher.xcb_can.ui.formatBytes
import org.netzpfuscher.xcb_can.ui.theme.XcbColors

enum class DirectFileKind {
    DBC,
    ECU,
}

/**
 * Direct filesystem browser for head units whose DocumentsUI provider reports
 * large files as 0 B. It needs All files access and is the fallback of last
 * resort; USB and internal volumes are listed from StorageManager.
 */
@Composable
fun DirectFilePickerDialog(
    kind: DirectFileKind,
    allFilesAccess: Boolean,
    onDismiss: () -> Unit,
    onGrantAccess: () -> Unit,
    onSelect: (File) -> Unit,
) {
    val context = LocalContext.current
    val roots = remember {
        buildList {
            val primary = Environment.getExternalStorageDirectory()
            add("Internal" to primary)
            val download = File(primary, Environment.DIRECTORY_DOWNLOADS)
            if (download.isDirectory) add("Download" to download)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.getSystemService(StorageManager::class.java).storageVolumes.forEach { volume ->
                    val directory = volume.directory ?: return@forEach
                    if (directory.canonicalPath != primary.canonicalPath) {
                        add((volume.getDescription(context) ?: directory.name) to directory)
                    }
                }
            } else {
                File("/storage").listFiles()
                    ?.filter { it.isDirectory && !it.name.equals("emulated", true) && !it.name.equals("self", true) }
                    ?.forEach { add(it.name to it) }
            }
        }.distinctBy { it.second.canonicalPath }
    }
    val primary = roots.firstOrNull()?.second ?: Environment.getExternalStorageDirectory()
    val download = File(primary, Environment.DIRECTORY_DOWNLOADS)
    var current by remember { mutableStateOf(if (download.isDirectory) download else primary) }
    val extension = if (kind == DirectFileKind.ECU) "zip" else "dbc"
    val entries = remember(current, extension) {
        val children = runCatching { current.listFiles() }.getOrNull().orEmpty()
        children
            .filter { file ->
                file.isDirectory || (file.isFile && file.extension.equals(extension, ignoreCase = true))
            }
            .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (kind == DirectFileKind.ECU) "Select ecu.zip directly" else "Select DBC directly") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (!allFilesAccess && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Text(
                        "All files access is off. Direct browsing may list nothing on Android 11+.",
                        style = MaterialTheme.typography.bodySmall,
                        color = XcbColors.Warn,
                    )
                    Spacer(Modifier.height(6.dp))
                    XcbActionButton(
                        text = "Grant All files access",
                        outlined = true,
                        onClick = onGrantAccess,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                ) {
                    roots.forEach { (label, directory) ->
                        TextButton(onClick = { current = directory }) {
                            Text(label, maxLines = 1)
                        }
                    }
                }
                Text(
                    current.absolutePath,
                    style = MaterialTheme.typography.labelSmall,
                    color = XcbColors.TextDim,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(modifier = Modifier.fillMaxWidth()) {
                    TextButton(
                        onClick = { current.parentFile?.let { current = it } },
                        enabled = current.parentFile != null && current != primary,
                    ) { Text("Up") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                }
                if (entries.isEmpty()) {
                    Text(
                        "No ${if (kind == DirectFileKind.ECU) ".zip" else ".dbc"} files or folders here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = XcbColors.TextDim,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                        items(entries, key = { it.absolutePath }) { file ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (file.isDirectory) current = file else onSelect(file)
                                    }
                                    .padding(vertical = 9.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (file.isDirectory) "DIR  ${file.name}" else file.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (file.isFile) {
                                        Text(
                                            formatBytes(file.length()),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = XcbColors.TextDim,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}
