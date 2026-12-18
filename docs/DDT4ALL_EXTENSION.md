# Native DDT4all diagnostics

The DDT4all feature that was reserved in the first native build is now
implemented. It lives in the **DDT4all** navigation destination and reads the ECU archive
(`ecu.zip`) in place. No WebView, Node.js runtime or extracted ECU files are
involved.

This document replaces the earlier "adding DDT4all later" extension plan.

## What is implemented

- **Three DDT4all pages**
  - **Connection** — source/car/ECU search, bus scan, session controls, backup
    and the DDT4all log.
  - **Layout** — category/screen selector, refresh controls, and the rendered
    absolute DDT4all canvas (default on) with a compact-row fallback. A compact
    session strip provides Start/Stop. Selecting an ECU jumps here and starts
    the UDS session automatically when the CAN bus is streaming.
  - **Explorer** — Request Explorer search and read actions, with the same
    compact session strip.
- **ECU archive catalog**
  - `db.json` projects, groups, CAN IDs and `autoidents`
  - the 183 project names from the desktop `projects.json`
  - project addressing maps (`dnat`/`snat`/`dnat_ext`/`snat_ext`) used to
    build scan targets without opening every ECU definition
  - per-ECU definition and `.json.layout` loading on demand
- **ECU scan**
  - probes all registered Classic CAN and 29-bit request/response pairs
  - UDS `TesterPresent`, then `22 F1 A0`, `22 F1 8A`, `22 F1 94`, `22 F1 95`
  - legacy `10 C0` / `21 80` fallback
  - weighted `autoidents` matching, with project filtering and the
    diagnostic-version weighting of the reference implementation
  - exact / approximate labels and a list of the other definitions at the
    same address
- **ISO-TP and UDS**
  - Classic CAN and CAN-FD, including 29-bit IDs
  - single-frame, first-frame, consecutive-frame and flow-control handling
  - multiple responses, CAN-FD extended single frames, negative responses and
    UDS `0x78` response-pending
  - session start from the definition's session request (default `10 C0`)
  - 2 second TesterPresent keepalive
- **Layout renderer**
  - categories and screens from `.json.layout`
  - labels, display cells, input fields, list dropdowns and buttons
  - writes through input values and button `send` lists, with delays
  - safety confirmation for service IDs outside the reference read-only set
  - automatic refresh at 250 ms, 500 ms or 1 s, plus **Refresh now**
  - responsive row reflow (not an absolute-positioned pixel canvas)
- **Request explorer**
  - search all requests in the selected ECU definition by name or sent bytes
  - sends requests without inputs and shows the raw response and decoded
    values
  - requests that need input values are marked **needs inputs**; their
    writes are performed from the layout screen
- **Read-only ECU backup**
  - selects unique read-only requests using Pyren's filter: services `12`,
    `17`, `1A`, `21`, `22`, `23`, plus `1902`
  - sends serially with a short timeout, never sends write requests
  - keeps negative responses with a raw PDU; timeouts are recorded in JSON
  - writes `<timestamp>_<ecuname>.json` and a Pyren-style
    `<timestamp>_<ecuname>.txt` to `workspace/ecu-backups/`
  - the JSON includes the schema (`xcb.ecu-backup`), ECU/protocol/IDs,
    plan, progress, per-request response, decoded values, error/NRC and
    aliases
  - backup can be cancelled after the current request
- **DDT4all log** on the Connection page, with connect, attach, scan, session,
  read, write, backup and error events. **Save log** writes the current log to
  a `.log` file in the workspace, where the Files exporter can copy it.
- **Archive import and export**: **Files & data → File explorer** selects a
  DBC or `ecu.zip` from shared storage and copies it into app data. An imported
  `ecu.zip` stops the DDT4all session, closes the old catalog, replaces the
  archive, clears selected ECU/layout state and reloads the catalog. **Shared
  storage export** copies ECU backups and logs to `Download/XCB CAN Studio` or
  any shared folder with **Save as…**. The SAF path needs no broad storage
  permission; optional direct storage, MediaStore and Open with / Share paths
  add fallbacks for large Download/USB files whose picker metadata reports 0 B.

## Getting started

