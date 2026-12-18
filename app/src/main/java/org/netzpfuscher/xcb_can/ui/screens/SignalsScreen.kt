package org.netzpfuscher.xcb_can.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.netzpfuscher.xcb_can.core.CanFrame
import org.netzpfuscher.xcb_can.core.DbcDatabase
import org.netzpfuscher.xcb_can.core.DbcMessage
import org.netzpfuscher.xcb_can.core.DbcSignal
import org.netzpfuscher.xcb_can.core.E2eResult
import org.netzpfuscher.xcb_can.core.MessageKey
import org.netzpfuscher.xcb_can.core.SignalRef
import org.netzpfuscher.xcb_can.storage.SignalCardMode
import org.netzpfuscher.xcb_can.ui.AppUiState
import org.netzpfuscher.xcb_can.ui.AppViewModel
import org.netzpfuscher.xcb_can.ui.components.BitMatrix
import org.netzpfuscher.xcb_can.ui.components.SectionCard
import org.netzpfuscher.xcb_can.ui.components.StatusPill
import org.netzpfuscher.xcb_can.ui.components.XcbActionButton
import org.netzpfuscher.xcb_can.ui.components.XcbCheckRow
import org.netzpfuscher.xcb_can.ui.formatCanId
import org.netzpfuscher.xcb_can.ui.formatHexBytes
import org.netzpfuscher.xcb_can.ui.theme.MonoStyle
import org.netzpfuscher.xcb_can.ui.theme.XcbColors

@Composable
fun SignalsScreen(state: AppUiState, viewModel: AppViewModel) {
    var query by remember { mutableStateOf("") }
    var observedOnly by remember { mutableStateOf(false) }
    var expandedKey by remember { mutableStateOf<MessageKey?>(null) }

    val dbc = state.dbc
    val normalizedQuery = query.trim().lowercase()
    val dbcMessages = (dbc?.messages?.values?.sortedBy { it.canId }.orEmpty()).filter { message ->
        (!observedOnly || state.latestFrames.containsKey(MessageKey(message.canId, message.extended))) &&
            matchesQuery(message, normalizedQuery)
    }
    val rawKeys = state.latestFrames.keys
        .filter { key -> dbc?.message(key.canId, key.extended) == null }
        .filter { key -> matchesRaw(key, normalizedQuery) }
        .sortedWith(compareBy<MessageKey> { it.canId }.thenBy { it.extended })

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            val gaugeCount = state.signalCards.values.count { it == SignalCardMode.GAUGE }
            val bitsCount = state.signalCards.values.count { it == SignalCardMode.BITS }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = if (dbc == null) {
                        "No DBC loaded. Observed raw IDs are listed below."
                    } else {
                        "${dbc.messageCount} messages · ${dbc.signalCount} signals · ${dbc.fdMessageCount} FD definitions"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = XcbColors.TextDim,
                    modifier = Modifier.weight(1f),
                )
                if (state.chartSignals.isNotEmpty() || state.signalCards.isNotEmpty()) {
                    StatusPill(
                        "${state.chartSignals.size} chart · $gaugeCount gauge · $bitsCount bits",
                        XcbColors.Primary,
                    )
                }
            }
        }

        if (dbc == null) {
            item {
                SectionCard(
                    title = "DBC file",
                    subtitle = state.paths.expectedDbc,
                ) {
                    Text(
                        text = "This native build never bundles a DBC or ecu.zip. Put a DBC in the external data folder and load it on the Files tab.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = XcbColors.TextDim,
                    )
                    Spacer(Modifier.height(10.dp))
                    XcbActionButton(
                        text = "Open Files & data",
                        onClick = { viewModel.setDestination(org.netzpfuscher.xcb_can.ui.Destination.FILES) },
                    )
                }
            }
        }

        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Search CAN ID, message or signal") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = XcbColors.TextDim) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item {
            XcbCheckRow(
                label = "Only IDs observed in the current trace/live stream",
                checked = observedOnly,
                onChange = { observedOnly = it },
            )
        }

        items(
            items = dbcMessages,
            key = { "dbc-${it.canId}-${it.extended}" },
        ) { message ->
            val key = MessageKey(message.canId, message.extended)
            MessageCard(
                key = key,
                message = message,
                latestFrame = state.latestFrames[key],
                expanded = expandedKey == key,
                chartSignals = state.chartSignals,
                signalCards = state.signalCards,
                dbc = dbc,
                e2e = state.e2e,
                e2eAnalyzed = state.e2e.containsKey(key),
                onToggle = {
                    expandedKey = if (expandedKey == key) null else key
                },
                onAnalyze = { viewModel.analyzeE2e(key) },
                onToggleChart = { viewModel.toggleChartSignal(it) },
                onToggleCard = { ref, mode -> viewModel.toggleSignalCard(ref, mode) },
            )
        }

        if (rawKeys.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Unmapped CAN IDs",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${rawKeys.size}",
                        style = MaterialTheme.typography.labelLarge,
                        color = XcbColors.TextMuted,
                    )
                }
            }
            items(
                items = rawKeys,
                key = { "raw-${it.canId}-${it.extended}" },
            ) { key ->
                MessageCard(
                    key = key,
                    message = null,
                    latestFrame = state.latestFrames[key],
                    expanded = expandedKey == key,
                    chartSignals = state.chartSignals,
                    signalCards = state.signalCards,
                    dbc = dbc,
                    e2e = state.e2e,
                    e2eAnalyzed = state.e2e.containsKey(key),
                    onToggle = {
                        expandedKey = if (expandedKey == key) null else key
                    },
                    onAnalyze = { viewModel.analyzeE2e(key) },
                    onToggleChart = { viewModel.toggleChartSignal(it) },
                    onToggleCard = { ref, mode -> viewModel.toggleSignalCard(ref, mode) },
                )
            }
        }

        if (dbcMessages.isEmpty() && rawKeys.isEmpty()) {
            item {
                SectionCard(title = "No matching signals") {
                    Text(
                        text = if (query.isBlank()) "No messages are available yet." else "Nothing matched \"$query\".",
                        style = MaterialTheme.typography.bodyMedium,
                        color = XcbColors.TextDim,
                    )
                }
            }
        }

        item { Spacer(Modifier.height(20.dp)) }
    }
}

