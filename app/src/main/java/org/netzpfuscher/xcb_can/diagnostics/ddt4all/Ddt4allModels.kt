package org.netzpfuscher.xcb_can.diagnostics.ddt4all

import org.json.JSONArray
import org.json.JSONObject

/** A DDT4all project/car code and its display name. */
data class Ddt4allProject(
    val code: String,
    val name: String,
    val key: String,
    val ecuCount: Int,
)

/** ECU row returned by listEcus(). */
data class Ddt4allEcuSummary(
    val href: String,
    val ecuname: String,
    val group: String,
    val address: String,
    val protocol: String,
    val projects: List<String>,
)

data class Ddt4allAutoIdent(
    val diagnosticVersion: String = "",
    val supplierCode: String = "",
    val softVersion: String = "",
    val version: String = "",
)

data class Ddt4allDataDef(
    val name: String,
    val bitsCount: Int = 8,
    val bytesCount: Int = 1,
    val scaled: Boolean = false,
    val divideBy: Double = 1.0,
    val step: Double = 1.0,
    val offset: Double = 0.0,
    val unit: String = "",
    val signed: Boolean = false,
    val ascii: Boolean = false,
    val format: String = "",
    val lists: Map<Long, String> = emptyMap(),
    val items: Map<String, Long> = emptyMap(),
    val comment: String = "",
    val endian: String = "",
) {
    companion object
}

data class Ddt4allDataItem(
    val firstByte: Int = 0,
    val bitOffset: Int = 0,
    val ref: Boolean = false,
    val endian: String = "",
) {
    companion object
}

data class Ddt4allRequest(
    val name: String,
    val sentBytes: String,
    val manualSend: Boolean = false,
    val minBytes: Int = 0,
    val shiftBytesCount: Int = 0,
    val sendItems: Map<String, Ddt4allDataItem> = emptyMap(),
    val receiveItems: Map<String, Ddt4allDataItem> = emptyMap(),
) {
    companion object
}

data class Ddt4allObd(
    val protocol: String = "",
    val sendId: Int? = null,
    val recvId: Int? = null,
    val baudrate: Int? = null,
    val funcAddr: String? = null,
    val funcName: String? = null,
)

data class Ddt4allDefinition(
    val href: String,
    val ecuname: String,
    val obd: Ddt4allObd,
    val endian: String,
    val data: Map<String, Ddt4allDataDef>,
    val requests: List<Ddt4allRequest>,
)

data class Ddt4allRect(val left: Float, val top: Float, val width: Float, val height: Float)

data class Ddt4allFont(
    val name: String = "",
    val size: Float = 8f,
    val bold: Boolean = false,
    val italic: Boolean = false,
)

data class Ddt4allLabel(
    val text: String,
    val color: String? = null,
    val alignment: String? = null,
    val fontColor: String? = null,
    val bbox: Ddt4allRect? = null,
    val font: Ddt4allFont? = null,
)

data class Ddt4allDisplay(
    val text: String,
    val request: String,
    val color: String? = null,
    val width: Int = 0,
    val rect: Ddt4allRect? = null,
    val font: Ddt4allFont? = null,
    val fontColor: String? = null,
)

data class Ddt4allInput(
    val text: String,
    val request: String,
    val color: String? = null,
    val width: Int = 0,
    val rect: Ddt4allRect? = null,
    val font: Ddt4allFont? = null,
    val fontColor: String? = null,
)

data class Ddt4allSend(val requestName: String, val delayMs: Int = 0)

data class Ddt4allButton(
    val text: String,
    val uniqueName: String = "",
    val rect: Ddt4allRect? = null,
    val font: Ddt4allFont? = null,
    val messages: List<String> = emptyList(),
    val send: List<Ddt4allSend> = emptyList(),
)

data class Ddt4allScreen(
    val name: String,
    val width: Int,
    val height: Int,
    val color: String,
    val labels: List<Ddt4allLabel>,
    val displays: List<Ddt4allDisplay>,
    val inputs: List<Ddt4allInput>,
    val buttons: List<Ddt4allButton>,
    val presend: List<Ddt4allSend>,
    val requests: Map<String, Ddt4allRequest>,
    val data: Map<String, Ddt4allDataDef>,
)

data class Ddt4allCategory(val name: String, val screens: List<String>)

data class Ddt4allScreenSummary(val name: String, val width: Int, val height: Int)

data class Ddt4allLayoutIndex(
    val categories: List<Ddt4allCategory>,
    val screens: List<Ddt4allScreenSummary>,
)

