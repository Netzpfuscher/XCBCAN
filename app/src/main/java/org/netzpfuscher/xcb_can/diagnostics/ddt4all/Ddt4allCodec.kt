package org.netzpfuscher.xcb_can.diagnostics.ddt4all

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import kotlin.math.ceil

object Ddt4allCodec {
    fun decodeValue(
        dataDef: Ddt4allDataDef?,
        dataItem: Ddt4allDataItem?,
        responseHex: String,
        ecuEndian: String,
    ): Ddt4allDecodedValue? {
        if (dataDef == null || dataItem == null) return null
        val bits = dataDef.bitsCount.coerceAtLeast(0)
        val bytesCount = dataDef.bytesCount.coerceAtLeast(0)
        val startByte = dataItem.firstByte
        val startBit = dataItem.bitOffset.coerceAtLeast(0)
        val dataByteLength = ceil(bits / 8.0).toInt()
        val requiredBytes = ceil((bits + startBit) / 8.0).toInt()

        val response = cleanHex(responseHex)
        if (response.isEmpty() || response.length % 2 != 0) return null
        val responseBytes = response.chunked(2).map { it.toInt(16) }
        val sb = startByte - 1
        if (sb < 0 || sb + requiredBytes > responseBytes.size) return null

        val rawHex = if (isLittleEndian(ecuEndian, dataItem, dataDef)) {
            val chunk = response.substring(sb * 2, (sb + requiredBytes) * 2)
            if (chunk.isEmpty()) return null
            val raw = BigInteger(chunk, 16)
            val mask = BigInteger.ONE.shiftLeft(bits).subtract(BigInteger.ONE)
            val value = raw.shiftRight(startBit).and(mask)
            reverseBytePairs(value.toString(16).padStart(dataByteLength * 2, '0'))
        } else {
            val bitsText = buildString {
                for (b in responseBytes.subList(sb, sb + requiredBytes)) {
                    append(b.toString(2).padStart(8, '0'))
                }
            }
            val slice = if (startBit + bits <= bitsText.length) {
                bitsText.substring(startBit, startBit + bits)
            } else {
                ""
            }
            if (slice.isEmpty()) return null
            BigInteger(slice, 2).toString(16)
        }.padStart(dataByteLength * 2, '0')

        if (dataDef.ascii) {
            val bytes = hexToBytesOrNull(rawHex) ?: return null
            return Ddt4allDecodedValue(
                display = String(bytes, Charsets.UTF_8).replace("\uFFFD", ""),
                rawHex = rawHex,
                unit = dataDef.unit,
                matchedList = null,
            )
        }

        if (!dataDef.scaled) {
            var value = BigInteger(rawHex.ifEmpty { "0" }, 16)
            if (dataDef.signed) {
                value = signedNumber(value, bytesCount)
            }
            val key = value.toString()
            val mapped = dataDef.lists.entries.firstOrNull { it.key.toString() == key }?.value
            if (mapped != null) {
                return Ddt4allDecodedValue(mapped, rawHex, dataDef.unit, mapped)
            }
            return Ddt4allDecodedValue(rawHex, rawHex, dataDef.unit, null)
        }

        var value = BigInteger(rawHex.ifEmpty { "0" }, 16).toDouble()
        if (dataDef.signed) {
            value = signedNumber(value, bytesCount)
        }
        val divideBy = dataDef.divideBy
        if (divideBy == 0.0) return null
        val result = (value * dataDef.step + dataDef.offset) / divideBy
        if (!result.isFinite()) return null
        val format = dataDef.format
        val display = if (format.contains('.')) {
            val decimals = format.substringAfter('.').length
            formatPythonFixed(result, decimals)
        } else if (result == kotlin.math.floor(result)) {
            BigDecimal(result).toBigInteger().toString()
        } else {
            formatJsNumber(result)
        }
        return Ddt4allDecodedValue(display, rawHex, dataDef.unit, null)
    }

