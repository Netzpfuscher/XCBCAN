package org.netzpfuscher.xcb_can.core

import kotlin.math.abs
import kotlin.math.roundToInt

data class TimingLimits(
    val brpMin: Int = 1,
    val brpMax: Int = 512,
    val seg1Min: Int = 1,
    val seg1Max: Int = 256,
    val seg2Min: Int = 1,
    val seg2Max: Int = 128,
    val sjwMax: Int = 128,
)

data class BitTiming(
    val brp: Int,
    val seg1: Int,
    val seg2: Int,
    val sjw: Int,
    val totalTq: Int,
    val actualBaud: Int,
    val actualSamplePct: Double,
) {
    fun slcanCommand(prefix: String): String = "$prefix$brp,$seg1,$seg2,$sjw"
}

/**
 * Finds the same timing the ElmüSoft CANable manual recommends: the smallest
 * BRP that reaches the requested bitrate, then the sample point closest to
 * the requested percentage. Mirrors lib/bitTiming.js in the desktop app.
 */
fun calculateBitTiming(
    clockHz: Long,
    targetBitrate: Int,
    targetSamplePct: Double,
    limits: TimingLimits,
): BitTiming? {
    val brpMin = limits.brpMin.coerceAtLeast(1)
    val brpMax = limits.brpMax.coerceAtLeast(brpMin)
    val seg1Min = limits.seg1Min.coerceAtLeast(1)
    val seg1Max = limits.seg1Max.coerceAtLeast(seg1Min)
    val seg2Min = limits.seg2Min.coerceAtLeast(1)
    val seg2Max = limits.seg2Max.coerceAtLeast(seg2Min)
    val sjwMax = limits.sjwMax.coerceAtLeast(1)

    var bestScore = Double.MAX_VALUE
    var best: BitTiming? = null

    for (brp in brpMin..brpMax) {
        val exactTq = clockHz.toDouble() / (brp.toDouble() * targetBitrate.toDouble())
        val totalTq = exactTq.roundToInt()
        if (totalTq < 1 + seg1Min + seg2Min || totalTq > 1 + seg1Max + seg2Max) continue

        val actualBaud = clockHz.toDouble() / (brp.toDouble() * totalTq)
        val baudErr = abs(actualBaud - targetBitrate) / targetBitrate
        if (baudErr > 0.015) continue

        val idealBeforeSample = (totalTq * targetSamplePct / 100.0).roundToInt()
        var seg1 = (idealBeforeSample - 1).coerceIn(seg1Min, seg1Max)
        var seg2 = totalTq - 1 - seg1
        if (seg2 < seg2Min) {
            seg2 = seg2Min
            seg1 = totalTq - 1 - seg2
        } else if (seg2 > seg2Max) {
            seg2 = seg2Max
            seg1 = totalTq - 1 - seg2
        }
        if (seg1 < seg1Min || seg1 > seg1Max || seg2 < seg2Min || seg2 > seg2Max) continue

        val actualSample = 100.0 * (1 + seg1) / totalTq
        val sampleErr = abs(actualSample - targetSamplePct)
        val sjw = maxOf(1, minOf(seg1, seg2, sjwMax))
        val score = baudErr * 10000.0 + sampleErr * 10.0 + brp * 0.001

        if (score < bestScore) {
            bestScore = score
            best = BitTiming(
                brp = brp,
                seg1 = seg1,
                seg2 = seg2,
                sjw = sjw,
                totalTq = totalTq,
                actualBaud = actualBaud.roundToInt(),
                actualSamplePct = (actualSample * 10.0).roundToInt() / 10.0,
            )
        }
        if (baudErr == 0.0 && sampleErr < 0.2) break
    }
    return best
}
