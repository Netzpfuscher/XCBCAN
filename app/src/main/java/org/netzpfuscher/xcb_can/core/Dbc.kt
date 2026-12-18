package org.netzpfuscher.xcb_can.core

import java.util.Locale
import kotlin.math.roundToLong

data class DbcSignal(
    val name: String,
    val startBit: Int,
    val length: Int,
    /** True for Intel/little-endian (@1), false for Motorola/big-endian (@0). */
    val littleEndian: Boolean,
    val signed: Boolean,
    val scale: Double,
    val offset: Double,
    val minimum: Double,
    val maximum: Double,
    val unit: String,
    val receivers: String,
    val multiplex: String? = null,
    val comment: String = "",
    val valueDescriptions: Map<Long, String> = emptyMap(),
)

data class DbcMessage(
    val canId: Int,
    val extended: Boolean,
    val name: String,
    val dlc: Int,
    val transmitter: String,
    val signals: List<DbcSignal>,
    val comment: String = "",
    val rawId: Int = canId,
)

data class MessageKey(val canId: Int, val extended: Boolean = false)

class DbcDatabase(
    val messages: Map<MessageKey, DbcMessage>,
    val version: String,
    val fileComment: String,
    val nodes: List<String>,
) {
    val messageCount: Int get() = messages.size
    val signalCount: Int get() = messages.values.sumOf { it.signals.size }
    val fdMessageCount: Int get() = messages.values.count { it.dlc > 8 }
    val valueTableCount: Int get() = messages.values.sumOf { m -> m.signals.count { it.valueDescriptions.isNotEmpty() } }

    fun messageFor(frame: CanFrame): DbcMessage? = messages[MessageKey(frame.canId, frame.extended)]

    fun message(canId: Int, extended: Boolean = false): DbcMessage? = messages[MessageKey(canId, extended)]

    fun findSignal(name: String): SignalRef? {
        val wanted = name.trim()
        if (wanted.isEmpty()) return null
        for ((key, message) in messages) {
            for (signal in message.signals) {
                if (signal.name.equals(wanted, ignoreCase = true)) {
                    return SignalRef(key.canId, signal.name, key.extended)
                }
            }
        }
        return null
    }

    fun signal(ref: SignalRef): DbcSignal? = messages[MessageKey(ref.canId, ref.extended)]
        ?.signals?.firstOrNull { it.name == ref.signalName }

    fun signalFor(canId: Int, extended: Boolean, name: String): DbcSignal? =
        message(canId, extended)?.signals?.firstOrNull { it.name == name }

    fun decode(frame: CanFrame, signal: DbcSignal): SignalValue? {
        val raw = extractRaw(frame.data, signal) ?: return null
        return SignalValue(raw, raw * signal.scale + signal.offset)
    }

    fun decode(frame: CanFrame, ref: SignalRef): SignalValue? {
        val signal = signal(ref) ?: return null
        return decode(frame, signal)
    }

    fun formatValue(signal: DbcSignal, physical: Double): String {
        val decoded = rawFromPhysical(signal, physical)?.let { signal.valueDescriptions[it] }
        if (decoded != null) return decoded
        val abs = kotlin.math.abs(physical)
        val decimals = when {
            abs >= 1000 -> 0
            abs >= 100 -> 1
            abs >= 1 -> 2
            else -> 3
        }
        return String.format(Locale.US, "%.${decimals}f", physical)
    }
}

data class SignalValue(val raw: Long, val physical: Double)

/** Converts a decoded physical value back to the DBC raw integer. */
fun rawFromPhysical(signal: DbcSignal, physical: Double): Long? {
    if (!physical.isFinite() || signal.scale == 0.0) return null
    return ((physical - signal.offset) / signal.scale).roundToLong()
}

/**
 * A signal address used by the UI and by saved layouts. It intentionally
 * includes the extended flag so 11-bit and 29-bit IDs can coexist.
 */
data class SignalRef(
    val canId: Int,
    val signalName: String,
    val extended: Boolean = false,
) {
    val key: String get() = "${canId}:${if (extended) "X" else "S"}:$signalName"
}

data class DbcParseResult(val database: DbcDatabase?, val warnings: List<String>)

