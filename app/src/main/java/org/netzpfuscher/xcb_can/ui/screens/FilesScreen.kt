package org.netzpfuscher.xcb_can.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import org.netzpfuscher.xcb_can.core.TraceFormat
import org.netzpfuscher.xcb_can.storage.FileEntry
import org.netzpfuscher.xcb_can.storage.SavedLayout
import org.netzpfuscher.xcb_can.storage.SignalCardMode
import org.netzpfuscher.xcb_can.ui.AppUiState
import org.netzpfuscher.xcb_can.ui.AppViewModel
import org.netzpfuscher.xcb_can.ui.Destination
import org.netzpfuscher.xcb_can.ui.components.KeyValueRow
import org.netzpfuscher.xcb_can.ui.components.PathLine
import org.netzpfuscher.xcb_can.ui.components.SectionCard
import org.netzpfuscher.xcb_can.ui.components.StatusPill
import org.netzpfuscher.xcb_can.ui.components.XcbActionButton
import org.netzpfuscher.xcb_can.ui.components.XcbScreenColumn
import org.netzpfuscher.xcb_can.ui.components.XcbSwitchRow
import org.netzpfuscher.xcb_can.ui.formatBytes
import org.netzpfuscher.xcb_can.ui.formatDate
import org.netzpfuscher.xcb_can.ui.formatDuration
import org.netzpfuscher.xcb_can.ui.theme.MonoStyle
import org.netzpfuscher.xcb_can.ui.theme.XcbColors

@Composable
fun FilesScreen(state: AppUiState, viewModel: AppViewModel) {
    val update = state.dbcUpdate
    var showSaveLayout by rememberSaveable { mutableStateOf(false) }
    var pendingTraceDelete by remember { mutableStateOf<FileEntry?>(null) }
    var pendingLayoutDelete by remember { mutableStateOf<SavedLayout?>(null) }
    XcbScreenColumn {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Everything the app can replace lives outside the APK.",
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

        DataRootCard(state)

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
                    text = "No .dbc file found. Push one to ${state.paths.expectedDbc} and press Refresh. " +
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
                    text = "No recordings yet. Start a live stream and record, or push a .blf, .asc or .candump " +
                        "file into ${state.paths.workspace}.",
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

        SectionCard(
            title = "External storage policy",
            subtitle = "No broad storage permission is requested.",
        ) {
            Text(
                text = "Logs, recordings, layouts and DBC files sit under the app-specific external directory. " +
                    "The data is visible to adb and survives app updates, but is removed when the app is uninstalled. " +
                    "The ECU archive is read in place when a DDT4all module is added; it is never copied into the APK.",
                style = MaterialTheme.typography.bodyMedium,
                color = XcbColors.TextDim,
            )
            Spacer(Modifier.height(10.dp))
            InlineCode(
                text = buildString {
                    appendLine("adb push ecu.zip '${state.paths.ecuZip}'")
                    appendLine("adb push megane-etech-xcb.dbc '${state.paths.expectedDbc}'")
                    append("adb push <trace-file> '${state.paths.workspace}/'")
                }
            )
        }
    }

    if (showSaveLayout) {
        SaveLayoutDialog(viewModel, onDismiss = { showSaveLayout = false })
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
private fun DataRootCard(state: AppUiState) {
    val paths = state.paths
    SectionCard(
        title = "Data folder",
        subtitle = if (paths.external) "App-specific external files" else "Internal fallback",
    ) {
        PathLine("Root", paths.root)
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusPill(
                text = if (paths.ecuZipPresent) "ECU.ZIP PRESENT" else "ECU.ZIP MISSING",
                color = if (paths.ecuZipPresent) XcbColors.Good else XcbColors.Warn,
            )
            StatusPill(
                text = if (paths.expectedDbcPresent) "DBC PRESENT" else "DBC MISSING",
                color = if (paths.expectedDbcPresent) XcbColors.Good else XcbColors.Warn,
            )
        }
        Spacer(Modifier.height(12.dp))
        PathLine(
            "ECU archive (reserved for the DDT4all module)",
            paths.ecuZip,
            accent = if (paths.ecuZipPresent) XcbColors.Text else XcbColors.TextMuted,
        )
        Spacer(Modifier.height(10.dp))
        PathLine(
            "Expected DBC",
            paths.expectedDbc,
            accent = if (paths.expectedDbcPresent) XcbColors.Text else XcbColors.TextMuted,
        )
        Spacer(Modifier.height(10.dp))
        PathLine("Recordings / workspace", paths.workspace)
        Spacer(Modifier.height(10.dp))
        PathLine("Layouts", paths.layoutsFile)
        Spacer(Modifier.height(10.dp))
        PathLine("Marker presets", paths.markerPresetsFile)
        Spacer(Modifier.height(10.dp))
        PathLine("Shortcut bindings (reserved)", paths.shortcutsFile)
        Spacer(Modifier.height(12.dp))
        Text(
            text = "No ECU archive, DBC file, capture or recording is packaged in the APK. " +
                "The paths above are resolved at runtime and shown here.",
            style = MaterialTheme.typography.bodySmall,
            color = XcbColors.TextDim,
        )
    }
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

@Composable
private fun InlineCode(text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = XcbColors.BackgroundElevated,
        border = BorderStroke(1.dp, XcbColors.Border),
    ) {
        SelectionContainer {
            Text(
                text = text,
                style = MonoStyle,
                color = XcbColors.TextDim,
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(12.dp),
            )
        }
    }
}
