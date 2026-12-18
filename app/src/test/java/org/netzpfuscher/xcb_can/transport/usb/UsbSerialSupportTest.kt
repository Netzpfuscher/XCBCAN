package org.netzpfuscher.xcb_can.transport.usb

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbSerialSupportTest {
    @Test
    fun knownSlcanIdsAreAccepted() {
        assertTrue(UsbSerialSupport.isKnownSlcanDevice(0x16D0, 0x117E))
        assertTrue(UsbSerialSupport.isKnownSlcanDevice(0x0483, 0x5740))
        assertFalse(UsbSerialSupport.isKnownSlcanDevice(0x0424, 0x4910))
    }

    @Test
    fun onlyCdcAcmIsTreatedAsGenericSlcan() {
        assertTrue(UsbSerialSupport.isCdcAcmInterface(2, 2))
        assertFalse(UsbSerialSupport.isCdcAcmInterface(2, 13))
        assertFalse(UsbSerialSupport.isCdcAcmInterface(10, 0))
    }

    @Test
    fun internalNcmIapBridgeIsIgnored() {
        assertTrue(UsbSerialSupport.isIgnoredUsbBridge(0x0424, 0x4910))
        assertFalse(UsbSerialSupport.isIgnoredUsbBridge(0x16D0, 0x117E))
        assertFalse(UsbSerialSupport.isIgnoredUsbBridge(0x1D50, 0x606F))
    }

    @Test
    fun deviceFilterUsesExplicitCanAdapterIdsOnly() {
        val file = listOf(
            File("src/main/res/xml/device_filter.xml"),
            File("app/src/main/res/xml/device_filter.xml"),
        ).firstOrNull { it.isFile }
        assertNotNull("device_filter.xml not found", file)
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = document.getElementsByTagName("usb-device")
        val ids = mutableSetOf<String>()
        for (index in 0 until nodes.length) {
            val element = nodes.item(index) as org.w3c.dom.Element
            assertFalse("generic class filter must not be present", element.hasAttribute("class"))
            assertFalse("generic subclass filter must not be present", element.hasAttribute("subclass"))
            assertFalse("generic protocol filter must not be present", element.hasAttribute("protocol"))
            ids.add("${element.getAttribute("vendor-id")}:${element.getAttribute("product-id")}")
        }
        assertEquals(setOf("1155:22336", "5840:4478", "7504:24687"), ids)
        assertFalse("0424:4910 must not auto-launch the app", ids.contains("1060:18704"))
    }
}
