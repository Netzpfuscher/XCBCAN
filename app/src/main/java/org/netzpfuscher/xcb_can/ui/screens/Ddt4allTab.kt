package org.netzpfuscher.xcb_can.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allButton
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allDisplay
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allEcuInfo
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allEcuSummary
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allFont
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allInput
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allLabel
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allPendingWrite
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allProtocol
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allRequestSummary
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allScanMatch
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allScanRow
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allScreen
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allUiState
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allValueResult
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.resolveData
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.resolveValue
import org.netzpfuscher.xcb_can.ui.AppViewModel
import org.netzpfuscher.xcb_can.ui.components.InlineNotice
import org.netzpfuscher.xcb_can.ui.components.SectionCard
import org.netzpfuscher.xcb_can.ui.components.StatusPill
import org.netzpfuscher.xcb_can.ui.components.ThinProgressBar
import org.netzpfuscher.xcb_can.ui.components.XcbActionButton
import org.netzpfuscher.xcb_can.ui.components.XcbScreenColumn
import org.netzpfuscher.xcb_can.ui.components.XcbDropdown
import org.netzpfuscher.xcb_can.ui.components.XcbSegmentedOptions
import org.netzpfuscher.xcb_can.ui.components.XcbSwitchRow
import org.netzpfuscher.xcb_can.ui.theme.MonoStyle
import org.netzpfuscher.xcb_can.ui.theme.XcbColors

private enum class Ddt4allPage(val label: String) {
    CONNECTION("Connection"),
    LAYOUT("Layout"),
    EXPLORER("Explorer"),
}

@Composable
fun Ddt4allScreen(viewModel: AppViewModel) {
    XcbScreenColumn { Ddt4allTab(viewModel) }
}

@Composable
fun Ddt4allTab(viewModel: AppViewModel) {
    val controller = viewModel.ddt4allController
    val ddt = controller.state.collectAsStateWithLifecycle().value
    var query by rememberSaveable { mutableStateOf("") }
    var page by rememberSaveable { mutableStateOf(Ddt4allPage.CONNECTION) }
    var pendingAutoStart by remember { mutableStateOf<String?>(null) }
    val selectEcu: (String) -> Unit = { href ->
        pendingAutoStart = href
        page = Ddt4allPage.LAYOUT
        controller.selectEcu(href)
    }

    LaunchedEffect(Unit) { controller.ensureLoaded() }
    LaunchedEffect(ddt.ecu?.href, ddt.linkReady, ddt.sessionActive, pendingAutoStart) {
        val pending = pendingAutoStart
        val ecu = ddt.ecu
        if (pending != null && ecu?.href == pending) {
            pendingAutoStart = null
            if (ddt.linkReady && !ddt.sessionActive && !ddt.scanning && !ddt.writing && ecu.supported) {
                controller.startSession()
            }
        }
    }

    XcbSegmentedOptions(
        options = Ddt4allPage.entries.map { it to it.label },
        selected = page,
        onSelect = { page = it },
    )
    Spacer(Modifier.height(10.dp))
    if (page != Ddt4allPage.CONNECTION) {
        Ddt4allSessionStrip(ddt, controller)
    }
    when (page) {
        Ddt4allPage.CONNECTION -> {
            Ddt4allSourceSection(
                ddt,
                query = query,
                onQuery = { query = it },
                controller = controller,
                onSelectEcu = selectEcu,
            )
            Ddt4allScanSection(ddt, controller, onSelectEcu = selectEcu)
            Ddt4allSessionSection(ddt, controller)
            Ddt4allLogSection(ddt, controller, onSaveLog = viewModel::saveDdt4allLog)
        }
        Ddt4allPage.LAYOUT -> {
            Ddt4allLayoutSection(ddt, controller)
        }
        Ddt4allPage.EXPLORER -> {
            Ddt4allRequestExplorerSection(ddt, controller)
        }
    }

    ddt.pendingWrite?.let { pending ->
        Ddt4allConfirmDialog(pending, onConfirm = controller::confirmPendingWrite, onDismiss = controller::cancelPendingWrite)
    }
    if (ddt.backupPlanCount > 0) {
        Ddt4allBackupDialog(ddt, onConfirm = controller::confirmBackup, onDismiss = controller::cancelBackupRequest)
    }
}

