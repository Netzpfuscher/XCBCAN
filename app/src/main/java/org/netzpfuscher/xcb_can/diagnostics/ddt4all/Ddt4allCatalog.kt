package org.netzpfuscher.xcb_can.diagnostics.ddt4all

import java.io.File
import java.math.BigInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.json.JSONArray
import org.json.JSONObject

class Ddt4allException(message: String, val code: String = "DDT4ALL_ERROR") : Exception(message)

/**
 * Reads the DDT4all ecu.zip in place and exposes its lightweight catalog.
 * ECU definitions and layout JSON are parsed only when selected.
 */
class Ddt4allCatalog(
    private val zipFile: File,
    private val projectsLoader: () -> String? = { null },
    private val addressingLoader: () -> String? = { null },
    private val maxCachedEcus: Int = 1,
) {
    val zipPath: String get() = zipFile.absolutePath

    private var zip: ZipFile? = null
    private var zipModified: Long = -1L
    private var lowerNames: Map<String, String>? = null

    private var dbEntries: List<Ddt4allDbEntry>? = null
    private var dbByHref: Map<String, Ddt4allDbEntry> = emptyMap()
    private var dbByLower: Map<String, String> = emptyMap()
    private var projects: Map<String, Ddt4allProjectName>? = null
    private var addressing: Map<String, Ddt4allAddressing>? = null
    private val loadedOrder = ArrayDeque<String>()
    private val loaded = mutableMapOf<String, Ddt4allLoadedEcu>()
    private val definitionCache = linkedMapOf<String, Ddt4allDefinition>()

    data class Ddt4allProjectName(val name: String, val key: String)

    private data class Ddt4allAddressing(
        val dnat: Map<String, String>,
        val snat: Map<String, String>,
        val dnatExt: Map<String, String>,
        val snatExt: Map<String, String>,
    )

    fun status(): Ddt4allCatalogStatus {
        return try {
            val names = entryNames()
            val db = loadDb()
            Ddt4allCatalogStatus(
                ok = true,
                zipPath = zipFile.absolutePath,
                zipBytes = zipFile.length(),
                entries = names.size,
                ecuDefinitions = db.size,
                cars = listCars().size,
                error = null,
            )
        } catch (e: Exception) {
            Ddt4allCatalogStatus(
                ok = false,
                zipPath = zipFile.absolutePath,
                zipBytes = zipFile.length().takeIf { zipFile.isFile } ?: 0L,
                entries = 0,
                ecuDefinitions = 0,
                cars = 0,
                error = e.message ?: "Cannot read ECU archive",
            )
        }
    }

    fun listCars(): List<Ddt4allCarResult> {
        val db = loadDb()
        val names = loadProjects()
        val cars = linkedMapOf<String, Ddt4allCarResult>()
        for (entry in db) {
            if (!entry.protocol.equals("CAN", ignoreCase = true)) continue
            for (project in entry.projects) {
                val code = project.trim().uppercase()
                if (code.isEmpty() || code.startsWith("#")) continue
                val existing = cars[code]
                cars[code] = if (existing == null) {
                    val mapped = names[code]
                    Ddt4allCarResult(
                        code = code,
                        name = mapped?.name ?: code,
                        key = mapped?.key ?: code,
                        ecuCount = 1,
                    )
                } else {
                    existing.copy(ecuCount = existing.ecuCount + 1)
                }
            }
        }
        return cars.values.sortedWith(compareBy<Ddt4allCarResult> { it.name.lowercase() }.thenBy { it.code })
    }

    fun listEcus(carCode: String): List<Ddt4allEcuSummary> {
        val target = carCode.trim().uppercase()
        if (target.isEmpty()) throw Ddt4allException("Missing car/project code", "DDT4ALL_BAD_CAR")
        return loadDb()
            .filter { it.protocol.equals("CAN", ignoreCase = true) }
            .filter { entry ->
                target == "ALL" || entry.projects.any { it.trim().equals(target, ignoreCase = true) }
            }
            .map { entry ->
                Ddt4allEcuSummary(
                    href = entry.href,
                    ecuname = entry.ecuname,
                    group = entry.group,
                    address = entry.address,
                    protocol = entry.protocol,
                    projects = entry.projects,
                )
            }
            .sortedWith(
                compareBy<Ddt4allEcuSummary> { it.group.lowercase() }
                    .thenBy { it.ecuname.lowercase() }
                    .thenBy { it.href.lowercase() }
            )
    }

    fun loadEcu(href: String): Ddt4allLoadedEcu {
        val resolved = resolveHref(href)
        loaded[resolved]?.let { return it }
        val entry = dbByHref[resolved] ?: throw Ddt4allException("Unknown ECU definition: $href", "DDT4ALL_UNKNOWN_ECU")
        val definition = readDefinition(resolved)
        val layoutText = runCatching { readText("$resolved.layout") }.getOrNull()
        val layout = layoutText?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        val layoutIndex = parseLayoutIndex(layout)
        val session = sessionFor(definition, entry)
        val testerPresent = testerPresentFor(definition)
        val obd = definition.obd
        val txId = obd.sendId
        val rxId = obd.recvId
        val protocol = obd.protocol.uppercase().ifEmpty { entry.protocol.uppercase() }
        val ext = (txId ?: 0) > 0x7ff || (rxId ?: 0) > 0x7ff
        val warnings = if (protocol == "CAN") emptyList() else listOf(
            "This ECU uses ${protocol.ifBlank { "an unknown" }} protocol; only CAN ECUs can be diagnosed here."
        )
        val info = Ddt4allEcuInfo(
            href = resolved,
            ecuname = definition.ecuname.ifBlank { entry.ecuname.ifBlank { resolved } },
            group = entry.group,
            address = entry.address,
            projects = entry.projects,
            protocol = protocol,
            txId = txId,
            rxId = rxId,
            txIdHex = txId?.let { "0x${it.toString(16).uppercase()}" },
            rxIdHex = rxId?.let { "0x${it.toString(16).uppercase()}" },
            ext = ext,
            baudrate = obd.baudrate,
            funcAddr = obd.funcAddr,
            funcName = obd.funcName,
            supported = protocol == "CAN" && txId != null && rxId != null,
            endian = definition.endian,
            requestCount = definition.requests.size,
            dataCount = definition.data.size,
            layout = layoutIndex,
            sessionCommandHex = session.first,
            sessionLabel = session.second,
            testerPresentHex = testerPresent,
            warnings = warnings,
        )
        val result = Ddt4allLoadedEcu(info, definition, layout)
        loaded[resolved] = result
        loadedOrder.addLast(resolved)
        while (loadedOrder.size > maxCachedEcus.coerceAtLeast(1)) {
            val evict = loadedOrder.removeFirst()
            if (evict != resolved) loaded.remove(evict)
        }
        return result
    }

    fun getScreen(href: String, screenName: String): Ddt4allScreen {
        val ecu = loadEcu(href)
        return parseDdt4allScreen(ecu.layout, screenName, ecu.definition)
            ?: throw Ddt4allException("Unknown layout screen: $screenName", "DDT4ALL_UNKNOWN_SCREEN")
    }

    fun getDefinition(href: String): Ddt4allDefinition = readDefinition(resolveHref(href))

    fun getAutoidents(href: String): List<Ddt4allAutoIdent> =
        dbByHref[resolveHref(href)]?.autoidents.orEmpty()

    fun matchEcuIdentity(
        href: String,
        identity: Ddt4allIdentity?,
        project: String = "",
    ): Ddt4allIdentityMatch {
        val entry = dbByHref[resolveHref(href)]
        return Ddt4allIdentityMatcher.match(
            autoidents = entry?.autoidents.orEmpty(),
            identity = identity,
            project = project,
            projects = entry?.projects.orEmpty(),
        )
    }

    fun listScanTargets(carCode: String): Ddt4allScanTargets {
        val car = carCode.trim().uppercase()
        if (car.isEmpty()) throw Ddt4allException("Missing car/project code", "DDT4ALL_BAD_CAR")
        val ecus = listEcus(car)
        val map = loadAddressing()[car] ?: loadAddressing()["ALL"]
        if (map == null) {
            return Ddt4allScanTargets(
                car = car,
                targets = emptyList(),
                totalEcus = ecus.size,
                totalAddresses = 0,
                unmappedEcus = ecus.size,
                hasAddressing = false,
                warning = "No DDT4all addressing map is available for this car/project.",
            )
        }
        val targets = linkedMapOf<String, MutableTarget>()
        val addresses = mutableSetOf<String>()
        var unmapped = 0
        var skippedPseudo = 0
        fun lookup(table: Map<String, String>, key: String): String? =
            table[key] ?: table[key.trimStart('0')] ?: table[key.padStart(2, '0')]

        for (ecu in ecus) {
            val address = ecu.address.uppercase().padStart(2, '0')
            if (address == "00") {
                skippedPseudo++
                continue
            }
            addresses.add(address)
            val candidates = mutableListOf<Triple<String, String, Boolean>>()
            lookup(map.dnat, address)?.let { tx ->
                lookup(map.snat, address)?.let { rx -> candidates.add(Triple(tx, rx, false)) }
            }
            lookup(map.dnatExt, address)?.let { tx ->
                lookup(map.snatExt, address)?.let { rx -> candidates.add(Triple(tx, rx, true)) }
            }
            if (candidates.isEmpty()) {
                unmapped++
                continue
            }
            for ((txHex, rxHex, ext) in candidates) {
                val txId = txHex.toIntOrNull(16) ?: continue
                val rxId = rxHex.toIntOrNull(16) ?: continue
                val key = "${txHex.uppercase()}:${rxHex.uppercase()}:${if (ext) 1 else 0}"
                val target = targets.getOrPut(key) {
                    MutableTarget(txId, rxId, ext, mutableListOf())
                }
                if (target.ecus.none { it.href == ecu.href }) {
                    target.ecus.add(ecu)
                }
            }
        }
        val sortedTargets = targets.values
            .map { Ddt4allScanTarget(it.txId, it.rxId, it.ext, it.ecus.toList()) }
            .sortedWith(compareBy<Ddt4allScanTarget> { it.ext }.thenBy { it.txId }.thenBy { it.rxId })
        return Ddt4allScanTargets(
            car = car,
            targets = sortedTargets,
            totalEcus = ecus.size - skippedPseudo,
            totalAddresses = addresses.size,
            unmappedEcus = unmapped,
            hasAddressing = true,
            warning = if (unmapped > 0) "$unmapped ECU definition(s) have no request/response pair in the addressing map." else null,
        )
    }

    fun resolveGraphic(name: String): String? {
        val normalized = name.replace('\\', '/').trimStart('/').replace("..", "")
        val candidates = mutableListOf<String>()
        fun add(value: String) {
            if (value.isNotEmpty() && value !in candidates) candidates.add(value)
        }
        if (normalized.startsWith("graphics/")) {
            add(normalized)
            if (!Regex("\\.(gif|png|jpg|jpeg)$", RegexOption.IGNORE_CASE).containsMatchIn(normalized)) {
                add("$normalized.gif")
                add("$normalized.GIF")
            }
        } else {
            add("graphics/$normalized")
            if (!Regex("\\.(gif|png|jpg|jpeg)$", RegexOption.IGNORE_CASE).containsMatchIn(normalized)) {
                add("graphics/$normalized.gif")
                add("graphics/$normalized.GIF")
            }
        }
        for (candidate in candidates) {
            if (entryExists(candidate)) return candidate
        }
        return null
    }

    fun readGraphic(name: String): ByteArray? {
        val entry = resolveGraphic(name) ?: return null
        return readBytes(entry)
    }

    fun close() {
        zip?.close()
        zip = null
        zipModified = -1L
        lowerNames = null
        dbEntries = null
        dbByHref = emptyMap()
        dbByLower = emptyMap()
        projects = null
        addressing = null
        loaded.clear()
        loadedOrder.clear()
        definitionCache.clear()
    }

    private fun resolveHref(href: String): String {
        loadDb()
        if (href.isBlank()) throw Ddt4allException("Missing ECU file reference", "DDT4ALL_BAD_ECU")
        dbByHref[href]?.let { return it.href }
        dbByLower[href.lowercase()]?.let { lower -> dbByHref[lower]?.let { return it.href } }
        throw Ddt4allException("Unknown ECU definition: $href", "DDT4ALL_UNKNOWN_ECU")
    }

    private fun readDefinition(href: String): Ddt4allDefinition {
        definitionCache[href]?.let { return it }
        val text = readText(href) ?: throw Ddt4allException("Cannot read ECU definition $href", "DDT4ALL_ECU_READ_FAILED")
        val root = runCatching { JSONObject(text) }.getOrElse {
            throw Ddt4allException("Invalid ECU definition $href: ${it.message}", "DDT4ALL_ECU_INVALID")
        }
        val definition = parseDdt4allDefinition(href, root)
        definitionCache[href] = definition
        while (definitionCache.size > 8) {
            val oldest = definitionCache.keys.first()
            definitionCache.remove(oldest)
        }
        return definition
    }

    private fun sessionFor(definition: Ddt4allDefinition, entry: Ddt4allDbEntry): Pair<String, String?> {
        val candidates = definition.requests.filter { request ->
            request.name.contains("START", ignoreCase = true) &&
                request.name.contains("DIAG", ignoreCase = true) &&
                request.name.contains("SESSION", ignoreCase = true)
        }
        for (request in candidates) {
            for (dataName in request.sendItems.keys) {
                if (!dataName.contains("SESSION", ignoreCase = true) || !dataName.contains("NAME", ignoreCase = true)) continue
                val dataDef = definition.data.entries.firstOrNull { it.key.equals(dataName, ignoreCase = true) }?.value ?: continue
                for (label in dataDef.lists.values) {
                    if (!label.contains("EXTENDED", ignoreCase = true)) continue
                    val pdu = runCatching {
                        Ddt4allCodec.buildRequestPdu(
                            request,
                            mapOf(dataName to label),
                            definition.data,
                            definition.endian,
                        )
                    }.getOrNull() ?: continue
                    return pdu.toHex() to label
                }
            }
        }
        return "10C0" to null
    }

    private fun testerPresentFor(definition: Ddt4allDefinition): String {
        for (request in definition.requests) {
            if (request.name.contains("TESTER", ignoreCase = true) && request.name.contains("PRESENT", ignoreCase = true)) {
                if (request.sentBytes.isNotBlank()) return request.sentBytes.uppercase()
            }
        }
        return "3E"
    }

    private fun loadDb(): List<Ddt4allDbEntry> {
        dbEntries?.let { return it }
        val text = readText("db.json") ?: throw Ddt4allException("ECU database is missing db.json", "DDT4ALL_DB_MISSING")
        val root = runCatching { JSONObject(text) }.getOrElse {
            throw Ddt4allException("Cannot parse db.json: ${it.message}", "DDT4ALL_DB_INVALID")
        }
        val entries = mutableListOf<Ddt4allDbEntry>()
        val byHref = mutableMapOf<String, Ddt4allDbEntry>()
        val byLower = mutableMapOf<String, String>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val href = keys.next()
            val lower = href.lowercase()
            if (!lower.endsWith(".json") || lower.endsWith(".json.layout")) continue
            val meta = root.optJSONObject(href) ?: continue
            val projects = mutableListOf<String>()
            meta.optJSONArray("projects")?.let { array ->
                for (i in 0 until array.length()) {
                    val value = array.optString(i, "")
                    if (value.isNotBlank()) projects.add(value)
                }
            }
            val entry = Ddt4allDbEntry(
                href = href,
                ecuname = meta.optString("ecuname", href.removeSuffix(".json")),
                group = meta.optString("group", ""),
                address = meta.optString("address", ""),
                protocol = meta.optString("protocol", ""),
                projects = projects,
                autoidents = meta.toAutoIdentList(),
            )
            entries.add(entry)
            byHref[href] = entry
            byLower[lower] = href
        }
        dbEntries = entries
        dbByHref = byHref
        dbByLower = byLower
        return entries
    }

    private fun loadProjects(): Map<String, Ddt4allProjectName> {
        projects?.let { return it }
        val text = projectsLoader()
        val result = linkedMapOf<String, Ddt4allProjectName>()
        if (text != null) {
            runCatching {
                val root = JSONObject(text)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val code = keys.next().uppercase()
                    val obj = root.optJSONObject(code.lowercase()) ?: root.optJSONObject(code) ?: continue
                    result[code] = Ddt4allProjectName(
                        name = obj.optString("name", code),
                        key = obj.optString("key", code),
                    )
                }
            }
        }
        projects = result
        return result
    }

    private fun loadAddressing(): Map<String, Ddt4allAddressing> {
        addressing?.let { return it }
        val result = linkedMapOf<String, Ddt4allAddressing>()
        val text = addressingLoader()
        if (text != null) {
            runCatching {
                val root = JSONObject(text)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val code = keys.next().uppercase()
                    val obj = root.optJSONObject(keys.let { code.lowercase() }) ?: root.optJSONObject(code) ?: continue
                    result[code] = Ddt4allAddressing(
                        dnat = obj.section("dnat"),
                        snat = obj.section("snat"),
                        dnatExt = obj.section("dnat_ext"),
                        snatExt = obj.section("snat_ext"),
                    )
                }
            }
        }
        addressing = result
        return result
    }

    private fun JSONObject.section(name: String): Map<String, String> {
        val section = optJSONObject(name) ?: return emptyMap()
        val result = linkedMapOf<String, String>()
        val keys = section.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            result[key.uppercase()] = section.optString(key, "").uppercase()
        }
        return result
    }

    private fun entryNames(): Map<String, String> {
        lowerNames?.let { return it }
        val zip = ensureZip()
        val result = linkedMapOf<String, String>()
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (!entry.isDirectory) result.putIfAbsent(entry.name.lowercase(), entry.name)
        }
        lowerNames = result
        return result
    }

    private fun entryExists(name: String): Boolean {
        val zip = ensureZip()
        return zip.getEntry(name) != null || entryNames().containsKey(name.lowercase())
    }

    private fun readText(name: String): String? = readBytes(name)?.toString(Charsets.UTF_8)

    private fun readBytes(name: String): ByteArray? {
        val zip = ensureZip()
        val actualName = zip.getEntry(name)?.name ?: entryNames()[name.lowercase()] ?: return null
        val entry: ZipEntry = zip.getEntry(actualName) ?: return null
        return zip.getInputStream(entry).use { it.readBytes() }
    }

    private fun ensureZip(): ZipFile {
        val current = zip
        if (current != null && zipFile.lastModified() == zipModified) return current
        if (!zipFile.isFile) throw Ddt4allException("DDT4all ECU database not found at ${zipFile.absolutePath}", "DDT4ALL_ZIP_MISSING")
        runCatching { current?.close() }
        val opened = runCatching { ZipFile(zipFile) }.getOrElse {
            throw Ddt4allException("Cannot open DDT4all ECU database: ${it.message}", "DDT4ALL_ZIP_INVALID")
        }
        zip = opened
        zipModified = zipFile.lastModified()
        lowerNames = null
        loaded.clear()
        loadedOrder.clear()
        definitionCache.clear()
        return opened
    }

    private data class MutableTarget(
        val txId: Int,
        val rxId: Int,
        val ext: Boolean,
        val ecus: MutableList<Ddt4allEcuSummary>,
    )
}

data class Ddt4allCatalogStatus(
    val ok: Boolean,
    val zipPath: String,
    val zipBytes: Long,
    val entries: Int,
    val ecuDefinitions: Int,
    val cars: Int,
    val error: String?,
)

data class Ddt4allCarResult(
    val code: String,
    val name: String,
    val key: String,
    val ecuCount: Int,
)
