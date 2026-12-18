package org.netzpfuscher.xcb_can.transport

import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.netzpfuscher.xcb_can.core.BitTiming
import org.netzpfuscher.xcb_can.core.CanFrame
import org.netzpfuscher.xcb_can.core.CanLimits
import org.netzpfuscher.xcb_can.core.TimingLimits
import org.netzpfuscher.xcb_can.core.calculateBitTiming
import org.netzpfuscher.xcb_can.core.toHex

/**
 * Simulated CANable 2.5 producing the same steady-state XCB traffic shape as
 * the desktop application: 96 cell voltages, vehicle speed, torque, HV bus
 * values, HVAC and a 64-byte CAN-FD frame. It intentionally has no DDT4all
 * dependency.
 */
class VirtualCanSession(
    private val scope: CoroutineScope,
    private val epochMillis: () -> Long = { System.currentTimeMillis() },
) : CanSession {
    companion object {
        const val FRAME_RATE = 2000
        private const val TICK_MS = 10L
        private val CELL_FRAME_IDS = intArrayOf(
            0x5F7, 0x5F4, 0x5F2, 0x5F1, 0x5F0,
            0x5ED, 0x5EA, 0x5D9, 0x5D7, 0x5D6,
            0x5CC, 0x5CB, 0x5C9, 0x5B7, 0x5B5,
            0x5B4, 0x5AC, 0x5AD, 0x5A1, 0x5E0,
        )
    }

    private val _frames = MutableSharedFlow<CanFrame>(extraBufferCapacity = 4096)
    override val frames: SharedFlow<CanFrame> = _frames
    private val frameHub = FrameSubscriptionHub()

    override fun subscribeFrames(
        filter: (CanFrame) -> Boolean,
        onFrame: (CanFrame) -> Unit,
    ): AutoCloseable = frameHub.subscribe(filter, onFrame)
    private val _status = MutableStateFlow(LinkStatus())
    override val status: StateFlow<LinkStatus> = _status

    val bus: VirtualBus = VirtualBus { frame ->
        _frames.tryEmit(frame)
        frameHub.dispatch(frame)
    }

    private val info = AdapterInfo(
        transport = "Virtual CANable 2.5 Simulator",
        board = "Virtual STM32G431 CAN-FD",
        mcu = "STM32G431xx",
        firmwareVersion = "virtual-0.1",
        slcanVersion = "106",
        clockMhz = 160,
        channels = 1,
        serial = "VIRT-XCB-0001",
        supportsFd = true,
        supportsTermination = true,
        nominalLimits = TimingLimits(brpMax = 512, seg1Max = 256, seg2Max = 128, sjwMax = 128),
        dataLimits = TimingLimits(brpMax = 32, seg1Max = 32, seg2Max = 16, sjwMax = 16),
        details = "Virtual interface for testing without hardware. Traffic is generated at a 2000 frame/s target.",
    )

    private var connected = false
    private var streaming = false
    private var enableFd = true
    private var mode = BusMode.NORMAL
    private var frameRate = FRAME_RATE
    private var startEpochMs = epochMillis()
    private var emittedFrames = 0L
    private var tick = 0
    private var job: Job? = null
    @Volatile
    private var config = CanConfig()

    override suspend fun connect(): AdapterInfo {
        if (connected) return info
        connected = true
        _status.value = LinkStatus(connected = true, busState = "Closed")
        return info
    }

    override suspend fun configureAndStart(config: CanConfig): TimingInfo {
        if (!connected) throw IllegalStateException("Virtual adapter is not connected")
        stopInternal()
        val nominal = calculateBitTiming(
            info.clockMhz * 1_000_000L,
            config.nominalBitrate,
            config.nominalSamplePct,
            info.nominalLimits,
        ) ?: throw IllegalStateException("Cannot compute virtual nominal timing")
        val data = if (config.enableFd) {
            calculateBitTiming(
                info.clockMhz * 1_000_000L,
                config.dataBitrate,
                config.dataSamplePct,
                info.dataLimits,
            ) ?: throw IllegalStateException("Cannot compute virtual CAN-FD timing")
        } else {
            null
        }
        this.config = config
        enableFd = config.enableFd
        mode = config.mode
        startEpochMs = epochMillis()
        emittedFrames = 0
        tick = 0
        frameRate = FRAME_RATE
        streaming = true
        _status.update {
            it.copy(
                connected = true,
                streaming = true,
                busState = "Active",
                busLoadPct = if (enableFd) 14 else 22,
                lastError = null,
            )
        }
        job = scope.launch(Dispatchers.Default) { emitLoop() }
        return TimingInfo(nominal, data)
    }

    private suspend fun emitLoop() {
        var lastBusLoadMs = epochMillis()
        while (streaming) {
            delay(TICK_MS)
            val nowMs = epochMillis()
            val elapsedSec = (nowMs - startEpochMs) / 1000.0
            val targetFrames = floor(elapsedSec * frameRate).toLong()
            val count = (targetFrames - emittedFrames).coerceIn(0L, 100L)
            if (count > 0) {
                val generated = buildSampleFrames(elapsedSec, tick)
                for (i in 0 until count) {
                    val spec = generated[((emittedFrames + i) % generated.size).toInt()]
                    val ts = (emittedFrames + i).toDouble() / frameRate
                    val frame = spec.copy(
                        timestampSec = ts,
                        epochSec = startEpochMs / 1000.0 + ts,
                    )
                    _frames.tryEmit(frame)
                    frameHub.dispatch(frame)
                }
                emittedFrames += count
                tick++
            }
            if (nowMs - lastBusLoadMs >= config.busLoadIntervalMs.coerceAtLeast(200)) {
                lastBusLoadMs = nowMs
                val baseline = if (enableFd) 12 else 20
                _status.update {
                    it.copy(
                        busLoadPct = (baseline + sin(nowMs / 1200.0) * 4.0).roundToInt().coerceIn(0, 100),
                    )
                }
            }
        }
    }

    private fun stopInternal() {
        streaming = false
        job?.cancel()
        job = null
        emittedFrames = 0
    }

    override suspend fun stop() {
        stopInternal()
        _status.update {
            it.copy(streaming = false, busState = "Closed", busLoadPct = 0)
        }
    }

    override suspend fun sendFrame(frame: CanFrame) {
        if (!connected || !streaming) throw IllegalStateException("Virtual adapter must be streaming")
        if (mode == BusMode.SILENT) throw IllegalStateException("Cannot transmit in silent mode")
        if (frame.fd && !enableFd) throw IllegalStateException("CAN-FD frame requires CAN-FD data bitrate")
        val nowEpoch = epochMillis() / 1000.0
        val relative = (nowEpoch - startEpochMs / 1000.0).coerceAtLeast(0.0)
        val dlc = if (frame.remote) frame.dlc.coerceIn(0, 8) else CanLimits.lenToDlc(frame.data.size.coerceAtMost(64))
        val len = if (frame.remote) 0 else CanLimits.dlcToLen(dlc)
        val data = ByteArray(len)
        if (!frame.remote) frame.data.copyInto(data, 0, 0, minOf(frame.data.size, len))
        val canonical = frame.copy(timestampSec = relative, epochSec = nowEpoch, dlc = dlc, data = data)
        bus.publishFromHost(canonical)
        if (mode == BusMode.INTERNAL_LOOPBACK || mode == BusMode.EXTERNAL_LOOPBACK) {
            _frames.tryEmit(canonical)
            frameHub.dispatch(canonical)
        }
    }

    override suspend fun disconnect() {
        stopInternal()
        connected = false
        _status.value = LinkStatus(connected = false, busState = "Disconnected")
    }

    private fun buildSampleFrames(t: Double, tick: Int): List<CanFrame> {
        val speed = (48.0 + 36.0 * sin(t * 0.18)).coerceIn(0.0, 120.0)
        val soc = (58.0 + 4.0 * sin(t * 0.08)).coerceIn(8.0, 96.0)
        val current = -18.0 + 12.0 * sin(t * 0.5)
        val cellV = 3.69 + 0.025 * sin(t * 0.07) - current * 0.00018
        val packV = cellV * 96.0
        val torque = (60.0 * sin(t * 0.35)).coerceIn(-180.0, 220.0)
        val steering = (90.0 * sin(t * 0.22)).coerceIn(-180.0, 180.0)
        val accel = (2.2 * sin(t * 0.31)).coerceIn(-4.0, 4.0)
        val brake = 60.0 * maxOf(0.0, -sin(t * 0.31))
        val wheel = speed * 1.01
        val motorRpm = speed * 74.7

        val frames = mutableListOf<CanFrame>()
        fun classic(canId: Int, data: ByteArray) {
            frames.add(CanFrame(timestampSec = 0.0, canId = canId, data = data))
        }
        fun fd(canId: Int, data: ByteArray) {
            frames.add(CanFrame(timestampSec = 0.0, canId = canId, fd = true, brs = true, data = data))
        }

        var cellIndex = 0
        val cellStarts = intArrayOf(7, 11, 31, 35, 55)
        for (canId in CELL_FRAME_IDS) {
            val count = if (canId == 0x5E0) 1 else 5
            val data = ByteArray(8)
            for (i in 0 until count) {
                val variation = sin((cellIndex + 1) * 0.7 + t * 0.03) * 0.012
                val raw = physicalRaw(cellV + variation, 0.001, 2.0, signed = false, bits = 12)
                setMotorolaRaw(data, cellStarts[i], 12, raw)
                cellIndex++
            }
            classic(canId, data)
        }

        val b289 = ByteArray(8)
        setMotorolaRaw(b289, 7, 16, ((wheel + 0.2) * 100.0).roundToInt().toLong())
        setMotorolaRaw(b289, 23, 16, ((wheel - 0.2) * 100.0).roundToInt().toLong())
        setMotorolaRaw(b289, 39, 16, ((wheel + 0.1) * 100.0).roundToInt().toLong())
        setMotorolaRaw(b289, 55, 16, (speed * 100.0).roundToInt().toLong())
        classic(0x289, b289)

        val b28a = ByteArray(8)
        setMotorolaRaw(b28a, 7, 16, ((wheel + 0.25) * 100.0).roundToInt().toLong())
        setMotorolaRaw(b28a, 23, 16, ((wheel - 0.25) * 100.0).roundToInt().toLong())
        setMotorolaRaw(b28a, 39, 16, (speed * 100.0).roundToInt().toLong())
        classic(0x28A, b28a)

        val b0a8 = ByteArray(8)
        setMotorolaRaw(b0a8, 23, 16, ((steering + 180.0) * 100.0).roundToInt().toLong())
        setMotorolaRaw(b0a8, 47, 16, (-steering * 8.0).roundToInt().toLong())
        classic(0x0A8, b0a8)

        val b0ab = ByteArray(8)
        setMotorolaRaw(b0ab, 23, 12, ((accel + 20.0) * 50.0).roundToInt().toLong())
        setMotorolaRaw(b0ab, 31, 8, minOf(255.0, brake * 2.0).roundToInt().toLong())
        classic(0x0AB, b0ab)

        val b0b4 = ByteArray(8)
        setMotorolaRaw(b0b4, 23, 12, ((accel + 20.0) * 50.0).roundToInt().toLong())
        setMotorolaRaw(b0b4, 27, 12, ((accel + 20.0) * 50.0).roundToInt().toLong())
        setMotorolaRaw(b0b4, 47, 12, ((steering / 45.0 + 20.0) * 50.0).roundToInt().toLong())
        setMotorolaRaw(b0b4, 51, 12, ((steering / 45.0 + 20.0) * 50.0).roundToInt().toLong())
        classic(0x0B4, b0b4)

        val b075 = ByteArray(8)
        setMotorolaRaw(b075, 23, 12, physicalRaw(torque, 1.0, 0.0, signed = true, bits = 12))
        classic(0x075, b075)

        val b429 = ByteArray(8)
        b429[0] = 60
        setMotorolaRaw(b429, 14, 7, (soc * 2.0).roundToInt().toLong())
        setMotorolaRaw(b429, 20, 2, 0)
        setMotorolaRaw(b429, 55, 8, (60.0 + torque / 3.0).roundToInt().coerceIn(0, 255).toLong())
        classic(0x429, b429)

        val b6c9 = ByteArray(8)
        setMotorolaRaw(b6c9, 7, 8, physicalRaw(23.5, 0.5, -40.0, signed = false, bits = 8))
        setMotorolaRaw(b6c9, 23, 8, physicalRaw(25.0, 0.5, -40.0, signed = false, bits = 8))
        setMotorolaRaw(b6c9, 39, 16, physicalRaw(packV, 0.1, 0.0, signed = false, bits = 16))
        classic(0x6C9, b6c9)

        val b61a = ByteArray(6)
        setMotorolaRaw(b61a, 15, 8, physicalRaw(current, -1.33, -16.0, signed = true, bits = 8))
        classic(0x61A, b61a)

        val b5f3 = ByteArray(3)
        b5f3[1] = (128.0 + current / 4.4).roundToInt().coerceIn(0, 255).toByte()
        b5f3[2] = ((tick and 7) shl 5).toByte()
        classic(0x5F3, b5f3)

        val b470 = ByteArray(7)
        setMotorolaRaw(b470, 23, 8, maxOf(0.0, 18.0 + torque / 20.0).roundToInt().toLong())
        setMotorolaRaw(b470, 31, 8, 20)
        setMotorolaRaw(b470, 39, 8, maxOf(0.0, minOf(255.0, 20.0 + torque / 30.0)).roundToInt().toLong())
        classic(0x470, b470)

        val b472 = ByteArray(8)
        setMotorolaRaw(b472, 4, 12, maxOf(0.0, minOf(4095.0, motorRpm.roundToInt().toDouble())).roundToInt().toLong())
        classic(0x472, b472)

        val b47a = ByteArray(8)
        setMotorolaRaw(b47a, 31, 8, 1)
        classic(0x47A, b47a)

        val b451 = ByteArray(8)
        setMotorolaRaw(b451, 39, 2, 1)
        classic(0x451, b451)

        val b453 = ByteArray(8)
        setMotorolaRaw(b453, 31, 8, physicalRaw(13.4, 0.1, 0.0, signed = false, bits = 8))
        classic(0x453, b453)

        val b5c2 = ByteArray(8)
        setMotorolaRaw(b5c2, 7, 8, physicalRaw(22.5, 0.5, 0.0, signed = false, bits = 8))
        setMotorolaRaw(b5c2, 15, 8, physicalRaw(22.5, 0.5, 0.0, signed = false, bits = 8))
        setMotorolaRaw(b5c2, 23, 8, 0x20)
        setMotorolaRaw(b5c2, 27, 4, 8)
        setMotorolaRaw(b5c2, 31, 4, 6)
        setMotorolaRaw(b5c2, 47, 8, physicalRaw(22.0, 0.5, 0.0, signed = false, bits = 8))
        setMotorolaRaw(b5c2, 63, 8, physicalRaw(24.0, 0.5, -40.0, signed = false, bits = 8))
        classic(0x5C2, b5c2)

        val b5dc = ByteArray(8)
        for (i in 0 until 8) {
            b5dc[i] = physicalRaw(23.5 + i * 0.1, 0.5, -40.0, signed = false, bits = 8).toByte()
        }
        classic(0x5DC, b5dc)

        val b611 = ByteArray(8)
        setMotorolaRaw(b611, 7, 2, 1)
        setMotorolaRaw(b611, 15, 2, 1)
        classic(0x611, b611)

        val b43e = ByteArray(8)
        setMotorolaRaw(b43e, 15, 7, physicalRaw(800.0, 50.0, 0.0, signed = false, bits = 7))
        setMotorolaRaw(b43e, 21, 6, physicalRaw(1000.0, 250.0, 0.0, signed = false, bits = 6))
        classic(0x43E, b43e)

        if (enableFd) {
            val fdData = ByteArray(64)
            fdData[0] = (tick and 0xFF).toByte()
            val packRaw = (packV * 100.0).roundToInt().coerceIn(0, 65535)
            fdData[2] = (packRaw shr 8).toByte()
            fdData[3] = (packRaw and 0xFF).toByte()
            val speedRaw = (speed * 100.0).roundToInt().coerceIn(0, 65535)
            fdData[4] = (speedRaw shr 8).toByte()
            fdData[5] = (speedRaw and 0xFF).toByte()
            for (i in 0 until 16) {
                val raw = physicalRaw(cellV + i * 0.001, 0.001, 2.0, signed = false, bits = 12).toInt().coerceIn(0, 65535)
                fdData[8 + i * 2] = (raw shr 8).toByte()
                fdData[8 + i * 2 + 1] = (raw and 0xFF).toByte()
            }
            fd(0x700, fdData)
        }

        return frames
    }

    private fun physicalRaw(value: Double, scale: Double, offset: Double, signed: Boolean, bits: Int): Long {
        val raw = ((value - offset) / scale).roundToInt().toLong()
        return if (signed) {
            val max = (1L shl (bits - 1)) - 1
            val min = -(1L shl (bits - 1))
            raw.coerceIn(min, max)
        } else {
            raw.coerceIn(0, (1L shl bits) - 1)
        }
    }

    private fun setMotorolaRaw(data: ByteArray, start: Int, length: Int, raw: Long) {
        var bitPos = start
        for (i in 0 until length) {
            val byteIdx = bitPos / 8
            val bitIdx = bitPos % 8
            val bit = ((raw shr (length - 1 - i)) and 1L).toInt()
            if (byteIdx in data.indices) {
                data[byteIdx] = if (bit == 1) {
                    (data[byteIdx].toInt() or (1 shl bitIdx)).toByte()
                } else {
                    (data[byteIdx].toInt() and (1 shl bitIdx).inv()).toByte()
                }
            }
            bitPos = if (bitIdx == 0) (byteIdx + 1) * 8 + 7 else bitPos - 1
        }
    }

    // Keep the canonical hex helper referenced so generated frames can be
    // logged by debug builds without pulling in another utility.
    @Suppress("unused")
    private fun debugFrame(frame: CanFrame): String = frame.dataHex
}