object DbcParser {
    private val boRegex = Regex("""^BO_\s+(\d+)\s+(\S+)\s*:\s*(\d+)\s+(\S+)""")
    private val sgRegex = Regex(
        """^SG_\s+(\S+)(?:\s+([mM]\d*|M))?\s*:\s*(\d+)\|(\d+)@([01])([+-])\s*\(([^,]+),([^)]+)\)\s*\[([^|]*)\|([^\]]*)\]\s*"([^"]*)"\s*(.*)$"""
    )
    private val cmBoRegex = Regex("""^CM_\s+BO_\s+(\d+)\s+"(.*)"\s*;""")
    private val cmSgRegex = Regex("""^CM_\s+SG_\s+(\d+)\s+(\S+)\s+"(.*)"\s*;""")
    private val valRegex = Regex("""^VAL_\s+(\d+)\s+(\S+)\s+(.*?)\s*;""")
    private val valPairRegex = Regex("""(-?\d+)\s+"([^"]*)"""")
    private val versionRegex = Regex("""^VERSION\s+"([^"]*)"""")
    private val fileCommentRegex = Regex("""^CM_\s+"([^"]*)"\s*;""")
    private val nodesRegex = Regex("""^BU_\s*:\s*(.*)$""")

    private data class MutableMessage(
        val canId: Int,
        val extended: Boolean,
        val rawId: Int,
        val name: String,
        val dlc: Int,
        val transmitter: String,
        val signals: MutableList<DbcSignal>,
        var comment: String,
    )

    fun parse(text: String): DbcParseResult {
        val warnings = mutableListOf<String>()
        val messages = linkedMapOf<MessageKey, MutableMessage>()
        var current: MutableMessage? = null

        val comments = mutableListOf<Pair<Int?, Pair<String, String>>>()
        val messageComments = mutableListOf<Pair<Int?, String>>()
        val valueMaps = mutableListOf<Triple<Int, String, Map<Long, String>>>()
        var version = ""
        var fileComment = ""
        var nodes = emptyList<String>()

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) {
                current = null
                continue
            }
            versionRegex.find(line)?.let { version = it.groupValues[1] }
            fileCommentRegex.find(line)?.let { fileComment = it.groupValues[1] }
            nodesRegex.find(line)?.let { match ->
                nodes = match.groupValues[1].trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            }

            boRegex.find(line)?.let { match ->
                val rawId = match.groupValues[1].toLongOrNull()?.toInt() ?: return@let
                val extended = (rawId and 0x80000000.toInt()) != 0
                val canId = if (extended) rawId and 0x1FFFFFFF else rawId and 0x1FFFFFFF
                val msg = MutableMessage(
                    canId = canId,
                    extended = extended,
                    rawId = rawId,
                    name = match.groupValues[2],
                    dlc = match.groupValues[3].toIntOrNull()?.coerceIn(0, 64) ?: 8,
                    transmitter = match.groupValues[4],
                    signals = mutableListOf(),
                    comment = "",
                )
                messages[MessageKey(canId, extended)] = msg
                current = msg
                return@let
            }

            val sg = sgRegex.find(line)
            if (sg != null && current != null) {
                val mux = sg.groupValues[2].takeIf { it.isNotEmpty() }
                current.signals.add(
                    DbcSignal(
                        name = sg.groupValues[1],
                        startBit = sg.groupValues[3].toIntOrNull() ?: 0,
                        length = sg.groupValues[4].toIntOrNull()?.coerceIn(1, 64) ?: 1,
                        littleEndian = sg.groupValues[5] == "1",
                        signed = sg.groupValues[6] == "-",
                        scale = sg.groupValues[7].toDoubleOrNull() ?: 1.0,
                        offset = sg.groupValues[8].toDoubleOrNull() ?: 0.0,
                        minimum = sg.groupValues[9].toDoubleOrNull() ?: 0.0,
                        maximum = sg.groupValues[10].toDoubleOrNull() ?: 0.0,
                        unit = sg.groupValues[11],
                        receivers = sg.groupValues[12].trim().ifEmpty { "Vector__XXX" },
                        multiplex = mux,
                    )
                )
                continue
            }

            cmBoRegex.find(line)?.let { match ->
                messageComments.add(match.groupValues[1].toIntOrNull() to match.groupValues[2])
                return@let
            }
            cmSgRegex.find(line)?.let { match ->
                comments.add(
                    match.groupValues[1].toIntOrNull() to (match.groupValues[2] to match.groupValues[3])
                )
                return@let
            }
            valRegex.find(line)?.let { match ->
                val id = match.groupValues[1].toIntOrNull()
                if (id != null) {
                    val map = linkedMapOf<Long, String>()
                    valPairRegex.findAll(match.groupValues[3]).forEach { pair ->
                        pair.groupValues[1].toLongOrNull()?.let { value ->
                            map[value] = pair.groupValues[2]
                        }
                    }
                    valueMaps.add(Triple(id, match.groupValues[2], map))
                }
                return@let
            }
        }

        val fixes = messages.values
        messageComments.forEach { (id, comment) ->
            if (id == null) return@forEach
            fixes.filter { it.rawId == id || it.canId == id }.forEach { it.comment = comment }
        }
        comments.forEach { (id, pair) ->
            if (id == null) return@forEach
            fixes.filter { it.rawId == id || it.canId == id }.forEach { msg ->
                val index = msg.signals.indexOfFirst { it.name == pair.first }
                if (index >= 0) msg.signals[index] = msg.signals[index].copy(comment = pair.second)
            }
        }
        valueMaps.forEach { (id, signalName, map) ->
            fixes.filter { it.rawId == id || it.canId == id }.forEach { msg ->
                val index = msg.signals.indexOfFirst { it.name == signalName }
                if (index >= 0) msg.signals[index] = msg.signals[index].copy(valueDescriptions = map)
            }
        }

        if (messages.isEmpty()) warnings.add("No BO_ message definitions found")

        val database = DbcDatabase(
            messages = messages.mapValues { (_, m) ->
                DbcMessage(
                    canId = m.canId,
                    extended = m.extended,
                    name = m.name,
                    dlc = m.dlc,
                    transmitter = m.transmitter,
                    signals = m.signals.toList(),
                    comment = m.comment,
                    rawId = m.rawId,
                )
            },
            version = version,
            fileComment = fileComment,
            nodes = nodes,
        )
        return DbcParseResult(database, warnings)
    }
}

