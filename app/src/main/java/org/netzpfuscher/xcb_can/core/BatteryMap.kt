package org.netzpfuscher.xcb_can.core

import kotlin.math.abs

enum class BatterySource(val label: String) {
    DBC_PATTERN("DBC signal pattern"),
    XCB_PRESET("XCB 96-cell preset"),
    SEQUENTIAL("Sequential frames"),
}

data class BatteryConfig(
    val source: BatterySource = BatterySource.XCB_PRESET,
    val cellCount: Int = 96,
    val dbcPattern: String = "Cell_",
    val packCurrentSignal: String = "HV_Current_Cand",
    val minCurrentA: Double = 10.0,
    val minDeltaA: Double = 2.0,
    val sequentialStartId: Int = 0x5F7,
    val sequentialPerFrame: Int = 5,
    val sequentialBits: Int = 12,
    val sequentialScale: Double = 0.001,
    val sequentialOffset: Double = 2.0,
)

data class CellPoint(val t: Double, val v: Double)

data class BatteryCell(
    val idx: Int,
    val label: String,
    val canId: Int,
    val points: List<CellPoint>,
)

data class BatteryCellValue(
    val idx: Int,
    val label: String,
    val canId: Int,
    val voltage: Double,
    val resistanceMilliOhm: Double?,
    val intervals: Int,
)

data class BatterySnapshot(
    val cells: List<BatteryCellValue>,
    val minV: Double,
    val maxV: Double,
    val meanV: Double,
    val sumV: Double,
    val sourceLabel: String,
) {
    val deltaMilliV: Double get() = (maxV - minV) * 1000.0
}

data class CellResistance(
    val idx: Int,
    val milliOhm: Double,
    val intervals: Int,
)

data class ResistanceResult(
    val averageMilliOhm: Double,
    val usedCells: Int,
    val intervalCount: Int,
    val minMilliOhm: Double,
    val maxMilliOhm: Double,
    val perCell: Map<Int, CellResistance>,
    val minCurrentA: Double,
    val minDeltaA: Double,
)

class BatteryAnalysisException(message: String) : Exception(message)

object BatteryMap {
    private val XCB_CELL_FRAMES = intArrayOf(
        0x5F7, 0x5F4, 0x5F2, 0x5F1, 0x5F0,
        0x5ED, 0x5EA, 0x5D9, 0x5D7, 0x5D6,
        0x5CC, 0x5CB, 0x5C9, 0x5B7, 0x5B5,
        0x5B4, 0x5AC, 0x5AD, 0x5A1, 0x5E0,
    )

    fun buildCellSeries(frames: List<CanFrame>, dbc: DbcDatabase?, cfg: BatteryConfig): List<BatteryCell> {
        val target = cfg.cellCount.coerceIn(1, 256)
        return when (cfg.source) {
            BatterySource.DBC_PATTERN -> buildDbcCells(frames, dbc, cfg, target)
            BatterySource.XCB_PRESET -> buildPresetCells(frames, target)
            BatterySource.SEQUENTIAL -> buildSequentialCells(frames, cfg, target)
        }
    }

    private fun frameKey(canId: Int, extended: Boolean): Long =
        (canId.toLong() shl 1) or (if (extended) 1L else 0L)

    private fun relevantFrames(frames: List<CanFrame>, keys: Set<Long>): Map<Long, List<CanFrame>> {
        if (frames.isEmpty() || keys.isEmpty()) return emptyMap()
        val grouped = HashMap<Long, MutableList<CanFrame>>(keys.size * 2)
        for (frame in frames) {
            val key = frameKey(frame.canId, frame.extended)
            if (key in keys) grouped.getOrPut(key) { mutableListOf() }.add(frame)
        }
        return grouped
    }

    private fun buildDbcCells(
        frames: List<CanFrame>,
        dbc: DbcDatabase?,
        cfg: BatteryConfig,
        target: Int,
    ): List<BatteryCell> {
        if (dbc == null) return emptyList()
        val pattern = try {
            Regex(cfg.dbcPattern, RegexOption.IGNORE_CASE)
        } catch (_: Exception) {
            null
        }
        val matches = mutableListOf<Pair<SignalRef, DbcSignal>>()
        for (message in dbc.messages.values) {
            for (signal in message.signals) {
                val hit = if (pattern != null) {
                    pattern.containsMatchIn(signal.name)
                } else {
                    signal.name.contains(cfg.dbcPattern, ignoreCase = true)
                }
                if (hit) matches.add(SignalRef(message.canId, signal.name, message.extended) to signal)
            }
        }
        matches.sortWith(compareBy<Pair<SignalRef, DbcSignal>>(
            { Regex("(\\d+)").find(it.second.name)?.groupValues?.get(1)?.toIntOrNull() ?: 9999 },
            { it.second.name.lowercase() },
        ))

        val selected = matches.take(target)
        val grouped = relevantFrames(frames, selected.map { frameKey(it.first.canId, it.first.extended) }.toSet())
        val cells = mutableListOf<BatteryCell>()
        for ((ref, signal) in selected) {
            val points = mutableListOf<CellPoint>()
            for (frame in grouped[frameKey(ref.canId, ref.extended)].orEmpty()) {
                val decoded = dbc.decode(frame, signal) ?: continue
                points.add(CellPoint(frame.timestampSec, decoded.physical))
            }
            if (points.isNotEmpty()) {
                cells.add(BatteryCell(cells.size + 1, signal.name, ref.canId, points))
            }
        }
        return cells
    }

