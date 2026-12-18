package org.netzpfuscher.xcb_can.diagnostics.ddt4all

import android.os.SystemClock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.netzpfuscher.xcb_can.transport.DiagnosticsCanLink
import org.netzpfuscher.xcb_can.transport.VirtualCanSession
import org.netzpfuscher.xcb_can.transport.VirtualBus

class Ddt4allController(
    private val catalog: Ddt4allCatalog,
    private val scope: CoroutineScope,
    private val linkProvider: () -> DiagnosticsCanLink?,
    private val fdEnabledProvider: () -> Boolean,
    private val backupDir: File,
) {
    private val _state = MutableStateFlow(
        Ddt4allUiState(zipPath = catalog.zipPath)
    )
    val state: StateFlow<Ddt4allUiState> = _state.asStateFlow()

    private val operationMutex = Mutex()
    private val virtualMutex = Mutex()
    private var linkMonitorJob: Job? = null
    private var sessionKeepaliveJob: Job? = null
    private var autoRefreshJob: Job? = null
    private var scanJob: Job? = null
    private var scanCancelled = false
    private var backupJob: Job? = null
    private var backupCancelled = false
    private var pendingBackupPlan: BackupPlan? = null
    private var selectedDefinition: Ddt4allDefinition? = null
    private var requestSeq = 0
    private var closing = false

    private var activeLink: DiagnosticsCanLink? = null
    private var activeIso: Ddt4allIsoTp? = null
    private var activeUds: Ddt4allUdsClient? = null
    private var activeOptions: IsoTpOptions? = null
    private var activeTxId = 0
    private var activeRxId = 0
    private var activeEndian = ""
    private var pendingButton: PendingButton? = null
    private var screenGeneration = 0
    private var screenChangeSeq = 0

    private var virtualBus: VirtualBus? = null
    private val virtualEcus = mutableListOf<Ddt4allVirtualEcu>()

    private data class PendingButton(
        val href: String,
        val screenName: String,
        val buttonIndex: Int,
        val title: String,
        val requestNames: List<String>,
        val messages: List<String>,
    )

    private data class VirtualChoice(val label: String, val wanted: String, val pattern: Regex)

    private data class BackupItem(
        val request: Ddt4allRequest,
        val sentHex: String,
        val aliases: MutableList<String>,
    )

    private data class BackupPlan(
        val definition: Ddt4allDefinition,
        val items: List<BackupItem>,
    )

    private data class BackupRecord(
        val item: BackupItem,
        val sentHex: String,
        val responseHex: String,
        val ok: Boolean,
        val noResponse: Boolean,
        val elapsedMs: Long,
        val error: String?,
        val errorName: String?,
        val nrc: Int?,
        val nrcName: String?,
        val values: Map<String, Ddt4allValueResult>,
    )

    private val virtualChoices = listOf(
        VirtualChoice("Body Control Module", "C1A_HS_Run2_BCM_DDT_800", Regex("C1A_HS_Run2_BCM_DDT_(800|850|810)", RegexOption.IGNORE_CASE)),
        VirtualChoice("ESC / ABS", "ESC_HEVx_C1A_HS_UDS_V2.5", Regex("ESC_HEVx_C1A.*UDS", RegexOption.IGNORE_CASE)),
        VirtualChoice("Battery Controller", "RBMS_MCPU_EV2020_2000CL_V1.6", Regex("RBMS_MCPU_EV2020", RegexOption.IGNORE_CASE)),
        VirtualChoice("Front Camera", "FrontCamera_SUV_SW7p2_V3", Regex("FrontCamera_SUV", RegexOption.IGNORE_CASE)),
        VirtualChoice("Audio Amplifier", "A_IVI2_Audio_Amplifier_v1.3", Regex("A_IVI2_Audio_Amplifier", RegexOption.IGNORE_CASE)),
        VirtualChoice("HVAC", "C1AHSEVO_HPCU_UDS_v5", Regex("C1AHSEVO_HPCU", RegexOption.IGNORE_CASE)),
    )

    init {
        linkMonitorJob = scope.launch {
            while (isActive && !closing) {
                val link = linkProvider()
                val ready = link != null && link.status.value.streaming
                val description = when {
                    link == null -> "No adapter session"
                    link is VirtualCanSession -> "Virtual CANable"
                    else -> "CAN adapter"
                }
                _state.update { if (it.linkReady == ready && it.linkDescription == description) it else it.copy(linkReady = ready, linkDescription = description) }
                if (!ready && _state.value.sessionActive) {
                    stopSessionInternal("The CAN bus stopped")
                }
                if (link !is VirtualCanSession) {
                    detachVirtualEcus()
                }
                delay(500)
            }
        }
    }

    fun ensureLoaded() {
        val current = _state.value
        if (current.initialized || current.loadingCatalog) return
        _state.update { it.copy(loadingCatalog = true, catalogError = null) }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val status = catalog.status()
                    if (!status.ok) throw Ddt4allException(status.error ?: "ECU archive is unavailable")
                    val cars = catalog.listCars()
                    val selected = cars.firstOrNull { it.code.equals("XCB", ignoreCase = true) } ?: cars.firstOrNull()
                    val ecus = selected?.let { catalog.listEcus(it.code) }.orEmpty()
                    Triple(status, cars, Triple(selected, ecus, status))
                }
            }
            result.onSuccess { (status, cars, rest) ->
                val selected = rest.first
                val ecus = rest.second
                _state.update {
                    it.copy(
                        initialized = true,
                        loadingCatalog = false,
                        catalogError = null,
                        zipPath = status.zipPath,
                        cars = cars,
                        selectedCar = selected?.code,
                        ecus = ecus,
                    )
                }
                log("info", "Catalog loaded: ${cars.size} projects, ${ecus.size} ECU definitions" +
                    (selected?.code?.let { " for $it" } ?: ""))
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        initialized = true,
                        loadingCatalog = false,
                        catalogError = error.message ?: "Cannot load DDT4all catalog",
                    )
                }
            }
        }
    }

    fun reloadCatalog() {
        reloadArchive()
    }

    /**
     * Stop every DDT4all activity that could still hold the old archive open.
     * The caller replaces ecu.zip and then calls [reloadArchive].
     */
    fun prepareForArchiveReplace() {
        stopSessionInternal("ECU archive is changing")
        cancelPendingBackup()
        scanCancelled = true
        scanJob?.cancel()
        scanJob = null
        backupJob?.cancel()
        backupJob = null
        _state.update {
            it.copy(
                scanning = false,
                backupRunning = false,
                backupPlanCount = 0,
                backupPlanEcu = null,
            )
        }
        detachVirtualEcus()
        catalog.close()
    }

    /** Close the old catalog, clear every ECU/layout reference and load the new archive. */
    fun reloadArchive() {
        stopSessionInternal("ECU archive changed")
        cancelPendingBackup()
        scanCancelled = true
        scanJob?.cancel()
        scanJob = null
        backupJob?.cancel()
        backupJob = null
        selectedDefinition = null
        requestSeq++
        screenGeneration++
        pendingButton = null
        _state.update {
            it.copy(
                initialized = false,
                loadingCatalog = false,
                catalogError = null,
                cars = emptyList(),
                selectedCar = null,
                ecus = emptyList(),
                selectedEcuHref = null,
                ecu = null,
                selectedCategory = null,
                availableScreens = emptyList(),
                selectedScreen = null,
                screen = null,
                loadingScreen = false,
                values = emptyMap(),
                inputValues = emptyMap(),
                inputTouched = emptySet(),
                sessionActive = false,
                sessionInfo = null,
                sessionError = null,
                scanning = false,
                scanProgress = 0,
                scanTotal = 0,
                scanResults = emptyList(),
                requestQuery = "",
                requestRows = emptyList(),
                requestTotal = 0,
                requestSearching = false,
                requestResult = null,
                backupRunning = false,
                backupStatus = null,
                backupPlanCount = 0,
                backupPlanEcu = null,
                pendingWrite = null,
                busy = false,
                writing = false,
            )
        }
        detachVirtualEcus()
        catalog.close()
        ensureLoaded()
    }

    fun selectCar(code: String) {
        val car = code.trim().uppercase()
        if (car.isEmpty() || _state.value.selectedCar == car) return
        stopSessionInternal("Car selection changed")
        cancelPendingBackup()
        selectedDefinition = null
        requestSeq++
        _state.update {
            it.copy(
                selectedCar = car, ecus = emptyList(), selectedEcuHref = null, ecu = null,
                selectedCategory = null, availableScreens = emptyList(), selectedScreen = null,
                screen = null, values = emptyMap(), inputValues = emptyMap(), inputTouched = emptySet(),
                scanResults = emptyList(),
                requestQuery = "", requestRows = emptyList(), requestTotal = 0, requestSearching = false,
                requestResult = null,
            )
        }
        scope.launch {
            val ecus = withContext(Dispatchers.IO) { runCatching { catalog.listEcus(car) }.getOrDefault(emptyList()) }
            _state.update { if (it.selectedCar == car) it.copy(ecus = ecus) else it }
        }
    }

    fun selectEcu(href: String) {
        stopSessionInternal("ECU selection changed")
        cancelPendingBackup()
        selectedDefinition = null
        requestSeq++
        screenGeneration++
        pendingButton = null
        _state.update {
            it.copy(
                selectedEcuHref = href,
                ecu = null,
                requestQuery = "", requestRows = emptyList(), requestTotal = 0, requestSearching = false,
                requestResult = null,
                selectedCategory = null,
                availableScreens = emptyList(),
                selectedScreen = null,
                screen = null,
                values = emptyMap(),
                inputValues = emptyMap(),
                inputTouched = emptySet(),
                pendingWrite = null,
                sessionError = null,
            )
        }
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { runCatching { catalog.loadEcu(href) } }
            loaded.onSuccess { ecu ->
                selectedDefinition = ecu.definition
                val category = ecu.info.layout.categories.firstOrNull { it.screens.isNotEmpty() }
                val screenName = category?.screens?.firstOrNull()
                _state.update {
                    if (it.selectedEcuHref != href) it
                    else it.copy(
                        ecu = ecu.info,
                        selectedCategory = category?.name,
                        availableScreens = if (category == null) emptyList() else ecu.info.layout.screens.filter { summary -> summary.name in category.screens },
                        selectedScreen = screenName,
                    )
                }
                updateRequestRows("")
                if (screenName != null) loadScreen(href, screenName)
            }.onFailure { error ->
                log("error", "Cannot load ECU: ${error.message}")
                selectedDefinition = null
                _state.update { if (it.selectedEcuHref == href) it.copy(ecu = null, sessionError = error.message) else it }
            }
        }
    }

    fun setRequestQuery(query: String) {
        _state.update { it.copy(requestQuery = query) }
        updateRequestRows(query)
    }

    private fun updateRequestRows(query: String) {
        val definition = selectedDefinition
        val href = _state.value.selectedEcuHref
        val seq = ++requestSeq
        if (definition == null || href == null) {
            _state.update { it.copy(requestRows = emptyList(), requestTotal = 0, requestSearching = false) }
            return
        }
        _state.update { it.copy(requestSearching = true) }
        scope.launch {
            val filtered = withContext(Dispatchers.IO) {
                val needle = query.trim().lowercase()
                val requests = if (needle.isEmpty()) definition.requests else definition.requests.filter { request ->
                    request.name.lowercase().contains(needle) ||
                        request.sentBytes.lowercase().replace(" ", "").contains(needle)
                }
                requests.take(40).map { request ->
                    Ddt4allRequestSummary(
                        name = request.name,
                        sentBytes = request.sentBytes.uppercase(),
                        readCount = request.receiveItems.size,
                        writeCount = request.sendItems.size,
                        manualSend = request.manualSend,
                    )
                } to requests.size
            }
            if (seq != requestSeq || _state.value.selectedEcuHref != href) return@launch
            _state.update {
                it.copy(
                    requestRows = filtered.first,
                    requestTotal = filtered.second,
                    requestSearching = false,
                )
            }
        }
    }

    fun sendRequestRead(name: String) {
        val definition = selectedDefinition
        if (definition == null) return
        if (!_state.value.sessionActive) {
            log("warn", "Start a DDT4all session before sending requests.")
            return
        }
        val request = definition.requests.firstOrNull { it.name == name } ?: return
        if (request.sendItems.isNotEmpty()) {
            log("warn", "${request.name} needs input values; use its layout screen instead.")
            return
        }
        scope.launch {
            operationMutex.withLock {
                val uds = activeUds ?: run {
                    log("warn", "Start a DDT4all session before sending requests.")
                    return@withLock
                }
                val options = activeOptions ?: return@withLock
                val pdu = runCatching {
                    Ddt4allCodec.buildRequestPdu(request, emptyMap(), definition.data, activeEndian)
                }.getOrElse { error ->
                    _state.update { it.copy(requestResult = "${request.name}: ${error.message}") }
                    log("error", "${request.name}: ${error.message}")
                    return@withLock
                }
                try {
                    val response = uds.rawRequest(activeTxId, activeRxId, pdu, options.copy(timeoutMs = 2500))
                    val values = Ddt4allCodec.decodeRequestResponse(request, response.toHex(), definition.data, activeEndian)
                    val lines = values.entries.joinToString("\n") { (dataName, value) ->
                        "$dataName: ${if (value.valid) value.display ?: "—" else "—"}${if (value.unit.isNotBlank()) " ${value.unit}" else ""}"
                    }
                    val result = buildString {
                        appendLine("${request.name} · ${pdu.toHex()}")
                        appendLine("Response: ${response.toHex()}")
                        if (lines.isNotBlank()) append(lines)
                    }.trimEnd()
                    _state.update { it.copy(requestResult = result) }
                    log("ok", "${request.name}: ${pdu.toHex()} → ${response.toHex()}")
                } catch (e: IsoTpNegativeResponseException) {
                    val result = "${request.name} · ${pdu.toHex()}\nNegative response: ${e.rawPdu.toHex()} · ${e.message}"
                    _state.update { it.copy(requestResult = result) }
                    log("warn", "${request.name}: ${e.message}")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.update { it.copy(requestResult = "${request.name}: ${e.message}") }
                    log("error", "${request.name}: ${e.message}")
                }
            }
        }
    }

    fun selectCategory(categoryName: String) {
        val ecu = _state.value.ecu ?: return
        val category = ecu.layout.categories.firstOrNull { it.name == categoryName } ?: return
        _state.update {
            it.copy(
                selectedCategory = category.name,
                availableScreens = ecu.layout.screens.filter { summary -> summary.name in category.screens },
                selectedScreen = category.screens.firstOrNull(),
            )
        }
        val screen = category.screens.firstOrNull()
        if (screen != null) _state.value.ecu?.href?.let { loadScreen(it, screen) }
    }

    fun selectScreen(screenName: String) {
        val href = _state.value.ecu?.href ?: return
        loadScreen(href, screenName)
    }

    private fun loadScreen(href: String, screenName: String) {
        val generation = ++screenGeneration
        screenChangeSeq++
        pendingButton = null
        _state.update {
            it.copy(loadingScreen = true, selectedScreen = screenName, screen = null, values = emptyMap(), inputValues = emptyMap(), inputTouched = emptySet(), pendingWrite = null)
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { catalog.getScreen(href, screenName) } }
            result.onSuccess { screen ->
                if (generation != screenGeneration || _state.value.selectedEcuHref != href) return@onSuccess
                _state.update {
                    it.copy(
                        loadingScreen = false,
                        selectedScreen = screen.name,
                        screen = screen,
                        values = emptyMap(),
                        inputValues = emptyMap(),
                        inputTouched = emptySet(),
                    )
                }
            }.onFailure { error ->
                if (generation != screenGeneration) return@onFailure
                _state.update { it.copy(loadingScreen = false, screen = null) }
                log("error", "Cannot load layout: ${error.message}")
            }
            restartAutoRefresh()
        }
    }

    fun setProtocol(protocol: Ddt4allProtocol) {
        if (_state.value.protocol == protocol) return
        stopSessionInternal("Protocol changed")
        _state.update { it.copy(protocol = protocol) }
    }

    fun setAutoRefresh(enabled: Boolean) {
        _state.update { it.copy(autoRefresh = enabled) }
        restartAutoRefresh()
    }

    fun setRefreshMs(ms: Int) {
        _state.update { it.copy(refreshMs = ms.coerceIn(100, 5000)) }
        restartAutoRefresh()
    }

    fun startSession() {
        if (_state.value.sessionActive) return
        scope.launch {
            operationMutex.withLock {
                val info = _state.value.ecu ?: run {
                    log("warn", "Select an ECU first.")
                    return@withLock
                }
                val link = linkProvider() ?: run {
                    log("error", "No CAN adapter session. Connect and start an adapter first.")
                    return@withLock
                }
                if (!link.status.value.streaming) {
                    log("error", "The CAN bus is not streaming. Start the adapter first.")
                    return@withLock
                }
                if (!info.supported || info.txId == null || info.rxId == null) {
                    log("error", "This ECU definition is not usable over CAN.")
                    return@withLock
                }
                if (_state.value.protocol == Ddt4allProtocol.CANFD && !fdEnabledProvider()) {
                    log("error", "CAN-FD is selected, but the adapter was started without CAN-FD.")
                    return@withLock
                }
                try {
                    withContext(Dispatchers.IO) { ensureVirtualEcus(link) }
                    val options = optionsFor(info, _state.value.protocol, 5000)
                    val iso = Ddt4allIsoTp(link, scope)
                    val uds = Ddt4allUdsClient(iso)
                    val command = info.sessionCommandHex?.let { hexToBytesOrNull(it) } ?: byteArrayOf(0x10, 0xC0.toByte())
                    uds.rawRequest(info.txId, info.rxId, command, options)
                    activeLink = link
                    activeIso = iso
                    activeUds = uds
                    activeOptions = options
                    activeTxId = info.txId
                    activeRxId = info.rxId
                    activeEndian = info.endian
                    _state.update {
                        it.copy(
                            sessionActive = true,
                            sessionInfo = "${info.ecuname} · ${info.txIdHex} → ${info.rxIdHex} · ${_state.value.protocol.label}",
                            sessionError = null,
                        )
                    }
                    log("ok", "Session started: ${info.ecuname}")
                    startKeepalive()
                    restartAutoRefresh()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.update { it.copy(sessionActive = false, sessionInfo = null, sessionError = e.message) }
                    log("error", "Cannot start DDT4all session: ${e.message}")
                }
            }
        }
    }

    fun stopSession() {
        stopSessionInternal("Session stopped by user")
    }

    private fun stopSessionInternal(reason: String) {
        val wasActive = _state.value.sessionActive
        cancelPendingBackup()
        if (_state.value.backupRunning) {
            backupCancelled = true
            backupJob?.cancel()
            backupJob = null
            _state.update { it.copy(backupRunning = false, backupStatus = "Backup cancelled") }
        }
        sessionKeepaliveJob?.cancel()
        sessionKeepaliveJob = null
        autoRefreshJob?.cancel()
        autoRefreshJob = null
        activeUds = null
        activeIso = null
        activeLink = null
        activeOptions = null
        _state.update { it.copy(sessionActive = false, sessionInfo = null, pendingWrite = null, busy = false, writing = false) }
        pendingButton = null
        if (wasActive) log("info", reason)
    }

    private fun startKeepalive() {
        sessionKeepaliveJob?.cancel()
        val info = _state.value.ecu ?: return
        val uds = activeUds ?: return
        val options = activeOptions ?: return
        sessionKeepaliveJob = scope.launch {
            while (isActive) {
                delay(2000)
                if (!_state.value.sessionActive) break
                operationMutex.withLock {
                    if (!_state.value.sessionActive) return@withLock
                    val link = linkProvider()
                    if (link == null || !link.status.value.streaming) {
                        stopSessionInternal("Connection lost")
                        return@withLock
                    }
                    runCatching {
                        uds.testerPresent(info.txId!!, info.rxId!!, false, options.copy(timeoutMs = 1200))
                    }.onFailure { e ->
                        _state.update { it.copy(sessionError = e.message) }
                        log("warn", "TesterPresent failed: ${e.message}")
                    }
                }
            }
        }
    }

    private fun restartAutoRefresh() {
        autoRefreshJob?.cancel()
        autoRefreshJob = null
        val current = _state.value
        if (!current.sessionActive || current.screen == null || !current.autoRefresh) return
        val generation = screenGeneration
        autoRefreshJob = scope.launch {
            while (isActive) {
                delay(_state.value.refreshMs.toLong())
                if (!_state.value.sessionActive || !_state.value.autoRefresh || generation != screenGeneration) break
                if (!_state.value.writing && !_state.value.backupRunning) refreshOnce(false)
            }
        }
    }

    fun refresh() {
        scope.launch { refreshOnce(true) }
    }

    private suspend fun refreshOnce(manual: Boolean) {
        operationMutex.withLock {
            val before = _state.value
            val info = before.ecu ?: return@withLock
            val screen = before.screen ?: run {
                if (manual) log("warn", "No link layout loaded.")
                return@withLock
            }
            val uds = activeUds ?: run {
                if (manual) log("warn", "Start a diagnostic session before reading values.")
                return@withLock
            }
            val options = activeOptions ?: return@withLock
            val link = linkProvider()
            if (link == null || !link.status.value.streaming || !_state.value.sessionActive) {
                if (_state.value.sessionActive) stopSessionInternal("Connection lost")
                if (manual) log("warn", "The CAN bus is not streaming.")
                return@withLock
            }
            val generation = screenGeneration
            if (manual) _state.update { it.copy(busy = true) }
            try {
                val requestNames = linkedSetOf<String>()
                for (display in screen.displays) {
                    val request = screen.resolveRequest(display.request) ?: continue
                    if (request.manualSend) continue
                    if (request.receiveItems.isNotEmpty()) requestNames.add(request.name)
                }
                if (requestNames.isEmpty()) {
                    if (manual) log("info", "This screen has no readable display requests.")
                    return@withLock
                }
                val results = linkedMapOf<Ddt4allValueKey, Ddt4allValueResult>()
                var failed = 0
                for (requestName in requestNames) {
                    val request = screen.resolveRequest(requestName) ?: continue
                    val pdu = Ddt4allCodec.buildRequestPdu(request, emptyMap(), screen.data, activeEndian)
                    try {
                        val response = uds.rawRequest(activeTxId, activeRxId, pdu, options.copy(timeoutMs = 2500))
                        val values = Ddt4allCodec.decodeRequestResponse(request, response.toHex(), screen.data, activeEndian)
                        for ((dataName, value) in values) {
                            results[Ddt4allValueKey(request.name, dataName)] = value
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed++
                        for (dataName in request.receiveItems.keys) {
                            results[Ddt4allValueKey(request.name, dataName)] = Ddt4allValueResult(false, error = e.message)
                        }
                        if (manual) log("error", "$requestName: ${e.message}")
                    }
                }
                if (generation != screenGeneration) return@withLock
                val inputValues = _state.value.inputValues.toMutableMap()
                val touched = _state.value.inputTouched
                for (display in screen.displays) {
                    if (display.text in touched) continue
                    val value = screen.resolveValue(results, display)
                    if (value?.valid == true && value.display != null) {
                        inputValues[display.text] = value.display
                    }
                }
                _state.update {
                    it.copy(
                        values = results,
                        inputValues = inputValues,
                        lastRefreshAtEpochMs = System.currentTimeMillis(),
                        busy = false,
                        sessionError = if (failed > 0) "$failed request(s) failed" else null,
                    )
                }
                if (manual) {
                    log(
                        if (failed == 0) "ok" else "warn",
                        "Read ${requestNames.size} request(s)" + if (failed > 0) " · $failed failed" else "",
                    )
                }
            } finally {
                if (manual) _state.update { it.copy(busy = false) }
            }
        }
    }

    fun loadGraphic(name: String): ByteArray? =
        runCatching { catalog.readGraphic(name) }.getOrNull()

    fun setInput(dataName: String, value: String) {
        _state.update {
            it.copy(
                inputValues = it.inputValues + (dataName to value),
                inputTouched = it.inputTouched + dataName,
            )
        }
    }

    fun requestButton(buttonIndex: Int) {
        val current = _state.value
        val screen = current.screen ?: return
        val button = screen.buttons.getOrNull(buttonIndex) ?: return
        val requests = button.send.mapNotNull { screen.resolveRequest(it.requestName) }
        if (requests.isEmpty()) {
            log("warn", "Button \"${button.text}\" has no request attached.")
            return
        }
        val unsafe = requests.filter { request ->
            val sid = request.sentBytes.take(2).toIntOrNull(16)
            sid != null && sid !in SAFE_SIDS
        }
        if (unsafe.isNotEmpty()) {
            pendingButton = PendingButton(
                href = current.ecu?.href.orEmpty(),
                screenName = screen.name,
                buttonIndex = buttonIndex,
                title = button.text,
                requestNames = unsafe.map { "${it.name} [${it.sentBytes}]" },
                messages = button.messages,
            )
            _state.update {
                it.copy(
                    pendingWrite = Ddt4allPendingWrite(
                        title = button.text,
                        requests = unsafe.map { "${it.name} [${it.sentBytes}]" },
                        messages = button.messages,
                    )
                )
            }
        } else {
            executeButton(buttonIndex)
        }
    }

    fun confirmPendingWrite() {
        val pending = pendingButton ?: return
        pendingButton = null
        _state.update { it.copy(pendingWrite = null) }
        executeButton(pending.buttonIndex)
    }

    fun cancelPendingWrite() {
        pendingButton = null
        _state.update { it.copy(pendingWrite = null) }
    }

    private fun executeButton(buttonIndex: Int) {
        scope.launch {
            operationMutex.withLock {
                val current = _state.value
                val screen = current.screen ?: return@withLock
                val button = screen.buttons.getOrNull(buttonIndex) ?: return@withLock
                val uds = activeUds ?: run {
                    log("warn", "Start a diagnostic session before sending requests.")
                    return@withLock
                }
                val options = activeOptions ?: return@withLock
                val info = current.ecu ?: return@withLock
                val generation = screenGeneration
                _state.update { it.copy(writing = true) }
                val results = current.values.toMutableMap()
                try {
                    for (send in button.send) {
                        val request = screen.resolveRequest(send.requestName) ?: run {
                            log("error", "Button request not found: ${send.requestName}")
                            continue
                        }
                        if (generation != screenGeneration) return@withLock
                        if (send.delayMs > 0) delay(send.delayMs.toLong().coerceAtMost(10_000))
                        val inputValues = request.sendItems.keys.mapNotNull { name ->
                            current.inputValues[name]?.let { name to it }
                        }.toMap()
                        val pdu = try {
                            Ddt4allCodec.buildRequestPdu(request, inputValues, screen.data, activeEndian)
                        } catch (e: Exception) {
                            log("error", "${request.name}: ${e.message}")
                            continue
                        }
                        try {
                            val response = uds.rawRequest(info.txId!!, info.rxId!!, pdu, options.copy(timeoutMs = 5000))
                            val values = Ddt4allCodec.decodeRequestResponse(request, response.toHex(), screen.data, activeEndian)
                            for ((dataName, value) in values) results[Ddt4allValueKey(request.name, dataName)] = value
                            log("ok", "${request.name}: sent ${pdu.toHex()}${if (response.isNotEmpty()) " → ${response.toHex()}" else ""}")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            log("error", "${request.name}: ${e.message}")
                        }
                    }
                    if (generation == screenGeneration) _state.update { it.copy(values = results) }
                } finally {
                    _state.update { it.copy(writing = false) }
                }
            }
            refreshOnce(true)
        }
    }

    fun scan() {
        if (_state.value.scanning) return
        if (_state.value.sessionActive) {
            log("warn", "Stop the DDT4all session before scanning the bus.")
            return
        }
        val car = _state.value.selectedCar ?: return
        scanCancelled = false
        scanJob = scope.launch {
            operationMutex.withLock {
                val link = linkProvider() ?: run {
                    log("error", "No CAN adapter session. Connect and start an adapter first.")
                    return@withLock
                }
                if (!link.status.value.streaming) {
                    log("error", "The CAN bus is not streaming. Start the adapter first.")
                    return@withLock
                }
                if (_state.value.protocol == Ddt4allProtocol.CANFD && !fdEnabledProvider()) {
                    log("error", "CAN-FD is selected, but the adapter was started without CAN-FD.")
                    return@withLock
                }
                val targets = withContext(Dispatchers.IO) {
                    runCatching {
                        ensureVirtualEcus(link)
                        catalog.listScanTargets(car)
                    }.getOrNull()
                } ?: run {
                    log("error", "Cannot build the scan target list.")
                    return@withLock
                }
                _state.update {
                    it.copy(
                        scanning = true,
                        scanProgress = 0,
                        scanTotal = targets.targets.size,
                        scanResults = emptyList(),
                    )
                }
                log("info", "Scanning ${targets.targets.size} CAN address pair(s) for $car")
                if (virtualEcus.isNotEmpty()) delay(250)
                val iso = Ddt4allIsoTp(link, scope)
                val uds = Ddt4allUdsClient(iso)
                val protocol = _state.value.protocol
                val virtualAddresses = virtualEcus.map { it.rxId to it.txId }.toSet()
                try {
                    var index = 0
                    for (target in targets.targets) {
                        if (scanCancelled) break
                        val options = scanOptions(target, protocol)
                        val started = SystemClock.elapsedRealtime()
                        val responded = try {
                            uds.testerPresent(target.txId, target.rxId, false, options)
                            true
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            false
                        }
                        if (!responded && virtualAddresses.contains(target.txId to target.rxId)) {
                            log("warn", "Virtual ECU did not respond at 0x${target.txId.toString(16).uppercase()} → 0x${target.rxId.toString(16).uppercase()}")
                        }
                        val elapsed = SystemClock.elapsedRealtime() - started
                        val virtual = virtualAddresses.contains(target.txId to target.rxId)
                        if (responded) {
                            if (virtual) log("info", "Virtual ECU responded at 0x${target.txId.toString(16).uppercase()} → 0x${target.rxId.toString(16).uppercase()}")
                            val identification = identifyTarget(uds, target, protocol)
                            val identity = identification.identity
                            val matches = target.ecus.map { ecu ->
                                val result = catalog.matchEcuIdentity(ecu.href, identity, car)
                                when {
                                    result.exact.isNotEmpty() -> Ddt4allScanMatch(ecu.href, ecu.ecuname, "exact", 0)
                                    result.approximate != null -> Ddt4allScanMatch(ecu.href, ecu.ecuname, "approximate", result.approximateScore)
                                    else -> Ddt4allScanMatch(ecu.href, ecu.ecuname, "none", null)
                                }
                            }.sortedWith(compareBy<Ddt4allScanMatch> { fitOrder(it.kind) }.thenBy { it.ecuname.lowercase() })
                            val row = Ddt4allScanRow(
                                target = target,
                                responded = true,
                                virtual = virtual,
                                identity = identity,
                                matches = matches,
                                error = identification.error,
                                elapsedMs = elapsed,
                            )
                            _state.update { it.copy(scanResults = it.scanResults + row) }
                        }
                        index++
                        _state.update { it.copy(scanProgress = index) }
                    }
                } catch (e: CancellationException) {
                    // Cancelled from the scan button.
                } catch (e: Exception) {
                    log("error", "Scan failed: ${e.message}")
                } finally {
                    _state.update { it.copy(scanning = false) }
                    log("info", if (scanCancelled) "Scan cancelled" else "Scan complete")
                }
            }
        }
    }

    fun cancelScan() {
        scanCancelled = true
        scanJob?.cancel()
        _state.update { it.copy(scanning = false) }
    }

    private data class IdentifyAttempt(
        val identity: Ddt4allIdentity? = null,
        val error: String? = null,
    )

    /**
     * Mirrors the desktop/JS identification sequence: UDS 10 03 + four DIDs,
     * always returning to the default session before trying the legacy
     * 10 C0 / 21 80 path. The old implementation only sent 10 01 when all
     * four DIDs parsed successfully, leaving partially supported ECUs in the
     * extended session and making the legacy fallback fail.
     */
    private suspend fun identifyTarget(
        uds: Ddt4allUdsClient,
        target: Ddt4allScanTarget,
        protocol: Ddt4allProtocol,
    ): IdentifyAttempt {
        val options = scanOptions(target, protocol).copy(timeoutMs = 1500)
        var udsError: String? = null
        var parsed: Ddt4allIdentity? = null
        try {
            uds.rawRequest(target.txId, target.rxId, byteArrayOf(0x10, 0x03), options)
            val diag = uds.rawRequest(target.txId, target.rxId, byteArrayOf(0x22, 0xF1.toByte(), 0xA0.toByte()), options)
            val supplier = uds.rawRequest(target.txId, target.rxId, byteArrayOf(0x22, 0xF1.toByte(), 0x8A.toByte()), options)
            val soft = uds.rawRequest(target.txId, target.rxId, byteArrayOf(0x22, 0xF1.toByte(), 0x94.toByte()), options)
            val version = uds.rawRequest(target.txId, target.rxId, byteArrayOf(0x22, 0xF1.toByte(), 0x95.toByte()), options)
            parsed = Ddt4allIdentityMatcher.parseUds(diag, supplier, soft, version)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            udsError = e.message
        } finally {
            // Same behavior as the JS scan-identify finally block: return to
            // default before the legacy fallback, even if a DID failed.
            runCatching { uds.rawRequest(target.txId, target.rxId, byteArrayOf(0x10, 0x01), options) }
        }
        if (parsed != null) return IdentifyAttempt(identity = parsed)

        var legacyError: String? = null
        runCatching {
            uds.rawRequest(target.txId, target.rxId, byteArrayOf(0x10, 0xC0.toByte()), options)
        }.onFailure { legacyError = it.message }
        val legacy = try {
            uds.rawRequest(target.txId, target.rxId, byteArrayOf(0x21, 0x80.toByte()), options)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (legacyError == null) legacyError = e.message
            null
        } finally {
            runCatching { uds.rawRequest(target.txId, target.rxId, byteArrayOf(0x10, 0x81.toByte()), options) }
        }
        val parsedLegacy = Ddt4allIdentityMatcher.parseLegacy(legacy)
        if (parsedLegacy != null) return IdentifyAttempt(identity = parsedLegacy)
        return IdentifyAttempt(error = udsError ?: legacyError)
    }

    private fun fitOrder(kind: String): Int = when (kind) {
        "exact" -> 0
        "approximate" -> 1
        else -> 2
    }

    private fun scanOptions(target: Ddt4allScanTarget, protocol: Ddt4allProtocol): IsoTpOptions {
        val fd = protocol == Ddt4allProtocol.CANFD
        return IsoTpOptions(
            fdf = fd,
            brs = fd,
            txDl = if (fd) 64 else 8,
            ext = target.ext,
            padByte = 0x00,
            timeoutMs = 300,
            nBsMs = 700,
        )
    }

    private fun optionsFor(ecu: Ddt4allEcuInfo, protocol: Ddt4allProtocol, timeoutMs: Int): IsoTpOptions {
        val fd = protocol == Ddt4allProtocol.CANFD
        return IsoTpOptions(
            fdf = fd,
            brs = fd,
            txDl = if (fd) 64 else 8,
            ext = ecu.ext,
            padByte = 0x00,
            timeoutMs = timeoutMs,
            nBsMs = 1000,
        )
    }

    private suspend fun ensureVirtualEcus(link: DiagnosticsCanLink) {
        val virtual = link as? VirtualCanSession ?: run {
            detachVirtualEcus()
            return
        }
        val bus = virtual.bus
        virtualMutex.withLock {
            if (virtualBus === bus && virtualEcus.isNotEmpty()) return
            detachVirtualEcusLocked()
            virtualBus = bus
            val ecus = runCatching { catalog.listEcus("XCB") }.getOrDefault(emptyList())
            for (choice in virtualChoices) {
                val exact = ecus.firstOrNull { it.ecuname.equals(choice.wanted, ignoreCase = true) }
                val match = exact ?: ecus.firstOrNull { choice.pattern.containsMatchIn(it.ecuname) } ?: run {
                    log("warn", "Virtual ECU not found for ${choice.label}")
                    continue
                }
                runCatching {
                    virtualEcus.add(
                        Ddt4allVirtualEcu(
                            bus = bus,
                            catalog = catalog,
                            href = match.href,
                            displayName = "${choice.label} · ${match.ecuname}",
                            identity = catalog.getAutoidents(match.href).lastOrNull(),
                            parentScope = scope,
                        )
                    )
                }.onSuccess {
                    log("info", "Virtual ECU attached: ${choice.label} (${match.ecuname})")
                }.onFailure { error ->
                    log("error", "Virtual ECU attach failed for ${choice.label}: ${error.message}")
                }
            }
        }
    }

    private fun detachVirtualEcus() {
        // Called from the link monitor and from operations; cancelling the
        // nodes is safe from any dispatcher.
        val nodes = synchronized(virtualEcus) { virtualEcus.toList().also { virtualEcus.clear() } }
        nodes.forEach { runCatching { it.destroy() } }
        virtualBus = null
    }

    private fun detachVirtualEcusLocked() {
        virtualEcus.forEach { runCatching { it.destroy() } }
        virtualEcus.clear()
        virtualBus = null
    }

    fun clearScanResults() {
        _state.update { it.copy(scanResults = emptyList(), scanProgress = 0, scanTotal = 0) }
    }

    fun clearLogs() {
        _state.update { it.copy(logs = emptyList()) }
    }

    fun requestBackup() {
        if (_state.value.backupRunning) {
            cancelBackup()
            return
        }
        if (!_state.value.sessionActive) {
            log("warn", "Start a DDT4all session before making a backup.")
            return
        }
        val href = _state.value.ecu?.href ?: return
        val ecuName = _state.value.ecu?.ecuname ?: href
        _state.update { it.copy(backupStatus = "Building backup plan…") }
        scope.launch {
            val plan = withContext(Dispatchers.IO) {
                runCatching { buildBackupPlan(href) }
            }
            plan.onSuccess { built ->
                if (built.items.isEmpty()) {
                    _state.update { it.copy(backupStatus = "No read-only requests are available") }
                    log("warn", "No read-only requests are available for $ecuName")
                    return@onSuccess
                }
                pendingBackupPlan = built
                _state.update {
                    it.copy(
                        backupPlanCount = built.items.size,
                        backupPlanEcu = built.definition.ecuname.ifBlank { ecuName },
                        backupStatus = null,
                    )
                }
            }.onFailure { error ->
                _state.update { it.copy(backupStatus = "Backup plan failed: ${error.message}") }
                log("error", "Cannot build backup plan: ${error.message}")
            }
        }
    }

    fun confirmBackup() {
        val plan = pendingBackupPlan ?: return
        pendingBackupPlan = null
        if (!_state.value.sessionActive) {
            _state.update { it.copy(backupPlanCount = 0, backupPlanEcu = null) }
            log("warn", "The diagnostic session ended before the backup started.")
            return
        }
        backupCancelled = false
        _state.update {
            it.copy(
                backupPlanCount = 0,
                backupPlanEcu = null,
                backupRunning = true,
                backupStatus = "Backup 0/${plan.items.size}",
            )
        }
        backupJob = scope.launch { runBackup(plan) }
    }

    fun cancelBackupRequest() {
        pendingBackupPlan = null
        _state.update { it.copy(backupPlanCount = 0, backupPlanEcu = null) }
    }

    fun cancelBackup() {
        if (!_state.value.backupRunning) return
        backupCancelled = true
        _state.update { it.copy(backupStatus = "Cancelling backup…") }
        log("info", "Cancelling ECU backup")
    }

    private fun cancelPendingBackup() {
        pendingBackupPlan = null
        _state.update { it.copy(backupPlanCount = 0, backupPlanEcu = null) }
    }

    private fun buildBackupPlan(href: String): BackupPlan {
        val definition = catalog.getDefinition(href)
        val unique = linkedMapOf<String, BackupItem>()
        for (request in definition.requests) {
            val sent = request.sentBytes.uppercase().filter { it in '0'..'9' || it in 'A'..'F' }
            if (sent.length < 2) continue
            val service = sent.take(2)
            if (service !in BACKUP_READ_SERVICES) continue
            if (service == "19" && !sent.startsWith("1902")) continue
            val existing = unique[sent]
            if (existing != null) {
                if (request.name !in existing.aliases) existing.aliases.add(request.name)
            } else {
                unique[sent] = BackupItem(request, sent, mutableListOf(request.name))
            }
        }
        return BackupPlan(
            definition = definition,
            items = unique.values.sortedBy { it.sentHex },
        )
    }

    private suspend fun runBackup(plan: BackupPlan) {
        val startedAt = Date()
        val definition = plan.definition
        val endian = definition.endian
        val collected = mutableListOf<BackupRecord>()
        var okCount = 0
        var failedCount = 0
        var noResponseCount = 0
        var aborted = false
        val total = plan.items.size
        val protocol = if (activeOptions?.fdf == true) "canfd" else "can"
        val txIdHex = activeTxId.takeIf { it > 0 }?.let { "0x${it.toString(16).uppercase()}" }
        val rxIdHex = activeRxId.takeIf { it > 0 }?.let { "0x${it.toString(16).uppercase()}" }
        try {
            for ((index, item) in plan.items.withIndex()) {
                if (backupCancelled || !_state.value.sessionActive) {
                    aborted = true
                    break
                }
                val pduResult = runCatching {
                    Ddt4allCodec.buildRequestPdu(item.request, emptyMap(), definition.data, endian)
                }
                if (pduResult.isFailure) {
                    failedCount++
                    collected.add(
                        BackupRecord(
                            item = item,
                            sentHex = item.sentHex,
                            responseHex = "",
                            ok = false,
                            noResponse = false,
                            elapsedMs = 0,
                            error = pduResult.exceptionOrNull()?.message,
                            errorName = "buildRequest",
                            nrc = null,
                            nrcName = null,
                            values = emptyMap(),
                        )
                    )
                } else {
                    val pdu = pduResult.getOrThrow()
                    val started = SystemClock.elapsedRealtime()
                    var responseHex = ""
                    var ok = false
                    var noResponse = false
                    var error: String? = null
                    var errorName: String? = null
                    var nrc: Int? = null
                    var nrcName: String? = null
                    operationMutex.withLock {
                        val uds = activeUds
                        val options = activeOptions
                        if (uds == null || options == null || !_state.value.sessionActive) {
                            error = "The diagnostic session ended"
                            errorName = "sessionEnded"
                            noResponse = true
                        } else {
                            try {
                                val response = uds.rawRequest(activeTxId, activeRxId, pdu, options.copy(timeoutMs = 350))
                                responseHex = response.toHex()
                                ok = true
                            } catch (e: IsoTpNegativeResponseException) {
                                responseHex = e.rawPdu.toHex()
                                nrc = e.nrc
                                nrcName = e.nrcName
                                error = e.message
                                errorName = "negativeResponse"
                            } catch (e: IsoTpException) {
                                error = e.message
                                errorName = "isoTp"
                                noResponse = e.message?.contains("timeout", ignoreCase = true) == true
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = e.message
                                errorName = "transport"
                            }
                        }
                    }
                    val elapsed = SystemClock.elapsedRealtime() - started
                    val values = if (ok && responseHex.isNotEmpty()) {
                        runCatching {
                            Ddt4allCodec.decodeRequestResponse(item.request, responseHex, definition.data, endian)
                        }.getOrDefault(emptyMap())
                    } else {
                        emptyMap()
                    }
                    if (ok) okCount++ else failedCount++
                    if (noResponse) noResponseCount++
                    collected.add(
                        BackupRecord(
                            item = item,
                            sentHex = pdu.toHex(),
                            responseHex = responseHex,
                            ok = ok,
                            noResponse = noResponse,
                            elapsedMs = elapsed,
                            error = error,
                            errorName = errorName,
                            nrc = nrc,
                            nrcName = nrcName,
                            values = values,
                        )
                    )
                }
                if ((index + 1) % 4 == 0 || index == total - 1) {
                    _state.update {
                        it.copy(
                            backupStatus = "Backup ${collected.size}/$total · $okCount ok · $failedCount failed",
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            aborted = true
            throw e
        } catch (e: Exception) {
            aborted = true
            log("error", "ECU backup stopped: ${e.message}")
        } finally {
            if (collected.isNotEmpty()) {
                saveBackup(plan, collected, startedAt, aborted, okCount, failedCount, noResponseCount, protocol, txIdHex, rxIdHex)
            } else {
                _state.update { it.copy(backupRunning = false, backupStatus = "Backup stopped") }
            }
            backupJob = null
            backupCancelled = false
        }
    }

    private suspend fun saveBackup(
        plan: BackupPlan,
        collected: List<BackupRecord>,
        startedAt: Date,
        aborted: Boolean,
        okCount: Int,
        failedCount: Int,
        noResponseCount: Int,
        protocol: String,
        txIdHex: String?,
        rxIdHex: String?,
    ) {
        val backup = JSONObject()
        backup.put("schema", "xcb.ecu-backup")
        backup.put("version", 1)
        backup.put("createdAt", startedAt.toInstant().toString())
        backup.put("completed", !aborted && collected.size == plan.items.size)
        backup.put("aborted", aborted)
        backup.put("project", _state.value.selectedCar.orEmpty())
        backup.put("href", _state.value.ecu?.href.orEmpty())
        backup.put("ecuname", plan.definition.ecuname)
        backup.put("protocol", protocol)
        backup.put("txIdHex", txIdHex)
        backup.put("rxIdHex", rxIdHex)
        backup.put("session", _state.value.sessionInfo)
        backup.put("plan", JSONObject().apply {
            put("totalDefinitionRequests", plan.definition.requests.size)
            put("uniqueReadRequests", plan.items.size)
        })
        backup.put("progress", JSONObject().apply {
            put("processed", collected.size)
            put("ok", okCount)
            put("failed", failedCount)
            put("noResponse", noResponseCount)
        })
        val requestsJson = JSONArray()
        for (record in collected) {
            val item = JSONObject()
            item.put("name", record.item.request.name)
            item.put("aliases", JSONArray(record.item.aliases))
            item.put("sentHex", record.sentHex)
            item.put("responseHex", record.responseHex)
            item.put("ok", record.ok)
            item.put("noResponse", record.noResponse)
            item.put("elapsedMs", record.elapsedMs)
            item.put("error", record.error)
            item.put("errorName", record.errorName)
            item.put("nrc", record.nrc)
            item.put("nrcName", record.nrcName)
            val valuesJson = JSONObject()
            for ((name, value) in record.values) {
                valuesJson.put(name, JSONObject().apply {
                    put("valid", value.valid)
                    put("display", value.display)
                    put("unit", value.unit)
                    put("rawHex", value.rawHex)
                    put("matchedList", value.matchedList)
                    put("error", value.error)
                })
            }
            item.put("values", valuesJson)
            requestsJson.put(item)
        }
        backup.put("requests", requestsJson)
        val pyren = collected
            .filter { it.responseHex.isNotEmpty() }
            .joinToString("\n") { "${it.sentHex}:${it.responseHex}" }
            .let { if (it.isEmpty()) "" else "$it\n" }
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(startedAt)
        val safeEcu = plan.definition.ecuname.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "ecu" }
        val baseName = "${stamp}_$safeEcu"
        try {
            withContext(Dispatchers.IO) {
                backupDir.mkdirs()
                File(backupDir, "$baseName.json").writeText(backup.toString(2))
                if (pyren.isNotEmpty()) File(backupDir, "$baseName.txt").writeText(pyren)
            }
            val names = if (pyren.isNotEmpty()) "$baseName.json, $baseName.txt" else "$baseName.json"
            _state.update {
                it.copy(
                    backupRunning = false,
                    backupStatus = "Saved $names · $okCount ok · $failedCount failed · ${collected.size}/${plan.items.size} processed",
                )
            }
            log(
                "ok",
                "ECU backup saved: $names (${collected.size}/${plan.items.size}, $okCount ok, $failedCount failed)",
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(backupRunning = false, backupStatus = "Backup save failed: ${e.message}") }
            log("error", "Cannot save ECU backup: ${e.message}")
        }
    }

    private fun log(level: String, message: String) {
        _state.update { state ->
            state.copy(
                logs = (state.logs + Ddt4allLogEntry(System.currentTimeMillis(), level, message)).takeLast(100)
            )
        }
    }

    fun close() {
        closing = true
        linkMonitorJob?.cancel()
        sessionKeepaliveJob?.cancel()
        autoRefreshJob?.cancel()
        scanJob?.cancel()
        backupJob?.cancel()
        detachVirtualEcus()
    }

    companion object {
        private val SAFE_SIDS = setOf(
            0x01, 0x02, 0x03, 0x07, 0x09, 0x0A, 0x10, 0x12, 0x14, 0x17, 0x19, 0x1A, 0x21, 0x22, 0x23, 0x33, 0x3E,
        )
        private val BACKUP_READ_SERVICES = setOf("12", "17", "19", "1A", "21", "22", "23")
    }
}