/** Raw value before scale/offset. Motorola bit numbering follows the DBC convention. */
fun extractRaw(data: ByteArray, signal: DbcSignal): Long? {
    if (signal.length <= 0 || signal.length > 64) return null
    var value = 0L
    if (!signal.littleEndian) {
        var bitPos = signal.startBit
        repeat(signal.length) {
            val byteIdx = bitPos / 8
            val bitIdx = bitPos % 8
            val bit = if (byteIdx in data.indices) ((data[byteIdx].toInt() ushr bitIdx) and 1) else 0
            value = (value shl 1) or bit.toLong()
            bitPos = if (bitIdx == 0) (byteIdx + 1) * 8 + 7 else bitPos - 1
        }
    } else {
        repeat(signal.length) { i ->
            val bp = signal.startBit + i
            val byteIdx = bp / 8
            val bitIdx = bp % 8
            val bit = if (byteIdx in data.indices) ((data[byteIdx].toInt() ushr bitIdx) and 1) else 0
            value = value or (bit.toLong() shl i)
        }
    }
    if (signal.signed && signal.length in 1..63) {
        val signBit = 1L shl (signal.length - 1)
        if ((value and signBit) != 0L) value -= (1L shl signal.length)
    }
    return value
}

/**
 * Encode a physical value. Intended for tests and future write support; the
 * initial UI is receive-only except for raw frame transmission.
 */
fun encodeRaw(data: ByteArray, signal: DbcSignal, rawValue: Long): ByteArray {
    val output = data.copyOf()
    var value = rawValue
    if (signal.signed && signal.length in 1..63) {
        val mask = (1L shl signal.length) - 1
        value = value and mask
    }
    if (!signal.littleEndian) {
        var bitPos = signal.startBit
        repeat(signal.length) { i ->
            val byteIdx = bitPos / 8
            val bitIdx = bitPos % 8
            val bit = ((value shr (signal.length - 1 - i)) and 1L).toInt()
            if (byteIdx in output.indices) {
                output[byteIdx] = if (bit == 1) {
                    (output[byteIdx].toInt() or (1 shl bitIdx)).toByte()
                } else {
                    (output[byteIdx].toInt() and (1 shl bitIdx).inv()).toByte()
                }
            }
            bitPos = if (bitIdx == 0) (byteIdx + 1) * 8 + 7 else bitPos - 1
        }
    } else {
        repeat(signal.length) { i ->
            val bp = signal.startBit + i
            val byteIdx = bp / 8
            val bitIdx = bp % 8
            val bit = ((value shr i) and 1L).toInt()
            if (byteIdx in output.indices) {
                output[byteIdx] = if (bit == 1) {
                    (output[byteIdx].toInt() or (1 shl bitIdx)).toByte()
                } else {
                    (output[byteIdx].toInt() and (1 shl bitIdx).inv()).toByte()
                }
            }
        }
    }
    return output
}
