package org.netzpfuscher.xcb_can.transport

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.netzpfuscher.xcb_can.core.CanFrame
import org.netzpfuscher.xcb_can.core.calculateBitTiming

class SlcanException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * ElmüSoft SLCAN protocol, independent of the USB implementation.
 *
 * The USB transport only moves bytes. All command sequencing, timing
 * calculation, feedback handling and frame (de)serialization live here so
 * they can be exercised without a CANable attached.
 */
class SlcanSession(
    private val link: SlcanByteLink,
    private val scope: CoroutineScope,
    private val epochMillis: () -> Long = { System.currentTimeMillis() },
) : CanSession, AutoCloseable {
    private enum class Expect { FEEDBACK, PREFIX_PLUS }

    private data class Pending(val expect: Expect, val command: String, val result: CompletableDeferred<String>)

    private val _frames = MutableSharedFlow<CanFrame>(extraBufferCapacity = 4096)
    override val frames: SharedFlow<CanFrame> = _frames
    private val frameHub = FrameSubscriptionHub()

    override fun subscribeFrames(
        filter: (CanFrame) -> Boolean,
        onFrame: (CanFrame) -> Unit,
    ): AutoCloseable = frameHub.subscribe(filter, onFrame)

    private val _status = MutableStateFlow(LinkStatus())
    override val status: StateFlow<LinkStatus> = _status

    val info: AdapterInfo? get() = adapterInfo

    private val commandMutex = Mutex()
    private val rxBuffer = StringBuilder()

    @Volatile
    private var pending: Pending? = null

    @Volatile
    private var adapterInfo: AdapterInfo? = null

    @Volatile
    private var linkOpen = false

    @Volatile
    private var connected = false

    @Volatile
    private var streaming = false

    private var readerJob: Job? = null
    private var failureJob: Job? = null
    private var startEpochSec = epochMillis() / 1000.0
    private var closing = false

    override suspend fun connect(): AdapterInfo {
        if (connected) return adapterInfo ?: throw SlcanException("Adapter info is unavailable")
        closing = false
        rxBuffer.clear()
        _status.value = LinkStatus(connected = false, busState = "Connecting")

        readerJob = scope.launch(Dispatchers.IO) {
            link.incoming.collect { chunk -> receiveBytes(chunk) }
        }
        failureJob = scope.launch(Dispatchers.IO) {
            link.failures.collect { message ->
                if (!closing) failSession(message)
            }
        }

        try {
            link.open()
            linkOpen = true
            // Node's connect() waits for a short settle before MF. The C
            // command itself normally has no response.
            writeRaw("C\r")
            delay(50)
            command("MF", Expect.FEEDBACK, timeoutMs = 1500)
            val version = command("V", Expect.PREFIX_PLUS, timeoutMs = 1800)
            val parsed = SlcanCodec.parseVersionResponse(version)
            adapterInfo = parsed

            // Boot0 is an optional ElmüSoft feature. Older firmware that
            // rejects it must still be usable.
            runCatching {
                val response = command("*Boot0:?", Expect.PREFIX_PLUS, timeoutMs = 500)
                response
            }

            connected = true
            _status.value = LinkStatus(connected = true, busState = "Closed")
            return parsed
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
            throw if (e is SlcanException) e else SlcanException("Cannot connect: ${e.message ?: e.javaClass.simpleName}", e)
        }
    }

    override suspend fun configureAndStart(config: CanConfig): TimingInfo {
        val info = adapterInfo ?: throw SlcanException("SLCAN adapter is not connected")
        if (!connected) throw SlcanException("SLCAN adapter is not connected")
        try {
            writeRaw("C\r")
            delay(40)
            command("MF", Expect.FEEDBACK)

            val nominal = calculateBitTiming(
                clockHz = info.clockMhz * 1_000_000L,
                targetBitrate = config.nominalBitrate,
                targetSamplePct = config.nominalSamplePct,
                limits = info.nominalLimits,
            ) ?: throw SlcanException(
                "Cannot compute nominal bit timing for ${config.nominalBitrate} bit/s at ${info.clockMhz} MHz"
            )

            try {
                command(nominal.slcanCommand("s"), Expect.FEEDBACK)
            } catch (e: Exception) {
                throw SlcanException(
                    "Nominal timing BRP=${nominal.brp}, Seg1=${nominal.seg1}, Seg2=${nominal.seg2}, SJW=${nominal.sjw} " +
                        "for ${config.nominalBitrate} bit/s at ${info.clockMhz} MHz was rejected. " +
                        "Check the bitrate, sample point, or adapter support. ${e.message ?: ""}"
                )
            }

            var dataTiming: org.netzpfuscher.xcb_can.core.BitTiming? = null
            if (config.enableFd) {
                if (!info.supportsFd) throw SlcanException("Connected adapter does not support CAN-FD")
                dataTiming = calculateBitTiming(
                    clockHz = info.clockMhz * 1_000_000L,
                    targetBitrate = config.dataBitrate,
                    targetSamplePct = config.dataSamplePct,
                    limits = info.dataLimits,
                ) ?: throw SlcanException("Cannot compute CAN-FD data timing for ${config.dataBitrate} bit/s")
                try {
                    command(dataTiming.slcanCommand("y"), Expect.FEEDBACK)
                } catch (e: Exception) {
                    throw SlcanException(
                        "CAN-FD data timing BRP=${dataTiming.brp}, Seg1=${dataTiming.seg1}, Seg2=${dataTiming.seg2}, SJW=${dataTiming.sjw} " +
                            "was rejected. ${e.message ?: ""}"
                    )
                }
            }

            optional("ME")
            optional("MS")
            optional("MD")
            optional(if (config.autoRetransmit) "MA" else "Ma")
            optional(if (config.autoRecover) "MB" else "Mb")
            if (info.supportsTermination) optional(if (config.termination) "MR" else "Mr")

            val busloadSeconds = (config.busLoadIntervalMs / 100).coerceIn(0, 25)
            command("L$busloadSeconds", Expect.FEEDBACK)

            command(config.mode.openCommand, Expect.FEEDBACK)
            startEpochSec = epochMillis() / 1000.0
            streaming = true
            _status.update {
                it.copy(
                    connected = true,
                    streaming = true,
                    busState = "Active",
                    lastError = null,
                )
            }
            return TimingInfo(nominal, dataTiming)
        } catch (e: Exception) {
            streaming = false
            _status.update {
                it.copy(streaming = false, busState = "Error", lastError = e.message)
            }
            throw if (e is SlcanException) e else SlcanException(e.message ?: "Cannot start SLCAN", e)
        }
    }

    private suspend fun optional(command: String) {
        runCatching { this.command(command, Expect.FEEDBACK, timeoutMs = 800) }
    }

    override suspend fun stop() {
        if (!linkOpen) return
        streaming = false
        runCatching { writeRaw("C\r") }
        _status.update {
            it.copy(streaming = false, busState = "Closed", busLoadPct = 0)
        }
    }

    override suspend fun sendFrame(frame: CanFrame) {
        if (!connected || !streaming) throw SlcanException("Adapter must be open and streaming")
        command(SlcanCodec.encode(frame), Expect.FEEDBACK)
    }

    override suspend fun disconnect() {
        closing = true
        streaming = false
        if (linkOpen) {
            runCatching { writeRaw("C\r") }
        }
        pending?.result?.completeExceptionally(SlcanException("Disconnected"))
        pending = null
        linkOpen = false
        connected = false
        runCatching { link.close() }
        readerJob?.cancelAndJoin()
        failureJob?.cancelAndJoin()
        readerJob = null
        failureJob = null
        _status.value = LinkStatus(connected = false, busState = "Disconnected")
    }

    private suspend fun writeRaw(text: String) {
        link.write(text.toByteArray(Charsets.ISO_8859_1))
    }

    private suspend fun command(command: String, expect: Expect, timeoutMs: Long = 1800): String {
        return commandMutex.withLock {
            if (!linkOpen) throw SlcanException("SLCAN link is not open")
            val result = CompletableDeferred<String>()
            pending = Pending(expect, command, result)
            try {
                writeRaw("$command\r")
                withTimeoutOrNull(timeoutMs) { result.await() }
                    ?: throw SlcanException("Timeout waiting for response to \"$command\"")
            } finally {
                if (pending?.result === result) pending = null
            }
        }
    }

    private fun receiveBytes(bytes: ByteArray) {
        rxBuffer.append(String(bytes, Charsets.ISO_8859_1))
        while (true) {
            val cr = rxBuffer.indexOf("\r")
            val lf = rxBuffer.indexOf("\n")
            val bel = rxBuffer.indexOf("\u0007")
            val candidates = listOf(cr, lf, bel).filter { it >= 0 }
            if (candidates.isEmpty()) break
            val sepIndex = candidates.min()
            val sepChar = rxBuffer[sepIndex]
            val line = rxBuffer.substring(0, sepIndex)
            rxBuffer.delete(0, sepIndex + 1)
            if (sepChar == '\u0007') {
                handleLine("\u0007")
            } else if (line.isNotEmpty()) {
                handleLine(line)
            }
        }
    }

    private fun handleLine(line: String) {
        val waiting = pending
        if (waiting != null) {
            val resolved = when (waiting.expect) {
                Expect.FEEDBACK -> {
                    if (line == "\u0007") {
                        waiting.result.completeExceptionally(
                            SlcanException("Command \"${waiting.command}\" failed: legacy SLCAN error (<BEL>)")
                        )
                        true
                    } else if (line.startsWith("#")) {
                        if (line.length == 1) {
                            waiting.result.complete("#")
                        } else {
                            val code = line[1]
                            waiting.result.completeExceptionally(
                                SlcanException(
                                    "Command \"${waiting.command}\" failed: firmware feedback #$code: " +
                                        SlcanCodec.feedbackMessage(code)
                                )
                            )
                        }
                        true
                    } else {
                        false
                    }
                }
                Expect.PREFIX_PLUS -> {
                    if (line.startsWith("+")) {
                        waiting.result.complete(line)
                        true
                    } else {
                        false
                    }
                }
            }
            if (resolved) {
                if (pending === waiting) pending = null
                return
            }
        }

        if (line.startsWith("#") || line == "\u0007") {
            // Stray feedback/error with no waiting command.
            return
        }

        val statusFrame = SlcanCodec.parseStatusLine(line)
        if (statusFrame.isErrorReport) {
            _status.update {
                it.copy(
                    busState = statusFrame.busState ?: it.busState,
                    rxErrors = statusFrame.rxErrors ?: it.rxErrors,
                    txErrors = statusFrame.txErrors ?: it.txErrors,
                    lastError = statusFrame.log ?: it.lastError,
                )
            }
            return
        }
        if (statusFrame.busLoadPct != null) {
            _status.update { it.copy(busLoadPct = statusFrame.busLoadPct) }
            return
        }
        if (statusFrame.log != null) return

        val now = epochMillis() / 1000.0
        val frame = SlcanCodec.parseFrame(line, (now - startEpochSec).coerceAtLeast(0.0), now) ?: return
        if (streaming) {
            _frames.tryEmit(frame)
            frameHub.dispatch(frame)
        }
    }

    private fun failSession(message: String) {
        if (closing) return
        connected = false
        streaming = false
        linkOpen = false
        pending?.result?.completeExceptionally(SlcanException(message))
        pending = null
        _status.update {
            it.copy(connected = false, streaming = false, busState = "Disconnected", lastError = message)
        }
        scope.launch { runCatching { link.close() } }
        readerJob?.cancel()
        failureJob?.cancel()
    }

    override fun close() {
        closing = true
        pending?.result?.completeExceptionally(SlcanException("Session closed"))
        pending = null
        linkOpen = false
        connected = false
        streaming = false
        readerJob?.cancel()
        failureJob?.cancel()
    }
}
