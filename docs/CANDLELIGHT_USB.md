# Candlelight / gs_usb USB transport

Some automotive USB hosts reject CDC-ACM serial devices before an application
is selected. The OpenR Link test unit rejects the CANable's stock
`16d0:117e` SLCAN (CDC-ACM) firmware with "USB device not supported", but
accepts the same CANable flashed with the ElmüSoft Candlelight 2.5 firmware.
That firmware enumerates as a vendor-specific gs_usb device (`1d50:606f`), the
same USB class as the FTDI OBD dongle that works on the unit.

The app therefore supports both USB protocols:

| Adapter mode | Firmware | USB interface | App transport |
| :--- | :--- | :--- | :--- |
| USB SLCAN | ElmüSoft CANable 2.5 SLCAN | CDC-ACM (`02/02/01` + `0a/00/00`) | `CdcAcmLink` → `SlcanSession` |
| USB Candlelight | ElmüSoft CANable 2.5 Candlelight | vendor-specific (`ff/ff/ff`) | `GsUsbTransport` → `CandlelightSession` |

## Device

A Candlelight 2.5 Jhoinrch adapter was observed as:

- VID:PID: `1d50:606f`
- Device class: `00/00/00`
- Interface 0: class `ff/ff/ff`, two bulk endpoints (IN `0x81`, OUT `0x02`,
  64-byte packets)
- Interface 1: DFU (`fe/01/01`), no endpoints
- Manufacturer/product: `ElmueSoft` / `Candlelight 2.5 - Jhoinrch`
- Serial: `3466386030364B072`

The app only claims the vendor-specific interface. The DFU interface is left
alone and is used for firmware updates outside the app.

## Protocol

`CandlelightSession` uses the ElmüSoft CANable 2.5 extension of the
Geschwister Schneider ABI:

- Vendor control requests for reset/start, nominal and CAN-FD data bit timing,
  capabilities, device version, board info, termination and bus-load reporting.
- `ELM_ReqGetLastError` feedback after each command.
- Variable-size host messages (`MSG_RxFrame`, `MSG_Error`, `MSG_Busload`,
  `MSG_TxFrame`), so CAN-FD payloads are not padded to the legacy 80-byte host
  frame.
- Timestamp generation on the host. The firmware timestamp flag is not used.
- USB receive blobs are not enabled; this keeps message boundaries simple and
  avoids the legacy 80-byte frame overhead. A later optimization can enable
  `ELM_DevFlagSendUsbBlobs` without changing the session API.

The firmware must support the ElmueSoft protocol flag. Legacy Candlelight
firmware, which only implements the old fixed-frame protocol, is rejected with
a message asking for the CANable 2.5 ElmueSoft firmware.

## Why the head unit accepts this mode

The unit accepted the vendor-class Candlelight firmware and showed no "USB
device not supported" warning, while the CDC-ACM SLCAN firmware produced that
warning. The descriptor difference is therefore CDC-ACM versus vendor-specific
class, not FTDI versus non-FTDI. Emulating FTDI's VID/PID is not required.

The manifest device filter uses explicit IDs for the CDC-ACM SLCAN adapters
and `1d50:606f`, so AAOS can offer XCB CAN Studio for either firmware. The
generic CDC class filters were removed to stop the head unit's internal
Microchip `0424:4910` NCM/IAP bridge from launching the app on wake. The app
still auto-selects the matching adapter mode when it is launched by a USB
attach intent for a known CAN adapter.

The original OBD dongle remains a different protocol. Its FTDI chip is a
USB-UART bridge, and the dongle behind it speaks ELM327/OBD-II, not SLCAN.
Supporting Candlelight does not make that dongle usable as a CANable.

## Build and run

Firmware: flash `Candlelight2.5 - Jhoinrch - STM32G431.dfu` from the
[ElmueSoft repository](https://github.com/Elmue/CANable-2.5-firmware-Slcan-and-Candlelight)
using its updater or the STM32 DFU bootloader.

App:

```bash
./scripts/build-release.sh
adb install -r dist/XCB-CAN-Studio-0.2.3-native-arm64-v8a.apk
```

Open the app. A USB attach should select **Adapter → USB Candlelight** and
show the device. Tap **Connect & request USB**, then **Start live stream**.
The first connection also shows the firmware version, board/MCU, clock,
channel count and CAN-FD capability returned by the adapter.

## Hardware validation

A real Jhoinrch CANable running `Candlelight 2.5` firmware 26.11.19 was passed
through USB into the API 34 automotive emulator on 2026-12-17. The host usbfs
node (`/dev/bus/usb/001/007`) had to be made writable by the emulator user:

```bash
sudo chmod a+rw /dev/bus/usb/001/007
emulator -avd Automotive_Large_Portrait -no-snapshot -writable-system \
  -usb-passthrough vendorid=0x1d50,productid=0x606f
```

The emulator image's missing `android.hardware.usb.host` feature was already in
its writable system overlay (see
[`HARDWARE_USB_TEST.md`](HARDWARE_USB_TEST.md)). The app was installed from
`dist/XCB-CAN-Studio-0.2.0-native-universal.apk`.

Results:

- The USB attach intent launched the app and auto-selected **Adapter → USB
  Candlelight**, showing the device as `Candlelight 2.5 - Jhoinrch ·
  ElmueSoft`, `1D50:606F`, permission `GRANTED`.
- Connection returned the board `Jhoinrch`, MCU `STM32G431`, firmware
  `26.11.19`, clock `160 MHz`, 1 channel, serial `3466386030364B072`, CAN-FD
  supported, HAL `1.2.5`, MCU ID `0x468`.
- Starting the bus computed and applied nominal `BRP 1, Seg1 239, Seg2 80,
  SJW 80, 500000 bit/s, 75.0%` and data `BRP 2, Seg1 29, Seg2 10, SJW 10,
  2000000 bit/s, 75.0%`.
- In Normal mode with no CAN bus attached, bus state was `Active` with
  `0 frames`, `0 FD` and `0 / 0` RX/TX errors.
- In Internal loopback, transmitting a classic 8-byte frame, a CAN-FD + BRS
  8-byte frame and a CAN-FD + BRS 64-byte frame produced `3 frames` and
  `2 FD`, with no errors. A separate 64-byte test produced `1 frames` and
  `1 FD`; the captured screen is below.
- Stop, Disconnect and a second Connect all completed without a crash or
  device-error report. The app was left connected, stopped, and back in Normal
  mode.

![Candlelight adapter discovered and granted](screenshots/candlelight-device.png)

![Candlelight adapter connected](screenshots/candlelight-connected.png)

![Candlelight bus started with timing](screenshots/candlelight-streaming.png)

![64-byte CAN-FD loopback frame](screenshots/candlelight-fd64.png)

![Classic and CAN-FD loopback counters](screenshots/candlelight-loopback.png)

After the emulator validation, the user tested the Candlelight/gs_usb path on
the real head unit with the physical CANable and confirmed that it works. The
exact head-unit firmware/Android build and the app version installed for that
run were not captured in this session.
