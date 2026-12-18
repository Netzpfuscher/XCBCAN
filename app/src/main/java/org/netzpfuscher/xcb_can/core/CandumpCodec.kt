package org.netzpfuscher.xcb_can.core

import java.time.Instant
import java.util.Locale

object CandumpCodec {
    private val fdRegex = Regex("""^\s*\((\d+\.\d+)\)\s+(\S+)\s+([0-9a-fA-F]+)##([0-9a-fA-F])([0-9a-fA-F]*).*$""")
    private val classicRegex = Regex("""^\s*\((\d+\.\d+)\)\s+(\S+)\s+([0-9a-fA-F]+)#(?!#)([0-9a-fA-FRr]*).*$""")
    private val markerRegex = Regex("""^\s*#\s*\((\d+\.\d+)\)\s+MARKER\s*#?(\d*):\s*(.*?)(?:\s+\([^)]*\))?\s*$""")

    fun parse(lines: Sequence<String>): ParsedTraceLines {
        val frames = mutableListOf<CanFrame>()
        val markers = mutableListOf<TraceMarker>()
        var seenTimestamp = false
        var absolute = false

        for (line in lines) {
            markerRegex.find(line)?.let { match ->
                val t = match.groupValues[1].toDoubleOrNull() ?: return@let
                seenTimestamp = true
                absolute = absolute || t > 1_000_000_000
                markers.add(
                    TraceMarker(
                        timestampSec = t,
                        index = match.groupValues[2].toIntOrNull() ?: (markers.size + 1),
                        label = match.groupValues[3].ifBlank { "Marker" },
                    )
                )
                return@let
            }

            fdRegex.find(line)?.let { match ->
                val t = match.groupValues[1].toDoubleOrNull() ?: return@let
                val idText = match.groupValues[3]
                val flags = match.groupValues[4].toIntOrNull(16) ?: 0
                val data = parseHex(match.groupValues[5]) ?: return@let
                seenTimestamp = true
                absolute = absolute || t > 1_000_000_000
                frames.add(
                    CanFrame(
                        timestampSec = t,
                        canId = idText.toLongOrNull(16)?.toInt() ?: return@let,
                        extended = idText.length > 3,
                        fd = true,
                        brs = (flags and 1) != 0,
                        esi = (flags and 2) != 0,
                        dlc = data.size,
                        data = data,
                        epochSec = if (t > 1_000_000_000) t else null,
                    )
                )
                return@let
            }

            classicRegex.find(line)?.let { match ->
                val t = match.groupValues[1].toDoubleOrNull() ?: return@let
                val idText = match.groupValues[3]
                val body = match.groupValues[4]
                val canId = idText.toLongOrNull(16)?.toInt() ?: return@let
                val extended = idText.length > 3
                seenTimestamp = true
                absolute = absolute || t > 1_000_000_000
                val remote = body.startsWith("R", ignoreCase = true)
                val data = if (remote) ByteArray(0) else parseHex(body) ?: return@let
                frames.add(
                    CanFrame(
                        timestampSec = t,
                        canId = canId,
                        extended = extended,
                        remote = remote,
                        dlc = if (remote) body.drop(1).toIntOrNull() ?: 0 else data.size,
                        data = data,
                        epochSec = if (t > 1_000_000_000) t else null,
                    )
                )
                return@let
            }
        }

        if (!seenTimestamp && frames.isEmpty()) {
            // Still return an empty parse; the loader decides whether this is
            // an error or an empty-but-valid file.
        }
        val sortedFrames = frames.sortedBy { it.timestampSec }.toMutableList()
        val sortedMarkers = markers.sortedBy { it.timestampSec }.toMutableList()
        return ParsedTraceLines(sortedFrames, sortedMarkers, absolute)
    }

    private fun parseHex(text: String): ByteArray? = text.hexToBytesOrNull()

    fun formatFrame(frame: CanFrame): String {
        val id = if (frame.extended) {
            "%08X".format(Locale.US, frame.canId and 0x1FFFFFFF)
        } else {
            "%03X".format(Locale.US, frame.canId and 0x7FF)
        }
        val timestamp = frame.epochSec ?: frame.timestampSec
        val time = String.format(Locale.US, "(%.6f)", timestamp)
        return if (frame.fd) {
            val flags = (if (frame.brs) 1 else 0) or (if (frame.esi) 2 else 0) or 4
            "$time xcb0 $id##${flags.toString(16).uppercase(Locale.US)}${frame.dataHex}"
        } else if (frame.remote) {
            "$time xcb0 $id#R${frame.dlc}"
        } else {
            "$time xcb0 $id#${frame.dataHex}"
        }
    }

    fun formatMarker(marker: TraceMarker, baseEpochSec: Double?): String {
        val timestamp = baseEpochSec?.let { it + marker.timestampSec } ?: marker.timestampSec
        val label = marker.label.replace("\n", " ").replace("\r", " ")
        return "# (${String.format(Locale.US, "%.6f", timestamp)}) MARKER #${marker.index}: $label"
    }

    fun formatMarkerLine(label: String, timestampSec: Double, index: Int): String {
        val clean = label.replace("\n", " ").replace("\r", " ").trim().ifEmpty { "Marker #$index" }
        val iso = Instant.ofEpochSecond(timestampSec.toLong()).toString()
        return "# (${String.format(Locale.US, "%.6f", timestampSec)}) MARKER #$index: $clean ($iso)"
    }
}
