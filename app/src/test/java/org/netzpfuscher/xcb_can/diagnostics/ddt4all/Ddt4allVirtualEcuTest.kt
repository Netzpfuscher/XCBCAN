package org.netzpfuscher.xcb_can.diagnostics.ddt4all

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.netzpfuscher.xcb_can.core.CanFrame
import org.netzpfuscher.xcb_can.transport.CanConfig
import org.netzpfuscher.xcb_can.transport.DiagnosticsCanLink
import org.netzpfuscher.xcb_can.transport.VirtualCanSession
import org.netzpfuscher.xcb_can.transport.LinkStatus
import org.netzpfuscher.xcb_can.transport.VirtualBus

class Ddt4allVirtualEcuTest {
    private fun asset(path: String): String {
        val candidates = listOf(
            File("src/main/assets/$path"),
            File("app/src/main/assets/$path"),
            File("../app/src/main/assets/$path"),
        )
        return candidates.firstOrNull { it.isFile }?.readText() ?: error("Missing asset $path")
    }

    @Test
    fun virtualBcmAnswersSessionAndIdentification() {
        val zipPath = System.getenv("XCB_DDT4ALL_ZIP")
        assumeTrue("Set XCB_DDT4ALL_ZIP to run the virtual ECU test", !zipPath.isNullOrBlank())
        val zip = File(zipPath!!)
        assumeTrue("DDT4all archive not found at $zipPath", zip.isFile)
        val catalog = Ddt4allCatalog(
            zipFile = zip,
            projectsLoader = { asset("ddt4all/projects.json") },
            addressingLoader = { asset("ddt4all/addressing.json") },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val frames = MutableSharedFlow<CanFrame>(extraBufferCapacity = 4096)
        val bus = VirtualBus { frame -> frames.tryEmit(frame) }
        val link = object : DiagnosticsCanLink {
            private val statusFlow = MutableStateFlow(LinkStatus(connected = true, streaming = true))
            override val status: StateFlow<LinkStatus> = statusFlow
            override val frames: SharedFlow<CanFrame> = frames
            override suspend fun sendFrame(frame: CanFrame) {
                bus.publishFromHost(frame)
            }
        }
        val bcm = catalog.listEcus("XCB").first { it.ecuname.equals("C1A_HS_Run2_BCM_DDT_800", ignoreCase = true) }
        val identity = catalog.getAutoidents(bcm.href).lastOrNull()
        val ecu = Ddt4allVirtualEcu(
            bus = bus,
            catalog = catalog,
            href = bcm.href,
            displayName = "virtual BCM",
            identity = identity,
            parentScope = scope,
        )
        try {
            runBlocking {
                val iso = Ddt4allIsoTp(link, scope)
                val uds = Ddt4allUdsClient(iso)
                val options = IsoTpOptions(ext = false, timeoutMs = 2000, nBsMs = 1000)
                // The virtual ECU names its request ID rxId and its response ID txId.
                val requestId = ecu.rxId
                val responseId = ecu.txId
                val tp = uds.testerPresent(requestId, responseId, false, options)
                assertNotNull(tp)
                val session = uds.rawRequest(requestId, responseId, byteArrayOf(0x10, 0x03), options)
                assertEquals(0x50, session[0].toInt() and 0xFF)
                val diag = uds.rawRequest(requestId, responseId, byteArrayOf(0x22, 0xF1.toByte(), 0xA0.toByte()), options)
                val supplier = uds.rawRequest(requestId, responseId, byteArrayOf(0x22, 0xF1.toByte(), 0x8A.toByte()), options)
                val soft = uds.rawRequest(requestId, responseId, byteArrayOf(0x22, 0xF1.toByte(), 0x94.toByte()), options)
                val version = uds.rawRequest(requestId, responseId, byteArrayOf(0x22, 0xF1.toByte(), 0x95.toByte()), options)
                assertTrue(supplier.size > 7)
                val parsed = Ddt4allIdentityMatcher.parseUds(diag, supplier, soft, version)
                assertNotNull(parsed)
                assertEquals(identity?.diagnosticVersion, parsed!!.diagVersion)
                assertTrue(parsed.supplier.contains("CONTINENTAL", ignoreCase = true))
            }
        } finally {
            ecu.destroy()
            catalog.close()
            scope.cancel()
        }
    }
    @Test
    fun virtualEscAnswersOnExtended29BitAddress() {
        val zipPath = System.getenv("XCB_DDT4ALL_ZIP")
        assumeTrue("Set XCB_DDT4ALL_ZIP to run the virtual ECU test", !zipPath.isNullOrBlank())
        val zip = File(zipPath!!)
        assumeTrue("DDT4all archive not found at $zipPath", zip.isFile)
        val catalog = Ddt4allCatalog(
            zipFile = zip,
            projectsLoader = { asset("ddt4all/projects.json") },
            addressingLoader = { asset("ddt4all/addressing.json") },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val frames = MutableSharedFlow<CanFrame>(extraBufferCapacity = 4096)
        val bus = VirtualBus { frame -> frames.tryEmit(frame) }
        val link = object : DiagnosticsCanLink {
            private val statusFlow = MutableStateFlow(LinkStatus(connected = true, streaming = true))
            override val status: StateFlow<LinkStatus> = statusFlow
            override val frames: SharedFlow<CanFrame> = frames
            override suspend fun sendFrame(frame: CanFrame) {
                bus.publishFromHost(frame)
            }
        }
        val esc = catalog.listEcus("XCB").first { it.ecuname.startsWith("ESC_HEVx_C1A_HS_UDS_V2.5", ignoreCase = true) }
        val ecu = Ddt4allVirtualEcu(
            bus = bus,
            catalog = catalog,
            href = esc.href,
            displayName = "virtual ESC",
            identity = catalog.getAutoidents(esc.href).lastOrNull(),
            parentScope = scope,
        )
        try {
            assertTrue(ecu.ext)
            assertEquals(0x18DA2DF1, ecu.rxId)
            assertEquals(0x18DAF12D, ecu.txId)
            runBlocking {
                val iso = Ddt4allIsoTp(link, scope)
                val uds = Ddt4allUdsClient(iso)
                val options = IsoTpOptions(ext = true, timeoutMs = 2500, nBsMs = 1000)
                val tp = uds.testerPresent(ecu.rxId, ecu.txId, false, options)
                assertNotNull(tp)
            }
        } finally {
            ecu.destroy()
            catalog.close()
            scope.cancel()
        }
    }

    @Test
    fun sixVirtualEcusAllAnswerWithSharedParentScope() {
        val zipPath = System.getenv("XCB_DDT4ALL_ZIP")
        assumeTrue("Set XCB_DDT4ALL_ZIP to run the virtual ECU test", !zipPath.isNullOrBlank())
        val zip = File(zipPath!!)
        assumeTrue("DDT4all archive not found at $zipPath", zip.isFile)
        val catalog = Ddt4allCatalog(
            zipFile = zip,
            projectsLoader = { asset("ddt4all/projects.json") },
            addressingLoader = { asset("ddt4all/addressing.json") },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val frames = MutableSharedFlow<CanFrame>(extraBufferCapacity = 4096)
        val bus = VirtualBus { frame -> frames.tryEmit(frame) }
        val link = object : DiagnosticsCanLink {
            private val statusFlow = MutableStateFlow(LinkStatus(connected = true, streaming = true))
            override val status: StateFlow<LinkStatus> = statusFlow
            override val frames: SharedFlow<CanFrame> = frames
            override suspend fun sendFrame(frame: CanFrame) {
                bus.publishFromHost(frame)
            }
        }
        val names = listOf(
            "C1A_HS_Run2_BCM_DDT_800",
            "ESC_HEVx_C1A_HS_UDS_V2.5",
            "RBMS_MCPU_EV2020_2000CL_V1.6",
            "FrontCamera_SUV_SW7p2_V3",
            "A_IVI2_Audio_Amplifier_v1.3",
            "C1AHSEVO_HPCU_UDS_v5",
        )
        val ecus = names.map { name ->
            val summary = catalog.listEcus("XCB").first { it.ecuname.equals(name, ignoreCase = true) }
            Ddt4allVirtualEcu(
                bus = bus,
                catalog = catalog,
                href = summary.href,
                displayName = name,
                identity = catalog.getAutoidents(summary.href).lastOrNull(),
                parentScope = scope,
            )
        }
        try {
            runBlocking {
                val iso = Ddt4allIsoTp(link, scope)
                val uds = Ddt4allUdsClient(iso)
                for (ecu in ecus) {
                    val options = IsoTpOptions(ext = ecu.ext, timeoutMs = 2000, nBsMs = 1000)
                    val response = uds.testerPresent(ecu.rxId, ecu.txId, false, options)
                    assertNotNull("No TesterPresent response for ${ecu.displayName}", response)
                }
            }
        } finally {
            ecus.forEach { it.destroy() }
            catalog.close()
            scope.cancel()
        }
    }

    @Test
    fun virtualAudioReflectsWriteInRead() {
        val zipPath = System.getenv("XCB_DDT4ALL_ZIP")
        assumeTrue("Set XCB_DDT4ALL_ZIP to run the virtual ECU test", !zipPath.isNullOrBlank())
        val zip = File(zipPath!!)
        assumeTrue("DDT4all archive not found at $zipPath", zip.isFile)
        val catalog = Ddt4allCatalog(
            zipFile = zip,
            projectsLoader = { asset("ddt4all/projects.json") },
            addressingLoader = { asset("ddt4all/addressing.json") },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val frames = MutableSharedFlow<CanFrame>(extraBufferCapacity = 4096)
        val bus = VirtualBus { frame -> frames.tryEmit(frame) }
        val link = object : DiagnosticsCanLink {
            private val statusFlow = MutableStateFlow(LinkStatus(connected = true, streaming = true))
            override val status: StateFlow<LinkStatus> = statusFlow
            override val frames: SharedFlow<CanFrame> = frames
            override suspend fun sendFrame(frame: CanFrame) {
                bus.publishFromHost(frame)
            }
        }
        val audio = catalog.listEcus("XCB").first { it.ecuname.equals("A_IVI2_Audio_Amplifier_v1.3", ignoreCase = true) }
        val ecu = Ddt4allVirtualEcu(
            bus = bus,
            catalog = catalog,
            href = audio.href,
            displayName = "virtual audio",
            identity = catalog.getAutoidents(audio.href).lastOrNull(),
            parentScope = scope,
        )
        try {
            val definition = catalog.getDefinition(audio.href)
            val write = definition.requests.first { it.name == "DataWrite.CAN diversity" }
            val read = definition.requests.first { it.name == "DataRead.CAN diversity" }
            runBlocking {
                val iso = Ddt4allIsoTp(link, scope)
                val uds = Ddt4allUdsClient(iso)
                val options = IsoTpOptions(ext = ecu.ext, timeoutMs = 2000, nBsMs = 1000)
                val pdu = Ddt4allCodec.buildRequestPdu(
                    write,
                    mapOf("CAN diversity" to "Slot 1 (C1A)"),
                    definition.data,
                    definition.endian,
                )
                val writeResponse = uds.rawRequest(ecu.rxId, ecu.txId, pdu, options)
                assertEquals(0x6E, writeResponse[0].toInt() and 0xFF)
                val readPdu = Ddt4allCodec.buildRequestPdu(read, emptyMap(), definition.data, definition.endian)
                val readResponse = uds.rawRequest(ecu.rxId, ecu.txId, readPdu, options)
                val values = Ddt4allCodec.decodeRequestResponse(read, readResponse.toHex(), definition.data, definition.endian)
                assertEquals("Slot 1 (C1A)", values["CAN diversity"]?.display)
            }
        } finally {
            ecu.destroy()
            catalog.close()
            scope.cancel()
        }
    }

    @Test
    fun multiFrameReadWorksWithVirtualSessionBackgroundTraffic() {
        val zipPath = System.getenv("XCB_DDT4ALL_ZIP")
        assumeTrue("Set XCB_DDT4ALL_ZIP to run the virtual ECU test", !zipPath.isNullOrBlank())
        val zip = File(zipPath!!)
        assumeTrue("DDT4all archive not found at $zipPath", zip.isFile)
        val catalog = Ddt4allCatalog(
            zipFile = zip,
            projectsLoader = { asset("ddt4all/projects.json") },
            addressingLoader = { asset("ddt4all/addressing.json") },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = VirtualCanSession(scope)
        val audio = catalog.listEcus("XCB").first { it.ecuname.equals("A_IVI2_Audio_Amplifier_v1.3", ignoreCase = true) }
        var ecu: Ddt4allVirtualEcu? = null
        try {
            runBlocking {
                session.connect()
                session.configureAndStart(CanConfig(enableFd = true))
                ecu = Ddt4allVirtualEcu(
                    bus = session.bus,
                    catalog = catalog,
                    href = audio.href,
                    displayName = "virtual audio",
                    identity = catalog.getAutoidents(audio.href).lastOrNull(),
                    parentScope = scope,
                )
                val definition = catalog.getDefinition(audio.href)
                val read = definition.requests.first { it.name == "DataRead.CAN diversity" }
                val iso = Ddt4allIsoTp(session, scope)
                val uds = Ddt4allUdsClient(iso)
                val options = IsoTpOptions(ext = ecu!!.ext, timeoutMs = 2500, nBsMs = 1000)
                assertNotNull("TesterPresent did not answer with background traffic", uds.testerPresent(ecu!!.rxId, ecu!!.txId, false, options))
                assertNotNull(
                    "Single-frame 22 F1 A0 did not answer with background traffic",
                    uds.rawRequest(ecu!!.rxId, ecu!!.txId, byteArrayOf(0x22, 0xF1.toByte(), 0xA0.toByte()), options),
                )
                val pdu = Ddt4allCodec.buildRequestPdu(read, emptyMap(), definition.data, definition.endian)
                val response = uds.rawRequest(ecu!!.rxId, ecu!!.txId, pdu, options)
                val values = Ddt4allCodec.decodeRequestResponse(read, response.toHex(), definition.data, definition.endian)
                assertTrue(response.size >= 8)
                assertNotNull(values["CAN diversity"])
            }
        } finally {
            ecu?.destroy()
            runBlocking { session.disconnect() }
            catalog.close()
            scope.cancel()
        }
    }

    @Test
    fun virtualAudioReadAfterIdentityOnDirectLink() {
        val zipPath = System.getenv("XCB_DDT4ALL_ZIP")
        assumeTrue("Set XCB_DDT4ALL_ZIP to run the virtual ECU test", !zipPath.isNullOrBlank())
        val zip = File(zipPath!!)
        assumeTrue("DDT4all archive not found at $zipPath", zip.isFile)
        val catalog = Ddt4allCatalog(
            zipFile = zip,
            projectsLoader = { asset("ddt4all/projects.json") },
            addressingLoader = { asset("ddt4all/addressing.json") },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val frames = MutableSharedFlow<CanFrame>(extraBufferCapacity = 4096)
        val bus = VirtualBus { frame -> frames.tryEmit(frame) }
        val link = object : DiagnosticsCanLink {
            private val statusFlow = MutableStateFlow(LinkStatus(connected = true, streaming = true))
            override val status: StateFlow<LinkStatus> = statusFlow
            override val frames: SharedFlow<CanFrame> = frames
            override suspend fun sendFrame(frame: CanFrame) {
                bus.publishFromHost(frame)
            }
        }
        val audio = catalog.listEcus("XCB").first { it.ecuname.equals("A_IVI2_Audio_Amplifier_v1.3", ignoreCase = true) }
        val ecu = Ddt4allVirtualEcu(
            bus = bus,
            catalog = catalog,
            href = audio.href,
            displayName = "virtual audio",
            identity = catalog.getAutoidents(audio.href).lastOrNull(),
            parentScope = scope,
        )
        try {
            val definition = catalog.getDefinition(audio.href)
            val read = definition.requests.first { it.name == "DataRead.CAN diversity" }
            runBlocking {
                val iso = Ddt4allIsoTp(link, scope)
                val uds = Ddt4allUdsClient(iso)
                val options = IsoTpOptions(ext = ecu.ext, timeoutMs = 2000, nBsMs = 1000)
                uds.testerPresent(ecu.rxId, ecu.txId, false, options)
                uds.rawRequest(ecu.rxId, ecu.txId, byteArrayOf(0x22, 0xF1.toByte(), 0xA0.toByte()), options)
                val pdu = Ddt4allCodec.buildRequestPdu(read, emptyMap(), definition.data, definition.endian)
                val response = uds.rawRequest(ecu.rxId, ecu.txId, pdu, options)
                assertTrue(response.size >= 8)
            }
        } finally {
            ecu.destroy()
            catalog.close()
            scope.cancel()
        }
    }

    @Test
    fun virtualAudioDirectReadWithoutPriorWrite() {
        val zipPath = System.getenv("XCB_DDT4ALL_ZIP")
        assumeTrue("Set XCB_DDT4ALL_ZIP to run the virtual ECU test", !zipPath.isNullOrBlank())
        val zip = File(zipPath!!)
        assumeTrue("DDT4all archive not found at $zipPath", zip.isFile)
        val catalog = Ddt4allCatalog(
            zipFile = zip,
            projectsLoader = { asset("ddt4all/projects.json") },
            addressingLoader = { asset("ddt4all/addressing.json") },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val frames = MutableSharedFlow<CanFrame>(extraBufferCapacity = 4096)
        val bus = VirtualBus { frame -> frames.tryEmit(frame) }
        val link = object : DiagnosticsCanLink {
            private val statusFlow = MutableStateFlow(LinkStatus(connected = true, streaming = true))
            override val status: StateFlow<LinkStatus> = statusFlow
            override val frames: SharedFlow<CanFrame> = frames
            override suspend fun sendFrame(frame: CanFrame) {
                bus.publishFromHost(frame)
            }
        }
        val audio = catalog.listEcus("XCB").first { it.ecuname.equals("A_IVI2_Audio_Amplifier_v1.3", ignoreCase = true) }
        val ecu = Ddt4allVirtualEcu(
            bus = bus,
            catalog = catalog,
            href = audio.href,
            displayName = "virtual audio",
            identity = catalog.getAutoidents(audio.href).lastOrNull(),
            parentScope = scope,
        )
        try {
            val definition = catalog.getDefinition(audio.href)
            val read = definition.requests.first { it.name == "DataRead.CAN diversity" }
            runBlocking {
                val iso = Ddt4allIsoTp(link, scope)
                val uds = Ddt4allUdsClient(iso)
                val options = IsoTpOptions(ext = ecu.ext, timeoutMs = 2000, nBsMs = 1000)
                val pdu = Ddt4allCodec.buildRequestPdu(read, emptyMap(), definition.data, definition.endian)
                val response = uds.rawRequest(ecu.rxId, ecu.txId, pdu, options)
                assertTrue(response.size >= 8)
            }
        } finally {
            ecu.destroy()
            catalog.close()
            scope.cancel()
        }
    }


}
