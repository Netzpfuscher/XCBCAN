# GitHub DBC update

The **Files & data → DBC definitions** card now has a **Download DBC from
GitHub** button. It replaces the app's `megane-etech-xcb.dbc` with the latest
file from:

- Repository: <https://github.com/Netzpfuscher/xcb-dbc>
- Raw source: <https://raw.githubusercontent.com/Netzpfuscher/xcb-dbc/main/megane-etech-xcb.dbc>

The task was requested after the DBC was published at that repository.

## Behaviour

- The download only starts when the user taps the button.
- It uses an HTTPS GET with cache-busting, a 2 MB response limit and 15/20 s
  connect/read timeouts.
- The downloaded text must parse through the app's normal `DbcParser` and must
  contain at least one message. An invalid download never replaces the existing
  file.
- A valid download is written to a temporary file in the same directory and
  atomically replaces `megane-etech-xcb.dbc`.
- The downloaded file is loaded immediately, so the Signals/chart screens use
  the new definitions without an app restart.
- A failure leaves the existing DBC untouched and shows the error in the DBC
  card and as a toast.
- The download button is disabled while a download is in progress.

The button's success state shows the DBC version and counts, for example:

```text
Updated XCB_2.5 · 76 messages · 249 signals
```

## Permission and privacy

The manifest now requests `android.permission.INTERNET`. It is used only for
this explicit, user-initiated HTTPS request to `raw.githubusercontent.com`.
There is no background polling, telemetry, local HTTP server or cleartext
traffic configuration.

## Verification

- Unit tests cover a valid replacement, URL selection and rejection of a
  non-DBC response without changing the existing file.
- On the API 34 automotive emulator, the existing DBC was changed to a stale
  `XCB_STALE_TEST` file, then the button was tapped. The UI reported
  `Updated XCB_2.5 · 76 messages · 249 signals`, the loaded DBC version became
  `XCB_2.5`, and the resulting file matched the GitHub repository's SHA-256:
  `90f2ea1f9f4d313b2674fae9f4e5608ceb45ce50aa2884c862b5b5c9fc13a4c4`.

![DBC updated from GitHub](screenshots/dbc-github-update.png)
