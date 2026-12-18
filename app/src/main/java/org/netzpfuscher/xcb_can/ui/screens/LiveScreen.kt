package org.netzpfuscher.xcb_can.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.netzpfuscher.xcb_can.core.DbcDatabase
import org.netzpfuscher.xcb_can.core.DbcSignal
import org.netzpfuscher.xcb_can.core.SignalRef
import org.netzpfuscher.xcb_can.core.SignalSeries
import org.netzpfuscher.xcb_can.core.SeriesPoint
import org.netzpfuscher.xcb_can.core.rawFromPhysical
import org.netzpfuscher.xcb_can.storage.SignalCardMode
import org.netzpfuscher.xcb_can.ui.AppUiState
import org.netzpfuscher.xcb_can.ui.AppViewModel
import org.netzpfuscher.xcb_can.ui.DataSource
import org.netzpfuscher.xcb_can.ui.Destination
import org.netzpfuscher.xcb_can.ui.components.SectionCard
import org.netzpfuscher.xcb_can.ui.components.SignalLane
import org.netzpfuscher.xcb_can.ui.components.computeValueRange
import org.netzpfuscher.xcb_can.ui.components.StatusPill
import org.netzpfuscher.xcb_can.ui.components.XcbActionButton
import org.netzpfuscher.xcb_can.ui.components.XcbDropdown
import org.netzpfuscher.xcb_can.ui.components.XcbScreenColumn
import org.netzpfuscher.xcb_can.ui.components.XcbSegmentedOptions
import org.netzpfuscher.xcb_can.ui.components.valueAt
import org.netzpfuscher.xcb_can.ui.components.visibleSlice
import org.netzpfuscher.xcb_can.ui.formatCanId
import org.netzpfuscher.xcb_can.ui.formatClock
import org.netzpfuscher.xcb_can.ui.formatDuration
import org.netzpfuscher.xcb_can.ui.formatPhysical
import org.netzpfuscher.xcb_can.ui.formatRate
import org.netzpfuscher.xcb_can.ui.theme.MonoStyle
import org.netzpfuscher.xcb_can.ui.theme.XcbColors

@Composable
fun LiveScreen(state: AppUiState, viewModel: AppViewModel) {
    XcbScreenColumn {
        if (state.trace != null) {
            XcbSegmentedOptions(
                options = listOf(DataSource.LIVE to "Live stream", DataSource.TRACE to "Loaded trace"),
                selected = state.source,
                onSelect = { viewModel.setSource(it) },
            )
        }

        SessionStrip(state, viewModel)

        if (state.dbc == null) {
            SectionCard(
                title = "DBC definition needed",
                subtitle = "The APK does not bundle a DBC. Decoded signals need a .dbc file in the data folder.",
            ) {
                Text(
                    text = state.paths.expectedDbc,
                    style = MonoStyle,
                    color = XcbColors.TextDim,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                XcbActionButton(
                    text = "Open Files & data",
                    onClick = { viewModel.setDestination(Destination.FILES) },
                )
            }
        } else if (state.activeRefs.isEmpty()) {
            SectionCard(
                title = "Choose signals",
                subtitle = "${state.dbc.messageCount} messages available from the active DBC.",
            ) {
                Text(
                    text = "Open Signals, search by CAN ID, message or signal name, then add a signal to Chart, " +
                        "Gauge, or Bits. Charted signals appear as synchronized lanes; Gauge and Bits appear as cards below.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = XcbColors.TextDim,
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    XcbActionButton(
                        text = "Browse signals",
                        onClick = { viewModel.setDestination(Destination.SIGNALS) },
                    )
                }
            }
        } else {
            ChartCard(state = state, viewModel = viewModel)
            if (state.signalCards.isNotEmpty()) {
                SignalCardGrid(state = state)
            }
        }
    }

}

@Composable
private fun SessionStrip(state: AppUiState, viewModel: AppViewModel) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = XcbColors.BackgroundElevated,
        border = BorderStroke(1.dp, XcbColors.Border),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StatusPill(
                text = when {
                    state.adapter.streaming -> "STREAMING"
                    state.adapter.connected -> "CONNECTED"
                    else -> "NO ADAPTER"
                },
                color = when {
                    state.adapter.streaming || state.adapter.connected -> XcbColors.Good
                    else -> XcbColors.TextMuted
                },
            )
            StatusPill(
                text = "${state.adapter.kind.label}",
                color = XcbColors.Primary,
            )
            if (state.recording.active) {
                StatusPill(
                    text = if (state.recording.paused) "REC PAUSED" else "REC ${state.recording.frameCount}",
                    color = XcbColors.Danger,
                )
            }
            if (state.source == DataSource.TRACE) {
                state.trace?.let { trace ->
                    StatusPill(
                        text = "${trace.name} · ${trace.frames.size} frames",
                        color = XcbColors.Secondary,
                    )
                }
                StatusPill(
                    text = formatClock(state.playback.positionSec),
                    color = XcbColors.Secondary,
                )
            } else {
                StatusPill(
                    text = "${state.liveFrameCount} frames · ${formatRate(state.frameRate)}",
                    color = XcbColors.TextDim,
                )
            }
            TextButton(
                onClick = { viewModel.setDestination(Destination.ADAPTER) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Adapter")
            }
        }
    }
}

