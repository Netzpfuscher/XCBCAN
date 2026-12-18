package org.netzpfuscher.xcb_can.storage

import java.io.File
import org.json.JSONObject
import org.netzpfuscher.xcb_can.core.SignalRef

enum class SignalCardMode(val label: String) {
    GAUGE("Gauge"),
    BITS("Bits");

    companion object {
        fun fromStored(value: String?): SignalCardMode? = when (value?.trim()?.lowercase()) {
            "gauge", "arc" -> GAUGE
            "binary", "bits", "bitfield" -> BITS
            else -> null
        }

        fun fromDesktop(value: String?): SignalCardMode? = when (value?.trim()?.lowercase()) {
            "arc" -> GAUGE
            "bitfield" -> BITS
            else -> null
        }

        fun desktopValue(mode: SignalCardMode): String = when (mode) {
            GAUGE -> "arc"
            BITS -> "bitfield"
        }
    }
}

data class SavedSignalCard(
    val ref: SignalRef,
    val mode: SignalCardMode,
)

data class SavedLayout(
    val name: String,
    val chartSignals: List<SignalRef>,
    val cards: List<SavedSignalCard>,
    val windowSec: Double?,
    val savedAtEpochSec: Long,
    val gaugeAutoScale: Boolean = false,
)

/**
 * Reads/writes the desktop xcb-layouts.json shape. Chart signals and card
 * definitions are owned here; unknown top-level fields, chart options and
 * extra gauge fields are preserved so the desktop tool can still use the file.
 */
