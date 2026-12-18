package org.netzpfuscher.xcb_can.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import org.netzpfuscher.xcb_can.storage.FileEntry
import org.netzpfuscher.xcb_can.storage.SavedLayout
import org.netzpfuscher.xcb_can.storage.SharedStorage
import org.netzpfuscher.xcb_can.storage.SignalCardMode
import org.netzpfuscher.xcb_can.ui.AppUiState
import org.netzpfuscher.xcb_can.ui.AppViewModel
import org.netzpfuscher.xcb_can.ui.Destination
import org.netzpfuscher.xcb_can.ui.components.KeyValueRow
import org.netzpfuscher.xcb_can.ui.components.SectionCard
import org.netzpfuscher.xcb_can.ui.components.StatusPill
import org.netzpfuscher.xcb_can.ui.components.XcbActionButton
import org.netzpfuscher.xcb_can.ui.components.XcbScreenColumn
import org.netzpfuscher.xcb_can.ui.components.XcbSwitchRow
import org.netzpfuscher.xcb_can.ui.formatBytes
import org.netzpfuscher.xcb_can.ui.formatDate
import org.netzpfuscher.xcb_can.ui.formatDuration
import org.netzpfuscher.xcb_can.ui.theme.XcbColors

@Composable
fun FilesScreen(state: AppUiState, viewModel: AppViewModel) {
    val update = state.dbcUpdate
    val context = LocalContext.current
    var showSaveLayout by rememberSaveable { mutableStateOf(false) }
    var pendingTraceDelete by remember { mutableStateOf<FileEntry?>(null) }
    var pendingBackupDelete by remember { mutableStateOf<FileEntry?>(null) }
    var pendingLayoutDelete by remember { mutableStateOf<SavedLayout?>(null) }
    var pendingExport by remember { mutableStateOf<FileEntry?>(null) }
    var directPickerKind by remember { mutableStateOf<DirectFileKind?>(null) }
    val dbcPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importDbcFromUri(uri)
    }
    val ecuPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importEcuArchiveFromUri(uri)
    }
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val pending = pendingExport
        pendingExport = null
        if (uri != null && pending != null) viewModel.saveFileToUri(pending.path, uri)
    }
    val allFilesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { viewModel.refreshStorageAccess() }
    val legacyStorageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { viewModel.refreshStorageAccess() }
    val requestReadStorageAccess: () -> Unit = {
        legacyStorageLauncher.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE))
    }
    val requestStorageAccess: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val packageUri = Uri.parse("package:${context.packageName}")
            val launched = runCatching {
                allFilesLauncher.launch(SharedStorage.allFilesAccessSettingsIntent(context))
            }.isSuccess || runCatching {
                allFilesLauncher.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }.isSuccess || runCatching {
                allFilesLauncher.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))
            }.isSuccess
            // A head unit without an All-files-access settings page falls back
            // to the normal app-details page, where Permissions is reachable.
            if (!launched) {
                viewModel.refreshStorageAccess()
            }
        } else {
            legacyStorageLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                )
            )
        }
    }
    LaunchedEffect(Unit) { viewModel.refreshWorkspace() }
    XcbScreenColumn {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Import files, manage DBC and traces, and export backups/logs.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = XcbColors.TextDim,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            XcbActionButton(
                text = "Refresh",
                outlined = true,
                onClick = { viewModel.refreshWorkspace() },
            )
        }

        FileExplorerSection(
            state = state,
            onBrowseDbc = { dbcPicker.launch(arrayOf("*/*")) },
            onBrowseEcuArchive = { ecuPicker.launch(arrayOf("*/*")) },
            onRequestStorageAccess = requestStorageAccess,
            onRequestReadStorageAccess = requestReadStorageAccess,
            onBrowseDirectDbc = { directPickerKind = DirectFileKind.DBC },
            onBrowseDirectEcu = { directPickerKind = DirectFileKind.ECU },
        )

        SharedStorageExportSection(
            state = state,
            viewModel = viewModel,
            onSaveAs = { entry ->
                pendingExport = entry
                saveLauncher.launch(entry.name)
            },
            onDeleteBackup = { entry -> pendingBackupDelete = entry },
        )

        SectionCard(
            title = "DBC definitions",
            subtitle = "${state.dbcFiles.size} file(s) · active: ${state.activeDbcPath?.substringAfterLast('/') ?: "none"}",
            actions = {
                if (state.dbc != null) {
                    StatusPill("LOADED", XcbColors.Good)
                }
            },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                XcbActionButton(
                    text = if (update.downloading) "Downloading DBC…" else "Download DBC from GitHub",
                    onClick = { viewModel.downloadDbcFromGitHub() },
                    enabled = !update.downloading,
                    outlined = true,
                    modifier = Modifier.weight(1f),
                )
                if (update.downloading) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                }
            }
            if (update.lastMessage != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = update.lastMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = XcbColors.Good,
                )
            }
            if (update.lastError != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = update.lastError,
                    style = MaterialTheme.typography.bodyMedium,
                    color = XcbColors.Danger,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Source: github.com/Netzpfuscher/xcb-dbc (main)",
                style = MaterialTheme.typography.bodySmall,
                color = XcbColors.TextDim,
            )
            Spacer(Modifier.height(12.dp))
            if (state.dbcFiles.isEmpty()) {
                Text(
                    text = "No .dbc file found. Use the file explorer above to select a DBC from shared storage. " +
                        "The app still shows raw frames and observed IDs without a DBC.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = XcbColors.TextDim,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.dbcFiles.forEach { entry ->
                        FileRow(
                            entry = entry,
                            active = entry.path == state.activeDbcPath,
                            actionLabel = if (entry.path == state.activeDbcPath) "Reload" else "Load",
                            onAction = { viewModel.loadDbc(entry.path) },
                        )
                    }
                }
            }
            if (state.dbcError != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = state.dbcError,
                    style = MaterialTheme.typography.bodyMedium,
                    color = XcbColors.Danger,
                )
            }
            val dbc = state.dbc
            if (dbc != null) {
                Spacer(Modifier.height(14.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = XcbColors.BackgroundElevated,
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                        KeyValueRow("Version", dbc.version.ifBlank { "—" })
                        KeyValueRow("Messages", dbc.messageCount.toString())
                        KeyValueRow("Signals", dbc.signalCount.toString())
                        KeyValueRow("CAN-FD definitions", dbc.fdMessageCount.toString())
                        KeyValueRow("Nodes", dbc.nodes.joinToString(", ").ifBlank { "—" })
                        if (dbc.fileComment.isNotBlank()) {
                            KeyValueRow("Comment", dbc.fileComment)
                        }
                    }
                }
            }
        }

        SectionCard(
            title = "Dashboard layouts",
            subtitle = "${state.layouts.size} saved · ${state.chartSignals.size} chart · ${state.signalCards.size} cards",
            actions = {
                if (state.activeRefs.isNotEmpty()) {
                    StatusPill("${state.chartSignals.size} CHART · ${state.signalCards.size} CARD", XcbColors.Primary)
                }
            },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                XcbActionButton(
                    text = "Save current layout",
                    onClick = { showSaveLayout = true },
                    enabled = state.activeRefs.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                )
                XcbActionButton(
                    text = "Clear dashboard",
                    outlined = true,
                    enabled = state.activeRefs.isNotEmpty(),
                    onClick = { viewModel.clearDashboard() },
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(8.dp))
            XcbSwitchRow(
                label = "Auto-scale gauges",
                detail = if (state.gaugeAutoScale) {
                    "Gauge range follows the visible chart window"
                } else {
                    "Gauge range uses the DBC minimum and maximum"
                },
                checked = state.gaugeAutoScale,
                onChange = { viewModel.setGaugeAutoScale(it) },
            )
            if (state.activeRefs.isEmpty()) {
                Text(
                    text = "Add Chart, Gauge, or Bits signals on Signals before saving a layout.",
                    style = MaterialTheme.typography.bodySmall,
                    color = XcbColors.TextDim,
                )
            }
            Spacer(Modifier.height(12.dp))
            if (state.layouts.isEmpty()) {
                Text(
                    text = "No layouts yet. Add Chart, Gauge, or Bits signals on Signals, then save the current layout here.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = XcbColors.TextDim,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.layouts.forEach { layout ->
                        LayoutRow(
                            layout = layout,
                            onLoad = {
                                viewModel.loadLayout(layout.name)
                                viewModel.setDestination(Destination.LIVE)
                            },
                            onDelete = { pendingLayoutDelete = layout },
                        )
                    }
                }
            }
        }

        SectionCard(
            title = "Traces & recordings",
            subtitle = "${state.traceFiles.size} file(s) in workspace",
            actions = {
                if (state.trace != null) {
                    StatusPill("LOADED", XcbColors.Good)
                }
            },
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                XcbActionButton(
                    text = "Export loaded trace as candump",
                    outlined = true,
                    enabled = state.trace != null,
                    onClick = { viewModel.exportTraceCandump() },
                    modifier = Modifier.weight(1f),
                )
            }
            if (state.traceLoading) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "Loading trace…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = XcbColors.Secondary,
                )
            }
            if (state.traceError != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = state.traceError,
                    style = MaterialTheme.typography.bodyMedium,
                    color = XcbColors.Danger,
                )
            }
            Spacer(Modifier.height(10.dp))
            if (state.traceFiles.isEmpty()) {
                Text(
                    text = "No recordings yet. Start a live stream and record.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = XcbColors.TextDim,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.traceFiles.forEach { entry ->
                        FileRow(
                            entry = entry,
                            active = entry.path == state.trace?.sourcePath,
                            actionLabel = "Load",
                            onAction = { viewModel.loadTrace(entry.path) },
                            onDelete = { pendingTraceDelete = entry },
                            deleteEnabled = !(state.recording.active && state.recording.filePath == entry.path),
                        )
                    }
                }
            }

            val trace = state.trace
            if (trace != null) {
                Spacer(Modifier.height(14.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = XcbColors.BackgroundElevated,
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                        KeyValueRow("File", trace.name)
                        KeyValueRow("Format", trace.format.label)
                        KeyValueRow("Frames", trace.frames.size.toString())
                        KeyValueRow("Duration", formatDuration(trace.durationSec))
                        KeyValueRow("CAN-FD / Classic", "${trace.fdCount} / ${trace.classicCount}")
                        KeyValueRow("Unique IDs", trace.uniqueIds.toString())
                        KeyValueRow("Markers", trace.markers.size.toString())
                        KeyValueRow("Size", formatBytes(trace.sourceSizeBytes))
                    }
                }
            }
        }

    }

    if (showSaveLayout) {
        SaveLayoutDialog(viewModel, onDismiss = { showSaveLayout = false })
    }

    directPickerKind?.let { kind ->
        DirectFilePickerDialog(
            kind = kind,
            allFilesAccess = state.allFilesAccess,
            onDismiss = { directPickerKind = null },
            onGrantAccess = requestStorageAccess,
            onSelect = { file ->
                directPickerKind = null
                when (kind) {
                    DirectFileKind.DBC -> viewModel.importDbcFromFile(file)
                    DirectFileKind.ECU -> viewModel.importEcuArchiveFromFile(file)
                }
            },
        )
    }

    pendingBackupDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { pendingBackupDelete = null },
            title = { Text("Delete ECU backup?") },
            text = {
                Text(
                    "Permanently delete the ECU backup \"${entry.name.substringBeforeLast('.')}\"? " +
                        "Its .json and .txt files are removed from workspace/ecu-backups."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingBackupDelete = null
                        viewModel.deleteBackup(entry.path)
                    },
                ) { Text("Delete", color = XcbColors.Danger) }
            },
            dismissButton = {
                TextButton(onClick = { pendingBackupDelete = null }) { Text("Cancel") }
            },
        )
    }

    pendingTraceDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { pendingTraceDelete = null },
            title = { Text("Delete recording?") },
            text = {
                val loaded = entry.path == state.trace?.sourcePath
                Text(
                    "Permanently delete ${entry.name} from the data folder?" +
                        if (loaded) " It is the currently loaded trace and will be unloaded." else ""
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingTraceDelete = null
                        viewModel.deleteTraceFile(entry.path)
                    },
                ) { Text("Delete", color = XcbColors.Danger) }
            },
            dismissButton = {
                TextButton(onClick = { pendingTraceDelete = null }) { Text("Cancel") }
            },
        )
    }

    pendingLayoutDelete?.let { layout ->
        AlertDialog(
            onDismissRequest = { pendingLayoutDelete = null },
            title = { Text("Delete layout?") },
            text = { Text("Delete the saved layout \"${layout.name}\"? The current chart selection stays unchanged.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingLayoutDelete = null
                        viewModel.deleteLayout(layout.name)
                    },
                ) { Text("Delete", color = XcbColors.Danger) }
            },
            dismissButton = {
                TextButton(onClick = { pendingLayoutDelete = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun FileExplorerSection(
    state: AppUiState,
    onBrowseDbc: () -> Unit,
    onBrowseEcuArchive: () -> Unit,
    onRequestStorageAccess: () -> Unit,
    onRequestReadStorageAccess: () -> Unit,
    onBrowseDirectDbc: () -> Unit,
    onBrowseDirectEcu: () -> Unit,
) {
    val transfer = state.fileImport
    SectionCard(
        title = "File explorer",
        subtitle = "Uses Android's document picker. Optional direct storage access adds a fallback for large Download/USB files.",
    ) {
        Text(
            text = "Open Downloads, Documents, a USB drive or another provider, then select a DBC or an ecu.zip. " +
                "The selected file is copied into the app's xcb data folder. Nothing is read in place from shared storage. " +
                "If the picker still reports 0 B, you can also use the file manager's Open with / Share action and choose XCB CAN Studio.",
            style = MaterialTheme.typography.bodyMedium,
            color = XcbColors.TextDim,
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StatusPill(
                text = when {
                    state.allFilesAccess -> "ALL FILES ACCESS"
                    state.directStorageAccess -> "READ STORAGE"
                    else -> "PICKER ONLY"
                },
                color = if (state.directStorageAccess) XcbColors.Good else XcbColors.TextMuted,
            )
            Text(
                text = when {
                    state.allFilesAccess -> "All files access is enabled. Large Download and USB files are read and written via their direct paths."
                    state.directStorageAccess -> "Read storage is enabled. Download files can be tried through direct and MediaStore paths; direct USB writes still need All files access."
                    else -> "Some head units report large files as 0 B in the picker. Grant storage access, or use the file manager's Open with / Share action."
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (state.directStorageAccess) XcbColors.TextDim else XcbColors.Warn,
                modifier = Modifier.weight(1f),
            )
        }
        if (!state.directStorageAccess) {
            Spacer(Modifier.height(8.dp))
            XcbActionButton(
                text = "Grant storage access",
                outlined = true,
                enabled = !transfer.busy,
                onClick = onRequestStorageAccess,
                modifier = Modifier.fillMaxWidth(),
            )
            if (Build.VERSION.SDK_INT in Build.VERSION_CODES.R..Build.VERSION_CODES.S_V2) {
                Spacer(Modifier.height(8.dp))
                XcbActionButton(
                    text = "Request Files and media",
                    outlined = true,
                    enabled = !transfer.busy,
                    onClick = onRequestReadStorageAccess,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else if (!state.allFilesAccess) {
            Spacer(Modifier.height(8.dp))
            XcbActionButton(
                text = "Open All files access",
                outlined = true,
                enabled = !transfer.busy,
                onClick = onRequestStorageAccess,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            XcbActionButton(
                text = "Select DBC file…",
                outlined = true,
                enabled = !transfer.busy,
                onClick = onBrowseDbc,
                modifier = Modifier.weight(1f),
            )
            XcbActionButton(
                text = "Select ecu.zip…",
                outlined = true,
                enabled = !transfer.busy,
                onClick = onBrowseEcuArchive,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            XcbActionButton(
                text = "Browse DBC directly",
                outlined = true,
                enabled = !transfer.busy,
                onClick = onBrowseDirectDbc,
                modifier = Modifier.weight(1f),
            )
            XcbActionButton(
                text = "Browse ecu.zip directly",
                outlined = true,
                enabled = !transfer.busy,
                onClick = onBrowseDirectEcu,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Direct browse lists Internal storage, Download and mounted USB volumes without the system picker; grant All files access first if it shows no files. " +
                "Imported DBC files appear under DBC definitions and are loaded immediately. " +
                "An imported ECU archive replaces the app's ecu.zip and reloads the DDT4all catalog.",
            style = MaterialTheme.typography.bodySmall,
            color = XcbColors.TextDim,
        )
        FileTransferStatus(transfer.busy, transfer.message, transfer.error, "Working…")
    }
}

@Composable
private fun SharedStorageExportSection(
    state: AppUiState,
    viewModel: AppViewModel,
    onSaveAs: (FileEntry) -> Unit,
    onDeleteBackup: (FileEntry) -> Unit,
) {
    val export = state.fileExport
    val canDirect = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    val files = state.backupFiles + state.traceFiles
    SectionCard(
        title = "Shared storage export",
        subtitle = "Copy backups and logs to ${SharedStorage.downloadsRelativePath()} or save them anywhere.",
    ) {
        Text(
            text = "The Download copy uses Android's MediaStore and appears under Download/${SharedStorage.DOWNLOAD_SUBFOLDER}. " +
                "Save as… opens the system file picker so you can choose any shared folder or provider.",
            style = MaterialTheme.typography.bodyMedium,
            color = XcbColors.TextDim,
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            XcbActionButton(
                text = "Copy all to Downloads",
                outlined = true,
                enabled = canDirect && !export.busy && files.isNotEmpty(),
                onClick = { viewModel.copyAllToDownloads() },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (!canDirect) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Direct Download copy requires Android 10 or newer. Use Save as… on each file.",
                style = MaterialTheme.typography.bodySmall,
                color = XcbColors.Warn,
            )
        }
        FileTransferStatus(export.busy, export.message, export.error, "Exporting…")
        Spacer(Modifier.height(10.dp))
        if (files.isEmpty()) {
            Text(
                text = "No ECU backups or recordings/logs yet. Run a DDT4all backup or record a trace, then press Refresh.",
                style = MaterialTheme.typography.bodyMedium,
                color = XcbColors.TextDim,
            )
        } else {
            if (state.backupFiles.isNotEmpty()) {
                Text("ECU backups", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.backupFiles.forEach { entry ->
                        ExportFileRow(
                            entry = entry,
                            canDirect = canDirect,
                            busy = export.busy,
                            onCopyToDownloads = { viewModel.copyToDownloads(entry.path) },
                            onSaveAs = { onSaveAs(entry) },
                            onDelete = { onDeleteBackup(entry) },
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            if (state.traceFiles.isNotEmpty()) {
                Text("Recordings & logs", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.traceFiles.forEach { entry ->
                        ExportFileRow(
                            entry = entry,
                            canDirect = canDirect,
                            busy = export.busy,
                            onCopyToDownloads = { viewModel.copyToDownloads(entry.path) },
                            onSaveAs = { onSaveAs(entry) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExportFileRow(
    entry: FileEntry,
    canDirect: Boolean,
    busy: Boolean,
    onCopyToDownloads: () -> Unit,
    onSaveAs: () -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = XcbColors.BackgroundElevated,
        border = BorderStroke(1.dp, XcbColors.Border),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(entry.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2)
                Text(
                    text = "${kindLabel(entry.kind)} · ${formatBytes(entry.sizeBytes)} · ${formatDate(entry.modifiedEpochSec)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = XcbColors.TextDim,
                    maxLines = 1,
                )
            }
            TextButton(
                onClick = onCopyToDownloads,
                enabled = canDirect && !busy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Copy to Downloads")
            }
            TextButton(
                onClick = onSaveAs,
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Save as…")
            }
            if (onDelete != null) {
                TextButton(
                    onClick = onDelete,
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Delete", color = if (busy) XcbColors.TextMuted else XcbColors.Danger)
                }
            }
        }
    }
}

private fun kindLabel(kind: FileEntry.Kind): String = when (kind) {
    FileEntry.Kind.BACKUP -> "ECU backup"
    FileEntry.Kind.TRACE -> "Recording / log"
    FileEntry.Kind.DBC -> "DBC"
    FileEntry.Kind.OTHER -> "File"
}

@Composable
private fun FileTransferStatus(
    busy: Boolean,
    message: String?,
    error: String?,
    busyMessage: String,
) {
    if (busy) {
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(message ?: busyMessage, style = MaterialTheme.typography.bodySmall, color = XcbColors.TextDim)
        }
    } else {
        message?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = XcbColors.Good)
        }
        error?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = XcbColors.Danger)
        }
    }
}

@Composable
private fun LayoutRow(
    layout: SavedLayout,
    onLoad: () -> Unit,
    onDelete: () -> Unit,
) {
    val window = layout.windowSec?.let { "${it.toInt()}s" } ?: "all"
    val gaugeCount = layout.cards.count { it.mode == SignalCardMode.GAUGE }
    val bitsCount = layout.cards.count { it.mode == SignalCardMode.BITS }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = XcbColors.BackgroundElevated,
        border = BorderStroke(1.dp, XcbColors.Border),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(layout.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                Text(
                    text = "${layout.chartSignals.size} chart · $gaugeCount gauge · $bitsCount bits · $window" +
                        " · ${formatDate(layout.savedAtEpochSec)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = XcbColors.TextDim,
                )
            }
            TextButton(onClick = onLoad, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Load")
            }
            TextButton(onClick = onDelete, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Delete", color = XcbColors.Danger)
            }
        }
    }
}

@Composable
private fun SaveLayoutDialog(viewModel: AppViewModel, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save dashboard layout") },
        text = {
            Column {
                Text(
                    "Chart signals, Gauge/Bits cards, the gauge auto-scale option and chart window are written to xcb-layouts.json.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = XcbColors.TextDim,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Layout name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    viewModel.saveLayout(name.ifBlank { "Layout" })
                    onDismiss()
                },
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun FileRow(
    entry: FileEntry,
    active: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    onDelete: (() -> Unit)? = null,
    deleteEnabled: Boolean = true,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = XcbColors.BackgroundElevated,
        border = BorderStroke(1.dp, if (active) XcbColors.Primary.copy(alpha = 0.35f) else XcbColors.Border),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                )
                Text(
                    text = "${formatBytes(entry.sizeBytes)} · ${formatDate(entry.modifiedEpochSec)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = XcbColors.TextDim,
                    maxLines = 1,
                )
            }
            if (active) {
                StatusPill("ACTIVE", XcbColors.Primary)
            }
            TextButton(
                onClick = onAction,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(actionLabel)
            }
            if (onDelete != null) {
                TextButton(
                    onClick = onDelete,
                    enabled = deleteEnabled,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Delete", color = if (deleteEnabled) XcbColors.Danger else XcbColors.TextMuted)
                }
            }
        }
    }
}
