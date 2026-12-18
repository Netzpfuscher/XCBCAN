# File explorer and shared storage

The **Files & data** tab now has a shared-storage import and export path in
addition to the app-specific `xcb/` folder.

## Import with the system file explorer

The **File explorer** card uses Android's Storage Access Framework:

- **Select DBC file…** opens `ACTION_OPEN_DOCUMENT` and accepts any file.
- **Select ecu.zip…** opens the same picker.

The picker can browse Downloads, Documents, USB storage and any other provider
installed on the device. No broad storage permission is requested; access is
granted only to the file the user selects.

The selected file is copied into the app's own `xcb/` folder:

- A DBC is parsed and validated before the target file is replaced. A valid
  DBC is loaded immediately and appears under **DBC definitions**.
- An ECU archive is checked for a `db.json` entry before it can replace
  `xcb/ecu.zip`. On success the DDT4all session is stopped, the old catalog is
  closed, the archive is replaced atomically and the catalog is reloaded.

The copy is not a reference to the shared file. The app works from its own
copy, so the source can be moved or the storage provider disconnected later.
Press **Cancel** in the system picker to leave the current files unchanged.

## Export backups and logs

**Shared storage export** lists:

- **ECU backups** from `xcb/workspace/ecu-backups/` — the DDT4all JSON and
  Pyren-style `.txt` snapshots.
- **Recordings & logs** from `xcb/workspace/` — BLF, ASC, candump, `.log` and
  `.trc` files, including a DDT4all log saved from the DDT4all tab.

Each row offers:

- **Copy to Downloads** — on Android 10 and newer this uses `MediaStore.Downloads`
  and writes to:

  ```text
  /storage/emulated/0/Download/XCB CAN Studio/<file name>
  ```

  The file is visible to the device's Files/Downloads app and other apps. No
  `WRITE_EXTERNAL_STORAGE` permission is needed.
- **Save as…** — opens the system CreateDocument picker so the file can be
  saved to Downloads, Documents, an SD card or another provider.
- **Delete** — ECU backup rows have a destructive action with a confirmation
  dialog. Deleting either the `.json` or `.txt` row removes the pair from
  `workspace/ecu-backups/`; the recording and log rows use the Delete button in
  the trace list instead.

**Copy all to Downloads** copies every listed backup and recording/log in one
operation. Duplicate names are handled by MediaStore (the system may append a
number). On Android 9, direct MediaStore Downloads insertion is unavailable;
the **Save as…** path remains available.

## Files saved by the app

The current in-memory DDT4all log can be written to the workspace with **Save
log** in **DDT4all → Connection → DDT4all log**. It becomes a `.log` file in the
workspace and appears in **Shared storage export**.

DDT4all backups continue to be written under `workspace/ecu-backups/`; the
export card can copy them out or delete a backup pair after
confirmation.

## Permissions and storage model

- No `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE` or
  `MANAGE_EXTERNAL_STORAGE` permission is declared.
- Imports use the one-off URI permission from the system file picker.
- Exports use `MediaStore.Downloads` (Android 10+) or the system
  CreateDocument picker.
- The app still has no broad view of unrelated shared files.


## Validation

The feature was exercised on the API 34 automotive emulator with the debug
build:

- The system picker imported `import-test.dbc` from the driver user's
  `Download` folder; it was copied into app data and loaded.
- The same picker imported the 162 MB `ecu.zip`; the app replaced its archive,
  reloaded the DDT4all catalog (183 projects / 177 XCB definitions) and the
  DDT4all tab opened normally.
- **Copy to Downloads** and **Copy all to Downloads** wrote backups and
  `.log`, `.asc`, `.candump` and `.blf` files under
  `Download/XCB CAN Studio`; the trace extensions were preserved by the
  custom MIME types in `SharedStorage`.
- **Save as…** wrote a `.candump` file to the driver user's Download folder.
- **Save log** in the DDT4all tab produced a `.log` in the workspace, and the
  export section listed it.
- The ECU backup **Delete** button was exercised on the `.json` backup file
  with the confirmation dialog; the JSON and matching TXT disappeared from the
  export list.