private fun chartTimeRange(
    state: AppUiState,
    seriesMap: Map<SignalRef, SignalSeries>,
    currentTime: Double,
): Pair<Double, Double> {
    val allPoints = state.activeRefs.flatMap { seriesMap[it]?.points.orEmpty() }
    val rangeStart = when {
        state.chartWindowSec != null -> (currentTime - state.chartWindowSec).coerceAtLeast(0.0)
        allPoints.isEmpty() -> 0.0
        else -> allPoints.minOfOrNull { it.t } ?: 0.0
    }
    return rangeStart to maxOf(currentTime, rangeStart + 0.001)
}

@Composable
private fun ChartCard(
    state: AppUiState,
    viewModel: AppViewModel,
) {
    val seriesMap = if (state.source == DataSource.TRACE) state.traceSeries else state.liveSeries
    val currentTime = if (state.source == DataSource.TRACE) state.playback.positionSec else state.liveTimeSec
    val (rangeStart, rangeEnd) = chartTimeRange(state, seriesMap, currentTime)
    val markerList = if (state.source == DataSource.TRACE) state.trace?.markers.orEmpty() else state.liveMarkers

    SectionCard(
        title = "Chart",
        subtitle = if (state.chartSignals.isEmpty()) {
            "No chart signals · controls for loaded trace/cards"
        } else {
            "${state.chartSignals.size} charted · drag playback below"
        },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Window",
                style = MaterialTheme.typography.labelMedium,
                color = XcbColors.TextMuted,
            )
            XcbSegmentedOptions(
                modifier = Modifier.weight(1f),
                options = listOf(
                    10.0 to "10s",
                    30.0 to "30s",
                    60.0 to "60s",
                    null to "All",
                ),
                selected = state.chartWindowSec,
                onSelect = { viewModel.setChartWindow(it) },
            )
        }
        Spacer(Modifier.height(12.dp))

        if (state.chartSignals.isEmpty()) {
            Text(
                text = "No chart signals. Add one from Signals; gauge and bit cards still follow this time window.",
                style = MaterialTheme.typography.bodyMedium,
                color = XcbColors.TextDim,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                state.chartSignals.forEachIndexed { index, ref ->
                    SignalLane(
                        ref = ref,
                        dbc = state.dbc,
                        series = seriesMap[ref],
                        currentTimeSec = currentTime,
                        rangeStartSec = rangeStart,
                        rangeEndSec = rangeEnd,
                        markers = markerList,
                        color = XcbColors.Series[index % XcbColors.Series.size],
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatClock(rangeStart),
                style = MonoStyle,
                color = XcbColors.TextMuted,
            )
            Text(
                text = "markers: ${markerList.count { it.timestampSec in rangeStart..rangeEnd }}",
                style = MaterialTheme.typography.labelSmall,
                color = XcbColors.TextMuted,
            )
            Text(
                text = formatClock(rangeEnd),
                style = MonoStyle,
                color = XcbColors.TextMuted,
            )
        }

        if (state.source == DataSource.TRACE && state.trace != null) {
            Spacer(Modifier.height(6.dp))
            Spacer(Modifier.height(1.dp))
            PlaybackControls(state, viewModel)
        } else {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (state.adapter.streaming) "Following live traffic" else "Live stream is not running",
                    style = MaterialTheme.typography.bodyMedium,
                    color = XcbColors.TextDim,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { viewModel.setDestination(Destination.SIGNALS) }) {
                    Text("Add signals")
                }
            }
        }
    }
}

