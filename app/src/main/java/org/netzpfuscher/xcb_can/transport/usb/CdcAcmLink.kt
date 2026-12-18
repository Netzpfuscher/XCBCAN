package org.netzpfuscher.xcb_can.transport.usb

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.netzpfuscher.xcb_can.transport.SlcanByteLink

/**
 * Minimal USB CDC-ACM transport for CANable SLCAN firmware.
 *
 * The kernel's cdc_acm driver is not used: Android apps own the USB device
 * through UsbManager. Only byte transport is implemented here, keeping the
 * SLCAN state machine in SlcanSession.
 */
class CdcAcmLink(
    context: Context,
    private val device: UsbDevice,
    private val scope: CoroutineScope,
) : SlcanByteLink {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
    private val incomingFlow = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    private val failureFlow = MutableSharedFlow<String>(extraBufferCapacity = 8)
    override val incoming: SharedFlow<ByteArray> = incomingFlow
    override val failures: SharedFlow<String> = failureFlow

    private val writeMutex = Mutex()
    private var connection: UsbDeviceConnection? = null
    private var commInterface: UsbInterface? = null
    private var dataInterface: UsbInterface? = null
    private var inEndpoint: UsbEndpoint? = null
    private var outEndpoint: UsbEndpoint? = null
    private var readJob: Job? = null
    private var detachReceiver: UsbDetachReceiver? = null
    @Volatile
    private var open = false
    @Volatile
    private var closing = false

    override suspend fun open() = withContext(Dispatchers.IO) {
        if (open) return@withContext
        closing = false
        val usbManager = manager
        if (!usbManager.hasPermission(device)) {
            throw IllegalStateException("USB permission has not been granted for ${device.productName ?: device.deviceName}")
        }
        val connection = usbManager.openDevice(device)
            ?: throw IllegalStateException("Cannot open USB device (permission denied or device detached)")
        val interfaces = (0 until device.interfaceCount).map { device.getInterface(it) }
        val comm = interfaces.firstOrNull {
            it.interfaceClass == UsbConstants.USB_CLASS_COMM && it.interfaceSubclass == 2
        } ?: interfaces.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_COMM }
            ?: run {
                connection.close()
                throw IllegalStateException("No CDC communication interface found")
            }
        val data = interfaces.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA }
            ?: interfaces.firstOrNull { iface ->
                iface.interfaceClass == UsbConstants.USB_CLASS_COMM && iface.endpointCount > 0
            } ?: comm

        try {
            if (!connection.claimInterface(comm, true)) {
                throw IllegalStateException("Cannot claim CDC communication interface")
            }
            if (data.id != comm.id && !connection.claimInterface(data, true)) {
                throw IllegalStateException("Cannot claim CDC data interface")
            }
            val endpoints = data.endpoints()
            val input = endpoints.firstOrNull {
                it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_IN
            } ?: endpoints.firstOrNull { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_IN }
            val output = endpoints.firstOrNull {
                it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_OUT
            } ?: endpoints.firstOrNull { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_OUT }
            if (input == null || output == null) {
                throw IllegalStateException("CDC-ACM data interface has no bulk IN/OUT endpoint")
            }
            configureLine(connection, comm)
            connection.controlTransfer(
                0x21, // class request, host to device, interface
                0x22, // SET_CONTROL_LINE_STATE
                0x03, // DTR | RTS
                0,
                null,
                0,
                1000,
            )
            this@CdcAcmLink.connection = connection
            commInterface = comm
            dataInterface = data
            inEndpoint = input
            outEndpoint = output
            open = true

            val receiver = UsbDetachReceiver(appContext, device) {
                if (open) {
                    failureFlow.tryEmit("CANable was unplugged")
                    scope.launch { runCatching { close() } }
                }
            }
            receiver.register()
            detachReceiver = receiver

            readJob = scope.launch(Dispatchers.IO) { readLoop(connection, input, output) }
        } catch (e: Exception) {
            runCatching { connection.releaseInterface(data) }
            runCatching { connection.releaseInterface(comm) }
            runCatching { connection.close() }
            throw e
        }
    }

    private fun configureLine(connection: UsbDeviceConnection, comm: UsbInterface) {
        val lineCoding = byteArrayOf(
            0x00, 0xC2.toByte(), 0x01, 0x00, // 115200 baud, little-endian
            0x00, // 1 stop bit
            0x00, // no parity
            0x08, // 8 data bits
        )
        val result = connection.controlTransfer(
            0x21, // class request, host to device, interface
            0x20, // SET_LINE_CODING
            0,
            comm.id,
            lineCoding,
            lineCoding.size,
            1000,
        )
        if (result < 0) throw IllegalStateException("Cannot set CDC line coding to 115200 8N1")
    }

    private fun UsbInterface.endpoints(): List<UsbEndpoint> =
        (0 until endpointCount).mapNotNull { getEndpoint(it) }

    private fun writeAll(connection: UsbDeviceConnection, endpoint: UsbEndpoint, bytes: ByteArray) {
        var offset = 0
        while (offset < bytes.size) {
            val remaining = bytes.size - offset
            val chunk = if (remaining > 4096) 4096 else remaining
            val slice = if (chunk == bytes.size) bytes else bytes.copyOfRange(offset, offset + chunk)
            val written = connection.bulkTransfer(endpoint, slice, chunk, 1500)
            if (written < 0) throw IllegalStateException("USB bulk write failed")
            offset += written
            if (written == 0) throw IllegalStateException("USB bulk write returned zero")
        }
    }

    private fun readLoop(
        connection: UsbDeviceConnection,
        input: UsbEndpoint,
        output: UsbEndpoint,
    ) {
        val buffer = ByteArray(4096)
        try {
            while (open) {
                val n = connection.bulkTransfer(input, buffer, buffer.size, 250)
                if (n > 0) {
                    incomingFlow.tryEmit(buffer.copyOf(n))
                }
            }
        } catch (e: Exception) {
            if (!closing) failureFlow.tryEmit("USB read failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            val connection = connection
            val endpoint = outEndpoint
            if (!open || connection == null || endpoint == null) {
                throw IllegalStateException("USB link is not open")
            }
            writeAll(connection, endpoint, bytes)
        }
    }

    override suspend fun close() = withContext(Dispatchers.IO) {
        if (!open) return@withContext
        closing = true
        open = false
        detachReceiver?.unregister()
        detachReceiver = null
        readJob?.cancel()
        readJob = null
        writeMutex.withLock {
            val c = connection
            val comm = commInterface
            val data = dataInterface
            connection = null
            runCatching { data?.let { c?.releaseInterface(it) } }
            runCatching { comm?.let { c?.releaseInterface(it) } }
            runCatching { c?.close() }
            commInterface = null
            dataInterface = null
            inEndpoint = null
            outEndpoint = null
        }
    }

}