class LayoutStore(private val file: File) {
    fun load(): List<SavedLayout> {
        if (!file.isFile) return emptyList()
        val root = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return emptyList()
        val result = mutableListOf<SavedLayout>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            val obj = root.optJSONObject(name) ?: continue
            val chartSignals = loadChartSignals(obj)
            result.add(
                SavedLayout(
                    name = name,
                    chartSignals = chartSignals,
                    cards = loadSignalCards(obj, chartSignals),
                    windowSec = loadWindowSec(obj),
                    savedAtEpochSec = obj.optLong("savedAtEpochSec", file.lastModified() / 1000),
                    gaugeAutoScale = obj.optBoolean("gaugeAutoScale", false),
                )
            )
        }
        return result.sortedBy { it.name.lowercase() }
    }

    fun save(
        name: String,
        chartSignals: List<SignalRef>,
        cards: List<SavedSignalCard>,
        windowSec: Double?,
        gaugeAutoScale: Boolean = false,
    ): List<SavedLayout> {
        val cleanName = name.trim().take(80).ifEmpty { "Layout" }
        val root = if (file.isFile) {
            runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }
        } else {
            JSONObject()
        }
        val layout = root.optJSONObject(cleanName)?.let { JSONObject(it.toString()) } ?: JSONObject()

        val existingSignals = mutableMapOf<SignalRef, JSONObject>()
        val existingSignalArray = layout.optJSONArray("chartSignals")
        if (existingSignalArray != null) {
            for (i in 0 until existingSignalArray.length()) {
                val item = existingSignalArray.optJSONObject(i) ?: continue
                val ref = item.toSignalRef() ?: continue
                existingSignals[ref] = item
            }
        }
        val signalArray = org.json.JSONArray()
        for (signal in chartSignals.distinct()) {
            val item = existingSignals[signal]?.let { JSONObject(it.toString()) } ?: JSONObject()
            item.put("canId", signal.canId)
                .put("sigName", signal.signalName)
                .put("extended", signal.extended)
            signalArray.put(item)
        }
        layout.put("chartSignals", signalArray)

        val existingGauges = mutableMapOf<SignalRef, JSONObject>()
        val existingGaugeArray = layout.optJSONArray("gauges")
        if (existingGaugeArray != null) {
            for (i in 0 until existingGaugeArray.length()) {
                val item = existingGaugeArray.optJSONObject(i) ?: continue
                val ref = item.toSignalRef() ?: continue
                existingGauges[ref] = item
            }
        }
        val gaugeArray = org.json.JSONArray()
        for (card in cards.distinctBy { it.ref }) {
            val item = existingGauges[card.ref]?.let { JSONObject(it.toString()) } ?: JSONObject()
            item.put("canId", card.ref.canId)
                .put("sigName", card.ref.signalName)
                .put("extended", card.ref.extended)
                .put("viewMode", SignalCardMode.desktopValue(card.mode))
            gaugeArray.put(item)
        }
        layout.put("gauges", gaugeArray)
        // Native 0.2.2 stored card modes in a private signalViews object. The
        // desktop layout uses gauges[].viewMode, so drop the stale mirror.
        layout.remove("signalViews")

        val chartOptions = layout.optJSONObject("chartOptions")?.let { JSONObject(it.toString()) } ?: JSONObject()
        chartOptions.put("windowSec", windowSec?.toString() ?: "full")
        layout.put("chartOptions", chartOptions)
        layout.put("gaugeAutoScale", gaugeAutoScale)
        layout.put("savedAtEpochSec", System.currentTimeMillis() / 1000)
        root.put(cleanName, layout)
        file.parentFile?.mkdirs()
        file.writeText(root.toString(2))
        return load()
    }

    private fun loadChartSignals(obj: JSONObject): List<SignalRef> {
        val result = mutableListOf<SignalRef>()
        val array = obj.optJSONArray("chartSignals") ?: return result
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            item.toSignalRef()?.let { result.add(it) }
        }
        return result.distinct()
    }

    private fun loadWindowSec(obj: JSONObject): Double? {
        val windowText = obj.optJSONObject("chartOptions")?.optString("windowSec", "full") ?: "full"
        return windowText.toDoubleOrNull()
    }

    private fun loadSignalCards(obj: JSONObject, chartSignals: List<SignalRef>): List<SavedSignalCard> {
        val modes = linkedMapOf<SignalRef, SignalCardMode>()

        val gauges = obj.optJSONArray("gauges")
        if (gauges != null) {
            for (i in 0 until gauges.length()) {
                val gauge = gauges.optJSONObject(i) ?: continue
                val ref = gauge.toSignalRef() ?: continue
                val mode = SignalCardMode.fromDesktop(gauge.optString("viewMode", "arc")) ?: SignalCardMode.GAUGE
                modes[ref] = mode
            }
        }

        val explicit = obj.optJSONObject("signalViews")
        if (explicit != null) {
            val explicitModes = linkedMapOf<SignalRef, SignalCardMode>()
            val keys = explicit.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val mode = SignalCardMode.fromStored(explicit.optString(key)) ?: continue
                val ref = parseSignalKey(key) ?: continue
                explicitModes[ref] = mode
            }
            // Keep the chart order for legacy native layouts (they had no
            // gauges array), then append any remaining explicit card entries.
            for (ref in chartSignals) {
                explicitModes[ref]?.let { modes[ref] = it }
            }
            for ((ref, mode) in explicitModes) {
                if (ref !in modes) modes[ref] = mode
            }
        }

        return modes.map { SavedSignalCard(it.key, it.value) }
    }

    private fun JSONObject.toSignalRef(): SignalRef? {
        val canId = optInt("canId", -1)
        val signalName = optString("sigName", "")
        if (canId < 0 || signalName.isBlank()) return null
        return SignalRef(canId, signalName, optBoolean("extended", false))
    }

    private fun parseSignalKey(key: String): SignalRef? {
        val first = key.indexOf(':')
        val last = key.lastIndexOf(':')
        if (first <= 0 || last <= first) return null
        val canId = key.substring(0, first).toIntOrNull() ?: return null
        val flag = key.substring(first + 1, last)
        val signalName = key.substring(last + 1)
        if (signalName.isBlank()) return null
        return SignalRef(canId, signalName, flag.equals("X", ignoreCase = true))
    }

    fun delete(name: String): List<SavedLayout> {
        if (!file.isFile) return emptyList()
        val root = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return emptyList()
        root.remove(name)
        file.writeText(root.toString(2))
        return load()
    }
}