1. Copy an `ecu.zip` into the app's external `xcb/` folder, or use **Files &
   data → File explorer → Select ecu.zip…** to copy one from shared storage.
   With the debug package the target is usually:

   ```text
   /storage/emulated/0/Android/data/org.netzpfuscher.xcb_can.debug/files/xcb/ecu.zip
   ```

   `scripts/push-data.sh` accepts the archive path:

   ```bash
   ./scripts/push-data.sh /path/to/ecu.zip
   ```

2. Start the adapter in **Adapter**. Use the **Virtual CANable** adapter for a
   hardware-free test. Classic CAN is the default; select CAN-FD only if the
   adapter was started with a CAN-FD data bitrate. The DDT4all tab does not
   change bit timing or restart the bus.

3. Open **DDT4all**.

4. Select the car/project and find an ECU by name, group or address, or press
   **Scan for ECUs**. The scan always uses the selected protocol. On the
   Virtual adapter it finds the six emulated ECUs below.

5. Select an ECU, press **Start session**, then use **Layout**. Choose a
   category and screen, edit inputs and press the screen's Send button, or use
   **Request explorer** for a raw read.

6. Press **Backup ECU** while a session is active to create a read-only
   snapshot. The result appears in the Session card and in the log. Use
   **Files & data → Shared storage export** to copy the backup files to
   `Download/XCB CAN Studio` or another shared folder.

## ECU archive

`ecu.zip` is opened with `java.util.zip.ZipFile`; entries are read on demand and
not extracted. The relevant entries are:

```text
db.json                         project -> ECU metadata
<ecuname>.json                  requests, data definitions, obd IDs, endian
<ecuname>.json.layout           categories, screens, labels, cells, buttons
graphics/...                    images (rendered by the absolute canvas)
```

The desktop project-name and addressing files are bundled as small metadata
assets:

```text
app/src/main/assets/ddt4all/projects.json
app/src/main/assets/ddt4all/addressing.json
```

They contain project labels and CAN addressing only. ECU definitions and
`ecu.zip` remain external and are never packaged in the APK.

## Codec fidelity

`Ddt4allCodec` is a Kotlin port of the desktop DDT4all value codec and is
validated against the same generated reference cases:

- 700 randomized decode cases
- 500 randomized encode cases
- 150 value-list request builds

The cases cover bit offsets, big/little endian, signed values, ASCII, lists,
scaling, Python-compatible round-half-even fixed formatting, DDT4all's raw-hex
fallback for unscaled values, and the request `sentbytes` write substitution.

The fixture is in
`app/src/test/resources/ddt4all-codec-cases.json`.

## Virtual ECUs on the Virtual adapter

While the DDT4all tab is in use, the Virtual adapter attaches ECUs generated
from the installed archive:

| Virtual ECU | Typical request → response | Address type |
| :--- | :--- | :--- |
| Body Control Module (`C1A_HS_Run2_BCM_DDT_800`) | `0x745 → 0x765` | 11-bit |
| ESC / ABS (`ESC_HEVx_C1A_HS_UDS_V2.5`, with fallback) | `0x18DA2DF1 → 0x18DAF12D` | 29-bit |
| Battery Controller (`RBMS_MCPU_EV2020_2000CL_V1.6`) | `0x18DADBF1 → 0x18DAF1DB` | 29-bit |
| Front Camera (`FrontCamera_SUV_SW7p2_V3`) | `0x7DC → 0x7DD` | 11-bit |
| Audio Amplifier (`A_IVI2_Audio_Amplifier_v1.3`) | `0x782 → 0x7A2` | 11-bit |
| HVAC (`C1AHSEVO_HPCU_UDS_v5`) | `0x18DA98F1 → 0x18DAF198` | 29-bit |

The exact names are looked up in the installed archive first; a pattern
fallback selects a nearby definition when a name is missing. If the archive
does not contain one of these ECUs, that virtual ECU is simply skipped and the
attach event is recorded in the DDT4all log.

Each virtual ECU:

- answers TesterPresent and diagnostic session control
- answers ECU reset, clear/read DTC, security access and the standard
  F1A0/F18A/F194/F195 identification DIDs
- matches requests by exact `sentbytes` or by the documented prefix rule
- generates readable synthetic values from the data definition (list entries,
  ASCII, scaling, bit width) and updates them over time
