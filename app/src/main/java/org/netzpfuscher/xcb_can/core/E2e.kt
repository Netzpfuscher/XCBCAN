package org.netzpfuscher.xcb_can.core

enum class CounterNibble { HIGH, LOW }

data class E2eCounter(
    val byteIndex: Int,
    val nibble: CounterNibble,
    val unique: Int,
    val matchRatio: Double,
)

data class E2eResult(
    val detected: Boolean,
    val algorithm: String,
    val crcByte: Int?,
    val counters: List<E2eCounter>,
    val note: String,
    val validCount: Int,
    val totalCount: Int,
)

object E2eAnalyzer {
    private data class Algorithm(val name: String, val poly: Int, val init: Int, val xorBase: Int)

    private val algorithms = listOf(
        Algorithm("CRC-8 SAE-J1850", 0x1D, 0xFF, 0xFF),
        Algorithm("CRC-8 AUTOSAR 2F", 0x2F, 0xFF, 0xFF),
        Algorithm("CRC-8 ATM 07", 0x07, 0x00, 0x00),
    )

    fun analyze(frames: List<CanFrame>): E2eResult? {
        if (frames.size < 3) return null
        val dlc = frames.maxOfOrNull { it.data.size } ?: 0
        if (dlc < 2) return null

        val varyBytes = (0 until dlc).filter { byteIndex ->
            val first = frames.firstOrNull { it.data.size > byteIndex }?.data?.get(byteIndex) ?: return@filter false
            frames.any { it.data.size > byteIndex && it.data[byteIndex] != first }
        }
        if (varyBytes.size < 2) return null

        val counters = detectCounterNibbles(frames, dlc)
        val counterBytes = counters.map { it.byteIndex }.toSet()
        val crcPositions = listOf(0, dlc - 1, 1).distinct().filter { it in varyBytes }

        for (pos in crcPositions) {
            for (algo in algorithms) {
                val diffs = mutableSetOf<Int>()
                for (frame in frames) {
                    if (frame.data.size <= pos) continue
                    val payload = ByteArray(frame.data.size - 1)
                    var k = 0
                    for (i in frame.data.indices) {
                        if (i != pos) payload[k++] = frame.data[i]
                    }
                    val c = crc8(payload, algo.poly, algo.init, algo.xorBase)
                    diffs.add(c xor (frame.data[pos].toInt() and 0xFF))
                    if (diffs.size > 1) break
                }
                if (diffs.size == 1) {
                    val crcValues = frames.mapNotNull { frame ->
                        if (frame.data.size > pos) frame.data[pos].toInt() and 0xFF else null
                    }.toSet()
                    if (crcValues.size < 3) continue
                    val nonCounterVary = varyBytes.filter { it != pos && it !in counterBytes }
                    return E2eResult(
                        detected = true,
                        algorithm = algo.name,
                        crcByte = pos,
                        counters = counters,
                        note = if (nonCounterVary.isEmpty()) "Payload constant aside from E2E" else "Dynamic payload + E2E verified",
                        validCount = frames.size,
                        totalCount = frames.size,
                    )
                }
            }
        }

        if (counters.isNotEmpty()) {
            val guessCrc = if (counters.first().byteIndex == 1 && 0 in varyBytes) 0 else null
            return E2eResult(
                detected = false,
                algorithm = if (guessCrc != null) "Unknown CRC-8 (byte 0 varies with counter)" else "Counter only",
                crcByte = guessCrc,
                counters = counters,
                note = "CRC polynomial not identified by the built-in candidates",
                validCount = 0,
                totalCount = frames.size,
            )
        }
        return null
    }

    fun detectCounterNibbles(frames: List<CanFrame>, dlc: Int): List<E2eCounter> {
        if (frames.size < 4) return emptyList()
        val candidates = mutableListOf<E2eCounter>()
        for (byteIndex in 0 until dlc) {
            for (nibble in listOf(CounterNibble.HIGH, CounterNibble.LOW)) {
                var transitions = 0
                var plusOne = 0
                val seen = mutableSetOf<Int>()
                for (i in frames.indices) {
                    val d = frames[i].data
                    if (d.size <= byteIndex) continue
                    val value = nibbleValue(d[byteIndex], nibble)
                    seen.add(value)
                    if (i > 0 && frames[i - 1].data.size > byteIndex) {
                        val previous = nibbleValue(frames[i - 1].data[byteIndex], nibble)
                        if (value != previous) {
                            transitions++
                            if (((previous + 1) and 0x0F) == value) plusOne++
                        }
                    }
                }
                if (transitions >= 3 && seen.size >= 4 && plusOne.toDouble() / transitions >= 0.8) {
                    candidates.add(
                        E2eCounter(
                            byteIndex = byteIndex,
                            nibble = nibble,
                            unique = seen.size,
                            matchRatio = plusOne.toDouble() / transitions,
                        )
                    )
                }
            }
        }
        return candidates
    }

    private fun nibbleValue(byte: Byte, nibble: CounterNibble): Int = when (nibble) {
        CounterNibble.HIGH -> (byte.toInt() ushr 4) and 0x0F
        CounterNibble.LOW -> byte.toInt() and 0x0F
    }

    fun crc8(data: ByteArray, poly: Int, init: Int, xorOut: Int): Int {
        var crc = init and 0xFF
        for (byte in data) {
            crc = crc xor (byte.toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 0x80) != 0) ((crc shl 1) xor poly) and 0xFF else (crc shl 1) and 0xFF
            }
        }
        return (crc xor xorOut) and 0xFF
    }
}
