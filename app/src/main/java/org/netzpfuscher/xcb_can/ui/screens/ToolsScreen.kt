package org.netzpfuscher.xcb_can.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import org.netzpfuscher.xcb_can.core.BatterySource
import org.netzpfuscher.xcb_can.storage.MarkerPresetStore
import org.netzpfuscher.xcb_can.ui.AppUiState
import org.netzpfuscher.xcb_can.ui.AppViewModel
import org.netzpfuscher.xcb_can.ui.DataSource
import org.netzpfuscher.xcb_can.ui.components.InlineNotice
import org.netzpfuscher.xcb_can.ui.components.MetricBlock
import org.netzpfuscher.xcb_can.ui.components.PathLine
import org.netzpfuscher.xcb_can.ui.components.SectionCard
import org.netzpfuscher.xcb_can.ui.components.StatusPill
import org.netzpfuscher.xcb_can.ui.components.XcbActionButton
import org.netzpfuscher.xcb_can.ui.components.XcbDropdown
import org.netzpfuscher.xcb_can.ui.components.XcbScreenColumn
import org.netzpfuscher.xcb_can.ui.components.XcbSegmentedOptions
import org.netzpfuscher.xcb_can.ui.components.XcbSwitchRow
import org.netzpfuscher.xcb_can.ui.formatClock
import org.netzpfuscher.xcb_can.ui.formatPhysical
import org.netzpfuscher.xcb_can.ui.theme.MonoStyle
import org.netzpfuscher.xcb_can.ui.theme.XcbColors

private enum class ToolTab(val label: String) {
    BATTERY("Battery cell map"),
    MARKERS("Marker presets"),
    DIAGNOSTICS("Diagnostics"),
}

@Composable
fun ToolsScreen(state: AppUiState, viewModel: AppViewModel) {
    var tabName by rememberSaveable { mutableStateOf(ToolTab.BATTERY.name) }
    val tab = ToolTab.entries.firstOrNull { it.name == tabName } ?: ToolTab.BATTERY

    XcbScreenColumn {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Battery analysis, marker presets and the diagnostics extension point.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = XcbColors.TextDim,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            StatusPill(
                text = if (state.source == DataSource.TRACE) "TRACE" else "LIVE",
                color = XcbColors.Secondary,
            )
        }

        XcbSegmentedOptions(
            options = ToolTab.entries.map { it to it.label },
            selected = tab,
            onSelect = { tabName = it.name },
        )

        when (tab) {
            ToolTab.BATTERY -> BatteryTab(state, viewModel)
            ToolTab.MARKERS -> MarkerPresetsTab(state, viewModel)
            ToolTab.DIAGNOSTICS -> DiagnosticsTab(state)
        }
    }
}

