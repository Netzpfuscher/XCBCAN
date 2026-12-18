# XCB CAN Studio — native Android Automotive app

This is the native Kotlin/Compose rewrite of XCB CAN Studio for Android
Automotive OS (AAOS). It is a direct AAOS activity, not an Android Auto phone
projection app and not a Car App Library template. There is no WebView and no
Node.js runtime.

![Live chart at the target display size](docs/screenshots/live.png)

*Live Virtual CAN traffic, 2,000 frame/s, loaded DBC signals, at 1250 × 1562 / 180 dpi on the automotive emulator.*

![Signal browser on the target display](docs/screenshots/signals.png)

*The read-only Signals browser: latest payload bit matrix, decoded values and chart controls.*

The target device is a Renault OpenR Link-class head unit:

- Android 12L, API 32 (`minSdk = 32`, `targetSdk = 32`)
- 1250 × 1562 at 180 dpi (about 1111 × 1389 dp)
- arm64-v8a

The app is built as a normal installed automotive app and carries
`distractionOptimized=true` metadata at both application and activity level.

## Status

First native implementation. The working vertical slice is:

```
Compose UI
  → AppViewModel / ViewModel state
    → CAN core (frames, timing, DBC, SLCAN codec, series, E2E, battery)
    → transports (Virtual / USB CDC-ACM SLCAN / USB Candlelight gs_usb)
    → storage and trace formats (BLF, ASC, candump)
    → recorder
    → DiagnosticsModule boundary (DDT4all not ported)
```

### Implemented

- **Native UI** with a navigation rail on the car display, large touch
  targets, dark automotive theme, system-bar/cutout insets, and a compact
  bottom-navigation fallback.
- **Virtual CAN interface** with generated XCB traffic: 96 cell voltages,
  vehicle speed, torque, steering, HV current/voltage, HVAC, charger data and
  a 64-byte CAN-FD frame. Target rate is 2,000 frames/s.
- **SLCAN over USB CDC-ACM**:
  - USB-host enumeration, permission request, detach handling
  - CDC-ACM line coding at 115200 8N1, DTR/RTS
  - ElmüSoft SLCAN command sequencing (`C`, `MF`, `V`, bit timing `s`/`y`,
    optional flags, open modes)
  - classic CAN, extended IDs, RTR and CAN-FD transmit/receive
  - firmware/capability query
  - SLCAN protocol parser and session are transport-independent and tested
    with a fake byte link
  - The head-unit-facing device filter now matches both the device-level
    `02/02/00` descriptor and the interface-level `02/02/01` descriptor of the
    MCS Slcan 2.5, and includes its observed `16d0:117e` id explicitly.
  - Validated against a physical MCS Slcan 2.5 / ElmüSoft CANable through USB
    passthrough on the automotive emulator: enumeration, permission, firmware
    query, SLCAN timing and open/stop/reconnect all worked. No CAN bus was
    attached; SLCAN internal loopback then exercised classic CAN, CAN-FD and
    64-byte CAN-FD receive paths. See
    [`docs/HARDWARE_USB_TEST.md`](docs/HARDWARE_USB_TEST.md).
- **Candlelight / gs_usb over USB vendor class**:
  - discovers the ElmueSoft CANable 2.5 Candlelight firmware (`1d50:606f`)
    without a CDC-ACM interface
  - vendor request protocol for reset/start, bit timing, CAN-FD data timing,
    termination, bus-load reporting, bus state and device information
  - variable-size ElmueSoft Tx/Rx messages, classic CAN, RTR, extended IDs and
    CAN-FD
  - the head unit accepts this vendor-specific device; its USB host rejects
    the CDC-ACM SLCAN firmware. The two adapters can be selected independently
    in the app and the mode is auto-selected from a USB attach intent.
  - does not support legacy fixed-frame Candlelight firmware or the FTDI
    ELM327 OBD dongle
- **Trace files**: load Vector BLF, Vector ASC and candump, including classic
  CAN, CAN-FD, RTR and markers. Export the loaded trace as candump.
- **DBC**: parse messages/signals, Motorola and Intel bit layout, signed and
  unsigned values, scale/offset, comments, `VAL_` tables and nodes. Decode
  values in the Signals screen and charts. The **Download DBC from GitHub**
  button in **Files & data → DBC definitions** fetches
  `Netzpfuscher/xcb-dbc`, validates the file and atomically replaces and reloads
  `megane-etech-xcb.dbc`.
