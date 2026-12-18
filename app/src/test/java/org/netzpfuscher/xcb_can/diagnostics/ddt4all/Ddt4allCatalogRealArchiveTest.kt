package org.netzpfuscher.xcb_can.diagnostics.ddt4all

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class Ddt4allCatalogRealArchiveTest {
    private fun asset(path: String): String {
        val candidates = listOf(
            File("src/main/assets/$path"),
            File("app/src/main/assets/$path"),
            File("../app/src/main/assets/$path"),
        )
        return candidates.firstOrNull { it.isFile }?.readText() ?: error("Missing asset $path")
    }

    @Test
    fun readsRealArchiveCatalogLayoutAndScanTargets() {
        val zipPath = System.getenv("XCB_DDT4ALL_ZIP")
        assumeTrue("Set XCB_DDT4ALL_ZIP to run the real DDT4all archive test", !zipPath.isNullOrBlank())
        val zip = File(zipPath!!)
        assumeTrue("DDT4all archive not found at $zipPath", zip.isFile)
        val catalog = Ddt4allCatalog(
            zipFile = zip,
            projectsLoader = { asset("ddt4all/projects.json") },
            addressingLoader = { asset("ddt4all/addressing.json") },
        )
        try {
            val status = catalog.status()
            assertTrue(status.error ?: "", status.ok)
            assertTrue(status.ecuDefinitions > 1000)

            val cars = catalog.listCars()
            val xcb = cars.firstOrNull { it.code.equals("XCB", ignoreCase = true) }
            assertNotNull("XCB project missing", xcb)
            assertTrue(xcb!!.ecuCount > 100)

            val ecus = catalog.listEcus("XCB")
            assertTrue(ecus.size > 100)
            val bcm = ecus.first { it.ecuname.equals("C1A_HS_Run2_BCM_DDT_800", ignoreCase = true) }
            val loaded = catalog.loadEcu(bcm.href)
            assertEquals("CAN", loaded.info.protocol)
            assertEquals(0x745, loaded.info.txId)
            assertEquals(0x765, loaded.info.rxId)
            assertTrue(loaded.info.layout.screens.size > 100)
            assertTrue(loaded.info.layout.categories.isNotEmpty())
            assertTrue(loaded.info.sessionCommandHex != null)
            assertTrue(loaded.info.testerPresentHex.isNotBlank())

            val screen = catalog.getScreen(bcm.href, "AftersalesAlarm - Read")
            assertTrue(screen.displays.isNotEmpty())
            assertTrue(screen.requests.isNotEmpty())
            assertTrue(screen.data.isNotEmpty())
            assertNotNull(screen.resolveRequest(screen.displays.first().request))

            val targets = catalog.listScanTargets("XCB")
            assertTrue(targets.hasAddressing)
            assertTrue(targets.targets.isNotEmpty())
            assertTrue(targets.targets.any { it.ecus.any { ecu -> ecu.href == bcm.href } })

            // Reopening after an archive swap must rebuild the db, project and
            // definition caches rather than keeping the previous db.json.
            catalog.close()
            val reopened = catalog.status()
            assertTrue(reopened.error ?: "", reopened.ok)
            assertTrue(reopened.ecuDefinitions > 1000)
            assertTrue(catalog.listCars().any { it.code.equals("XCB", ignoreCase = true) })
        } finally {
            catalog.close()
        }
    }
}