@Composable
private fun PlaybackControls(state: AppUiState, viewModel: AppViewModel) {
    val trace = state.trace ?: return
    val duration = trace.durationSec.coerceAtLeast(0.001)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            XcbActionButton(
                text = if (state.playback.playing) "Pause" else "Play",
                onClick = { viewModel.togglePlayback() },
                modifier = Modifier.weight(1f),
            )
            XcbDropdown(
                label = "Speed",
                selected = state.playback.speed,
                options = listOf(0.25 to "0.25x", 0.5 to "0.5x", 1.0 to "1x", 2.0 to "2x", 5.0 to "5x", 10.0 to "10x"),
                onSelect = { viewModel.setPlaybackSpeed(it) },
                modifier = Modifier.width(132.dp),
            )
        }
        Slider(
            value = state.playback.positionSec.toFloat().coerceIn(0f, duration.toFloat()),
            onValueChange = { viewModel.seekTrace(it.toDouble()) },
            valueRange = 0f..duration.toFloat(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${formatClock(state.playback.positionSec)} / ${formatDuration(duration)}",
                style = MonoStyle,
                color = XcbColors.TextDim,
            )
            TextButton(
                onClick = { viewModel.setPlaybackLoop(!state.playback.loop) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(if (state.playback.loop) "Loop ON" else "Loop OFF")
            }
        }
    }
}