@Composable
private fun BatteryTab(state: AppUiState, viewModel: AppViewModel) {
    val battery = state.battery
    val config = battery.config
    val dbc = state.dbc

    SectionCard(
        title = "Battery cell map",
        subtitle = "Analyzes the currently selected data source. Loaded traces are read in full; live data uses the last 65 seconds.",
    ) {
        XcbDropdown(
            label = "Cell source",
            selected = config.source,
            options = listOf(
                BatterySource.DBC_PATTERN to "DBC signal pattern",
                BatterySource.XCB_PRESET to "XCB 96-cell preset",
                BatterySource.SEQUENTIAL to "Sequential frames",
            ),
            onSelect = { viewModel.updateBatteryConfig { c -> c.copy(source = it) } },
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NumericField(
                label = "Cell count",
                value = config.cellCount,
                onChange = { viewModel.updateBatteryConfig { c -> c.copy(cellCount = it) } },
                modifier = Modifier.weight(1f),
                integer = true,
            )
            OutlinedTextField(
                value = config.packCurrentSignal,
                onValueChange = { value -> viewModel.updateBatteryConfig { it.copy(packCurrentSignal = value) } },
                label = { Text("Pack current signal") },
                singleLine = true,
                modifier = Modifier.weight(1.6f),
            )
        }
        if (config.source == BatterySource.DBC_PATTERN) {
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = config.dbcPattern,
                onValueChange = { value -> viewModel.updateBatteryConfig { it.copy(dbcPattern = value) } },
                label = { Text("DBC signal pattern (regex or name)") },
                singleLine = true,
                enabled = dbc != null,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (config.source == BatterySource.SEQUENTIAL) {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                XcbTextField(
                    label = "Start CAN ID",
                    value = config.sequentialStartId,
                    onChange = { value -> viewModel.updateBatteryConfig { it.copy(sequentialStartId = value) } },
                    modifier = Modifier.weight(1f),
                )
                NumericField(
                    label = "Cells / frame",
                    value = config.sequentialPerFrame,
                    onChange = { value -> viewModel.updateBatteryConfig { it.copy(sequentialPerFrame = value) } },
                    modifier = Modifier.weight(1f),
                    integer = true,
                )
                NumericField(
                    label = "Bits / cell",
                    value = config.sequentialBits,
                    onChange = { value -> viewModel.updateBatteryConfig { it.copy(sequentialBits = value) } },
                    modifier = Modifier.weight(1f),
                    integer = true,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                XcbTextField(
                    label = "Scale",
                    value = config.sequentialScale,
                    onChange = { value -> viewModel.updateBatteryConfig { it.copy(sequentialScale = value) } },
                    modifier = Modifier.weight(1f),
                )
                XcbTextField(
                    label = "Offset",
                    value = config.sequentialOffset,
                    onChange = { value -> viewModel.updateBatteryConfig { it.copy(sequentialOffset = value) } },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NumericField(
                label = "Min |current| (A)",
                value = config.minCurrent,
                onChange = { value -> viewModel.updateBatteryConfig { it.copy(minCurrent = value) } },
                modifier = Modifier.weight(1f),
            )
            NumericField(
                label = "Min ΔI (A)",
                value = config.minDelta,
                onChange = { value -> viewModel.updateBatteryConfig { it.copy(minDelta = value) } },
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            XcbActionButton(
                text = "Refresh map",
                outlined = true,
                enabled = !battery.busy,
                onClick = { viewModel.refreshBattery(false) },
                modifier = Modifier.weight(1f),
            )
            XcbActionButton(
                text = "Calculate resistance",
                enabled = !battery.busy,
                onClick = { viewModel.refreshBattery(true) },
                modifier = Modifier.weight(1f),
            )
        }
        if (battery.busy) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
                Text(
                    "Analyzing cells…",
                    style = MaterialTheme.typography.bodySmall,
                    color = XcbColors.TextDim,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
        battery.error?.let {
            Spacer(Modifier.height(10.dp))
            InlineNotice(it, XcbColors.Danger)
        }
        if (battery.snapshot == null) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = if (battery.busy) "" else "No map calculated yet. Select a source and press Refresh map.",
                style = MaterialTheme.typography.bodyMedium,
                color = XcbColors.TextDim,
            )
        }
    }

    val snapshot = battery.snapshot
    if (snapshot != null) {
        SectionCard(
            title = "HV pack cells",
            subtitle = snapshot.sourceLabel,
            actions = {
                if (battery.resistance != null) {
                    StatusPill("RESISTANCE CALCULATED", XcbColors.Good)
                }
            },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                MetricBlock("Cells", "${snapshot.cells.size}", Modifier.weight(1f))
                MetricBlock("Min", "${String.format(Locale.US, "%.3f", snapshot.minV)} V", Modifier.weight(1f))
                MetricBlock("Max", "${String.format(Locale.US, "%.3f", snapshot.maxV)} V", Modifier.weight(1f))
                MetricBlock("Delta", "${String.format(Locale.US, "%.1f", snapshot.deltaMilliV)} mV", Modifier.weight(1f))
                MetricBlock("Mean", "${String.format(Locale.US, "%.3f", snapshot.meanV)} V", Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Sum: ${String.format(Locale.US, "%.2f", snapshot.sumV)} V",
                style = MonoStyle,
                color = XcbColors.TextDim,
            )
            Spacer(Modifier.height(12.dp))
            BatteryGrid(snapshot)
            battery.resistance?.let { result ->
                Spacer(Modifier.height(14.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = XcbColors.Primary.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, XcbColors.Primary.copy(alpha = 0.3f)),
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(
                            text = "Cell resistance: ${String.format(Locale.US, "%.2f", result.averageMilliOhm)} mΩ average",
                            style = MaterialTheme.typography.titleMedium,
                            color = XcbColors.Primary,
                        )
                        Text(
                            text = "${result.usedCells}/${snapshot.cells.size} cells · ${result.intervalCount} intervals · " +
                                "per-interval range ${String.format(Locale.US, "%.2f", result.minMilliOhm)}–" +
                                "${String.format(Locale.US, "%.2f", result.maxMilliOhm)} mΩ · " +
                                "|I|≥${result.minCurrentA} A · ΔI≥${result.minDeltaA} A",
                            style = MaterialTheme.typography.bodySmall,
                            color = XcbColors.TextDim,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BatteryGrid(snapshot: org.netzpfuscher.xcb_can.core.BatterySnapshot) {
    val min = snapshot.minV
    val span = (snapshot.maxV - min).takeIf { it > 1e-9 } ?: 1.0
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = (maxWidth / 88.dp).toInt().coerceIn(4, 12)
        val gap = 6.dp
        val tileWidth = (maxWidth - gap * (columns - 1)) / columns
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            snapshot.cells.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    for (cell in row) {
                        val ratio = ((cell.voltage - min) / span).toFloat().coerceIn(0f, 1f)
                        val fill = XcbColors.cellColor(ratio)
                        Surface(
                            modifier = Modifier.width(tileWidth).height(68.dp),
                            shape = RoundedCornerShape(9.dp),
                            color = fill.copy(alpha = 0.22f),
                            border = BorderStroke(1.dp, fill.copy(alpha = 0.55f)),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 5.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = "C${cell.idx.toString().padStart(2, '0')}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = XcbColors.TextDim,
                                )
                                Text(
                                    text = String.format(Locale.US, "%.3f", cell.voltage),
                                    style = MonoStyle,
                                    color = fill,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                )
                                if (cell.resistanceMilliOhm != null) {
                                    Text(
                                        text = String.format(Locale.US, "%.1f mΩ", cell.resistanceMilliOhm),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = XcbColors.TextDim,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.width(tileWidth)) }
                }
            }
        }
    }
}

@Composable
private fun MarkerPresetsTab(state: AppUiState, viewModel: AppViewModel) {
    var editing by rememberSaveable { mutableStateOf(false) }
    val streaming = state.adapter.streaming

    SectionCard(
        title = "Marker presets",
        subtitle = "Tap a preset to insert it immediately into the live stream and active recording.",
        actions = {
            if (streaming) {
                StatusPill("LIVE", XcbColors.Good)
            } else {
                StatusPill("OFFLINE", XcbColors.TextMuted)
            }
        },
    ) {
        XcbSwitchRow(
            label = "Edit preset labels",
            detail = if (editing) {
                "Changes are saved automatically. Turn this off to use the buttons."
            } else {
                "Configure the text of the eight buttons below."
            },
            checked = editing,
            onChange = { editing = it },
        )
        Spacer(Modifier.height(10.dp))

        if (editing) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val columns = if (maxWidth >= 600.dp) 2 else 1
                val gap = 10.dp
                val fieldWidth = (maxWidth - gap * (columns - 1)) / columns
                Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                    state.markerPresets.chunked(columns).forEachIndexed { rowIndex, row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                            row.forEachIndexed { columnIndex, label ->
                                val index = rowIndex * columns + columnIndex
                                OutlinedTextField(
                                    value = label,
                                    onValueChange = { viewModel.setMarkerPreset(index, it) },
                                    label = { Text("Preset ${index + 1}") },
                                    singleLine = true,
                                    modifier = Modifier.width(fieldWidth),
                                )
                            }
                            repeat(columns - row.size) {
                                Spacer(Modifier.width(fieldWidth))
                            }
                        }
                    }
                }
            }
        } else if (!streaming) {
            InlineNotice("Start the live stream to insert markers.", XcbColors.Warn)
            Spacer(Modifier.height(10.dp))
        }

        if (!editing) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val columns = if (maxWidth >= 700.dp) 4 else 2
                val gap = 10.dp
                val tileWidth = (maxWidth - gap * (columns - 1)) / columns
                Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                    state.markerPresets.chunked(columns).forEachIndexed { rowIndex, row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                            row.forEachIndexed { columnIndex, label ->
                                val index = rowIndex * columns + columnIndex
                                val displayLabel = label.trim().ifBlank { MarkerPresetStore.DEFAULT_PRESETS[index] }
                                MarkerPresetButton(
                                    index = index,
                                    label = label,
                                    enabled = streaming,
                                    onClick = { viewModel.addMarker(displayLabel) },
                                    modifier = Modifier.width(tileWidth),
                                )
                            }
                            repeat(columns - row.size) {
                                Spacer(Modifier.width(tileWidth))
                            }
                        }
                    }
                }
            }
            state.liveMarkers.lastOrNull()?.let { last ->
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Last marker: ${last.label} · ${formatClock(last.timestampSec)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = XcbColors.TextDim,
                )
            }
        }
    }

    SectionCard(
        title = "How markers work",
        subtitle = "Live markers and recording markers",
    ) {
        Text(
            text = "Markers are inserted at the current live time, drawn on the live chart and written into the active " +
                "BLF, candump or ASC recording. Loading a trace does not change its existing markers; start the live " +
                "stream to use these presets.",
            style = MaterialTheme.typography.bodyMedium,
            color = XcbColors.TextDim,
        )
    }
}

