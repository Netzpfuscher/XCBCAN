package org.netzpfuscher.xcb_can.recording

import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.netzpfuscher.xcb_can.core.AscCodec
import org.netzpfuscher.xcb_can.core.BlfWriter
import org.netzpfuscher.xcb_can.core.CandumpCodec
import org.netzpfuscher.xcb_can.core.CanFrame
import org.netzpfuscher.xcb_can.core.TraceFormat
import org.netzpfuscher.xcb_can.core.TraceMarker
import org.netzpfuscher.xcb_can.core.toHex

data class RecorderStatus(
    val active: Boolean = false,
    val paused: Boolean = false,
    val format: TraceFormat = TraceFormat.BLF,
    val fileName: String = "",
    val filePath: String = "",
    val frameCount: Long = 0,
    val markerCount: Int = 0,
    val bytesWritten: Long = 0,
    val droppedFrames: Long = 0,
    val lastError: String? = null,
)

/**
 * Records live frames off the UI thread. Frames are queued to a dedicated
 * writer coroutine so a slow disk cannot stall CAN reception.
 */
class TraceRecorder(
    private val workspaceDir: File,
    private val scope: CoroutineScope,
    private val epochMillis: () -> Long = { System.currentTimeMillis() },
) {
    private sealed interface Command {
        data class Start(val format: TraceFormat, val requestedName: String, val done: CompletableDeferred<RecorderStatus>) : Command
        data class Stop(val done: CompletableDeferred<RecorderStatus>) : Command
        data class Frame(val frame: CanFrame) : Command
        data class Marker(val label: String, val done: CompletableDeferred<TraceMarker>) : Command
        data class Pause(val done: CompletableDeferred<RecorderStatus>) : Command
        data class Resume(val done: CompletableDeferred<RecorderStatus>) : Command
    }

    private val _status = MutableStateFlow(RecorderStatus())
    val status: StateFlow<RecorderStatus> = _status

    private val channel = Channel<Command>(capacity = 65_536)
    private var blf: BlfWriter? = null
    private var text: BufferedWriter? = null
    @Volatile
    private var active = false
    @Volatile
    private var paused = false
    private var format = TraceFormat.BLF
    private var file: File? = null
    private var startEpochMs = 0L
    private var frameCount = 0L
    private var markerCount = 0
    private var droppedFrames = 0L
    private var lastError: String? = null

    init {
        scope.launch {
            for (command in channel) {
                try {
                    when (command) {
                        is Command.Start -> handleStart(command)
                        is Command.Stop -> {
                            stopInternal()
                            command.done.complete(_status.value)
                        }
                        is Command.Frame -> if (active && !paused) writeFrame(command.frame)
                        is Command.Marker -> command.done.complete(handleMarker(command.label))
                        is Command.Pause -> {
                            if (active && !paused) {
                                paused = true
                                writeComment("RECORDING PAUSED")
                                publish()
                            }
                            command.done.complete(_status.value)
                        }
                        is Command.Resume -> {
                            if (active && paused) {
                                paused = false
                                writeComment("RECORDING RESUMED")
                                publish()
                            }
                            command.done.complete(_status.value)
                        }
                    }
                } catch (e: Exception) {
                    lastError = e.message ?: e.javaClass.simpleName
                    if (command is Command.Start) command.done.completeExceptionally(e)
                    if (command is Command.Stop) command.done.complete(_status.value.copy(lastError = lastError))
                    if (command is Command.Marker) command.done.completeExceptionally(e)
                }
            }
        }
    }

    fun isActive(): Boolean = active

    fun write(frame: CanFrame) {
        if (!active || paused) return
        if (!channel.trySend(Command.Frame(frame)).isSuccess) {
            droppedFrames++
        }
    }

    suspend fun start(format: TraceFormat, requestedName: String = ""): RecorderStatus {
        val done = CompletableDeferred<RecorderStatus>()
        channel.send(Command.Start(format, requestedName, done))
        return done.await()
    }

    suspend fun stop(): RecorderStatus {
        val done = CompletableDeferred<RecorderStatus>()
        channel.send(Command.Stop(done))
        return done.await()
    }

    suspend fun marker(label: String): TraceMarker {
        val done = CompletableDeferred<TraceMarker>()
        channel.send(Command.Marker(label, done))
        return done.await()
    }

    suspend fun pause(): RecorderStatus {
        val done = CompletableDeferred<RecorderStatus>()
        channel.send(Command.Pause(done))
        return done.await()
    }

    suspend fun resume(): RecorderStatus {
        val done = CompletableDeferred<RecorderStatus>()
        channel.send(Command.Resume(done))
        return done.await()
    }

    suspend fun close() {
        if (isActive()) runCatching { stop() }
    }

    private fun handleStart(command: Command.Start) {
        if (active) stopInternal()
        workspaceDir.mkdirs()
        val extension = when (command.format) {
            TraceFormat.BLF -> "blf"
            TraceFormat.ASC -> "asc"
            TraceFormat.CANDUMP -> "candump"
        }
        val safe = sanitizeName(command.requestedName)
        val base = if (safe.isBlank()) {
            "live_${SimpleDateFormat("yyyy-MM-dd'T'HH-mm-ss", Locale.US).format(Date())}"
        } else {
            safe.substringBeforeLast('.', safe)
        }
        var target = File(workspaceDir, "$base.$extension")
        var suffix = 1
        while (target.exists()) {
            target = File(workspaceDir, "${base}_$suffix.$extension")
            suffix++
        }
        file = target
        format = command.format
        startEpochMs = epochMillis()
        frameCount = 0
        markerCount = 0
        droppedFrames = 0
        lastError = null
        active = true
        paused = false
        when (command.format) {
            TraceFormat.BLF -> {
                blf = BlfWriter(target, startEpochSec = startEpochMs / 1000.0)
            }
            TraceFormat.ASC -> {
                text = BufferedWriter(OutputStreamWriter(FileOutputStream(target), Charsets.UTF_8))
                text?.write(AscCodec.makeHeader(Date(startEpochMs)))
                text?.flush()
            }
            TraceFormat.CANDUMP -> {
                text = BufferedWriter(OutputStreamWriter(FileOutputStream(target), Charsets.UTF_8))
            }
        }
        publish()
        command.done.complete(_status.value)
    }

    private fun writeFrame(frame: CanFrame) {
        val currentFormat = format
        val epoch = frame.epochSec ?: (startEpochMs / 1000.0 + frame.timestampSec)
        when (currentFormat) {
            TraceFormat.BLF -> blf?.writeFrame(frame, epoch)
            TraceFormat.CANDUMP -> text?.write(CandumpCodec.formatFrame(frame.copy(epochSec = epoch)) + "\n")
            TraceFormat.ASC -> {
                val relative = frame.timestampSec.coerceAtLeast(0.0)
                text?.write(AscCodec.formatFrame(frame, relative))
            }
        }
        frameCount++
        if (frameCount % 100L == 0L) {
            publish()
        }
    }

    private fun handleMarker(label: String): TraceMarker {
        val nowMs = epochMillis()
        val nowSec = nowMs / 1000.0
        val clean = label.replace(Regex("[\\r\\n]+"), " ").trim().ifEmpty { "Marker" }
        val index = ++markerCount
        if (active) {
            when (format) {
                TraceFormat.BLF -> blf?.writeMarker(clean, nowSec)
                TraceFormat.CANDUMP -> text?.write(CandumpCodec.formatMarkerLine(clean, nowSec, index) + "\n")
                TraceFormat.ASC -> {
                    val relative = (nowMs - startEpochMs) / 1000.0
                    text?.write(AscCodec.formatMarker(relative, clean, index, Date(nowMs)))
                }
            }
        }
        publish()
        return TraceMarker(
            timestampSec = (nowMs - startEpochMs) / 1000.0,
            index = index,
            label = clean,
        )
    }

    private fun writeComment(message: String) {
        if (!active) return
        val nowMs = epochMillis()
        val nowSec = nowMs / 1000.0
        when (format) {
            TraceFormat.BLF -> blf?.writeMarker(message, nowSec)
            TraceFormat.CANDUMP -> text?.write(CandumpCodec.formatMarkerLine(message, nowSec, ++markerCount) + "\n")
            TraceFormat.ASC -> {
                val relative = (nowMs - startEpochMs) / 1000.0
                text?.write(AscCodec.formatMarker(relative, message, ++markerCount, Date(nowMs)))
            }
        }
    }

    private fun stopInternal() {
        if (!active) {
            publish()
            return
        }
        active = false
        paused = false
        runCatching {
            when (format) {
                TraceFormat.BLF -> blf?.stop()
                TraceFormat.ASC -> {
                    text?.write(AscCodec.FOOTER)
                    text?.flush()
                    text?.close()
                }
                TraceFormat.CANDUMP -> {
                    text?.flush()
                    text?.close()
                }
            }
        }.onFailure { lastError = it.message }
        blf = null
        text = null
        publish()
    }

    private fun publish() {
        _status.value = RecorderStatus(
            active = active,
            paused = paused,
            format = format,
            fileName = file?.name ?: "",
            filePath = file?.absolutePath ?: "",
            frameCount = frameCount,
            markerCount = markerCount,
            bytesWritten = file?.length() ?: 0L,
            droppedFrames = droppedFrames,
            lastError = lastError,
        )
    }

    private fun sanitizeName(name: String): String {
        val base = name.trim().substringAfterLast('/').substringAfterLast('\\')
        return base.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
    }
}