- **Signals & discovery**:
  - search by CAN ID, message or signal
  - browse DBC messages and unmapped observed IDs
  - decode latest values
  - bit matrix of the latest payload
  - read-only E2E/rolling-counter analysis (same candidate CRC polynomials as
    the desktop tool)
  - add signals directly to **Chart**, **Gauge**, or **Bits** from the signal list
- **Chart and cards**:
  - synchronized multi-signal lanes for signals added to Chart
  - marker overlay
  - window presets (10 s, 30 s, 60 s, all)
  - per-signal current value
  - separate Gauge and Bits cards below the chart
  - Gauge range uses the DBC minimum/maximum by default (or 0–100 if the DBC
    range is unusable), with optional auto-scaling to the visible chart window
  - Bits cards render the signal bits as small squares and show the DBC enum
    table and current enum label
  - trace playback with play/pause, seek, loop and speed
- **Recording** to BLF, candump or ASC while live streaming, with pause/resume
  and markers. Recording is finalized on Stop or when the bus stops. Recorded
  traces can be deleted from Files; the loaded trace is unloaded if it is the
  file being deleted.
- **Marker presets**: **Tools → Marker presets** provides eight configurable
  buttons. Pressing one inserts its label into the live marker list and into the
  active recording. Labels persist in `xcb-marker-presets.json`.
- **Saved layouts**: **Files & data → Dashboard layouts** saves and loads the
  chart signals, Gauge/Bits cards, chart window and gauge auto-scale option in
  `xcb-layouts.json`. The cards use the desktop `gauges[].viewMode` shape
  (`arc`/`bitfield`); legacy native `signalViews` files are migrated on load.
  Unknown keys and battery configuration are preserved. Signals missing from
  the active DBC are skipped.
- **Battery cell map**: XCB 96-cell preset, DBC signal pattern, or sequential
  frames; individual cell voltage snapshot; per-cell ΔV/ΔI resistance
  calculation with current thresholds. Live analysis uses the last 65 seconds.
- **Raw transmit** of classic/full CAN-FD frames from the Adapter screen.
- **External data folder**: no DBC, ECU archive, capture or recording is
  packaged in the APK. Files are read from the app-specific external files
  directory and are directly accessible with adb without broad storage
  permissions.
- **Keep-screen-awake while streaming** and foreground-only operation.

### Intentionally not in this build

- **DDT4all diagnostics** — not ported. The extension boundary and the
  reserved `ecu.zip` path are in place. See
  [`docs/DDT4ALL_EXTENSION.md`](docs/DDT4ALL_EXTENSION.md).
- **Virtual diagnostic ECUs / OBD-II** — the Virtual interface generates
  traffic, but there are no UDS/OBD responders yet. The `VirtualBus` and
  `VirtualCanNode` extension points are ready for them.
- **OBD/UDS/ISO-TP tools** — no diagnostic UI yet.
- **DBC editor and signal-writing UI** — discovery is read-only. The DBC
  parser/encoder includes signal encoding so later write support can build on
  it, but the editor is not ported.
- **Desktop keyboard-shortcut manager** — not applicable to the first car UI.
- **Full desktop gauge widgets** — Gauge and Bits cards load from
  `gauges[].viewMode` (arc/bitfield), but custom gauge ranges, paint and battery
  configuration from old layouts are preserved and not applied.

The original xcb-can-studio project remains the reference for the desktop
feature list and design notes.

## Build

Requirements:

- JDK 21-compatible Android Studio tooling (the Gradle wrapper uses the
  configured daemon JVM)
- Android SDK platform 36 / build-tools
- A device or automotive emulator at API 32 or newer

```bash
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
# arm64-only build for the OpenR Link:
./gradlew :app:assembleRelease -PxcbArm64Only=true
# or build, test and collect both release APKs in dist/:
./scripts/build-release.sh
```

Outputs:

- `app/build/outputs/apk/debug/app-debug.apk` — package
  `org.netzpfuscher.xcb_can.debug`
- `app/build/outputs/apk/release/app-release.apk` — universal release,
  package `org.netzpfuscher.xcb_can`
- `app/build/outputs/apk/release/app-arm64-v8a-release.apk` — arm64-only
  release
- `dist/XCB-CAN-Studio-0.2.2-native-universal.apk` and
  `dist/XCB-CAN-Studio-0.2.2-native-arm64-v8a.apk` after running the release
  script