data class Ddt4allLoadedEcu(
    val info: Ddt4allEcuInfo,
    val definition: Ddt4allDefinition,
    val layout: JSONObject,
)

data class Ddt4allEcuInfo(
    val href: String,
    val ecuname: String,
    val group: String,
    val address: String,
    val projects: List<String>,
    val protocol: String,
    val txId: Int?,
    val rxId: Int?,
    val txIdHex: String?,
    val rxIdHex: String?,
    val ext: Boolean,
    val baudrate: Int?,
    val funcAddr: String?,
    val funcName: String?,
    val supported: Boolean,
    val endian: String,
    val requestCount: Int,
    val dataCount: Int,
    val layout: Ddt4allLayoutIndex,
    val sessionCommandHex: String?,
    val sessionLabel: String?,
    val testerPresentHex: String,
    val warnings: List<String>,
)

data class Ddt4allDbEntry(
    val href: String,
    val ecuname: String,
    val group: String,
    val address: String,
    val protocol: String,
    val projects: List<String>,
    val autoidents: List<Ddt4allAutoIdent>,
)

data class Ddt4allIdentity(
    val diagVersion: String,
    val supplier: String,
    val soft: String,
    val version: String,
    val raw: Map<String, String>,
)

data class Ddt4allIdentityMatch(
    val exact: List<Ddt4allAutoIdent>,
    val approximate: Ddt4allAutoIdent?,
    val approximateScore: Long?,
    val ranked: List<Ddt4allRankedAutoIdent>,
)

data class Ddt4allRankedAutoIdent(
    val ident: Ddt4allAutoIdent,
    val distance: Long,
    val projectMatch: Boolean,
)

data class Ddt4allDecodedValue(
    val display: String,
    val rawHex: String,
    val unit: String,
    val matchedList: String? = null,
)

data class Ddt4allValueResult(
    val valid: Boolean,
    val display: String? = null,
    val unit: String = "",
    val rawHex: String? = null,
    val matchedList: String? = null,
    val error: String? = null,
)

data class Ddt4allScanTarget(
    val txId: Int,
    val rxId: Int,
    val ext: Boolean,
    val ecus: List<Ddt4allEcuSummary>,
)

data class Ddt4allScanTargets(
    val car: String,
    val targets: List<Ddt4allScanTarget>,
    val totalEcus: Int,
    val totalAddresses: Int,
    val unmappedEcus: Int,
    val hasAddressing: Boolean,
    val warning: String? = null,
)

internal fun jsonArrayOrEmpty(name: String, obj: JSONObject): JSONArray? = obj.optJSONArray(name)

internal fun Ddt4allDataItem.Companion.fromJson(obj: JSONObject?): Ddt4allDataItem {
    if (obj == null) return Ddt4allDataItem()
    return Ddt4allDataItem(
        firstByte = obj.optInt("firstbyte", 0),
        bitOffset = obj.optInt("bitoffset", 0),
        ref = obj.optBoolean("ref", false),
        endian = obj.optString("endian", ""),
    )
}

internal fun Ddt4allDataDef.Companion.fromJson(name: String, obj: JSONObject): Ddt4allDataDef {
    val lists = linkedMapOf<Long, String>()
    val listObject = obj.optJSONObject("lists")
    if (listObject != null) {
        val keys = listObject.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val raw = key.toLongOrNull() ?: continue
            lists[raw] = listObject.optString(key, "")
        }
    }
    val items = linkedMapOf<String, Long>()
    val itemObject = obj.optJSONObject("items")
    if (itemObject != null) {
        val keys = itemObject.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val raw = itemObject.opt(key)?.toString()?.toLongOrNull()
            if (raw != null) items[key] = raw else {
                // Some DDT4all files write items as label -> raw hex string.
                val text = itemObject.optString(key, "").removePrefix("0x").removePrefix("0X")
                text.toLongOrNull(16)?.let { items[key] = it }
            }
        }
    }
    return Ddt4allDataDef(
        name = name,
        bitsCount = obj.optInt("bitscount", 8),
        bytesCount = obj.optInt("bytescount", 1),
        scaled = obj.optBoolean("scaled", false),
        divideBy = obj.optDouble("divideby", 1.0),
        step = obj.optDouble("step", 1.0),
        offset = obj.optDouble("offset", 0.0),
        unit = obj.optString("unit", ""),
        signed = obj.optBoolean("signed", false),
        ascii = obj.optBoolean("bytesascii", false),
        format = obj.optString("format", ""),
        lists = lists,
        items = items,
        comment = obj.optString("comment", ""),
        endian = obj.optString("endian", ""),
    )
}

