# MCS Slcan 2.5 vs FTDI ELM OBD adapter

Host descriptor comparison taken on 2026-12-17 with both devices attached to
the development machine.

## Descriptors

| Attribute | MCS Slcan 2.5 | ELM OBD adapter |
| :--- | :--- | :--- |
| VID:PID | `16d0:117e` | `0403:6015` |
| Product | `Slcan 2.5 - Jhoinrch` | `FT230X Basic UART` |
| Manufacturer | `ElmueSoft (netcult.ch/elmue)` | `FTDI` |
| Device class | `02/02/00` (CDC communications / ACM) | `00/00/00` (defined per interface) |
| Interfaces | 2 | 1 |
| Interface 0 | `02/02/01` CDC communications, interrupt IN EP 0x82 | `ff/ff/ff` vendor-specific, bulk IN 0x81 / OUT 0x02 |
| Interface 1 | `0a/00/00` CDC data, bulk IN 0x81 / OUT 0x01 | — |
| Endpoint packet sizes | interrupt 8 B, bulk 64 B | bulk 64 B |
| USB speed | full speed, 12 Mbit/s | full speed, 12 Mbit/s |
| Max power | 150 mA | 90 mA |
| Linux driver | `cdc_acm` | `ftdi_sio` |
| Protocol on the wire | CMSIS-DAP-like SLCAN commands over CDC-ACM | FTDI serial framing, then the OBD device's command protocol (typically ELM327) |

The SLCAN adapter is a real USB CDC-ACM device. Its host-side driver is
`cdc_acm` and the app talks to the CDC data interface after sending CDC line
coding and DTR/RTS control requests.

The FTDI device is not a CDC device at all. It is a single vendor-specific
interface with two bulk endpoints. Android has no generic host driver for it;
software that uses it must implement FTDI vendor control requests and the
serial framing itself. The other software you used for the OBD dongle
presumably does exactly that, and the OBD dongle itself speaks ELM327/OBD-II,
not SLCAN.

## Why the head unit can accept one and reject the other

A "USB device not supported" message from AAOS is usually generated when no
installed activity matches the attached device, rather than when the device is
electrically incompatible. USB host activity matching uses the device filters
declared by applications.

The application does **not** need to be running for its filter to be
considered. Android reads the `USB_DEVICE_ATTACHED` intent filter and
`device_filter.xml` from the installed package when the device is attached.
Seeing "not supported" while the app is closed is therefore normal if the
installed build's filter did not match; it is not by itself proof that the
head-unit USB stack rejects the device class.

The original app manifest had:

```xml
<usb-device class="2" subclass="2" protocol="1" />
<usb-device vendor-id="1155" product-id="22336" />
<usb-device vendor-id="7504" product-id="24687" />
<usb-device vendor-id="4617" product-id="8995" />
```

The Slcan 2.5's device descriptor is `02/02/00`, although its CDC
communications interface is `02/02/01`. The old filter only matched the
interface-level protocol. It worked on the AAOS emulator, which checks
interfaces, but a head-unit implementation that matches the device descriptor
would not offer the app.

The filter was later narrowed to explicit known adapters only:

```xml
<usb-device vendor-id="1155" product-id="22336" />
<usb-device vendor-id="5840" product-id="4478" />
<usb-device vendor-id="7504" product-id="24687" />
```

`5840:4478` is the observed MCS `16d0:117e` adapter. The generic CDC entries
(`class="2" subclass="2"` and `class="10"`) were removed after a head-unit
wake regression: the unit's built-in Microchip `0424:4910` USB49xx NCM/IAP
bridge re-enumerates on wake, matched the broad CDC filter, and launched the
app on the Adapter page even with no external CANable attached. The explicit
ids still auto-launch for the MCS/Candlelight/STM32 adapters; unknown CDC-ACM
adapters remain available for manual selection in the app.

Reinstall the rebuilt APK on the head unit and attach the CANable again. The
vehicle should now offer XCB CAN Studio for the device.

## If the head unit still rejects it

The FTDI dongle working with another app proves that at least one USB port has
host data support, but it does not prove that the vehicle software permits
CDC-ACM devices or third-party host apps. Check on the head unit:

```bash
adb shell pm list features | grep android.hardware.usb.host
adb shell dumpsys usb | sed -n '/host_manager/,/port_manager/p'
adb logcat | grep -iE 'UsbHost|UsbDeviceManager|usb.*not supported'
adb shell dumpsys package org.netzpfuscher.xcb_can | grep -i -A20 'USB_DEVICE_ATTACHED'
```

A few outcomes:

- **No `android.hardware.usb.host` feature:** the head-unit system does not
  expose the Android USB host API to apps. The existing OBD software may be a
  privileged/system app with its own USB route.
- **Device appears in `dumpsys usb`, but no chooser/activity:** check that the
  app is installed for the current driver user and that its `USB_DEVICE_ATTACHED`
  filter/meta-data is present.
- **Device is rejected by the vehicle's USB service before app matching:** that
  is an OEM policy/kernel limitation. Software cannot fix it; the options are a
  different USB port/head-unit configuration or an adapter the vehicle permits.
- **Only CDC-ACM is rejected while vendor-specific devices are permitted:** the
  vehicle's USB policy is class-specific. A vendor-specific CAN interface would
  be needed. The FTDI ELM327 dongle cannot replace the CANable for SLCAN; it
  would need a new FTDI transport plus ELM327/OBD-II support, which is a
  different feature from the SLCAN interface.

The exact port power difference (150 mA vs 90 mA) is unlikely to be the cause
on a standard host port, but a current-limited vehicle port is worth testing if
the descriptor and feature checks are clean. Try a different port or a powered
hub while parked.

## Update: the head unit accepts Candlelight's vendor class

The CANable was then flashed with the ElmüSoft Candlelight 2.5 firmware. It
enumerated as `1d50:606f` with device class `00/00/00` and one vendor-specific
interface (`ff/ff/ff`), plus a DFU interface. The head unit no longer showed
"USB device not supported".

The app at that time ignored it because it only searched CDC classes `02` and
`0A` and its manifest no longer listed `1d50:606f`. Candlelight/gs_usb support
and the `1d50:606f` filter entry were added in app version 0.2.0. The head-unit
rejection is therefore confirmed as a CDC-ACM class issue, not an FTDI
identity issue. FTDI VID/PID emulation is not required.

See [`CANDLELIGHT_USB.md`](CANDLELIGHT_USB.md). After version 0.2.0 was built,
the user tested the Candlelight path with the physical CANable on the real head
unit and confirmed that it works.
