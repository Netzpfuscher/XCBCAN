package org.netzpfuscher.xcb_can.core

import java.util.Date
import java.util.Locale

object AscCodec {
    private val classicRegex = Regex(
        """^\s*(\d+\.\d+)\s+(\d+)\s+([0-9a-fA-Fx]+)\s+(?:Rx|Tx)\s+(d|r)\s+(\d+)\s+((?:[0-9a-fA-F]{2}\s*)*)"""
    )
    private val fdRegex = Regex(
        """^\s*(\d+\.\d+)\s+CANFD\s+(\d+)\s+(?:Rx|Tx)\s+([0-9a-fA-Fx]+)\s+(\d+)\s+(\d+)\s+([0-9a-fA-F]+)\s+(\d+)\s+((?:[0-9a-fA-F]{2}\s*)*)"""
    )
    private val markerRegex = Regex("""^\s*(\d+\.\d+)\s+//\s*MARKER\s*#?(\d*):\s*(.*?)(?:\s+\([^)]*\))?\s*$""")

    fun parse(lines: Sequence<String>): ParsedTraceLines {
        val frames = mutableListOf<CanFrame>()
        val markers = mutableListOf<TraceMarker>()

        for (line in lines) {
            markerRegex.find(line)?.let { match ->
                val t = match.groupValues[1].toDoubleOrNull() ?: return@let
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
                val brs = match.groupValues[4] != "0"
                val esi = match.groupValues[5] != "0"
                val dataLen = match.groupValues[7].toIntOrNull() ?: 0
                val data = parseHex(match.groupValues[8])?.copyOfRange(0, minOf(dataLen, (match.groupValues[8].length / 2))) ?: return@let
                frames.add(
                    CanFrame(
                        timestampSec = t,
                        canId = idText.trimEnd('x', 'X').toLongOrNull(16)?.toInt() ?: return@let,
                        extended = idText.endsWith("x", ignoreCase = true) || idText.trimEnd('x', 'X').length > 3,
                        fd = true,
                        brs = brs,
                        esi = esi,
                        dlc = data.size,
                        data = data,
                    )
                )
                return@let
            }

            classicRegex.find(line)?.let { match ->
                val t = match.groupValues[1].toDoubleOrNull() ?: return@let
                val idText = match.groupValues[3]
                val remote = match.groupValues[4] == "r"
                val dataLen = match.groupValues[5].toIntOrNull() ?: 0
                val data = if (remote) ByteArray(0) else parseHex(match.groupValues[6])?.copyOfRange(0, minOf(dataLen, (match.groupValues[6].length / 2))) ?: return@let
                frames.add(
                    CanFrame(
                        timestampSec = t,
                        canId = idText.trimEnd('x', 'X').toLongOrNull(16)?.toInt() ?: return@let,
                        extended = idText.endsWith("x", ignoreCase = true) || idText.trimEnd('x', 'X').length > 3,
                        remote = remote,
                        dlc = if (remote) dataLen else data.size,
                        data = data,
                    )
                )
                return@let
            }
        }
        return ParsedTraceLines(
            frames = frames.sortedBy { it.timestampSec }.toMutableList(),
            markers = markers.sortedBy { it.timestampSec }.toMutableList(),
            absoluteTimestamps = false,
        )
    }

    private fun parseHex(text: String): ByteArray? = text.hexToBytesOrNull()

    fun makeHeader(now: Date): String =
        "date ${now}\n" +
            "base hex  timestamps absolute\n" +
            "internal events logged\n" +
            "// XCB CAN Studio Live Recording\n" +
            "Begin Triggerblock ${now}\n" +
            "   0.000000 Start of measurement\n"

    fun formatFrame(frame: CanFrame, relativeSec: Double): String {
        val idCol = if (frame.extended) {
            ("%08Xx".format(Locale.US, frame.canId and 0x1FFFFFFF)).padEnd(15, ' ')
        } else {
            "%03x".format(Locale.US, frame.canId and 0x7FF).padEnd(15, ' ')
        }
        val spaced = frame.data.joinToString(" ") { "%02x".format(Locale.US, it.toInt() and 0xFF) }
        return if (frame.fd) {
            val dlcCode = CanLimits.lenToDlc(frame.data.size).toString(16)
            val brs = if (frame.brs) 1 else 0
            val esi = if (frame.esi) 1 else 0
            val byteLen = frame.data.size
            "${String.format(Locale.US, "%11.6f", relativeSec)} CANFD 1 Rx   $idCol $brs $esi $dlcCode $byteLen $spaced    0 0 0 0 0 1\n"
        } else {
            val dir = if (frame.remote) "r" else "d"
            val length = if (frame.remote) frame.dlc else frame.data.size
            val line = "%11.6f 1   $idCol Rx   $dir $length $spaced   Length = 0 BitCount = 0 ID = ${frame.canId}\n"
            String.format(Locale.US, line, relativeSec)
        }
    }

    fun formatMarker(relativeSec: Double, label: String, index: Int, now: Date): String =
        "${String.format(Locale.US, "%11.6f", relativeSec)} // MARKER #$index: $label (${now})\n"

    const val FOOTER = "End TriggerBlock\n"
}