internal fun Ddt4allRequest.Companion.fromJson(obj: JSONObject): Ddt4allRequest {
    val receive = linkedMapOf<String, Ddt4allDataItem>()
    obj.optJSONObject("receivebyte_dataitems")?.let { source ->
        val keys = source.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            receive[key] = Ddt4allDataItem.fromJson(source.optJSONObject(key))
        }
    }
    val send = linkedMapOf<String, Ddt4allDataItem>()
    obj.optJSONObject("sendbyte_dataitems")?.let { source ->
        val keys = source.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            send[key] = Ddt4allDataItem.fromJson(source.optJSONObject(key))
        }
    }
    return Ddt4allRequest(
        name = obj.optString("name", ""),
        sentBytes = cleanHex(obj.optString("sentbytes", "")),
        manualSend = obj.optBoolean("manualsend", false),
        minBytes = obj.optInt("minbytes", 0),
        shiftBytesCount = obj.optInt("shiftbytescount", 0),
        sendItems = send,
        receiveItems = receive,
    )
}

internal fun JSONObject.toDdt4allAutoIdent(): Ddt4allAutoIdent = Ddt4allAutoIdent(
    diagnosticVersion = optString("diagnostic_version", optString("diagversion", "")),
    supplierCode = optString("supplier_code", optString("supplier", "")),
    softVersion = optString("soft_version", optString("soft", "")),
    version = optString("version", ""),
)

internal fun JSONObject.toAutoIdentList(): List<Ddt4allAutoIdent> {
    val array = optJSONArray("autoidents") ?: return emptyList()
    return buildList {
        for (i in 0 until array.length()) {
            array.optJSONObject(i)?.let { add(it.toDdt4allAutoIdent()) }
        }
    }
}

internal fun JSONObject.toRectOrNull(name: String): Ddt4allRect? {
    val obj = optJSONObject(name) ?: return null
    return Ddt4allRect(
        left = obj.optDouble("left", 0.0).toFloat(),
        top = obj.optDouble("top", 0.0).toFloat(),
        width = obj.optDouble("width", 0.0).toFloat(),
        height = obj.optDouble("height", 0.0).toFloat(),
    )
}

internal fun JSONObject.toFontOrNull(name: String): Ddt4allFont? {
    val obj = optJSONObject(name) ?: return null
    return Ddt4allFont(
        name = obj.optString("name", ""),
        size = obj.optDouble("size", 8.0).toFloat(),
        bold = obj.optString("bold", "0") == "1",
        italic = obj.optString("italic", "0") == "1",
    )
}

internal fun parseDdt4allDefinition(href: String, root: JSONObject): Ddt4allDefinition {
    val data = linkedMapOf<String, Ddt4allDataDef>()
    root.optJSONObject("data")?.let { source ->
        val keys = source.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            source.optJSONObject(key)?.let { data[key] = Ddt4allDataDef.fromJson(key, it) }
        }
    }
    val requests = mutableListOf<Ddt4allRequest>()
    root.optJSONArray("requests")?.let { array ->
        for (i in 0 until array.length()) {
            array.optJSONObject(i)?.let { requests.add(Ddt4allRequest.fromJson(it)) }
        }
    }
    val obd = root.optJSONObject("obd") ?: JSONObject()
    val sendId = parseCanId(obd.opt("send_id"))
    val recvId = parseCanId(obd.opt("recv_id"))
    return Ddt4allDefinition(
        href = href,
        ecuname = root.optString("ecuname", href.substringBeforeLast('.')),
        obd = Ddt4allObd(
            protocol = obd.optString("protocol", ""),
            sendId = sendId,
            recvId = recvId,
            baudrate = obd.optInt("baudrate", 0).takeIf { it > 0 },
            funcAddr = obd.opt("funcaddr")?.toString()?.takeIf { it.isNotBlank() },
            funcName = obd.opt("funcname")?.toString()?.takeIf { it.isNotBlank() },
        ),
        endian = root.optString("endian", ""),
        data = data,
        requests = requests,
    )
}

internal fun parseCanId(value: Any?): Int? {
    if (value == null || value == JSONObject.NULL) return null
    if (value is Number) return value.toInt().takeIf { it >= 0 }
    val text = value.toString().trim().removePrefix("0x").removePrefix("0X")
    if (text.isEmpty()) return null
    return text.toIntOrNull(16)?.takeIf { it >= 0 }
}

