package org.netzpfuscher.xcb_can.transport

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.netzpfuscher.xcb_can.core.CanFrame
import org.netzpfuscher.xcb_can.transport.candlelight.CandlelightSession
import org.netzpfuscher.xcb_can.transport.candlelight.GsUsbException
import org.netzpfuscher.xcb_can.transport.candlelight.GsUsbIncoming
import org.netzpfuscher.xcb_can.transport.candlelight.GsUsbLink
import org.netzpfuscher.xcb_can.transport.candlelight.GsUsbProtocol
import org.netzpfuscher.xcb_can.transport.candlelight.GsUsbStreamParser

class CandlelightTest {
    @Test
    fun parsesDeviceVersionAndCapabilities() {
        val version = GsUsbProtocol.parseDeviceVersion(
            byteArrayOf(1, 2, 3, 0) + le32(0x261213) + le32(0x010000),
        )
        assertEquals("1.2.3", version.halVersion)
        assertEquals(1, version.channelCount)
        assertEquals("26.12.13", GsUsbProtocol.formatBcdVersion(version.firmwareBcd))

        val features = GsUsbProtocol.FLAG_PROTOCOL_ELMUE or
            GsUsbProtocol.FLAG_CAN_FD or
            GsUsbProtocol.FLAG_BIT_TIMING_FD or
            GsUsbProtocol.FLAG_TERMINATION
        val classic = GsUsbProtocol.parseCapabilities(
            capabilities(features, 160_000_000, 1, 256, 1, 128, 128, 1, 512),
        )
        assertTrue(classic.isElmueProtocol)
        assertTrue(classic.supportsFd)
        assertTrue(classic.supportsTermination)
        assertEquals(160_000_000L, classic.clockHz)
        assertEquals(256, classic.limits.seg1Max)
        assertEquals(512, classic.limits.brpMax)

        val fd = GsUsbProtocol.parseCapabilitiesFd(
            capabilitiesFd(features, 160_000_000, 1, 32, 1, 16, 16, 1, 32),
        )
        assertEquals(32, fd.dataLimits!!.seg1Max)
        assertEquals(32, fd.dataLimits!!.brpMax)
    }

    @Test
    fun encodesClassicAndExtendedTxFrames() {
        val classic = GsUsbProtocol.encodeTxFrame(
            CanFrame(timestampSec = 0.0, canId = 0x7E0, data = byteArrayOf(1, 2, 0xAA.toByte())),
        )
        assertEquals(11, classic.size)
        assertEquals(GsUsbProtocol.MSG_TX_FRAME, classic[1].toInt() and 0xFF)
        assertEquals(0x7E0, le32(classic, 3))
        assertEquals(1, classic[8].toInt() and 0xFF)
        assertEquals(0xAA, classic[10].toInt() and 0xFF)

        val extended = GsUsbProtocol.encodeTxFrame(
            CanFrame(timestampSec = 0.0, canId = 0x18DAF110, extended = true, remote = true, dlc = 5),
        )
        assertEquals(9, extended.size)
        assertEquals(
            0x80000000.toInt() or GsUsbProtocol.CAN_ID_RTR or 0x18DAF110,
            le32(extended, 3),
        )
        assertEquals(5, extended[8].toInt() and 0xFF)
    }

    @Test
    fun encodesFdFrameAndPadsPayload() {
        val data = ByteArray(10) { it.toByte() }
        val encoded = GsUsbProtocol.encodeTxFrame(
            CanFrame(timestampSec = 0.0, canId = 0x123, fd = true, brs = true, data = data),
        )
        assertEquals(8 + 12, encoded.size)
        assertEquals(
            GsUsbProtocol.FRAME_FDF or GsUsbProtocol.FRAME_BRS,
            encoded[2].toInt() and 0xFF,
        )
        assertArrayEquals(data, encoded.copyOfRange(8, 18))
        assertEquals(0, encoded[18].toInt())
        assertEquals(0, encoded[19].toInt())
    }