The release build is signed with the debug signing key by default so it can
be sideloaded. Replace that with a private key before distributing it.

Install:

```bash
adb install -r dist/XCB-CAN-Studio-0.2.2-native-arm64-v8a.apk
adb shell am start -n org.netzpfuscher.xcb_can/org.netzpfuscher.xcb_can.MainActivity
```

If you use the debug build, the package id is
`org.netzpfuscher.xcb_can.debug`.

The build intentionally targets API 32 and disables the Play Store
`ExpiredTargetSdkVersion` lint rule. Do not upload this build to Play without
raising the target level.

## Data folder and first run

1. Install the APK.
2. Launch the app once so it creates its data directory.
3. Copy data with adb:

```bash
./scripts/push-data.sh
# or, with the debug build:
PKG=org.netzpfuscher.xcb_can.debug ./scripts/push-data.sh
# and optionally reserve an ECU archive for a future DDT4all module:
./scripts/push-data.sh /path/to/ecu.zip
# if adb is not on PATH:
ADB="$HOME/Android/Sdk/platform-tools/adb" ./scripts/push-data.sh
```

The script refuses to create the data folder itself. Android requires the app
to own that directory; a folder created by the adb shell user can be
unreadable through scoped storage. Launch the app once (so it creates `xcb/`
and `xcb/workspace/`), then run the script. If the folder is missing, the
script explains this.

The resolved folder is:

```
/storage/emulated/0/Android/data/<package>/files/xcb/
├── ecu.zip                     # optional, reserved for DDT4all
├── megane-etech-xcb.dbc        # DBC (or any *.dbc in this folder)
├── xcb-layouts.json            # saved chart and card layouts
├── xcb-marker-presets.json     # eight marker button labels
├── xcb-shortcuts.json          # reserved
└── workspace/
    ├── *.blf / *.asc / *.candump / *.log
    └── recordings
```

The **Files & data** screen shows the exact absolute paths and adb commands for
the installed variant. No broad storage permission is requested.

Notes:

- The DBC is not bundled. Without one the app still displays raw CAN IDs and
  frames, but decoded signals and charts require a DBC. It can be refreshed
  from GitHub with the button in **Files & data → DBC definitions**; see
  [`docs/DBC_UPDATE.md`](docs/DBC_UPDATE.md).
- `ecu.zip` is not opened, extracted or cached by this build. It is reserved
  for the future DDT4all module.
- App-specific external files are removed on uninstall and are not readable by
  other apps. That is intentional; use adb or a future explicit import/export
  flow to move data in and out.
- On a multi-user AAOS image, `/sdcard` can point at user 0 while the driver is
  a different user. Set `DEST=/storage/emulated/<user>/Android/data/<package>/files/xcb`
  for `scripts/push-data.sh` if the displayed path differs.

## Using the app

### Virtual interface

1. Open **Adapter**, leave **Virtual CANable** selected, and tap
   **Connect & query firmware**.
2. Tap **Start live stream**. The target is 2,000 frames/s; on the test
   emulator it ran at roughly 1,998–2,028 frames/s.
3. Open **Signals**, search for a message, expand it, and use **Chart**,
   **Gauge**, or **Bits** on the signal. Chart adds a lane; Gauge and Bits add
   cards below the chart. A signal can be in more than one target.
4. Open **Live**. The selected lanes and cards update live. Choose
   **Tools → Marker presets** to insert a configured marker; **Record** starts a
   live capture.

### Real CANable

Connect the CANable to a USB host port. The app requests access through the
Android USB permission dialog and claims the interface directly. It never uses
`/dev/ttyACM*`, `stty` or a desktop serial bridge.

Two CANable 2.5 firmware modes are supported:

- **USB SLCAN** — ElmüSoft SLCAN firmware over CDC-ACM. This is the original
  path and has been exercised through emulator USB passthrough; see
  [`docs/HARDWARE_USB_TEST.md`](docs/HARDWARE_USB_TEST.md).
- **USB Candlelight** — ElmüSoft Candlelight 2.5 firmware over its
  vendor-specific gs_usb interface. Use this when the head-unit USB host rejects
  CDC-ACM. The OpenR Link test unit rejected CDC-ACM and accepted the vendor
  interface. See [`docs/CANDLELIGHT_USB.md`](docs/CANDLELIGHT_USB.md).

The ELM327/FTDI OBD dongle is not supported: it is an OBD-II device with an
FTDI UART bridge, not a SLCAN CAN adapter.