- captures writes and reflects them in subsequent reads of the same data item
- supports multi-frame requests/responses and CAN-FD
- uses an independent child `SupervisorJob`, so destroying one virtual ECU
  does not cancel the others or the application view model

The virtual adapter must be in a mode that transmits (Normal or loopback);
Silent mode blocks DDT4all requests.

## Session and scan notes

- Scan probes each target with a 300 ms TesterPresent timeout. A valid UDS
  TesterPresent positive/negative response marks the address; an arbitrary bus
  frame does not.
- Identification uses 1.5 s per request in the initial implementation of the
  scan. Identification failures are still shown as a responding address with
  no identity; all definitions at that address remain selectable.
- Starting a session sends the definition's session request (or `10 C0`) and
  starts a 2 s TesterPresent keepalive. Stopping the session stops polling and
  the keepalive.
- Refreshing a screen sends each display request once, decodes only the data
  references used by that screen and updates the values. It does not currently
  apply layout `presend` lists.
- Writes are serialized with reads and the keepalive by a mutex. Layout Send
  buttons with a service ID outside the reference safe set require
  confirmation.

## Backup details

The backup plan is built from the selected definition, not the current layout.
It includes unique read-only requests sorted by their request bytes. A typical
archive produces:

- BCM definition: roughly 2,500 read requests out of about 3,700 definitions
- Front camera: about 100 read requests
- Audio amplifier: about 25 read requests

Requests are sent with empty input values; a request that cannot be constructed
is recorded with an error. A positive response is decoded with the definition's
data map. Negative responses keep their raw PDU and NRC. A timeout or transport
failure is recorded only in JSON. The `.txt` dump contains one
`request:response` line for each response received, including negative
responses.

The backup is a data snapshot, not a firmware read or flash restore. Files are
written to:

```text
<external xcb folder>/workspace/ecu-backups/
```

They can be pulled with adb or viewed through the **Files** data path
information.

## Architecture

```text
ecu.zip (external)
  ├─ db.json ───────────► Ddt4allCatalog ──► cars / ECUs / screens / autoidents
  ├─ <ECU>.json ────────► Ddt4allModels    ──► data + request definitions
  └─ <ECU>.json.layout ─► Ddt4allScreen    ──► rendered canvas / reflowed rows
                                    │
                                    ▼
                         Ddt4allController
                           ├─ scan + identification
                           ├─ ISO-TP + UDS session
                           ├─ virtual ECU lifecycle
                           ├─ reads / writes / buttons
                           ├─ request explorer
                           └─ read-only backup
                                    │
                                    ▼
                         Ddt4allTab (Compose)
```

Important files:

| File | Purpose |
| :--- | :--- |
| `diagnostics/ddt4all/Ddt4allModels.kt` | data/request/layout models and JSON parsers |
| `diagnostics/ddt4all/Ddt4allCodec.kt` | DDT4all display/encode/request codec |
| `diagnostics/ddt4all/Ddt4allIdentity.kt` | identification parsing and weighted autoidents matching |
| `diagnostics/ddt4all/Ddt4allCatalog.kt` | in-place ZIP access, catalog, layouts, scan targets, graphics lookup |
| `storage/SharedStorage.kt` | SAF import helpers, MediaStore Downloads export and archive validation |
| `diagnostics/ddt4all/Ddt4allIsoTp.kt` | Classic CAN/CAN-FD ISO-TP client |
| `transport/FrameSubscriptionHub.kt` | direct filtered frame subscriptions used by ISO-TP so diagnostic responses do not compete with the live SharedFlow buffer |
| `diagnostics/ddt4all/Ddt4allUds.kt` | UDS request validation/NRC handling and TesterPresent |
| `diagnostics/ddt4all/Ddt4allVirtualEcu.kt` | DDT4all-aware VirtualBus ECU |
| `diagnostics/ddt4all/Ddt4allController.kt` | session, scan, layout refresh/writes, explorer and backup |
| `diagnostics/ddt4all/Ddt4allUiState.kt` | UI state models |
| `ui/screens/Ddt4allTab.kt` | DDT4all UI (Connection/Layout/Explorer pages and rendered canvas) |
| `assets/ddt4all/projects.json` | project names |
| `assets/ddt4all/addressing.json` | project addressing maps |
| `app/src/main/assets` | the two metadata JSON files above |
| `test/.../Ddt4allCodecTest.kt` | reference codec cases |
| `test/.../Ddt4allVirtualEcuTest.kt` | ISO-TP, multi-frame, 29-bit, six-node and write/readback tests |
| `test/.../Ddt4allCatalogRealArchiveTest.kt` | optional real-archive catalog/layout/scan test |