@Composable
private fun SignalCardGrid(state: AppUiState) {
    val seriesMap = if (state.source == DataSource.TRACE) state.traceSeries else state.liveSeries
    val currentTime = if (state.source == DataSource.TRACE) state.playback.positionSec else state.liveTimeSec
    val (rangeStart, rangeEnd) = chartTimeRange(state, seriesMap, currentTime)
    val dbc = state.dbc
    val cards = state.signalCards.entries.toList()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 760.dp) 3 else 2
        val gap = 12.dp
        val tileWidth = (maxWidth - gap * (columns - 1)) / columns
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            cards.chunked(columns).forEachIndexed { rowIndex, row ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEachIndexed { columnIndex, entry ->
                        val ref = entry.key
                        val mode = entry.value
                        val index = rowIndex * columns + columnIndex
                        SignalCard(
                            ref = ref,
                            seriesPoints = seriesMap[ref]?.points.orEmpty(),
                            currentTime = currentTime,
                            rangeStart = rangeStart,
                            rangeEnd = rangeEnd,
                            dbc = dbc,
                            color = XcbColors.Series[index % XcbColors.Series.size],
                            mode = mode,
                            autoScaleGauges = state.gaugeAutoScale,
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
}

@Composable
private fun SignalCard(
    ref: SignalRef,
    seriesPoints: List<SeriesPoint>,
    currentTime: Double,
    rangeStart: Double,
    rangeEnd: Double,
    dbc: DbcDatabase?,
    color: Color,
    mode: SignalCardMode,
    autoScaleGauges: Boolean,
    modifier: Modifier = Modifier,
) {
    val signal = dbc?.signal(ref)
    val message = dbc?.message(ref.canId, ref.extended)
    val value = valueAt(seriesPoints, currentTime)?.v
    val numericText = when {
        value == null -> "—"
        signal != null -> "${formatPhysical(value)} ${signal.unit}".trim()
        else -> formatPhysical(value)
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = XcbColors.CardAlt,
        border = BorderStroke(1.dp, XcbColors.Border),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .background(color, RoundedCornerShape(50))
                )
                Text(
                    text = message?.name ?: formatCanId(ref.canId, ref.extended),
                    style = MaterialTheme.typography.labelSmall,
                    color = XcbColors.TextMuted,
                    modifier = Modifier.weight(1f).padding(start = 6.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = signal?.name ?: ref.signalName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(top = 6.dp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            when (mode) {
                SignalCardMode.GAUGE -> GaugeDisplay(
                    value = value,
                    signal = signal,
                    points = seriesPoints,
                    rangeStart = rangeStart,
                    rangeEnd = rangeEnd,
                    autoScale = autoScaleGauges,
                    valueText = numericText,
                    color = color,
                )
                SignalCardMode.BITS -> BitfieldDisplay(
                    value = value,
                    signal = signal,
                    valueText = numericText,
                    color = color,
                )
            }
        }
    }
}

@Composable
private fun GaugeDisplay(
    value: Double?,
    signal: DbcSignal?,
    points: List<SeriesPoint>,
    rangeStart: Double,
    rangeEnd: Double,
    autoScale: Boolean,
    valueText: String,
    color: Color,
) {
    val autoRange = remember(autoScale, points, rangeStart, rangeEnd) {
        if (autoScale) {
            computeValueRange(visibleSlice(points, rangeStart, rangeEnd))
        } else null
    }
    val declaredMin = signal?.minimum ?: 0.0
    val declaredMax = signal?.maximum ?: 100.0
    val dbcRange = if (declaredMin.isFinite() && declaredMax.isFinite() && declaredMax > declaredMin) {
        declaredMin to declaredMax
    } else {
        0.0 to 100.0
    }
    val (min, max) = autoRange ?: dbcRange
    val fraction = if (value == null || !value.isFinite() || max <= min) {
        0f
    } else {
        ((value - min) / (max - min)).coerceIn(0.0, 1.0).toFloat()
    }
    Box(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Canvas(modifier = Modifier.size(116.dp)) {
                val stroke = 9.dp.toPx()
                val inset = stroke / 2f
                val arcSize = Size(size.width - stroke, size.height - stroke)
                val arcTopLeft = Offset(inset, inset)
                drawArc(
                    color = XcbColors.Border,
                    startAngle = 140f,
                    sweepAngle = 260f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
                if (fraction > 0f) {
                    drawArc(
                        color = color,
                        startAngle = 140f,
                        sweepAngle = 260f * fraction,
                        useCenter = false,
                        topLeft = arcTopLeft,
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                    )
                }
            }
            Text(
                text = valueText,
                style = MaterialTheme.typography.titleLarge,
                color = if (value != null) color else XcbColors.TextMuted,
                maxLines = 1,
            )
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = formatPhysical(min),
            style = MaterialTheme.typography.labelSmall,
            color = XcbColors.TextMuted,
        )
        Text(
            text = formatPhysical(max),
            style = MaterialTheme.typography.labelSmall,
            color = XcbColors.TextMuted,
        )
    }
}

@Composable
private fun BitfieldDisplay(
    value: Double?,
    signal: DbcSignal?,
    valueText: String,
    color: Color,
) {
    val length = (signal?.length ?: 8).coerceIn(1, 64)
    val raw = if (signal != null && value != null && value.isFinite()) {
        rawFromPhysical(signal, value)
    } else null
    val mask = if (length == 64) ULong.MAX_VALUE else (1UL shl length) - 1UL
    val masked = raw?.let { it.toULong() and mask }
    val bits = masked?.toString(2)?.padStart(length, '0')
    val enumLabel = raw?.let { signal?.valueDescriptions?.get(it) }
    val descriptions = signal?.valueDescriptions.orEmpty()
    Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(
            text = enumLabel ?: valueText,
            style = MaterialTheme.typography.titleMedium,
            color = if (value != null) color else XcbColors.TextMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (enumLabel != null) {
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelSmall,
                color = XcbColors.TextDim,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = buildString {
                if (signal != null) append("payload ${signal.startBit}|${signal.length} · ")
                if (raw != null) {
                    append("raw $raw · 0x${masked?.toString(16)?.uppercase()} · ")
                } else {
                    append("raw — · ")
                }
                append("$length bits")
            },
            style = MaterialTheme.typography.labelSmall,
            color = XcbColors.TextMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(6.dp))
        if (bits == null) {
            Text("—", style = MonoStyle, color = XcbColors.TextMuted)
        } else {
            SignalBitSquares(bits = bits, color = color)
        }
        if (descriptions.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            descriptions.toSortedMap().forEach { (key, label) ->
                val active = raw == key
                Text(
                    text = "$key: $label",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (active) color else XcbColors.TextDim,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SignalBitSquares(bits: String, color: Color) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cell = 18.dp
        val gap = 4.dp
        val perRow = ((maxWidth + gap) / (cell + gap)).toInt().coerceAtLeast(1)
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            bits.chunked(perRow).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    for (bit in row) {
                        val one = bit == '1'
                        Box(
                            modifier = Modifier
                                .size(cell)
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (one) color.copy(alpha = 0.26f) else XcbColors.BackgroundElevated)
                                .border(
                                    width = 1.dp,
                                    color = if (one) color.copy(alpha = 0.55f) else XcbColors.Border.copy(alpha = 0.55f),
                                    shape = RoundedCornerShape(4.dp),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = bit.toString(),
                                color = if (one) color else XcbColors.TextMuted,
                                fontSize = 9.sp,
                                style = MonoStyle,
                            )
                        }
                    }
                }
            }
        }
    }
}
