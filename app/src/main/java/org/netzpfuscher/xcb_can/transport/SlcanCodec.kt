package org.netzpfuscher.xcb_can.transport

import java.util.Locale
import org.netzpfuscher.xcb_can.core.CanFrame
import org.netzpfuscher.xcb_can.core.CanLimits
import org.netzpfuscher.xcb_can.core.TimingLimits

data class SlcanFrame(
    val frame: CanFrame?,
    val isErrorReport: Boolean = false,
    val busLoadPct: Int? = null,
    val busState: String? = null,
    val rxErrors: Int? = null,
    val txErrors: Int? = null,
    val log: String? = null,
)

object SlcanCodec {
    private val feedbackText = mapOf(
        '1' to "InvalidCommand",
        '2' to "InvalidParameter",
        '3' to "AdapterMustBeOpen",
        '4' to "AdapterMustBeClosed",
        '5' to "ErrorFromHAL",
        '6' to "UnsupportedFeature",
        '7' to "TxBufferFull",
        '8' to "BusIsOff",
        '9' to "NoTxInSilentMode",
        ':' to "BaudrateNotSet",
        ';' to "OptBytesProgrFailed",
        '<' to "ResetRequired",
        '=' to "ParamOutOfRange",
    )

    fun feedbackMessage(code: Char): String = feedbackText[code] ?: "UnknownError"

    fun parseFrame(line: String, timestampSec: Double, epochSec: Double): CanFrame? {
        if (line.isEmpty()) return null
        val first = line[0]
        if (first !in "tTrRdDbB") return null
        val extended = first == first.uppercaseChar() && first.isLetter()
        val remote = first == 'r' || first == 'R'
        val fd = first == 'd' || first == 'D' || first == 'b' || first == 'B'
        val brs = first == 'b' || first == 'B'
        val idLen = if (extended) 8 else 3
        if (line.length < 1 + idLen + 1) return null
        val canId = line.substring(1, 1 + idLen).toLongOrNull(16)?.toInt() ?: return null
        val dlc = line[1 + idLen].digitToIntOrNull(16) ?: return null
        var body = line.substring(1 + idLen + 1)
        var esi = false
        if (fd && body.endsWith("S")) {
            esi = true
            body = body.dropLast(1)
        }
        val byteLength = CanLimits.dlcToLen(dlc)
        val data = if (remote) {
            ByteArray(0)
        } else {
            val expectedHex = minOf(body.length, byteLength * 2)
            val usable = expectedHex - (expectedHex % 2)
            body.substring(0, usable).chunked(2).mapNotNull { it.toIntOrNull(16)?.toByte() }.toByteArray()
        }
        return CanFrame(
            timestampSec = timestampSec,
            epochSec = epochSec,
            canId = canId,
            extended = extended,
            remote = remote,
            fd = fd,
            brs = brs,
            esi = esi,
            dlc = dlc,
            data = data,
        )
    }

    fun encode(frame: CanFrame): String {
        val extended = frame.extended || frame.canId > 0x7FF
        val idHex = if (extended) {
            "%08X".format(Locale.US, frame.canId and 0x1FFFFFFF)
        } else {
            "%03X".format(Locale.US, frame.canId and 0x7FF)
        }
        val command = when {
            frame.remote && !frame.fd -> if (extended) "R" else "r"
            frame.fd && frame.brs -> if (extended) "B" else "b"
            frame.fd -> if (extended) "D" else "d"
            else -> if (extended) "T" else "t"
        }
        val dlc = if (frame.remote) {
            frame.dlc.coerceIn(0, 8)
        } else {
            CanLimits.lenToDlc(frame.data.size.coerceAtMost(64))
        }
        val dlcHex = dlc.toString(16).uppercase(Locale.US)
        if (frame.remote) return "$command$idHex$dlcHex"
        val dataLength = CanLimits.dlcToLen(dlc)
        val padded = ByteArray(dataLength)
        frame.data.copyInto(padded, 0, 0, minOf(frame.data.size, dataLength))
        return "$command$idHex$dlcHex${padded.joinToString("") { "%02X".format(Locale.US, it.toInt() and 0xFF) }}"
    }

    fun parseVersionResponse(line: String): AdapterInfo {
        val values = mutableMapOf<String, String>()
        for (part in line.removePrefix("+").split('\t', ';')) {
            val idx = part.indexOf(':')
            if (idx > 0) values[part.substring(0, idx).trim().lowercase()] = part.substring(idx + 1).trim()
        }
        val limitNumbers = values["limits"]?.split(',')?.mapNotNull { it.trim().toIntOrNull() } ?: emptyList()
        val firmwareRaw = values["firmware"] ?: ""
        return AdapterInfo(
            transport = "ElmüSoft SLCAN (USB CDC-ACM)",
            board = values["board"] ?: "Unknown",
            mcu = values["mcu"] ?: "Unknown",
            firmwareVersion = firmwareRaw.ifBlank { "Unknown" },
            slcanVersion = values["slcan"] ?: "",
            clockMhz = values["clock"]?.toLongOrNull() ?: 160L,
            channels = values["channels"]?.toIntOrNull() ?: 1,
            serial = values["serial"] ?: "",
            supportsFd = (limitNumbers.getOrNull(4) ?: 0) > 0,
            supportsTermination = true,
            nominalLimits = TimingLimits(
                brpMax = limitNumbers.getOrNull(0) ?: 512,
                seg1Max = limitNumbers.getOrNull(1) ?: 256,
                seg2Max = limitNumbers.getOrNull(2) ?: 128,
                sjwMax = limitNumbers.getOrNull(3) ?: 128,
            ),
            dataLimits = TimingLimits(
                brpMax = limitNumbers.getOrNull(4) ?: 0,
                seg1Max = limitNumbers.getOrNull(5) ?: 0,
                seg2Max = limitNumbers.getOrNull(6) ?: 0,
                sjwMax = limitNumbers.getOrNull(7) ?: 0,
            ),
            details = line,
        )
    }

    fun parseStatusLine(line: String): SlcanFrame {
        if (line.startsWith("L") && line.length > 1) {
            val pct = line.substring(1).toIntOrNull()
            if (pct != null) return SlcanFrame(null, busLoadPct = pct)
        }
        if (line.startsWith("E") && line.length >= 9) {
            val b0 = line.substring(1, 3).toIntOrNull(16) ?: return SlcanFrame(null)
            val appFlags = line.substring(3, 5).toIntOrNull(16)
            val txErr = line.substring(5, 7).toIntOrNull(16)
            val rxErr = line.substring(7, 9).toIntOrNull(16)
            val state = when (b0 and 0x30) {
                0x30 -> "BusOff"
                0x20 -> "ErrorPassive"
                0x10 -> "ErrorWarning"
                else -> "Active"
            }
            return SlcanFrame(
                frame = null,
                isErrorReport = true,
                busState = state,
                rxErrors = rxErr,
                txErrors = txErr,
                log = "bus=0x${b0.toString(16)} app=${appFlags?.toString(16) ?: "?"}",
            )
        }
        if (line.startsWith(">")) return SlcanFrame(null, log = line.drop(1))
        return SlcanFrame(null)
    }
}
