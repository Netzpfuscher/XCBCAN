package org.netzpfuscher.xcb_can.transport.candlelight

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.netzpfuscher.xcb_can.core.CanFrame
import org.netzpfuscher.xcb_can.core.TimingLimits
import org.netzpfuscher.xcb_can.core.calculateBitTiming
import org.netzpfuscher.xcb_can.transport.AdapterInfo
import org.netzpfuscher.xcb_can.transport.BusMode
import org.netzpfuscher.xcb_can.transport.CanConfig
import org.netzpfuscher.xcb_can.transport.FrameSubscriptionHub
import org.netzpfuscher.xcb_can.transport.CanSession
import org.netzpfuscher.xcb_can.transport.LinkStatus
import org.netzpfuscher.xcb_can.transport.TimingInfo

/**
 * CANable 2.5 Candlelight session.
 *
 * The device is driven through the vendor control requests and the ElmueSoft
 * variable-size message framing. This avoids CDC-ACM, which some automotive
 * USB host implementations reject, while keeping the existing Virtual/SLCAN
 * sessions and the rest of the application unchanged.
 */
class CandlelightSession(
    private val link: GsUsbLink,
    private val scope: CoroutineScope,
    private val epochMillis: () -> Long = { System.currentTimeMillis() },
) : CanSession, AutoCloseable {
    private val _frames = MutableSharedFlow<CanFrame>(extraBufferCapacity = 4096)
    override val frames: SharedFlow<CanFrame> = _frames
    private val frameHub = FrameSubscriptionHub()

    override fun subscribeFrames(
        filter: (CanFrame) -> Boolean,
        onFrame: (CanFrame) -> Unit,
    ): AutoCloseable = frameHub.subscribe(filter, onFrame)
    private val _status = MutableStateFlow(LinkStatus())
    override val status: StateFlow<LinkStatus> = _status

    private val parser = GsUsbStreamParser()
    private val busMutex = Mutex()

    private var adapterInfo: AdapterInfo? = null
    private var capabilities: GsUsbCapabilities? = null
    private var readerJob: Job? = null
    private var failureJob: Job? = null
    private var startEpochSec = 0.0

    @Volatile
    private var connected = false
    @Volatile
    private var streaming = false
    @Volatile
    private var closing = false
    @Volatile
    private var linkOpen = false

    override suspend fun connect(): AdapterInfo {
        if (connected) return adapterInfo ?: throw GsUsbException("Candlelight adapter info is unavailable")
        closing = false
        parser.clear()
        _status.value = LinkStatus(connected = false, busState = "Connecting")

        readerJob = scope.launch(Dispatchers.IO) {
            link.incoming.collect { chunk -> onChunk(chunk) }
        }
        failureJob = scope.launch(Dispatchers.IO) {
            link.failures.collect { message -> if (!closing) failSession(message) }
        }

        try {
            link.open()
            linkOpen = true

            // The very first request must be a reset with the Elmue protocol
            // flag so that later responses use the variable-size messages.
            resetDevice()
            val caps = GsUsbProtocol.parseCapabilities(checkedIn(GsUsbProtocol.REQ_GET_CAPABILITIES, 40))
            if (!caps.isElmueProtocol) {
                throw GsUsbException(
                    "This Candlelight adapter is not running the ElmüSoft CANable 2.5 protocol. " +
                        "Flash the Candlelight 2.5 firmware from the Elmue repository."
                )
            }
            capabilities = caps
            val fdCaps = if (caps.supportsFd) {
                GsUsbProtocol.parseCapabilitiesFd(checkedIn(GsUsbProtocol.REQ_GET_CAPABILITIES_FD, 72))
            } else null
            val version = GsUsbProtocol.parseDeviceVersion(checkedIn(GsUsbProtocol.REQ_GET_DEVICE_VERSION, 12))
            val board = runCatching {
                GsUsbProtocol.parseBoardInfo(checkedIn(GsUsbProtocol.ELM_REQ_GET_BOARD_INFO, 56))
            }.getOrNull()

            val nominalLimits = caps.limits
            val dataLimits = fdCaps?.dataLimits ?: TimingLimits()
            val boardName = board?.boardName?.ifBlank { null } ?: "Candlelight"
            val mcuName = board?.mcuName?.ifBlank { null } ?: "STM32G431"
            val details = buildString {
                append("Candlelight channel ${link.channel + 1}")
                if (version.channelCount > 1) append(" of ${version.channelCount}")
                append(" · HAL ${version.halVersion}")
                board?.let { append(" · MCU ID 0x${it.mcuDeviceId.toString(16).uppercase()}") }
            }
            val info = AdapterInfo(
                transport = "ElmüSoft Candlelight (gs_usb)",
                board = boardName,
                mcu = mcuName,
                firmwareVersion = GsUsbProtocol.formatBcdVersion(version.firmwareBcd),
                slcanVersion = "gs_usb",
                clockMhz = caps.clockHz / 1_000_000,
                channels = version.channelCount,
                serial = link.deviceSerial.orEmpty(),
                supportsFd = caps.supportsFd,
                supportsTermination = caps.supportsTermination,
                nominalLimits = nominalLimits,
                dataLimits = dataLimits,
                details = details,
            )
            adapterInfo = info
            connected = true
            _status.value = LinkStatus(connected = true, busState = "Closed")
            return info
        } catch (e: Exception) {
            runCatching { link.close() }
            linkOpen = false
            connected = false
            streaming = false
            readerJob?.cancel()
            failureJob?.cancel()
            readerJob = null
            failureJob = null
            _status.value = LinkStatus(connected = false, busState = "Disconnected", lastError = e.message)
            throw if (e is GsUsbException) e else GsUsbException("Cannot connect to Candlelight adapter: ${e.message}", e)
        }
    }

    override suspend fun configureAndStart(config: CanConfig): TimingInfo {
        val info = adapterInfo ?: throw GsUsbException("Candlelight adapter is not connected")
        if (!connected) throw GsUsbException("Candlelight adapter is not connected")
        return busMutex.withLock {
            if (streaming) throw GsUsbException("Candlelight bus is already open")
            val nominal = calculateBitTiming(
                clockHz = info.clockMhz * 1_000_000L,
                targetBitrate = config.nominalBitrate,
                targetSamplePct = config.nominalSamplePct,
                limits = info.nominalLimits,
            ) ?: throw GsUsbException(
                "Cannot compute nominal bit timing for ${config.nominalBitrate} bit/s at ${info.clockMhz} MHz"
            )
            val data = if (config.enableFd) {
                if (!info.supportsFd) throw GsUsbException("Connected Candlelight adapter does not support CAN-FD")
                calculateBitTiming(
                    clockHz = info.clockMhz * 1_000_000L,
                    targetBitrate = config.dataBitrate,
                    targetSamplePct = config.dataSamplePct,
                    limits = info.dataLimits,
                ) ?: throw GsUsbException(
                    "Cannot compute CAN-FD data timing for ${config.dataBitrate} bit/s"
                )
            } else null

            try {
                resetDevice()
                checkedOut(
                    GsUsbProtocol.REQ_SET_BIT_TIMING,
                    GsUsbProtocol.encodeBitTiming(nominal),
                    failure = "Nominal timing BRP=${nominal.brp}, Seg1=${nominal.seg1}, Seg2=${nominal.seg2}, SJW=${nominal.sjw} was rejected",
                )
                if (data != null) {
                    checkedOut(
                        GsUsbProtocol.REQ_SET_BIT_TIMING_FD,
                        GsUsbProtocol.encodeBitTiming(data),
                        failure = "CAN-FD data timing BRP=${data.brp}, Seg1=${data.seg1}, Seg2=${data.seg2}, SJW=${data.sjw} was rejected",
                    )
                }
                if (info.supportsTermination) {
                    checkedOut(
                        GsUsbProtocol.REQ_SET_TERMINATION,
                        GsUsbProtocol.encodeTermination(config.termination),
                        failure = "The Candlelight adapter rejected the termination setting",
                    )
                }
                val busLoadInterval = (config.busLoadIntervalMs / 100).coerceIn(0, 100)
                checkedOut(
                    GsUsbProtocol.ELM_REQ_SET_BUSLOAD_REPORT,
                    GsUsbProtocol.encodeBusLoadInterval(busLoadInterval),
                    failure = "The Candlelight adapter rejected the bus-load interval",
                )

                var flags = GsUsbProtocol.FLAG_PROTOCOL_ELMUE
                flags = flags or when (config.mode) {
                    BusMode.NORMAL -> 0
                    BusMode.SILENT -> GsUsbProtocol.FLAG_LISTEN_ONLY
                    BusMode.INTERNAL_LOOPBACK ->
                        GsUsbProtocol.FLAG_LOOPBACK or GsUsbProtocol.FLAG_LISTEN_ONLY
                    BusMode.EXTERNAL_LOOPBACK -> GsUsbProtocol.FLAG_LOOPBACK
                }
                if (!config.autoRetransmit) flags = flags or GsUsbProtocol.FLAG_ONE_SHOT
                if (!config.autoRecover) flags = flags or GsUsbProtocol.FLAG_MANUAL_RECOVER
                checkedOut(
                    GsUsbProtocol.REQ_SET_DEVICE_MODE,
                    GsUsbProtocol.encodeDeviceMode(true, flags),
                    failure = "The Candlelight adapter could not open the CAN interface",
                )

                startEpochSec = epochMillis() / 1000.0
                streaming = true
                _status.update {
                    it.copy(
                        connected = true,
                        streaming = true,
                        busState = "Active",
                        busLoadPct = 0,
                        rxErrors = 0,
                        txErrors = 0,
                        lastError = null,
                    )
                }
                TimingInfo(nominal, data)
            } catch (e: Exception) {
                streaming = false
                runCatching { resetDevice() }
                _status.update {
                    it.copy(streaming = false, busState = "Error", lastError = e.message)
                }
                throw if (e is GsUsbException) e else GsUsbException(e.message ?: "Cannot start Candlelight", e)
            }
        }
    }

    override suspend fun stop() {
        if (!linkOpen) return
        busMutex.withLock {
            streaming = false
            runCatching { resetDevice() }
            _status.update {
                it.copy(streaming = false, busState = "Closed", busLoadPct = 0)
            }
        }
    }

    override suspend fun sendFrame(frame: CanFrame) {
        if (!connected || !streaming) throw GsUsbException("Adapter must be open and streaming")
        link.write(GsUsbProtocol.encodeTxFrame(frame))
    }

    override suspend fun disconnect() {
        closing = true
        streaming = false
        if (linkOpen) {
            runCatching { resetDevice() }
        }
        linkOpen = false
        connected = false
        readerJob?.cancelAndJoin()
        failureJob?.cancelAndJoin()
        readerJob = null
        failureJob = null
        runCatching { link.close() }
        _status.value = LinkStatus(connected = false, busState = "Disconnected")
    }

    private suspend fun resetDevice() {
        checkedOut(
            GsUsbProtocol.REQ_SET_DEVICE_MODE,
            GsUsbProtocol.encodeDeviceMode(false, GsUsbProtocol.FLAG_PROTOCOL_ELMUE),
            failure = "The Candlelight adapter could not be reset",
        )
    }

    private suspend fun checkedIn(request: Int, length: Int): ByteArray {
        val data = link.controlIn(request, link.channel, length)
        checkFeedback(request)
        return data
    }

    private suspend fun checkedOut(request: Int, data: ByteArray, failure: String) {
        link.controlOut(request, link.channel, data)
        val feedback = link.readLastError() ?: return
        if (feedback != GsUsbProtocol.FEEDBACK_SUCCESS) {
            throw GsUsbException("$failure: ${GsUsbProtocol.feedbackMessage(feedback)}")
        }
    }

    private suspend fun checkFeedback(request: Int) {
        // Feedback is only available on the Elmue protocol. A stalled or
        // unsupported feedback request is not fatal here; the capability check
        // afterwards gives a much better error for legacy Candlelight.
        val feedback = link.readLastError() ?: return
        if (feedback != GsUsbProtocol.FEEDBACK_SUCCESS) {
            throw GsUsbException(
                "Candlelight request $request failed: ${GsUsbProtocol.feedbackMessage(feedback)}"
            )
        }
    }

    private fun onChunk(chunk: ByteArray) {
        try {
            parser.append(chunk).forEach { message -> handleMessage(message) }
        } catch (e: Exception) {
            if (!closing) {
                _status.update { it.copy(lastError = "Invalid Candlelight USB data: ${e.message}") }
            }
        }
    }

    private fun handleMessage(message: GsUsbIncoming) {
        when (message) {
            is GsUsbIncoming.RxFrame -> {
                if (!streaming) return
                val now = epochMillis() / 1000.0
                val frame = message.frame
                val out = CanFrame(
                    timestampSec = (now - startEpochSec).coerceAtLeast(0.0),
                    epochSec = now,
                    canId = frame.canId,
                    extended = frame.extended,
                    remote = frame.remote,
                    fd = frame.fd,
                    brs = frame.brs,
                    esi = frame.esi,
                    dlc = frame.dlc,
                    data = frame.data,
                )
                _frames.tryEmit(out)
                frameHub.dispatch(out)
            }
            is GsUsbIncoming.ErrorReport -> {
                val b0 = message.errData.getOrNull(0)?.toInt() ?: 0
                _status.update {
                    it.copy(
                        busState = when (b0 and 0x30) {
                            0x30 -> "BusOff"
                            0x20 -> "ErrorPassive"
                            0x10 -> "ErrorWarning"
                            else -> "Active"
                        },
                        txErrors = message.errData.getOrNull(6)?.toInt() ?: it.txErrors,
                        rxErrors = message.errData.getOrNull(7)?.toInt() ?: it.rxErrors,
                        lastError = GsUsbProtocol.formatDeviceError(message.errId, message.errData),
                    )
                }
            }
            is GsUsbIncoming.BusLoad -> {
                _status.update { it.copy(busLoadPct = message.percent) }
            }
            is GsUsbIncoming.DebugString -> {
                // The firmware sends informational text (for example the
                // reason a bus could not be opened). It is not a CAN frame.
            }
            is GsUsbIncoming.TxEcho -> {
                // Transmit markers are zero in this client, so echoes are not
                // normally requested.
            }
        }
    }

    private fun failSession(message: String) {
        if (closing) return
        connected = false
        streaming = false
        linkOpen = false
        _status.update {
            it.copy(
                connected = false,
                streaming = false,
                busState = "Disconnected",
                lastError = message,
            )
        }
        readerJob?.cancel()
        failureJob?.cancel()
        scope.launch { runCatching { link.close() } }
    }

    override fun close() {
        closing = true
        streaming = false
        connected = false
        readerJob?.cancel()
        failureJob?.cancel()
        scope.launch { runCatching { link.close() } }
    }
}
