package org.netzpfuscher.xcb_can.core

enum class TraceFormat(val label: String) {
    BLF("Vector BLF"),
    ASC("Vector ASCII"),
    CANDUMP("candump"),
}

data class TraceMarker(
    val timestampSec: Double,
    val index: Int,
    val label: String,
)

/**
 * A loaded trace. Timestamps in [frames] and [markers] are relative to the
 * first frame; [baseEpochSec] is set when the source provided absolute time.
 *
 * Kept as a normal class (identity equality) because UI state references it.
 */
class CanTrace(
    val name: String,
    val sourcePath: String?,
    val format: TraceFormat,
    val frames: List<CanFrame>,
    val markers: List<TraceMarker>,
    val baseEpochSec: Double?,
    val sourceSizeBytes: Long,
) {
    val durationSec: Double
        get() = frames.lastOrNull()?.timestampSec ?: markers.maxOfOrNull { it.timestampSec } ?: 0.0
    val fdCount: Int get() = frames.count { it.fd }
    val classicCount: Int get() = frames.size - fdCount
    val uniqueIds: Int get() = frames.asSequence().map { it.canId to it.extended }.distinct().count()
}

class TraceException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class ParsedTraceLines(
    val frames: MutableList<CanFrame>,
    val markers: MutableList<TraceMarker>,
    val absoluteTimestamps: Boolean,
)

/** Returns a trace whose first frame is at t=0. */
fun normalizedTrace(
    name: String,
    sourcePath: String?,
    format: TraceFormat,
    frames: List<CanFrame>,
    markers: List<TraceMarker>,
    absoluteTimestamps: Boolean,
    sourceSizeBytes: Long,
    sourceStartEpochSec: Double? = null,
): CanTrace {
    if (frames.isEmpty() && markers.isEmpty()) {
        throw TraceException("$name contains no CAN frames or markers")
    }
    val frameStart = frames.minOfOrNull { it.timestampSec }
    val markerStart = markers.minOfOrNull { it.timestampSec }
    val t0 = listOfNotNull(frameStart, markerStart).minOrNull() ?: 0.0
    val baseEpoch = when {
        sourceStartEpochSec != null -> sourceStartEpochSec
        absoluteTimestamps -> t0
        else -> null
    }
    val sortedFrames = frames.sortedBy { it.timestampSec }.map { frame ->
        val rel = (frame.timestampSec - t0).coerceAtLeast(0.0)
        val epoch = if (baseEpoch != null) baseEpoch + rel else frame.epochSec
        frame.copy(timestampSec = rel, epochSec = epoch)
    }
    val sortedMarkers = markers.sortedBy { it.timestampSec }.mapIndexed { idx, marker ->
        marker.copy(
            timestampSec = (marker.timestampSec - t0).coerceAtLeast(0.0),
            index = marker.index.takeIf { it > 0 } ?: (idx + 1),
        )
    }
    return CanTrace(
        name = name,
        sourcePath = sourcePath,
        format = format,
        frames = sortedFrames,
        markers = sortedMarkers,
        baseEpochSec = baseEpoch,
        sourceSizeBytes = sourceSizeBytes,
    )
}