    private fun buildPresetCells(frames: List<CanFrame>, target: Int): List<BatteryCell> {
        val cells = mutableListOf<BatteryCell>()
        val wanted = XCB_CELL_FRAMES.take((target + 4) / 5).map { frameKey(it, false) }.toSet()
        val grouped = relevantFrames(frames, wanted)
        for (canId in XCB_CELL_FRAMES) {
            if (cells.size >= target) break
            val count = if (canId == 0x5E0) 1 else 5
            val perCell = Array(count) { mutableListOf<CellPoint>() }
            for (frame in grouped[frameKey(canId, false)].orEmpty()) {
                val hex = frame.dataHex
                for (i in 0 until count) {
                    if (cells.size + i >= target) break
                    val sub = hex.substring((i * 3).coerceAtMost(hex.length), (i * 3 + 3).coerceAtMost(hex.length))
                    if (sub.length != 3) continue
                    val voltage = sub.toIntOrNull(16)?.times(0.001)?.plus(2.0) ?: continue
                    perCell[i].add(CellPoint(frame.timestampSec, voltage))
                }
            }
            for (i in 0 until count) {
                if (cells.size >= target) break
                if (perCell[i].isNotEmpty()) {
                    cells.add(BatteryCell(cells.size + 1, "Cell ${cells.size + 1}", canId, perCell[i]))
                }
            }
        }
        return cells
    }

    private fun buildSequentialCells(frames: List<CanFrame>, cfg: BatteryConfig, target: Int): List<BatteryCell> {
        val cells = mutableListOf<BatteryCell>()
        val perFrame = cfg.sequentialPerFrame.coerceIn(1, 32)
        val bits = cfg.sequentialBits.coerceIn(1, 64)
        val frameCount = (target + perFrame - 1) / perFrame
        val wanted = (0 until frameCount).map { frameKey(cfg.sequentialStartId + it, false) }.toSet()
        val grouped = relevantFrames(frames, wanted)
        for (frameOffset in 0 until frameCount) {
            if (cells.size >= target) break
            val canId = cfg.sequentialStartId + frameOffset
            val perCell = Array(perFrame) { mutableListOf<CellPoint>() }
            for (frame in grouped[frameKey(canId, false)].orEmpty()) {
                for (c in 0 until perFrame) {
                    val cellIndex = frameOffset * perFrame + c
                    if (cellIndex >= target) break
                    val bitOffset = c * bits
                    val byteIndex = bitOffset / 8
                    if (byteIndex >= frame.data.size) break
                    val bitInByte = 7 - (bitOffset % 8)
                    val startBit = byteIndex * 8 + bitInByte
                    val sig = DbcSignal(
                        name = "cell",
                        startBit = startBit,
                        length = bits,
                        littleEndian = false,
                        signed = false,
                        scale = cfg.sequentialScale,
                        offset = cfg.sequentialOffset,
                        minimum = 0.0,
                        maximum = 0.0,
                        unit = "V",
                        receivers = "MMI",
                    )
                    val raw = extractRaw(frame.data, sig) ?: continue
                    perCell[c].add(CellPoint(frame.timestampSec, raw * cfg.sequentialScale + cfg.sequentialOffset))
                }
            }
            for (c in 0 until perFrame) {
                if (cells.size >= target) break
                if (perCell[c].isNotEmpty()) {
                    cells.add(BatteryCell(cells.size + 1, "Cell ${cells.size + 1}", canId, perCell[c]))
                }
            }
        }
        return cells
    }

