package org.netzpfuscher.xcb_can

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.netzpfuscher.xcb_can.diagnostics.DiagnosticsRegistry
import org.netzpfuscher.xcb_can.diagnostics.ddt4all.Ddt4allCatalog
import org.netzpfuscher.xcb_can.storage.AppPaths
import org.netzpfuscher.xcb_can.storage.LayoutStore
import org.netzpfuscher.xcb_can.storage.MarkerPresetStore

class XcbApplication : Application() {
    val applicationScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
    val paths: AppPaths by lazy { AppPaths(this) }
    val layoutStore: LayoutStore by lazy { LayoutStore(paths.layoutsFile) }
    val markerPresetStore: MarkerPresetStore by lazy { MarkerPresetStore(paths.markerPresetsFile) }
    val diagnostics: DiagnosticsRegistry by lazy { DiagnosticsRegistry() }
    val ddt4allCatalog: Ddt4allCatalog by lazy {
        Ddt4allCatalog(
            zipFile = paths.ecuZip,
            projectsLoader = { readAsset("ddt4all/projects.json") },
            addressingLoader = { readAsset("ddt4all/addressing.json") },
        )
    }

    private fun readAsset(name: String): String? =
        runCatching { assets.open(name).bufferedReader().use { it.readText() } }.getOrNull()
}
