# Adding native DDT4all diagnostics later

DDT4all was deliberately excluded from the first native build. The pieces
needed to add it later without changing the CAN core, storage, recording or
screens are already in the project.

## Current boundary

`org.netzpfuscher.xcb_can.diagnostics` contains:

- `DiagnosticsRuntime` — read-only access to the resolved data paths, the
  active DBC, the loaded trace and a `DiagnosticsCanLink`.
- `DiagnosticsModule` — the integration contract. It declares an id, display
  name and description, returns an availability result and opens a session.
- `DiagnosticsSession` — a minimal closable session marker. The native port
  can widen this into a screen/read/write session.
- `DiagnosticsAvailability` — `Available` or `Unavailable(reason)`.
- `Ddt4allModule` — the registered placeholder under the `ddt4all` id. It
  reports `Unavailable` with the reserved `ecu.zip` path and refuses to open.

`AppViewModel.refreshDiagnostics()` builds the runtime and asks every
registered module for availability. The **Tools → Diagnostics** tab displays
the result. At present `Ddt4allModule` is the only registered module.

`DiagnosticsCanLink` is implemented by every live `CanSession` (Virtual and
SLCAN). It exposes the same frame stream and `sendFrame` that the normal
diagnostic stack will need; it does not expose the recorder, UI state or
Android USB objects.

## Registering a real module

Replace the placeholder or add a module:

```kotlin
// diagnostics/Ddt4allModule.kt
class Ddt4allModule : DiagnosticsModule {
    override val id = "ddt4all"
    override val displayName = "DDT4all diagnostics"
    override val description = "ECU definitions and diagnostic screens"

    override suspend fun availability(runtime: DiagnosticsRuntime): DiagnosticsAvailability =
        if (runtime.paths.ecuZip.isFile) {
            DiagnosticsAvailability.Available
        } else {
            DiagnosticsAvailability.Unavailable("Missing ${runtime.paths.ecuZip.absolutePath}")
        }

    override suspend fun open(runtime: DiagnosticsRuntime): DiagnosticsSession {
        return Ddt4allSession(runtime)
    }
}
```

Then register it in `XcbApplication`:

```kotlin
val diagnostics: DiagnosticsRegistry by lazy {
    DiagnosticsRegistry(listOf(Ddt4allModule()))
}
```

The scheduler, state and diagnostics UI do not need to know about adapters.

## Data paths reserved for the module

`AppPaths` resolves:

```text
<external>/xcb/
├── ecu.zip
├── megane-etech-xcb.dbc
├── workspace/
│   └── ecu-backups/      # create when a session writes backups
├── xcb-layouts.json
└── xcb-shortcuts.json
```

`ecu.zip` is never copied, extracted or cached by the current build. The
native module should open it read-only by path, preferably with random-access
ZIP handling so the archive can stay on external storage and only the needed
definition entries are inflated.

## What a native DDT4all port still needs

The desktop implementation is intentionally not being translated line by
line. The native side should add these layers, each independently testable:

1. **ZIP access**
   - random access to `ecu.zip` on the app-specific external path
   - index/cache of archive entries
   - do not extract the entire archive

2. **Definition catalog**
   - car/project and ECU definitions
   - identity matching from UDS DIDs and Pyren-style rules
   - XML/JSON resources from the archive

3. **Diagnostic transport**
   - ISO-TP segmentation/reassembly over classic CAN and CAN-FD
   - UDS request/response, tester present, pending responses
   - optional OBD-II/J1979 support

4. **ECU session**
   - read and write requests
   - parameter value decode/encode, scaling, enums and flags
   - refresh scheduling and cancellation
   - ECU backups in JSON and Pyren-compatible text

5. **Layout renderer**
   - convert DDT4all screen layouts to Compose at the target density
   - touch-sized controls for a 12-inch display
   - read-only vs writable controls

6. **Virtual ECU support**
   - `VirtualBus` accepts `VirtualCanNode` implementations.
   - Add UDS/OBD nodes to the Virtual session through
     `VirtualCanSession.bus`.
   - This lets the DDT4all port be developed without a car.

7. **UI**
   - either extend the Tools tab or add a dedicated destination.
   - keep the diagnostics module independent of the screen.
   - make unsupported actions visibly disabled rather than silently ignored.

The existing `CanFrame`, `DbcDatabase`, `CanTrace`, trace formats, timing
calculation, markers and recorder are reusable. The DDT4all code should use
them rather than creating a second CAN/file stack.

## Constraints

- Keep the CAN core and `SlcanSession` free of DDT4all types.
- Do not add a local HTTP server or WebView for diagnostics.
- Do not package DDT4all definitions or `ecu.zip` in the APK.
- A diagnostics action can change a vehicle. Keep explicit, identified user
  actions for writes; never write on a background timer.
- The session must be cancellable when the adapter disconnects, the activity
  is left, or the user presses Stop.
- Use the existing `DiagnosticsCanLink.status` to avoid transmitting when the
  bus is closed.

## Suggested implementation order

1. Build the ZIP index and catalog with unit tests against real `ecu.zip`.
2. Add ISO-TP/UDS as transport-independent Kotlin with deterministic tests.
3. Add a virtual UDS ECU on `VirtualBus` and run DDT4all reads against it.
4. Port identity matching and a read-only screen renderer.
5. Add write support, backups and then the full layout catalogue.

This keeps the risk concentrated in the new module instead of reopening the
parts of the app that already work.