internal fun cleanHex(value: String): String =
    value.replace("0x", "", ignoreCase = true).replace(Regex("[^0-9a-fA-F]"), "").uppercase()

internal fun hexToBytesOrNull(hex: String): ByteArray? {
    val text = cleanHex(hex)
    if (text.length % 2 != 0) return null
    val result = ByteArray(text.length / 2)
    for (i in result.indices) {
        val value = text.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
        result[i] = value.toByte()
    }
    return result
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02X".format(it.toInt() and 0xFF) }

internal fun parseLayoutIndex(layout: JSONObject): Ddt4allLayoutIndex {
    val screensObject = layout.optJSONObject("screens") ?: JSONObject()
    val screenNames = mutableListOf<String>()
    val keys = screensObject.keys()
    while (keys.hasNext()) screenNames.add(keys.next())
    val categories = mutableListOf<Ddt4allCategory>()
    val categorized = mutableSetOf<String>()
    val categoryObject = layout.optJSONObject("categories") ?: JSONObject()
    val categoryKeys = categoryObject.keys()
    while (categoryKeys.hasNext()) {
        val name = categoryKeys.next()
        val array = categoryObject.optJSONArray(name) ?: continue
        val valid = mutableListOf<String>()
        for (i in 0 until array.length()) {
            val screenName = array.optString(i, "")
            if (screenName in screenNames) valid.add(screenName)
        }
        if (valid.isNotEmpty()) {
            categories.add(Ddt4allCategory(name, valid))
            categorized.addAll(valid)
        }
    }
    val uncategorized = screenNames.filter { it !in categorized }
    if (uncategorized.isNotEmpty()) {
        categories.add(Ddt4allCategory(if (categories.isNotEmpty()) "Other / Uncategorized" else "Screens", uncategorized))
    }
    return Ddt4allLayoutIndex(
        categories = categories,
        screens = screenNames.map { name ->
            val screen = screensObject.optJSONObject(name) ?: JSONObject()
            Ddt4allScreenSummary(
                name = name,
                width = screen.optInt("width", 8000),
                height = screen.optInt("height", 6000),
            )
        },
    )
}

internal fun parseDdt4allScreen(
    layout: JSONObject,
    name: String,
    definition: Ddt4allDefinition,
): Ddt4allScreen? {
    val screens = layout.optJSONObject("screens") ?: return null
    val actualKey = if (screens.has(name)) name else {
        val keys = screens.keys()
        var found: String? = null
        while (keys.hasNext()) {
            val key = keys.next()
            if (key.equals(name, ignoreCase = true)) {
                found = key
                break
            }
        }
        found
    } ?: return null
    val screen = screens.optJSONObject(actualKey) ?: return null
    val labels = screen.optJSONArray("labels").let { array -> parseObjects(array, ::parseDdt4allLabel) }
    val displays = screen.optJSONArray("displays").let { array -> parseObjects(array, ::parseDdt4allDisplay) }
    val inputs = screen.optJSONArray("inputs").let { array -> parseObjects(array, ::parseDdt4allInput) }
    val buttons = screen.optJSONArray("buttons").let { array -> parseObjects(array, ::parseDdt4allButton) }
    val presend = screen.optJSONArray("presend").let { array ->
        parseObjects(array) { obj ->
            Ddt4allSend(
                requestName = obj.optString("RequestName", ""),
                delayMs = obj.optString("Delay", "0").toIntOrNull() ?: 0,
            )
        }
    }.filter { it.requestName.isNotBlank() }

    val requestNames = linkedSetOf<String>()
    displays.forEach { if (it.request.isNotBlank()) requestNames.add(it.request) }
    inputs.forEach { if (it.request.isNotBlank()) requestNames.add(it.request) }
    buttons.forEach { button -> button.send.forEach { if (it.requestName.isNotBlank()) requestNames.add(it.requestName) } }
    presend.forEach { if (it.requestName.isNotBlank()) requestNames.add(it.requestName) }

    val requestByLower = definition.requests.associateBy { it.name.lowercase() }
    val dataByLower = definition.data.entries.associate { it.key.lowercase() to it.value }
    val usedRequests = linkedMapOf<String, Ddt4allRequest>()
    for (requestName in requestNames) {
        val request = requestByLower[requestName.lowercase()] ?: continue
        usedRequests[request.name] = request
    }
    val usedData = linkedMapOf<String, Ddt4allDataDef>()
    for (request in usedRequests.values) {
        for (dataName in request.sendItems.keys + request.receiveItems.keys) {
            val data = dataByLower[dataName.lowercase()] ?: continue
            usedData[data.name] = data
        }
    }
    return Ddt4allScreen(
        name = actualKey,
        width = screen.optInt("width", 8000),
        height = screen.optInt("height", 6000),
        color = screen.optString("color", "rgb(255,255,255)"),
        labels = labels,
        displays = displays,
        inputs = inputs,
        buttons = buttons,
        presend = presend,
        requests = usedRequests,
        data = usedData,
    )
}

private fun <T> parseObjects(array: JSONArray?, parser: (JSONObject) -> T): List<T> {
    if (array == null) return emptyList()
    val result = mutableListOf<T>()
    for (i in 0 until array.length()) {
        val obj = array.optJSONObject(i) ?: continue
        result.add(parser(obj))
    }
    return result
}

private fun parseDdt4allLabel(obj: JSONObject) = Ddt4allLabel(
    text = obj.optString("text", ""),
    color = obj.optString("color", "").takeIf { it.isNotBlank() },
    alignment = obj.optString("alignment", "").takeIf { it.isNotBlank() },
    fontColor = obj.optString("fontcolor", "").takeIf { it.isNotBlank() },
    bbox = obj.toRectOrNull("bbox"),
    font = obj.toFontOrNull("font"),
)

private fun parseDdt4allDisplay(obj: JSONObject) = Ddt4allDisplay(
    text = obj.optString("text", ""),
    request = obj.optString("request", ""),
    color = obj.optString("color", "").takeIf { it.isNotBlank() },
    width = obj.optInt("width", 0),
    rect = obj.toRectOrNull("rect"),
    font = obj.toFontOrNull("font"),
    fontColor = obj.optString("fontcolor", "").takeIf { it.isNotBlank() },
)

private fun parseDdt4allInput(obj: JSONObject) = Ddt4allInput(
    text = obj.optString("text", ""),
    request = obj.optString("request", ""),
    color = obj.optString("color", "").takeIf { it.isNotBlank() },
    width = obj.optInt("width", 0),
    rect = obj.toRectOrNull("rect"),
    font = obj.toFontOrNull("font"),
    fontColor = obj.optString("fontcolor", "").takeIf { it.isNotBlank() },
)

private fun parseDdt4allButton(obj: JSONObject): Ddt4allButton {
    val messages = mutableListOf<String>()
    obj.optJSONArray("messages")?.let { array ->
        for (i in 0 until array.length()) {
            val message = array.optString(i, "")
            if (message.isNotEmpty()) messages.add(message)
        }
    }
    val sends = mutableListOf<Ddt4allSend>()
    obj.optJSONArray("send")?.let { array ->
        for (i in 0 until array.length()) {
            val send = array.optJSONObject(i) ?: continue
            sends.add(
                Ddt4allSend(
                    requestName = send.optString("RequestName", ""),
                    delayMs = send.optString("Delay", "0").toIntOrNull() ?: 0,
                )
            )
        }
    }
    return Ddt4allButton(
        text = obj.optString("text", ""),
        uniqueName = obj.optString("uniquename", ""),
        rect = obj.toRectOrNull("rect"),
        font = obj.toFontOrNull("font"),
        messages = messages,
        send = sends,
    )
}

internal fun Ddt4allScreen.resolveRequest(name: String): Ddt4allRequest? {
    requests[name]?.let { return it }
    val lower = name.lowercase()
    return requests.entries.firstOrNull { it.key.lowercase() == lower }?.value
}

internal fun Ddt4allScreen.resolveData(name: String): Ddt4allDataDef? {
    data[name]?.let { return it }
    val lower = name.lowercase()
    return data.entries.firstOrNull { it.key.lowercase() == lower }?.value
}

internal fun Ddt4allScreen.resolveValue(
    values: Map<Ddt4allValueKey, Ddt4allValueResult>,
    display: Ddt4allDisplay,
): Ddt4allValueResult? {
    val request = resolveRequest(display.request)
    if (request != null) {
        values[Ddt4allValueKey(request.name, display.text)]?.let { return it }
        val lower = display.text.lowercase()
        values.entries.firstOrNull { it.key.request == request.name && it.key.dataName.lowercase() == lower }?.value?.let { return it }
    }
    return values.entries.firstOrNull { it.key.dataName.equals(display.text, ignoreCase = true) }?.value
}