    fun encodeValue(
        dataDef: Ddt4allDataDef?,
        dataItem: Ddt4allDataItem?,
        inputValue: String,
        bytesList: MutableList<Int>,
        ecuEndian: String,
    ): MutableList<Int> {
        if (dataDef == null || dataItem == null) error("Missing data definition for write parameter")
        val bits = dataDef.bitsCount.coerceAtLeast(0)
        val bytesCount = dataDef.bytesCount.coerceAtLeast(0)
        val startByte = dataItem.firstByte - 1
        val startBit = dataItem.bitOffset.coerceAtLeast(0)
        val little = isLittleEndian(ecuEndian, dataItem, dataDef)

        var value: String = inputValue
        if (dataDef.ascii) {
            var text = value
            if (bytesCount > text.length) text = text.padEnd(bytesCount, ' ')
            if (bytesCount < text.length) text = text.take(bytesCount)
            val asciiHex = buildString {
                for (i in 0 until bytesCount) {
                    append(((text.getOrNull(i)?.code ?: 0) and 0xFF).toString(16).uppercase().padStart(2, '0'))
                }
            }
            value = asciiHex
        }

        val numeric = if (dataDef.scaled) {
            val number = value.toDoubleOrNull() ?: error("Invalid scaled value \"$value\"")
            if (!number.isFinite()) error("Invalid scaled value \"$value\"")
            if (dataDef.step == 0.0) error("Data definition has step=0")
            val raw = (number * dataDef.divideBy - dataDef.offset) / dataDef.step
            BigDecimal(raw).toBigInteger()
        } else {
            val text = value.removePrefix("0x").removePrefix("0X")
            if (!text.matches(Regex("[0-9a-fA-F]+"))) error("Invalid hex value \"$value\"")
            BigInteger(text, 16)
        }

        if (numeric.signum() < 0) error("Negative values are not supported for this data item")
        if (numeric.bitLength() > bits) error("Value $numeric does not fit in $bits bit(s)")
        val valueBits = numeric.toString(2).padStart(bits, '0')

        val requiredBytes = ceil((bits + startBit) / 8.0).toInt()
        ensureBytes(bytesList, startByte, requiredBytes)

        val requestBits = MutableList(requiredBytes * 8) { 0 }
        for (i in 0 until requiredBytes) {
            val b = bytesList[startByte + i]
            for (bit in 0 until 8) {
                requestBits[i * 8 + bit] = (b ushr (7 - bit)) and 1
            }
        }
        fun assign(index: Int, bit: Char) {
            if (index < 0 || index >= requestBits.size) error("Bit field exceeds request length")
            requestBits[index] = if (bit == '1') 1 else 0
        }

        if (little) {
            var remaining = bits
            var count = 0
            var lastBit = 8 - startBit
            var firstBit = lastBit - bits
            if (firstBit < 0) firstBit = 0
            for (i in firstBit until lastBit) assign(i, valueBits[count++])
            remaining -= count
            var currentByte = 1
            while (remaining >= 8) {
                for (i in 0 until 8) assign(currentByte * 8 + i, valueBits[count++])
                remaining -= 8
                currentByte++
            }
            if (remaining > 0) {
                lastBit = 8
                firstBit = lastBit - remaining
                for (i in firstBit until lastBit) assign(currentByte * 8 + i, valueBits[count++])
            }
        } else {
            for (i in 0 until bits) assign(i + startBit, valueBits[i])
        }

        for (i in 0 until requiredBytes) {
            var byte = 0
            for (bit in 0 until 8) byte = (byte shl 1) or requestBits[i * 8 + bit]
            bytesList[startByte + i] = byte
        }
        return bytesList
    }

    fun buildRequestPdu(
        request: Ddt4allRequest,
        inputValues: Map<String, String>,
        dataMap: Map<String, Ddt4allDataDef>,
        ecuEndian: String,
    ): ByteArray {
        if (request.sentBytes.isBlank()) error("Request has no sent bytes")
        val bytes = splitSentBytes(request.sentBytes).toMutableList()
        for ((name, item) in request.sendItems) {
            val input = inputValues[name] ?: continue
            val dataDef = findData(dataMap, name) ?: error("Missing data definition for write parameter \"$name\"")
            val listRaw = lookupListRaw(dataDef, input)
            val value = if (listRaw != null) listRaw.toString(16).uppercase() else input
            encodeValue(dataDef, item, value, bytes, ecuEndian)
        }
        return ByteArray(bytes.size) { bytes[it].toByte() }
    }

