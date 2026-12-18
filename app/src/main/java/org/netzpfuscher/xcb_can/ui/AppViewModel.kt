package org.netzpfuscher.xcb_can.ui

import android.app.Application
import android.hardware.usb.UsbDevice
import android.net.Uri
import android.hardware.usb.UsbManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.netzpfuscher.xcb_can.XcbApplication
import org.netzpfuscher.xcb_can.core.BatteryConfig
import org.netzpfuscher.xcb_can.core.BatteryMap
import org.netzpfuscher.xcb_can.core.BatterySource
import org.netzpfuscher.xcb_can.core.CanFrame
import org.netzpfuscher.xcb_can.core.CanLimits
import org.netzpfuscher.xcb_can.core.CanTrace
import org.netzpfuscher.xcb_can.core.CandumpCodec
import org.netzpfuscher.xcb_can.core.DbcDatabase
import org.netzpfuscher.xcb_can.core.DbcParser
import org.netzpfuscher.xcb_can.core.E2eAnalyzer
import org.netzpfuscher.xcb_can.core.MessageKey
import org.netzpfuscher.xcb_can.core.SeriesBuilder
import org.netzpfuscher.xcb_can.core.SignalRef
import org.netzpfuscher.xcb_can.core.SignalSeries
import org.netzpfuscher.xcb_can.core.TraceFormat
import org.netzpfuscher.xcb_can.core.TraceLoader
import org.netzpfuscher.xcb_can.core.TraceMarker
import org.netzpfuscher.xcb_can.core.hexToBytesOrNull
import org.netzpfuscher.xcb_can.core.parseCanIdOrNull
import org.netzpfuscher.xcb_can.diagnostics.DiagnosticsAvailability
import org.netzpfuscher.xcb_can.diagnostics.DiagnosticsModule
import org.netzpfuscher.xcb_can.diagnostics.DiagnosticsRuntime
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allController
import org.netzpfuscher.xcb_can.recording.TraceRecorder
import org.netzpfuscher.xcb_can.storage.GitHubDbcUpdater
import org.netzpfuscher.xcb_can.storage.MarkerPresetStore
import org.netzpfuscher.xcb_can.storage.SavedLayout
import org.netzpfuscher.xcb_can.storage.SharedStorage
import org.netzpfuscher.xcb_can.storage.SavedSignalCard
import org.netzpfuscher.xcb_can.storage.SignalCardMode
import org.netzpfuscher.xcb_can.transport.AdapterInfo
import org.netzpfuscher.xcb_can.transport.AdapterKind
import org.netzpfuscher.xcb_can.transport.BusMode
import org.netzpfuscher.xcb_can.transport.CanConfig
import org.netzpfuscher.xcb_can.transport.CanSession
import org.netzpfuscher.xcb_can.transport.SlcanSession
import org.netzpfuscher.xcb_can.transport.VirtualCanSession
import org.netzpfuscher.xcb_can.transport.candlelight.CandlelightSession
import org.netzpfuscher.xcb_can.transport.usb.CdcAcmLink
import org.netzpfuscher.xcb_can.transport.usb.GsUsbTransport
import org.netzpfuscher.xcb_can.transport.usb.UsbPermissionBus
import org.netzpfuscher.xcb_can.transport.usb.UsbSerialSupport

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as XcbApplication
    private val paths = app.paths
    private val recorderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recorder = TraceRecorder(
        workspaceDir = paths.workspace,
        scope = recorderScope,
    )
    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow(
        AppUiState(
            paths = paths.summary(),
            layouts = app.layoutStore.load(),
            markerPresets = app.markerPresetStore.load(),
        )
    )
    val state: StateFlow<AppUiState> = _state.asStateFlow()

    val ddt4allController = Ddt4allController(
        catalog = app.ddt4allCatalog,
        scope = viewModelScope,
        linkProvider = { currentSession },
        fdEnabledProvider = { _state.value.adapter.config.enableFd },
        backupDir = app.paths.backupDir,
    )

    @Volatile
    private var currentSession: CanSession? = null
    private var frameJob: Job? = null
    private var statusJob: Job? = null
    private var traceLoadJob: Job? = null
    private var traceSeriesJob: Job? = null
    private var liveSelectionJob: Job? = null
    private var playbackJob: Job? = null
    private var markerPresetSaveJob: Job? = null

    private val liveLock = Any()
    private val liveRing = ArrayDeque<CanFrame>()
    private val liveRaw = mutableMapOf<SignalRef, ArrayDeque<org.netzpfuscher.xcb_can.core.SeriesPoint>>()
    private val liveLastAt = mutableMapOf<SignalRef, Double>()
    private var liveLatest = mutableMapOf<MessageKey, CanFrame>()
    @Volatile
    private var trackedRefs: List<SignalRef> = emptyList()
    private var liveFrameCount = 0L
    private var liveFdCount = 0L
    private var liveLastPublishNs = 0L
    private var liveRateWindowStartNs = 0L
    private var liveRateStartCount = 0L
    private var liveRate = 0.0
    private var liveTimeSec = 0.0
    @Volatile
    private var liveStartEpochSec = 0.0
    private var liveMarkerCounter = 0

    private var traceLatest: Map<MessageKey, CanFrame> = emptyMap()
    private var usbDevicesById: Map<String, UsbDevice> = emptyMap()
    private var pendingPermissionId: String? = null

    init {
        viewModelScope.launch {
            recorder.status.collect { status ->
                _state.update { it.copy(recording = status) }
            }
        }
        viewModelScope.launch {
            UsbPermissionBus.results.collect { result ->
                if (result.id == pendingPermissionId) {
                    pendingPermissionId = null
                    _state.update { it.copy(adapter = it.adapter.copy(permissionPending = false)) }
                    if (result.granted) {
                        val device = usbDevicesById[result.id]
                        if (device != null) {
                            refreshUsbDevices()
                            launchConnect(device, _state.value.adapter.kind)
                        } else {
                            refreshUsbDevices()
                            connectAdapter()
                        }
                    } else {
                        toast("USB permission was denied", error = true)
                    }
                }
            }
        }
        refreshFiles(loadDefaultDbc = true)
        refreshStorageAccess()
        refreshUsbDevices()
        refreshDiagnostics()
    }

    fun setDestination(destination: Destination) {
        _state.update { it.copy(destination = destination) }
    }

    fun clearToast() {
        _state.update { it.copy(toast = null) }
    }

    private fun toast(message: String, error: Boolean = false) {
        val id = System.nanoTime()
        _state.update { it.copy(toast = UiToast(id, message, error)) }
    }

    fun setSource(source: DataSource) {
        val current = _state.value
        if (source == DataSource.TRACE && current.trace == null) {
            toast("Load a trace file first", error = true)
            return
        }
        stopPlayback()
        _state.update {
            it.copy(
                source = source,
                latestFrames = if (source == DataSource.TRACE) traceLatest else liveLatest.toMap(),
                e2e = emptyMap(),
            )
        }
    }

    fun setChartWindow(seconds: Double?) {
        _state.update { it.copy(chartWindowSec = seconds) }
    }

    fun refreshWorkspace() {
        refreshFiles(loadDefaultDbc = _state.value.dbc == null)
        refreshUsbDevices(true)
        refreshStorageAccess()
        refreshDiagnostics()
    }

    fun onResume() {
        refreshUsbDevices()
        refreshStorageAccess()
    }

    fun refreshStorageAccess() {
        _state.update {
            it.copy(
                directStorageAccess = SharedStorage.hasDirectStorageAccess(app),
                allFilesAccess = SharedStorage.hasAllFilesAccess(app),
            )
        }
    }

    private fun refreshFiles(loadDefaultDbc: Boolean = false) {
        viewModelScope.launch {
            val traces = withContext(Dispatchers.IO) { paths.traceEntries() }
            val dbcs = withContext(Dispatchers.IO) { paths.dbcEntries() }
            val backups = withContext(Dispatchers.IO) { paths.backupEntries() }
            _state.update {
                it.copy(
                    traceFiles = traces,
                    backupFiles = backups,
                    dbcFiles = dbcs,
                    paths = paths.summary(),
                )
            }
            if (loadDefaultDbc && _state.value.dbc == null) {
                val default = paths.defaultDbc()
                if (default != null) loadDbc(default.absolutePath, silent = true)
            }
        }
    }

    private fun refreshTraceFiles() {
        viewModelScope.launch {
            val traces = withContext(Dispatchers.IO) { paths.traceEntries() }
            val backups = withContext(Dispatchers.IO) { paths.backupEntries() }
            _state.update { it.copy(traceFiles = traces, backupFiles = backups) }
        }
    }

    fun downloadDbcFromGitHub() {
        if (_state.value.dbcUpdate.downloading) return
        _state.update { it.copy(dbcUpdate = DbcUpdateUi(downloading = true)) }
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) { GitHubDbcUpdater.download(paths.expectedDbc) }
            }
            result.onSuccess { download ->
                val (files, summary) = withContext(Dispatchers.IO) {
                    paths.dbcEntries() to paths.summary()
                }
                _state.update {
                    it.copy(
                        dbcFiles = files,
                        paths = summary,
                        dbcError = null,
                        dbcUpdate = DbcUpdateUi(
                            lastMessage = "Updated ${download.version.ifBlank { "DBC" }} · " +
                                "${download.messageCount} messages · ${download.signalCount} signals",
                        ),
                    )
                }
                loadDbcNow(paths.expectedDbc, silent = true)
                toast("DBC updated from GitHub (${download.messageCount} messages)")
            }.onFailure { error ->
                val message = error.message ?: error.javaClass.simpleName
                _state.update {
                    it.copy(dbcUpdate = DbcUpdateUi(lastError = "Download failed: $message"))
                }
                toast("DBC download failed: $message", error = true)
            }
        }
    }

    fun importDbcFromUri(uri: Uri) {
        if (_state.value.fileImport.busy) return
        _state.update { it.copy(fileImport = FileTransferUi(busy = true, message = "Copying DBC…")) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = app.contentResolver
                    val display = SharedStorage.displayName(resolver, uri) ?: "imported.dbc"
                    val name = SharedStorage.safeFileName(display, "imported.dbc", ".dbc")
                    val target = File(paths.root, name)
                    val temp = File(paths.root, ".import-${System.nanoTime()}.tmp")
                    try {
                        SharedStorage.copyUriToFile(app, uri, temp)
                        val parsed = DbcParser.parse(temp.readText())
                        val database = parsed.database
                        if (database == null || database.messages.isEmpty()) {
                            error("No DBC messages found in the selected file")
                        }
                        SharedStorage.replaceFile(temp, target)
                        target
                    } finally {
                        temp.delete()
                    }
                }
            }
            result.onSuccess { file ->
                refreshFiles()
                loadDbcNow(file, silent = true)
                _state.update {
                    it.copy(
                        fileImport = FileTransferUi(message = "Imported ${file.name} into app data and loaded it"),
                    )
                }
                toast("DBC imported: ${file.name}")
            }.onFailure { error ->
                val message = error.message ?: error.javaClass.simpleName
                _state.update { it.copy(fileImport = FileTransferUi(error = "DBC import failed: $message")) }
                toast("DBC import failed: $message", error = true)
            }
        }
    }

    /** Import from a file chosen by the in-app direct-storage browser. */
    fun importDbcFromFile(source: File) {
        if (_state.value.fileImport.busy) return
        _state.update { it.copy(fileImport = FileTransferUi(busy = true, message = "Copying DBC…")) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val name = SharedStorage.safeFileName(source.name, "imported.dbc", ".dbc")
                    val target = File(paths.root, name)
                    val temp = File(paths.root, ".import-${System.nanoTime()}.tmp")
                    try {
                        SharedStorage.copyLocalFile(source, temp)
                        val parsed = DbcParser.parse(temp.readText())
                        val database = parsed.database
                        if (database == null || database.messages.isEmpty()) {
                            error("No DBC messages found in the selected file")
                        }
                        SharedStorage.replaceFile(temp, target)
                        target
                    } finally {
                        temp.delete()
                    }
                }
            }
            result.onSuccess { file ->
                refreshFiles()
                loadDbcNow(file, silent = true)
                _state.update {
                    it.copy(fileImport = FileTransferUi(message = "Imported ${file.name} into app data and loaded it"))
                }
                toast("DBC imported: ${file.name}")
            }.onFailure { error ->
                val message = error.message ?: error.javaClass.simpleName
                _state.update { it.copy(fileImport = FileTransferUi(error = "DBC import failed: $message")) }
                toast("DBC import failed: $message", error = true)
            }
        }
    }

    /** Import from a file chosen by the in-app direct-storage browser. */
    fun importEcuArchiveFromFile(source: File) {
        if (_state.value.fileImport.busy) return
        _state.update { it.copy(fileImport = FileTransferUi(busy = true, message = "Copying ecu.zip…")) }
        viewModelScope.launch {
            val temp = File(paths.root, ".ecu-import-${System.nanoTime()}.zip")
            val validated = withContext(Dispatchers.IO) {
                runCatching {
                    SharedStorage.copyLocalFile(source, temp)
                    SharedStorage.validateDdt4allArchive(temp)
                }
            }
            if (validated.isFailure) {
                temp.delete()
                val message = validated.exceptionOrNull()?.message ?: "Unknown error"
                _state.update { it.copy(fileImport = FileTransferUi(error = "ECU archive import failed: $message")) }
                toast("ECU archive import failed: $message", error = true)
                return@launch
            }
            ddt4allController.prepareForArchiveReplace()
            val replaced = withContext(Dispatchers.IO) {
                runCatching { SharedStorage.replaceFile(temp, paths.ecuZip) }
            }
            temp.delete()
            if (replaced.isFailure) {
                ddt4allController.reloadArchive()
                val message = replaced.exceptionOrNull()?.message ?: "Unknown error"
                _state.update { it.copy(fileImport = FileTransferUi(error = "Could not replace ecu.zip: $message")) }
                toast("ECU archive import failed: $message", error = true)
                return@launch
            }
            ddt4allController.reloadArchive()
            refreshFiles()
            refreshDiagnostics()
            val size = paths.ecuZip.length()
            _state.update {
                it.copy(fileImport = FileTransferUi(message = "Imported ecu.zip (${formatBytes(size)}) into app data"))
            }
            toast("ECU archive imported")
        }
    }

    /**
     * Handles "Open with" / Share from a file manager. This path bypasses the
     * head-unit document picker and receives the file manager's own URI grant.
     */
    fun importFileFromUri(uri: Uri, mimeHint: String? = null) {
        val resolver = app.contentResolver
        val name = runCatching { SharedStorage.displayName(resolver, uri) }.getOrNull()
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: ""
        val mime = runCatching { resolver.getType(uri) }.getOrNull() ?: mimeHint.orEmpty()
        val lower = name.lowercase(Locale.US)
        when {
            lower.endsWith(".zip") || mime.contains("zip", ignoreCase = true) -> {
                setDestination(Destination.FILES)
                importEcuArchiveFromUri(uri)
            }
            lower.endsWith(".dbc") || mime.startsWith("text/", ignoreCase = true) -> {
                setDestination(Destination.FILES)
                importDbcFromUri(uri)
            }
            else -> toast("Open a .zip ECU archive or a .dbc file with XCB CAN Studio", error = true)
        }
    }

    fun importEcuArchiveFromUri(uri: Uri) {
        if (_state.value.fileImport.busy) return
        _state.update { it.copy(fileImport = FileTransferUi(busy = true, message = "Copying ecu.zip…")) }
        viewModelScope.launch {
            val temp = File(paths.root, ".ecu-import-${System.nanoTime()}.zip")
            val validated = withContext(Dispatchers.IO) {
                runCatching {
                    SharedStorage.copyUriToFile(app, uri, temp)
                    SharedStorage.validateDdt4allArchive(temp)
                }
            }
            if (validated.isFailure) {
                temp.delete()
                val message = validated.exceptionOrNull()?.message ?: "Unknown error"
                _state.update { it.copy(fileImport = FileTransferUi(error = "ECU archive import failed: $message")) }
                toast("ECU archive import failed: $message", error = true)
                return@launch
            }
            ddt4allController.prepareForArchiveReplace()
            val replaced = withContext(Dispatchers.IO) {
                runCatching { SharedStorage.replaceFile(temp, paths.ecuZip) }
            }
            temp.delete()
            if (replaced.isFailure) {
                ddt4allController.reloadArchive()
                val message = replaced.exceptionOrNull()?.message ?: "Unknown error"
                _state.update { it.copy(fileImport = FileTransferUi(error = "Could not replace ecu.zip: $message")) }
                toast("ECU archive import failed: $message", error = true)
                return@launch
            }
            ddt4allController.reloadArchive()
            refreshFiles()
            refreshDiagnostics()
            val size = paths.ecuZip.length()
            _state.update {
                it.copy(
                    fileImport = FileTransferUi(
                        message = "Imported ecu.zip (${formatBytes(size)}) into app data",
                    ),
                )
            }
            toast("ECU archive imported")
        }
    }

    fun copyToDownloads(path: String) {
        if (_state.value.fileExport.busy) return
        val source = File(path)
        _state.update {
            it.copy(fileExport = FileTransferUi(busy = true, message = "Copying ${source.name} to Downloads…"))
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { SharedStorage.copyToDownloads(app.contentResolver, source) }
            }
            result.onSuccess {
                val relative = SharedStorage.downloadsRelativePath()
                _state.update {
                    it.copy(
                        fileExport = FileTransferUi(
                            message = "Copied ${source.name} to $relative",
                        ),
                    )
                }
                toast("Copied ${source.name} to Downloads")
            }.onFailure { error ->
                val message = error.message ?: error.javaClass.simpleName
                _state.update { it.copy(fileExport = FileTransferUi(error = "Copy failed: $message")) }
                toast("Copy to Downloads failed: $message", error = true)
            }
        }
    }

    fun copyAllToDownloads() {
        if (_state.value.fileExport.busy) return
        val files = (_state.value.backupFiles + _state.value.traceFiles)
            .map { File(it.path) }
            .filter { it.isFile }
            .distinctBy { it.absolutePath }
        if (files.isEmpty()) {
            _state.update { it.copy(fileExport = FileTransferUi(error = "There are no backups or logs to copy")) }
            return
        }
        _state.update {
            it.copy(fileExport = FileTransferUi(busy = true, message = "Copying ${files.size} file(s) to Downloads…"))
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                var ok = 0
                val failures = mutableListOf<String>()
                for (file in files) {
                    runCatching { SharedStorage.copyToDownloads(app.contentResolver, file) }
                        .onSuccess { ok++ }
                        .onFailure { failures.add("${file.name}: ${it.message ?: it.javaClass.simpleName}") }
                }
                Triple(ok, files.size, failures)
            }
            val (ok, total, failures) = result
            if (failures.isEmpty()) {
                _state.update {
                    it.copy(
                        fileExport = FileTransferUi(
                            message = "Copied $ok file(s) to ${SharedStorage.downloadsRelativePath()}",
                        ),
                    )
                }
                toast("Copied $ok file(s) to Downloads")
            } else {
                val message = "Copied $ok of $total file(s); " +
                    failures.take(3).joinToString("; ") +
                    if (failures.size > 3) " (+${failures.size - 3} more)" else ""
                _state.update { it.copy(fileExport = FileTransferUi(error = message)) }
                toast("Shared storage export finished with errors", error = true)
            }
        }
    }

    fun saveDdt4allLog() {
        val logs = ddt4allController.state.value.logs
        if (logs.isEmpty()) {
            toast("No DDT4all log to save", error = true)
            return
        }
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
        val content = logs.joinToString("\n") { entry ->
            "${timeFormat.format(Date(entry.epochMs))} [${entry.level}] ${entry.message}"
        } + "\n"
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                File(paths.workspace, "ddt4all-log-$stamp.log").apply { writeText(content) }
            }
            refreshFiles()
            toast("DDT4all log saved: ${file.name}")
        }
    }

    fun saveFileToUri(path: String, uri: Uri) {
        if (_state.value.fileExport.busy) return
        val source = File(path)
        _state.update {
            it.copy(fileExport = FileTransferUi(busy = true, message = "Saving ${source.name}…"))
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    SharedStorage.copyFileToUri(app, source, uri)
                    SharedStorage.displayName(app.contentResolver, uri) ?: source.name
                }
            }
            result.onSuccess { savedName ->
                _state.update { it.copy(fileExport = FileTransferUi(message = "Saved $savedName")) }
                toast("Saved $savedName")
            }.onFailure { error ->
                val message = error.message ?: error.javaClass.simpleName
                _state.update { it.copy(fileExport = FileTransferUi(error = "Save failed: $message")) }
                toast("Save failed: $message", error = true)
            }
        }
    }

    fun loadDbc(path: String, silent: Boolean = false) {
        viewModelScope.launch { loadDbcNow(File(path), silent) }
    }

    private suspend fun loadDbcNow(file: File, silent: Boolean) {
        val result = withContext(Dispatchers.IO) {
            runCatching { DbcParser.parse(file.readText()) }
        }
        result.onSuccess { parsed ->
            val db = parsed.database
            if (db == null || db.messages.isEmpty()) {
                _state.update { it.copy(dbcError = "No DBC messages found in ${file.name}") }
                toast("No DBC messages found in ${file.name}", error = true)
                return
            }
            traceSeriesJob?.cancel()
            synchronized(liveLock) {
                trackedRefs = emptyList()
                liveRaw.clear()
                liveLastAt.clear()
            }
            _state.update {
                it.copy(
                    activeDbcPath = file.absolutePath,
                    dbc = db,
                    dbcError = null,
                    chartSignals = emptyList(),
                    signalCards = emptyMap(),
                    liveSeries = emptyMap(),
                    traceSeries = emptyMap(),
                    e2e = emptyMap(),
                )
            }
            refreshDiagnostics()
            if (!silent) toast("Loaded DBC: ${file.name}")
        }.onFailure { error ->
            _state.update { it.copy(dbcError = error.message) }
            toast("Cannot read DBC: ${error.message}", error = true)
        }
    }

    fun deleteBackup(path: String) {
        val file = File(path)
        val target = runCatching { file.canonicalFile }.getOrNull()
        val backupDir = runCatching { paths.backupDir.canonicalFile }.getOrNull()
        if (target == null || backupDir == null || target.parentFile != backupDir ||
            file.extension.lowercase(Locale.US) !in setOf("json", "txt")
        ) {
            toast("Only DDT4all ECU backups can be deleted here", error = true)
            return
        }
        val baseName = file.nameWithoutExtension
        viewModelScope.launch {
            val removed = withContext(Dispatchers.IO) {
                listOf("json", "txt").sumOf { extension ->
                    val candidate = File(backupDir, "$baseName.$extension")
                    val canonical = runCatching { candidate.canonicalFile }.getOrNull()
                    if (canonical != null && canonical.parentFile == backupDir && canonical.isFile) {
                        if (canonical.delete()) 1 else 0
                    } else {
                        0
                    }
                }
            }
            if (removed == 0) {
                toast("Cannot delete ${file.name}", error = true)
                return@launch
            }
            refreshTraceFiles()
            toast("Deleted $baseName backup")
        }
    }

    fun deleteTraceFile(path: String) {
        val file = File(path)
        val target = runCatching { file.canonicalFile }.getOrNull()
        val workspace = runCatching { paths.workspace.canonicalFile }.getOrNull()
        if (target == null || workspace == null || target.parentFile != workspace ||
            file.extension.lowercase(Locale.US) !in setOf("blf", "asc", "candump", "log", "trc")
        ) {
            toast("Only recorded trace files in the workspace can be deleted", error = true)
            return
        }
        val recording = _state.value.recording
        val recordingPath = recording.filePath.takeIf { it.isNotBlank() }
            ?.let { runCatching { File(it).canonicalPath }.getOrNull() }
        if (recording.active && recordingPath == target.path) {
            toast("Stop recording before deleting ${file.name}", error = true)
            return
        }
        viewModelScope.launch {
            val deleted = withContext(Dispatchers.IO) { target.isFile && target.delete() }
            if (!deleted) {
                toast("Cannot delete ${file.name}", error = true)
                return@launch
            }
            val current = _state.value
            val loaded = current.trace?.sourcePath?.let { source ->
                runCatching { File(source).canonicalPath == target.path }.getOrDefault(false)
            } == true
            if (loaded) {
                traceLoadJob?.cancel()
                traceLoadJob = null
                traceSeriesJob?.cancel()
                stopPlayback()
                traceLatest = emptyMap()
                _state.update {
                    it.copy(
                        trace = null,
                        traceLoading = false,
                        traceError = null,
                        traceSeries = emptyMap(),
                        playback = PlaybackUi(),
                        source = DataSource.LIVE,
                        latestFrames = liveLatest.toMap(),
                        e2e = emptyMap(),
                    )
                }
                refreshDiagnostics()
            }
            val entries = withContext(Dispatchers.IO) { paths.traceEntries() }
            _state.update { it.copy(traceFiles = entries, traceError = null) }
            toast("Deleted ${file.name}")
        }
    }

    fun loadTrace(path: String) {
        val file = File(path)
        traceLoadJob?.cancel()
        stopPlayback()
        traceLoadJob = viewModelScope.launch {
            _state.update { it.copy(traceLoading = true, traceError = null) }
            val loaded = withContext(Dispatchers.IO) {
                runCatching { TraceLoader.load(file) }
            }
            loaded.onSuccess { trace ->
                val refs = _state.value.activeRefs
                val dbc = _state.value.dbc
                val series = withContext(Dispatchers.Default) {
                    if (dbc == null || refs.isEmpty()) emptyMap() else SeriesBuilder.fromTrace(trace.frames, dbc, refs)
                }
                traceLatest = trace.frames.asReversed().distinctBy { MessageKey(it.canId, it.extended) }
                    .associateBy { MessageKey(it.canId, it.extended) }
                stopPlayback()
                _state.update {
                    it.copy(
                        trace = trace,
                        traceLoading = false,
                        traceError = null,
                        source = DataSource.TRACE,
                        traceSeries = series,
                        latestFrames = traceLatest,
                        playback = PlaybackUi(positionSec = trace.durationSec, playing = false, speed = it.playback.speed, loop = it.playback.loop),
                        e2e = emptyMap(),
                        paths = paths.summary(),
                    )
                }
                refreshDiagnostics()
                toast("Loaded ${trace.name} · ${trace.frames.size} frames · ${formatDuration(trace.durationSec)}")
            }.onFailure { error ->
                _state.update { it.copy(traceLoading = false, traceError = error.message) }
                toast("Cannot load trace: ${error.message}", error = true)
            }
        }
    }

    fun exportTraceCandump() {
        val trace = _state.value.trace ?: run {
            toast("Load a trace first", error = true)
            return
        }
        viewModelScope.launch {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val base = trace.name.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._-]"), "_")
            val file = File(paths.workspace, "${base}_export_$stamp.candump")
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    writeCandump(trace, file)
                    file
                }
            }
            result.onSuccess {
                refreshTraceFiles()
                toast("Exported ${it.name}")
            }.onFailure { toast("Export failed: ${it.message}", error = true) }
        }
    }

    private fun writeCandump(trace: CanTrace, file: File) {
        val markers = trace.markers.sortedBy { it.timestampSec }
        var markerIndex = 0
        file.bufferedWriter(Charsets.UTF_8).use { writer ->
            for (frame in trace.frames) {
                while (markerIndex < markers.size && markers[markerIndex].timestampSec <= frame.timestampSec) {
                    writer.write(CandumpCodec.formatMarker(markers[markerIndex], trace.baseEpochSec))
                    writer.newLine()
                    markerIndex++
                }
                writer.write(CandumpCodec.formatFrame(frame))
                writer.newLine()
            }
            while (markerIndex < markers.size) {
                writer.write(CandumpCodec.formatMarker(markers[markerIndex], trace.baseEpochSec))
                writer.newLine()
                markerIndex++
            }
        }
    }

    fun toggleChartSignal(ref: SignalRef) {
        val current = _state.value
        val dbc = current.dbc ?: run {
            toast("Load a DBC to add decoded signals", error = true)
            return
        }
        if (dbc.signal(ref) == null) {
            toast("Signal is not in the loaded DBC", error = true)
            return
        }
        val existing = current.chartSignals
        val next = if (existing.contains(ref)) {
            existing - ref
        } else {
            if (existing.size >= 8) {
                toast("At most 8 chart signals can be added at once", error = true)
                return
            }
            existing + ref
        }
        _state.update { it.copy(chartSignals = next) }
        applySelection(_state.value.activeRefs)
    }

    fun toggleSignalCard(ref: SignalRef, mode: SignalCardMode) {
        val current = _state.value
        val dbc = current.dbc ?: run {
            toast("Load a DBC to add decoded signals", error = true)
            return
        }
        if (dbc.signal(ref) == null) {
            toast("Signal is not in the loaded DBC", error = true)
            return
        }
        val existing = current.signalCards
        val currentMode = existing[ref]
        val next = when {
            currentMode == mode -> existing - ref
            currentMode != null -> existing + (ref to mode)
            existing.size >= 8 -> {
                toast("At most 8 gauge/bit cards can be added at once", error = true)
                return
            }
            else -> existing + (ref to mode)
        }
        _state.update { it.copy(signalCards = next) }
        applySelection(_state.value.activeRefs)
    }

    fun clearDashboard() {
        if (_state.value.activeRefs.isEmpty()) return
        _state.update { it.copy(chartSignals = emptyList(), signalCards = emptyMap()) }
        applySelection(emptyList())
    }

    fun setGaugeAutoScale(enabled: Boolean) {
        _state.update { it.copy(gaugeAutoScale = enabled) }
    }

    private fun applySelection(newSelection: List<SignalRef>) {
        val dbc = _state.value.dbc
        val added: List<SignalRef>
        synchronized(liveLock) {
            trackedRefs = newSelection
            val old = liveRaw.keys.toSet()
            val newSet = newSelection.toSet()
            for (removed in old - newSet) {
                liveRaw.remove(removed)
                liveLastAt.remove(removed)
            }
            added = newSelection.filter { it !in old }
            for (ref in added) {
                liveRaw.putIfAbsent(ref, ArrayDeque())
            }
        }
        liveSelectionJob?.cancel()
        if (added.isNotEmpty() && dbc != null) {
            liveSelectionJob = viewModelScope.launch(Dispatchers.Default) {
                val snapshot = synchronized(liveLock) { liveRing.toList() }
                val built = SeriesBuilder.fromLiveFrames(snapshot, dbc, added)
                synchronized(liveLock) {
                    val currentlySelected = trackedRefs.toSet()
                    for (ref in added) {
                        if (ref !in currentlySelected) continue
                        val series = built[ref] ?: continue
                        liveRaw[ref] = ArrayDeque(series.points)
                        liveLastAt[ref] = series.points.lastOrNull()?.t ?: Double.NaN
                    }
                }
                publishLiveSeriesOnly()
            }
        } else {
            publishLiveSeriesOnly()
        }

        traceSeriesJob?.cancel()
        val trace = _state.value.trace
        if (trace != null) {
            if (newSelection.isEmpty() || dbc == null) {
                _state.update { it.copy(traceSeries = emptyMap()) }
            } else {
                traceSeriesJob = viewModelScope.launch(Dispatchers.Default) {
                    val series = SeriesBuilder.fromTrace(trace.frames, dbc, newSelection)
                    _state.update { it.copy(traceSeries = series) }
                }
            }
        } else {
            _state.update { it.copy(traceSeries = emptyMap()) }
        }
    }

    private fun publishLiveSeriesOnly() {
        val current = _state.value
        val selected = current.activeRefs
        synchronized(liveLock) {
            val map = linkedMapOf<SignalRef, SignalSeries>()
            for (ref in selected) {
                val points = liveRaw[ref]?.toList().orEmpty()
                if (points.isNotEmpty()) map[ref] = SignalSeries(ref, points)
            }
            _state.update {
                it.copy(
                    liveSeries = map,
                    latestFrames = if (it.source == DataSource.LIVE) liveLatest.toMap() else it.latestFrames,
                )
            }
        }
    }

    fun updateAdapterKind(kind: AdapterKind) {
        val adapter = _state.value.adapter
        if (adapter.connected || adapter.streaming || adapter.connecting || adapter.permissionPending) {
            toast("Disconnect the current adapter first", error = true)
            return
        }
        _state.update { it.copy(adapter = it.adapter.copy(kind = kind, selectedDeviceId = null)) }
        refreshUsbDevices()
    }

    /**
     * Called for the USB_DEVICE_ATTACHED intent so an attached CANable opens
     * in the mode that matches its firmware instead of the default Virtual
     * tab.
     */
    fun onUsbAttached(device: UsbDevice?) {
        // Do not navigate for an unrelated USB device (or a built-in NCM/IAP
        // bridge that re-enumerates when a head unit wakes). The manifest
        // filter is explicit, but guard the case where the activity is already
        // running and receives the attach intent directly.
        val isCandlelight = device != null && UsbSerialSupport.isCandlelightDevice(device)
        val isSlcan = device != null && UsbSerialSupport.isSlcanDevice(device)
        if (!isCandlelight && !isSlcan) {
            refreshUsbDevices()
            return
        }
        val adapter = _state.value.adapter
        if (adapter.connected || adapter.connecting || adapter.permissionPending) {
            refreshUsbDevices()
            return
        }
        val kind = when {
            isCandlelight -> AdapterKind.USB_CANDLELIGHT
            isSlcan -> AdapterKind.USB_SLCAN
            else -> adapter.kind
        }
        if (kind != adapter.kind) {
            _state.update { it.copy(adapter = it.adapter.copy(kind = kind, selectedDeviceId = null)) }
        }
        // A USB attachment is normally what opened this activity. Show the
        // adapter page so the permission/connect action is immediately
        // visible instead of leaving the user on the Live tab.
        _state.update { it.copy(destination = Destination.ADAPTER) }
        refreshUsbDevices()
    }

    fun selectUsbDevice(id: String) {
        _state.update { it.copy(adapter = it.adapter.copy(selectedDeviceId = id)) }
    }

    fun updateConfig(config: CanConfig) {
        _state.update { it.copy(adapter = it.adapter.copy(config = config)) }
    }

    fun refreshUsbDevices(showToast: Boolean = false) {
        val kind = _state.value.adapter.kind
        viewModelScope.launch {
            val found = withContext(Dispatchers.IO) {
                runCatching {
                    val devices = when (kind) {
                        AdapterKind.USB_SLCAN -> UsbSerialSupport.findDevices(getApplication())
                        AdapterKind.USB_CANDLELIGHT -> UsbSerialSupport.findCandlelightDevices(getApplication())
                        AdapterKind.VIRTUAL -> emptyList()
                    }
                    devices to devices.map { UsbSerialSupport.info(getApplication(), it) }
                }.getOrElse { emptyList<UsbDevice>() to emptyList() }
            }
            if (_state.value.adapter.kind != kind) return@launch
            val devices = found.first
            val infos = found.second
            usbDevicesById = devices.associateBy { UsbSerialSupport.idFor(it) }
            _state.update { state ->
                val selected = state.adapter.selectedDeviceId?.takeIf { id -> infos.any { it.id == id } }
                    ?: infos.firstOrNull()?.id
                state.copy(adapter = state.adapter.copy(devices = infos, selectedDeviceId = selected))
            }
            if (showToast) {
                if (infos.isEmpty()) {
                    toast(
                        when (kind) {
                            AdapterKind.USB_SLCAN -> "No CDC-ACM USB devices found"
                            AdapterKind.USB_CANDLELIGHT -> "No Candlelight (gs_usb) devices found"
                            AdapterKind.VIRTUAL -> "Switch to a USB adapter first"
                        }
                    )
                } else {
                    toast("Found ${infos.size} USB CANable device(s)")
                }
            }
        }
    }

    fun connectAdapter() {
        val state = _state.value
        if (state.adapter.connecting) return
        if (state.adapter.connected) {
            if (!state.adapter.streaming) toast("Adapter is already connected; start the bus to stream")
            return
        }
        when (state.adapter.kind) {
            AdapterKind.VIRTUAL -> launchConnect(null, AdapterKind.VIRTUAL)
            AdapterKind.USB_SLCAN, AdapterKind.USB_CANDLELIGHT -> {
                val deviceInfo = state.adapter.selectedDevice ?: run {
                    toast(
                        when (state.adapter.kind) {
                            AdapterKind.USB_SLCAN -> "Select a USB SLCAN device"
                            else -> "Select a USB Candlelight device"
                        },
                        error = true,
                    )
                    return
                }
                val device = usbDevicesById[deviceInfo.id]
                if (device == null) {
                    refreshUsbDevices()
                    toast("USB device list changed; scan again", error = true)
                    return
                }
                val manager = UsbSerialSupport.manager(getApplication())
                if (!manager.hasPermission(device)) {
                    pendingPermissionId = deviceInfo.id
                    _state.update { it.copy(adapter = it.adapter.copy(permissionPending = true)) }
                    UsbSerialSupport.requestPermission(getApplication(), device)
                    toast("Grant USB access to ${deviceInfo.label}")
                    return
                }
                launchConnect(device, state.adapter.kind)
            }
        }
    }

    private fun launchConnect(usbDevice: UsbDevice?, kind: AdapterKind) {
        _state.update { it.copy(adapter = it.adapter.copy(connecting = true)) }
        viewModelScope.launch {
            val old = currentSession
            frameJob?.cancelAndJoin()
            statusJob?.cancelAndJoin()
            frameJob = null
            statusJob = null
            currentSession = null
            if (old != null) {
                runCatching { old.stop() }
                runCatching { old.disconnect() }
            }
            val session = try {
                when {
                    usbDevice == null -> VirtualCanSession(sessionScope)
                    kind == AdapterKind.USB_CANDLELIGHT -> {
                        val link = GsUsbTransport(getApplication(), usbDevice, sessionScope)
                        CandlelightSession(link, sessionScope)
                    }
                    else -> {
                        val link = CdcAcmLink(getApplication(), usbDevice, sessionScope)
                        SlcanSession(link, sessionScope)
                    }
                }
            } catch (e: Exception) {
                _state.update { it.copy(adapter = it.adapter.copy(connecting = false)) }
                toast("Cannot create adapter: ${e.message}", error = true)
                return@launch
            }
            currentSession = session
            observeSession(session)
            try {
                val info = session.connect()
                resetLiveData()
                _state.update {
                    it.copy(
                        adapter = it.adapter.copy(
                            connecting = false,
                            info = info,
                            timing = null,
                            connected = true,
                            streaming = false,
                            permissionPending = false,
                        )
                    )
                }
                refreshDiagnostics()
                toast("Connected: ${info.transport}")
            } catch (e: Exception) {
                runCatching { session.disconnect() }
                frameJob?.cancel()
                statusJob?.cancel()
                currentSession = null
                _state.update {
                    it.copy(
                        adapter = it.adapter.copy(
                            connecting = false,
                            connected = false,
                            streaming = false,
                            info = null,
                            status = it.adapter.status.copy(connected = false, streaming = false, lastError = e.message),
                        )
                    )
                }
                refreshDiagnostics()
                toast("Connection failed: ${e.message}", error = true)
            }
        }
    }

    private fun observeSession(session: CanSession) {
        frameJob = viewModelScope.launch(Dispatchers.Default) {
            session.frames.collect { frame -> onFrame(frame) }
        }
        statusJob = viewModelScope.launch {
            session.status.collect { linkStatus ->
                val previous = _state.value.adapter
                _state.update { current ->
                    current.copy(
                        adapter = current.adapter.copy(
                            connected = linkStatus.connected,
                            streaming = linkStatus.streaming,
                            status = linkStatus,
                        )
                    )
                }
                if (previous.streaming && !linkStatus.streaming) {
                    if (recorder.isActive()) {
                        viewModelScope.launch { stopRecorderInternal(refresh = true) }
                    }
                }
            }
        }
    }

    fun disconnectAdapter() {
        viewModelScope.launch {
            if (recorder.isActive()) runCatching { recorder.stop() }
            val session = currentSession
            if (session != null) {
                runCatching { session.stop() }
                runCatching { session.disconnect() }
            }
            frameJob?.cancelAndJoin()
            statusJob?.cancelAndJoin()
            frameJob = null
            statusJob = null
            currentSession = null
            _state.update {
                it.copy(
                    adapter = it.adapter.copy(
                        connected = false,
                        streaming = false,
                        connecting = false,
                        starting = false,
                        info = null,
                        timing = null,
                        status = it.adapter.status.copy(connected = false, streaming = false, busState = "Disconnected"),
                    )
                )
            }
            refreshTraceFiles()
            refreshDiagnostics()
            toast("Adapter disconnected")
        }
    }

    fun startStream() {
        val session = currentSession ?: run {
            toast("Connect an adapter first", error = true)
            return
        }
        if (_state.value.adapter.starting) return
        _state.update { it.copy(adapter = it.adapter.copy(starting = true)) }
        viewModelScope.launch {
            try {
                resetLiveData()
                _state.update { it.copy(source = DataSource.LIVE, latestFrames = emptyMap(), e2e = emptyMap()) }
                val timing = withContext(Dispatchers.Default) {
                    session.configureAndStart(_state.value.adapter.config)
                }
                stopPlayback()
                _state.update {
                    it.copy(
                        adapter = it.adapter.copy(
                            starting = false,
                            timing = timing,
                        ),
                        source = DataSource.LIVE,
                        battery = it.battery.copy(snapshot = null, resistance = null),
                    )
                }
                toast("Live stream started")
            } catch (e: Exception) {
                _state.update { it.copy(adapter = it.adapter.copy(starting = false)) }
                toast("Cannot start stream: ${e.message}", error = true)
            }
        }
    }

    fun stopStream() {
        val session = currentSession ?: return
        viewModelScope.launch {
            if (recorder.isActive()) stopRecorderInternal(refresh = true)
            runCatching { session.stop() }
            _state.update { it.copy(adapter = it.adapter.copy(starting = false)) }
        }
    }

    private fun resetLiveData() {
        synchronized(liveLock) {
            liveRing.clear()
            liveRaw.clear()
            liveLastAt.clear()
            liveLatest.clear()
            liveFrameCount = 0
            liveFdCount = 0
            liveRate = 0.0
            liveTimeSec = 0.0
            liveLastPublishNs = 0L
            liveRateWindowStartNs = 0L
            liveRateStartCount = 0L
            trackedRefs = _state.value.activeRefs
            for (ref in trackedRefs) liveRaw[ref] = ArrayDeque()
        }
        liveMarkerCounter = 0
        liveStartEpochSec = 0.0
        _state.update {
            it.copy(
                liveFrameCount = 0,
                liveFdCount = 0,
                liveTimeSec = 0.0,
                frameRate = 0.0,
                liveSeries = emptyMap(),
                liveMarkers = emptyList(),
            )
        }
    }

    private fun onFrame(frame: CanFrame) {
        val dbc = _state.value.dbc
        val selected = trackedRefs
        val nowNs = System.nanoTime()
        synchronized(liveLock) {
            if (liveStartEpochSec == 0.0) {
                liveStartEpochSec = (frame.epochSec ?: System.currentTimeMillis() / 1000.0) - frame.timestampSec
            }
            liveRing.addLast(frame)
            liveFrameCount++
            if (frame.fd) liveFdCount++
            liveTimeSec = frame.timestampSec
            liveLatest[MessageKey(frame.canId, frame.extended)] = frame
            while (liveRing.isNotEmpty()) {
                val first = liveRing.first()
                if (frame.timestampSec - first.timestampSec > 65.0 || liveRing.size > 200_000) {
                    liveRing.removeFirst()
                } else {
                    break
                }
            }
            if (dbc != null) {
                val matching = selected.filter { it.canId == frame.canId && it.extended == frame.extended }
                for (ref in matching) {
                    val points = liveRaw[ref] ?: continue
                    val previous = liveLastAt[ref]
                    if (previous != null && frame.timestampSec - previous < 0.05) continue
                    val signal = dbc.signal(ref) ?: continue
                    val decoded = dbc.decode(frame, signal) ?: continue
                    points.addLast(org.netzpfuscher.xcb_can.core.SeriesPoint(frame.timestampSec, decoded.physical))
                    while (points.size > 4000) points.removeFirst()
                    liveLastAt[ref] = frame.timestampSec
                }
            }
        }
        recorder.write(frame)
        if (nowNs - liveLastPublishNs >= 50_000_000L) {
            publishLive()
        }
    }

    private fun publishLive() {
        val nowNs = System.nanoTime()
        liveLastPublishNs = nowNs
        val current = _state.value
        val selected = current.activeRefs
        synchronized(liveLock) {
            if (liveRateWindowStartNs == 0L) {
                liveRateWindowStartNs = nowNs
                liveRateStartCount = liveFrameCount
            } else if (nowNs - liveRateWindowStartNs >= 1_000_000_000L) {
                val elapsed = (nowNs - liveRateWindowStartNs) / 1_000_000_000.0
                liveRate = if (elapsed > 0) (liveFrameCount - liveRateStartCount) / elapsed else 0.0
                liveRateWindowStartNs = nowNs
                liveRateStartCount = liveFrameCount
            }
            val series = linkedMapOf<SignalRef, SignalSeries>()
            for (ref in selected) {
                val points = liveRaw[ref]?.toList().orEmpty()
                if (points.isNotEmpty()) series[ref] = SignalSeries(ref, points)
            }
            val latest = liveLatest.toMap()
            _state.update {
                it.copy(
                    liveSeries = series,
                    liveFrameCount = liveFrameCount,
                    liveFdCount = liveFdCount,
                    liveTimeSec = liveTimeSec,
                    frameRate = liveRate,
                    latestFrames = if (it.source == DataSource.LIVE) latest else it.latestFrames,
                )
            }
        }
    }

    fun sendFrame(
        canIdText: String,
        dataHex: String,
        extended: Boolean,
        fd: Boolean,
        brs: Boolean,
        remote: Boolean,
    ) {
        val session = currentSession ?: run {
            toast("Connect an adapter first", error = true)
            return
        }
        val canId = canIdText.parseCanIdOrNull() ?: run {
            toast("Invalid CAN ID", error = true)
            return
        }
        if (!extended && canId > 0x7FF) {
            toast("11-bit IDs must be 0x000–0x7FF; enable 29-bit", error = true)
            return
        }
        if (extended && canId > 0x1FFFFFFF) {
            toast("29-bit ID is out of range", error = true)
            return
        }
        val data = dataHex.hexToBytesOrNull() ?: run {
            toast("Invalid payload hex", error = true)
            return
        }
        if (data.size > 64) {
            toast("Payload is longer than 64 bytes", error = true)
            return
        }
        if (!fd && data.size > 8) {
            toast("Classic CAN payload is limited to 8 bytes", error = true)
            return
        }
        if (remote && data.isNotEmpty()) {
            // Keep the requested DLC in the payload field only if remote frame.
        }
        val frame = CanFrame(
            timestampSec = 0.0,
            canId = canId,
            extended = extended,
            remote = remote,
            fd = fd,
            brs = brs && fd,
            dlc = if (remote) data.size.coerceIn(0, 8) else CanLimits.lenToDlc(data.size),
            data = if (remote) ByteArray(0) else data,
        )
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { session.sendFrame(frame) } }
                .onSuccess { toast("Frame transmitted") }
                .onFailure { toast("Transmit failed: ${it.message}", error = true) }
        }
    }

    fun startRecording(format: TraceFormat, fileName: String) {
        if (!_state.value.adapter.streaming) {
            toast("Start the live stream before recording", error = true)
            return
        }
        viewModelScope.launch {
            runCatching { recorder.start(format, fileName) }
                .onSuccess { toast("Recording to ${it.fileName}") }
                .onFailure { toast("Cannot start recording: ${it.message}", error = true) }
        }
    }

    fun stopRecording() {
        viewModelScope.launch { stopRecorderInternal(refresh = true) }
    }

    private suspend fun stopRecorderInternal(refresh: Boolean) {
        runCatching { recorder.stop() }
            .onSuccess {
                if (it.fileName.isNotBlank()) toast("Saved ${it.fileName} · ${it.frameCount} frames")
            }
            .onFailure { toast("Recording stop failed: ${it.message}", error = true) }
        if (refresh) refreshTraceFiles()
    }

    fun pauseRecording() {
        viewModelScope.launch { runCatching { recorder.pause() } }
    }

    fun resumeRecording() {
        viewModelScope.launch { runCatching { recorder.resume() } }
    }

    fun addMarker(label: String) {
        if (!_state.value.adapter.streaming) {
            toast("Markers are available while the bus is streaming", error = true)
            return
        }
        val safeLabel = label.trim().ifBlank { "Marker" }
        val nowSec = System.currentTimeMillis() / 1000.0
        val relative = (nowSec - liveStartEpochSec).coerceAtLeast(0.0)
        val marker = TraceMarker(relative, ++liveMarkerCounter, safeLabel)
        _state.update { it.copy(liveMarkers = (it.liveMarkers + marker).takeLast(300)) }
        if (recorder.isActive()) {
            viewModelScope.launch {
                runCatching { recorder.marker(safeLabel) }
            }
        }
        toast("Marker added: $safeLabel")
    }

    fun setMarkerPreset(index: Int, label: String) {
        if (index !in 0 until MarkerPresetStore.COUNT) return
        val value = label.take(MarkerPresetStore.MAX_LABEL_LENGTH)
        _state.update { state ->
            if (index !in state.markerPresets.indices) state
            else state.copy(
                markerPresets = state.markerPresets.toMutableList().also { it[index] = value }
            )
        }
        markerPresetSaveJob?.cancel()
        markerPresetSaveJob = viewModelScope.launch {
            delay(250)
            val snapshot = _state.value.markerPresets
            withContext(Dispatchers.IO) {
                runCatching { app.markerPresetStore.save(snapshot) }
            }
        }
    }

    fun togglePlayback() {
        val current = _state.value
        val trace = current.trace ?: return
        if (current.source != DataSource.TRACE) {
            setSource(DataSource.TRACE)
        }
        if (current.playback.playing) {
            stopPlayback()
            return
        }
        var position = current.playback.positionSec
        if (position >= trace.durationSec - 0.01) position = 0.0
        _state.update { it.copy(playback = it.playback.copy(positionSec = position, playing = true)) }
        playbackJob?.cancel()
        playbackJob = viewModelScope.launch {
            var lastNs = System.nanoTime()
            while (_state.value.playback.playing) {
                delay(33)
                val nowNs = System.nanoTime()
                val elapsed = (nowNs - lastNs) / 1_000_000_000.0
                lastNs = nowNs
                val currentTrace = _state.value.trace ?: break
                val state = _state.value
                var position = state.playback.positionSec + elapsed * state.playback.speed
                var playing = true
                if (position >= currentTrace.durationSec) {
                    if (state.playback.loop && currentTrace.durationSec > 0) {
                        position %= currentTrace.durationSec
                    } else {
                        position = currentTrace.durationSec
                        playing = false
                    }
                }
                _state.update {
                    it.copy(playback = it.playback.copy(positionSec = position, playing = playing))
                }
                if (!playing) break
            }
        }
    }

    fun stopPlayback() {
        playbackJob?.cancel()
        playbackJob = null
        _state.update { it.copy(playback = it.playback.copy(playing = false)) }
    }

    fun seekTrace(positionSec: Double) {
        val trace = _state.value.trace ?: return
        _state.update {
            it.copy(playback = it.playback.copy(positionSec = positionSec.coerceIn(0.0, trace.durationSec)))
        }
    }

    fun setPlaybackSpeed(speed: Double) {
        _state.update { it.copy(playback = it.playback.copy(speed = speed)) }
    }

    fun setPlaybackLoop(loop: Boolean) {
        _state.update { it.copy(playback = it.playback.copy(loop = loop)) }
    }

    fun analyzeE2e(key: MessageKey) {
        if (key in _state.value.e2e) return
        viewModelScope.launch {
            val frames = withContext(Dispatchers.Default) {
                val current = _state.value
                if (current.source == DataSource.TRACE) {
                    current.trace?.frames?.filter { it.canId == key.canId && it.extended == key.extended }?.takeLast(2000).orEmpty()
                } else {
                    synchronized(liveLock) {
                        liveRing.filter { it.canId == key.canId && it.extended == key.extended }.takeLast(2000)
                    }
                }
            }
            val result = if (frames.size < 3) null else E2eAnalyzer.analyze(frames)
            _state.update { it.copy(e2e = it.e2e + (key to result)) }
        }
    }

    fun saveLayout(name: String) {
        val current = _state.value
        if (current.chartSignals.isEmpty() && current.signalCards.isEmpty()) {
            toast("Add a chart, gauge or bit signal before saving a layout", error = true)
            return
        }
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    app.layoutStore.save(
                        name,
                        current.chartSignals,
                        current.signalCards.map { SavedSignalCard(it.key, it.value) },
                        current.chartWindowSec,
                        current.gaugeAutoScale,
                    )
                }
            }
            saved.onSuccess {
                _state.update { state -> state.copy(layouts = it) }
                toast("Saved layout ${name.ifBlank { "Layout" }}")
            }.onFailure { toast("Cannot save layout: ${it.message}", error = true) }
        }
    }

    fun loadLayout(name: String) {
        val layout = _state.value.layouts.firstOrNull { it.name == name } ?: return
        val dbc = _state.value.dbc
        val chartSignals = layout.chartSignals.filter { dbc?.signal(it) != null }
        val cards = layout.cards.filter { dbc?.signal(it.ref) != null }
        val cardMap = linkedMapOf<SignalRef, SignalCardMode>()
        cards.forEach { cardMap[it.ref] = it.mode }
        _state.update {
            it.copy(
                chartSignals = chartSignals,
                signalCards = cardMap,
                chartWindowSec = layout.windowSec,
                gaugeAutoScale = layout.gaugeAutoScale,
            )
        }
        applySelection(_state.value.activeRefs)
        val missingCharts = layout.chartSignals.size - chartSignals.size
        val missingCards = layout.cards.size - cards.size
        if (missingCharts > 0 || missingCards > 0) {
            toast("Loaded layout ${layout.name} (missing signals from the active DBC)")
        } else {
            toast("Loaded layout ${layout.name}")
        }
    }

    fun deleteLayout(name: String) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { app.layoutStore.delete(name) }
            }
            result.onSuccess {
                _state.update { state -> state.copy(layouts = it) }
                toast("Deleted layout $name")
            }.onFailure { toast("Cannot delete layout: ${it.message}", error = true) }
        }
    }

    fun updateBatteryConfig(transform: (BatteryConfigUi) -> BatteryConfigUi) {
        _state.update {
            it.copy(battery = it.battery.copy(config = transform(it.battery.config), error = null))
        }
    }

    fun refreshBattery(calculateResistance: Boolean = false) {
        if (_state.value.battery.busy) return
        val current = _state.value
        val dbc = current.dbc
        val config = current.battery.config.toCore()
        _state.update { it.copy(battery = it.battery.copy(busy = true, error = null)) }
        viewModelScope.launch {
            val frames = if (current.source == DataSource.TRACE) {
                current.trace?.frames.orEmpty()
            } else {
                synchronized(liveLock) { liveRing.toList() }
            }
            try {
                if (frames.isEmpty()) throw org.netzpfuscher.xcb_can.core.BatteryAnalysisException("No trace or live frames available")
                if (config.source == BatterySource.DBC_PATTERN && dbc == null) {
                    throw org.netzpfuscher.xcb_can.core.BatteryAnalysisException("DBC pattern mode requires a loaded DBC file")
                }
                val work = withContext(Dispatchers.Default) {
                    val cells = BatteryMap.buildCellSeries(frames, dbc, config)
                    if (cells.isEmpty()) {
                        throw org.netzpfuscher.xcb_can.core.BatteryAnalysisException(
                            "0/${config.cellCount} cells decoded; check the source mode and pattern"
                        )
                    }
                    if (calculateResistance) {
                        val resistance = runCatching { BatteryMap.calculateResistance(cells, frames, dbc, config) }
                        Triple(cells, resistance.getOrNull(), resistance.exceptionOrNull())
                    } else {
                        Triple(cells, null, null)
                    }
                }
                val cells = work.first
                val resistance = work.second
                val resistanceError = work.third
                val snapshot = BatteryMap.snapshot(cells, null, resistance?.perCell.orEmpty()).copy(
                    sourceLabel = if (current.source == DataSource.TRACE) {
                        "Trace: ${current.trace?.name ?: ""}"
                    } else {
                        "Live buffer (last ${String.format(Locale.US, "%.0f", 65.0)} s)"
                    }
                )
                _state.update {
                    it.copy(
                        battery = it.battery.copy(
                            busy = false,
                            snapshot = snapshot,
                            resistance = resistance,
                            error = resistanceError?.message,
                        )
                    )
                }
                if (calculateResistance && resistanceError != null) {
                    toast(resistanceError.message ?: "Resistance calculation failed", error = true)
                }
            } catch (e: Exception) {
                _state.update { it.copy(battery = it.battery.copy(busy = false, error = e.message)) }
                toast(e.message ?: "Battery analysis failed", error = true)
            }
        }
    }

    private fun refreshDiagnostics() {
        viewModelScope.launch {
            val runtime = DiagnosticsRuntime(
                paths = paths,
                canLink = currentSession,
                dbc = _state.value.dbc,
                trace = _state.value.trace,
            )
            val modules: List<DiagnosticsModuleUi> = app.diagnostics.modules.map { module: DiagnosticsModule ->
                val availability = runCatching { module.availability(runtime) }
                    .getOrElse { DiagnosticsAvailability.Unavailable(it.message ?: "Unavailable") }
                when (availability) {
                    is DiagnosticsAvailability.Available -> DiagnosticsModuleUi(
                        module.id, module.displayName, module.description, true, null
                    )
                    is DiagnosticsAvailability.Unavailable -> DiagnosticsModuleUi(
                        module.id, module.displayName, module.description, false, availability.reason
                    )
                }
            }
            _state.update { it.copy(diagnosticsModules = modules) }
        }
    }

    private fun BatteryConfigUi.toCore(): BatteryConfig = BatteryConfig(
        source = source,
        cellCount = cellCount.toIntOrNull()?.coerceIn(1, 256) ?: 96,
        dbcPattern = dbcPattern.ifBlank { "Cell_" },
        packCurrentSignal = packCurrentSignal.trim().ifBlank { "HV_Current_Cand" },
        minCurrentA = minCurrent.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 10.0,
        minDeltaA = minDelta.toDoubleOrNull()?.coerceAtLeast(0.1) ?: 2.0,
        sequentialStartId = sequentialStartId.parseCanIdOrNull() ?: 0x5F7,
        sequentialPerFrame = sequentialPerFrame.toIntOrNull()?.coerceIn(1, 32) ?: 5,
        sequentialBits = sequentialBits.toIntOrNull()?.coerceIn(1, 64) ?: 12,
        sequentialScale = sequentialScale.toDoubleOrNull() ?: 0.001,
        sequentialOffset = sequentialOffset.toDoubleOrNull() ?: 2.0,
    )

    private fun formatDuration(seconds: Double): String {
        val total = seconds.coerceAtLeast(0.0).toLong()
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val secs = total % 60
        return if (hours > 0) "%d:%02d:%02d".format(Locale.US, hours, minutes, secs) else "%d:%02d".format(Locale.US, minutes, secs)
    }

    companion object {
        fun factory(application: Application): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return AppViewModel(application) as T
            }
        }
    }

    override fun onCleared() {
        stopPlayback()
        ddt4allController.close()
        markerPresetSaveJob?.cancel()
        frameJob?.cancel()
        statusJob?.cancel()
        traceSeriesJob?.cancel()
        liveSelectionJob?.cancel()
        runBlocking {
            withTimeoutOrNull(1500) { runCatching { recorder.stop() } }
            withTimeoutOrNull(1500) { currentSession?.let { runCatching { it.disconnect() } } }
        }
        sessionScope.cancel()
        recorderScope.cancel()
        super.onCleared()
    }
}
