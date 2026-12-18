package org.netzpfuscher.xcb_can.transport.candlelight

import kotlinx.coroutines.flow.SharedFlow

/** Raw gs_usb USB transport used by CandlelightSession. Testable without Android. */
interface GsUsbLink {
    val incoming: SharedFlow<ByteArray>
    val failures: SharedFlow<String>
    val deviceSerial: String?
    val channel: Int

    suspend fun open()

    suspend fun controlIn(request: Int, value: Int, length: Int): ByteArray

    suspend fun controlOut(request: Int, value: Int, data: ByteArray)

    suspend fun readLastError(): Int?

    suspend fun write(bytes: ByteArray)

    suspend fun close()
}
