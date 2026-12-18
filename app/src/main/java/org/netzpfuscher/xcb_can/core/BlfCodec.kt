package org.netzpfuscher.xcb_can.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.zip.Deflater
import java.util.zip.Inflater

class BlfException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class BlfResult(
    val frames: List<CanFrame>,
    val markers: List<TraceMarker>,
    val startTimestampSec: Double,
    val objectCount: Int,
)

private object BlfConstants {
    const val FILE_HEADER_SIZE = 144
    const val OBJ_BASE_SIZE = 16
    const val OBJ_V1_SIZE = 16
    const val LOG_CONTAINER = 10
    const val CAN_MESSAGE = 1
    const val CAN_MESSAGE2 = 86
    const val CAN_FD_MESSAGE = 100
    const val GLOBAL_MARKER = 96
    const val TIME_ONE_NANS = 2
    const val MAX_INFLATE_BYTES = 256 * 1024 * 1024
}

internal fun systemTimeFromBuffer(buffer: ByteArray, offset: Int): Double {
    val parts = IntArray(8) { i ->
        (buffer[offset + i * 2].toInt() and 0xFF) or
            ((buffer[offset + i * 2 + 1].toInt() and 0xFF) shl 8)
    }
    if (parts[0] == 0 && parts[3] == 0) return 0.0
    val cal = Calendar.getInstance()
    cal.clear()
    cal.set(parts[0], (parts[1] - 1).coerceIn(0, 11), parts[3].coerceAtLeast(1),
        parts[4].coerceIn(0, 23), parts[5].coerceIn(0, 59), parts[6].coerceIn(0, 59))
    cal.set(Calendar.MILLISECOND, parts[7].coerceIn(0, 999))
    return cal.timeInMillis / 1000.0
}

