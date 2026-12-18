package org.netzpfuscher.xcb_can.transport

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import org.netzpfuscher.xcb_can.core.BitTiming
import org.netzpfuscher.xcb_can.core.CanFrame
import org.netzpfuscher.xcb_can.core.TimingLimits

enum class AdapterKind(val label: String) {
    VIRTUAL("Virtual CANable"),
    USB_SLCAN("USB SLCAN"),
    USB_CANDLELIGHT("USB Candlelight"),
}

enum class BusMode(val label: String, val openCommand: String) {
    NORMAL("Normal", "ON"),
    SILENT("Silent (listen only)", "OS"),
    INTERNAL_LOOPBACK("Internal loopback", "OI"),
    EXTERNAL_LOOPBACK("External loopback", "OE"),
}

data class CanConfig(
    val nominalBitrate: Int = 500_000,
    val nominalSamplePct: Double = 75.0,
    val enableFd: Boolean = true,
    val dataBitrate: Int = 2_000_000,
    val dataSamplePct: Double = 75.0,
    val mode: BusMode = BusMode.NORMAL,
    val autoRetransmit: Boolean = true,
    val autoRecover: Boolean = true,
    val termination: Boolean = false,
    val busLoadIntervalMs: Int = 1000,
)

data class TimingInfo(
    val nominal: BitTiming?,
    val data: BitTiming?,
)

data class AdapterInfo(
    val transport: String,
    val board: String,
    val mcu: String,
    val firmwareVersion: String,
    val slcanVersion: String,
    val clockMhz: Long,
    val channels: Int,
    val serial: String,
    val supportsFd: Boolean,
    val supportsTermination: Boolean,
    val nominalLimits: TimingLimits,
    val dataLimits: TimingLimits,
    val details: String = "",
)

data class LinkStatus(
    val connected: Boolean = false,
    val streaming: Boolean = false,
    val busState: String = "Closed",
    val busLoadPct: Int = 0,
    val rxErrors: Int = 0,
    val txErrors: Int = 0,
    val lastError: String? = null,
)

/**
 * A single live adapter session. Implementations own only a transport; the
 * application owns frame decoding, recording and presentation.
 */
interface CanSession : DiagnosticsCanLink {

    suspend fun connect(): AdapterInfo

    suspend fun configureAndStart(config: CanConfig): TimingInfo

    suspend fun stop()

    suspend fun disconnect()

    override suspend fun sendFrame(frame: CanFrame)
}

/**
 * Narrow facade handed to future diagnostics extensions. DDT4all's native
 * port belongs behind this boundary, not inside the CAN transports.
 */
interface DiagnosticsCanLink {
    val status: StateFlow<LinkStatus>
    val frames: SharedFlow<CanFrame>
    suspend fun sendFrame(frame: CanFrame)

    /**
     * Optional low-latency frame subscription with a filter. Implementations
     * that can dispatch directly return a closeable; the default falls back to
     * collecting [frames].
     */
    fun subscribeFrames(
        filter: (CanFrame) -> Boolean,
        onFrame: (CanFrame) -> Unit,
    ): AutoCloseable? = null
}
