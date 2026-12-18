package org.netzpfuscher.xcb_can.ui

import org.netzpfuscher.xcb_can.core.BatterySnapshot
import org.netzpfuscher.xcb_can.core.BatterySource
import org.netzpfuscher.xcb_can.core.CanFrame
import org.netzpfuscher.xcb_can.core.CanTrace
import org.netzpfuscher.xcb_can.core.DbcDatabase
import org.netzpfuscher.xcb_can.core.E2eResult
import org.netzpfuscher.xcb_can.core.MessageKey
import org.netzpfuscher.xcb_can.core.ResistanceResult
import org.netzpfuscher.xcb_can.core.SignalRef
import org.netzpfuscher.xcb_can.core.SignalSeries
import org.netzpfuscher.xcb_can.core.TraceMarker
import org.netzpfuscher.xcb_can.core.TraceFormat
import org.netzpfuscher.xcb_can.recording.RecorderStatus
import org.netzpfuscher.xcb_can.storage.FileEntry
import org.netzpfuscher.xcb_can.storage.MarkerPresetStore
import org.netzpfuscher.xcb_can.storage.PathSummary
import org.netzpfuscher.xcb_can.storage.SavedLayout
import org.netzpfuscher.xcb_can.storage.SignalCardMode
import org.netzpfuscher.xcb_can.transport.AdapterInfo
import org.netzpfuscher.xcb_can.transport.AdapterKind
import org.netzpfuscher.xcb_can.transport.CanConfig
import org.netzpfuscher.xcb_can.transport.LinkStatus
import org.netzpfuscher.xcb_can.transport.TimingInfo
import org.netzpfuscher.xcb_can.transport.usb.UsbSerialDeviceInfo

enum class Destination(val label: String, val title: String) {
    LIVE("Live", "Live"),
    SIGNALS("Signals", "Signals"),
    FILES("Files", "Files & data"),
    ADAPTER("Adapter", "Adapter"),
    BATTERY("Battery", "Battery cell map"),
    MARKERS("Markers", "Marker presets"),
    DDT4ALL("DDT4all", "DDT4all"),
}

enum class DataSource(val label: String) {
    LIVE("Live"),
    TRACE("Trace"),
}

data class UiToast(
    val id: Long,
    val message: String,
    val isError: Boolean = false,
)

data class FileTransferUi(
    val busy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
)

data class DbcUpdateUi(
    val downloading: Boolean = false,
    val lastMessage: String? = null,
    val lastError: String? = null,
)

data class AdapterUiState(
    val kind: AdapterKind = AdapterKind.VIRTUAL,
    val devices: List<UsbSerialDeviceInfo> = emptyList(),
    val selectedDeviceId: String? = null,
    val connected: Boolean = false,
    val streaming: Boolean = false,
    val connecting: Boolean = false,
    val starting: Boolean = false,
    val permissionPending: Boolean = false,
    val info: AdapterInfo? = null,
    val timing: TimingInfo? = null,
    val status: LinkStatus = LinkStatus(),
    val config: CanConfig = CanConfig(),
) {
    val selectedDevice: UsbSerialDeviceInfo?
        get() = devices.firstOrNull { it.id == selectedDeviceId }
}

data class PlaybackUi(
    val positionSec: Double = 0.0,
    val playing: Boolean = false,
    val speed: Double = 1.0,
    val loop: Boolean = true,
)

data class BatteryConfigUi(
    val source: BatterySource = BatterySource.XCB_PRESET,
    val cellCount: String = "96",
    val dbcPattern: String = "Cell_",
    val packCurrentSignal: String = "HV_Current_Cand",
    val minCurrent: String = "10",
    val minDelta: String = "2",
    val sequentialStartId: String = "5F7",
    val sequentialPerFrame: String = "5",
    val sequentialBits: String = "12",
    val sequentialScale: String = "0.001",
    val sequentialOffset: String = "2.0",
)

data class BatteryUiState(
    val config: BatteryConfigUi = BatteryConfigUi(),
    val snapshot: BatterySnapshot? = null,
    val resistance: ResistanceResult? = null,
    val error: String? = null,
    val sourceLabel: String = "",
    val busy: Boolean = false,
)

data class DiagnosticsModuleUi(
    val id: String,
    val displayName: String,
    val description: String,
    val available: Boolean,
    val reason: String? = null,
)

data class AppUiState(
    val destination: Destination = Destination.LIVE,
    val paths: PathSummary,
    val dbcFiles: List<FileEntry> = emptyList(),
    val activeDbcPath: String? = null,
    val dbc: DbcDatabase? = null,
    val dbcError: String? = null,
    val dbcUpdate: DbcUpdateUi = DbcUpdateUi(),
    val traceFiles: List<FileEntry> = emptyList(),
    val backupFiles: List<FileEntry> = emptyList(),
    val fileImport: FileTransferUi = FileTransferUi(),
    val fileExport: FileTransferUi = FileTransferUi(),
    val directStorageAccess: Boolean = false,
    val allFilesAccess: Boolean = false,
    val trace: CanTrace? = null,
    val traceError: String? = null,
    val traceLoading: Boolean = false,
    val source: DataSource = DataSource.LIVE,
    val chartSignals: List<SignalRef> = emptyList(),
    val signalCards: Map<SignalRef, SignalCardMode> = emptyMap(),
    val liveSeries: Map<SignalRef, SignalSeries> = emptyMap(),
    val traceSeries: Map<SignalRef, SignalSeries> = emptyMap(),
    val latestFrames: Map<MessageKey, CanFrame> = emptyMap(),
    val liveFrameCount: Long = 0,
    val liveFdCount: Long = 0,
    val liveTimeSec: Double = 0.0,
    val frameRate: Double = 0.0,
    val liveMarkers: List<TraceMarker> = emptyList(),
    val chartWindowSec: Double? = null,
    val gaugeAutoScale: Boolean = false,
    val playback: PlaybackUi = PlaybackUi(),
    val adapter: AdapterUiState = AdapterUiState(),
    val recording: RecorderStatus = RecorderStatus(),
    val layouts: List<SavedLayout> = emptyList(),
    val markerPresets: List<String> = MarkerPresetStore.DEFAULT_PRESETS,
    val e2e: Map<MessageKey, E2eResult?> = emptyMap(),
    val battery: BatteryUiState = BatteryUiState(),
    val diagnosticsModules: List<DiagnosticsModuleUi> = emptyList(),
    val toast: UiToast? = null,
) {
    val activeSourceMarkers: List<TraceMarker>
        get() = if (source == DataSource.TRACE) trace?.markers.orEmpty() else liveMarkers

    /** Signals whose series must be sampled for either the chart or a card. */
    val activeRefs: List<SignalRef>
        get() = (chartSignals + signalCards.keys).distinct()
}
