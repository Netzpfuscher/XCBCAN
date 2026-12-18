package org.netzpfuscher.xcb_can.recording

import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.netzpfuscher.xcb_can.core.CanFrame
import org.netzpfuscher.xcb_can.core.TraceFormat
import org.netzpfuscher.xcb_can.core.TraceLoader

class TraceRecorderTest {
    @Test
    fun writesBlfWithFrameAndMarker() = runBlocking {
        assertRoundTrip(TraceFormat.BLF, "unit.blf")
    }

    @Test
    fun writesCandumpWithFrameAndMarker() = runBlocking {
        assertRoundTrip(TraceFormat.CANDUMP, "unit.candump")
    }

    @Test
    fun writesAscWithFrameAndMarker() = runBlocking {
        assertRoundTrip(TraceFormat.ASC, "unit.asc")
    }

    private suspend fun assertRoundTrip(format: TraceFormat, name: String) {
        val dir = Files.createTempDirectory("xcb-recorder-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val recorder = TraceRecorder(dir, scope)
        try {
            val started = recorder.start(format, name)
            assertTrue(started.active)
            recorder.write(
                CanFrame(
                    timestampSec = 0.01,
                    canId = 0x28A,
                    data = byteArrayOf(0x11, 0x22, 0x33),
                    epochSec = 1_700_000_000.01,
                )
            )
            recorder.write(
                CanFrame(
                    timestampSec = 0.02,
                    canId = 0x1ABCDEF,
                    extended = true,
                    fd = true,
                    brs = true,
                    data = ByteArray(12) { 0x44 },
                    epochSec = 1_700_000_000.02,
                )
            )
            val marker = recorder.marker("unit marker")
            assertEquals("unit marker", marker.label)
            val stopped = recorder.stop()
            assertTrue(!stopped.active)
            val file = dir.listFiles()?.firstOrNull { it.name.endsWith(if (format == TraceFormat.CANDUMP) "candump" else name.substringAfterLast('.')) }
                ?: dir.listFiles()!!.first()
            val trace = TraceLoader.load(file)
            assertEquals(2, trace.frames.size)
            assertEquals(1, trace.markers.size)
            assertEquals("unit marker", trace.markers.single().label)
            assertEquals(0x28A, trace.frames[0].canId)
            assertTrue(trace.frames[1].fd)
        } finally {
            runCatching { recorder.stop() }
            scope.cancel()
            dir.deleteRecursively()
        }
    }
}
