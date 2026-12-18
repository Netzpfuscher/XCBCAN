package org.netzpfuscher.xcb_can.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.netzpfuscher.xcb_can.core.DbcDatabase
import org.netzpfuscher.xcb_can.core.SeriesPoint
import org.netzpfuscher.xcb_can.core.SignalRef
import org.netzpfuscher.xcb_can.core.SignalSeries
import org.netzpfuscher.xcb_can.core.TraceMarker
import org.netzpfuscher.xcb_can.ui.formatCanId
import org.netzpfuscher.xcb_can.ui.formatPhysical
import org.netzpfuscher.xcb_can.ui.theme.MonoStyle
import org.netzpfuscher.xcb_can.ui.theme.XcbColors

@Composable
fun SignalLane(
    ref: SignalRef,
    dbc: DbcDatabase?,
    series: SignalSeries?,
    currentTimeSec: Double,
    rangeStartSec: Double,
    rangeEndSec: Double,
    markers: List<TraceMarker>,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val points = series?.points.orEmpty()
    val signal = dbc?.signal(ref)
    val message = dbc?.message(ref.canId, ref.extended)
    val current = valueAt(points, currentTimeSec)?.v
    val visible = remember(points, rangeStartSec, rangeEndSec) {
        visibleSlice(points, rangeStartSec, rangeEndSec)
    }
    val yRange = remember(visible) { computeValueRange(visible) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(XcbColors.CardAlt.copy(alpha = 0.55f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(RoundedCornerShape(50))
                    .background(color)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 8.dp)
            ) {
                Text(
                    text = signal?.name ?: ref.signalName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${message?.name ?: formatCanId(ref.canId, ref.extended)} · ${formatCanId(ref.canId, ref.extended)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = XcbColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = if (current != null && signal != null) {
                    "${dbc?.formatValue(signal, current)} ${signal.unit}".trim()
                } else {
                    "—"
                },
                style = MonoStyle,
                color = color,
                maxLines = 1,
                modifier = Modifier.padding(start = 10.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        SignalPlot(
            points = visible,
            valueRange = yRange,
            rangeStartSec = rangeStartSec,
            rangeEndSec = rangeEndSec,
            markers = markers,
            color = color,
            modifier = Modifier
                .fillMaxWidth()
                .height(66.dp),
        )
    }
}

@Composable
private fun SignalPlot(
    points: List<SeriesPoint>,
    valueRange: Pair<Double, Double>,
    rangeStartSec: Double,
    rangeEndSec: Double,
    markers: List<TraceMarker>,
    color: Color,
    modifier: Modifier = Modifier,
) {
    androidx.compose.foundation.Canvas(modifier = modifier) {
        val width = size.width
        val height = size.height
        if (width <= 0f || height <= 0f) return@Canvas
        val gridColor = XcbColors.Border.copy(alpha = 0.55f)
        for (i in 0..3) {
            val y = height * i / 3f
            drawLine(gridColor, Offset(0f, y), Offset(width, y), strokeWidth = 1f)
        }
        val (minV, maxV) = valueRange
        val span = (maxV - minV).takeIf { it > 0.0 } ?: 1.0
        val timeSpan = (rangeEndSec - rangeStartSec).takeIf { it > 1e-9 } ?: 1.0

        for (marker in markers) {
            if (marker.timestampSec < rangeStartSec || marker.timestampSec > rangeEndSec) continue
            val x = ((marker.timestampSec - rangeStartSec) / timeSpan * width).toFloat()
            drawLine(
                color = XcbColors.Marker.copy(alpha = 0.55f),
                start = Offset(x, 0f),
                end = Offset(x, height),
                strokeWidth = 1.2.dp.toPx(),
            )
        }

        clipRect {
            if (points.isEmpty()) {
                return@clipRect
            }
            if (points.size == 1) {
                val p = points.first()
                val x = ((p.t - rangeStartSec) / timeSpan * width).toFloat()
                val y = (height - ((p.v - minV) / span * height)).toFloat()
                drawCircle(color = color, radius = 3.dp.toPx(), center = Offset(x, y))
                return@clipRect
            }
            val path = Path()
            var started = false
            for (point in points) {
                val x = ((point.t - rangeStartSec) / timeSpan * width).toFloat()
                val y = (height - ((point.v - minV) / span * height)).toFloat()
                if (!started) {
                    path.moveTo(x, y)
                    started = true
                } else {
                    path.lineTo(x, y)
                }
            }
            drawPath(
                path = path,
                color = color,
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}

@Composable
fun BitMatrix(
    data: ByteArray,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        for (byteIndex in data.indices) {
            val value = data[byteIndex].toInt() and 0xFF
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(end = 3.dp),
            ) {
                Text(
                    text = String.format("%02X", value),
                    style = MonoStyle,
                    color = XcbColors.TextDim,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
                for (bit in 7 downTo 0) {
                    val one = ((value ushr bit) and 1) == 1
                    Box(
                        modifier = Modifier
                            .padding(vertical = 1.dp)
                            .size(21.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (one) XcbColors.Primary.copy(alpha = 0.26f) else XcbColors.BackgroundElevated)
                            .border(
                                width = 1.dp,
                                color = if (one) XcbColors.Primary.copy(alpha = 0.55f) else XcbColors.Border.copy(alpha = 0.55f),
                                shape = RoundedCornerShape(4.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (one) "1" else "0",
                            color = if (one) XcbColors.Primary else XcbColors.TextMuted,
                            fontSize = 10.sp,
                            style = MonoStyle,
                        )
                    }
                }
            }
        }
    }
}

fun valueAt(points: List<SeriesPoint>, timeSec: Double): SeriesPoint? {
    if (points.isEmpty()) return null
    var low = 0
    var high = points.size - 1
    var found: SeriesPoint? = null
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (points[mid].t <= timeSec) {
            found = points[mid]
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    return found
}

fun visibleSlice(points: List<SeriesPoint>, start: Double, end: Double): List<SeriesPoint> {
    if (points.isEmpty()) return emptyList()
    var low = 0
    var high = points.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (points[mid].t <= end) low = mid + 1 else high = mid
    }
    val endExclusive = low
    if (endExclusive <= 0) return emptyList()
    val firstIndex = points.indexOfFirst { it.t >= start }.let { if (it < 0) endExclusive - 1 else it }
    val from = (firstIndex - 1).coerceAtLeast(0)
    if (from >= endExclusive) return emptyList()
    return points.subList(from, endExclusive)
}

internal fun computeValueRange(points: List<SeriesPoint>): Pair<Double, Double> {
    if (points.isEmpty()) return 0.0 to 1.0
    var min = points.first().v
    var max = points.first().v
    for (point in points) {
        if (point.v < min) min = point.v
        if (point.v > max) max = point.v
    }
    if (min == max) {
        val pad = if (min == 0.0) 1.0 else kotlin.math.abs(min) * 0.05
        return (min - pad) to (max + pad)
    }
    val pad = (max - min) * 0.08
    return (min - pad) to (max + pad)
}