@Composable
private fun MessageCard(
    key: MessageKey,
    message: DbcMessage?,
    latestFrame: CanFrame?,
    expanded: Boolean,
    chartSignals: List<SignalRef>,
    signalCards: Map<SignalRef, SignalCardMode>,
    dbc: DbcDatabase?,
    e2e: Map<MessageKey, E2eResult?>,
    e2eAnalyzed: Boolean,
    onToggle: () -> Unit,
    onAnalyze: () -> Unit,
    onToggleChart: (SignalRef) -> Unit,
    onToggleCard: (SignalRef, SignalCardMode) -> Unit,
) {
    if (expanded) {
        LaunchedEffect(key) { onAnalyze() }
    }
    val displayName = message?.name ?: "Raw frame"
    val borderColor = if (expanded) XcbColors.Primary.copy(alpha = 0.45f) else XcbColors.Border

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggle() },
        shape = RoundedCornerShape(16.dp),
        color = XcbColors.Card,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StatusPill(formatCanId(key.canId, key.extended), XcbColors.Primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = buildString {
                            if (message != null) {
                                append("DLC ${message.dlc} · ${message.transmitter}")
                            } else {
                                append("Not described by the active DBC")
                            }
                            if (latestFrame != null) {
                                append(" · ${latestFrame.data.size} B observed")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = XcbColors.TextDim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = latestFrame?.let { formatHexBytes(it.data) } ?: "no frame yet",
                        style = MonoStyle,
                        color = if (latestFrame != null) XcbColors.Text else XcbColors.TextMuted,
                        maxLines = 1,
                    )
                    Text(
                        text = if (expanded) "Tap to collapse" else "Tap to inspect",
                        style = MaterialTheme.typography.labelSmall,
                        color = XcbColors.TextMuted,
                    )
                }
            }

            if (expanded) {
                Spacer(Modifier.height(12.dp))
                HorizontalRule()
                Spacer(Modifier.height(12.dp))
                if (latestFrame == null) {
                    Text(
                        text = "No frames for this ID in the current source.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = XcbColors.TextDim,
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Latest payload",
                            style = MaterialTheme.typography.labelMedium,
                            color = XcbColors.TextMuted,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = formatHexBytes(latestFrame.data),
                            style = MonoStyle,
                            color = XcbColors.TextDim,
                            maxLines = 1,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    BitMatrix(latestFrame.data)
                }
                if (message != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "Signals",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Spacer(Modifier.height(4.dp))
                    for (signal in message.signals) {
                        val ref = SignalRef(message.canId, signal.name, message.extended)
                        val cardMode = signalCards[ref]
                        SignalRow(
                            signal = signal,
                            frame = latestFrame,
                            dbc = dbc,
                            chartActive = chartSignals.contains(ref),
                            gaugeActive = cardMode == SignalCardMode.GAUGE,
                            bitsActive = cardMode == SignalCardMode.BITS,
                            onToggleChart = { onToggleChart(ref) },
                            onToggleGauge = { onToggleCard(ref, SignalCardMode.GAUGE) },
                            onToggleBits = { onToggleCard(ref, SignalCardMode.BITS) },
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                E2ePanel(
                    result = e2e[key],
                    analyzed = e2eAnalyzed && latestFrame != null,
                    hasFrames = latestFrame != null,
                )
            }
        }
    }
}

@Composable
private fun SignalRow(
    signal: DbcSignal,
    frame: CanFrame?,
    dbc: DbcDatabase?,
    chartActive: Boolean,
    gaugeActive: Boolean,
    bitsActive: Boolean,
    onToggleChart: () -> Unit,
    onToggleGauge: () -> Unit,
    onToggleBits: () -> Unit,
) {
    val value = if (frame != null && dbc != null) dbc.decode(frame, signal)?.physical else null
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = signal.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${signal.startBit}|${signal.length}@${if (signal.littleEndian) "Intel" else "Motorola"} " +
                        "${if (signal.signed) "signed" else "unsigned"} · ×${signal.scale} +${signal.offset}",
                    style = MaterialTheme.typography.labelSmall,
                    color = XcbColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = if (value != null && dbc != null) {
                    "${dbc.formatValue(signal, value)} ${signal.unit}".trim()
                } else {
                    "—"
                },
                style = MonoStyle,
                color = if (value != null) XcbColors.Text else XcbColors.TextMuted,
                modifier = Modifier.width(140.dp),
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SignalTargetChip("Chart", chartActive, onClick = onToggleChart)
            SignalTargetChip("Gauge", gaugeActive, onClick = onToggleGauge)
            SignalTargetChip("Bits", bitsActive, onClick = onToggleBits)
        }
    }
}