    @Test
    fun parsesIncomingMessagesAcrossChunks() {
        val parser = GsUsbStreamParser()
        val rx = rxMessage(0x123, byteArrayOf(1, 2, 3), fd = true, brs = true)
        val error = errorMessage(0x40, byteArrayOf(0x30, 0, 0, 0, 0, 0, 1, 2))
        val busload = byteArrayOf(3, GsUsbProtocol.MSG_BUSLOAD.toByte(), 37)
        val stream = rx + error + busload

        assertTrue(parser.append(stream.copyOfRange(0, 4)).isEmpty())
        val messages = parser.append(stream.copyOfRange(4, stream.size))
        assertEquals(3, messages.size)

        val frame = (messages[0] as GsUsbIncoming.RxFrame).frame
        assertEquals(0x123, frame.canId)
        assertTrue(frame.fd)
        assertTrue(frame.brs)
        assertFalse(frame.extended)
        assertArrayEquals(byteArrayOf(1, 2, 3), frame.data)
        assertEquals(3, frame.dlc)

        val reportedError = messages[1] as GsUsbIncoming.ErrorReport
        assertEquals(0x40, reportedError.errId)
        assertTrue(GsUsbProtocol.formatDeviceError(reportedError.errId, reportedError.errData).contains("BusOff"))
        assertEquals(37, (messages[2] as GsUsbIncoming.BusLoad).percent)
    }

    @Test
    fun parsesRemoteFrameDlc() {
        // header(2) + flags(1) + can_id(4) = 7 bytes, then the DLC byte.
        val message = ByteArray(8).apply {
            this[0] = 8
            this[1] = GsUsbProtocol.MSG_RX_FRAME.toByte()
            this[2] = 0
            putLe32(this, 3, GsUsbProtocol.CAN_ID_RTR or 0x321)
            this[7] = 6
        }
        val parsed = GsUsbStreamParser().append(message).single() as GsUsbIncoming.RxFrame
        assertEquals(0x321, parsed.frame.canId)
        assertTrue(parsed.frame.remote)
        assertEquals(6, parsed.frame.dlc)
        assertEquals(0, parsed.frame.data.size)
    }

    @Test
    fun sessionConnectsAndStartsCanFd() = runBlocking {
        val link = FakeLink()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = CandlelightSession(link, scope) { 1_000_000L }
        try {
            val info = session.connect()
            assertTrue(info.supportsFd)
            assertTrue(info.supportsTermination)
            assertEquals("ElmüSoft Candlelight (gs_usb)", info.transport)
            assertEquals("Jhoinrch", info.board)
            assertEquals(160, info.clockMhz)

            val timing = session.configureAndStart(CanConfig())
            assertEquals(500_000, timing.nominal?.actualBaud)
            assertEquals(2_000_000, timing.data?.actualBaud)
            assertTrue(session.status.value.streaming)
            assertEquals("Active", session.status.value.busState)

            val requests = link.controlOutRequests.map { it.first }
            assertTrue(link.controlInRequests.contains(GsUsbProtocol.REQ_GET_CAPABILITIES_FD))
            assertTrue(requests.contains(GsUsbProtocol.REQ_SET_BIT_TIMING))
            assertTrue(requests.contains(GsUsbProtocol.REQ_SET_BIT_TIMING_FD))
            assertTrue(requests.contains(GsUsbProtocol.ELM_REQ_SET_BUSLOAD_REPORT))
            val lastMode = link.controlOutRequests.last { it.first == GsUsbProtocol.REQ_SET_DEVICE_MODE }.second
            assertEquals(1, le32(lastMode, 0))
            assertTrue((le32(lastMode, 4) and GsUsbProtocol.FLAG_PROTOCOL_ELMUE) != 0)
        } finally {
            session.disconnect()
            scope.cancel()
        }
    }

    private class FakeLink : GsUsbLink {
        override val incoming: SharedFlow<ByteArray> = MutableSharedFlow(extraBufferCapacity = 16)
        override val failures: SharedFlow<String> = MutableSharedFlow(extraBufferCapacity = 8)
        override val deviceSerial: String = "3466386030364B07"
        override val channel: Int = 0
        val controlOutRequests = mutableListOf<Pair<Int, ByteArray>>()
        val controlInRequests = mutableListOf<Int>()

        override suspend fun open() = Unit

        override suspend fun controlIn(request: Int, value: Int, length: Int): ByteArray {
            controlInRequests += request
            return when (request) {
                GsUsbProtocol.REQ_GET_CAPABILITIES -> capabilityBytes
                GsUsbProtocol.REQ_GET_CAPABILITIES_FD -> capabilityFdBytes
                GsUsbProtocol.REQ_GET_DEVICE_VERSION ->
                    byteArrayOf(1, 2, 3, 0) + le32(0x261213) + le32(0x010000)
                GsUsbProtocol.ELM_REQ_GET_BOARD_INFO -> boardInfo
                else -> throw GsUsbException("unexpected IN request $request")
            }
        }

        override suspend fun controlOut(request: Int, value: Int, data: ByteArray) {
            controlOutRequests += request to data
        }

        override suspend fun readLastError(): Int? = GsUsbProtocol.FEEDBACK_SUCCESS

        override suspend fun write(bytes: ByteArray) = Unit

        override suspend fun close() = Unit

