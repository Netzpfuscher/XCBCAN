# File explorer and shared storage

The **Files & data** tab now has a shared-storage import and export path in
addition to the app-specific `xcb/` folder.

## Import with the system file explorer

The **File explorer** card uses Android's Storage Access Framework:

- **Select DBC file…** opens `ACTION_OPEN_DOCUMENT` and accepts any file.
- **Select ecu.zip…** opens the same picker.

The picker can browse Downloads, Documents, USB storage and any other provider
installed on the device. The SAF path needs no broad storage permission;
access is granted only to the file the user selects.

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

- Normal imports and Save as use the one-off SAF URI permission; no broad
  storage permission is needed for that path.
- On Android 12, `READ_EXTERNAL_STORAGE` ("Files and media") is recognized as
  storage access and enables direct/MediaStore read attempts. `MANAGE_EXTERNAL_STORAGE`
  ("All files access") remains a separate, stronger grant needed for direct USB
  writes.
- **Browse DBC directly** / **Browse ecu.zip directly** open an in-app
  filesystem browser for Internal storage, Download and mounted USB volumes.
  It bypasses the system picker and requires All files access; `.dbc`/`.zip`
  files selected there are imported from the direct `File`.
- The file manager's **Open with / Share** action is a separate import path:
  `ACTION_VIEW`/`ACTION_SEND` receive the file manager's own one-off URI grant
  and do not depend on the system document picker or All files access.
- The manifest also declares `READ_EXTERNAL_STORAGE`/`WRITE_EXTERNAL_STORAGE`
  for Android 10 and older and `MANAGE_EXTERNAL_STORAGE` for Android 11+, but
  they are only requested when the user taps **Grant storage access**.
- With direct access granted, a selected Download/USB document is resolved
  back to its filesystem path (external-storage document ids, Downloads
  `raw:`/`msf:` ids, MediaStore file ids, or a bounded name search on mounted
  volumes) and copied directly when the provider reports 0 B / an empty stream.
- A selected file whose picker stream is empty is also tried through
  MediaStore by display name (`Downloads` / `Files` collections).
- The same direct-path fallback is used for the **Save as…** destination so a
  large backup/log can be written to a USB flash drive even when the provider
  misreports the file.
- Without the optional grant, the app still uses only SAF and MediaStore.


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
- The **Open with / Share** intent filters were compiled and the import
  dispatch was exercised with a 162 MB `.zip` content URI; the permission UI
  was tested in the All-files-access state. The READ-only state uses the
  Android 11-12 code path and cannot be granted on the API 34 test image.
- The ECU backup **Delete** button was exercised on the `.json` backup file
  with the confirmation dialog; the JSON and matching TXT disappeared from the
  export list.
