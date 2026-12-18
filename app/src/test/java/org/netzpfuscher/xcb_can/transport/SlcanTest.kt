package org.netzpfuscher.xcb_can.transport

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.netzpfuscher.xcb_can.core.CanFrame

class SlcanTest {
    @Test
    fun encodesAndParsesClassicAndFdFrames() {
        val classic = CanFrame(0.0, 0x28A, data = byteArrayOf(0x12, 0x34, 0xAB.toByte()))
        val encodedClassic = SlcanCodec.encode(classic)
        assertEquals("t28A31234AB", encodedClassic)
        val parsedClassic = SlcanCodec.parseFrame(encodedClassic, 0.5, 100.5)!!
        assertEquals(0x28A, parsedClassic.canId)
        assertEquals("1234AB", parsedClassic.dataHex)
        assertEquals(0.5, parsedClassic.timestampSec, 0.0)

        val extendedFd = CanFrame(
            0.0,
            0x1ABCDEF,
            extended = true,
            fd = true,
            brs = true,
            data = ByteArray(12) { 0x55 },
        )
        val encodedFd = SlcanCodec.encode(extendedFd)
        assertTrue(encodedFd.startsWith("B01ABCDEF9"))
        val parsedFd = SlcanCodec.parseFrame(encodedFd, 0.0, 0.0)!!
        assertTrue(parsedFd.extended)
        assertTrue(parsedFd.fd)
        assertTrue(parsedFd.brs)
        assertEquals(12, parsedFd.data.size)

        val remote = CanFrame(0.0, 0x123, remote = true, dlc = 4)
        assertEquals("r1234", SlcanCodec.encode(remote))
        val parsedRemote = SlcanCodec.parseFrame("r1234", 0.0, 0.0)!!
        assertTrue(parsedRemote.remote)
        assertEquals(4, parsedRemote.dlc)
    }

    @Test
    fun parsesFirmwareResponse() {
        val info = SlcanCodec.parseVersionResponse(
            "+Board: Multiboard\tMCU: STM32G431\tDevID: 1128\tFirmware: 251218\tSlcan: 106\t" +
                "Clock: 160\tChannels: 1\tQuartz: Yes\tLimits: 512,256,128,128,32,32,16,16\tHAL: 1.2.4\tSerial: 1234"
        )
        assertEquals("Multiboard", info.board)
        assertEquals("STM32G431", info.mcu)
        assertEquals(160L, info.clockMhz)
        assertTrue(info.supportsFd)
        assertEquals(512, info.nominalLimits.brpMax)
        assertEquals(32, info.dataLimits.brpMax)
        assertNotNull(info.firmwareVersion)
    }

    @Test
    fun sessionConnectsStartsAndTransmits() {
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val link = FakeSlcanLink()
            val session = SlcanSession(link, scope)
            try {
                val info = session.connect()
                assertTrue(link.opened)
                assertEquals("Multiboard", info.board)
                assertTrue(session.status.value.connected)
                val timing = session.configureAndStart(CanConfig(enableFd = true))
                assertNotNull(timing.nominal)
                assertNotNull(timing.data)
                assertTrue(session.status.value.streaming)
                session.sendFrame(CanFrame(0.0, 0x28A, data = byteArrayOf(1, 2)))
                assertTrue(link.writes.any { it.startsWith("t28A20102") })
                session.stop()
                assertTrue(!session.status.value.streaming)
            } finally {
                session.disconnect()
                scope.cancel()
            }
        }
    }
}

private class FakeSlcanLink : SlcanByteLink {
    private val incomingFlow = MutableSharedFlow<ByteArray>(replay = 16, extraBufferCapacity = 32)
    private val failureFlow = MutableSharedFlow<String>(extraBufferCapacity = 2)
    override val incoming: SharedFlow<ByteArray> = incomingFlow
    override val failures: SharedFlow<String> = failureFlow
    var opened = false
    val writes = mutableListOf<String>()

    override suspend fun open() {
        opened = true
    }

    override suspend fun write(bytes: ByteArray) {
        val command = String(bytes, Charsets.ISO_8859_1).trimEnd('\r')
        writes.add(command)
        when {
            command == "V" -> incomingFlow.emit("+Board: Multiboard\tMCU: STM32G431\tClock: 160\tLimits: 512,256,128,128,32,32,16,16\tSerial: 1\r".toByteArray())
            command == "*Boot0:?" -> incomingFlow.emit("+1\r".toByteArray())
            command == "C" -> Unit
            command.startsWith("MF") || command.startsWith("s") || command.startsWith("y") ||
                command.startsWith("M") || command.startsWith("L") || command.startsWith("O") ||
                command.startsWith("t") || command.startsWith("T") -> incomingFlow.emit("#\r".toByteArray())
            else -> incomingFlow.emit("#\r".toByteArray())
        }
    }

    override suspend fun close() {
        opened = false
    }
}
