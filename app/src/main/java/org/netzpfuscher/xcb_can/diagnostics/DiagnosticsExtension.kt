package org.netzpfuscher.xcb_can.diagnostics

import org.netzpfuscher.xcb_can.core.CanTrace
import org.netzpfuscher.xcb_can.core.DbcDatabase
import org.netzpfuscher.xcb_can.storage.AppPaths
import org.netzpfuscher.xcb_can.transport.DiagnosticsCanLink

sealed interface DiagnosticsAvailability {
    data object Available : DiagnosticsAvailability
    data class Unavailable(val reason: String) : DiagnosticsAvailability
}

/**
 * Read-only view of the application handed to a diagnostics layer. The
 * native DDT4all implementation can be added as a module without changing
 * the CAN core, storage, recorder or screens.
 */
data class DiagnosticsRuntime(
    val paths: AppPaths,
    val canLink: DiagnosticsCanLink?,
    val dbc: DbcDatabase?,
    val trace: CanTrace?,
)

interface DiagnosticsSession : AutoCloseable {
    val title: String
}

interface DiagnosticsModule {
    val id: String
    val displayName: String
    val description: String

    suspend fun availability(runtime: DiagnosticsRuntime): DiagnosticsAvailability

    suspend fun open(runtime: DiagnosticsRuntime): DiagnosticsSession
}

class DiagnosticsUnavailableException(message: String) : Exception(message)

/**
 * Placeholder with the final integration identity. It advertises exactly what
 * is missing instead of shipping a half-working native DDT4all renderer.
 * Implement [DiagnosticsModule] under this id and register it in the app.
 */
object Ddt4allModule : DiagnosticsModule {
    override val id = "ddt4all"
    override val displayName = "DDT4all diagnostics"
    override val description = "ECU definitions from ecu.zip, shared flows, screen layouts and backups."

    override suspend fun availability(runtime: DiagnosticsRuntime): DiagnosticsAvailability =
        DiagnosticsAvailability.Unavailable(
            "Not ported in this build. Reserved data paths: ${runtime.paths.ecuZip.absolutePath}"
        )

    override suspend fun open(runtime: DiagnosticsRuntime): DiagnosticsSession =
        throw DiagnosticsUnavailableException("DDT4all is not implemented in this build")
}

class DiagnosticsRegistry(modules: List<DiagnosticsModule> = listOf(Ddt4allModule)) {
    val modules: List<DiagnosticsModule> = modules
}
