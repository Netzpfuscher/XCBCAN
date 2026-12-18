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
import org.netzpfuscher.xcb_can.transport.candlelight.GsUsbException
import org.netzpfuscher.xcb_can.transport.candlelight.GsUsbLink

/**
 * Android USB access to a CANable in Candlelight (gs_usb) firmware.
 *
 * The firmware exposes one vendor-specific interface with two bulk endpoints.
 * All protocol work lives in CandlelightSession; this class only claims the
 * interface, moves vendor control requests, and pumps the bulk endpoints.
 */
class GsUsbTransport(
    context: Context,
    val device: UsbDevice,
    private val scope: CoroutineScope,
) : GsUsbLink {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
    private val incomingFlow = MutableSharedFlow<ByteArray>(extraBufferCapacity = 128)
    override val incoming: SharedFlow<ByteArray> = incomingFlow
    private val failureFlow = MutableSharedFlow<String>(extraBufferCapacity = 8)
    override val failures: SharedFlow<String> = failureFlow

    private val controlMutex = Mutex()
    private val writeMutex = Mutex()
    private val openMutex = Mutex()

    @Volatile
    private var connection: UsbDeviceConnection? = null
    @Volatile
    private var usbInterface: UsbInterface? = null
    @Volatile
    private var inEndpoint: UsbEndpoint? = null
    @Volatile
    private var outEndpoint: UsbEndpoint? = null
    @Volatile
    private var readJob: Job? = null
    private var detachReceiver: UsbDetachReceiver? = null

    @Volatile
    var interfaceId: Int = 0
        private set

    @Volatile
    override var channel: Int = 0
        private set

    override val deviceSerial: String? = device.serialNumber

    @Volatile
    private var open = false
    @Volatile
    private var closing = false

    @Volatile
    var closingError: String? = null

    override suspend fun open() = openMutex.withLock {
        if (open) return@withLock
        closing = false
        closingError = null
        if (!manager.hasPermission(device)) {
            throw GsUsbException("USB permission has not been granted for ${device.productName ?: device.deviceName}")
        }
        val connection = manager.openDevice(device)
            ?: throw GsUsbException("Cannot open USB device (permission denied or device detached)")
        val interfaces = (0 until device.interfaceCount).map { device.getInterface(it) }
        val candidate = interfaces.firstOrNull { iface ->
            iface.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC &&
                iface.interfaceSubclass == UsbConstants.USB_CLASS_VENDOR_SPEC &&
                iface.interfaceProtocol == UsbConstants.USB_CLASS_VENDOR_SPEC &&
                iface.endpointCount == 2
        } ?: run {
            connection.close()
            throw GsUsbException("No Candlelight vendor interface with two endpoints found")
        }
        val endpoints = candidate.endpoints()
        val input = endpoints.firstOrNull {
            it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_IN
        }
        val output = endpoints.firstOrNull {
            it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_OUT
        }
        if (input == null || output == null) {
            connection.close()
            throw GsUsbException("Candlelight interface has no bulk IN/OUT endpoint")
        }
        try {
            if (!connection.claimInterface(candidate, true)) {
                throw GsUsbException("Cannot claim Candlelight USB interface")
            }
            this@GsUsbTransport.connection = connection
            usbInterface = candidate
            inEndpoint = input
            outEndpoint = output
            interfaceId = candidate.id
            // Candlelight interface numbering: interface 1 is the DFU
            // interface; interfaces 0, 2, 3 map to CAN channels 0, 1, 2.
            channel = if (candidate.id > 1) candidate.id - 1 else candidate.id
            open = true

            val receiver = UsbDetachReceiver(appContext, device) {
                if (open) {
                    closingError = "Candlelight adapter was unplugged"
                    failureFlow.tryEmit("Candlelight adapter was unplugged")
                    scope.launch { runCatching { close() } }
                }
            }
            receiver.register()
            detachReceiver = receiver

            readJob = scope.launch(Dispatchers.IO) { readLoop(connection, input) }
        } catch (e: Exception) {
            runCatching { connection.releaseInterface(candidate) }
            runCatching { connection.close() }
            open = false
            this@GsUsbTransport.connection = null
            usbInterface = null
            inEndpoint = null
            outEndpoint = null
            throw e
        }
    }

    private fun UsbInterface.endpoints(): List<UsbEndpoint> =
        (0 until endpointCount).mapNotNull { getEndpoint(it) }

    override suspend fun controlIn(request: Int, value: Int, length: Int): ByteArray = withContext(Dispatchers.IO) {
        controlMutex.withLock {
            val c = connection
            if (!open || c == null) throw GsUsbException("Candlelight USB device is not open")
            val buffer = ByteArray(length)
            val result = c.controlTransfer(
                UsbConstants.USB_DIR_IN or UsbConstants.USB_TYPE_VENDOR or 0x01,
                request,
                value,
                interfaceId,
                buffer,
                length,
                1500,
            )
            if (result < 0) throw GsUsbException("USB control read failed (request $request)")
            if (result < length) {
                throw GsUsbException("USB control read returned $result of $length bytes (request $request)")
            }
            buffer
        }
    }

    override suspend fun controlOut(request: Int, value: Int, data: ByteArray) = withContext(Dispatchers.IO) {
        controlMutex.withLock {
            val c = connection
            if (!open || c == null) throw GsUsbException("Candlelight USB device is not open")
            val result = c.controlTransfer(
                UsbConstants.USB_DIR_OUT or UsbConstants.USB_TYPE_VENDOR or 0x01,
                request,
                value,
                interfaceId,
                if (data.isEmpty()) null else data,
                data.size,
                1500,
            )
            if (result < 0) throw GsUsbException("USB control write failed (request $request)")
        }
    }

    /**
     * Feedback is a separate vendor IN request because the firmware cannot
     * stall the setup stage after the data stage has completed.
     */
    override suspend fun readLastError(): Int? = withContext(Dispatchers.IO) {
        controlMutex.withLock {
            val c = connection
            if (!open || c == null) return@withLock null
            val buffer = ByteArray(1)
            val result = c.controlTransfer(
                UsbConstants.USB_DIR_IN or UsbConstants.USB_TYPE_VENDOR or 0x01,
                22, // ELM_ReqGetLastError
                channel,
                interfaceId,
                buffer,
                1,
                1500,
            )
            if (result < 1) null else buffer[0].toInt() and 0xFF
        }
    }

    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            val c = connection
            val endpoint = outEndpoint
            if (!open || c == null || endpoint == null) {
                throw GsUsbException("Candlelight USB device is not open")
            }
            var offset = 0
            while (offset < bytes.size) {
                val remaining = bytes.size - offset
                val chunk = if (remaining > 4096) 4096 else remaining
                val slice = if (chunk == bytes.size) bytes else bytes.copyOfRange(offset, offset + chunk)
                val written = c.bulkTransfer(endpoint, slice, chunk, 1500)
                if (written < 0) throw GsUsbException("Candlelight bulk write failed")
                if (written == 0) throw GsUsbException("Candlelight bulk write returned zero")
                offset += written
            }
        }
    }

    private fun readLoop(connection: UsbDeviceConnection, input: UsbEndpoint) {
        val buffer = ByteArray(4096)
        try {
            while (open) {
                val n = connection.bulkTransfer(input, buffer, buffer.size, 250)
                if (n > 0) incomingFlow.tryEmit(buffer.copyOf(n))
            }
        } catch (e: Exception) {
            if (!closing) {
                closingError = "Candlelight USB read failed: ${e.message ?: e.javaClass.simpleName}"
                failureFlow.tryEmit(closingError ?: "Candlelight USB read failed")
            }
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
            val iface = usbInterface
            connection = null
            runCatching { iface?.let { c?.releaseInterface(it) } }
            runCatching { c?.close() }
            usbInterface = null
            inEndpoint = null
            outEndpoint = null
        }
    }
}
