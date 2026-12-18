package org.netzpfuscher.xcb_can.transport.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import kotlinx.coroutines.flow.MutableSharedFlow

data class UsbSerialDeviceInfo(
    val id: String,
    val deviceName: String,
    val label: String,
    val vendorId: Int,
    val productId: Int,
    val serialNumber: String?,
    val hasPermission: Boolean,
)

data class UsbPermissionResult(
    val id: String,
    val granted: Boolean,
)

object UsbPermissionBus {
    val results = MutableSharedFlow<UsbPermissionResult>(extraBufferCapacity = 8)

    fun publish(result: UsbPermissionResult) {
        results.tryEmit(result)
    }
}

class UsbPermissionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent == null) return
        @Suppress("DEPRECATION")
        val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
        val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
        UsbPermissionBus.publish(UsbPermissionResult(UsbSerialSupport.idFor(device), granted))
    }
}

object UsbSerialSupport {
    const val ACTION_USB_PERMISSION = "org.netzpfuscher.xcb_can.action.USB_PERMISSION"

    fun manager(context: Context): UsbManager =
        context.getSystemService(Context.USB_SERVICE) as UsbManager

    fun idFor(device: UsbDevice): String =
        "${device.deviceName}:${device.vendorId}:${device.productId}:${device.serialNumber ?: ""}"

    fun info(context: Context, device: UsbDevice): UsbSerialDeviceInfo {
        val manager = manager(context)
        val label = listOfNotNull(
            device.productName?.takeIf { it.isNotBlank() },
            device.manufacturerName?.takeIf { it.isNotBlank() },
        ).joinToString(" · ").ifBlank {
            "%04X:%04X".format(device.vendorId, device.productId)
        }
        return UsbSerialDeviceInfo(
            id = idFor(device),
            deviceName = device.deviceName,
            label = label,
            vendorId = device.vendorId,
            productId = device.productId,
            serialNumber = device.serialNumber,
            hasPermission = manager.hasPermission(device),
        )
    }

    fun findDevices(context: Context): List<UsbDevice> {
        val manager = manager(context)
        return manager.deviceList.values
            .filter { isSlcanDevice(it) }
            .sortedBy { it.deviceName }
    }

    fun isSlcanDevice(device: UsbDevice): Boolean {
        if (isIgnoredUsbBridge(device.vendorId, device.productId)) return false
        if (isKnownSlcanDevice(device.vendorId, device.productId)) return true
        return (0 until device.interfaceCount).any { index ->
            val iface = device.getInterface(index)
            isCdcAcmInterface(iface.interfaceClass, iface.interfaceSubclass)
        }
    }

    /**
     * SLCAN adapters present a CDC-ACM communications interface (class 02,
     * subclass 02). NCM (02/13), CDC data-only interfaces and vendor IAP
     * bridges are not SLCAN, even though the old broad class match accepted
     * them.
     */
    internal fun isCdcAcmInterface(interfaceClass: Int, interfaceSubclass: Int): Boolean =
        interfaceClass == UsbConstants.USB_CLASS_COMM && interfaceSubclass == 2

    internal fun isKnownSlcanDevice(vendorId: Int, productId: Int): Boolean =
        (vendorId == 0x16D0 && productId == 0x117E) ||
            (vendorId == 0x0483 && productId == 0x5740)

    /**
     * Microchip USB49xx NCM/IAP bridge exposed internally by some head units.
     * It is not a CAN adapter and must never launch the app or appear in the
     * SLCAN device list.
     */
    internal fun isIgnoredUsbBridge(vendorId: Int, productId: Int): Boolean =
        vendorId == 0x0424 && productId == 0x4910

    /**
     * Candlelight firmware enumerates as a vendor-specific interface, not as
     * CDC-ACM. The tested ElmueSoft CANable 2.5 firmware uses 1d50:606f and
     * exposes a two-endpoint vendor interface plus a separate DFU interface.
     */
    fun findCandlelightDevices(context: Context): List<UsbDevice> {
        val manager = manager(context)
        return manager.deviceList.values
            .filter { isCandlelightDevice(it) }
            .sortedBy { it.deviceName }
    }

    fun isCandlelightDevice(device: UsbDevice): Boolean =
        device.vendorId == CANDLELIGHT_VENDOR_ID &&
            device.productId == CANDLELIGHT_PRODUCT_ID &&
            hasCandlelightInterface(device)

    private fun hasCandlelightInterface(device: UsbDevice): Boolean =
        (0 until device.interfaceCount).any { index ->
            val iface = device.getInterface(index)
            iface.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC &&
                iface.interfaceSubclass == UsbConstants.USB_CLASS_VENDOR_SPEC &&
                iface.interfaceProtocol == UsbConstants.USB_CLASS_VENDOR_SPEC &&
                iface.endpointCount == 2
        }

    fun findByInfoId(context: Context, id: String): UsbDevice? =
        (findDevices(context) + findCandlelightDevices(context)).firstOrNull { idFor(it) == id }

    private const val CANDLELIGHT_VENDOR_ID = 0x1D50
    private const val CANDLELIGHT_PRODUCT_ID = 0x606F

    fun requestPermission(context: Context, device: UsbDevice) {
        val manager = manager(context)
        val intent = Intent(ACTION_USB_PERMISSION).setClass(context, UsbPermissionReceiver::class.java)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        val pendingIntent = PendingIntent.getBroadcast(context, idFor(device).hashCode(), intent, flags)
        manager.requestPermission(device, pendingIntent)
    }
}

/**
 * Temporary detach monitor for one open connection. Kept here so the CDC
 * transport can fail fast when the CANable is unplugged.
 */
internal class UsbDetachReceiver(
    private val context: Context,
    private val device: UsbDevice,
    private val onDetached: () -> Unit,
) : BroadcastReceiver() {
    private var registered = false

    fun register() {
        if (registered) return
        val filter = IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED)
        context.registerReceiver(this, filter)
        registered = true
    }

    fun unregister() {
        if (!registered) return
        runCatching { context.unregisterReceiver(this) }
        registered = false
    }

    override fun onReceive(context: Context?, intent: Intent?) {
        @Suppress("DEPRECATION")
        val detached = intent?.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
        if (detached.deviceName == device.deviceName) onDetached()
    }
}