@Composable
private fun SignalTargetChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = if (active) XcbColors.Primary.copy(alpha = 0.16f) else XcbColors.BackgroundElevated,
        border = BorderStroke(
            1.dp,
            if (active) XcbColors.Primary.copy(alpha = 0.75f) else XcbColors.Border,
        ),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (active) XcbColors.Primary else XcbColors.TextDim,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun E2ePanel(result: E2eResult?, analyzed: Boolean, hasFrames: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = XcbColors.BackgroundElevated,
        border = BorderStroke(1.dp, XcbColors.Border),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "E2E / rolling counter discovery",
                    style = MaterialTheme.typography.labelMedium,
                    color = XcbColors.TextMuted,
                    modifier = Modifier.weight(1f),
                )
                if (analyzed) {
                    StatusPill(
                        text = when {
                            result == null -> "NO MATCH"
                            result.detected -> "DETECTED"
                            else -> "PARTIAL"
                        },
                        color = when {
                            result == null -> XcbColors.TextMuted
                            result.detected -> XcbColors.Good
                            else -> XcbColors.Warn
                        },
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            when {
                !hasFrames -> Text(
                    "No frames available to analyze.",
                    style = MaterialTheme.typography.bodySmall,
                    color = XcbColors.TextDim,
                )
                !analyzed -> Text(
                    "Analyzing frames…",
                    style = MaterialTheme.typography.bodySmall,
                    color = XcbColors.TextDim,
                )
                result == null -> Text(
                    "Not enough varying data to identify an E2E layout.",
                    style = MaterialTheme.typography.bodySmall,
                    color = XcbColors.TextDim,
                )
                else -> {
                    Text(
                        text = result.algorithm,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = result.note,
                        style = MaterialTheme.typography.bodySmall,
                        color = XcbColors.TextDim,
                    )
                    if (result.crcByte != null) {
                        Text(
                            text = "CRC byte: ${result.crcByte}",
                            style = MaterialTheme.typography.bodySmall,
                            color = XcbColors.TextDim,
                        )
                    }
                    for (counter in result.counters) {
                        Text(
                            text = "Counter: byte ${counter.byteIndex} ${counter.nibble.name.lowercase()} nibble · " +
                                "${counter.unique} values · ${(counter.matchRatio * 100).toInt()}% sequential",
                            style = MaterialTheme.typography.bodySmall,
                            color = XcbColors.TextDim,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HorizontalRule() {
    Spacer(
        Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(XcbColors.Border)
    )
}

private fun matchesQuery(message: DbcMessage, query: String): Boolean {
    if (query.isEmpty()) return true
    val id = formatCanId(message.canId, message.extended).lowercase()
    if (id.contains(query) || message.canId.toString().contains(query)) return true
    if (message.name.lowercase().contains(query)) return true
    return message.signals.any { it.name.lowercase().contains(query) }
}

private fun matchesRaw(key: MessageKey, query: String): Boolean {
    if (query.isEmpty()) return true
    val id = formatCanId(key.canId, key.extended).lowercase()
    return id.contains(query) || key.canId.toString().contains(query)
}
