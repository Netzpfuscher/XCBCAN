package org.netzpfuscher.xcb_can.transport.candlelight

import java.io.ByteArrayOutputStream
import java.util.Locale
import org.netzpfuscher.xcb_can.core.BitTiming
import org.netzpfuscher.xcb_can.core.CanFrame
import org.netzpfuscher.xcb_can.core.CanLimits
import org.netzpfuscher.xcb_can.core.TimingLimits

class GsUsbException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * USB vendor protocol used by the ElmueSoft CANable 2.5 Candlelight firmware.
 *
 * This is the gs_usb/Candlelight control protocol plus the ElmueSoft
 * "ProtocolElmue" message framing (variable-size Tx/Rx messages instead of the
 * fixed 80-byte legacy frame). The constants and layouts match
 * Firmware/Candlelight/candlelight_def.h in the CANable 2.5 firmware.
 */
object GsUsbProtocol {
    // Vendor control requests.
    const val REQ_SET_BIT_TIMING = 1
    const val REQ_SET_DEVICE_MODE = 2
    const val REQ_GET_CAPABILITIES = 4
    const val REQ_GET_DEVICE_VERSION = 5
    const val REQ_SET_BIT_TIMING_FD = 10
    const val REQ_GET_CAPABILITIES_FD = 11
    const val REQ_SET_TERMINATION = 12

    // ElmueSoft extensions (require ELM_DevFlagProtocolElmue).
    const val ELM_REQ_GET_BOARD_INFO = 20
    const val ELM_REQ_GET_LAST_ERROR = 22
    const val ELM_REQ_SET_BUSLOAD_REPORT = 23

    // Device flags.
    const val FLAG_LISTEN_ONLY = 0x00001
    const val FLAG_LOOPBACK = 0x00002
    const val FLAG_ONE_SHOT = 0x00008
    const val FLAG_TIMESTAMP = 0x00010
    const val FLAG_CAN_FD = 0x00100
    const val FLAG_BIT_TIMING_FD = 0x00400
    const val FLAG_TERMINATION = 0x00800
    const val FLAG_PROTOCOL_ELMUE = 0x04000
    const val FLAG_SEND_USB_BLOBS = 0x08000
    const val FLAG_MANUAL_RECOVER = 0x40000

    const val MODE_RESET = 0
    const val MODE_START = 1

    // Frame flags.
    const val FRAME_FDF = 0x02
    const val FRAME_BRS = 0x04
    const val FRAME_ESI = 0x08

    // CAN ID flags.
    const val CAN_ID_ERROR = 0x20000000
    const val CAN_ID_RTR = 0x40000000
    const val CAN_ID_29BIT = 0x80000000.toInt()
    const val CAN_ID_MASK_29 = 0x1FFFFFFF
    const val CAN_ID_MASK_11 = 0x000007FF

    // ElmueSoft variable-size host message types.
    const val MSG_TX_FRAME = 10
    const val MSG_TX_ECHO = 11
    const val MSG_RX_FRAME = 12
    const val MSG_ERROR = 13
    const val MSG_STRING = 14
    const val MSG_BUSLOAD = 15
    const val MSG_TX_BLOB = 16
    const val MSG_RX_BLOB = 17

    const val FEEDBACK_SUCCESS = 2

    // Tx frame: header(2) + flags(1) + can_id(4) + marker(1), then data.
    const val TX_HEADER_SIZE = 8
    // Rx frame without GS_DevFlagTimestamp: header(2) + flags(1) + can_id(4), then data.
    const val RX_HEADER_SIZE = 7

    fun encodeBitTiming(timing: BitTiming): ByteArray = byteArrayOf(
        // prop is folded into seg1 by the firmware.
        0, 0, 0, 0,
    ) + le32(timing.seg1) + le32(timing.seg2) + le32(timing.sjw) + le32(timing.brp)

    fun encodeDeviceMode(start: Boolean, flags: Int): ByteArray =
        le32(if (start) MODE_START else MODE_RESET) + le32(flags)

    fun encodeTermination(enabled: Boolean): ByteArray =
        le32(if (enabled) 1 else 0)

    fun encodeBusLoadInterval(interval: Int): ByteArray =
        byteArrayOf((interval and 0xFF).toByte())