    fun decodeRequestResponse(
        request: Ddt4allRequest,
        responseHex: String,
        dataMap: Map<String, Ddt4allDataDef>,
        ecuEndian: String,
    ): Map<String, Ddt4allValueResult> {
        val result = linkedMapOf<String, Ddt4allValueResult>()
        for ((name, item) in request.receiveItems) {
            val dataDef = findData(dataMap, name)
            if (dataDef == null) {
                result[name] = Ddt4allValueResult(false, error = "Missing data definition for \"$name\"")
                continue
            }
            val decoded = decodeValue(dataDef, item, responseHex, ecuEndian)
            result[name] = if (decoded == null) {
                Ddt4allValueResult(false, unit = dataDef.unit, error = "Response too short or invalid")
            } else {
                Ddt4allValueResult(
                    valid = true,
                    display = decoded.display,
                    unit = decoded.unit,
                    rawHex = decoded.rawHex,
                    matchedList = decoded.matchedList,
                )
            }
        }
        return result
    }

    internal fun splitSentBytes(sentBytes: String): List<Int> {
        val text = cleanHex(sentBytes)
        if (text.isEmpty()) error("Request has no sent bytes")
        if (text.length % 2 != 0) error("Request sent bytes have an odd number of hex characters")
        return text.chunked(2).map { it.toInt(16) }
    }

    private fun isLittleEndian(ecuEndian: String, dataItem: Ddt4allDataItem, dataDef: Ddt4allDataDef): Boolean {
        var little = ecuEndian.equals("little", ignoreCase = true)
        val itemEndian = dataItem.endian.ifEmpty { dataDef.endian }
        if (itemEndian.equals("little", ignoreCase = true)) little = true
        if (itemEndian.equals("big", ignoreCase = true)) little = false
        return little
    }

    private fun signedNumber(value: Double, bytesCount: Int): Double = when (bytesCount) {
        1 -> if (value > 0x7f) value - 0x100 else value
        2 -> if (value > 0x7fff) value - 0x10000 else value
        else -> value
    }

    private fun signedNumber(value: BigInteger, bytesCount: Int): BigInteger = when (bytesCount) {
        1 -> if (value > BigInteger.valueOf(0x7f)) value - BigInteger.valueOf(0x100) else value
        2 -> if (value > BigInteger.valueOf(0x7fff)) value - BigInteger.valueOf(0x10000) else value
        else -> value
    }

    private fun reverseBytePairs(hex: String): String {
        val even = if (hex.length % 2 == 0) hex else "${hex}0"
        return even.chunked(2).reversed().joinToString("")
    }

    private fun formatPythonFixed(value: Double, decimals: Int): String =
        BigDecimal(value).setScale(decimals, RoundingMode.HALF_EVEN).toPlainString()

    private fun formatJsNumber(value: Double): String {
        val raw = value.toString()
        if (!raw.contains('e', ignoreCase = true)) return raw
        return BigDecimal(raw).stripTrailingZeros().toPlainString()
    }

    private fun ensureBytes(bytes: MutableList<Int>, startByte: Int, count: Int) {
        for (i in 0 until count) {
            val index = startByte + i
            if (index < 0 || index >= bytes.size) error("Request is too short to contain data at byte ${index + 1}")
        }
    }

    private fun lookupListRaw(dataDef: Ddt4allDataDef, value: String): Long? {
        dataDef.items[value]?.let { return it }
        for ((raw, label) in dataDef.lists) {
            if (label == value) return raw
        }
        return null
    }

    private fun findData(dataMap: Map<String, Ddt4allDataDef>, name: String): Ddt4allDataDef? {
        dataMap[name]?.let { return it }
        val lower = name.lowercase()
        return dataMap.entries.firstOrNull { it.key.lowercase() == lower }?.value
    }
}