### Traces and DBC

The Files tab lists DBC and trace files in the data folder. Loading a trace
switches Live to the loaded trace; the Live source toggle can return to the
live stream while it is running.

Each trace row has **Delete**. Deleting the currently loaded trace unloads it
and switches the source back to the live stream; an active recording cannot be
deleted until recording is stopped.

To refresh the repository DBC, open **Files & data → DBC definitions** and tap
**Download DBC from GitHub**. The app downloads
`megane-etech-xcb.dbc` from `Netzpfuscher/xcb-dbc`, validates it with the DBC
parser, atomically replaces the local file and reloads it. The existing DBC is
left untouched if the network request, size check or DBC validation fails. This
is the only feature that uses the `INTERNET` permission.

Trace playback has speed, loop, seek and markers. The chart's window presets
apply to both live and loaded data.

### Marker presets

Open **Tools → Marker presets**. The view has eight buttons; turn on **Edit
preset labels** to change their text. Pressing a button while the live bus is
streaming inserts that label immediately. Markers are stored with the live
session and the active recording; an already loaded trace is not modified.
The labels are saved in `xcb-marker-presets.json` in the data folder.

### Battery map

Open **Tools → Battery cell map**. The default source is the XCB 96-cell
preset, which needs no DBC. DBC pattern mode requires the loaded DBC. Live
analysis uses the last 65 seconds of buffered traffic. **Calculate
resistance** uses high-current cell/current intervals and shows a per-cell and
average mΩ result.

### Layouts

Dashboard layouts live under **Files & data → Dashboard layouts**. Save the
current chart and card selection there; each row lists the saved counts and has
**Load** and **Delete**. The file is `xcb-layouts.json` in the data folder.
Existing files written by the desktop app are read; signals missing from the
active DBC are skipped. The card list is stored in the desktop
`gauges[].viewMode` format; the old native `signalViews` field is migrated and
removed on save.

The same section toggles **Auto-scale gauges**. It is off by default, so gauges
use the DBC minimum and maximum. When on, each gauge follows the range of the
signals in the visible chart window. The setting is stored with the layout.

![Live Gauge and Bits cards with bit squares and DBC enum labels](docs/screenshots/live-cards.png)

![Dashboard layout management and optional gauge auto-scaling in Files](docs/screenshots/files-layouts.png)

![Eight configurable marker preset buttons under Tools](docs/screenshots/marker-presets.png)

## Android Automotive integration

- The activity is a normal AAOS launcher activity.
- The manifest declares `android.hardware.type.automotive` and carries
  `distractionOptimized=true` on both the application and the activity.
- No Car App Library template host is required.
- The main display is treated as portrait; the UI adapts to the width, system
  bars, display cutout and vehicle system overlays.
- Streaming adds `FLAG_KEEP_SCREEN_ON`.
- The app is foreground-only. It does not run a foreground service or capture
  while in the background.
- The distraction declaration is the standard app-side mechanism. A vehicle
  image can still override it; this must be verified on the OpenR Link while
  parked.

## Testing

```bash
./gradlew :app:testDebugUnitTest
```

The test suite covers:

- CAN/CAN-FD DLC and timing calculation
- DBC parsing and Motorola/Intel decoding
- candump, ASC and BLF round trips
- recorded BLF/candump/ASC output with markers
- SLCAN frame encoding/parsing, firmware response parsing and a session test
  against a fake byte link
- E2E/counter analysis
- battery preset, DBC-pattern and resistance calculations
- series decimation
- trace loading and normalization
- layout persistence for chart signals and Gauge/Bits cards, desktop
  `gauges` import, legacy `signalViews` migration, the optional gauge
  auto-scale flag and marker preset storage
- parsing/loading the real XCB DBC, candump and BLF fixtures in
  `app/src/test/resources`

There is also an instrumented manifest check for the distraction metadata in
`app/src/androidTest`.

Validated in this environment:

- Built debug and release APKs.
- Ran the app on the automotive large-portrait emulator (API 34) with
  `wm size 1250x1562` and `wm density 180`.
- Virtual streaming ran at roughly 2,000 frames/s.
- The trace chart, playback, signal selection, battery map, layout loading,
  BLF recording, markers, and UI at the target display override were exercised.