internal fun writeSystemTime(buffer: ByteArray, offset: Int, epochSec: Double) {
    val cal = Calendar.getInstance()
    cal.timeInMillis = (epochSec * 1000.0).toLong()
    val parts = intArrayOf(
        cal.get(Calendar.YEAR),
        cal.get(Calendar.MONTH) + 1,
        cal.get(Calendar.DAY_OF_WEEK),
        cal.get(Calendar.DAY_OF_MONTH),
        cal.get(Calendar.HOUR_OF_DAY),
        cal.get(Calendar.MINUTE),
        cal.get(Calendar.SECOND),
        cal.get(Calendar.MILLISECOND),
    )
    for (i in 0 until 8) {
        val v = parts[i]
        buffer[offset + i * 2] = (v and 0xFF).toByte()
        buffer[offset + i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
    }
}

class BlfWriter(
    file: File,
    private val startEpochSec: Double = System.currentTimeMillis() / 1000.0,
    private val compressionLevel: Int = Deflater.DEFAULT_COMPRESSION,
) : AutoCloseable {
    private val raf = RandomAccessFile(file, "rw")
    private var filePosition = BlfConstants.FILE_HEADER_SIZE.toLong()
    private var uncompressedSize = BlfConstants.FILE_HEADER_SIZE.toLong()
    private var objectCount = 0
    private var stopEpochSec = startEpochSec
    private var closed = false
    private val pending = ByteArrayOutputStream(128 * 1024)
    private var pendingSize = 0

    init {
        raf.setLength(0)
        raf.write(ByteArray(BlfConstants.FILE_HEADER_SIZE))
    }

    @Synchronized
    fun writeFrame(frame: CanFrame, atEpochSec: Double = frame.epochSec ?: (startEpochSec + frame.timestampSec)) {
        if (closed) throw BlfException("BLF writer is closed")
        val extended = frame.extended || frame.canId > 0x7FF
        val canId = (frame.canId and 0x1FFFFFFF) or if (extended) 0x80000000.toInt() else 0
        if (frame.fd) {
            val flags = if (frame.remote) 0x80 else 0
            val fdFlags = 1 or (if (frame.brs) 2 else 0) or (if (frame.esi) 4 else 0)
            val data = ByteArray(64)
            frame.data.copyInto(data, 0, 0, minOf(frame.data.size, 64))
            val payload = ByteArray(84)
            payload[0] = 1 // channel low byte
            payload[2] = flags.toByte()
            payload[3] = CanLimits.lenToDlc(frame.data.size).toByte()
            payload[4] = (canId and 0xFF).toByte()
            payload[5] = ((canId ushr 8) and 0xFF).toByte()
            payload[6] = ((canId ushr 16) and 0xFF).toByte()
            payload[7] = ((canId ushr 24) and 0xFF).toByte()
            payload[13] = fdFlags.toByte()
            payload[14] = minOf(64, frame.data.size).toByte()
            data.copyInto(payload, 20)
            addObject(BlfConstants.CAN_FD_MESSAGE, payload, atEpochSec)
        } else {
            val flags = if (frame.remote) 0x80 else 0
            val dlc = if (frame.remote) frame.dlc.coerceIn(0, 8) else minOf(8, frame.data.size)
            val data = ByteArray(8)
            frame.data.copyInto(data, 0, 0, minOf(frame.data.size, 8))
            val payload = ByteArray(16)
            payload[0] = 1
            payload[2] = flags.toByte()
            payload[3] = dlc.toByte()
            payload[4] = (canId and 0xFF).toByte()
            payload[5] = ((canId ushr 8) and 0xFF).toByte()
            payload[6] = ((canId ushr 16) and 0xFF).toByte()
            payload[7] = ((canId ushr 24) and 0xFF).toByte()
            data.copyInto(payload, 8)
            addObject(BlfConstants.CAN_MESSAGE, payload, atEpochSec)
        }
    }

    @Synchronized
    fun writeMarker(label: String, atEpochSec: Double) {
        if (closed) throw BlfException("BLF writer is closed")
        val text = label.replace(Regex("[\\r\\n]+"), " ").trim().ifEmpty { "Marker" }
        val group = "XCB CAN Studio".toByteArray(Charsets.UTF_8)
        val marker = "MARKER".toByteArray(Charsets.UTF_8)
        val description = text.toByteArray(Charsets.UTF_8)
        val header = ByteArray(40)
        val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0, 0)
        bb.putInt(4, 0xFFFFFF)
        bb.putInt(8, 0xFF3300)
        header[15] = 0
        bb.putInt(16, group.size)
        bb.putInt(20, marker.size)
        bb.putInt(24, description.size)
        addObject(
            BlfConstants.GLOBAL_MARKER,
            header + group + marker + description,
            atEpochSec,
        )
    }

    private fun addObject(type: Int, data: ByteArray, epochSec: Double) {
        val timestamp = if (epochSec > 0) epochSec else startEpochSec
        stopEpochSec = maxOf(stopEpochSec, timestamp)
        val relNs = maxOf(0L, ((timestamp - startEpochSec) * 1_000_000_000.0).toLong())
        val objSize = BlfConstants.OBJ_BASE_SIZE + BlfConstants.OBJ_V1_SIZE + data.size
        val padding = objSize % 4
        val record = ByteBuffer.allocate(objSize + padding).order(ByteOrder.LITTLE_ENDIAN)
        record.put('L'.code.toByte())
        record.put('O'.code.toByte())
        record.put('B'.code.toByte())
        record.put('J'.code.toByte())
        record.putShort((BlfConstants.OBJ_BASE_SIZE + BlfConstants.OBJ_V1_SIZE).toShort())
        record.putShort(1)
        record.putInt(objSize)
        record.putInt(type)
        record.putInt(BlfConstants.TIME_ONE_NANS)
        record.putInt(0)
        record.putLong(relNs)
        record.put(data)
        repeat(padding) { record.put(0) }
        val bytes = record.array()
        pending.write(bytes)
        pendingSize += bytes.size
        objectCount++
        if (pendingSize >= 128 * 1024) flush()
    }

    private fun flush() {
        if (pendingSize == 0) return
        val raw = pending.toByteArray()
        pending.reset()
        pendingSize = 0
        val compressed = compress(raw)
        val container = ByteBuffer.allocate(16 + compressed.size).order(ByteOrder.LITTLE_ENDIAN)
        container.putShort(2) // zlib deflate
        container.putShort(0)
        container.putInt(0)
        container.putInt(raw.size)
        container.putInt(0)
        container.put(compressed)
        val result = container.array()
        val objSize = BlfConstants.OBJ_BASE_SIZE + result.size
        val padding = objSize % 4
        val base = ByteBuffer.allocate(BlfConstants.OBJ_BASE_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        base.put('L'.code.toByte())
        base.put('O'.code.toByte())
        base.put('B'.code.toByte())
        base.put('J'.code.toByte())
        base.putShort(BlfConstants.OBJ_BASE_SIZE.toShort())
        base.putShort(1)
        base.putInt(objSize)
        base.putInt(BlfConstants.LOG_CONTAINER)
        raf.seek(filePosition)
        raf.write(base.array())
        raf.write(result)
        repeat(padding) { raf.write(0) }
        filePosition += objSize + padding
        uncompressedSize += (BlfConstants.OBJ_BASE_SIZE + BlfConstants.OBJ_V1_SIZE + raw.size).toLong()
    }

    private fun compress(raw: ByteArray): ByteArray {
        val deflater = Deflater(compressionLevel)
        return try {
            deflater.setInput(raw)
            deflater.finish()
            val out = ByteArrayOutputStream(raw.size / 2 + 64)
            val buffer = ByteArray(16 * 1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buffer)
                if (n > 0) out.write(buffer, 0, n)
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    @Synchronized
    fun stop() {
        if (closed) return
        try {
            flush()
            val header = ByteArray(BlfConstants.FILE_HEADER_SIZE)
            val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            header[0] = 'L'.code.toByte()
            header[1] = 'O'.code.toByte()
            header[2] = 'G'.code.toByte()
            header[3] = 'G'.code.toByte()
            bb.putInt(4, BlfConstants.FILE_HEADER_SIZE)
            header[8] = 5
            header[12] = 2
            header[13] = 6
            header[14] = 8
            header[15] = 1
            bb.putLong(16, filePosition)
            bb.putLong(24, uncompressedSize)
            bb.putInt(32, objectCount)
            bb.putInt(36, 0)
            writeSystemTime(header, 40, startEpochSec)
            writeSystemTime(header, 56, stopEpochSec)
            raf.seek(0)
            raf.write(header)
        } finally {
            closed = true
            raf.close()
        }
    }

    override fun close() = stop()
}

object BlfReader {
    fun read(file: File): BlfResult {
        RandomAccessFile(file, "r").use { raf ->
            val length = raf.length()
            if (length < BlfConstants.FILE_HEADER_SIZE) throw BlfException("Not a BLF file (too short)")
            val header = ByteArray(BlfConstants.FILE_HEADER_SIZE)
            raf.readFully(header)
            if (String(header, 0, 4, Charsets.US_ASCII) != "LOGG") throw BlfException("Not a BLF file (missing LOGG header)")
            val headerSize = readLeInt(header, 4).coerceAtLeast(BlfConstants.FILE_HEADER_SIZE)
            val startTimestamp = systemTimeFromBuffer(header, 40)
            val frames = mutableListOf<CanFrame>()
            val markers = mutableListOf<TraceMarker>()
            var markerIndex = 0
            var pos = headerSize.toLong()

            while (pos + BlfConstants.OBJ_BASE_SIZE <= length) {
                raf.seek(pos)
                val probe = ByteArray(4)
                raf.readFully(probe)
                if (String(probe, Charsets.US_ASCII) != "LOBJ") {
                    pos++
                    continue
                }
                raf.seek(pos)
                val first = ByteArray(BlfConstants.OBJ_BASE_SIZE + BlfConstants.OBJ_V1_SIZE)
                raf.readFully(first)
                val objectHeaderSize = readLeShort(first, 4)
                val objectSize = readLeInt(first, 8)
                val objectType = readLeInt(first, 12)
                if (objectSize < objectHeaderSize || objectHeaderSize < BlfConstants.OBJ_BASE_SIZE) break
                if (pos + objectSize > length) break
                val payloadSize = objectSize - objectHeaderSize
                if (payloadSize > 0) {
                    val payload = ByteArray(payloadSize)
                    raf.seek(pos + objectHeaderSize)
                    raf.readFully(payload)
                    if (objectType == BlfConstants.LOG_CONTAINER) {
                        parseContainer(payload, startTimestamp, frames, markers) { ++markerIndex }
                    } else {
                        val header = if (first.size >= BlfConstants.OBJ_BASE_SIZE + BlfConstants.OBJ_V1_SIZE) first else {
                            ByteArray(BlfConstants.OBJ_BASE_SIZE + BlfConstants.OBJ_V1_SIZE).also { raf.seek(pos); raf.readFully(it) }
                        }
                        val timestamp = objectTimestamp(header, startTimestamp)
                        parseObject(objectType, payload, timestamp, frames, markers) { ++markerIndex }
                    }
                }
                pos += objectSize + (objectSize % 4)
            }
            frames.sortBy { it.timestampSec }
            markers.sortBy { it.timestampSec }
            return BlfResult(frames, markers, startTimestamp, frames.size + markers.size)
        }
    }

    private fun parseContainer(
        payload: ByteArray,
        startTimestamp: Double,
        frames: MutableList<CanFrame>,
        markers: MutableList<TraceMarker>,
        nextMarker: () -> Int,
    ) {
        if (payload.size < 16) return
        val method = readLeShort(payload, 0)
        val uncompressedSize = readLeInt(payload, 8)
        val body = payload.copyOfRange(16, payload.size)
        val raw = when (method) {
            0 -> body
            2 -> inflate(body, uncompressedSize)
            else -> return
        }
        parseObjects(raw, startTimestamp, frames, markers, nextMarker)
    }

    private fun parseObjects(
        raw: ByteArray,
        startTimestamp: Double,
        frames: MutableList<CanFrame>,
        markers: MutableList<TraceMarker>,
        nextMarker: () -> Int,
    ) {
        var pos = 0
        while (pos + BlfConstants.OBJ_BASE_SIZE <= raw.size) {
            if (raw[pos] != 'L'.code.toByte() || raw[pos + 1] != 'O'.code.toByte() ||
                raw[pos + 2] != 'B'.code.toByte() || raw[pos + 3] != 'J'.code.toByte()
            ) {
                pos++
                continue
            }
            val objectHeaderSize = readLeShort(raw, pos + 4)
            val objectSize = readLeInt(raw, pos + 8)
            val objectType = readLeInt(raw, pos + 12)
            if (objectHeaderSize < BlfConstants.OBJ_BASE_SIZE || objectSize < objectHeaderSize) break
            if (pos + objectSize > raw.size) break
            val payload = raw.copyOfRange(pos + objectHeaderSize, pos + objectSize)
            val timestamp = objectTimestamp(raw, pos, startTimestamp)
            parseObject(objectType, payload, timestamp, frames, markers, nextMarker)
            pos += objectSize + (objectSize % 4)
        }
    }

    private fun parseObject(
        type: Int,
        data: ByteArray,
        timestampSec: Double,
        frames: MutableList<CanFrame>,
        markers: MutableList<TraceMarker>,
        nextMarker: () -> Int,
    ) {
        when (type) {
            BlfConstants.CAN_MESSAGE, BlfConstants.CAN_MESSAGE2 -> {
                if (data.size < 16) return
                val channel = readLeShort(data, 0)
                val flags = data[2].toInt() and 0xFF
                val dlc = minOf(8, data[3].toInt() and 0xFF)
                val rawId = readLeInt(data, 4)
                val canId = rawId and 0x1FFFFFFF
                val extended = (rawId and 0x80000000.toInt()) != 0 || canId > 0x7FF
                frames.add(
                    CanFrame(
                        timestampSec = timestampSec,
                        canId = canId,
                        extended = extended,
                        remote = (flags and 0x80) != 0,
                        dlc = dlc,
                        data = data.copyOfRange(8, 8 + dlc),
                    )
                )
                // Channel is retained in the file but the app intentionally treats
                // all channels as one logical bus.
                if (channel == -1) return
            }
            BlfConstants.CAN_FD_MESSAGE -> {
                if (data.size < 84) return
                val flags = data[2].toInt() and 0xFF
                val rawId = readLeInt(data, 4)
                val canId = rawId and 0x1FFFFFFF
                val fdFlags = data[13].toInt() and 0xFF
                val validBytes = minOf(64, data[14].toInt() and 0xFF)
                frames.add(
                    CanFrame(
                        timestampSec = timestampSec,
                        canId = canId,
                        extended = (rawId and 0x80000000.toInt()) != 0 || canId > 0x7FF,
                        remote = (flags and 0x80) != 0,
                        fd = (fdFlags and 1) != 0,
                        brs = (fdFlags and 2) != 0,
                        esi = (fdFlags and 4) != 0,
                        dlc = validBytes,
                        data = data.copyOfRange(20, 20 + validBytes),
                    )
                )
            }
            BlfConstants.GLOBAL_MARKER -> {
                if (data.size < 40) return
                val groupLen = readLeInt(data, 16)
                val markerLen = readLeInt(data, 20)
                val descLen = readLeInt(data, 24)
                val start = 40
                if (groupLen < 0 || markerLen < 0 || descLen < 0 ||
                    start + groupLen + markerLen + descLen > data.size
                ) return
                val group = String(data, start, groupLen, Charsets.UTF_8)
                val marker = String(data, start + groupLen, markerLen, Charsets.UTF_8)
                val desc = String(data, start + groupLen + markerLen, descLen, Charsets.UTF_8)
                markers.add(
                    TraceMarker(
                        timestampSec = timestampSec,
                        index = nextMarker(),
                        label = desc.ifEmpty { group.ifEmpty { marker.ifEmpty { "Marker" } } },
                    )
                )
            }
        }
    }

    private fun inflate(input: ByteArray, announcedSize: Int): ByteArray {
        val inflater = Inflater()
        return try {
            inflater.setInput(input)
            val expected = announcedSize.coerceAtLeast(1).coerceAtMost(BlfConstants.MAX_INFLATE_BYTES)
            val out = ByteArrayOutputStream(expected.coerceAtMost(4 * 1024 * 1024))
            val buffer = ByteArray(64 * 1024)
            var total = 0
            while (!inflater.finished()) {
                val n = inflater.inflate(buffer)
                if (n > 0) {
                    total += n
                    if (total > BlfConstants.MAX_INFLATE_BYTES) throw BlfException("BLF container exceeds size limit")
                    out.write(buffer, 0, n)
                } else if (inflater.needsInput() || inflater.needsDictionary()) {
                    break
                }
            }
            out.toByteArray()
        } catch (e: BlfException) {
            throw e
        } catch (e: Exception) {
            throw BlfException("Cannot decompress BLF container: ${e.message}", e)
        } finally {
            inflater.end()
        }
    }

    private fun objectTimestamp(header: ByteArray, startTimestamp: Double): Double =
        objectTimestamp(header, 0, startTimestamp)

    private fun objectTimestamp(header: ByteArray, offset: Int, startTimestamp: Double): Double {
        val flags = readLeInt(header, offset + 16)
        val raw = readLeLong(header, offset + 24)
        val factor = if (flags == 1) 1e-5 else 1e-9
        return startTimestamp + raw * factor
    }

    private fun readLeShort(buffer: ByteArray, offset: Int): Int =
        (buffer[offset].toInt() and 0xFF) or ((buffer[offset + 1].toInt() and 0xFF) shl 8)

    private fun readLeInt(buffer: ByteArray, offset: Int): Int =
        (buffer[offset].toInt() and 0xFF) or
            ((buffer[offset + 1].toInt() and 0xFF) shl 8) or
            ((buffer[offset + 2].toInt() and 0xFF) shl 16) or
            ((buffer[offset + 3].toInt() and 0xFF) shl 24)

    private fun readLeLong(buffer: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 0 until 8) {
            value = value or ((buffer[offset + i].toLong() and 0xFF) shl (8 * i))
        }
        return value
    }
}
