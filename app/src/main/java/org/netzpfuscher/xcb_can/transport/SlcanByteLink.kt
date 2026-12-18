package org.netzpfuscher.xcb_can.transport

import kotlinx.coroutines.flow.SharedFlow

/** Raw byte transport used by [SlcanSession]. Android owns the USB details. */
interface SlcanByteLink {
    val incoming: SharedFlow<ByteArray>
    val failures: SharedFlow<String>

    suspend fun open()

    suspend fun write(bytes: ByteArray)

    suspend fun close()
}