- The release APK contains no DBC/ECU/trace files.
- The GitHub DBC download was validated on the API 34 emulator: a stale test
  DBC was replaced by the repository file, the app reloaded version `XCB_2.5`
  with 76 messages and 249 signals, and the resulting file matched GitHub's
  SHA-256.
- The current dashboard redesign was validated on the API 34 emulator (debug
  build): page titles moved into the top bar; the top-bar Marker button was
  removed; Signals offered separate Chart/Gauge/Bits targets; a legacy
  `signalViews` layout loaded as 3 Chart, 1 Gauge and 1 Bits selection; adding
  Bits from Signals created a bit-square card without adding a chart lane; the
  Bits card also showed DBC enum labels; saving wrote desktop-compatible
  `gauges` entries and no `signalViews`; Marker presets exposed eight buttons,
  saved an edited label to `xcb-marker-presets.json` and inserted it
  successfully; and the CAN replay tab was gone.
- The Candlelight/gs_usb transport was unit-tested (protocol encode/decode,
  message reassembly and a fake-link session/start test) and then validated
  end to end with a real Jhoinrch CANable running Candlelight 2.5 firmware
  26.11.19 through USB passthrough on the automotive emulator: USB-attach
  discovery, permission, board/firmware query, 500 kbit/s nominal / 2 Mbit/s
  CAN-FD timing, Normal mode, classic/CAN-FD/64-byte CAN-FD loopback,
  stop/disconnect/reconnect. See
  [`docs/CANDLELIGHT_USB.md`](docs/CANDLELIGHT_USB.md).
- User-confirmed on the real head unit: the Candlelight/gs_usb path was tested
  with the physical CANable outside the emulator and works.
- A physical MCS Slcan 2.5 / ElmüSoft CANable was passed through USB into the
  automotive emulator. The app enumerated it, obtained permission, queried
  firmware, programmed 500 kbit/s nominal plus 2 Mbit/s CAN-FD timing, opened
  the bus, then stopped, disconnected and reconnected cleanly. No CAN bus was
  attached, so normal-mode traffic was zero. In the adapter's internal
  loopback, a classic frame, an 8-byte CAN-FD frame and a 64-byte CAN-FD frame
  all looped back. The test AVD required adding the missing
  `android.hardware.usb.host` feature; details are in
  [`docs/HARDWARE_USB_TEST.md`](docs/HARDWARE_USB_TEST.md).

Not validated here:

- The exact Android build/API level used for the user's real head-unit run was
  not captured. The emulator validation used API 34; the project target is
  API 32.
- Whether the OpenR Link honors the distraction declaration.
- Long-running memory behavior with 100 MB+ traces. Trace loading currently
  holds all loaded frames in memory. `largeHeap` is enabled, but very large
  files still need a target-device memory test.

## Security and data handling

- `INTERNET` is requested solely for the user-triggered **Download DBC from
  GitHub** button. The app performs an HTTPS GET to
  `raw.githubusercontent.com`, with no background polling, telemetry or local
  HTTP server, and no cleartext traffic configuration.
- USB access is granted by Android's per-device permission dialog.
- The only generated permission in the manifest is AndroidX's internal
  dynamic-receiver permission; the only app-declared permission is `INTERNET`
  for the DBC download.
- No ECU archive is ever copied into the APK. No DBC is copied into the APK.
- Serviceable data is app-specific external files; it is removed on uninstall
  unless you back it up with adb.

## More documentation

- [`docs/DDT4ALL_EXTENSION.md`](docs/DDT4ALL_EXTENSION.md) — the native
  diagnostics boundary, current placeholders, and the work needed for a native
  DDT4all port.
- [`docs/HARDWARE_USB_TEST.md`](docs/HARDWARE_USB_TEST.md) — real CANable USB
  passthrough setup and results on the automotive emulator.
- [`docs/USB_ADAPTER_COMPARISON.md`](docs/USB_ADAPTER_COMPARISON.md) — observed
  descriptor differences between the SLCAN adapter and an FTDI ELM OBD dongle,
  plus head-unit USB diagnostics.
- [`docs/CANDLELIGHT_USB.md`](docs/CANDLELIGHT_USB.md) — Candlelight/gs_usb
  support, the head-unit CDC-ACM finding, and firmware/app setup.
- [`docs/DBC_UPDATE.md`](docs/DBC_UPDATE.md) — the GitHub DBC download button,
  validation rules, network permission and verification.
- [`sample-data/README.md`](sample-data/README.md) — sample files and why
  `ecu.zip` is not included.
