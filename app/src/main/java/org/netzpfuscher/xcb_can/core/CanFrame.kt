package org.netzpfuscher.xcb_can.core

import java.util.Locale

/**
 * A single CAN or CAN-FD frame.
 *
 * [timestampSec] is relative to the start of the source (live stream start or
 * trace start). [epochSec] is only populated when the source knows an absolute
 * time; recording uses it to keep timestamps meaningful.
 */
data class CanFrame(
    val timestampSec: Double,
    val canId: Int,
    val extended: Boolean = canId > 0x7FF,
    val remote: Boolean = false,
    val fd: Boolean = false,
    val brs: Boolean = false,
    val esi: Boolean = false,
    val dlc: Int = data.size,
    val data: ByteArray = ByteArray(0),
    val epochSec: Double? = null,
) {
    val dataHex: String
        get() = data.toHex()

    fun withTimestamp(timestampSec: Double, epochSec: Double? = this.epochSec) = copy(
        timestampSec = timestampSec,
        epochSec = epochSec,
    )
}

fun ByteArray.toHex(): String = joinToString("") { "%02X".format(Locale.US, it.toInt() and 0xFF) }

fun String.hexToBytesOrNull(): ByteArray? {
    val clean = filterNot { it == ' ' || it == ':' || it == '-' || it == '_' || it == '\t' }.uppercase(Locale.US)
    if (clean.isEmpty()) return ByteArray(0)
    if (clean.length % 2 != 0 || clean.any { it !in '0'..'9' && it !in 'A'..'F' }) return null
    return ByteArray(clean.length / 2) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}

fun String.parseCanIdOrNull(): Int? {
    val text = trim()
    if (text.isEmpty()) return null
    return try {
        if (text.startsWith("0x", ignoreCase = true)) {
            text.substring(2).toLong(16).toInt()
        } else {
            // CAN IDs are conventionally hexadecimal in this application.
            text.toLong(16).toInt()
        }
    } catch (_: NumberFormatException) {
        null
    }
}

object CanLimits {
    val FD_DLC_TO_LEN = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 12, 16, 20, 24, 32, 48, 64)

    fun dlcToLen(dlc: Int): Int {
        if (dlc <= 8) return dlc.coerceIn(0, 8)
        return FD_DLC_TO_LEN.getOrElse(dlc) { 64 }
    }

    fun lenToDlc(len: Int): Int = when {
        len <= 8 -> len.coerceIn(0, 8)
        len <= 12 -> 9
        len <= 16 -> 10
        len <= 20 -> 11
        len <= 24 -> 12
        len <= 32 -> 13
        len <= 48 -> 14
        else -> 15
    }
}
