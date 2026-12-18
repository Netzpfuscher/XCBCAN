package org.netzpfuscher.xcb_can.diagnostics.ddt4all

import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.netzpfuscher.xcb_can.core.CanFrame
import org.netzpfuscher.xcb_can.core.CanLimits
import org.netzpfuscher.xcb_can.transport.DiagnosticsCanLink

data class IsoTpOptions(
    val fdf: Boolean = false,
    val brs: Boolean = false,
    val txDl: Int = 8,
    val ext: Boolean = false,
    val padByte: Int = 0x00,
    val timeoutMs: Int = 1500,
    val nBsMs: Int = 1000,
)

class IsoTpException(message: String) : Exception(message)

class IsoTpNegativeResponseException(
    val sid: Int,
    val nrc: Int,
    val rawPdu: ByteArray,
) : Exception(
    "UDS Negative Response: SID=0x${sid.toString(16).uppercase().padStart(2, '0')} " +
        "NRC=0x${nrc.toString(16).uppercase().padStart(2, '0')} (${Ddt4allUds.nrcName(nrc)})"
) {
    val nrcName: String = Ddt4allUds.nrcName(nrc)
}

/** ISO-TP client over a DiagnosticsCanLink, supporting classic CAN and CAN-FD. */
class Ddt4allIsoTp(
    private val link: DiagnosticsCanLink,
    private val scope: CoroutineScope,
) {
    suspend fun sendWithoutResponse(txId: Int, pdu: ByteArray, options: IsoTpOptions) {
        if (pdu.isEmpty()) throw IsoTpException("Cannot send empty ISO-TP PDU")
        if (pdu.size > 7) throw IsoTpException("Suppressed-response ISO-TP frame must be a single frame")
        val payload = byteArrayOf(pdu.size.toByte()) + pdu
        sendFrame(txId, padFrame(payload, options.fdf, options.padByte), options)
    }

    suspend fun exchange(
        txId: Int,
        rxId: Int,
        pdu: ByteArray,
        options: IsoTpOptions,
        acceptResponse: (ByteArray) -> Boolean,
    ): ByteArray {
        if (pdu.isEmpty()) throw IsoTpException("Cannot send empty ISO-TP PDU")
        return coroutineScope {
            val channel = Channel<CanFrame>(Channel.UNLIMITED)
            val subscription = runCatching {
                link.subscribeFrames(
                    filter = { frame ->
                        // The responding ECU may use Classic or CAN-FD framing
                        // independently of the request. Use the received frame's
                        // own fd flag for SF/FC decoding instead of dropping it.
                        frame.canId == rxId && frame.extended == options.ext
                    },
                    onFrame = { channel.trySend(it) },
                )
            }.getOrNull()
            val collector = if (subscription == null) {
                launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                    link.frames.collect { frame ->
                        if (frame.canId == rxId && frame.extended == options.ext) {
                            channel.trySend(frame)
                        }
                    }
                }
            } else {
                null
            }
            try {
                try {
                    sendPdu(txId, rxId, pdu, options, channel)
                    receiveLoop(txId, options, channel, acceptResponse)
                } catch (e: TimeoutCancellationException) {
                    throw IsoTpException("ISO-TP response timeout (${options.timeoutMs} ms) on 0x${rxId.toString(16).uppercase()}")
                }
            } finally {
                subscription?.close()
                collector?.cancel()
                channel.close()
            }
        }
    }

    private suspend fun sendPdu(
        txId: Int,
        rxId: Int,
        pdu: ByteArray,
        options: IsoTpOptions,
        channel: Channel<CanFrame>,
    ) {
        val fd = options.fdf
        val frameLength = if (fd) options.txDl.coerceIn(8, 64) else 8
        val classicSfMax = 7
        if (pdu.size <= classicSfMax) {
            val payload = byteArrayOf(pdu.size.toByte()) + pdu
            sendFrame(txId, padFrame(payload, fd, options.padByte), options)
            return
        }
        if (fd && pdu.size <= frameLength - 2) {
            val payload = byteArrayOf(0x00, pdu.size.toByte()) + pdu
            sendFrame(txId, padFrame(payload, fd, options.padByte), options)
            return
        }

        val ffHeader = if (pdu.size <= 4095) {
            byteArrayOf((0x10 or ((pdu.size shr 8) and 0x0F)).toByte(), (pdu.size and 0xFF).toByte())
        } else {
            byteArrayOf(0x10, 0x00, (pdu.size ushr 24).toByte(), (pdu.size ushr 16).toByte(), (pdu.size ushr 8).toByte(), pdu.size.toByte())
        }
        val firstCapacity = frameLength - ffHeader.size
        val firstChunk = pdu.copyOfRange(0, minOf(firstCapacity, pdu.size))
        sendFrame(txId, padFrame(ffHeader + firstChunk, fd, options.padByte), options)

        var offset = firstChunk.size
        var sn = 1
        var waitCount = 0
        while (offset < pdu.size) {
            val fc = awaitFlowControl(channel, options, (txId ushr 8) != 0)
            if (fc.flowStatus == 1) {
                waitCount++
                if (waitCount > 20) throw IsoTpException("ISO-TP Flow Control WAIT limit exceeded")
                continue
            }
            if (fc.flowStatus == 2) throw IsoTpException("ISO-TP Flow Control Overflow (0x32)")
            if (fc.flowStatus != 0) throw IsoTpException("Invalid ISO-TP Flow Control status ${fc.flowStatus}")
            var blockSent = 0
            while (offset < pdu.size && (fc.blockSize == 0 || blockSent < fc.blockSize)) {
                val chunk = pdu.copyOfRange(offset, minOf(offset + frameLength - 1, pdu.size))
                offset += chunk.size
                val frame = byteArrayOf((0x20 or (sn and 0x0F)).toByte()) + chunk
                sendFrame(txId, padFrame(frame, fd, options.padByte), options)
                sn = (sn + 1) and 0x0F
                blockSent++
                if (offset < pdu.size && fc.stMinMs > 0) delay(fc.stMinMs.toLong())
            }
        }
    }

    private suspend fun receiveLoop(
        txId: Int,
        options: IsoTpOptions,
        channel: Channel<CanFrame>,
        acceptResponse: (ByteArray) -> Boolean,
    ): ByteArray {
        var assembly: RxAssembly? = null
        while (true) {
            // Reset the response budget for every frame/ResponsePending. A
            // single overall timeout incorrectly rejects slow multi-frame
            // identification reads and 0x78 pending sequences.
            val frame = withTimeout(options.timeoutMs.coerceAtLeast(100).toLong()) { channel.receive() }
            val data = frame.data
            if (data.isEmpty()) continue
            val pci = (data[0].toInt() and 0xFF) ushr 4
            when (pci) {
                0 -> {
                    var length = data[0].toInt() and 0x0F
                    var start = 1
                    if (length == 0 && frame.fd && data.size >= 2) {
                        length = data[1].toInt() and 0xFF
                        start = 2
                    }
                    if (length <= 0 || start + length > data.size) continue
                    val pdu = data.copyOfRange(start, start + length)
                    if (acceptResponse(pdu)) return pdu
                }
                1 -> {
                    if (data.size < 2) continue
                    var total = ((data[0].toInt() and 0x0F) shl 8) or (data[1].toInt() and 0xFF)
                    var start = 2
                    if (total == 0) {
                        if (data.size < 6) continue
                        total = ((data[2].toInt() and 0xFF) shl 24) or
                            ((data[3].toInt() and 0xFF) shl 16) or
                            ((data[4].toInt() and 0xFF) shl 8) or
                            (data[5].toInt() and 0xFF)
                        start = 6
                    }
                    if (total > 65535) {
                        sendFlowControl(txId, frame, 2, options)
                        continue
                    }
                    val first = data.copyOfRange(start, data.size)
                    if (first.size >= total) {
                        val pdu = first.copyOf(total)
                        if (acceptResponse(pdu)) return pdu
                    } else {
                        assembly = RxAssembly(total, first.toMutableList(), 1, frame.fd, frame.brs)
                        sendFlowControl(txId, frame, 0, options)
                    }
                }
                2 -> {
                    val current = assembly ?: continue
                    val sn = data[0].toInt() and 0x0F
                    if (sn != current.nextSn) {
                        assembly = null
                        throw IsoTpException("ISO-TP consecutive frame sequence mismatch")
                    }
                    val remaining = current.total - current.data.size
                    val chunk = data.copyOfRange(1, minOf(data.size, 1 + remaining))
                    current.data.addAll(chunk.toList())
                    current.nextSn = (current.nextSn + 1) and 0x0F
                    if (current.data.size >= current.total) {
                        val pdu = current.data.take(current.total).map { it.toByte() }.toByteArray()
                        assembly = null
                        if (acceptResponse(pdu)) return pdu
                    }
                }
            }
        }
    }

    private suspend fun awaitFlowControl(
        channel: Channel<CanFrame>,
        options: IsoTpOptions,
        ext: Boolean,
    ): FlowControl {
        val timeout = options.nBsMs.coerceAtLeast(200).toLong()
        val deadline = System.nanoTime() + timeout * 1_000_000L
        while (true) {
            val remainingMs = (deadline - System.nanoTime()) / 1_000_000L
            if (remainingMs <= 0) throw IsoTpException("ISO-TP N_Bs timeout waiting for Flow Control")
            val frame = withTimeout(remainingMs.coerceAtLeast(1)) { channel.receive() }
            val data = frame.data
            if (data.isEmpty()) continue
            val pci = (data[0].toInt() and 0xFF) ushr 4
            if (pci != 3 || data.size < 3) continue
            val stMinByte = data[2].toInt() and 0xFF
            val stMin = when {
                stMinByte <= 0x7F -> stMinByte
                stMinByte in 0xF1..0xF9 -> ((stMinByte - 0xF0) * 0.1).toInt()
                else -> 127
            }
            return FlowControl(data[0].toInt() and 0x0F, data[1].toInt() and 0xFF, stMin)
        }
    }

    private suspend fun sendFlowControl(
        txId: Int,
        frame: CanFrame,
        flowStatus: Int,
        options: IsoTpOptions,
    ) {
        val fc = byteArrayOf((0x30 or (flowStatus and 0x0F)).toByte(), 0, 0)
        sendFrame(txId, padFrame(fc, frame.fd, options.padByte), options.copy(fdf = frame.fd, brs = frame.brs))
    }

    private suspend fun sendFrame(canId: Int, data: ByteArray, options: IsoTpOptions) {
        link.sendFrame(
            CanFrame(
                timestampSec = 0.0,
                canId = canId,
                extended = options.ext,
                fd = options.fdf,
                brs = options.fdf && options.brs,
                dlc = CanLimits.lenToDlc(data.size),
                data = data,
            )
        )
    }

    private fun padFrame(bytes: ByteArray, fd: Boolean, padByte: Int): ByteArray {
        val minLength = if (fd) 8 else 8
        val target = if (fd) CanLimits.dlcToLen(CanLimits.lenToDlc(max(minLength, bytes.size)))
        else max(8, bytes.size)
        val out = ByteArray(target) { padByte.toByte() }
        bytes.copyInto(out, 0, 0, minOf(bytes.size, out.size))
        return out
    }

    private data class FlowControl(val flowStatus: Int, val blockSize: Int, val stMinMs: Int)
    private class RxAssembly(
        val total: Int,
        val data: MutableList<Byte>,
        var nextSn: Int,
        val fd: Boolean,
        val brs: Boolean,
    )
}
