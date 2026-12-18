package org.netzpfuscher.xcb_can.diagnostics.ddt4all

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.netzpfuscher.xcb_can.core.CanFrame
import org.netzpfuscher.xcb_can.transport.DiagnosticsCanLink
import org.netzpfuscher.xcb_can.transport.LinkStatus

class Ddt4allIsoTpTest {
    private class ScriptedLink(
        private val scope: CoroutineScope,
        private val response: suspend (CanFrame) -> List<DelayFrame>,
    ) : DiagnosticsCanLink {
        private val frameFlow = MutableSharedFlow<CanFrame>(extraBufferCapacity = 32)
        override val status: StateFlow<LinkStatus> = MutableStateFlow(LinkStatus(connected = true, streaming = true))
        override val frames: SharedFlow<CanFrame> = frameFlow

        data class DelayFrame(val delayMs: Long, val frame: CanFrame)

        override suspend fun sendFrame(frame: CanFrame) {
            scope.launch {
                var last = 0L
                for (entry in response(frame)) {
                    delay((entry.delayMs - last).coerceAtLeast(0))
                    last = entry.delayMs
                    frameFlow.emit(entry.frame)
                }
            }
        }
    }

    private fun response(data: ByteArray, fd: Boolean = false, canId: Int = 0x7E8): CanFrame =
        CanFrame(timestampSec = 0.0, canId = canId, extended = false, fd = fd, brs = fd, dlc = data.size, data = data)

    @Test
    fun acceptsADifferentFrameFormatForTheResponse() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // Classic request options, but the ECU answers with a CAN-FD frame.
            // The old receive filter dropped this and timed out.
            val link = ScriptedLink(scope) {
                listOf(ScriptedLink.DelayFrame(0, response(byteArrayOf(0x02, 0x7E, 0x00), fd = true)))
            }
            val iso = Ddt4allIsoTp(link, scope)
            val uds = Ddt4allUdsClient(iso)
            val tp = uds.testerPresent(
                txId = 0x7E0,
                rxId = 0x7E8,
                suppressPositive = false,
                options = IsoTpOptions(ext = false, timeoutMs = 1000),
            )
            assertNotNull(tp)
            assertEquals(0x7E, tp!![0].toInt() and 0xFF)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun responsePendingExtendsTheTimeoutPerFrame() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // Two ResponsePending frames, each 200 ms apart. The old single
            // 300 ms overall timeout expired before the final positive reply.
            val link = ScriptedLink(scope) {
                listOf(
                    ScriptedLink.DelayFrame(0, response(byteArrayOf(0x03, 0x7F, 0x3E, 0x78))),
                    ScriptedLink.DelayFrame(200, response(byteArrayOf(0x03, 0x7F, 0x3E, 0x78))),
                    ScriptedLink.DelayFrame(400, response(byteArrayOf(0x02, 0x7E, 0x00))),
                )
            }
            val iso = Ddt4allIsoTp(link, scope)
            val uds = Ddt4allUdsClient(iso)
            val tp = uds.testerPresent(
                txId = 0x7E0,
                rxId = 0x7E8,
                suppressPositive = false,
                options = IsoTpOptions(ext = false, timeoutMs = 300),
            )
            assertNotNull(tp)
            assertEquals(0x7E, tp!![0].toInt() and 0xFF)
        } finally {
            scope.cancel()
        }
    }
}
