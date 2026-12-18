package org.netzpfuscher.xcb_can.diagnostics.ddt4all

import java.math.BigInteger
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.netzpfuscher.xcb_can.core.CanFrame
import org.netzpfuscher.xcb_can.core.CanLimits
import org.netzpfuscher.xcb_can.transport.VirtualBus
import org.netzpfuscher.xcb_can.transport.VirtualCanNode

/**
 * Virtual DDT4all ECU attached to the in-process VirtualBus. It answers
 * TesterPresent, diagnostic session control and identification DIDs, and
 * serves DDT4all requests with synthetic values from a real ECU definition.
 */
class Ddt4allVirtualEcu(
    private val bus: VirtualBus,
    private val catalog: Ddt4allCatalog,
    val href: String,
    val displayName: String,
    private val identity: Ddt4allAutoIdent?,
    private val vin: String = DEFAULT_VIN,
    parentScope: CoroutineScope? = null,
) : VirtualCanNode {
    companion object {
        const val DEFAULT_VIN = "VF1VIRTUAL0000001"
    }

    private val definition: Ddt4allDefinition = catalog.getDefinition(href)
    private val endian = definition.endian
    private val dataMap = definition.data
    private val requests = definition.requests
    val txId: Int
    val rxId: Int
    val ext: Boolean

    private val scope = CoroutineScope(
        SupervisorJob(parentScope?.coroutineContext?.get(Job)) + Dispatchers.Default
    )
    private val channel = Channel<CanFrame>(Channel.UNLIMITED)
    private val rawState = mutableMapOf<String, String>()
    private val exactRequests = mutableMapOf<String, Ddt4allRequest>()
    private val prefixRequests = mutableListOf<Pair<String, Ddt4allRequest>>()
    private var incoming: Incoming? = null
    private var outgoing: Outgoing? = null
    private var fdf = false
    private var brs = false
    private var destroyed = false

    init {
        val obd = definition.obd
        val send = obd.sendId ?: error("ECU $href has no send_id")
        val recv = obd.recvId ?: error("ECU $href has no recv_id")
        rxId = send // tester -> ECU
        txId = recv // ECU -> tester
        ext = txId > 0x7FF || rxId > 0x7FF
        buildRequestIndex()
        bus.addNode(this)
        scope.launch {
            for (frame in channel) {
                if (destroyed) break
                runCatching { handleFrame(frame) }
            }
        }
    }

    override fun receive(frame: CanFrame) {
        if (!destroyed) channel.trySend(frame)
    }

    fun destroy() {
        destroyed = true
        bus.removeNode(this)
        channel.close()
        scope.cancel()
    }

    private fun buildRequestIndex() {
        for (request in requests) {
            if (request.sentBytes.isBlank()) continue
            exactRequests.putIfAbsent(request.sentBytes.uppercase(), request)
            val firstBytes = request.sendItems.values.map { it.firstByte }.filter { it > 1 }
            if (firstBytes.isNotEmpty()) {
                val prefixLength = (firstBytes.min() - 1) * 2
                if (prefixLength > 0 && prefixLength < request.sentBytes.length) {
                    prefixRequests.add(request.sentBytes.substring(0, prefixLength).uppercase() to request)
                }
            }
        }
        prefixRequests.sortByDescending { it.first.length }
    }

    private suspend fun handleFrame(frame: CanFrame) {
        if (frame.canId != rxId || frame.extended != ext) return
        val data = frame.data
        if (data.isEmpty()) return
        fdf = frame.fd
        brs = frame.brs
        val pci = (data[0].toInt() and 0xFF) ushr 4
        when (pci) {
            0 -> {
                var length = data[0].toInt() and 0x0F
                var start = 1
                if (length == 0 && frame.fd && data.size >= 2) {
                    length = data[1].toInt() and 0xFF
                    start = 2
                }
                if (length <= 0 || start + length > data.size) return
                incoming = null
                handleRequest(data.copyOfRange(start, start + length))
            }
            1 -> {
                if (data.size < 2) return
                var total = ((data[0].toInt() and 0x0F) shl 8) or (data[1].toInt() and 0xFF)
                var start = 2
                if (total == 0) {
                    if (data.size < 6) return
                    total = ((data[2].toInt() and 0xFF) shl 24) or
                        ((data[3].toInt() and 0xFF) shl 16) or
                        ((data[4].toInt() and 0xFF) shl 8) or
                        (data[5].toInt() and 0xFF)
                    start = 6
                }
                val first = data.copyOfRange(start, data.size)
                if (first.size >= total) {
                    incoming = null
                    handleRequest(first.copyOf(total))
                } else {
                    incoming = Incoming(total, first.toMutableList(), 1)
                    sendFlowControl(0)
                }
            }
            2 -> {
                val current = incoming ?: return
                val sn = data[0].toInt() and 0x0F
                if (sn != current.nextSn) return
                val remaining = current.total - current.data.size
                val chunk = data.copyOfRange(1, minOf(data.size, 1 + remaining))
                current.data.addAll(chunk.toList())
                current.nextSn = (current.nextSn + 1) and 0x0F
                if (current.data.size >= current.total) {
                    incoming = null
                    val pdu = current.data.take(current.total).map { it.toByte() }.toByteArray()
                    handleRequest(pdu)
                }
            }
            3 -> {
                val pending = outgoing ?: return
                if (data.size < 3) return
                val fs = data[0].toInt() and 0x0F
                if (fs != 0) return
                val blockSize = data[1].toInt() and 0xFF
                val chunkSize = if (pending.fd) 63 else 7
                var sent = 0
                while (pending.offset < pending.data.size && (blockSize == 0 || sent < blockSize)) {
                    val chunk = pending.data.copyOfRange(pending.offset, minOf(pending.offset + chunkSize, pending.data.size))
                    pending.offset += chunk.size
                    val sequence = pending.sn
                    pending.sn = (pending.sn + 1) and 0x0F
                    val payload = byteArrayOf((0x20 or (sequence and 0x0F)).toByte()) + chunk
                    sendFrame(txId, padFrame(payload, pending.fd, pending.brs))
                    sent++
                }
                if (pending.offset >= pending.data.size) outgoing = null
            }
        }
    }

    private suspend fun handleRequest(pdu: ByteArray) {
        if (pdu.isEmpty()) return
        val sid = pdu[0].toInt() and 0xFF
        val pduHex = pdu.toHex()
        if (sid == 0x3E) {
            val sub = pdu.getOrNull(1)?.toInt()?.and(0xFF) ?: 0
            if ((sub and 0x80) != 0) return
            sendResponse(byteArrayOf(0x7E, (sub and 0x7F).toByte()))
            return
        }
        if (sid == 0x10) {
            val sub = pdu.getOrNull(1)?.toInt()?.and(0x7F) ?: 1
            sendResponse(byteArrayOf(0x50, sub.toByte(), 0x00, 0x32, 0x01, 0xF4.toByte()))
            return
        }
        if (sid == 0x11) {
            sendResponse(byteArrayOf(0x51, ((pdu.getOrNull(1)?.toInt() ?: 1) and 0x7F).toByte()))
            return
        }
        if (sid == 0x14) {
            sendResponse(byteArrayOf(0x54))
            return
        }
        if (sid == 0x19) {
            val sub = pdu.getOrNull(1)?.toInt()?.and(0xFF) ?: 1
            sendResponse(if (sub == 1) byteArrayOf(0x59, 0x01, 0xFF.toByte(), 0x01, 0x00, 0x00) else byteArrayOf(0x59, sub.toByte(), 0xFF.toByte()))
            return
        }
        if (sid == 0x27) {
            val sub = pdu.getOrNull(1)?.toInt()?.and(0xFF) ?: 0
            sendResponse(if (sub % 2 == 1) byteArrayOf(0x67, sub.toByte(), 0x12, 0x34, 0x56, 0x78) else byteArrayOf(0x67, sub.toByte()))
            return
        }
        if (sid == 0x22) {
            identityResponse(pdu)?.let { sendResponse(it); return }
        }
        val request = findRequest(pduHex)
        if (request != null) {
            if (request.sendItems.isNotEmpty()) captureWrite(request, pdu)
            sendResponse(buildSyntheticResponse(request, pdu))
            return
        }
        if (sid == 0x22) {
            sendResponse(byteArrayOf(0x7F, 0x22, 0x31))
            return
        }
        sendResponse(byteArrayOf(0x7F, sid.toByte(), 0x11))
    }

    private fun findRequest(pduHex: String): Ddt4allRequest? {
        exactRequests[pduHex.uppercase()]?.let { return it }
        for ((prefix, request) in prefixRequests) {
            if (pduHex.length >= prefix.length && pduHex.startsWith(prefix, ignoreCase = true)) return request
        }
        return null
    }

    private fun identityResponse(pdu: ByteArray): ByteArray? {
        val identity = identity ?: return null
        if (pdu.size < 3) return null
        val did = ((pdu[1].toInt() and 0xFF) shl 8) or (pdu[2].toInt() and 0xFF)
        return when (did) {
            0xF1A0 -> {
                val version = identity.diagnosticVersion.trim().toIntOrNull() ?: return null
                byteArrayOf(0x62, 0xF1.toByte(), 0xA0.toByte(), (version and 0xFF).toByte())
            }
            0xF18A -> byteArrayOf(0x62, 0xF1.toByte(), 0x8A.toByte()) + identity.supplierCode.toByteArray(Charsets.US_ASCII)
            0xF194 -> byteArrayOf(0x62, 0xF1.toByte(), 0x94.toByte()) + identity.softVersion.toByteArray(Charsets.US_ASCII)
            0xF195 -> byteArrayOf(0x62, 0xF1.toByte(), 0x95.toByte()) + identity.version.toByteArray(Charsets.US_ASCII)
            else -> null
        }
    }

    private fun captureWrite(request: Ddt4allRequest, pdu: ByteArray) {
        val hex = pdu.toHex()
        for ((dataName, item) in request.sendItems) {
            val dataDef = findData(dataName) ?: continue
            runCatching {
                Ddt4allCodec.decodeValue(dataDef, item, hex, endian)?.let { decoded ->
                    rawState[dataName] = decoded.rawHex
                }
            }
        }
    }

    private fun buildSyntheticResponse(request: Ddt4allRequest, requestPdu: ByteArray): ByteArray {
        var length = max(8, requestPdu.size + 1)
        for ((dataName, item) in request.receiveItems) {
            val dataDef = findData(dataName) ?: continue
            val required = ((dataDef.bitsCount + item.bitOffset + 7) / 8).coerceAtLeast(1)
            if (item.firstByte > 0) length = max(length, item.firstByte - 1 + required)
        }
        val bytes = MutableList(length) { 0 }
        bytes[0] = (requestPdu[0].toInt() + 0x40) and 0xFF
        for (i in 1 until min(requestPdu.size, length)) bytes[i] = requestPdu[i].toInt() and 0xFF
        val nowSec = System.currentTimeMillis() / 1000.0
        for ((dataName, item) in request.receiveItems) {
            val dataDef = findData(dataName) ?: continue
            val rawHex = rawState[dataName] ?: syntheticRawHex(dataName, dataDef, nowSec)
            val rawDef = dataDef.copy(scaled = false, signed = false, ascii = false, lists = emptyMap())
            runCatching { Ddt4allCodec.encodeValue(rawDef, item, rawHex, bytes, endian) }
        }
        return ByteArray(bytes.size) { bytes[it].toByte() }
    }

    private fun syntheticRawHex(dataName: String, dataDef: Ddt4allDataDef, nowSec: Double): String {
        val bits = dataDef.bitsCount.coerceIn(1, 1024)
        if (dataName.contains("VIN", ignoreCase = true) && bits >= 8) {
            return asciiHex(vin, minOf(17, maxOf(1, bits / 8)))
        }
        if (dataDef.ascii) {
            val text = when {
                dataName.contains("VIN", ignoreCase = true) -> vin
                Regex("DATE|DAY|MONTH|YEAR", RegexOption.IGNORE_CASE).containsMatchIn(dataName) -> "2026-01-01"
                Regex("SERIAL|NUMBER|ID", RegexOption.IGNORE_CASE).containsMatchIn(dataName) -> "VIRTUAL123456"
                else -> "VIRTUAL"
            }
            return asciiHex(text, dataDef.bytesCount.coerceAtLeast(1))
        }
        if (dataDef.lists.isNotEmpty()) {
            val keys = dataDef.lists.keys.filter { it >= 0 }.sorted()
            if (keys.isNotEmpty()) {
                val sum = (nowSec / 2).toLong() + hashName(dataName).toLong()
                val index = java.lang.Math.floorMod(sum, keys.size.toLong()).toInt()
                val key = keys[index]
                return if (key < 0) BigInteger.valueOf(key).and(maxMask(bits)).toString(16) else key.toString(16)
            }
        }
        val hash = hashName(dataName)
        if (bits <= 32) {
            val max = maxMask(bits).toLong()
            val wave = (kotlin.math.sin(nowSec * 0.6 + (hash % 360) * (Math.PI / 180.0)) + 1.0) / 2.0
            val raw = maxOf(0L, minOf(max, (wave * max).toLong()))
            return raw.toString(16)
        }
        val raw = (BigInteger.valueOf((hash % 1000).toLong()) + BigInteger.valueOf((nowSec.toLong() % 1000L))).and(maxMask(bits))
        return raw.toString(16)
    }

    private fun maxMask(bits: Int): BigInteger = BigInteger.ONE.shiftLeft(bits.coerceIn(1, 1024)).subtract(BigInteger.ONE)

    private fun hashName(name: String): Int {
        var hash = 0
        for (char in name) hash = hash * 31 + char.code
        return hash and 0x7FFFFFFF
    }

    private fun asciiHex(text: String, bytesCount: Int): String {
        val count = bytesCount.coerceAtLeast(1)
        val out = ByteArray(count) { 0x20 }
        val input = text.toByteArray(Charsets.US_ASCII)
        input.copyInto(out, 0, 0, minOf(input.size, count))
        return out.toHex()
    }

    private fun findData(name: String): Ddt4allDataDef? {
        dataMap[name]?.let { return it }
        val lower = name.lowercase()
        return dataMap.entries.firstOrNull { it.key.lowercase() == lower }?.value
    }

    private suspend fun sendFlowControl(status: Int) {
        val frame = byteArrayOf((0x30 or (status and 0x0F)).toByte(), 0, 0)
        sendFrame(txId, padFrame(frame, fdf, brs))
    }

    private suspend fun sendResponse(pdu: ByteArray) {
        val maxSf = 7
        if (pdu.size <= maxSf) {
            sendFrame(txId, padFrame(byteArrayOf(pdu.size.toByte()) + pdu, fdf, brs))
            return
        }
        if (fdf && pdu.size <= 62) {
            sendFrame(txId, padFrame(byteArrayOf(0x00, pdu.size.toByte()) + pdu, fdf, brs))
            return
        }
        val ffHeader = if (pdu.size <= 4095) {
            byteArrayOf((0x10 or ((pdu.size shr 8) and 0x0F)).toByte(), (pdu.size and 0xFF).toByte())
        } else {
            byteArrayOf(0x10, 0x00, (pdu.size ushr 24).toByte(), (pdu.size ushr 16).toByte(), (pdu.size ushr 8).toByte(), pdu.size.toByte())
        }
        val frameLength = if (fdf) 64 else 8
        val first = pdu.copyOfRange(0, minOf(frameLength - ffHeader.size, pdu.size))
        sendFrame(txId, padFrame(ffHeader + first, fdf, brs))
        outgoing = Outgoing(
            data = pdu.copyOfRange(first.size, pdu.size),
            offset = 0,
            sn = 1,
            fd = fdf,
            brs = brs,
        )
    }

    private suspend fun sendFrame(canId: Int, data: ByteArray) {
        if (destroyed) return
        bus.publishFromNode(
            CanFrame(
                timestampSec = 0.0,
                canId = canId,
                extended = ext,
                fd = fdf,
                brs = fdf && brs,
                dlc = CanLimits.lenToDlc(data.size),
                data = data,
            )
        )
    }

    private fun padFrame(bytes: ByteArray, fd: Boolean, brs: Boolean): ByteArray {
        val target = if (fd) CanLimits.dlcToLen(CanLimits.lenToDlc(max(8, bytes.size))) else max(8, bytes.size)
        val out = ByteArray(target) { 0 }
        bytes.copyInto(out, 0, 0, minOf(bytes.size, out.size))
        return out
    }

    private class Incoming(val total: Int, val data: MutableList<Byte>, var nextSn: Int)
    private class Outgoing(
        val data: ByteArray,
        var offset: Int,
        var sn: Int,
        val fd: Boolean,
        val brs: Boolean,
    )
}
