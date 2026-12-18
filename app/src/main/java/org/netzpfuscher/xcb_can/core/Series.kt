package org.netzpfuscher.xcb_can.core

data class SeriesPoint(val t: Double, val v: Double)

data class SignalSeries(
    val ref: SignalRef,
    val points: List<SeriesPoint>,
)

class SeriesBuilder {
    companion object {
        fun fromTrace(
            frames: List<CanFrame>,
            dbc: DbcDatabase,
            refs: List<SignalRef>,
            maxPointsPerSignal: Int = 2400,
            livePointIntervalSec: Double = 0.05,
        ): Map<SignalRef, SignalSeries> {
            if (refs.isEmpty()) return emptyMap()
            val byMessage = refs.groupBy { MessageKey(it.canId, it.extended) }
            val raw = linkedMapOf<SignalRef, MutableList<SeriesPoint>>()
            refs.forEach { raw[it] = mutableListOf() }
            val lastAt = mutableMapOf<SignalRef, Double>()
            for (frame in frames) {
                val group = byMessage[MessageKey(frame.canId, frame.extended)] ?: continue
                for (ref in group) {
                    val signal = dbc.signal(ref) ?: continue
                    val decoded = dbc.decode(frame, signal) ?: continue
                    val list = raw[ref] ?: continue
                    if (livePointIntervalSec > 0) {
                        val previous = lastAt[ref]
                        if (previous != null && frame.timestampSec - previous < livePointIntervalSec) continue
                        lastAt[ref] = frame.timestampSec
                    }
                    list.add(SeriesPoint(frame.timestampSec, decoded.physical))
                }
            }
            return raw.mapValues { (ref, points) ->
                SignalSeries(ref, downsample(points, maxPointsPerSignal))
            }
        }

        /** Build a 20 Hz series from a frame buffer, used when a live signal is added. */
        fun fromLiveFrames(
            frames: List<CanFrame>,
            dbc: DbcDatabase,
            refs: List<SignalRef>,
            intervalSec: Double = 0.05,
        ): Map<SignalRef, SignalSeries> {
            if (refs.isEmpty()) return emptyMap()
            val byMessage = refs.groupBy { MessageKey(it.canId, it.extended) }
            val raw = linkedMapOf<SignalRef, MutableList<SeriesPoint>>()
            refs.forEach { raw[it] = mutableListOf() }
            val lastAt = mutableMapOf<SignalRef, Double>()
            for (frame in frames) {
                val group = byMessage[MessageKey(frame.canId, frame.extended)] ?: continue
                for (ref in group) {
                    val signal = dbc.signal(ref) ?: continue
                    val decoded = dbc.decode(frame, signal) ?: continue
                    val previous = lastAt[ref]
                    if (previous != null && frame.timestampSec - previous < intervalSec) continue
                    lastAt[ref] = frame.timestampSec
                    raw[ref]?.add(SeriesPoint(frame.timestampSec, decoded.physical))
                }
            }
            return raw.mapValues { SignalSeries(it.key, it.value.toList()) }
        }

        fun downsample(points: List<SeriesPoint>, maxPoints: Int): List<SeriesPoint> {
            if (points.size <= maxPoints || maxPoints < 4) return points
            val bucketCount = (maxPoints - 2).coerceAtLeast(1)
            val bucketSize = (points.size + bucketCount - 1) / bucketCount
            val out = ArrayList<SeriesPoint>(maxPoints)
            out.add(points.first())
            var start = 0
            while (start < points.size) {
                val end = minOf(start + bucketSize, points.size)
                var minIdx = start
                var maxIdx = start
                for (i in start until end) {
                    if (points[i].v < points[minIdx].v) minIdx = i
                    if (points[i].v > points[maxIdx].v) maxIdx = i
                }
                if (minIdx == maxIdx) {
                    out.add(points[minIdx])
                } else if (minIdx < maxIdx) {
                    out.add(points[minIdx])
                    out.add(points[maxIdx])
                } else {
                    out.add(points[maxIdx])
                    out.add(points[minIdx])
                }
                start = end
            }
            if (out.last() != points.last()) out.add(points.last())
            return if (out.size > maxPoints) {
                // Keep the envelope but cap the list. A regular stride is
                // acceptable here because min/max pairs are already present.
                val stride = (out.size.toDouble() / maxPoints).coerceAtLeast(1.0)
                val capped = ArrayList<SeriesPoint>(maxPoints)
                var i = 0
                while (i < out.size && capped.size < maxPoints) {
                    capped.add(out[(i * stride).toInt().coerceAtMost(out.lastIndex)])
                    i++
                }
                capped
            } else {
                out
            }
        }
    }
}