    /**
     * Encode a transmit frame for MSG_TxFrame. Marker is zero, which the
     * firmware documents as "do not send a Tx echo". CAN-FD payloads are
     * padded to a valid FD length.
     */
    fun encodeTxFrame(frame: CanFrame): ByteArray {
        if (frame.remote && frame.fd) {
            throw GsUsbException("Remote frames are not supported in CAN-FD mode")
        }
        if (frame.remote && frame.data.isNotEmpty()) {
            throw GsUsbException("Remote frames carry no data")
        }
        val data = when {
            frame.remote -> if (frame.dlc > 0) byteArrayOf(frame.dlc.toByte()) else ByteArray(0)
            frame.fd -> padFdPayload(frame.data)
            else -> {
                if (frame.data.size > 8) {
                    throw GsUsbException("Classic CAN payload is limited to 8 bytes")
                }
                frame.data
            }
        }
        val maxId = if (frame.extended) CAN_ID_MASK_29 else CAN_ID_MASK_11
        if (frame.canId < 0 || frame.canId > maxId) {
            throw GsUsbException("CAN ID 0x${frame.canId.toString(16)} is out of range")
        }
        var wireId = frame.canId
        if (frame.extended) wireId = wireId or CAN_ID_29BIT
        if (frame.remote) wireId = wireId or CAN_ID_RTR
        val flags = buildFlags(frame.fd, frame.brs, frame.esi)

        val size = TX_HEADER_SIZE + data.size
        if (size > 255) throw GsUsbException("Transmit frame is too large")

        val out = ByteArray(size)
        out[0] = size.toByte()
        out[1] = MSG_TX_FRAME.toByte()
        out[2] = flags.toByte()
        putLe32(out, 3, wireId)
        out[7] = 0 // marker: do not request a Tx echo
        data.copyInto(out, TX_HEADER_SIZE)
        return out
    }

    private fun padFdPayload(data: ByteArray): ByteArray {
        if (data.size > 64) throw GsUsbException("CAN-FD payload is limited to 64 bytes")
        val padded = when {
            data.size <= 8 -> data.size
            data.size <= 12 -> 12
            data.size <= 16 -> 16
            data.size <= 20 -> 20
            data.size <= 24 -> 24
            data.size <= 32 -> 32
            data.size <= 48 -> 48
            else -> 64
        }
        if (padded == data.size) return data
        return data.copyOf(padded)
    }

    private fun buildFlags(fd: Boolean, brs: Boolean, esi: Boolean): Int {
        var flags = 0
        if (fd) {
            flags = flags or FRAME_FDF
            if (brs) flags = flags or FRAME_BRS
            if (esi) flags = flags or FRAME_ESI
        }
        return flags
    }

    fun parseDeviceVersion(bytes: ByteArray): GsUsbDeviceVersion {
        require(length = bytes.size, atLeast = 12, what = "device version")
        val hal = "${u8(bytes, 0)}.${u8(bytes, 1)}.${u8(bytes, 2)}"
        return GsUsbDeviceVersion(
            halVersion = hal,
            channelCount = u8(bytes, 3) + 1,
            firmwareBcd = le32(bytes, 4),
            hardwareBcd = le32(bytes, 8),
        )
    }

    fun parseCapabilities(bytes: ByteArray): GsUsbCapabilities {
        require(length = bytes.size, atLeast = 40, what = "classic capabilities")
        return GsUsbCapabilities(
            features = le32(bytes, 0),
            clockHz = le32(bytes, 4).toLong() and 0xFFFFFFFFL,
            limits = parseLimits(bytes, 8),
            dataLimits = null,
        )
    }

    fun parseCapabilitiesFd(bytes: ByteArray): GsUsbCapabilities {
        require(length = bytes.size, atLeast = 72, what = "CAN-FD capabilities")
        return GsUsbCapabilities(
            features = le32(bytes, 0),
            clockHz = le32(bytes, 4).toLong() and 0xFFFFFFFFL,
            limits = parseLimits(bytes, 8),
            dataLimits = parseLimits(bytes, 40),
        )
    }

    private fun parseLimits(bytes: ByteArray, offset: Int): TimingLimits = TimingLimits(
        brpMin = le32(bytes, offset + 20).coerceAtLeast(1),
        brpMax = le32(bytes, offset + 24).coerceAtLeast(1),
        seg1Min = le32(bytes, offset + 0).coerceAtLeast(1),
        seg1Max = le32(bytes, offset + 4).coerceAtLeast(1),
        seg2Min = le32(bytes, offset + 8).coerceAtLeast(1),
        seg2Max = le32(bytes, offset + 12).coerceAtLeast(1),
        sjwMax = le32(bytes, offset + 16).coerceAtLeast(1),
    )

    fun parseBoardInfo(bytes: ByteArray): GsUsbBoardInfo {
        require(length = bytes.size, atLeast = 56, what = "board info")
        return GsUsbBoardInfo(
            mcuDeviceId = u16(bytes, 0),
            mcuName = ascii(bytes, 2, 25),
            boardName = ascii(bytes, 27, 25),
            flags = le32(bytes, 52),
        )
    }