@Composable
private fun MarkerPresetButton(
    index: Int,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val text = label.trim().ifBlank { MarkerPresetStore.DEFAULT_PRESETS[index] }
    Surface(
        modifier = modifier
            .heightIn(min = 68.dp)
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = if (enabled) XcbColors.Primary.copy(alpha = 0.14f) else XcbColors.BackgroundElevated,
        border = BorderStroke(
            1.dp,
            if (enabled) XcbColors.Primary.copy(alpha = 0.55f) else XcbColors.Border,
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "PRESET ${index + 1}",
                style = MaterialTheme.typography.labelSmall,
                color = XcbColors.TextMuted,
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) XcbColors.Text else XcbColors.TextMuted,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun DiagnosticsTab(state: AppUiState) {
    SectionCard(
        title = "DDT4all extension",
        subtitle = "Reserved for the native ECU layout renderer.",
    ) {
        Text(
            text = "DDT4all is intentionally excluded from this build. The diagnostics boundary and reserved data paths are in place, " +
                "so a native module can be added without changing the CAN engine, storage, recorder or screens.",
            style = MaterialTheme.typography.bodyMedium,
            color = XcbColors.TextDim,
        )
        Spacer(Modifier.height(10.dp))
        if (state.diagnosticsModules.isEmpty()) {
            InlineNotice("No diagnostics module registered.", XcbColors.TextMuted)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.diagnosticsModules.forEach { module ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = XcbColors.BackgroundElevated,
                        border = BorderStroke(1.dp, XcbColors.Border),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = module.displayName,
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                StatusPill(
                                    text = if (module.available) "AVAILABLE" else "NOT PORTED",
                                    color = if (module.available) XcbColors.Good else XcbColors.Warn,
                                )
                            }
                            Text(
                                text = module.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = XcbColors.TextDim,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            module.reason?.let { reason ->
                                Text(
                                    text = reason,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = XcbColors.TextDim,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        PathLine("Reserved ECU archive", state.paths.ecuZip, accent = if (state.paths.ecuZipPresent) XcbColors.Text else XcbColors.TextMuted)
        Spacer(Modifier.height(8.dp))
        PathLine("Reserved DBC path", state.paths.expectedDbc)
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Nothing in this screen reads or extracts ecu.zip yet. When a module is registered under the ddt4all id, " +
                "it receives the CAN session, active DBC and trace through DiagnosticsRuntime.",
            style = MaterialTheme.typography.bodySmall,
            color = XcbColors.TextMuted,
        )
    }
}

@Composable
private fun NumericField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    integer: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (integer) KeyboardType.Number else KeyboardType.Decimal,
        ),
        modifier = modifier,
    )
}

@Composable
private fun XcbTextField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        modifier = modifier,
    )
}
