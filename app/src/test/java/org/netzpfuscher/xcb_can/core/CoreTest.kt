package org.netzpfuscher.xcb_can.core

import java.io.File
import kotlinx.coroutines.cancel
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {
    @Test
    fun bitTimingMatchesCanable25Reference() {
        val nominalLimits = TimingLimits(
            brpMax = 512, seg1Max = 256, seg2Max = 128, sjwMax = 128,
        )
        val timing = calculateBitTiming(160_000_000L, 500_000, 75.0, nominalLimits)
        assertNotNull(timing)
        assertEquals(1, timing!!.brp)
        assertEquals(239, timing.seg1)
        assertEquals(80, timing.seg2)
        assertEquals(80, timing.sjw)
        assertEquals(500_000, timing.actualBaud)
        assertTrue(abs(timing.actualSamplePct - 75.0) < 0.2)

        val dataLimits = TimingLimits(
            brpMax = 32, seg1Max = 32, seg2Max = 16, sjwMax = 16,
        )
        val data = calculateBitTiming(160_000_000L, 2_000_000, 75.0, dataLimits)
        assertNotNull(data)
        assertEquals(2, data!!.brp)
        assertEquals(29, data.seg1)
        assertEquals(10, data.seg2)
        assertEquals(10, data.sjw)
    }

    @Test
    fun dbcDecodesMotorolaAndIntelSignals() {
        val text = """
            VERSION "TEST"
            BU_: ECU
            BO_ 100 TestMessage: 8 ECU
             SG_ Moto : 7|16@0+ (0.5,0) [0|100] "V" MMI
             SG_ Intel : 16|8@1+ (2,1) [0|100] "A" MMI
            CM_ BO_ 100 "message comment";
            CM_ SG_ 100 Moto "signal comment";
            VAL_ 100 Moto 0 "Off" 1 "On" ;
        """.trimIndent()
        val parsed = DbcParser.parse(text)
        val db = parsed.database!!
        assertEquals("TEST", db.version)
        assertEquals(1, db.messageCount)
        val message = db.message(100)!!
        assertEquals("message comment", message.comment)
        val moto = message.signals.first { it.name == "Moto" }
        assertEquals("V", moto.unit)
        assertEquals("signal comment", moto.comment)
        assertEquals("On", moto.valueDescriptions[1])
        val frame = CanFrame(timestampSec = 0.0, canId = 100, data = byteArrayOf(0x12, 0x34, 0x56, 0x00, 0x00, 0x00, 0x00, 0x00))
        assertEquals(0x1234L, db.decode(frame, moto)!!.raw)
        assertEquals(0x1234 * 0.5, db.decode(frame, moto)!!.physical, 1e-9)
        assertEquals(1L, rawFromPhysical(moto, 0.5))
        assertEquals("On", db.formatValue(moto, 0.5))
        assertEquals("1.00", db.formatValue(moto, 1.0))
        val intel = message.signals.first { it.name == "Intel" }
        assertEquals(0x56L, db.decode(frame, intel)!!.raw)
        assertEquals(0x56 * 2.0 + 1.0, db.decode(frame, intel)!!.physical, 1e-9)
    }

    @Test
    fun candumpRoundTripIncludesFdAndMarker() {
        val frames = listOf(
            CanFrame(0.0, 0x28A, data = byteArrayOf(1, 2, 3), epochSec = 1_700_000_000.0),
            CanFrame(0.5, 0x1ABCDEF, extended = true, fd = true, brs = true, data = ByteArray(12) { 0x55 }, epochSec = 1_700_000_000.5),
            CanFrame(1.0, 0x123, remote = true, dlc = 4, epochSec = 1_700_000_001.0),
        )
        val text = frames.joinToString("\n") { CandumpCodec.formatFrame(it) } + "\n" +
            CandumpCodec.formatMarkerLine("mark", 1_700_000_000.2, 1)
        val parsed = CandumpCodec.parse(text.lineSequence())
        assertEquals(3, parsed.frames.size)
        assertEquals(1, parsed.markers.size)
        assertTrue(parsed.absoluteTimestamps)
        assertTrue(parsed.frames[1].extended)
        assertTrue(parsed.frames[1].fd)
        assertTrue(parsed.frames[1].brs)
        assertEquals(12, parsed.frames[1].data.size)
        assertTrue(parsed.frames[2].remote)
        assertEquals(4, parsed.frames[2].dlc)
    }

    @Test
    fun ascRoundTripIncludesCanFd() {
        val frames = listOf(
            CanFrame(0.25, 0x28A, data = byteArrayOf(1, 2, 3)),
            CanFrame(1.25, 0x1ABCDEF, extended = true, fd = true, brs = true, data = ByteArray(64) { 0x22 }),
        )
        val text = AscCodec.makeHeader(java.util.Date(0)) +
            frames.joinToString("") { AscCodec.formatFrame(it, it.timestampSec) } +
            AscCodec.formatMarker(1.5, "mark", 1, java.util.Date(0)) +
            AscCodec.FOOTER
        val parsed = AscCodec.parse(text.lineSequence())
        assertEquals(2, parsed.frames.size)
        assertEquals(1, parsed.markers.size)
        assertTrue(parsed.frames[1].extended)
        assertTrue(parsed.frames[1].fd)
        assertEquals(64, parsed.frames[1].data.size)
    }

    @Test
    fun blfRoundTripCompressed() {
        val file = File.createTempFile("xcb-test-", ".blf")
        try {
            val writer = BlfWriter(file, startEpochSec = 1_700_000_000.0)
            writer.writeFrame(
                CanFrame(0.01, 0x28A, data = byteArrayOf(0x11, 0x22)),
                1_700_000_000.01,
            )
            writer.writeFrame(
                CanFrame(0.02, 0x1ABCDEF, extended = true, fd = true, brs = true, data = ByteArray(64) { 0xAA.toByte() }),
                1_700_000_000.02,
            )
            writer.writeMarker("hello marker", 1_700_000_000.015)
            writer.stop()
            val parsed = BlfReader.read(file)
            assertEquals(2, parsed.frames.size)
            assertEquals(1, parsed.markers.size)
            assertEquals(0x28A, parsed.frames[0].canId)
            assertEquals(2, parsed.frames[0].data.size)
            assertTrue(parsed.frames[1].extended)
            assertTrue(parsed.frames[1].fd)
            assertEquals(64, parsed.frames[1].data.size)
            assertEquals("hello marker", parsed.markers.single().label)
            assertTrue(parsed.markers.single().timestampSec > 1_700_000_000.0)
        } finally {
            file.delete()
        }
    }

    @Test
    fun seriesBuilderDecimatesAndKeepsEnvelope() {
        val db = DbcParser.parse(
            "BO_ 1 M: 8 X\n SG_ A : 7|8@0+ (1,0) [0|255] \"\" MMI\n"
        ).database!!
        val frames = (0 until 1000).map { i ->
            CanFrame(i * 0.01, 1, data = byteArrayOf((i % 250).toByte(), 0, 0, 0, 0, 0, 0, 0))
        }
        val ref = SignalRef(1, "A")
        val series = SeriesBuilder.fromTrace(frames, db, listOf(ref))
        val points = series[ref]!!.points
        assertTrue(points.size <= 400)
        assertTrue(points.first().t < 0.2)
        assertTrue(points.last().t > 9.0)
    }

    @Test
    fun e2eAnalyzerFindsSaeJ1850Crc() {
        val frames = (0 until 32).map { i ->
            val payload = byteArrayOf(((i shl 4) or 0x0A).toByte(), i.toByte())
            val crc = E2eAnalyzer.crc8(payload, 0x1D, 0xFF, 0xFF)
            CanFrame(i * 0.01, 0x123, data = payload + crc.toByte())
        }
        val result = E2eAnalyzer.analyze(frames)
        assertNotNull(result)
        assertTrue(result!!.detected)
        assertEquals("CRC-8 SAE-J1850", result.algorithm)
        assertEquals(2, result.crcByte)
        assertTrue(result.counters.any { it.byteIndex == 0 })
    }

    @Test
    fun batteryPresetDecodesCellsAndSnapshot() {
        val data = byteArrayOf(0x69, 0xA0.toByte(), 0, 0, 0, 0, 0, 0)
        val frame = CanFrame(0.0, 0x5F7, data = data)
        val cells = BatteryMap.buildCellSeries(
            listOf(frame),
            dbc = null,
            cfg = BatteryConfig(source = BatterySource.XCB_PRESET, cellCount = 1),
        )
        assertEquals(1, cells.size)
        assertEquals(3.69, cells.single().points.single().v, 1e-6)
        val snapshot = BatteryMap.snapshot(cells, null)
        assertEquals(3.69, snapshot.cells.single().voltage, 1e-6)
        assertEquals(3.69, snapshot.meanV, 1e-6)
    }

    @Test
    fun traceLoaderDetectsAndNormalizesCandump() {
        val file = File.createTempFile("xcb-test-", ".candump")
        try {
            file.writeText(
                "(1000.000000) xcb0 28A#0102\n" +
                    "# (1000.100000) MARKER #1: test\n" +
                    "(1000.500000) xcb0 429#03\n"
            )
            val trace = TraceLoader.load(file)
            assertEquals(2, trace.frames.size)
            assertEquals(1, trace.markers.size)
            assertEquals(0.0, trace.frames.first().timestampSec, 1e-9)
            assertEquals(0.5, trace.frames.last().timestampSec, 1e-9)
            assertEquals(0.1, trace.markers.single().timestampSec, 1e-9)
            assertEquals(0.5, trace.durationSec, 1e-9)
        } finally {
            file.delete()
        }
    }

    @Test
    fun batteryDbPatternAndResistanceUseDbcDecoding() {
        val db = DbcParser.parse(
            """
            BO_ 1 Pack: 8 X
             SG_ Cell_1_V : 0|16@1+ (0.001,0) [0|5] "V" MMI
             SG_ Cell_2_V : 16|16@1+ (0.001,0) [0|5] "V" MMI
             SG_ HV_Current_Cand : 32|16@1+ (0.1,-20) [-100|100] "A" MMI
            """.trimIndent()
        ).database!!
        val message = db.message(1)!!
        val cell1 = message.signals.first { it.name == "Cell_1_V" }
        val cell2 = message.signals.first { it.name == "Cell_2_V" }
        val current = message.signals.first { it.name == "HV_Current_Cand" }
        fun frame(t: Double, volts1: Double, volts2: Double, amps: Double): CanFrame {
            var data = ByteArray(8)
            data = encodeRaw(data, cell1, (volts1 / 0.001).toLong())
            data = encodeRaw(data, cell2, (volts2 / 0.001).toLong())
            data = encodeRaw(data, current, ((amps + 20.0) / 0.1).toLong())
            return CanFrame(t, 1, data = data)
        }
        val frames = listOf(
            frame(0.0, 3.700, 3.710, 20.0),
            frame(1.0, 3.710, 3.720, 30.0),
        )
        val cfg = BatteryConfig(
            source = BatterySource.DBC_PATTERN,
            cellCount = 2,
            dbcPattern = "Cell_",
            packCurrentSignal = "HV_Current_Cand",
            minCurrentA = 10.0,
            minDeltaA = 2.0,
        )
        val cells = BatteryMap.buildCellSeries(frames, db, cfg)
        assertEquals(2, cells.size)
        val resistance = BatteryMap.calculateResistance(cells, frames, db, cfg)
        assertEquals(2, resistance.usedCells)
        assertEquals(2, resistance.intervalCount)
        assertEquals(1.0, resistance.averageMilliOhm, 0.05)
        val snapshot = BatteryMap.snapshot(cells, null, resistance.perCell)
        assertEquals(3.710, snapshot.cells.first().voltage, 1e-6)
        assertEquals(1.0, snapshot.cells.first().resistanceMilliOhm!!, 0.05)
    }

    @Test
    fun virtualSessionStreamsAndCanBeStopped() {
        kotlinx.coroutines.runBlocking {
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
            val session = org.netzpfuscher.xcb_can.transport.VirtualCanSession(scope)
            session.connect()
            val timing = session.configureAndStart(
                org.netzpfuscher.xcb_can.transport.CanConfig(enableFd = true)
            )
            assertNotNull(timing.nominal)
            assertTrue(session.status.value.streaming)
            session.sendFrame(
                CanFrame(0.0, 0x123, data = byteArrayOf(0x01, 0x02))
            )
            kotlinx.coroutines.delay(150)
            assertTrue("virtual bus should produce frames", session.status.value.streaming)
            session.stop()
            assertFalse(session.status.value.streaming)
            scope.cancel()
        }
    }
}