    fun formatBcdVersion(value: Int): String {
        if (value == 0) return "0"
        val day = bcdByte(value and 0xFF)
        val month = bcdByte((value ushr 8) and 0xFF)
        val year = bcdByte((value ushr 16) and 0xFF)
        return if (year in 0..99 && month in 1..12 && day in 1..31) {
            "%02d.%02d.%02d".format(Locale.US, year, month, day)
        } else {
            "0x%08X".format(Locale.US, value)
        }
    }

    private fun bcdByte(value: Int): Int {
        val high = (value ushr 4) and 0x0F
        val low = value and 0x0F
        if (high > 9 || low > 9) return -1
        return high * 10 + low
    }

    fun feedbackMessage(code: Int): String = when (code) {
        1 -> "RetString"
        2 -> "Success"
        '1'.code -> "InvalidCommand"
        '2'.code -> "InvalidParameter"
        '3'.code -> "AdapterMustBeOpen"
        '4'.code -> "AdapterMustBeClosed"
        '5'.code -> "ErrorFromHAL"
        '6'.code -> "UnsupportedFeature"
        '7'.code -> "TxBufferFull"
        '8'.code -> "BusIsOff"
        '9'.code -> "NoTxInSilentMode"
        ':'.code -> "BaudrateNotSet"
        ';'.code -> "OptBytesProgrFailed"
        '<'.code -> "ResetRequired"
        '='.code -> "ParamOutOfRange"
        else -> "UnknownError($code)"
    }

    fun formatDeviceError(errId: Int, errData: ByteArray): String {
        val parts = mutableListOf<String>()
        val bus = (errData.getOrNull(0)?.toInt() ?: 0) and 0x30
        parts += when (bus) {
            0x30 -> "BusOff"
            0x20 -> "ErrorPassive"
            0x10 -> "ErrorWarning"
            else -> "Active"
        }
        if ((errId and 0x40) != 0) parts += "bus-off"
        if ((errId and 0x20) != 0) parts += "no-ACK"
        if ((errId and 0x02) != 0) parts += "arbitration-lost"
        if ((errId and 0x01) != 0) parts += "tx-timeout"
        val app = errData.getOrNull(5)?.toInt() ?: 0
        if (app != 0) parts += "app=0x${app.toString(16)}"
        return parts.joinToString(" ")
    }

    private fun require(length: Int, atLeast: Int, what: String) {
        if (length < atLeast) throw GsUsbException("Invalid $what data: got $length bytes, expected at least $atLeast")
    }

    private fun ascii(bytes: ByteArray, offset: Int, count: Int): String {
        val end = minOf(bytes.size, offset + count)
        var last = offset
        while (last < end && bytes[last].toInt() and 0xFF != 0) last++
        return String(bytes, offset, last - offset, Charsets.ISO_8859_1).trim()
    }

    private fun u8(bytes: ByteArray, offset: Int): Int = bytes[offset].toInt() and 0xFF

    private fun u16(bytes: ByteArray, offset: Int): Int =
        u8(bytes, offset) or (u8(bytes, offset + 1) shl 8)

    private fun le32(bytes: ByteArray, offset: Int): Int =
        u8(bytes, offset) or
            (u8(bytes, offset + 1) shl 8) or
            (u8(bytes, offset + 2) shl 16) or
            (u8(bytes, offset + 3) shl 24)

    private fun le32(value: Int): ByteArray = ByteArray(4).also { putLe32(it, 0, value) }

