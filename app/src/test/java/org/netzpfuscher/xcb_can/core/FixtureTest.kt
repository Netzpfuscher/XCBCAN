package org.netzpfuscher.xcb_can.core

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FixtureTest {
    @Test
    fun parsesFullXcbDbc() {
        val text = resource("megane-etech-xcb.dbc")
        val db = DbcParser.parse(text).database!!
        assertEquals(76, db.messageCount)
        assertEquals(249, db.signalCount)
        assertEquals("XCB_2.5", db.version)
        val message = db.message(0x28A)!!
        assertEquals("XCB_28A_VDC_A9", message.name)
        assertEquals(5, message.signals.size)
    }

    @Test
    fun loadsRealCandumpSample() {
        val trace = loadResourceTrace("live_sample.candump")
        assertEquals(1419, trace.frames.size)
        assertTrue(trace.frames.first().timestampSec == 0.0)
        assertTrue(trace.durationSec > 19.0)
        assertEquals(0x28A, trace.frames.first().canId)
    }

    @Test
    fun detectsRealE2eOnVehicleSpeedFrames() {
        val trace = loadResourceTrace("live_sample.candump")
        val frames = trace.frames.filter { it.canId == 0x28A }.takeLast(2000)
        val result = E2eAnalyzer.analyze(frames)
        assertTrue(result != null)
        assertTrue(!result!!.detected)
        assertEquals("Counter only", result.algorithm)
        assertTrue(result.counters.any { it.byteIndex == 6 && it.nibble == CounterNibble.LOW })
    }

    @Test
    fun loadsRealBlfSample() {
        val trace = loadResourceTrace("live_sample.blf")
        assertTrue(trace.frames.isNotEmpty())
        assertTrue(trace.classicCount > 0)
    }

    private fun loadResourceTrace(name: String): CanTrace {
        val bytes = javaClass.classLoader!!.getResourceAsStream(name)!!.use { it.readBytes() }
        val file = Files.createTempFile("xcb-fixture-", "-$name").toFile()
        try {
            file.writeBytes(bytes)
            return TraceLoader.load(file)
        } finally {
            file.delete()
        }
    }

    private fun resource(name: String): String =
        javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().use { it.readText() }
}
