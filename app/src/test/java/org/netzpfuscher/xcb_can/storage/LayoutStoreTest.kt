package org.netzpfuscher.xcb_can.storage

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.netzpfuscher.xcb_can.core.SignalRef

class LayoutStoreTest {
    @Test
    fun savesChartsAndCardsAsDesktopCompatibleLayout() {
        val directory = Files.createTempDirectory("xcb-layout-modes").toFile()
        val file = File(directory, "xcb-layouts.json")
        val voltage = SignalRef(0x6E9, "HV_PackVoltage")
        val soc = SignalRef(0x429, "HV_SoC")
        try {
            val store = LayoutStore(file)
            store.save(
                name = "Modes",
                chartSignals = listOf(voltage),
                cards = listOf(
                    SavedSignalCard(voltage, SignalCardMode.GAUGE),
                    SavedSignalCard(soc, SignalCardMode.BITS),
                ),
                windowSec = 30.0,
                gaugeAutoScale = true,
            )
            val loaded = store.load().single { it.name == "Modes" }
            assertEquals(listOf(voltage), loaded.chartSignals)
            assertEquals(
                listOf(
                    SavedSignalCard(voltage, SignalCardMode.GAUGE),
                    SavedSignalCard(soc, SignalCardMode.BITS),
                ),
                loaded.cards,
            )
            assertTrue(loaded.gaugeAutoScale)
            val saved = file.readText()
            assertTrue(saved.contains("\"gauges\""))
            assertTrue(saved.contains("\"viewMode\": \"arc\""))
            assertTrue(saved.contains("\"viewMode\": \"bitfield\""))
            assertTrue(saved.contains("\"gaugeAutoScale\": true"))
            assertFalse(saved.contains("\"signalViews\""))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun importsDesktopCardModesAndPreservesUnknownLayoutFields() {
        val directory = Files.createTempDirectory("xcb-layout-desktop").toFile()
        val file = File(directory, "xcb-layouts.json")
        try {
            file.writeText(
                """
                {
                  "Desktop": {
                    "chartSignals": [
                      {"canId":1737,"sigName":"HV_PackVoltage","color":"#f87171"}
                    ],
                    "gauges": [
                      {"canId":1737,"sigName":"HV_PackVoltage","viewMode":"arc","color":"#f87171"}
                    ],
                    "chartOptions": {"normalized":false,"windowSec":"10","customWindowSec":15},
                    "extraField": 42
                  }
                }
                """.trimIndent(),
            )
            val store = LayoutStore(file)
            val loaded = store.load().single()
            assertEquals(SignalRef(1737, "HV_PackVoltage"), loaded.chartSignals.single())
            assertEquals(
                listOf(SavedSignalCard(SignalRef(1737, "HV_PackVoltage"), SignalCardMode.GAUGE)),
                loaded.cards,
            )
            assertEquals(false, loaded.gaugeAutoScale)
            store.save("Desktop", loaded.chartSignals, loaded.cards, loaded.windowSec)
            val saved = file.readText()
            assertTrue(saved.contains("\"normalized\""))
            assertTrue(saved.contains("\"customWindowSec\""))
            assertTrue(saved.contains("\"color\""))
            assertTrue(saved.contains("\"extraField\""))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun migratesLegacySignalViewsIntoGaugeAndBitsCards() {
        val directory = Files.createTempDirectory("xcb-layout-legacy").toFile()
        val file = File(directory, "xcb-layouts.json")
        try {
            file.writeText(
                """
                {
                  "Legacy": {
                    "chartSignals": [
                      {"canId":1737,"sigName":"HV_PackVoltage"},
                      {"canId":1065,"sigName":"HV_SoC"},
                      {"canId":1107,"sigName":"BatteryVoltage_12V"}
                    ],
                    "signalViews": {
                      "1737:S:HV_PackVoltage": "gauge",
                      "1065:S:HV_SoC": "binary",
                      "1107:S:BatteryVoltage_12V": "text"
                    },
                    "chartOptions": {"windowSec":"30"},
                    "gaugeAutoScale": true
                  }
                }
                """.trimIndent(),
            )
            val loaded = LayoutStore(file).load().single()
            assertEquals(3, loaded.chartSignals.size)
            assertEquals(
                listOf(
                    SavedSignalCard(SignalRef(1737, "HV_PackVoltage"), SignalCardMode.GAUGE),
                    SavedSignalCard(SignalRef(1065, "HV_SoC"), SignalCardMode.BITS),
                ),
                loaded.cards,
            )
            assertTrue(loaded.gaugeAutoScale)
        } finally {
            directory.deleteRecursively()
        }
    }
}