The catalog is created once in `XcbApplication`; `AppViewModel` owns the
controller and passes the current adapter session and CAN-FD configuration.
The former Tools tab was removed; Battery, Markers and DDT4all are now direct
navigation destinations.
The diagnostics module registry entry reports whether `ecu.zip` is installed.

## Tests and verification

Run:

```bash
./gradlew :app:testDebugUnitTest
```

With a real archive available, the optional tests can be enabled:

```bash
XCB_DDT4ALL_ZIP=/path/to/ecu.zip ./gradlew :app:testDebugUnitTest
```

The full suite currently runs 58 tests with the archive supplied. New DDT4all
coverage:

- 700 decode, 500 encode and 150 request-build reference cases
- BCM virtual session and identification
- ESC 29-bit virtual response
- six virtual ECUs sharing one parent scope
- virtual Audio write followed by readback
- Audio read of a list-valued field with and without a preceding identification,
  including the multi-frame path
- multi-frame read over a streaming `VirtualCanSession` with its background
  traffic running
- catalog, BCM definition, layout screen, scan target and addressing parsing
  against a real 162 MB archive (skipped when `XCB_DDT4ALL_ZIP` is not set)
- shared-storage helpers: MIME types, safe file names, DDT4all archive
  validation and atomic file replacement

The implementation was exercised on the API 34 automotive emulator against the
162 MB archive:

- 183 projects and 177 XCB CAN definitions loaded
- 44-target scan found the six virtual ECUs with virtual badges and
  identities and no background-traffic false positives
- BCM and Audio layouts loaded and rendered
- BCM session start, safe session button, Audio layout read, value display and
  an Audio `DataWrite.CAN diversity` write/readback at the codec level
- Audio Request Explorer read of `DataRead.CAN diversity`: response
  `62 21 12 02 00 00 00 00`, decoded list value `Slot 2 (C1R)`
- 25-request Audio backup completed with 25 positive responses and no
  failures, saved JSON and `.txt` files, and the JSON was inspected (schema,
  IDs, requests and decoded values present)
- the 162 MB `ecu.zip` was imported from the driver user's Downloads through
  the Files system picker; the old catalog was closed and the new catalog
  loaded 183 projects / 177 XCB definitions. Backup and log files were copied
  to `Download/XCB CAN Studio` and verified there.

## Current limitations

- Only definitions with `obd.protocol == "CAN"` are executable. KWP2000, ISO8
  and DoIP definitions are excluded from the usable list.
- The DDT4all tab uses the adapter's already-running bitrate and bus mode; it
  never changes bit timing or restarts the bus.
- The identification sequence sends `10 01` before the legacy fallback, accepts
  Classic/CAN-FD response frames independently of the request format, and uses
  a per-frame response timeout so `0x78`/multi-frame reads are not cut short.
- The rendered canvas reproduces absolute positions, colours, labels, display
  cells, inputs, buttons and `::pic` images, but uses Android font rendering
  and may differ in exact desktop font metrics. The compact-row fallback
  intentionally merges labels into row headings.
- Layout `presend` commands are parsed but not sent.
- DDT4all's `shiftbytescount` special handling is not implemented.
- The Request Explorer is read-only. Requests with inputs must use the layout
  Send buttons.
- Standard OBD-II ECM / SAE J1979 service is not implemented on the Virtual
  adapter.
- Layout values are not written into recordings as DDT4ALL_JSON marker frames.
- Backup cancels between requests; if the diagnostic session is stopped
  mid-request, the partial backup may not be saved. The Cancel Backup button is
  designed to finish the current request and save the partial snapshot.
- The scan timeout is fixed at 300 ms per probe and the scan always performs
  identification. There is no separate scan timeout or identify checkbox yet.
- `ecu.zip` must be supplied by the user via Files, adb or `scripts/push-data.sh`.
  Demonstration ECU definitions are not shipped in the APK.