        private val capabilityBytes = capabilities(
            GsUsbProtocol.FLAG_PROTOCOL_ELMUE or
                GsUsbProtocol.FLAG_CAN_FD or
                GsUsbProtocol.FLAG_BIT_TIMING_FD or
                GsUsbProtocol.FLAG_TERMINATION,
            160_000_000, 1, 256, 1, 128, 128, 1, 512,
        )
        private val capabilityFdBytes = capabilitiesFd(
            GsUsbProtocol.FLAG_PROTOCOL_ELMUE or
                GsUsbProtocol.FLAG_CAN_FD or
                GsUsbProtocol.FLAG_BIT_TIMING_FD or
                GsUsbProtocol.FLAG_TERMINATION,
            160_000_000, 1, 32, 1, 16, 16, 1, 32,
        )
        private val boardInfo = ByteArray(56).apply {
            putLe16(this, 0, 0x468)
            "STM32G431xx".toByteArray().copyInto(this, 2)
            "Jhoinrch".toByteArray().copyInto(this, 27)
            putLe32(this, 52, 1)
        }
    }

    companion object {
        private fun capabilities(
            features: Int,
            clock: Int,
            seg1Min: Int,
            seg1Max: Int,
            seg2Min: Int,
            seg2Max: Int,
            sjwMax: Int,
            brpMin: Int,
            brpMax: Int,
        ): ByteArray = ByteArray(40).apply {
            putLe32(this, 0, features)
            putLe32(this, 4, clock)
            timingLimits(this, 8, seg1Min, seg1Max, seg2Min, seg2Max, sjwMax, brpMin, brpMax)
        }

        private fun capabilitiesFd(
            features: Int,
            clock: Int,
            seg1Min: Int,
            seg1Max: Int,
            seg2Min: Int,
            seg2Max: Int,
            sjwMax: Int,
            brpMin: Int,
            brpMax: Int,
        ): ByteArray = ByteArray(72).apply {
            putLe32(this, 0, features)
            putLe32(this, 4, clock)
            timingLimits(this, 8, 1, 256, 1, 128, 128, 1, 512)
            timingLimits(this, 40, seg1Min, seg1Max, seg2Min, seg2Max, sjwMax, brpMin, brpMax)
        }

        private fun timingLimits(
            bytes: ByteArray,
            offset: Int,
            seg1Min: Int,
            seg1Max: Int,
            seg2Min: Int,
            seg2Max: Int,
            sjwMax: Int,
            brpMin: Int,
            brpMax: Int,
        ) {
            putLe32(bytes, offset + 0, seg1Min)
            putLe32(bytes, offset + 4, seg1Max)
            putLe32(bytes, offset + 8, seg2Min)
            putLe32(bytes, offset + 12, seg2Max)
            putLe32(bytes, offset + 16, sjwMax)
            putLe32(bytes, offset + 20, brpMin)
            putLe32(bytes, offset + 24, brpMax)
            putLe32(bytes, offset + 28, 1)
        }

        private fun rxMessage(canId: Int, data: ByteArray, fd: Boolean, brs: Boolean): ByteArray {
            val size = GsUsbProtocol.RX_HEADER_SIZE + data.size
            return ByteArray(size).apply {
                this[0] = size.toByte()
                this[1] = GsUsbProtocol.MSG_RX_FRAME.toByte()
                this[2] = ((if (fd) GsUsbProtocol.FRAME_FDF else 0) or
                    (if (brs) GsUsbProtocol.FRAME_BRS else 0)).toByte()
                putLe32(this, 3, canId)
                data.copyInto(this, GsUsbProtocol.RX_HEADER_SIZE)
            }
        }

        private fun errorMessage(errId: Int, errData: ByteArray): ByteArray = ByteArray(14).apply {
            this[0] = 14
            this[1] = GsUsbProtocol.MSG_ERROR.toByte()
            putLe32(this, 2, errId)
            errData.copyInto(this, 6)
        }

        private fun le32(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 3].toInt() and 0xFF) shl 24)

        private fun le32(value: Int): ByteArray = ByteArray(4).also { putLe32(it, 0, value) }

        private fun putLe32(bytes: ByteArray, offset: Int, value: Int) {
            bytes[offset] = (value and 0xFF).toByte()
            bytes[offset + 1] = ((value ushr 8) and 0xFF).toByte()
            bytes[offset + 2] = ((value ushr 16) and 0xFF).toByte()
            bytes[offset + 3] = ((value ushr 24) and 0xFF).toByte()
        }

        private fun putLe16(bytes: ByteArray, offset: Int, value: Int) {
            bytes[offset] = (value and 0xFF).toByte()
            bytes[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        }
    }
}