    private fun putLe32(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        bytes[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        bytes[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}

data class GsUsbDeviceVersion(
    val halVersion: String,
    val channelCount: Int,
    val firmwareBcd: Int,
    val hardwareBcd: Int,
)

data class GsUsbCapabilities(
    val features: Int,
    val clockHz: Long,
    val limits: TimingLimits,
    val dataLimits: TimingLimits?,
) {
    val isElmueProtocol: Boolean get() = (features and GsUsbProtocol.FLAG_PROTOCOL_ELMUE) != 0
    val supportsFd: Boolean
        get() = (features and GsUsbProtocol.FLAG_CAN_FD) != 0 &&
            (features and GsUsbProtocol.FLAG_BIT_TIMING_FD) != 0
    val supportsTermination: Boolean get() = (features and GsUsbProtocol.FLAG_TERMINATION) != 0
}

data class GsUsbBoardInfo(
    val mcuDeviceId: Int,
    val mcuName: String,
    val boardName: String,
    val flags: Int,
)

data class GsUsbRxFrame(
    val canId: Int,
    val extended: Boolean,
    val remote: Boolean,
    val fd: Boolean,
    val brs: Boolean,
    val esi: Boolean,
    val dlc: Int,
    val data: ByteArray,
)

sealed interface GsUsbIncoming {
    data class RxFrame(val frame: GsUsbRxFrame) : GsUsbIncoming
    data class ErrorReport(val errId: Int, val errData: ByteArray) : GsUsbIncoming
    data class BusLoad(val percent: Int) : GsUsbIncoming
    data class DebugString(val text: String) : GsUsbIncoming
    data class TxEcho(val marker: Int) : GsUsbIncoming
}

/**
 * Reassembles the ElmueSoft variable-size USB messages from arbitrary bulk
 * transfer boundaries. A message starts with a one-byte total size and a
 * one-byte type. Timestamps and USB blobs are deliberately not requested, so
 * the message layouts here are the simple (timestamp-free) variants.
 */
class GsUsbStreamParser {
    private val pending = ByteArrayOutputStream()

    fun append(chunk: ByteArray): List<GsUsbIncoming> {
        pending.write(chunk)
        val bytes = pending.toByteArray()
        var position = 0
        val messages = ArrayList<GsUsbIncoming>()
        while (bytes.size - position >= 2) {
            val size = bytes[position].toInt() and 0xFF
            if (size < 2) {
                // Cannot resynchronise from a corrupt stream. Drop it.
                position = bytes.size
                break
            }
            if (bytes.size - position < size) break
            parseMessage(bytes, position, size)?.let { messages += it }
            position += size
        }
        if (position > 0) {
            pending.reset()
            if (position < bytes.size) pending.write(bytes, position, bytes.size - position)
        }
        return messages
    }

    fun clear() {
        pending.reset()
    }

    private fun parseMessage(bytes: ByteArray, offset: Int, size: Int): GsUsbIncoming? {
        val type = bytes[offset + 1].toInt() and 0xFF
        return when (type) {
            GsUsbProtocol.MSG_RX_FRAME -> parseRxFrame(bytes, offset, size)
            GsUsbProtocol.MSG_ERROR -> parseError(bytes, offset, size)
            GsUsbProtocol.MSG_BUSLOAD -> if (size >= 3) {
                GsUsbIncoming.BusLoad(bytes[offset + 2].toInt() and 0xFF)
            } else null
            GsUsbProtocol.MSG_STRING -> GsUsbIncoming.DebugString(
                String(bytes, offset + 2, size - 2, Charsets.ISO_8859_1)
            )
            GsUsbProtocol.MSG_TX_ECHO -> if (size >= 3) {
                GsUsbIncoming.TxEcho(bytes[offset + 2].toInt() and 0xFF)
            } else null
            else -> null
        }
    }

    private fun parseRxFrame(bytes: ByteArray, offset: Int, size: Int): GsUsbIncoming.RxFrame? {
        if (size < GsUsbProtocol.RX_HEADER_SIZE) return null
        val flags = bytes[offset + 2].toInt() and 0xFF
        val wireId = le32(bytes, offset + 3)
        val fd = flags and GsUsbProtocol.FRAME_FDF != 0
        val brs = fd && (flags and GsUsbProtocol.FRAME_BRS) != 0
        val esi = fd && (flags and GsUsbProtocol.FRAME_ESI) != 0
        val extended = wireId and GsUsbProtocol.CAN_ID_29BIT != 0
        val remote = wireId and GsUsbProtocol.CAN_ID_RTR != 0
        val canId = wireId and if (extended) GsUsbProtocol.CAN_ID_MASK_29 else GsUsbProtocol.CAN_ID_MASK_11
        val payload = bytes.copyOfRange(offset + GsUsbProtocol.RX_HEADER_SIZE, offset + size)
        return if (remote) {
            GsUsbIncoming.RxFrame(
                GsUsbRxFrame(
                    canId = canId,
                    extended = extended,
                    remote = true,
                    fd = false,
                    brs = false,
                    esi = false,
                    dlc = (payload.firstOrNull()?.toInt() ?: 0) and 0x0F,
                    data = ByteArray(0),
                ),
            )
        } else {
            val data = if (fd) payload else if (payload.size > 8) payload.copyOf(8) else payload
            GsUsbIncoming.RxFrame(
                GsUsbRxFrame(
                    canId = canId,
                    extended = extended,
                    remote = false,
                    fd = fd,
                    brs = brs,
                    esi = esi,
                    dlc = if (fd) CanLimits.lenToDlc(data.size) else data.size,
                    data = data,
                ),
            )
        }
    }

    private fun parseError(bytes: ByteArray, offset: Int, size: Int): GsUsbIncoming.ErrorReport? {
        if (size < 14) return null
        val errId = le32(bytes, offset + 2)
        val data = bytes.copyOfRange(offset + 6, offset + 14)
        return GsUsbIncoming.ErrorReport(errId, data)
    }

    private fun le32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
