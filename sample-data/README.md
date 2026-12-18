# Sample data for the external XCB folder

These files are deliberately **not** packaged in the APK. They are here for
trying the app and for the unit tests:

| File | Purpose |
| :--- | :--- |
| `megane-etech-xcb.dbc` | XCB DBC used by the Signals screen and battery decoding. |
| `live_sample.candump` | A short real candump with vehicle-speed frames. |
| `live_sample.blf` | A small real Vector BLF sample. |

`ecu.zip` is not shipped here. It belongs next to these files on the device,
but the current build has no DDT4all module that reads it. Pass its path to
`scripts/push-data.sh` to place it for a future module.

Use [`scripts/push-data.sh`](../scripts/push-data.sh) after installing and
launching the app once. The app's **Files & data** screen shows the exact
data folder and adb commands for the installed variant (release and debug use
different package ids).