    fun snapshot(cells: List<BatteryCell>, atTimeSec: Double?, resistance: Map<Int, CellResistance> = emptyMap()): BatterySnapshot {
        val values = cells.mapNotNull { cell ->
            val point = latestPoint(cell.points, atTimeSec) ?: return@mapNotNull null
            val r = resistance[cell.idx]
            BatteryCellValue(
                idx = cell.idx,
                label = cell.label,
                canId = cell.canId,
                voltage = point.v,
                resistanceMilliOhm = r?.milliOhm,
                intervals = r?.intervals ?: 0,
            )
        }
        if (values.isEmpty()) return BatterySnapshot(emptyList(), 0.0, 0.0, 0.0, 0.0, "")
        val voltages = values.map { it.voltage }
        return BatterySnapshot(
            cells = values,
            minV = voltages.min(),
            maxV = voltages.max(),
            meanV = voltages.sum() / voltages.size,
            sumV = voltages.sum(),
            sourceLabel = "",
        )
    }

    private fun latestPoint(points: List<CellPoint>, atTimeSec: Double?): CellPoint? {
        if (points.isEmpty()) return null
        if (atTimeSec == null) return points.last()
        var low = 0
        var high = points.size - 1
        var found: CellPoint? = null
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (points[mid].t <= atTimeSec) {
                found = points[mid]
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return found
    }

    fun calculateResistance(
        cells: List<BatteryCell>,
        frames: List<CanFrame>,
        dbc: DbcDatabase?,
        cfg: BatteryConfig,
    ): ResistanceResult {
        if (dbc == null) throw BatteryAnalysisException("A DBC file is required to find the pack-current signal")
        val ref = dbc.findSignal(cfg.packCurrentSignal)
            ?: throw BatteryAnalysisException("Pack current signal not found: ${cfg.packCurrentSignal.ifBlank { "(empty)" }}")
        val currentSignal = dbc.signal(ref)
            ?: throw BatteryAnalysisException("Pack current signal not found: ${cfg.packCurrentSignal}")
        val currentFrames = frames.filter { it.canId == ref.canId && it.extended == ref.extended }
        if (currentFrames.isEmpty()) throw BatteryAnalysisException("No frames for pack-current signal ${ref.signalName}")
        val currentSeries = currentFrames.mapNotNull { frame ->
            dbc.decode(frame, currentSignal)?.let { CellPoint(frame.timestampSec, it.physical) }
        }.sortedBy { it.t }
        if (currentSeries.isEmpty()) throw BatteryAnalysisException("Pack current has no numeric samples")

        val minCurrent = cfg.minCurrentA.coerceAtLeast(0.0)
        val minDelta = cfg.minDeltaA.coerceAtLeast(0.1)
        val maxGap = 8.0
        var totalResistance = 0.0
        var intervals = 0
        var usedCells = 0
        var minR = Double.POSITIVE_INFINITY
        var maxR = 0.0
        val perCell = mutableMapOf<Int, CellResistance>()

        for (cell in cells) {
            if (cell.points.size < 2) continue
            var sum = 0.0
            var count = 0
            for (i in 1 until cell.points.size) {
                val a = cell.points[i - 1]
                val b = cell.points[i]
                if (b.t - a.t > maxGap) continue
                val i1 = currentAt(currentSeries, a.t, 2.5) ?: continue
                val i2 = currentAt(currentSeries, b.t, 2.5) ?: continue
                if (abs(i1) < minCurrent || abs(i2) < minCurrent) continue
                val di = i2 - i1
                if (abs(di) < minDelta) continue
                val r = abs((b.v - a.v) / di)
                if (!r.isFinite() || r <= 0.0001 || r >= 0.1) continue
                sum += r
                count++
                totalResistance += r
                intervals++
                minR = minOf(minR, r)
                maxR = maxOf(maxR, r)
            }
            if (count > 0) {
                usedCells++
                perCell[cell.idx] = CellResistance(cell.idx, (sum / count) * 1000.0, count)
            }
        }
        if (intervals == 0) {
            throw BatteryAnalysisException(
                "No cell/current pairs met |I|≥${format(minCurrent)} A and ΔI≥${format(minDelta)} A"
            )
        }
        return ResistanceResult(
            averageMilliOhm = (totalResistance / intervals) * 1000.0,
            usedCells = usedCells,
            intervalCount = intervals,
            minMilliOhm = minR * 1000.0,
            maxMilliOhm = maxR * 1000.0,
            perCell = perCell,
            minCurrentA = minCurrent,
            minDeltaA = minDelta,
        )
    }

    private fun currentAt(series: List<CellPoint>, t: Double, maxAgeSec: Double): Double? {
        var low = 0
        var high = series.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (series[mid].t <= t) low = mid + 1 else high = mid
        }
        val idx = low - 1
        if (idx < 0 || t - series[idx].t > maxAgeSec) return null
        return series[idx].v
    }

    private fun format(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString() else String.format(java.util.Locale.US, "%.1f", value)
}