@Composable
private fun Ddt4allSessionStrip(
    ddt: Ddt4allUiState,
    controller: org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allController,
) {
    val ecu = ddt.ecu ?: return
    val status = when {
        ddt.sessionActive -> "ACTIVE"
        ddt.linkReady -> "READY"
        else -> "OFFLINE"
    }
    val statusColor = when {
        ddt.sessionActive -> XcbColors.Good
        ddt.linkReady -> XcbColors.Secondary
        else -> XcbColors.TextMuted
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = XcbColors.BackgroundElevated,
        border = BorderStroke(1.dp, XcbColors.Border),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(ecu.ecuname, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${ddt.protocol.label} · ${ddt.linkDescription} · " +
                            if (ddt.sessionActive) "session active" else if (ddt.linkReady) "ready to start" else "adapter offline",
                        style = MaterialTheme.typography.labelSmall,
                        color = XcbColors.TextDim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                StatusPill(status, statusColor)
            }
            Spacer(Modifier.height(8.dp))
            if (ddt.sessionActive) {
                XcbActionButton(
                    text = "Stop session",
                    outlined = true,
                    enabled = !ddt.backupRunning,
                    onClick = controller::stopSession,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                XcbActionButton(
                    text = "Start session",
                    enabled = ddt.linkReady && !ddt.scanning && ecu.supported,
                    onClick = controller::startSession,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            ddt.sessionError?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = XcbColors.Danger,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
    Spacer(Modifier.height(10.dp))
}

@Composable
private fun Ddt4allSourceSection(
    ddt: Ddt4allUiState,
    query: String,
    onQuery: (String) -> Unit,
    controller: org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allController,
    onSelectEcu: (String) -> Unit,
) {
    val matches = remember(query, ddt.ecus) {
        if (query.isBlank()) emptyList() else ddt.ecus.filter { ecu ->
            ecu.ecuname.contains(query, ignoreCase = true) ||
                ecu.group.contains(query, ignoreCase = true) ||
                ecu.address.contains(query, ignoreCase = true) ||
                ecu.href.contains(query, ignoreCase = true)
        }.take(15)
    }
    SectionCard(
        title = "DDT4all source",
        subtitle = "Reads the current ecu.zip in place. Import a new archive from Files.",
        actions = {
            if (ddt.initialized && ddt.catalogError == null) {
                StatusPill("${ddt.cars.size} PROJECTS", XcbColors.Secondary)
            }
        },
    ) {
        if (ddt.loadingCatalog && !ddt.initialized) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(modifier = Modifier.width(22.dp), strokeWidth = 2.dp)
                Text("Reading ecu.zip…", style = MaterialTheme.typography.bodyMedium, color = XcbColors.TextDim)
            }
        }
        ddt.catalogError?.let { error ->
            InlineNotice("DDT4all ECU archive error: $error", XcbColors.Danger)
            Spacer(Modifier.height(8.dp))
            XcbActionButton(text = "Retry", outlined = true, onClick = controller::reloadCatalog)
        }
        if (ddt.initialized && ddt.catalogError == null) {
            XcbDropdown(
                label = "Car / project",
                selected = ddt.selectedCar ?: "",
                options = ddt.cars.map { car -> car.code to car.key.ifBlank { car.name } },
                onSelect = controller::selectCar,
                enabled = !ddt.scanning && !ddt.sessionActive,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = query,
                onValueChange = onQuery,
                label = { Text("Find an ECU (name, group or address)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (query.isBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Type to filter the ${ddt.ecus.size} ECU definitions for this car, or use the bus scan below.",
                    style = MaterialTheme.typography.bodySmall,
                    color = XcbColors.TextDim,
                )
            } else if (matches.isEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text("No matching ECU definitions.", style = MaterialTheme.typography.bodySmall, color = XcbColors.TextDim)
            } else {
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    matches.forEach { ecu ->
                        Ddt4allEcuRow(ecu, onClick = { onSelectEcu(ecu.href) })
                    }
                    if (ddt.ecus.size > matches.size) {
                        Text(
                            "Showing ${matches.size} of ${ddt.ecus.size} matches. Refine the search to see more.",
                            style = MaterialTheme.typography.labelSmall,
                            color = XcbColors.TextMuted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Ddt4allEcuRow(ecu: Ddt4allEcuSummary, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = XcbColors.BackgroundElevated,
        border = BorderStroke(1.dp, XcbColors.Border),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
            Text(ecu.ecuname, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${ecu.group.ifBlank { "—" }} · 0x${ecu.address} · ${ecu.protocol}",
                style = MaterialTheme.typography.labelSmall,
                color = XcbColors.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun Ddt4allScanSection(
    ddt: Ddt4allUiState,
    controller: org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allController,
    onSelectEcu: (String) -> Unit,
) {
    SectionCard(
        title = "Bus scan",
        subtitle = "Probe the selected car's known CAN address pairs and identify responding ECUs.",
        actions = {
            when {
                ddt.scanning -> StatusPill("SCANNING", XcbColors.Secondary)
                ddt.scanResults.isNotEmpty() -> StatusPill("${ddt.scanResults.size} FOUND", XcbColors.Good)
                else -> StatusPill(ddt.linkDescription, if (ddt.linkReady) XcbColors.Good else XcbColors.TextMuted)
            }
        },
    ) {
        Text(
            "A running adapter is required. The Virtual adapter contains the built-in DDT4all virtual ECUs.",
            style = MaterialTheme.typography.bodySmall,
            color = XcbColors.TextDim,
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            XcbActionButton(
                text = "Scan for ECUs",
                outlined = true,
                enabled = ddt.initialized && ddt.selectedCar != null && ddt.linkReady && !ddt.scanning && !ddt.sessionActive,
                onClick = controller::scan,
                modifier = Modifier.weight(1f),
            )
            if (ddt.scanning) {
                XcbActionButton(
                    text = "Stop",
                    outlined = true,
                    onClick = controller::cancelScan,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (ddt.scanning) {
            Spacer(Modifier.height(10.dp))
            Text("Scanning ${ddt.scanProgress}/${ddt.scanTotal}", style = MaterialTheme.typography.bodySmall, color = XcbColors.TextDim)
            Spacer(Modifier.height(6.dp))
            ThinProgressBar(if (ddt.scanTotal > 0) ddt.scanProgress.toFloat() / ddt.scanTotal else 0f)
        }
        if (!ddt.scanning && ddt.scanTotal > 0 && ddt.scanResults.isEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("No ECUs responded. Check the bus, protocol and bit timing.", style = MaterialTheme.typography.bodySmall, color = XcbColors.Warn)
        }
        if (ddt.scanResults.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ddt.scanResults.forEach { row ->
                    Ddt4allScanRowView(row, onSelect = { onSelectEcu(it.href) })
                }
            }
        }
    }
}

@Composable
private fun Ddt4allScanRowView(row: Ddt4allScanRow, onSelect: (Ddt4allEcuSummary) -> Unit) {
    val target = row.target
    var expanded by remember { mutableStateOf(false) }
    val matches = remember(row, expanded) {
        if (!expanded) {
            listOfNotNull(row.matches.firstOrNull())
        } else {
            val preferred = row.matches.filter { it.kind != "none" }
            (if (preferred.isNotEmpty()) preferred else row.matches).take(12)
        }
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = XcbColors.BackgroundElevated,
        border = BorderStroke(1.dp, XcbColors.Border),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "0x${target.txId.toString(16).uppercase()} → 0x${target.rxId.toString(16).uppercase()}",
                    style = MonoStyle,
                    color = XcbColors.Text,
                    modifier = Modifier.weight(1f),
                )
                if (row.virtual) StatusPill("VIRTUAL", XcbColors.Secondary)
                StatusPill("RESPONDED", XcbColors.Good)
            }
            val id = row.identity
            if (id != null) {
                Text(
                    "Diag ${id.diagVersion.ifBlank { "—" }} · supplier ${id.supplier.ifBlank { "—" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = XcbColors.TextDim,
                    modifier = Modifier.padding(top = 4.dp),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "soft ${id.soft.ifBlank { "—" }} · version ${id.version.ifBlank { "—" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = XcbColors.TextDim,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Text("No identification response", style = MaterialTheme.typography.labelSmall, color = XcbColors.TextDim, modifier = Modifier.padding(top = 4.dp))
                row.error?.takeIf { it.isNotBlank() }?.let { error ->
                    Text(
                        error,
                        style = MaterialTheme.typography.labelSmall,
                        color = XcbColors.Danger,
                        modifier = Modifier.padding(top = 2.dp),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("Definitions at this address", style = MaterialTheme.typography.labelMedium, color = XcbColors.TextMuted)
            matches.forEach { match ->
                val ecu = target.ecus.firstOrNull { it.href == match.href } ?: return@forEach
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { onSelect(ecu) }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(match.ecuname, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    StatusPill(
                        when (match.kind) {
                            "exact" -> "EXACT"
                            "approximate" -> "APPROX"
                            else -> "NO MATCH"
                        },
                        when (match.kind) {
                            "exact" -> XcbColors.Good
                            "approximate" -> XcbColors.Warn
                            else -> XcbColors.TextMuted
                        },
                    )
                }
            }
            if (row.matches.size > 1) {
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "Hide alternatives" else "Show ${row.matches.size - 1} other definition(s)")
                }
            }
        }
    }
}

@Composable
private fun Ddt4allSessionSection(ddt: Ddt4allUiState, controller: org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allController) {
    SectionCard(
        title = "Session",
        subtitle = when {
            ddt.sessionActive -> "Protocol, session control and read-only backup."
            ddt.linkReady -> "Choose the bus protocol and start the session."
            else -> "Start the adapter and live bus before opening a session."
        },
    ) {
        Text(
            "Adapter: ${ddt.linkDescription} · ${if (ddt.linkReady) "streaming" else "not streaming"}",
            style = MaterialTheme.typography.bodySmall,
            color = XcbColors.TextDim,
        )
        Spacer(Modifier.height(10.dp))
        val ecu = ddt.ecu
        if (ecu == null) {
            InlineNotice("Select an ECU definition above or from a scan result.", XcbColors.TextMuted)
        } else {
            Ddt4allEcuInfoCard(ecu)
            Spacer(Modifier.height(10.dp))
            XcbSegmentedOptions(
                options = Ddt4allProtocol.entries.map { it to it.label },
                selected = ddt.protocol,
                onSelect = controller::setProtocol,
            )
            if (ddt.sessionActive || ddt.backupRunning) {
                Spacer(Modifier.height(10.dp))
                XcbActionButton(
                    text = if (ddt.backupRunning) "Cancel backup" else "Backup ECU",
                    outlined = true,
                    enabled = ddt.sessionActive && !ddt.writing,
                    onClick = { if (ddt.backupRunning) controller.cancelBackup() else controller.requestBackup() },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Reads all unique read-only requests from this ECU definition. No write requests are sent.",
                    style = MaterialTheme.typography.labelSmall,
                    color = XcbColors.TextDim,
                    modifier = Modifier.padding(top = 4.dp),
                )
                ddt.backupStatus?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = if (it.startsWith("Saved")) XcbColors.Good else if (it.contains("failed", ignoreCase = true) || it.startsWith("Backup plan failed")) XcbColors.Warn else XcbColors.TextDim, modifier = Modifier.padding(top = 4.dp))
                }
            }
            ddt.sessionInfo?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = XcbColors.TextDim, modifier = Modifier.padding(top = 8.dp))
            }
            ddt.sessionError?.let {
                InlineNotice(it, XcbColors.Danger)
            }
            if (ecu.warnings.isNotEmpty()) {
                ecu.warnings.forEach { InlineNotice(it, XcbColors.Warn) }
            }
        }
    }
}

@Composable
private fun Ddt4allEcuInfoCard(ecu: Ddt4allEcuInfo) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = XcbColors.BackgroundElevated,
        border = BorderStroke(1.dp, XcbColors.Border),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(ecu.ecuname, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                "${ecu.group.ifBlank { "—" }} · address ${ecu.address.ifBlank { "—" }} · ${ecu.protocol}",
                style = MaterialTheme.typography.labelSmall,
                color = XcbColors.TextMuted,
            )
            Text(
                "${ecu.txIdHex ?: "—"} → ${ecu.rxIdHex ?: "—"} · ${if (ecu.ext) "29-bit" else "11-bit"} · ${ecu.requestCount} requests · ${ecu.dataCount} data definitions",
                style = MaterialTheme.typography.labelSmall,
                color = XcbColors.TextDim,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                "${ecu.layout.screens.size} layout screens · ${ecu.layout.categories.size} categories · endian ${ecu.endian.ifBlank { "—" }}",
                style = MaterialTheme.typography.labelSmall,
                color = XcbColors.TextDim,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun Ddt4allLayoutSection(ddt: Ddt4allUiState, controller: org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allController) {
    val ecu = ddt.ecu
    var rendered by rememberSaveable { mutableStateOf(true) }
    var zoomMode by rememberSaveable { mutableStateOf("Fit") }
    SectionCard(
        title = "Layout",
        subtitle = when {
            ecu == null -> "Select an ECU first."
            ecu.layout.screens.isEmpty() -> "This ECU definition has no layout screens."
            ddt.selectedScreen != null -> ddt.selectedScreen
            else -> "Choose a category and screen."
        },
    ) {
        if (ecu == null || ecu.layout.screens.isEmpty()) {
            Text(
                if (ecu == null) "The DDT4all layout renderer is available once an ECU is selected." else "No .layout content is present for this definition.",
                style = MaterialTheme.typography.bodyMedium,
                color = XcbColors.TextDim,
            )
            return@SectionCard
        }
        val categories = ecu.layout.categories
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            XcbDropdown(
                label = "Category",
                selected = ddt.selectedCategory ?: "",
                options = categories.map { it.name to it.name },
                onSelect = controller::selectCategory,
                enabled = !ddt.scanning,
                modifier = Modifier.weight(1f),
            )
            XcbDropdown(
                label = "Screen",
                selected = ddt.selectedScreen ?: "",
                options = ddt.availableScreens.map { it.name to it.name },
                onSelect = controller::selectScreen,
                enabled = !ddt.scanning,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            XcbActionButton(
                text = "Refresh now",
                enabled = ddt.sessionActive && !ddt.busy && !ddt.writing && !ddt.backupRunning,
                onClick = controller::refresh,
                modifier = Modifier.weight(1f),
            )
            if (ddt.busy) {
                CircularProgressIndicator(modifier = Modifier.width(24.dp), strokeWidth = 2.dp)
            }
        }
        Spacer(Modifier.height(8.dp))
        XcbSwitchRow(
            label = "Auto refresh",
            detail = "Read the displayed values while the session is active.",
            checked = ddt.autoRefresh,
            onChange = controller::setAutoRefresh,
            enabled = ddt.screen != null && !ddt.scanning,
        )
        XcbSegmentedOptions(
            options = listOf(250 to "250 ms", 500 to "500 ms", 1000 to "1 s"),
            selected = ddt.refreshMs,
            onSelect = controller::setRefreshMs,
        )
        if (ddt.sessionActive && ddt.screen != null) {
            Text(
                "Values ${if (ddt.autoRefresh) "refresh automatically" else "refresh on demand"}${if (ddt.lastRefreshAtEpochMs > 0) " · last ${formatTimeOfDay(ddt.lastRefreshAtEpochMs)}" else ""}",
                style = MaterialTheme.typography.labelSmall,
                color = XcbColors.TextMuted,
                modifier = Modifier.padding(top = 6.dp),
            )
        } else if (ddt.screen != null && !ddt.sessionActive) {
            InlineNotice("Start the DDT4all session to read the screen values.", XcbColors.TextMuted)
        }
        Spacer(Modifier.height(10.dp))
        XcbSwitchRow(
            label = "Rendered layout",
            detail = "Use the real DDT4all canvas positions, colours and images. Turn off for compact rows.",
            checked = rendered,
            onChange = { rendered = it },
            enabled = ddt.screen != null,
        )
        if (rendered) {
            XcbSegmentedOptions(
                options = listOf("Fit" to "Fit", "75%" to "75%", "100%" to "100%", "125%" to "125%"),
                selected = zoomMode,
                onSelect = { zoomMode = it },
            )
        }
        Spacer(Modifier.height(12.dp))
        if (ddt.loadingScreen) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(modifier = Modifier.width(22.dp), strokeWidth = 2.dp)
                Text("Loading layout screen…", style = MaterialTheme.typography.bodySmall, color = XcbColors.TextDim)
            }
        } else {
            ddt.screen?.let { screen ->
                Text(
                    "Screen \"${screen.name}\" · ${screen.labels.size} labels · ${screen.displays.size} values · " +
                        "${screen.inputs.size} inputs · ${screen.buttons.size} buttons",
                    style = MaterialTheme.typography.labelSmall,
                    color = XcbColors.TextMuted,
                )
                Spacer(Modifier.height(8.dp))
                if (rendered) {
                    Ddt4allRenderedScreenView(screen, ddt, controller, zoomMode)
                } else {
                    Ddt4allScreenView(screen, ddt, controller)
                }
            }
        }
    }
}

@Composable
private fun Ddt4allRenderedScreenView(
    screen: Ddt4allScreen,
    ddt: Ddt4allUiState,
    controller: org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allController,
    zoomMode: String,
) {
    val designWidth = screen.width.coerceAtLeast(100)
    val designHeight = screen.height.coerceAtLeast(100)
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val fit = (maxWidth.value / (designWidth / 8f)).coerceIn(0.12f, 1.5f)
        val factor = when (zoomMode) {
            "75%" -> 0.75f
            "100%" -> 1f
            "125%" -> 1.25f
            else -> fit
        }
        val scale = factor / 8f
        val background = ddtColor(screen.color, Color.White)
        Box(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Box(
                modifier = Modifier
                    .width((designWidth * scale).dp)
                    .height((designHeight * scale).dp)
                    .clipToBounds()
                    .background(background),
            ) {
                screen.labels.forEach { label ->
                    Ddt4allCanvasLabel(label, controller, scale, factor)
                }
                screen.displays.forEach { display ->
                    Ddt4allCanvasDisplay(
                        screen = screen,
                        display = display,
                        result = screen.resolveValue(ddt.values, display),
                        scale = scale,
                        factor = factor,
                    )
                }
                screen.inputs.forEach { input ->
                    Ddt4allCanvasInput(screen, input, ddt, controller, scale, factor)
                }
                screen.buttons.forEachIndexed { index, button ->
                    Ddt4allCanvasButton(index, button, ddt, controller, scale, factor)
                }
            }
        }
    }
}

@Composable
private fun Ddt4allCanvasLabel(
    label: Ddt4allLabel,
    controller: org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allController,
    scale: Float,
    factor: Float,
) {
    val rect = label.bbox ?: return
    val background = ddtColor(label.color, Color.Transparent)
    val foreground = ddtColor(label.fontColor, Color(0xFF111111))
    val style = ddtCanvasTextStyle(label.font, foreground, factor)
        .copy(textAlign = ddtTextAlign(label.alignment))
    val text = label.text
    Box(
        modifier = Modifier
            .offset((rect.left * scale).dp, (rect.top * scale).dp)
            .size((rect.width.coerceAtLeast(1f) * scale).dp, (rect.height.coerceAtLeast(1f) * scale).dp)
            .clipToBounds()
            .background(background)
            .padding(horizontal = (2f * factor).dp),
        contentAlignment = ddtAlignment(label.alignment),
    ) {
        if (text.startsWith("::pic:", ignoreCase = true)) {
            Ddt4allCanvasGraphic(
                name = text.substring(6).replace('\\', '/'),
                controller = controller,
                modifier = Modifier.fillMaxSize(),
                style = style,
            )
        } else if (text.isNotEmpty()) {
            Text(text, style = style, maxLines = Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Ddt4allCanvasGraphic(
    name: String,
    controller: org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allController,
    modifier: Modifier,
    style: TextStyle,
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = name, key2 = controller) {
        val bytes = withContext(Dispatchers.IO) { controller.loadGraphic(name) }
        value = bytes?.let { data ->
            runCatching { BitmapFactory.decodeByteArray(data, 0, data.size)?.asImageBitmap() }.getOrNull()
        }
    }
    val image = bitmap
    if (image != null) {
        Image(
            bitmap = image,
            contentDescription = name,
            modifier = modifier,
            contentScale = ContentScale.FillBounds,
        )
    } else {
        Text(name, modifier = modifier, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Ddt4allCanvasDisplay(
    screen: Ddt4allScreen,
    display: Ddt4allDisplay,
    result: Ddt4allValueResult?,
    scale: Float,
    factor: Float,
) {
    val rect = display.rect ?: return
    val background = ddtColor(display.color, Color.Transparent)
    val foreground = ddtColor(display.fontColor, Color(0xFF111111))
    val style = ddtCanvasTextStyle(display.font, foreground, factor)
    val valueText = when {
        result == null -> "—"
        result.valid && result.display != null -> "${result.display}${if (result.unit.isNotBlank()) " ${result.unit}" else ""}"
        result.error != null -> "ERR"
        else -> "N/A"
    }
    val invalid = result != null && !result.valid
    val valueColor = when {
        result == null -> Color(0xFF64748B)
        result.valid -> foreground
        else -> Color(0xFF111111)
    }
    Row(
        modifier = Modifier
            .offset((rect.left * scale).dp, (rect.top * scale).dp)
            .size((rect.width.coerceAtLeast(1f) * scale).dp, (rect.height.coerceAtLeast(1f) * scale).dp)
            .background(background),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (display.width > 0) {
            Text(
                text = display.text,
                modifier = Modifier.width((display.width * scale).dp).padding(horizontal = (3f * factor).dp),
                style = style,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(if (invalid) Color(0xD9F87171) else Color.Transparent)
                .padding(horizontal = (3f * factor).dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(valueText, style = style, color = valueColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Ddt4allCanvasInput(
    screen: Ddt4allScreen,
    input: Ddt4allInput,
    ddt: Ddt4allUiState,
    controller: org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allController,
    scale: Float,
    factor: Float,
) {
    val rect = input.rect ?: return
    val data = screen.resolveData(input.text)
    val current = ddt.inputValues[input.text].orEmpty()
    val background = ddtColor(input.color, Color.Transparent)
    val foreground = ddtColor(input.fontColor, Color(0xFF111111))
    val style = ddtCanvasTextStyle(input.font, foreground, factor)
    Row(
        modifier = Modifier
            .offset((rect.left * scale).dp, (rect.top * scale).dp)
            .size((rect.width.coerceAtLeast(1f) * scale).dp, (rect.height.coerceAtLeast(1f) * scale).dp)
            .background(background),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (input.width > 0) {
            Text(
                text = input.text,
                modifier = Modifier.width((input.width * scale).dp).padding(horizontal = (3f * factor).dp),
                style = style,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val controlModifier = Modifier.weight(1f).fillMaxHeight()
        if (data != null && data.lists.isNotEmpty()) {
            val options = data.lists.entries.sortedBy { it.key }.map { it.value to it.value }
            Ddt4allCanvasDropdown(
                options = options,
                current = current,
                enabled = !ddt.scanning,
                style = style,
                modifier = controlModifier,
                onSelect = { controller.setInput(input.text, it) },
            )
        } else {
            Ddt4allCanvasTextField(
                current = current,
                enabled = !ddt.scanning,
                style = style,
                modifier = controlModifier,
                onValueChange = { controller.setInput(input.text, it) },
            )
        }
    }
}

@Composable
private fun Ddt4allCanvasDropdown(
    options: List<Pair<String, String>>,
    current: String,
    enabled: Boolean,
    style: TextStyle,
    modifier: Modifier,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val shown = current.ifBlank { options.firstOrNull()?.second.orEmpty() }
    Box(
        modifier = modifier
            .background(Color(0xEBFFFFFF))
            .border(1.dp, Color(0x40000000))
            .clickable(enabled = enabled) { expanded = true }
            .padding(horizontal = 3.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(shown, style = style.copy(color = Color(0xFF111111)), maxLines = 1, overflow = TextOverflow.Ellipsis)
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (_, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        expanded = false
                        onSelect(label)
                    },
                )
            }
        }
    }
}

@Composable
private fun Ddt4allCanvasTextField(
    current: String,
    enabled: Boolean,
    style: TextStyle,
    modifier: Modifier,
    onValueChange: (String) -> Unit,
) {
    Box(
        modifier = modifier
            .background(Color(0xEBFFFFFF))
            .border(1.dp, Color(0x40000000))
            .padding(horizontal = 3.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicTextField(
            value = current,
            onValueChange = onValueChange,
            enabled = enabled,
            singleLine = true,
            textStyle = style.copy(color = Color(0xFF111111)),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun Ddt4allCanvasButton(
    index: Int,
    button: Ddt4allButton,
    ddt: Ddt4allUiState,
    controller: org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allController,
    scale: Float,
    factor: Float,
) {
    val rect = button.rect ?: return
    val enabled = ddt.sessionActive && !ddt.writing && !ddt.backupRunning
    val style = ddtCanvasTextStyle(button.font, Color.Black, factor)
        .copy(textAlign = TextAlign.Center)
    val graphicName = ddtButtonGraphicName(button.text)
    Box(
        modifier = Modifier
            .offset((rect.left * scale).dp, (rect.top * scale).dp)
            .size((rect.width.coerceAtLeast(1f) * scale).dp, (rect.height.coerceAtLeast(1f) * scale).dp)
            .background(if (enabled) Color(0xFFFFFF00) else Color(0xFFBDBDBD))
            .border(1.dp, Color(0xFF6B7280))
            .clickable(enabled = enabled) { controller.requestButton(index) },
        contentAlignment = Alignment.Center,
    ) {
        if (graphicName != null) {
            Ddt4allCanvasGraphic(
                name = graphicName,
                controller = controller,
                modifier = Modifier.fillMaxSize(),
                style = style,
            )
        } else {
            Text(
                text = button.text.ifBlank { "Send" },
                style = style,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private fun ddtColor(value: String?, fallback: Color): Color {
    val raw = value?.trim().orEmpty()
    if (raw.isEmpty()) return fallback
    if (raw.equals("transparent", ignoreCase = true)) return Color.Transparent
    if (raw.startsWith("0x") || raw.startsWith("0X")) {
        val hex = raw.substring(2)
        return hex.toLongOrNull(16)?.let { Color(0xFF000000 or (it and 0xFFFFFF)) } ?: fallback
    }
    raw.toLongOrNull()?.let { numeric ->
        return Color(0xFF000000 or (numeric and 0xFFFFFF))
    }
    return runCatching { Color(android.graphics.Color.parseColor(raw)) }.getOrDefault(fallback)
}

private fun ddtCanvasTextStyle(font: Ddt4allFont?, color: Color, factor: Float): TextStyle {
    val size = font?.size ?: 8f
    val base = maxOf(4f, size / 8f * 14f) * factor
    return TextStyle(
        fontSize = base.sp,
        lineHeight = (base * 1.12f).sp,
        color = color,
        fontWeight = if (font?.bold == true) FontWeight.Bold else FontWeight.Normal,
        fontStyle = if (font?.italic == true) FontStyle.Italic else FontStyle.Normal,
    )
}

private fun ddtAlignment(value: String?): Alignment = when (value) {
    "2" -> Alignment.Center
    "1" -> Alignment.CenterEnd
    else -> Alignment.CenterStart
}

private fun ddtTextAlign(value: String?): TextAlign = when (value) {
    "2" -> TextAlign.Center
    "1" -> TextAlign.End
    else -> TextAlign.Start
}

private fun ddtButtonGraphicName(text: String): String? {
    val trimmed = text.trim()
    if (!trimmed.startsWith("::BTN:", ignoreCase = true)) return null
    return trimmed
        .replace(Regex("^::BTN:\\|", RegexOption.IGNORE_CASE), "")
        .replace(Regex("^::btn:(DOWN|UP|LEFT|RIGHT)\\|", RegexOption.IGNORE_CASE), "")
        .replace('\\', '/')
}

@Composable
private fun Ddt4allScreenView(
    screen: Ddt4allScreen,
    ddt: Ddt4allUiState,
    controller: org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allController,
) {
    val rows = remember(screen) { buildDdt4allRows(screen) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { row ->
            Ddt4allRowView(screen, row, ddt, controller)
        }
    }
}

@Composable
private fun Ddt4allRowView(
    screen: Ddt4allScreen,
    row: Ddt4allRowModel,
    ddt: Ddt4allUiState,
    controller: org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allController,
) {
    val labelTexts = row.labels.map { it.text.trim() }.filter { text ->
        text.isNotBlank() &&
            !text.equals("READ", ignoreCase = true) &&
            !text.equals("WRITE", ignoreCase = true) &&
            !text.startsWith("::pic:", ignoreCase = true)
    }
    val controlTexts = row.displays.map { it.text } + row.inputs.map { it.text }
    val heading = labelTexts.firstOrNull { label -> controlTexts.any { it.equals(label, ignoreCase = true) } }
        ?: labelTexts.firstOrNull()
        ?: row.displays.firstOrNull()?.text?.takeIf { it.isNotBlank() }
        ?: row.inputs.firstOrNull()?.text?.takeIf { it.isNotBlank() }
        ?: row.buttons.firstOrNull()?.value?.text?.takeIf { it.isNotBlank() }
    val extras = labelTexts.filter { !it.equals(heading, ignoreCase = true) && !controlTexts.any { control -> control.equals(it, ignoreCase = true) } }
    if (heading == null && row.displays.isEmpty() && row.inputs.isEmpty() && row.buttons.isEmpty()) return

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = XcbColors.BackgroundElevated.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, XcbColors.Border),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            heading?.let {
                Text(it, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            extras.forEach {
                Text(it, style = MaterialTheme.typography.labelSmall, color = XcbColors.TextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (row.displays.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                row.displays.forEach { display ->
                    val result = screen.resolveValue(ddt.values, display)
                    Ddt4allDisplayRow(display, result, showName = !display.text.equals(heading, ignoreCase = true))
                }
            }
            row.inputs.forEach { input ->
                Spacer(Modifier.height(8.dp))
                Ddt4allInputRow(screen, input, ddt, controller, showName = !input.text.equals(heading, ignoreCase = true))
            }
            if (row.buttons.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.buttons.forEach { indexed ->
                        val button = indexed.value
                        XcbActionButton(
                            text = button.text.ifBlank { "Send" },
                            outlined = true,
                            enabled = ddt.sessionActive && !ddt.writing && !ddt.backupRunning,
                            onClick = { controller.requestButton(indexed.index) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Ddt4allDisplayRow(display: Ddt4allDisplay, result: Ddt4allValueResult?, showName: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (showName) {
            Text(display.text, style = MaterialTheme.typography.bodySmall, color = XcbColors.TextMuted, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        } else {
            Spacer(Modifier.weight(1f))
        }
        Text(
            text = if (result?.valid == true && result.display != null) {
                "${result.display}${if (result.unit.isNotBlank()) " ${result.unit}" else ""}"
            } else {
                "—"
            },
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = if (result?.valid == true) XcbColors.Text else XcbColors.TextMuted,
        )
    }
    result?.error?.takeIf { result.valid.not() }?.let { error ->
        Text(error, style = MaterialTheme.typography.labelSmall, color = XcbColors.Danger, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Ddt4allInputRow(
    screen: Ddt4allScreen,
    input: Ddt4allInput,
    ddt: Ddt4allUiState,
    controller: org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allController,
    showName: Boolean,
) {
    val data = screen.resolveData(input.text)
    val current = ddt.inputValues[input.text].orEmpty()
    if (data != null && data.lists.isNotEmpty()) {
        val options = data.lists.entries.sortedBy { it.key }.map { it.value to it.value }
        XcbDropdown(
            label = if (showName) input.text else "Write value",
            selected = current,
            options = options,
            onSelect = { controller.setInput(input.text, it) },
            enabled = !ddt.scanning,
        )
    } else {
        OutlinedTextField(
            value = current,
            onValueChange = { controller.setInput(input.text, it) },
            label = { Text(if (showName) input.text else "Write value") },
            singleLine = true,
            enabled = !ddt.scanning,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private data class Ddt4allRowModel(
    val top: Float,
    val labels: List<Ddt4allLabel>,
    val displays: List<Ddt4allDisplay>,
    val inputs: List<Ddt4allInput>,
    val buttons: List<IndexedValue<Ddt4allButton>>,
)

private fun buildDdt4allRows(screen: Ddt4allScreen): List<Ddt4allRowModel> {
    data class Ref(val top: Float, val kind: Int, val index: Int)
    val refs = mutableListOf<Ref>()
    screen.labels.forEachIndexed { i, label -> refs.add(Ref(label.bbox?.top ?: 1e9f, 0, i)) }
    screen.displays.forEachIndexed { i, display -> refs.add(Ref(display.rect?.top ?: 1e9f, 1, i)) }
    screen.inputs.forEachIndexed { i, input -> refs.add(Ref(input.rect?.top ?: 1e9f, 2, i)) }
    screen.buttons.forEachIndexed { i, button -> refs.add(Ref(button.rect?.top ?: 1e9f, 3, i)) }
    refs.sortBy { it.top }
    val groups = mutableListOf<MutableList<Ref>>()
    for (ref in refs) {
        val last = groups.lastOrNull()
        if (last != null && kotlin.math.abs(ref.top - last.first().top) <= 130f) {
            last.add(ref)
        } else {
            groups.add(mutableListOf(ref))
        }
    }
    return groups.mapNotNull { group ->
        val labels = group.filter { it.kind == 0 }.mapNotNull { screen.labels.getOrNull(it.index) }
        val displays = group.filter { it.kind == 1 }.mapNotNull { screen.displays.getOrNull(it.index) }
        val inputs = group.filter { it.kind == 2 }.mapNotNull { screen.inputs.getOrNull(it.index) }
        val buttons = group.filter { it.kind == 3 }.mapNotNull { ref ->
            screen.buttons.getOrNull(ref.index)?.let { IndexedValue(ref.index, it) }
        }
        if (labels.isEmpty() && displays.isEmpty() && inputs.isEmpty() && buttons.isEmpty()) null
        else Ddt4allRowModel(group.first().top, labels, displays, inputs, buttons)
    }
}

@Composable
private fun Ddt4allRequestExplorerSection(ddt: Ddt4allUiState, controller: org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allController) {
    SectionCard(
        title = "Request explorer",
        subtitle = "Search all requests in the selected ECU definition. Sending here is read-only.",
        actions = {
            if (ddt.ecu != null) StatusPill("${ddt.ecu.requestCount} REQUESTS", XcbColors.TextMuted)
        },
    ) {
        if (ddt.ecu == null) {
            InlineNotice("Select an ECU definition to browse its requests.", XcbColors.TextMuted)
            return@SectionCard
        }
        OutlinedTextField(
            value = ddt.requestQuery,
            onValueChange = controller::setRequestQuery,
            label = { Text("Search request name or hex bytes") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (ddt.requestQuery.isBlank()) {
                "Showing the first ${ddt.requestRows.size} of ${ddt.ecu.requestCount} requests."
            } else {
                "Showing ${ddt.requestRows.size} of ${ddt.requestTotal} matching requests."
            },
            style = MaterialTheme.typography.labelSmall,
            color = XcbColors.TextMuted,
        )
        if (ddt.requestSearching) {
            Spacer(Modifier.height(6.dp))
            Text("Searching…", style = MaterialTheme.typography.labelSmall, color = XcbColors.TextDim)
        }
        if (!ddt.requestSearching && ddt.requestRows.isEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("No matching requests.", style = MaterialTheme.typography.bodySmall, color = XcbColors.TextDim)
        }
        if (ddt.requestRows.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ddt.requestRows.forEach { summary ->
                    Ddt4allRequestRow(summary, ddt, controller)
                }
            }
        }
        ddt.requestResult?.let { result ->
            Spacer(Modifier.height(10.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = XcbColors.BackgroundElevated,
                border = BorderStroke(1.dp, XcbColors.Border),
            ) {
                Text(
                    result,
                    style = MonoStyle,
                    color = XcbColors.Text,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }
    }
}

@Composable
private fun Ddt4allRequestRow(
    summary: Ddt4allRequestSummary,
    ddt: Ddt4allUiState,
    controller: org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allController,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = XcbColors.BackgroundElevated,
        border = BorderStroke(1.dp, XcbColors.Border),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(summary.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    "${summary.sentBytes.ifBlank { "—" }} · read ${summary.readCount} · write ${summary.writeCount}",
                    style = MonoStyle,
                    color = XcbColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (summary.writeCount == 0) {
                TextButton(
                    onClick = { controller.sendRequestRead(summary.name) },
                    enabled = ddt.sessionActive && !ddt.backupRunning && !ddt.writing,
                ) {
                    Text("Read")
                }
            } else {
                Text("needs inputs", style = MaterialTheme.typography.labelSmall, color = XcbColors.TextMuted)
            }
        }
    }
}

@Composable
private fun Ddt4allLogSection(
    ddt: Ddt4allUiState,
    controller: org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allController,
    onSaveLog: () -> Unit,
) {
    SectionCard(
        title = "DDT4all log",
        subtitle = "${ddt.logs.size} event(s)",
        actions = {
            if (ddt.logs.isNotEmpty()) {
                TextButton(onClick = onSaveLog) { Text("Save log") }
                TextButton(onClick = controller::clearLogs) { Text("Clear") }
            }
        },
    ) {
        if (ddt.logs.isEmpty()) {
            Text("No DDT4all events yet.", style = MaterialTheme.typography.bodySmall, color = XcbColors.TextDim)
        } else {
            ddt.logs.takeLast(12).reversed().forEach { entry ->
                Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        formatTimeOfDay(entry.epochMs),
                        style = MonoStyle,
                        color = XcbColors.TextMuted,
                    )
                    Text(
                        entry.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = when (entry.level) {
                            "error" -> XcbColors.Danger
                            "warn" -> XcbColors.Warn
                            "ok" -> XcbColors.Good
                            else -> XcbColors.TextDim
                        },
                    )
                }
            }
        }
    }
}

private fun formatTimeOfDay(epochMs: Long): String =
    java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(epochMs))

@Composable
private fun Ddt4allBackupDialog(
    ddt: Ddt4allUiState,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Backup ECU?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Read ${ddt.backupPlanCount} unique read-only request(s) from ${ddt.backupPlanEcu ?: "this ECU"}?",
                    style = MaterialTheme.typography.bodyMedium,
                    color = XcbColors.Text,
                )
                Text(
                    "This is the same read-only request dump Pyren uses for an ECU backup. Requests are sent serially and may take several minutes. You can cancel after the current request.",
                    style = MaterialTheme.typography.bodySmall,
                    color = XcbColors.TextDim,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("Start backup") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun Ddt4allConfirmDialog(
    pending: Ddt4allPendingWrite,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Send ${pending.title}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "This DDT4all button sends a non-read request to the ECU. Confirm that the vehicle is in a safe state.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = XcbColors.TextDim,
                )
                pending.requests.forEach { request ->
                    Text(request, style = MonoStyle, color = XcbColors.Text)
                }
                pending.messages.forEach { message ->
                    Text(message, style = MaterialTheme.typography.bodySmall, color = XcbColors.Warn)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("Send", color = XcbColors.Danger) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
