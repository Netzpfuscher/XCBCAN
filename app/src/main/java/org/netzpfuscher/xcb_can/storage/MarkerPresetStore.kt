package org.netzpfuscher.xcb_can.storage

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Eight persistent marker labels used by the Tools marker buttons.
 */
class MarkerPresetStore(private val file: File) {
    companion object {
        const val COUNT = 8
        const val MAX_LABEL_LENGTH = 40
        val DEFAULT_PRESETS: List<String> = List(COUNT) { "Preset ${it + 1}" }
    }

    fun load(): List<String> {
        if (!file.isFile) return DEFAULT_PRESETS
        val root = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return DEFAULT_PRESETS
        val array = root.optJSONArray("presets") ?: return DEFAULT_PRESETS
        return List(COUNT) { index ->
            val stored = array.optString(index, "")
            if (index < array.length()) stored.take(MAX_LABEL_LENGTH) else DEFAULT_PRESETS[index]
        }
    }

    fun save(labels: List<String>): List<String> {
        val normalized = List(COUNT) { index ->
            labels.getOrNull(index)?.take(MAX_LABEL_LENGTH) ?: DEFAULT_PRESETS[index]
        }
        val array = JSONArray()
        normalized.forEach { array.put(it) }
        val root = JSONObject().put("presets", array)
        file.parentFile?.mkdirs()
        file.writeText(root.toString(2))
        return normalized
    }
}
