package org.netzpfuscher.xcb_can.diagnostics.ddt4all

enum class Ddt4allProtocol(val label: String) {
    CAN("Classic CAN"),
    CANFD("CAN-FD"),
}

data class Ddt4allValueKey(val request: String, val dataName: String)

data class Ddt4allLogEntry(
    val epochMs: Long,
    val level: String,
    val message: String,
)

data class Ddt4allScanMatch(
    val href: String,
    val ecuname: String,
    val kind: String,
    val score: Long? = null,
)

data class Ddt4allScanRow(
    val target: Ddt4allScanTarget,
    val responded: Boolean,
    val virtual: Boolean = false,
    val identity: Ddt4allIdentity? = null,
    val matches: List<Ddt4allScanMatch> = emptyList(),
    val error: String? = null,
    val elapsedMs: Long = 0,
)

data class Ddt4allRequestSummary(
    val name: String,
    val sentBytes: String,
    val readCount: Int,
    val writeCount: Int,
    val manualSend: Boolean,
)

data class Ddt4allPendingWrite(
    val title: String,
    val requests: List<String>,
    val messages: List<String> = emptyList(),
)

data class Ddt4allUiState(
    val initialized: Boolean = false,
    val loadingCatalog: Boolean = false,
    val catalogError: String? = null,
    val zipPath: String = "",
    val cars: List<Ddt4allCarResult> = emptyList(),
    val selectedCar: String? = null,
    val ecus: List<Ddt4allEcuSummary> = emptyList(),
    val selectedEcuHref: String? = null,
    val ecu: Ddt4allEcuInfo? = null,
    val selectedCategory: String? = null,
    val availableScreens: List<Ddt4allScreenSummary> = emptyList(),
    val selectedScreen: String? = null,
    val screen: Ddt4allScreen? = null,
    val loadingScreen: Boolean = false,
    val protocol: Ddt4allProtocol = Ddt4allProtocol.CAN,
    val sessionActive: Boolean = false,
    val sessionInfo: String? = null,
    val sessionError: String? = null,
    val linkReady: Boolean = false,
    val linkDescription: String = "",
    val values: Map<Ddt4allValueKey, Ddt4allValueResult> = emptyMap(),
    val inputValues: Map<String, String> = emptyMap(),
    val inputTouched: Set<String> = emptySet(),
    val autoRefresh: Boolean = true,
    val refreshMs: Int = 250,
    val lastRefreshAtEpochMs: Long = 0,
    val busy: Boolean = false,
    val writing: Boolean = false,
    val logs: List<Ddt4allLogEntry> = emptyList(),
    val scanning: Boolean = false,
    val scanProgress: Int = 0,
    val scanTotal: Int = 0,
    val scanResults: List<Ddt4allScanRow> = emptyList(),
    val requestQuery: String = "",
    val requestRows: List<Ddt4allRequestSummary> = emptyList(),
    val requestTotal: Int = 0,
    val requestSearching: Boolean = false,
    val requestResult: String? = null,
    val pendingWrite: Ddt4allPendingWrite? = null,
    val backupRunning: Boolean = false,
    val backupStatus: String? = null,
    val backupPlanCount: Int = 0,
    val backupPlanEcu: String? = null,
)
